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
    val peerId: BigInteger? = null,
    val lastMessagePreview: String? = null,
    val lastMessageTime: Long? = null,
    val isSelf: Boolean = false,
    val avatarUrl: String? = null,
    val lastMessageId: BigInteger? = null,
    val pinnedMessage: MessagePin? = null,
    val members: Map<String, String> = emptyMap()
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

    internal fun contactAvatar(contact: Value): String? =
        contact.fields()["baseUrl"].text()
            ?: contact.fields()["baseRawUrl"].text()
            ?: contact.fields()["avatarUrl"].text()

    internal fun contactName(contact: Value): String? = (contact.fields()["names"].items() + contact)
        .mapNotNull { name ->
            val f = name.fields()
            val display = (f["name"].text() ?: f["displayName"].text())?.trim()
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
        val me = body.fields["profile"].fields()["contact"].fields()["id"].chatNumericId()
        val contacts = mutableMapOf<BigInteger, String>()
        val avatars = mutableMapOf<BigInteger, String>()
        for (contact in body.fields["contacts"].items()) {
            val id = contact.fields()["id"].chatNumericId() ?: continue
            contactAvatar(contact)?.let { avatars.putIfAbsent(id, it) }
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
            val last = f["lastMessage"].fields()
            val messageTime = last["time"].integer()
                ?.takeIf { it.signum() > 0 && it.bitLength() <= 63 }
                ?.toLong()

            val preview = when {
                last["status"].text() == "REMOVED" ->
                    "Сообщение удалено"
                else -> last["text"].text()
                    ?.take(240)
                    ?.let(::safeTitle)
                    ?.takeIf { it.isNotBlank() }
                    ?: if (ChatTools.pollIn(last) != null) "Опрос"
                    else if (MessageFeatures.parse(last).sticker != null) "Стикер"
                    else if (last["attaches"].items().any { it.fields()["_type"].text() == "VIDEO" }) "Видео"
                    else if (last["attaches"].items().any { it.fields()["_type"].text() in listOf("AUDIO", "VOICE") }) "Голосовое сообщение"
                    else if (last["attaches"].items().isNotEmpty())
                        "Вложение" else null
            }

            chats[id] = ChatSummary(id, title, kind,
                f["newMessages"].integer()?.takeIf { it.signum() >= 0 },
                f["lastEventTime"].integer()?.takeIf { it.signum() >= 0 },
                other, preview, messageTime, self,
                f["baseIconUrl"].text()
                    ?: other?.let { avatars[it] }
                    ?: f["baseRawIconUrl"].text(),
                last["id"].chatNumericId(), ChatTools.pin(f["pinnedMessage"]),
                if (kind == ChatKind.GROUP) ChatTools.members(f["participants"], contacts, me) else emptyMap())
        }
        return ChatSnapshot(ChatFieldState.PRESENT, chats.values.toList(), skipped)
    }

    // Remote titles are untrusted terminal text. Never print IDs, payloads or message bodies.
    internal fun safeTitle(title: String): String = title.map {
        if (Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() ||
            it == '\u2028' || it == '\u2029') ' ' else it
    }.joinToString("").trim()


}

internal fun Value?.chatNumericId(): BigInteger? = when (this) {
    is Value.Integer -> value
    is Value.Text -> value.takeIf { it.length <= 21 && it.matches(Regex("-?[0-9]+")) }?.toBigIntegerOrNull()
    else -> null
}
