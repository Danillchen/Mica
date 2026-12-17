package mica.android

import kotlinx.coroutines.CancellationException
import mica.network.*
import mica.protocol.Value

internal data class MessageHit(val id: String, val text: String, val time: Long?, val extras: MessageExtras)
internal class MessageCatalog(
    private val mutate: suspend (Chat, Int, Value.Object) -> Pair<SendState, Value?> = { _, _, _ -> SendState.REJECTED to null },
    private val fetch: suspend (Int, Value.Object) -> Value.Object
) {
    suspend fun search(chat: Chat, query: String?, pinnedId: String? = null): List<MessageHit> {
        val id = chat.id.toBigInteger()
        val delayed = query == null && pinnedId == null
        val body = when {
            delayed -> fetch(ChatTools.HISTORY, ChatTools.delayed(id))
            pinnedId != null -> fetch(71, LocalContract.fields(
                "chatId" to Value.Integer(id), "messageIds" to Value.Array(listOf(Value.Integer(pinnedId.toBigInteger())))))
            else -> fetch(ChatTools.SEARCH, ChatTools.query(id, requireNotNull(query)))
        }
        val rows = (body.fields["result"] ?: body.fields["messages"]) as? Value.Array ?: error("Invalid result")
        return rows.values.take(100).mapNotNull {
            val outer = (it as? Value.Object)?.fields ?: return@mapNotNull null
            val f = (outer["message"] as? Value.Object)?.fields ?: outer
            if (listOf(outer, f).any { row -> "chatId" in row && row["chatId"].chatNumericId() != id }) return@mapNotNull null
            val mid = f["id"].chatNumericId()?.toString() ?: return@mapNotNull null
            if (pinnedId != null && mid != pinnedId || f["status"] == Value.Text("REMOVED")) return@mapNotNull null
            val fire = (f["delayedAttributes"] as? Value.Object)?.fields?.get("timeToFire")
            if (delayed && fire == null) return@mapNotNull null
            val time = (fire ?: f["time"]).chatNumericId()?.takeIf { n -> n.signum() > 0 && n.bitLength() <= 63 }?.toLong()
            val extras = MessageFeatures.parse(f)
            val label = (f["text"] as? Value.Text)?.value?.takeIf(String::isNotBlank)
                ?: extras.poll?.title ?: if (extras.sticker != null) "Стикер" else "Вложение"
            MessageHit(mid, label, time, extras)
        }.distinctBy { it.id }.let { if (delayed) it.sortedBy(MessageHit::time) else it }
    }

    val people = ParticipantDirectory(fetch)

    /** MAX returns the page counters separately from the history response. */
    suspend fun reactionPage(chat: Chat, ids: List<String>): Map<String, ReactionSummary> {
        val wanted = ids.filter { id -> id.length in 1..20 && id.all { it in '0'..'9' } &&
            id.first() != '0' }.distinct().take(40)
        if (wanted.isEmpty()) return emptyMap()
        val body = fetch(MessageFeatures.GET_REACTIONS, LocalContract.fields(
            "chatId" to Value.Integer(chat.id.toBigInteger()),
            "messageIds" to Value.Array(wanted.map { Value.Integer(it.toBigInteger()) })
        ))
        val rows = (body.fields["messagesReactions"] as? Value.Object)?.fields ?: return emptyMap()
        return buildMap {
            for (id in wanted) {
                val info = rows[id] as? Value.Object ?: continue
                val summary = if (info.fields.isEmpty()) ReactionSummary() else MessageFeatures.reactions(info)
                if (summary != null) put(id, summary)
            }
        }
    }

    suspend fun mediaUrl(chat: Chat, messageId: String, item: ChatAttachment): String {
        val audio = item as? ChatAttachment.Audio
        val op = if (audio != null) ChatMedia.AUDIO_PLAY else ChatMedia.VIDEO_PLAY
        val response = try {
            fetch(op, ChatMedia.request(chat.id, messageId, item))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) { null }
        return ChatMedia.select(response, audio != null)
            ?: audio?.url?.takeIf { ChatMedia.allowed(it, true) }
            ?: error("No supported media link")
    }

    suspend fun names(ids: List<String>): Map<String, String> =
        people.resolve(ids).mapNotNull { (id, person) -> person.name?.let { id to it } }.toMap()

    suspend fun poll(chat: Chat, message: String, id: Long): ChatPoll {
        val body = fetch(ChatTools.POLLS, ChatTools.pollRequest(chat.id.toBigInteger(), message.toBigInteger(), id))
        val rows = (body.fields["polls"] as? Value.Array)?.values.orEmpty()
        return rows.mapNotNull(ChatTools::parsePoll).first { it.id == id }
    }

    suspend fun vote(chat: Chat, message: String, poll: ChatPoll, selected: Set<Long>): ChatPoll {
        val (state, raw) = mutate(chat, ChatTools.VOTE, ChatTools.vote(chat.id.toBigInteger(), message.toBigInteger(), poll, selected))
        check(state == SendState.ACCEPTED)
        val data = (raw as? Value.Object)?.fields?.get("state")
        return if (data is Value.Object && data.fields["result"] is Value.Array) poll.updated(data)
            else poll(chat, message, poll.id)
    }

    suspend fun favorite(chat: Chat, id: Long, add: Boolean): Boolean {
        val type = "type" to Value.Text("FAVORITE_STICKER_SET")
        val value = Value.Integer(id.toBigInteger())
        val body = if (add) LocalContract.fields(type, "id" to value) else LocalContract.fields(type, "ids" to Value.Array(listOf(value)))
        val (state, reply) = mutate(chat, if (add) 29 else 259, body)
        return state == SendState.ACCEPTED && (reply as? Value.Object)?.fields?.get("success") == Value.Bool(true)
    }

    suspend fun index(): StickerIndex {
        val normal = MessageFeatures.index(fetch(MessageFeatures.SYNC, MessageFeatures.sync(false)))
        val favorites = try {
            MessageFeatures.index(fetch(MessageFeatures.SYNC, MessageFeatures.sync(true)))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null }
        return normal.copy(sets = (favorites?.sets.orEmpty() + normal.sets).distinct(), favorites = favorites?.sets.orEmpty().toSet())
    }

    suspend fun page(marker: Long) = MessageFeatures.index(fetch(MessageFeatures.SECTION, LocalContract.fields(
        "sectionId" to Value.Text("NEW_STICKER_SETS"), "from" to Value.Integer(marker.toBigInteger()),
        "count" to Value.Integer(100.toBigInteger())
    )))

    suspend fun packs(ids: List<Long>): List<StickerPack> {
        if (ids.isEmpty()) return emptyList()
        val result = MessageFeatures.packs(fetch(MessageFeatures.ASSETS, MessageFeatures.assets(true, ids))).associateBy { it.id }
        return ids.mapNotNull(result::get)
    }

    suspend fun stickers(ids: List<Long>): List<Sticker> {
        if (ids.isEmpty()) return emptyList()
        val result = MessageFeatures.stickers(fetch(MessageFeatures.ASSETS, MessageFeatures.assets(false, ids))).associateBy { it.id }
        return ids.mapNotNull(result::get)
    }

    suspend fun details(chat: Chat, message: ConversationMessage): List<Pair<String, String>> {
        val query = MessageFeatures.reactionBody(chat.id.toBigInteger(), message.id.toBigInteger(), null)
        val data = fetch(MessageFeatures.DETAILS, Value.Object(query.fields + ("count" to Value.Integer(100.toBigInteger()))))
        val rows = (data.fields["reactions"] as? Value.Array)?.values.orEmpty()
        return rows.take(100).mapNotNull {
            val f = (it as? Value.Object)?.fields ?: return@mapNotNull null
            val user = f["userId"].chatNumericId() ?: return@mapNotNull null
            val emoji = (f["reaction"] as? Value.Text)?.value?.takeIf { s -> s.length in 1..32 && s.none(Char::isISOControl) }
                ?: return@mapNotNull null
            user.toString() to emoji
        }
    }
}

