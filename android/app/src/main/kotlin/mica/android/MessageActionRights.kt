package mica.android

import mica.network.ChatAttachment
import mica.network.ChatKind
import mica.network.MessageLinkInfo
import mica.network.MessageLinkKind

internal fun Chat.canWriteMessages() = kind == ChatKind.DIALOG || kind == ChatKind.GROUP

internal data class MessageActionRights(
    val reply: Boolean = false,
    val copy: Boolean = false,
    val forward: Boolean = false,
    val edit: Boolean = false,
    val delete: Boolean = false,
    val deleteForEveryone: Boolean = false,
    val select: Boolean = false
)

internal fun messageActionRights(chat: Chat, message: ConversationMessage): MessageActionRights {
    if (message.removed) return MessageActionRights()
    val writable = chat.canWriteMessages()
    val text = !message.text.isNullOrBlank()
    val owned = writable && message.outgoing
    return MessageActionRights(writable, text, text || message.hasAttachments ||
        message.link?.kind == MessageLinkKind.Forward, owned && message.extras.sticker == null && message.extras.poll == null && (text || message.hasAttachments),
        writable, owned, true)
}

internal fun ConversationMessage.quoteText(): String = text?.takeIf { it.isNotBlank() }?.take(240)
    ?: when {
        attachments.any { it is ChatAttachment.Photo } -> "Фотография"
        attachments.any { it is ChatAttachment.File } -> "Документ"
        attachments.any { it is ChatAttachment.Audio } -> "Голосовое сообщение"
        attachments.any { it is ChatAttachment.Video } -> "Видео"
        extras.poll != null -> "Опрос: ${extras.poll.title}"
        extras.sticker != null -> "Стикер"
        hasAttachments -> "Вложение"
        else -> "Сообщение"
    }

internal fun ConversationMessage.replyLink(chat: Chat) = MessageLinkInfo(
    kind = MessageLinkKind.Reply,
    chatId = chat.id.toBigIntegerOrNull(),
    messageId = id.toBigIntegerOrNull(),
    senderId = senderId?.toBigIntegerOrNull(),
    sourceName = when {
        outgoing -> "Вы"
        chat.kind == ChatKind.DIALOG -> chat.title
        else -> chat.members[senderId]?.takeIf(String::isNotBlank)
    },
    previewText = quoteText()
)
