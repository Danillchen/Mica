package mica.android

import android.content.Context
import java.io.Closeable
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale

internal fun isPublicMediaAddress(address: InetAddress): Boolean {
    if (address !is Inet4Address || address.isAnyLocalAddress || address.isLoopbackAddress ||
        address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return false
    val ip = address.address
    val a = ip[0].toInt() and 255
    val b = ip[1].toInt() and 255
    val c = ip[2].toInt() and 255
    return a in 1..223 && !(a == 100 && b in 64..127) &&
        !(a == 192 && b == 0) && !(a == 192 && b == 88 && c == 99) &&
        !(a == 198 && b in 18..19) && !(a == 198 && b == 51 && c == 100) &&
        !(a == 203 && b == 0 && c == 113)
}

internal fun safeAttachmentDisplayName(value: String): String {
    val name = value
    .map { ch ->
        if (ch.isISOControl() || Character.getType(ch) == Character.FORMAT.toInt() ||
            ch in "/\\:*?\"<>|") '_' else ch
    }.joinToString("").trim(' ', '.').ifEmpty { "Вложение" }
    if (name.length <= 200) return name
    val extension = name.substringAfterLast('.', "").takeIf { it.length in 1..16 && it.all(Char::isLetterOrDigit) }
    val suffix = extension?.let { ".$it" }.orEmpty()
    val prefix = name.take(200 - suffix.length).trimEnd(' ', '.')
    return prefix.dropLastWhile { it.isHighSurrogate() } + suffix
}

internal fun canOpenAttachment(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase(Locale.ROOT) !in setOf(
        "apk", "apks", "xapk", "dex", "jar", "exe", "msi", "bat", "cmd", "com", "sh", "ps1", "js", "vbs", "scr", "so"
    )

internal class DocumentCacheQuota(
    private val directory: File,
    private val limit: Long,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private var reserved = 0L
    private var downloads = 0
    private val recentReaders = mutableMapOf<String, Long>()

    private fun files(): List<File> {
        if (directory.canonicalFile != directory.absoluteFile) return emptyList()
        return directory.listFiles().orEmpty().filter {
            it.isFile && it.canonicalFile == it.absoluteFile &&
                (it.extension == "part" || it.extension == "bin")
        }
    }

    private fun deletable(file: File): Boolean =
        recentReaders[file.name]?.let { it <= clock() } != false

    @Synchronized
    fun retain(file: File) {
        if (file.absoluteFile.parentFile != directory.absoluteFile || !file.isFile) return
        recentReaders.entries.removeIf { it.value <= clock() }
        recentReaders[file.name] = clock() + 15 * 60_000
    }

    @Synchronized
    fun reserve(bytes: Long): Closeable? {
        if (bytes !in 0..limit || directory.canonicalFile != directory.absoluteFile) return null
        val effective = bytes.coerceAtLeast(1)
        val entries = files()
        var total = entries.filter { it.extension == "bin" || downloads == 0 }.sumOf { it.length() }
        if (downloads == 0 && effective > limit - reserved - total) {
            for (file in entries.sortedBy { it.lastModified() }) {
                if (file.extension == "part" && downloads > 0 || !deletable(file)) continue
                val size = file.length()
                if (file.delete()) total -= size
                if (effective <= limit - reserved - total) break
            }
        }
        if (effective > limit - reserved - total) return null
        reserved += effective
        downloads++
        var closed = false
        return Closeable {
            synchronized(this) {
                if (!closed) {
                    downloads--
                    reserved -= effective
                    closed = true
                }
            }
        }
    }

    @Synchronized
    fun size(): Long = files().sumOf { it.length() }

    @Synchronized
    fun clear(force: Boolean = false): Boolean {
        if (downloads > 0) return false
        var all = true
        for (file in files()) {
            if ((!force && !deletable(file)) || !file.delete()) all = false
        }
        return all
    }
}

internal object MediaCache {
    private const val DOCUMENT_BUDGET = 1024L * 1024 * 1024
    private var current: DocumentCacheQuota? = null

    @Synchronized
    fun documents(context: Context): DocumentCacheQuota =
        current ?: DocumentCacheQuota(File(context.cacheDir.canonicalFile, "mica-attachments"),
            DOCUMENT_BUDGET).also { current = it }

    fun size(context: Context): Long = documents(context).size() + AvatarImages.diskBytes(context)

    fun clear(context: Context, accountReset: Boolean = false): Boolean {
        AvatarImages.clear(context)
        AttachmentImageLoader.clear()
        CompletedPlaybackOriginals.clear()
        OutgoingPhotoThumbnails.clear()
        return documents(context).clear(force = accountReset)
    }
}
