package mica.android

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

internal object AttachmentSelection {

    internal class Result(
        val attachments: List<OutgoingAttachment>,
        val rejected: Int
    )

    suspend fun prepare(
        context: Context,
        uris: List<Uri>,
        type: OutgoingAttachmentType,
        existing: List<OutgoingAttachment> = emptyList()
    ): Result = withContext(Dispatchers.IO) {

        val accepted =
            mutableListOf<OutgoingAttachment>()

        val knownUris = existing
            .map { it.uri }
            .toMutableSet()

        var totalSize = 0L

        for (attachment in existing) {
            totalSize += attachment.size ?: 0L
        }

        var rejected = 0

        for (uri in uris.distinct()) {

            if (
                existing.size + accepted.size >=
                    OutgoingAttachmentLimits.MAX_ATTACHMENTS
            ) {
                rejected++
                continue
            }

            if (!knownUris.add(uri)) {
                rejected++
                continue
            }

            val attachment = inspect(
                context,
                uri,
                type
            )

            if (attachment == null) {
                rejected++
                continue
            }

            val size = attachment.size ?: 0L

            if (
                size >
                    OutgoingAttachmentLimits.MAX_TOTAL_BYTES -
                    totalSize
            ) {
                rejected++
                continue
            }

            totalSize += size

            accepted.add(attachment)
        }

        Result(
            attachments = accepted,
            rejected = rejected
        )
    }

    private fun inspect(
        context: Context,
        uri: Uri,
        type: OutgoingAttachmentType
    ): OutgoingAttachment? {

        if (
            !uri.scheme.equals(
                "content",
                ignoreCase = true
            )
        ) return null

        if (type == OutgoingAttachmentType.Voice) return null
        val resolver = context.contentResolver

        try {

            var name: String? = null
            var size: Long? = null

            resolver.query(
                uri,
                arrayOf(
                    OpenableColumns.DISPLAY_NAME,
                    OpenableColumns.SIZE
                ),
                null,
                null,
                null
            )?.use { cursor ->

                if (cursor.moveToFirst()) {

                    val nameIndex =
                        cursor.getColumnIndex(
                            OpenableColumns.DISPLAY_NAME
                        )

                    val sizeIndex =
                        cursor.getColumnIndex(
                            OpenableColumns.SIZE
                        )

                    if (
                        nameIndex >= 0 &&
                        !cursor.isNull(nameIndex)
                    ) {
                        name = cursor.getString(nameIndex)
                    }

                    if (
                        sizeIndex >= 0 &&
                        !cursor.isNull(sizeIndex)
                    ) {
                        size = cursor.getLong(sizeIndex)
                            .takeIf { it >= 0 }
                    }
                }
            }

            val mime = resolver.getType(uri)
                ?.lowercase(Locale.ROOT)
                ?: "application/octet-stream"

            if (
                !OutgoingAttachmentLimits.acceptsSize(
                    type,
                    size
                )
            ) return null

            var width: Int? = null
            var height: Int? = null

            if (type == OutgoingAttachmentType.Photo) {

                if (
                    !OutgoingAttachmentLimits
                        .acceptsPhotoMimeType(mime)
                ) return null

                val options =
                    BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                    }

                val imageInput =
                    resolver.openInputStream(uri)
                        ?: return null

                imageInput.use { input ->

                    BitmapFactory.decodeStream(
                        input,
                        null,
                        options
                    )
                }

                if (
                    options.outWidth <= 0 ||
                    options.outHeight <= 0 ||
                    options.outWidth > 32768 ||
                    options.outHeight > 32768 ||
                    options.outWidth.toLong() *
                        options.outHeight.toLong() >
                        100_000_000L
                ) return null

                if (
                    options.outMimeType != mime
                ) return null

                width = options.outWidth
                height = options.outHeight

            } else if (type == OutgoingAttachmentType.Video) {
                if (mime != "video/mp4" || size == null) return null
                val metadata = android.media.MediaMetadataRetriever()
                try {
                    metadata.setDataSource(context, uri)
                    width = metadata.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                    height = metadata.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                    if (width == null || height == null || width !in 1..16384 || height !in 1..16384) return null
                } finally { metadata.release() }
            } else {
                // Verify that the URI is readable.
                resolver.openInputStream(uri)
                    ?.use { }
                    ?: return null
            }

            val safeName = sanitizeName(
                raw = name,
                mime = mime,
                type = type
            )

            return OutgoingAttachment(
                uri = uri,
                type = type,
                name = safeName,
                mimeType = mime,
                size = size,
                width = width,
                height = height
            )

        } catch (error: CancellationException) {

            throw error

        } catch (_: Exception) {

            NetDiagnostics.write(
                "ATTACHMENT_SELECTION REJECTED"
            )

            return null
        }
    }

    private fun sanitizeName(
        raw: String?,
        mime: String,
        type: OutgoingAttachmentType
    ): String {

        val cleaned = raw.orEmpty()
            .map { char ->

                if (
                    char == '/' ||
                    char == '\\' ||
                    char == ':' ||
                    Character.isISOControl(char) ||
                    Character.getType(char) ==
                        Character.FORMAT.toInt()
                ) {
                    '_'
                } else {
                    char
                }
            }
            .joinToString("")
            .trim()
            .trim('.')
            .take(
                OutgoingAttachmentLimits.MAX_NAME_LENGTH
            )
            .trimEnd('.')

        if (cleaned.isNotBlank()) {
            return cleaned
        }

        if (type == OutgoingAttachmentType.Photo) {

            val extension = when (mime) {
                "image/png" -> "png"
                "image/webp" -> "webp"
                else -> "jpg"
            }

            return "photo.$extension"
        }

        return "document"
    }
}