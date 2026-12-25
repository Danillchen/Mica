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
import androidx.compose.ui.draw.clip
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private const val TARGET_SIZE = 192

    private val permits = Semaphore(4)
    private val lock = Any()
    @Volatile private var generation = 0L
    private val slots = Array(48) { Mutex() }
    private val failureUntil = LruCache<String, Long>(128)
    private val diskReads = Semaphore(3)
    internal val diskHits = java.util.concurrent.atomic.AtomicInteger()
    internal val requests = java.util.concurrent.atomic.AtomicInteger()

    private data class Entry(
        val bitmap: Bitmap,
        val created: Long
    )

    private val memory = object : LruCache<String, Entry>(
        16 * 1024 * 1024
    ) {
        override fun sizeOf(key: String, value: Entry): Int =
            value.bitmap.allocationByteCount
    }

    private fun directory(context: Context): File =
        File(context.cacheDir, "avatars-v1")

    private fun key(address: String): String {
        val hex = "0123456789abcdef"
        val bytes = MessageDigest.getInstance("SHA-256").digest(address.toByteArray(Charsets.UTF_8))
        return buildString(bytes.size * 2) {
            for (byte in bytes) {
                val value = byte.toInt() and 255
                append(hex[value ushr 4])
                append(hex[value and 15])
            }
        }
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
        bitmap: Bitmap,
        epoch: Long
    ) {
        if (!dir.exists() && !dir.mkdirs()) return

        val temp = File.createTempFile("avatar-", ".tmp", dir)

        try {
            val saved = temp.outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }

            synchronized(lock) {
                if (epoch == generation && saved && temp.length() <= MAX_BYTES &&
                    temp.renameTo(File(dir, "$key.png"))) trimDisk(dir)
            }
        } finally {
            temp.delete()
        }
    }

    internal fun diskBytes(context: Context): Long = synchronized(lock) {
        directory(context).listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() }
    }

    internal fun clear(context: Context) {
        synchronized(lock) {
            generation++
            memory.evictAll()
            failureUntil.evictAll()
            val dir = directory(context)

            if (dir.exists() && !dir.deleteRecursively()) {
                NetDiagnostics.write("AVATAR_CACHE CLEAR_FAILED")
            } else {
                NetDiagnostics.write("AVATAR_CACHE CLEARED")
            }
        }
    }

    // Preheat only existing files. Prefetching the list must not request off-screen photos.
    suspend fun warm(context: Context, chats: List<Chat>) = withContext(Dispatchers.IO) {
        val epoch = generation
        for (chat in chats.take(18)) {
            if (epoch != generation) break
            val url = chat.avatarUrl ?: continue
            if (cached(url) == null && allowedAvatarUrl(url) != null)
                restore(directory(context), key(url), url, epoch)
        }
    }

    private suspend fun restore(dir: File, key: String, address: String, epoch: Long): Bitmap? {
        val entry = diskReads.withPermit {
            try { diskEntry(dir, key) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
        } ?: return null
        return synchronized(lock) {
            if (epoch != generation) null else {
                diskHits.incrementAndGet()
                memory.put(address, entry)
                entry.bitmap
            }
        }
    }

    suspend fun load(context: Context, address: String): Bitmap? {
        cached(address)?.let { return it }
        val epoch = generation
        return withContext(Dispatchers.IO) {
            val url = allowedAvatarUrl(address) ?: return@withContext null
            // Serialize identical URLs, while unrelated disk reads can pass a slow network download.
            slots[(address.hashCode() and Int.MAX_VALUE) % slots.size].withLock {
                if (generation != epoch) return@withLock null
                memoryEntry(address)?.let { return@withLock it.bitmap }
                if ((failureUntil.get(address) ?: 0) > android.os.SystemClock.elapsedRealtime()) return@withLock null
                val dir = directory(context)
                val key = key(address)
                restore(dir, key, address, epoch)?.let { return@withLock it }
                val image = permits.withPermit {
                    currentCoroutineContext().ensureActive()
                    if (generation != epoch) return@withPermit null
                    requests.incrementAndGet()
                    try { download(url) } catch (_: OutOfMemoryError) { null }
                }
                synchronized(lock) {
                    if (generation != epoch) return@withLock null
                    if (image == null) {
                        failureUntil.put(address, android.os.SystemClock.elapsedRealtime() + 30_000L)
                        return@withLock null
                    }
                    memory.put(address, Entry(image, System.currentTimeMillis()))
                }
                runCatching { saveDisk(dir, key, checkNotNull(image), epoch) }.onFailure {
                    NetDiagnostics.write("AVATAR_CACHE WRITE_FAILED")
                }
                image.takeIf { generation == epoch }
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
            connection.setRequestProperty("User-Agent", MIMP_MEDIA_AGENT)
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

    ProfilePicture(chat.title, chat.avatarUrl)
}

@Composable
internal fun ProfilePicture(title: String, address: String?, small: Boolean = false) {
    val context = LocalContext.current.applicationContext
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
            modifier = if (small) Modifier.fillMaxSize().clip(Metrics.pill) else Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
    } else {
        BasicText(
            text = remember(title) {
                title.trim().split(' ').filter { it.isNotEmpty() }.take(2)
                    .joinToString("") { String(Character.toChars(it.codePointAt(0))) }.uppercase()
            },
            style = Type.body.copy(fontSize = if (small) 12.sp else 16.sp, color = Palette.ink),
            maxLines = 1
        )
    }
}