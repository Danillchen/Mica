package mica.android

import mica.network.ChatList
import mica.network.chatNumericId
import mica.protocol.Packet
import mica.protocol.Value
import java.math.BigInteger

internal class ChatListEvents(
    private val ownId: BigInteger?
) {
    private val seen =
        LinkedHashSet<Pair<BigInteger, BigInteger>>()

    private fun remember(
        chatId: BigInteger,
        messageId: BigInteger
    ): Boolean {
        if (!seen.add(chatId to messageId)) return false

        if (seen.size > 4096) {
            seen.remove(seen.first())
        }

        return true
    }

    fun apply(
        chats: List<Chat>,
        packet: Packet,
        formatTime: (Long?) -> String
    ): List<Chat> {

        if (packet.command != 0 ||
            packet.opcode != 128
        ) return chats

        val root = packet.body as? Value.Object
            ?: return chats

        if ("error" in root.fields) return chats

        val message = when (
            val nested = root.fields["message"]
        ) {
            null -> root
            is Value.Object -> nested
            else -> return chats
        }

        val fields = message.fields

        val outerId = root.fields["chatId"]
        val innerId = fields["chatId"]

        val chatId = (outerId ?: innerId)
            .chatNumericId() ?: return chats

        if (innerId != null &&
            innerId.chatNumericId() != chatId
        ) return chats

        val messageId = fields["id"].chatNumericId()
            ?: return chats

        if (messageId.signum() <= 0) return chats

        val status =
            (fields["status"] as? Value.Text)?.value

        if (status == "REMOVED" ||
            status == "EDITED"
        ) return chats

        val time = (fields["time"] as? Value.Integer)
            ?.value
            ?.takeIf {
                it.signum() > 0 && it.bitLength() <= 63
            }
            ?.toLong() ?: return chats

        val index = chats.indexOfFirst {
            it.id == chatId.toString()
        }

        if (index < 0) {
            NetDiagnostics.write("CHAT_LIVE UNKNOWN_CHAT")
            return chats
        }

        val chat = chats[index]

        if (chat.lastMessageId == messageId.toString()) {
            return chats
        }

        val previousTime = chat.messageTime

        if (previousTime != null && time < previousTime) {
            return chats
        }

        if (previousTime == time) {
            val previousId = chat.lastMessageId
                ?.toBigIntegerOrNull()

            if (previousId == null ||
                messageId <= previousId
            ) return chats
        }

        if (!remember(chatId, messageId)) return chats

        val content =
            mica.network.MessageContentParser.parse(
                fields = fields,
                source = "CHAT_LIST"
            )

        val text = content.text
            ?.take(240)
            ?.let(ChatList::safeTitle)
            ?.takeIf { it.isNotBlank() }

        val hasAttachments =
            content.hasAttachments

        val preview = text ?: when {

            content.attachments.any {
                it is mica.network.ChatAttachment.File
            } -> "Файл"

            content.attachments.any {
                it is mica.network.ChatAttachment.Photo
            } -> "Фотография"

            content.attachments.any {
                it is mica.network.ChatAttachment.Video
            } -> "Видео"

            content.attachments.any { it is mica.network.ChatAttachment.Audio } -> "Голосовое сообщение"

            mica.network.ChatTools.pollIn(fields) != null -> "Опрос"
            mica.network.MessageFeatures.parse(fields).sticker != null -> "Стикер"
            hasAttachments -> "Вложение"

            content.link?.kind ==
                mica.network.MessageLinkKind.Forward ->
                "Пересланное сообщение"

            else -> null
        }

        val sender = fields["sender"].chatNumericId()

        val incoming = ownId != null &&
            sender != null &&
            sender != ownId

        val unread = if (incoming) {
            ((chat.unread ?: 0).toLong() + 1)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
        } else {
            chat.unread
        }

        val lowerBound = chat.unreadLowerBound ||
            (incoming && chat.unread == null)

        val pinChange = (fields["attaches"] as? Value.Array)?.values.orEmpty().take(32)
            .mapNotNull { (it as? Value.Object)?.fields }
            .firstOrNull { it["_type"] == Value.Text("CONTROL") && it["event"] in setOf(Value.Text("pin"), Value.Text("unpin")) }
        val pin = when (pinChange?.get("event")) {
            Value.Text("unpin") -> null
            Value.Text("pin") -> mica.network.ChatTools.pin(pinChange["pinnedMessage"]) ?: chat.pinnedMessage
            else -> chat.pinnedMessage
        }
        val updated = chat.copy(
            pinnedMessage = pin,
            preview = preview,
            time = formatTime(time),
            messageTime = time,
            lastMessageId = messageId.toString(),
            unread = unread,
            unreadLowerBound = lowerBound
        )

        return chats.toMutableList().apply {
            this[index] = updated
        }.sortedByDescending {
            it.messageTime ?: Long.MIN_VALUE
        }
    }
}