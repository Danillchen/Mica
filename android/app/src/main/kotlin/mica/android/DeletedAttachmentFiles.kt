package mica.android

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID

/**
 * Copies already completed, caller-identified document files only. Both directories must be app
 * private, and [archiveDirectory] must be a dedicated child of the app's no-backup directory.
 * The caller owns attachment metadata and should prune unreferenced copies after saving it.
 */
internal class DeletedAttachmentFiles(
    cacheDirectory: File,
    archiveDirectory: File,
    private val byteBudget: Long = DEFAULT_BYTE_BUDGET
) {
    private val cache = cacheDirectory.absoluteFile
    private val archive = archiveDirectory.absoluteFile

    init {
        require(byteBudget in 0..DEFAULT_BYTE_BUDGET)
        require(!cache.toPath().startsWith(archive.toPath()) && !archive.toPath().startsWith(cache.toPath()))
    }

    /** Returns an opaque generated filename, only after an exact-length atomic copy. */
    fun copyCompleted(source: File, expectedSize: Long): String? = locked(null) {
        val file = source.absoluteFile
        if (file.parentFile != cache || !completedName.matches(file.name) || !isDirectory(cache) ||
            !isRegularFile(file) || file.length() != expectedSize
        ) return@locked null

        writeCompleted(expectedSize, stillValid = { isRegularFile(file) && file.length() == expectedSize }) {
            Files.newInputStream(file.toPath(), NOFOLLOW_LINKS)
        }
    }

    /** Only for complete, already validated original media bytes, never thumbnails. */
    fun copyCompletedBytes(bytes: ByteArray): String? = locked(null) {
        if (bytes.isEmpty()) return@locked null
        writeCompleted(bytes.size.toLong()) { bytes.inputStream() }
    }

    private fun writeCompleted(
        expectedSize: Long,
        stillValid: () -> Boolean = { true },
        open: () -> InputStream
    ): String? {
        if (!eligibleSize(expectedSize) || !ensureArchive(create = true)) return null

        val entries = ownedEntries() ?: return null
        // Previous process termination can leave an unfinished copy. Never count that as complete.
        for (entry in entries) {
            if (tempName.matches(entry.name) && !deleteEntry(entry)) return null
        }
        val completed = entries.filter { archiveName.matches(it.name) }
        var remaining = byteBudget
        for (entry in completed) {
            if (!isRegularFile(entry)) continue
            val length = entry.length()
            if (length > remaining) return null
            remaining -= length
        }
        if (completed.size >= MAX_COPIES || expectedSize > remaining) return null

        val id = UUID.randomUUID().toString()
        val destination = File(archive, "deleted-$id.bin")
        val temporary = File(archive, "deleted-$id.tmp")
        if (Files.exists(destination.toPath(), NOFOLLOW_LINKS)) return null
        var ownsTemporary = false
        return try {
            open().use { input ->
                FileChannel.open(temporary.toPath(), CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { output ->
                    ownsTemporary = true
                    val sink = Channels.newOutputStream(output)
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        if (Thread.currentThread().isInterrupted) return null
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read > expectedSize - copied) return null
                        sink.write(buffer, 0, read)
                        copied += read
                    }
                    if (copied != expectedSize || !stillValid()) return null
                    output.force(true)
                }
            }
            if (Thread.currentThread().isInterrupted) return null
            Files.move(temporary.toPath(), destination.toPath(), ATOMIC_MOVE)
            ownsTemporary = false
            destination.name
        } finally {
            if (ownsTemporary) Files.deleteIfExists(temporary.toPath())
        }
    }

    fun resolve(filename: String, expectedSize: Long): File? = locked(null) {
        if (!isArchiveFilename(filename) || !eligibleSize(expectedSize) || !ensureArchive(create = false)) {
            return@locked null
        }
        File(archive, filename).takeIf { isRegularFile(it) && it.length() == expectedSize }
    }

    fun remove(filename: String): Boolean = locked(false) {
        if (!isArchiveFilename(filename)) return@locked false
        if (!Files.exists(archive.toPath(), NOFOLLOW_LINKS)) return@locked true
        ensureArchive(create = false) && deleteEntry(File(archive, filename))
    }

    fun prune(keep: Set<String>): Boolean = locked(false) {
        if (!Files.exists(archive.toPath(), NOFOLLOW_LINKS)) return@locked true
        if (!ensureArchive(create = false)) return@locked false
        val entries = ownedEntries() ?: return@locked false
        var complete = true
        for (entry in entries) {
            if (entry.name !in keep || tempName.matches(entry.name)) {
                if (!deleteEntry(entry)) complete = false
            }
        }
        complete
    }

    fun clear(): Boolean = prune(emptySet())

    private fun ensureArchive(create: Boolean): Boolean {
        val parent = archive.parentFile ?: return false
        if (!isDirectory(parent) || archive.canonicalFile != archive) return false
        if (!Files.exists(archive.toPath(), NOFOLLOW_LINKS) && create && !archive.mkdir()) return false
        return isDirectory(archive)
    }

    private fun ownedEntries(): List<File>? = archive.listFiles()?.filter {
        archiveName.matches(it.name) || tempName.matches(it.name)
    }

    private fun deleteEntry(file: File): Boolean {
        if (Files.isDirectory(file.toPath(), NOFOLLOW_LINKS)) return false
        Files.deleteIfExists(file.toPath())
        return true
    }

    private fun isDirectory(file: File): Boolean =
        file.canonicalFile == file && Files.isDirectory(file.toPath(), NOFOLLOW_LINKS)

    private fun isRegularFile(file: File): Boolean =
        file.canonicalFile == file && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)

    private fun <T> locked(fallback: T, block: () -> T): T = synchronized(lock) {
        try {
            block()
        } catch (_: IOException) {
            fallback
        } catch (_: SecurityException) {
            fallback
        } catch (_: UnsupportedOperationException) {
            fallback
        }
    }

    companion object {
        const val FILE_LIMIT_EXCLUSIVE = 10_000_000L
        const val DEFAULT_BYTE_BUDGET = 64_000_000L
        private const val MAX_COPIES = 128
        private const val UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
        private val completedName = Regex("$UUID_PATTERN\\.bin")
        private val archiveName = Regex("deleted-$UUID_PATTERN\\.bin")
        private val tempName = Regex("deleted-$UUID_PATTERN\\.tmp")
        private val lock = Any()

        fun eligibleSize(size: Long): Boolean = size in 0 until FILE_LIMIT_EXCLUSIVE
        fun isArchiveFilename(filename: String): Boolean = archiveName.matches(filename)
    }
}
