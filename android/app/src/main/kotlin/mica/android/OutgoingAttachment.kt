package mica.android

import android.net.Uri
import java.util.UUID

internal enum class OutgoingAttachmentType {
    Photo,
    Video,
    Voice,
    File
}

internal enum class OutgoingAttachmentStatus {
    Preparing,
    Ready,
    Uploading,
    Uploaded,
    Failed
}

internal class OutgoingAttachment(
    val id: String = UUID.randomUUID().toString(),
    val uri: Uri,
    val type: OutgoingAttachmentType,
    val name: String,
    val mimeType: String,
    val size: Long?,
    val width: Int? = null,
    val height: Int? = null,
    val status: OutgoingAttachmentStatus =
        OutgoingAttachmentStatus.Ready,
    val progress: Float? = null,
    val recording: VoiceDraft? = null
)

internal object OutgoingAttachmentLimits {

    const val MAX_ATTACHMENTS = 10

    const val MAX_PHOTO_BYTES =
        25L * 1024L * 1024L

    const val MAX_FILE_BYTES =
        512L * 1024L * 1024L

    const val MAX_TOTAL_BYTES =
        512L * 1024L * 1024L

    const val MAX_NAME_LENGTH = 255

    val supportedPhotoMimeTypes = setOf(
        "image/jpeg",
        "image/png",
        "image/webp"
    )

    fun acceptsSize(
        type: OutgoingAttachmentType,
        size: Long?
    ): Boolean {

        if (size == null) return true

        val limit = when (type) {
            OutgoingAttachmentType.Photo ->
                MAX_PHOTO_BYTES

            OutgoingAttachmentType.Video -> PlaybackSource.LIMIT
            OutgoingAttachmentType.Voice -> 16L * 1024 * 1024
            OutgoingAttachmentType.File -> MAX_FILE_BYTES
        }

        return size in 1L..limit
    }

    fun acceptsPhotoMimeType(
        mimeType: String
    ): Boolean {

        return mimeType.lowercase(
            java.util.Locale.ROOT
        ) in supportedPhotoMimeTypes
    }
}