package mica.android

import mica.network.ChatAttachment
import mica.network.MessageLinkInfo

internal enum class ConversationStatus {
    Loading,
    Ready,
    Error
}

internal data class ConversationMessage(
    val id: String,
    val senderId: String?,
    val time: Long?,
    val text: String?,
    val outgoing: Boolean,
    val removed: Boolean,
    val hasAttachments: Boolean,
    val attachments: List<ChatAttachment> = emptyList(),
    val link: MessageLinkInfo? = null,
    val edited: Boolean = false,
    val revision: Long? = null,
    val partial: Boolean = false,
    val preservesText: Boolean = false,
    val clientId: Long? = null,
    val extras: mica.network.MessageExtras = mica.network.MessageExtras()
)

internal data class ConversationState(
    val chat: Chat,
    val status: ConversationStatus = ConversationStatus.Loading,
    val messages: List<ConversationMessage> = emptyList(),
    val error: String? = null,
    val loadingOlder: Boolean = false,
    val refreshing: Boolean = false,
    val hasMore: Boolean = true,
    val olderError: Boolean = false,
    val draft: String = "",
    val sending: Boolean = false,
    val sendError: String? = null,
    val scrollToBottomVersion: Long = 0L,
    val sendUnconfirmed: Boolean = false,
    val reply: ConversationMessage? = null,
    val editing: ConversationMessage? = null,
    val marks: List<mica.network.TextMark> = emptyList(),
    val editOpening: Long = 0L
) {
    val activeEditOpening: Long? get() = editOpening.takeIf { editing != null }

    fun composerScope(generation: Long) = ConversationComposerScope(chat.id, generation, editing?.id, activeEditOpening)
}
