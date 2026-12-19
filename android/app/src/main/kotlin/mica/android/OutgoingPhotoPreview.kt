package mica.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal object OutgoingPhotoThumbnails {

    private const val TARGET_EDGE = 320

    private const val CACHE_BYTES =
        8 * 1024 * 1024

    private val permits = Semaphore(2)

    private val cache =
        object : LruCache<String, Bitmap>(
            CACHE_BYTES
        ) {

            override fun sizeOf(
                key: String,
                value: Bitmap
            ): Int {

                return value.allocationByteCount
            }
        }

    suspend fun load(
        context: Context,
        attachment: OutgoingAttachment
    ): Bitmap? {

        if (
            attachment.type !=
                OutgoingAttachmentType.Photo
        ) return null

        val key = attachment.id

        cache.get(key)?.let {
            return it
        }

        return permits.withPermit {

            cache.get(key)?.let {
                return@withPermit it
            }

            val bitmap = withContext(
                Dispatchers.IO
            ) {

                decode(
                    context = context,
                    uri = attachment.uri
                )
            }

            if (bitmap != null) {
                cache.put(key, bitmap)
            }

            bitmap
        }
    }

    fun remove(
        attachmentId: String
    ) {

        cache.remove(attachmentId)
    }

    fun clear() {

        cache.evictAll()
    }

    private fun decode(
        context: Context,
        uri: Uri
    ): Bitmap? {

        if (uri.scheme != "content") {
            return null
        }

        try {

            val resolver =
                context.contentResolver

            val bounds =
                BitmapFactory.Options().apply {

                    inJustDecodeBounds = true
                }

            val boundsInput =
                resolver.openInputStream(uri)
                    ?: return null

            boundsInput.use { input ->

                BitmapFactory.decodeStream(
                    input,
                    null,
                    bounds
                )
            }

            val width = bounds.outWidth
            val height = bounds.outHeight

            if (
                width <= 0 ||
                height <= 0 ||
                width > 32768 ||
                height > 32768 ||
                width.toLong() *
                    height.toLong() >
                    100_000_000L
            ) return null

            if (
                !OutgoingAttachmentLimits
                    .acceptsPhotoMimeType(
                        bounds.outMimeType ?: ""
                    )
            ) return null

            var sample = 1

            val longest =
                maxOf(width, height)

            while (
                longest / sample >
                    TARGET_EDGE * 2
            ) {

                sample *= 2
            }

            val options =
                BitmapFactory.Options().apply {

                    inSampleSize = sample

                    inPreferredConfig =
                        Bitmap.Config.ARGB_8888
                }

            val imageInput =
                resolver.openInputStream(uri)
                    ?: return null

            val decoded = imageInput.use {

                BitmapFactory.decodeStream(
                    it,
                    null,
                    options
                )
            } ?: return null

            val decodedEdge = maxOf(decoded.width, decoded.height)
            val thumbnail = if (decodedEdge > TARGET_EDGE) {
                val ratio = TARGET_EDGE.toFloat() / decodedEdge.toFloat()
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * ratio).toInt().coerceAtLeast(1),
                    (decoded.height * ratio).toInt().coerceAtLeast(1),
                    true
                ).also { if (it !== decoded) decoded.recycle() }
            } else decoded

            if (bounds.outMimeType != "image/jpeg") return thumbnail
            val orientation = PhotoOrientation.fromExif(
                try {
                    resolver.openInputStream(uri)?.use { input ->
                        ExifInterface(input).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                        )
                    } ?: ExifInterface.ORIENTATION_NORMAL
                } catch (_: java.io.IOException) {
                    ExifInterface.ORIENTATION_NORMAL
                } catch (_: IllegalArgumentException) {
                    ExifInterface.ORIENTATION_NORMAL
                } catch (_: SecurityException) {
                    ExifInterface.ORIENTATION_NORMAL
                }
            )
            if (orientation == PhotoOrientation()) return thumbnail
            val matrix = Matrix().apply {
                setRotate(orientation.rotation.toFloat())
                if (orientation.reflectX) postScale(-1f, 1f)
            }
            return Bitmap.createBitmap(
                thumbnail, 0, 0, thumbnail.width, thumbnail.height, matrix, true
            ).also { if (it !== thumbnail) thumbnail.recycle() }

        } catch (
            error: CancellationException
        ) {

            throw error

        } catch (_: Exception) {

            NetDiagnostics.write(
                "OUTGOING_PREVIEW FAILED"
            )

            return null
        }
    }
}

@Composable
internal fun OutgoingPhotoPreview(
    attachment: OutgoingAttachment,
    modifier: Modifier = Modifier
) {

    val context =
        LocalContext.current.applicationContext

    var bitmap by remember(attachment.id) {

        mutableStateOf<Bitmap?>(null)
    }

    var loading by remember(attachment.id) {

        mutableStateOf(true)
    }

    LaunchedEffect(attachment.id) {

        loading = true

        try {

            bitmap =
                OutgoingPhotoThumbnails.load(
                    context,
                    attachment
                )

        } finally {

            loading = false
        }
    }

    Box(
        modifier = modifier
            .size(76.dp)
            .clip(Metrics.shape)
            .background(Palette.panel),
        contentAlignment = Alignment.Center
    ) {

        val image = bitmap

        when {

            image != null -> {

                val preview = remember(image) {

                    image.asImageBitmap()
                }

                Image(
                    bitmap = preview,
                    contentDescription =
                        attachment.name,
                    modifier =
                        Modifier.fillMaxSize(),
                    contentScale =
                        ContentScale.Crop
                )
            }

            loading -> {

                MicaLoadingIndicator(
                    diameter = 24.dp
                )
            }

            else -> {

                BasicText(
                    text = "Фото",
                    style = uiStyle(
                        color =
                            Palette.muted,
                        fontSize = 12.sp
                    )
                )
            }
        }
    }
}