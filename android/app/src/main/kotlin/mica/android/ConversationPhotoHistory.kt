package mica.android

import mica.network.ChatAttachment

/** Only the currently visible, canonical history can authorize an album. Never reuse attachment URLs from a tap. */
internal class ConversationPhotoHistory(
    private val scope: ConversationPhotoViewerScope,
    private val interactive: Boolean,
    private val ready: Boolean,
    private val waiting: Boolean,
    private val rows: List<ConversationMessage>,
    private val archivedIds: Set<String>
) {
    fun canExport(id: String, item: ChatAttachment.Photo): Boolean {
        if (!interactive || !ready || id in archivedIds || item.exportUrl == null) return false
        val row = rows.singleOrNull { it.id == id } ?: return false
        return !row.removed && row.extras.sticker == null && row.extras.poll == null &&
            row.attachments.any { it is ChatAttachment.Photo && it.id == item.id && it.exportUrl == item.exportUrl }
    }

    fun resolve(viewer: ConversationPhotoViewerOpen) = viewer.resolve(
        currentScope = scope, interactive = interactive, ready = ready, waitingForHistory = waiting,
        rows = rows, archivedIds = archivedIds,
        messageId = ConversationMessage::id, removed = ConversationMessage::removed,
        photosOf = { message ->
            if (message.extras.sticker != null || message.extras.poll != null) emptyList()
            else conversationPhotoViewerPhotos(message.partial, message.attachments.filterIsInstance<ChatAttachment.Photo>())
        }, photoId = ChatAttachment.Photo::id
    )
}