// Offsets in message elements and Compose selections both refer to UTF-16 code units.
internal fun adjustMarks(old: String, text: String, marks: List<TextMark>): List<TextMark> {
    if (marks.isEmpty() || old == text) return marks
    val start = old.commonPrefixWith(text).length
    val suffix = old.drop(start).commonSuffixWith(text.drop(start)).length
    val end = old.length - suffix
    val delta = text.length - old.length
    return marks.mapNotNull { mark ->
        val updated = when {
            mark.end <= start -> mark
            mark.from >= end -> mark.copy(from = mark.from + delta)
            mark.type == "USER_MENTION" -> return@mapNotNull null
            mark.from >= start && mark.end <= end -> return@mapNotNull null
            else -> {
                val left = minOf(mark.from, start)
                val right = if (mark.end > end) mark.end + delta else start
                mark.copy(from = left, length = right - left)
            }
        }
        updated.takeIf { MessageFeatures.valid(text, it) }
    }
}

internal fun toggleMark(marks: List<TextMark>, selected: TextMark): List<TextMark> {
    val overlap = marks.filter { it.type == selected.type && it.from < selected.end && selected.from < it.end }
    val remove = overlap.any { it.from <= selected.from && it.end >= selected.end && it.url == selected.url }
    val result = marks.filterNot { it in overlap }.toMutableList()
    for (m in overlap) {
        if (m.from < selected.from) result += m.copy(length = selected.from - m.from)
        if (m.end > selected.end) result += m.copy(from = selected.end, length = m.end - selected.end)
    }
    if (!remove) result += selected
    return result.sortedBy { it.from }.takeIf { it.size <= 128 } ?: marks
}
