package mica.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal fun allowedAvatarUrl(value: String): URL? {
    if (value.length > 4096) return null

    val uri = runCatching { URI(value) }.getOrNull()
        ?: return null

    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    if (!uri.host.equals("i.oneme.ru", ignoreCase = true)) return null
    if (uri.userInfo != null) return null
    if (uri.port != -1 && uri.port != 443) return null
    if (uri.fragment != null) return null

    return runCatching { uri.toURL() }.getOrNull()
}

internal object AvatarImages {

    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val DISK_LIMIT = 32L * 1024 * 1024
    private const val TTL = 7L * 24 * 60 * 60 * 1000
    private const val TARGET_SIZE = 256

    private val permits = Semaphore(4)
    private val lock = Any()
    private var generation = 0L

    private data class Entry(
        val bitmap: Bitmap,
        val created: Long
    )

    private val memory = object : LruCache<String, Entry>(
        8 * 1024 * 1024
    ) {
        override fun sizeOf(key: String, value: Entry): Int =
            value.bitmap.allocationByteCount
    }

    private fun directory(context: Context): File =
        File(context.cacheDir, "avatars-v1")

    private fun key(address: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(address.toByteArray(Charsets.UTF_8))
            .joinToString("") {
                "%02x".format(it.toInt() and 0xff)
            }

    private fun fresh(created: Long): Boolean {
        val age = System.currentTimeMillis() - created
        return age in 0 until TTL
    }

    // LruCache.get is thread-safe. Do not acquire the disk lock or hash URLs on the UI thread.
    fun cached(address: String): Bitmap? = memory.get(address)?.takeIf { fresh(it.created) }?.bitmap

    private fun memoryEntry(key: String): Entry? {
        val entry = memory.get(key) ?: return null
        if (fresh(entry.created)) return entry
        memory.remove(key)
        return null
    }

    private fun diskEntry(dir: File, key: String): Entry? {
        val file = File(dir, "$key.png")

        if (!file.isFile) return null

        val created = file.lastModified()

        if (!fresh(created) ||
            file.length() !in 1L..MAX_BYTES.toLong()
        ) {
            file.delete()
            return null
        }

        val bitmap = runCatching {
            decode(file.readBytes())
        }.getOrNull()

        if (bitmap == null) {
            file.delete()
            return null
        }

        return Entry(bitmap, created)
    }

    private fun trimDisk(dir: File) {
        val files = dir.listFiles()?.filter {
            it.isFile && it.extension == "png"
        }.orEmpty()

        files.filterNot {
            fresh(it.lastModified())
        }.forEach { it.delete() }

        val remaining = files.filter { it.exists() }
            .sortedBy { it.lastModified() }

        var total = remaining.sumOf { it.length() }

        for (file in remaining) {
            if (total <= DISK_LIMIT) break

            val size = file.length()
            if (file.delete()) total -= size
        }
    }

    private fun saveDisk(
        dir: File,
        key: String,
        bitmap: Bitmap
    ) {
        if (!dir.exists() && !dir.mkdirs()) return

        val temp = File.createTempFile("avatar-", ".tmp", dir)

        try {
            val saved = temp.outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }

            if (saved && temp.length() <= MAX_BYTES) {
                temp.renameTo(File(dir, "$key.png"))
            }
        } finally {
            temp.delete()
            trimDisk(dir)
        }
    }

