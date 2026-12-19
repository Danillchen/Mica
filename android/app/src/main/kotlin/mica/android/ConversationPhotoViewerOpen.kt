package mica.android

import java.math.BigInteger

private const val MAX_SAVED_ALBUM_PHOTOS = 32

internal data class ConversationPhotoViewerScope(
    val processId: String,
    val ownerId: String?,
    val chatId: String,
    val conversationOpening: Long
) {
    val canRestore: Boolean get() = processId.isNotBlank() && !ownerId.isNullOrBlank() && chatId.isNotBlank() && conversationOpening > 0

    fun savedIdentity(): List<String>? = if (canRestore) listOf(
        "conversation-photo-viewer-v1", processId, checkNotNull(ownerId), chatId, conversationOpening.toString()
    ) else null
}

internal data class ConversationPhotoViewerOpen(
    val scope: ConversationPhotoViewerScope,
    val album: PhotoAlbumIdentity,
    val initialIndex: Int,
    val opening: Long
)

internal sealed interface ConversationPhotoViewerResolution<out P> {
    data class Show<P>(val photos: List<P>) : ConversationPhotoViewerResolution<P>
    data object Wait : ConversationPhotoViewerResolution<Nothing>
    data object Dismiss : ConversationPhotoViewerResolution<Nothing>
}

/** A partial edit can carry explicit photos; an empty projection cannot verify the previous album. */
internal fun <P> conversationPhotoViewerPhotos(partial: Boolean, currentPhotos: List<P>): List<P>? =
    currentPhotos.takeUnless { partial && it.isEmpty() }

/** Use only the current chat's canonical rows, independently of whether a lazy row is composed. */
internal fun <R, P> ConversationPhotoViewerOpen.resolve(
    currentScope: ConversationPhotoViewerScope,
    interactive: Boolean,
    ready: Boolean,
    waitingForHistory: Boolean,
    rows: List<R>,
    archivedIds: Set<String>,
    messageId: (R) -> String,
    removed: (R) -> Boolean,
    photosOf: (R) -> List<P>?,
    photoId: (P) -> BigInteger
): ConversationPhotoViewerResolution<P> {
    if (!interactive || scope != currentScope || album.messageId in archivedIds) return ConversationPhotoViewerResolution.Dismiss
    val matching = rows.filter { messageId(it) == album.messageId }
    if (matching.any(removed)) return ConversationPhotoViewerResolution.Dismiss
    val unavailable = if (waitingForHistory) ConversationPhotoViewerResolution.Wait else ConversationPhotoViewerResolution.Dismiss
    if (!ready) return unavailable
    val photos = matching.singleOrNull()?.let(photosOf) ?: return unavailable
    return if (initialIndex in photos.indices && photos.map(photoId) == album.orderedIds)
        ConversationPhotoViewerResolution.Show(photos) else ConversationPhotoViewerResolution.Dismiss
}

/** Holds at most one open viewer. Explicitly closed viewers are never saved. */
@ConsistentCopyVisibility
internal data class ConversationPhotoViewerSlot private constructor(
    private val lastOpening: Long,
    val open: ConversationPhotoViewerOpen?
) {
    fun opening(
        scope: ConversationPhotoViewerScope,
        album: PhotoAlbumIdentity,
        index: Int
    ): ConversationPhotoViewerSlot {
        if (index !in album.orderedIds.indices) return this
        val opening = if (lastOpening == Long.MAX_VALUE) 1L else lastOpening + 1
        return ConversationPhotoViewerSlot(opening, ConversationPhotoViewerOpen(scope, album, index, opening))
    }

    fun close(expected: ConversationPhotoViewerOpen): ConversationPhotoViewerSlot =
        if (open === expected) copy(open = null) else this

    fun save(scope: ConversationPhotoViewerScope): List<String> {
        val opened = open?.takeIf { it.scope == scope } ?: return emptyList()
        val identity = scope.savedIdentity() ?: return emptyList()
        return identity + opened.opening.toString() + opened.album.saveOpenPhoto(opened.initialIndex)
    }

    companion object {
        val Empty = ConversationPhotoViewerSlot(0, null)

        fun restore(scope: ConversationPhotoViewerScope, saved: List<String>): ConversationPhotoViewerSlot? {
            val identity = scope.savedIdentity() ?: return null
            val offset = identity.size
            if (saved.size !in (offset + 4)..(offset + 3 + MAX_SAVED_ALBUM_PHOTOS) || saved.take(offset) != identity) return null
            val opening = saved[offset].toLongOrNull()?.takeIf { it > 0 } ?: return null
            val albumParts = saved.drop(offset + 1)
            val messageId = albumParts[0].takeIf(String::isNotBlank) ?: return null
            val photoIds = albumParts.drop(2).map {
                it.takeIf { value -> value.length in 1..20 }?.toBigIntegerOrNull()?.takeIf { id -> id.signum() > 0 && id.bitLength() <= 64 }
                    ?: return null
            }
            val album = PhotoAlbumIdentity(messageId, photoIds)
            val index = album.restoreOpenPhoto(albumParts) ?: return null
            return ConversationPhotoViewerSlot(opening, ConversationPhotoViewerOpen(scope, album, index, opening))
        }
    }
}
