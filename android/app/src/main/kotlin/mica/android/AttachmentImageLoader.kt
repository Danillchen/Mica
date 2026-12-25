package mica.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Inet6Address
import java.net.URI
import javax.net.ssl.HttpsURLConnection

internal object AttachmentImageLoader {

    private const val MAX_DOWNLOAD =
        15 * 1024 * 1024

    private const val MAX_CACHE =
        24 * 1024 * 1024

    private const val MAX_IMAGE_SIDE = 1280

    private const val MAX_SOURCE_SIDE = 32768

    private const val MAX_SOURCE_PIXELS =
        100_000_000L

    private val transfers = ImageTransfers(2)
    private val epoch = java.util.concurrent.atomic.AtomicLong()
    private val cacheLock = Any()
    private val completedOriginals = CompletedPhotoOriginals()

    private val cache =
        object : LruCache<String, Bitmap>(
            MAX_CACHE
        ) {
            override fun sizeOf(
                key: String,
                value: Bitmap
            ): Int = value.allocationByteCount
        }

    private val allowedMimeTypes = setOf(
        "image/jpeg",
        "image/png",
        "image/webp"
    )

    fun cached(url: String): Bitmap? =
        cache.get(url)

    fun setOriginalRetentionEnabled(enabled: Boolean) = completedOriginals.setEnabled(enabled)
    fun clearCompletedOriginals() = completedOriginals.clear()
    fun completedOriginal(url: String): ByteArray? = try {
        completedOriginals.get(url)
    } catch (_: OutOfMemoryError) {
        clearCompletedOriginals()
        null
    }

    fun clear() {
        synchronized(cacheLock) {
            epoch.incrementAndGet()
            cache.evictAll()
            clearCompletedOriginals()
        }
    }

    suspend fun load(url: String, retainOriginal: Boolean = false): Bitmap? {

        cached(url)?.let {
            return it
        }

        val generation = epoch.get()
        val originalToken = if (retainOriginal) completedOriginals.begin() else null
        return transfers.withPermit(url) {
            if (generation != epoch.get()) return@withPermit null
            cached(url)?.let {
                return@withPermit it
            }

            try {

                runInterruptible(Dispatchers.IO) {

                    val bytes = download(url)
                        ?: return@runInterruptible null

                    val bitmap = decode(bytes)
                        ?: return@runInterruptible null

                    synchronized(cacheLock) {
                        if (generation == epoch.get()) {
                            cache.put(url, bitmap)
                            if (originalToken != null && !Thread.currentThread().isInterrupted) {
                                try {
                                    completedOriginals.complete(originalToken, url, bytes)
                                } catch (_: OutOfMemoryError) {
                                    // Optional retention must not cause a successful decode to fail.
                                    clearCompletedOriginals()
                                }
                            }
                        }
                    }

                    bitmap
                }

            } catch (error: CancellationException) {
                throw error

            } catch (_: Exception) {
                null

            } catch (_: OutOfMemoryError) {
                clear()
                null
            }
        }
    }

    private fun isPublicAddress(
        address: InetAddress
    ): Boolean {

        if (
            address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) return false

        val bytes = address.address

        if (address is Inet6Address) {

            val first =
                bytes[0].toInt() and 0xff

            if ((first and 0xfe) == 0xfc) {
                return false
            }

            // Temporarily reject IPv6 addresses.
            // IPv6 support requires separate validation.
            return false
        }

        if (bytes.size != 4) return false

        val a = bytes[0].toInt() and 0xff
        val b = bytes[1].toInt() and 0xff

        if (
            a == 0 ||
            a == 10 ||
            a == 127 ||
            a >= 224 ||
            (a == 100 && b in 64..127) ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 192 && b == 0) ||
            (a == 198 && b in 18..19)
        ) return false

