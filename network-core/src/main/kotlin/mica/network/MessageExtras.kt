package mica.network

import mica.protocol.Packet
import mica.protocol.Value
import java.math.BigInteger

internal data class ReactionSummary(
    val counts: Map<String, Int> = emptyMap(),
    val mine: String? = null
) {
    fun withMine(next: String?): ReactionSummary {
        if (next == mine) return this
        val updated = counts.toMutableMap()
        mine?.let {
            val count = updated[it] ?: 0
            if (count <= 1) updated.remove(it) else updated[it] = count - 1
        }
        next?.let { updated[it] = (updated[it] ?: 0).coerceAtMost(Int.MAX_VALUE - 1) + 1 }
        return ReactionSummary(updated, next)
    }
}

internal data class ReactionEvent(val chat: String, val id: String, val summary: ReactionSummary, val hasMine: Boolean)
internal data class Sticker(val id: Long, val url: String?, val setId: Long? = null, val tags: List<String> = emptyList())
internal data class StickerPack(val id: Long, val name: String, val ids: List<Long>)
internal data class StickerIndex(val sets: List<Long>, val recent: List<Long>, val marker: Long?, val favorites: Set<Long> = emptySet())
internal data class TextMark(val type: String, val from: Int, val length: Int, val url: String? = null, val entityId: Long? = null) {
    val end get() = from + length
}
internal data class MessageExtras(
    val reactions: ReactionSummary = ReactionSummary(),
    val sticker: Sticker? = null,
    val marks: List<TextMark> = emptyList(),
    val poll: ChatPoll? = null
)

