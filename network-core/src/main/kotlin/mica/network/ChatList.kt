package mica.network

import mica.protocol.Value
import java.math.BigInteger

internal enum class ChatKind { DIALOG, GROUP, CHANNEL, UNKNOWN }
internal enum class ChatFieldState { MISSING, INVALID, PRESENT }

internal data class ChatSummary(
    val id: BigInteger,
    val title: String?,
    val kind: ChatKind,
    val unread: BigInteger?,
    val lastEventTime: BigInteger?,
    val peerId: BigInteger? = null
)

internal class ChatSnapshot(
    val state: ChatFieldState,
    val chats: List<ChatSummary>,
    val skipped: Int = 0
)

internal object ChatList {
    private fun Value?.fields(): Map<String, Value> = (this as? Value.Object)?.fields.orEmpty()
    private fun Value?.integer(): BigInteger? = (this as? Value.Integer)?.value
    private fun Value?.text(): String? = (this as? Value.Text)?.value?.takeIf { it.isNotBlank() }
    private fun Value?.items(): List<Value> = (this as? Value.Array)?.values.orEmpty()

    internal fun contactName(contact: Value): String? = contact.fields()["names"].items()
        .mapNotNull { name ->
            val f = name.fields()
            val display = f["name"].text()?.trim()
            val combined = listOfNotNull(f["firstName"].text()?.trim(), f["lastName"].text()?.trim())
                .joinToString(" ").takeIf { it.isNotBlank() }
            when {
                display == null -> combined
                combined != null && combined.startsWith("$display ") -> combined
                else -> display
            }
        }.let { candidates ->
            val first = candidates.firstOrNull()
            if (first == null) null else candidates.filter { it == first || it.startsWith("$first ") }
                .maxByOrNull { it.length }
        }

    fun parse(body: Value.Object): ChatSnapshot {
        val raw = body.fields["chats"] ?: return ChatSnapshot(ChatFieldState.MISSING, emptyList())
        val items = (raw as? Value.Array)?.values
            ?: return ChatSnapshot(ChatFieldState.INVALID, emptyList())
        val me = body.fields["profile"].fields()["contact"].fields()["id"].integer()
        val contacts = mutableMapOf<BigInteger, String>()
        for (contact in body.fields["contacts"].items()) {
            val id = contact.fields()["id"].integer() ?: continue
            val name = contactName(contact) ?: continue
            contacts.putIfAbsent(id, name)
        }
        val chats = linkedMapOf<BigInteger, ChatSummary>()
        var skipped = 0
        for (item in items) {
            val f = item.fields()
            val id = f["id"].integer()
            if (id == null || chats.containsKey(id)) { skipped++; continue }
            val kind = when (f["type"].text()) {
                "DIALOG" -> ChatKind.DIALOG
                "CHAT" -> ChatKind.GROUP
                "CHANNEL" -> ChatKind.CHANNEL
                else -> ChatKind.UNKNOWN
            }
            val other = if (kind == ChatKind.DIALOG && me != null) {
                val ids = f["participants"].fields().keys.mapNotNull { it.toBigIntegerOrNull() }
                if (me in ids) ids.filter { it != me }.singleOrNull() else null
            } else null
            val self = kind == ChatKind.DIALOG && me != null &&
                f["participants"].fields().keys == setOf(me.toString())
            val title = f["title"].text() ?: if (self) "Saved messages" else other?.let { contacts[it] }
            chats[id] = ChatSummary(id, title, kind,
                f["newMessages"].integer()?.takeIf { it.signum() >= 0 },
                f["lastEventTime"].integer()?.takeIf { it.signum() >= 0 }, other)
        }
        return ChatSnapshot(ChatFieldState.PRESENT, chats.values.toList(), skipped)
    }

    // Remote titles are untrusted terminal text. Never print IDs, payloads or message bodies.
    internal fun safeTitle(title: String): String = title.map {
        if (Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() ||
            it == '\u2028' || it == '\u2029') ' ' else it
    }.joinToString("").trim()

    fun print(snapshot: ChatSnapshot?, state: ChatRead.State? = null) {
        if (snapshot == null) { println("CHATS.NOT_AVAILABLE"); return }
        when (snapshot.state) {
            ChatFieldState.MISSING -> { println("CHATS.FIELD_MISSING"); return }
            ChatFieldState.INVALID -> { println("CHATS.FIELD_UNEXPECTED_TYPE"); return }
            ChatFieldState.PRESENT -> Unit
        }
        println("Chats received (current selection): ${snapshot.chats.size}; skipped: ${snapshot.skipped}")
        snapshot.chats.forEachIndexed { index, chat ->
            val title = chat.title?.let(::safeTitle)?.takeIf { it.isNotBlank() }
                ?: when (chat.kind) {
                    ChatKind.DIALOG -> "Unnamed dialog"
                    ChatKind.GROUP -> "Unnamed group"
                    ChatKind.CHANNEL -> "Unnamed channel"
                    ChatKind.UNKNOWN -> "Unnamed chat"
                }
            val unread = (if (state == null) chat.unread else state.unread(chat.id))?.toString() ?: "?"
            println("${index + 1}. [${chat.kind}] $title | unread: $unread")
        }
    }
}

internal fun Value?.chatNumericId(): BigInteger? = when (this) {
    is Value.Integer -> value
    is Value.Text -> value.takeIf { it.length <= 21 && it.matches(Regex("-?[0-9]+")) }?.toBigIntegerOrNull()
    else -> null
}
