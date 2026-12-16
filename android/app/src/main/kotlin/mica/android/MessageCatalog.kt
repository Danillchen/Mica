package mica.android

import kotlinx.coroutines.CancellationException
import mica.network.*
import mica.protocol.Value

internal class MessageCatalog(private val fetch: suspend (Int, Value.Object) -> Value.Object) {
    suspend fun index(): StickerIndex {
        val normal = MessageFeatures.index(fetch(MessageFeatures.SYNC, MessageFeatures.sync(false)))
        val favorites = try {
            MessageFeatures.index(fetch(MessageFeatures.SYNC, MessageFeatures.sync(true)))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null }
        return normal.copy(sets = (favorites?.sets.orEmpty() + normal.sets).distinct())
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
