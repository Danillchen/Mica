package mica.android

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class DeletedArchiveController(
    directory: File,
    downloadDirectory: File,
    scope: CoroutineScope
) {
    data class Source(val id: String, val name: String, val kind: String, val size: Long, val file: File? = null, val bytes: ByteArray? = null)
    data class Snapshot(val owner: String? = null, val rows: List<ArchivedDeletedMessage> = emptyList(), val generation: Long = 0L)

    private val archive = DeletedMessageArchive(File(directory, "index"))
    private val purgeMarker = File(directory, "clear-pending")
    @Volatile private var purgePending = purgeMarker.isFile
    private var purgeSerial = 0L
    private val blobs = DeletedAttachmentFiles(downloadDirectory, directory)
    private val queue = Channel<() -> Unit>(Channel.UNLIMITED)
    private val output = MutableStateFlow(Snapshot())
    val snapshot = output.asStateFlow()
    @Volatile private var generation = 0L
    @Volatile private var owner: String? = null
    private val pending = java.util.concurrent.atomic.AtomicInteger()
    private val pendingMediaBytes = java.util.concurrent.atomic.AtomicLong()

    init {
        scope.launch(Dispatchers.IO) {
            for (command in queue) command()
        }.invokeOnCompletion { queue.cancel() }
    }

    /** Calls complete synchronously at the UI boundary; only disk work is queued. */
    @Synchronized fun selectOwner(next: String?, purge: Boolean = false) {
        if (next == owner && !purge) return
        val switched = owner != null && next != null && owner != next
        if (purge || switched) {
            purgePending = true
            purgeSerial++
            // Fence out an old archive on the next launch even if the IO queue is still busy.
            writePurgeMarker()
        }
        owner = next
        val token = ++generation
        val clearVersion = purgeSerial
        output.value = Snapshot(next, generation = token)
        queue.trySend {
            if (purgePending) completePurge(clearVersion)
            if (next != null && isCurrent(next, token) && !purgePending) {
                val rows = archive.load(next)
                if (rows.isEmpty()) archive.clear()
                blobs.prune(rows.flatMap { it.attachments }.mapTo(hashSetOf()) { it.filename })
                publish(next, token, rows)
            }
        }
    }

    private fun writePurgeMarker() {
        try {
            purgeMarker.parentFile?.mkdirs()
            if (!purgeMarker.exists()) {
                java.io.FileOutputStream(purgeMarker).use { it.fd.sync() }
            }
        } catch (_: java.io.IOException) {
            // Keep the current process fenced; the queued disk cleanup still gets a chance.
        } catch (_: SecurityException) {
            // A private store with failed IO stays hidden.
        }
    }

    private fun completePurge(version: Long) {
        val indexCleared = archive.clear()
        val blobsCleared = blobs.clear()
        synchronized(this) {
            if (purgeSerial == version && indexCleared && blobsCleared &&
                runCatching { !purgeMarker.exists() || purgeMarker.delete() }.getOrDefault(false)) {
                purgePending = false
            }
        }
    }

    fun record(message: ArchivedDeletedMessage, sources: List<Source>) {
        val account = owner ?: return
        val token = generation
        if (pending.incrementAndGet() > 16) {
            pending.decrementAndGet()
            return
        }
        // The small process caches can be repopulated while the disk worker is busy.
        // Do not pile up further copies of their contents in the command queue.
        var reserved = 0L
        val acceptedSources = sources.filter { source ->
            val bytes = source.bytes?.size?.toLong() ?: return@filter true
            val used = pendingMediaBytes.addAndGet(bytes)
            if (used <= 24_000_000L) {
                reserved += bytes
                true
            } else {
                pendingMediaBytes.addAndGet(-bytes)
                false
            }
        }
        if (queue.trySend {
            try {
                if (isCurrent(account, token) && !purgePending) {
                    val current = output.value.takeIf { it.owner == account }?.rows.orEmpty()
                    val previous = current.find { it.chatId == message.chatId && it.messageId == message.messageId }
                    val copies = previous?.attachments.orEmpty().toMutableList()
                    val copied = mutableListOf<String>()
                    for (source in acceptedSources) {
                        if (!isCurrent(account, token)) break
                        if (copies.any { it.id == source.id && it.kind == source.kind }) continue
                        val filename = when {
                            source.file != null -> blobs.copyCompleted(source.file, source.size)
                            source.bytes != null && source.bytes.size.toLong() == source.size ->
                                blobs.copyCompletedBytes(source.bytes)
                            else -> null
                        } ?: continue
                        copied += filename
                        copies += ArchivedDeletedAttachment(source.id, source.name, source.size, source.kind, filename)
                    }
                    val next = message.copy(text = message.text ?: previous?.text, time = message.time ?: previous?.time,
                        attachments = copies)
                    if (isCurrent(account, token) && (next.text != null || copies.isNotEmpty()) && previous != next) {
                        val updated = current.filterNot { it.chatId == next.chatId && it.messageId == next.messageId } + next
                        val saved = archive.save(account, updated)
                        if (saved != null && isCurrent(account, token)) {
                            publish(account, token, saved)
                            blobs.prune(saved.flatMap { it.attachments }.mapTo(hashSetOf()) { it.filename })
                        } else copied.forEach(blobs::remove)
                    } else copied.forEach(blobs::remove)
                }
            } finally {
                pending.decrementAndGet()
                pendingMediaBytes.addAndGet(-reserved)
            }
        }.isFailure) {
            pending.decrementAndGet()
            pendingMediaBytes.addAndGet(-reserved)
        }
    }

    fun discard(chatId: String, messageId: String) {
        val account = owner ?: return
        val token = generation
        queue.trySend {
            if (isCurrent(account, token)) {
                val current = output.value.takeIf { it.owner == account }?.rows.orEmpty()
                val remaining = current.filterNot { it.chatId == chatId && it.messageId == messageId }
                if (current.size != remaining.size) {
                    val saved = archive.save(account, remaining)
                    publish(account, token, saved ?: remaining)
                    if (saved != null) blobs.prune(saved.flatMap { it.attachments }.mapTo(hashSetOf()) { it.filename })
                }
            }
        }
    }

    fun fileFor(chatId: String, messageId: String, attachment: ArchivedDeletedAttachment): File? {
        val account = owner ?: return null
        val token = generation
        val row = output.value.takeIf { it.owner == account }?.rows
            ?.find { it.chatId == chatId && it.messageId == messageId } ?: return null
        if (attachment !in row.attachments) return null
        return blobs.resolve(attachment.filename, attachment.size)?.takeIf { isCurrent(account, token) }
    }

    @Synchronized private fun publish(account: String, token: Long, rows: List<ArchivedDeletedMessage>) {
        if (isCurrent(account, token)) output.value = Snapshot(account, rows, token)
    }

    private fun isCurrent(account: String, token: Long) = owner == account && generation == token
}

internal const val DELETED_ARCHIVE_DIRECTORY = "deleted-messages"

internal fun archivedMediaName(bytes: ByteArray, kind: String): String {
    fun matches(offset: Int, signature: ByteArray) =
        signature.size <= bytes.size - offset && signature.indices.all { bytes[offset + it] == signature[it] }
    fun ascii(offset: Int, signature: String) = matches(offset, signature.encodeToByteArray())
    return when (kind) {
        "photo" -> "Фото" + when {
            matches(0, byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())) -> ".jpg"
            matches(0, byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)) -> ".png"
            ascii(0, "GIF8") -> ".gif"
            ascii(0, "RIFF") && ascii(8, "WEBP") -> ".webp"
            else -> ""
        }
        "audio" -> "Аудио" + when {
            ascii(0, "OggS") -> ".ogg"
            ascii(0, "RIFF") && ascii(8, "WAVE") -> ".wav"
            ascii(4, "ftyp") -> ".m4a"
            ascii(0, "ID3") -> ".mp3"
            else -> ""
        }
        else -> "Видео" + if (ascii(4, "ftyp")) ".mp4" else ""
    }
}
