package mica.network

import mica.protocol.Value
import java.math.BigInteger
import java.util.concurrent.TimeUnit

/** Bounded read-only discovery. Does not claim that the selection is exhaustive. */
internal object ChatSync {
    private const val PAGE = 53
    private const val CONTACTS = 32
    private const val CONTACT_LIMIT = 64

    private fun Value?.fields() = (this as? Value.Object)?.fields.orEmpty()
    private fun Value?.items() = (this as? Value.Array)?.values.orEmpty()
    private fun Value?.integer() = (this as? Value.Integer)?.value

    internal fun nextMarker(snapshot: ChatSnapshot): BigInteger? {
        if (snapshot.state != ChatFieldState.PRESENT || snapshot.chats.isEmpty() || snapshot.skipped != 0) return null
        val times = snapshot.chats.map { it.lastEventTime ?: return null }
        return times.minOrNull()?.takeIf { it.signum() > 0 && it.bitLength() <= 63 }
    }

    internal fun merge(first: ChatSnapshot, page: ChatSnapshot): ChatSnapshot {
        val items = first.chats.associateByTo(linkedMapOf()) { it.id }
        for (chat in page.chats) items.putIfAbsent(chat.id, chat)
        return ChatSnapshot(first.state, items.values.toList(), first.skipped + page.skipped)
    }

    internal fun missingPeers(snapshot: ChatSnapshot): List<BigInteger> = snapshot.chats
        .filter { it.kind == ChatKind.DIALOG && it.title == null }
        .mapNotNull { it.peerId }.filter { it.signum() > 0 && it.bitLength() <= 63 }
        .distinct().take(CONTACT_LIMIT)

    internal fun enrich(snapshot: ChatSnapshot, body: Value.Object, requested: List<BigInteger>): ChatSnapshot {
        val allowed = requested.toSet()
        val names = mutableMapOf<BigInteger, String>()
        val avatars = mutableMapOf<BigInteger, String>()
        for (contact in body.fields["contacts"].items()) {
            val id = contact.fields()["id"].chatNumericId() ?: continue
            if (id !in allowed) continue
            ChatList.contactAvatar(contact)?.let {
                avatars.putIfAbsent(id, it)
            }
            val name = ChatList.contactName(contact) ?: continue
            names.putIfAbsent(id, name)
        }
        return ChatSnapshot(snapshot.state, snapshot.chats.map { chat ->
            if (chat.kind == ChatKind.DIALOG) {
                chat.copy(
                    title = chat.title ?: names[chat.peerId],
                    avatarUrl = chat.avatarUrl ?: avatars[chat.peerId]
                )
            } else chat
        }, snapshot.skipped)
    }

    // Schema-only aggregate: no IDs, values, dynamic map keys or message contents.
    internal fun schema(body: Value.Object): List<String> {
        val relevant = Regex("(?i)(read|unread|count|marker|sync|state|counter|message|lastEvent|participants|contacts|chats|profile|login2|icon|pin|options|modified|created)")
        val safe = Regex("[A-Za-z][A-Za-z0-9_]{0,47}")
        fun describe(objects: List<Value.Object>): String {
            val found = sortedMapOf<String, MutableSet<String>>()
            for (obj in objects) for ((key, value) in obj.fields) {
                if (!safe.matches(key) || !relevant.containsMatchIn(key)) continue
                val type = when (value) {
                    is Value.Object -> "map"
                    is Value.Array -> "array"
                    is Value.Integer -> "integer"
                    is Value.Text -> "text"
                    is Value.Bool -> "bool"
                    Value.Nil -> "nil"
                    else -> "other"
                }
                found.getOrPut(key) { sortedSetOf() }.add(type)
            }
            return found.entries.take(64).joinToString(", ") { (k, types) -> "$k:${types.joinToString("/")}" }
        }
        val chats = body.fields["chats"].items().filterIsInstance<Value.Object>()
        return listOf("LOGIN schema: ${describe(listOf(body))}", "CHAT schema: ${describe(chats)}")
    }

    private fun avatarSchema(label: String, body: Value.Object): String {
        val keys = listOf(
            "baseUrl", "baseRawUrl",
            "baseIconUrl", "baseRawIconUrl"
        )
        val counts = sortedMapOf<String, Int>()
        val hosts = sortedSetOf<String>()

        val objects = body.fields["chats"].items() +
            body.fields["contacts"].items()

        for (item in objects) {
            for (key in keys) {
                val url = (item.fields()[key] as? Value.Text)?.value
                    ?: continue

                if (url.isBlank()) continue
                counts[key] = (counts[key] ?: 0) + 1

                val uri = runCatching {
                    java.net.URI(url)
                }.getOrNull() ?: continue

                val host = uri.host ?: continue
                if (uri.scheme.equals("https", ignoreCase = true) &&
                    uri.userInfo == null &&
                    host.matches(Regex("[A-Za-z0-9.-]{1,253}"))) {
                    hosts.add(host.lowercase(java.util.Locale.ROOT))
                }
            }
        }

        return "AVATAR_SCHEMA $label fields=$counts hosts=$hosts"
    }

    fun complete(network: Network, initial: Value.Object, report: (String) -> Unit = { println(it) }): ChatSnapshot {
        var result = ChatList.parse(initial)
        schema(initial).forEach { report(it) }
        report(avatarSchema("LOGIN", initial))
        if (result.state != ChatFieldState.PRESENT) return result
        fun request(opcode: Int, body: Value.Object): Value.Object? {
            return try {
                val reply = network.request(opcode, body, 10000).get(11, TimeUnit.SECONDS)
                val data = reply.body as? Value.Object
                if (reply.command != 1 || reply.opcode != opcode || data == null || data.fields.containsKey("error")) {
                    report("CHAT_SYNC.$opcode.REJECTED")
                    null
                } else data
            } catch (error: InterruptedException) {
                throw error
            } catch (_: Exception) {
                report("CHAT_SYNC.$opcode.FAILED")
                null
            }
        }
        // PyMax uses an epoch-millisecond marker. Oldest event time is a candidate,
        // not a verified continuation cursor for this server. Try just one page.
        val marker = nextMarker(result)
        if (marker != null) {
            val response = request(PAGE, Value.Object(mapOf("marker" to Value.Integer(marker)))) ?: return result
            val context = Value.Object(initial.fields.filterKeys { it == "profile" || it == "contacts" } + response.fields)
            val page = ChatList.parse(context)
            if (page.state != ChatFieldState.PRESENT) {
                report("CHAT_PAGE.UNEXPECTED_SCHEMA")
                return result
            }
            val before = result.chats.size
            result = merge(result, page)
            report("CHAT_PAGE received=${page.chats.size} new=${result.chats.size - before} skipped=${page.skipped}")
            schema(response).forEach { report(it) }
            report(avatarSchema("PAGE", response))
        } else report("CHAT_PAGE.SKIPPED_NO_MARKER")
        val peers = missingPeers(result)
        report("CHAT_NAMES missing=${result.chats.count { it.kind == ChatKind.DIALOG && it.title == null }} eligible=${peers.size}")
        if (peers.isNotEmpty()) {
            val body = Value.Object(mapOf("contactIds" to Value.Array(peers.map { Value.Integer(it) })))
            val response = request(CONTACTS, body) ?: return result
            result = enrich(result, response, peers)
            report(avatarSchema("CONTACTS", response))
            report("CHAT_NAMES remaining=${result.chats.count { it.kind == ChatKind.DIALOG && it.title == null }}")
        }
        report("CHAT_UNREAD known=${result.chats.count { it.unread != null }} total=${result.chats.size}")
        return result
    }
}