internal object MessageFeatures {
    const val REACT = 178
    const val REMOVE = 179
    const val GET_REACTIONS = 180
    const val CHANGED = 155
    const val DETAILS = 181
    const val SECTION = 26
    const val SYNC = 27
    const val ASSETS = 28
    val styles = setOf("STRONG", "EMPHASIZED", "UNDERLINE", "STRIKETHROUGH", "MONOSPACED", "QUOTE", "HEADING")
    private fun Value?.fields() = (this as? Value.Object)?.fields.orEmpty()
    private fun Value?.text() = (this as? Value.Text)?.value
    private fun Value?.items() = (this as? Value.Array)?.values.orEmpty()
    private fun Value?.positive() = chatNumericId()?.takeIf { it.signum() > 0 && it.bitLength() <= 63 }?.toLong()
    private fun num(n: Long) = Value.Integer(n.toBigInteger())
    private fun Value?.ids() = items().take(500).mapNotNull { it.positive() }.distinct()
    private fun Value?.emoji() = text()?.takeIf { s ->
        s.length in 1..32 && s.none { it.isWhitespace() || it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
    }

    fun reactions(raw: Value?): ReactionSummary? {
        val f = raw.fields()
        if ("counters" !in f && "totalCount" !in f && "yourReaction" !in f) return null
        val counts = linkedMapOf<String, Int>()
        for (item in f["counters"].items().take(64)) {
            val row = item.fields()
            val emoji = row["reaction"].emoji() ?: continue
            val count = row["count"].positive()?.takeIf { it <= Int.MAX_VALUE } ?: continue
            counts[emoji] = count.toInt()
        }
        val mine = f["yourReaction"].emoji()
        if (mine != null) counts.putIfAbsent(mine, 1)
        return ReactionSummary(counts, mine)
    }

    fun event(packet: Packet): ReactionEvent? {
        if (packet.command != 0 || packet.opcode != CHANGED) return null
        val f = packet.body.fields()
        if ("error" in f) return null
        val chat = f["chatId"].chatNumericId() ?: return null
        val id = f["messageId"].chatNumericId()?.takeIf { it.signum() > 0 } ?: return null
        val info = f["reactionInfo"] ?: packet.body
        return ReactionEvent(chat.toString(), id.toString(), reactions(info) ?: return null,
            "yourReaction" in info.fields())
    }

    fun reactionBody(chat: BigInteger, id: BigInteger, emoji: String?) = Value.Object(buildMap {
        require(id.signum() > 0)
        put("chatId", Value.Integer(chat))
        put("messageId", Value.Integer(id))
        if (emoji != null) {
            require(Value.Text(emoji).emoji() != null)
            put("reaction", LocalContract.fields("reactionType" to Value.Text("EMOJI"), "id" to Value.Text(emoji)))
        }
    })

    fun stickerBody(id: Long): Value.Object {
        require(id > 0)
        return LocalContract.fields("_type" to Value.Text("STICKER"), "stickerId" to num(id))
    }

    private fun sticker(row: Map<String, Value>, id: Long) = Sticker(
        id, row["url"].text()?.takeIf { it.length <= 4096 && it.startsWith("https://") },
        row["setId"].positive(), row["tags"].items().take(20).mapNotNull { it.text()?.take(48) }
    )

    fun parse(f: Map<String, Value>): MessageExtras {
        if (f["status"].text() == "REMOVED") return MessageExtras()
        val sticker = f["attaches"].items().take(32).firstNotNullOfOrNull {
            val row = it.fields()
            if (row["_type"].text() == "STICKER") row["stickerId"].positive()?.let { id -> sticker(row, id) } else null
        }
        val text = f["text"].text().orEmpty()
        val marks = f["elements"].items().take(128).mapNotNull {
            val row = it.fields()
            val type = row["type"].text() ?: return@mapNotNull null
            val from = row["from"].chatNumericId()?.takeIf { n -> n.signum() >= 0 && n.bitLength() < 31 }?.toInt() ?: return@mapNotNull null
            val len = row["length"].positive()?.takeIf { n -> n <= text.length }?.toInt() ?: return@mapNotNull null
            val url = row["attributes"].fields()["url"].text()?.takeIf(::webLink)
            TextMark(type, from, len, url, row["entityId"].positive()).takeIf { mark -> valid(text, mark) }
        }
        return MessageExtras(reactions(f["reactionInfo"]) ?: ReactionSummary(), sticker, marks, ChatTools.pollIn(f))
    }

    fun webLink(url: String) = url.length <= 2048 && runCatching {
        val uri = java.net.URI(url)
        uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null
    }.getOrDefault(false)

    fun valid(text: String, mark: TextMark): Boolean {
        if (mark.from < 0 || mark.length <= 0 || mark.length > text.length - mark.from) return false
        if (text[mark.from].isLowSurrogate() || text[mark.end - 1].isHighSurrogate()) return false
        return mark.type in styles || (mark.type == "USER_MENTION" && (mark.entityId ?: 0L) > 0L) ||
            (mark.type == "LINK" && mark.url?.let(::webLink) == true)
    }

    fun elements(text: String, marks: List<TextMark>): Value.Array {
        require(marks.size <= 128)
        return Value.Array(marks.map { mark ->
            require(valid(text, mark))
            Value.Object(buildMap {
                put("type", Value.Text(mark.type))
                put("from", num(mark.from.toLong()))
                put("length", num(mark.length.toLong()))
                if (mark.type == "USER_MENTION") put("entityId", num(requireNotNull(mark.entityId)))
                if (mark.type == "LINK") put("attributes", LocalContract.fields("url" to Value.Text(requireNotNull(mark.url))))
            })
        })
    }

    fun sync(favorites: Boolean) = LocalContract.fields(
        "type" to Value.Text(if (favorites) "FAVORITE_STICKER" else "STICKER"), "sync" to num(0)
    )
    fun assets(sets: Boolean, ids: List<Long>): Value.Object {
        require(ids.size in 1..100 && ids.all { it > 0 })
        return LocalContract.fields("type" to Value.Text(if (sets) "STICKER_SET" else "STICKER"),
            "ids" to Value.Array(ids.map(::num)))
    }
    fun index(raw: Value?): StickerIndex {
        val sections = raw.fields()["sections"].items().take(24).map { it.fields() } + listOf(raw.fields())
        val sets = sections.flatMap { it["stickerSets"].ids() }.distinct().take(500)
        val recent = sections.flatMap { it["recentsList"].items().take(100) }.mapNotNull {
            val row = it.fields()
            if (row["type"].text() == "STICKER") (row["stickerId"] ?: row["id"]).positive() else null
        }.distinct()
        val marker = sections.firstOrNull { it["id"].text() == "NEW_STICKER_SETS" }?.get("marker") ?: raw.fields()["marker"]
        return StickerIndex(sets, recent, marker.positive())
    }
    fun packs(raw: Value?) = raw.fields()["stickerSets"].items().take(100).mapNotNull {
        val row = it.fields()
        val id = row["id"].positive() ?: return@mapNotNull null
        StickerPack(id, row["name"].text()?.take(80)?.takeIf(String::isNotBlank) ?: "Набор #$id", row["stickers"].ids())
    }
    fun stickers(raw: Value?) = raw.fields()["stickers"].items().take(100).mapNotNull {
        val row = it.fields()
        sticker(row, row["id"].positive() ?: return@mapNotNull null)
    }
}
