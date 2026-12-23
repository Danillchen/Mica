package mica.android

import java.io.File
import java.io.OutputStream

/** Main-thread, same-process state for one document picker and its resulting write. */
internal class AttachmentExportRequest<T> {
    class Ticket<T> internal constructor(val source: T, val sessionEpoch: Long) {
        internal val marker = Any()
    }

    // Keep an outstanding marker, but not the source, after an account reset. An untagged result
    // from that picker must be consumed before a new source can be associated with the launcher.
    private var outstanding: Any? = null
    private var pending: Ticket<T>? = null
    private var writing: Ticket<T>? = null
    private var writeInvalidated = false

    val busy: Boolean get() = outstanding != null || writing != null

    fun keepsSession(sessionEpoch: Long?): Boolean = sessionEpoch != null &&
        (pending?.sessionEpoch == sessionEpoch || (writing?.sessionEpoch == sessionEpoch && !writeInvalidated))

    fun begin(source: T, sessionEpoch: Long): Ticket<T>? {
        if (busy) return null
        return Ticket(source, sessionEpoch).also {
            pending = it
            outstanding = it.marker
        }
    }

    fun launchFailed(ticket: Ticket<T>) {
        if (outstanding !== ticket.marker) return
        outstanding = null
        pending = null
    }

    fun complete(sessionEpoch: Long?, hasDestination: Boolean): Ticket<T>? {
        if (outstanding == null) return null
        val source = pending
        outstanding = null
        pending = null
        if (source == null || !hasDestination || source.sessionEpoch != sessionEpoch) return null
        writing = source
        writeInvalidated = false
        return source
    }

    /** Returns true once when a running writer must be canceled. */
    fun invalidate(sessionEpoch: Long?): Boolean {
        if (pending?.sessionEpoch != sessionEpoch) pending = null
        val current = writing ?: return false
        if (writeInvalidated || current.sessionEpoch == sessionEpoch) return false
        writeInvalidated = true
        return true
    }

    fun finish(ticket: Ticket<T>) {
        if (writing !== ticket) return
        writing = null
        writeInvalidated = false
    }
}

/** Export only the checked cache file to the caller's explicit destination. */
internal fun copyAttachmentExport(
    cacheDir: File,
    source: File,
    size: Long,
    verifyActive: () -> Unit,
    openDestination: () -> OutputStream
) {
    copyAttachmentExportFromDirectory(File(cacheDir, "mica-attachments"), source, size, verifyActive, openDestination)
}

/** The caller must pass one of the known app-private export roots. */
internal fun copyAttachmentExportFromDirectory(
    root: File,
    source: File,
    size: Long,
    verifyActive: () -> Unit,
    openDestination: () -> OutputStream
) {
    verifyActive()
    val directory = root.canonicalFile
    val file = source.canonicalFile
    check(size >= 0 && file.isFile && file.parentFile == directory && file.length() == size)

    file.inputStream().use { input ->
        copyAttachmentStream(input, size, verifyActive, openDestination)
    }
}

internal fun copyAttachmentStream(
    input: java.io.InputStream, size: Long, verifyActive: () -> Unit, openDestination: () -> OutputStream
) {
    verifyActive()
    openDestination().use { output ->
        val buffer = ByteArray(64 * 1024)
        var copied = 0L
        while (true) {
            verifyActive()
            val count = input.read(buffer)
            if (count < 0) break
            verifyActive()
            check(count.toLong() <= size - copied)
            output.write(buffer, 0, count)
            copied += count
        }
        check(copied == size)
        verifyActive()
        output.flush()
    }
}

/** Original bytes live only until the explicit picker completes or the active account changes. */
internal class PhotoExport private constructor(private val data: ByteArray, val mime: String, val name: String) {
    fun write(verifyActive: () -> Unit, openDestination: () -> OutputStream) {
        data.inputStream().use { copyAttachmentStream(it, data.size.toLong(), verifyActive, openDestination) }
    }

    companion object {
        fun fromImage(data: ByteArray, mime: String?): PhotoExport? {
            val extension = when (mime) {
                "image/jpeg" -> "jpg"
                "image/png" -> "png"
                "image/webp" -> "webp"
                else -> return null
            }
            if (data.isEmpty()) return null
            return PhotoExport(data, mime, "Mimp-photo.$extension")
        }
    }
}