    internal fun diskBytes(context: Context): Long = synchronized(lock) {
        directory(context).listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() }
    }

    internal fun clear(context: Context) {
        synchronized(lock) {
            generation++
            memory.evictAll()
            val dir = directory(context)

            if (dir.exists() && !dir.deleteRecursively()) {
                NetDiagnostics.write("AVATAR_CACHE CLEAR_FAILED")
            } else {
                NetDiagnostics.write("AVATAR_CACHE CLEARED")
            }
        }
    }

    suspend fun load(
        context: Context,
        address: String
    ): Bitmap? = withContext(Dispatchers.IO) {

        val url = allowedAvatarUrl(address)
            ?: return@withContext null

        val key = key(address)
        val dir = directory(context)

        val epoch = synchronized(lock) { generation }

        permits.withPermit {
            currentCoroutineContext().ensureActive()

            val cached = synchronized(lock) {
                if (epoch != generation) {
                    null
                } else {
                    memoryEntry(address)?.also {
                        NetDiagnostics.write("AVATAR_CACHE MEMORY_HIT")
                    } ?: diskEntry(dir, key)?.also {
                        memory.put(address, it)
                        NetDiagnostics.write("AVATAR_CACHE DISK_HIT")
                    }
                }
            }

            if (cached != null) {
                return@withPermit cached.bitmap
            }

            if (synchronized(lock) { epoch != generation }) {
                return@withPermit null
            }

            val bitmap = try { download(url) } catch (_: OutOfMemoryError) { null }

            currentCoroutineContext().ensureActive()

            synchronized(lock) {
                if (epoch != generation) {
                    null
                } else if (bitmap != null) {
                    memory.put(
                        address,
                        Entry(bitmap, System.currentTimeMillis())
                    )

                    runCatching {
                        saveDisk(dir, key, bitmap)
                    }.onFailure {
                        NetDiagnostics.write("AVATAR_CACHE WRITE_FAILED")
                    }

                    NetDiagnostics.write("AVATAR_LOAD OK")
                    bitmap
                } else {
                    NetDiagnostics.write("AVATAR_LOAD FAILED")
                    null
                }
            }
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }

        BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size, bounds
        )

        if (bounds.outWidth !in 1..8192 ||
            bounds.outHeight !in 1..8192 ||
            bounds.outWidth.toLong() * bounds.outHeight > 32_000_000L
        ) return null

        var sample = 1

        while (
            maxOf(bounds.outWidth, bounds.outHeight) / sample
            > TARGET_SIZE
        ) {
            sample *= 2
        }

        return BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        )
    }

    private fun download(url: URL): Bitmap? {
        val connection = try {
            val addresses = java.net.InetAddress.getAllByName(url.host)
            if (addresses.isEmpty() || !addresses.all(::isPublicMediaAddress)) return null
            url.openConnection(java.net.Proxy.NO_PROXY) as HttpsURLConnection
        } catch (_: Exception) {
            return null
        }

        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 4000
            connection.readTimeout = 4000
            connection.useCaches = false
            connection.setRequestProperty("Accept", "image/*")

            if (connection.responseCode != 200) return null
            if (connection.contentLengthLong > MAX_BYTES) return null

            if (!connection.contentType.orEmpty()
                    .startsWith("image/", ignoreCase = true)
            ) return null

            val bytes = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                val deadline = System.nanoTime() + 8_000_000_000L

                while (true) {
                    if (System.nanoTime() > deadline) return null

                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_BYTES) return null

                    output.write(buffer, 0, count)
                }

                output.toByteArray()
            }

            return decode(bytes)

        } catch (_: Exception) {
            return null
        } finally {
            connection.disconnect()
        }
    }
}

@Composable
internal fun ChatAvatar(chat: Chat) {
    val accent = Palette.ink

    if (chat.isSelf) {
        Canvas(Modifier.size(25.dp)) {
            val bookmark = Path().apply {
                moveTo(size.width * 0.22f, size.height * 0.10f)
                lineTo(size.width * 0.78f, size.height * 0.10f)
                lineTo(size.width * 0.78f, size.height * 0.90f)
                lineTo(size.width * 0.50f, size.height * 0.68f)
                lineTo(size.width * 0.22f, size.height * 0.90f)
                close()
            }

            drawPath(
                path = bookmark,
                color = accent,
                style = Stroke(width = 2.dp.toPx())
            )
        }
        return
    }

    val context = LocalContext.current.applicationContext
    val address = chat.avatarUrl

    var bitmap by remember(address) {
        mutableStateOf(address?.let(AvatarImages::cached))
    }

    if (!address.isNullOrBlank() && bitmap == null) LaunchedEffect(address) {
        bitmap = AvatarImages.load(context, address)
    }

    val image = bitmap

    if (image != null) {
        Image(
            bitmap = image.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
    } else {
        BasicText(
            text = remember(chat.title) {
                chat.title.trim().split(' ').filter { it.isNotEmpty() }.take(2)
                    .joinToString("") { String(Character.toChars(it.codePointAt(0))) }.uppercase()
            },
            style = Type.body.copy(fontSize = 16.sp, color = accent),
            maxLines = 1
        )
    }
}