        return true
    }

    private fun validateUrl(
        raw: String
    ): URI? {

        if (
            raw.length > 8192 ||
            raw.any {
                Character.isISOControl(it)
            }
        ) return null

        val uri = URI(raw)

        if (
            !uri.scheme.equals(
                "https",
                ignoreCase = true
            ) ||
            uri.host.isNullOrBlank() ||
            uri.rawUserInfo != null ||
            uri.rawFragment != null ||
            uri.port !in listOf(-1, 443)
        ) return null

        // Exact host allowlist. No wildcard domains.

        if (
            !uri.host.equals("i.oneme.ru", ignoreCase = true) &&
            !uri.host.equals("iv.okcdn.ru", ignoreCase = true)
        ) return null

        val addresses =
            InetAddress.getAllByName(uri.host)

        if (
            addresses.isEmpty() ||
            addresses.any {
                !isPublicAddress(it)
            }
        ) return null

        return uri
    }

    private fun download(
        rawUrl: String
    ): ByteArray? {

        val uri = validateUrl(rawUrl)
            ?: return null

        val connection =
            uri.toURL().openConnection(java.net.Proxy.NO_PROXY)
                as? HttpsURLConnection
                ?: return null

        try {

            connection.apply {

                setRequestProperty("User-Agent", MIMP_MEDIA_AGENT)
                requestMethod = "GET"

                instanceFollowRedirects = false

                connectTimeout = 10000
                readTimeout = 15000

                useCaches = false

                setRequestProperty(
                    "Accept",
                    "image/jpeg,image/png,image/webp"
                )

                setRequestProperty(
                    "Accept-Encoding",
                    "identity"
                )
            }

            if (connection.responseCode != 200) {
                return null
            }

            val type = connection.contentType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase()

            if (type !in allowedMimeTypes) {
                return null
            }

            val length =
                connection.contentLengthLong

            if (length > MAX_DOWNLOAD) {
                return null
            }

            connection.inputStream.use { input ->

                val output =
                    ByteArrayOutputStream()

                val buffer = ByteArray(8192)

                var total = 0

                while (true) {

                    if (
                        Thread.currentThread()
                            .isInterrupted
                    ) {
                        throw InterruptedException()
                    }

                    val count = input.read(buffer)

                    if (count < 0) break

                    total += count

                    if (total > MAX_DOWNLOAD) {
                        return null
                    }

                    output.write(
                        buffer,
                        0,
                        count
                    )
                }

                return output.toByteArray()
            }

        } finally {
            connection.disconnect()
        }
    }

    /** Reuse already validated original bytes when available. Never re-encode a thumbnail as the original. */
    suspend fun exportPhoto(url: String): PhotoExport? {
        val generation = epoch.get()
        return transfers.withPermit(url) {
            if (generation != epoch.get()) return@withPermit null
            try {
                runInterruptible(Dispatchers.IO) {
                    val bytes = completedOriginal(url) ?: download(url) ?: return@runInterruptible null
                    val bounds = imageBounds(bytes) ?: return@runInterruptible null
                    if (generation != epoch.get()) return@runInterruptible null
                    PhotoExport.fromImage(bytes, bounds.outMimeType?.lowercase())
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }

    private fun imageBounds(bytes: ByteArray): BitmapFactory.Options? {

        val bounds =
            BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }

        BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            bounds
        )

        val width = bounds.outWidth
        val height = bounds.outHeight

        if (
            width <= 0 ||
            height <= 0 ||
            width > MAX_SOURCE_SIDE ||
            height > MAX_SOURCE_SIDE ||
            width.toLong() * height >
                MAX_SOURCE_PIXELS
        ) return null

        if (
            bounds.outMimeType?.lowercase()
                !in allowedMimeTypes
        ) return null

        return bounds
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = imageBounds(bytes) ?: return null
        val width = bounds.outWidth
        val height = bounds.outHeight
        var sampleSize = 1

        while (
            maxOf(width, height).toLong() >
                MAX_IMAGE_SIDE.toLong() * sampleSize
        ) {
            sampleSize *= 2
        }

        val options =
            BitmapFactory.Options().apply {

                inSampleSize = sampleSize

                inPreferredConfig =
                    Bitmap.Config.ARGB_8888
            }

        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val orientation = PhotoOrientation.forPreview(bounds.outMimeType, Build.VERSION.SDK_INT) {
            bytes.inputStream().use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }
        return bitmap.orientDecodedPhoto(orientation)
    }
}

/** Only use on a fresh decode, before the bitmap is published to the cache or UI. */
internal fun Bitmap.orientDecodedPhoto(orientation: PhotoOrientation): Bitmap {
    if (orientation.rotation == 0 && !orientation.reflectX) return this
    val matrix = Matrix().apply {
        setRotate(orientation.rotation.toFloat())
        if (orientation.reflectX) postScale(-1f, 1f)
    }
    return Bitmap.createBitmap(this, 0, 0, width, height, matrix, true).also { if (it !== this) recycle() }
}
