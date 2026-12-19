package mica.android

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal data class ArchivedDeletedMessage(
    val chatId: String,
    val messageId: String,
    val text: String?,
    val time: Long?,
    val attachments: List<ArchivedDeletedAttachment> = emptyList()
)

internal data class ArchivedDeletedAttachment(
    val id: String,
    val name: String,
    val size: Long,
    val kind: String,
    val filename: String
)

/** One local index per caller-owned private directory; attachment bytes are not part of this index. */
internal class DeletedMessageArchive(
    file: File,
    private val maxRecords: Int = 128,
    private val maxBytes: Int = 2 * 1024 * 1024
) {
    init {
        require(maxRecords in 1..256 && maxBytes in 32..4 * 1024 * 1024)
    }

    private val index = file.absoluteFile
    private val staging = File(index.parentFile, "${index.name}.pending")

    /** A wrong owner or any malformed input returns no rows, not a partially trusted result. */
    @Synchronized
    fun load(ownerId: String): List<ArchivedDeletedMessage> {
        if (!validId(ownerId)) return emptyList()
        return try {
            if (!index.isFile || index.length() !in 1..maxBytes.toLong()) return emptyList()
            val directory = index.parentFile?.canonicalFile ?: return emptyList()
            if (index.canonicalFile != File(directory, index.name)) return emptyList()
            DataInputStream(BoundedInput(BufferedInputStream(FileInputStream(index)), maxBytes)).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != VERSION || input.readString(MAX_ID) != ownerId)
                    return emptyList()
                val count = input.readCount(maxRecords)
                val keys = hashSetOf<Pair<String, String>>()
                val filenames = hashSetOf<String>()
                val rows = List(count) {
                    input.readMessage().also { row ->
                        check(validMessage(row) && keys.add(row.chatId to row.messageId))
                        check(row.attachments.all { filenames.add(it.filename) })
                    }
                }
                check(input.read() == -1)
                rows
            }
        } catch (_: IOException) {
            emptyList()
        } catch (_: IllegalStateException) {
            emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    /** The input is oldest first. Returns the exact committed rows, or null if the prior index stands. */
    @Synchronized
    fun save(ownerId: String, records: List<ArchivedDeletedMessage>): List<ArchivedDeletedMessage>? {
        if (!validId(ownerId)) return null
        val owner = encode(ownerId) ?: return null
        val candidates = mutableListOf<Pair<ArchivedDeletedMessage, ByteArray>>()
        val keys = hashSetOf<Pair<String, String>>()
        val filenames = hashSetOf<String>()
        var available = maxBytes - 16 - owner.size

        for (row in records.asReversed()) {
            if (available <= 0 || candidates.size >= maxRecords) break
            if (!keys.add(row.chatId to row.messageId) || !validMessage(row) ||
                row.attachments.any { it.filename in filenames }) continue
            val payload = messageBytes(row) ?: continue
            if (payload.size > available) continue
            available -= payload.size
            filenames.addAll(row.attachments.map { it.filename })
            candidates.add(row.copy(attachments = row.attachments.toList()) to payload)
        }

        return try {
            val directory = index.parentFile ?: return null
            if (owner.size + 16 > maxBytes || (!directory.isDirectory && !directory.mkdirs())) return null
            if (staging.exists() && !staging.delete()) return null
            // Atomically reserve a fresh name; a leftover entry is not a storage destination.
            if (!staging.createNewFile()) return null
            FileOutputStream(staging).use { file ->
                DataOutputStream(BufferedOutputStream(file)).use { out ->
                    out.writeInt(MAGIC)
                    out.writeInt(VERSION)
                    out.writeInt(owner.size)
                    out.write(owner)
                    out.writeInt(candidates.size)
                    for ((_, payload) in candidates.asReversed()) out.write(payload)
                    out.flush()
                    file.fd.sync()
                }
            }
            // Never delete the last committed index to make room for a new snapshot.
            Files.move(staging.toPath(), index.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            candidates.asReversed().map { it.first }
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            runCatching { staging.delete() }
        }
    }

    @Synchronized
    fun clear(): Boolean {
        val indexRemoved = runCatching { !index.exists() || index.delete() }.getOrDefault(false)
        val stagingRemoved = runCatching { !staging.exists() || staging.delete() }.getOrDefault(false)
        return indexRemoved && stagingRemoved
    }

    private fun DataInputStream.readMessage(): ArchivedDeletedMessage {
        val chatId = readString(MAX_ID)
        val messageId = readString(MAX_ID)
        val text = if (readPresence()) readString(MAX_TEXT) else null
        val time = if (readPresence()) readLong() else null
        val attachments = List(readCount(MAX_ATTACHMENTS)) {
            ArchivedDeletedAttachment(readString(MAX_ID), readString(MAX_NAME), readLong(),
                readString(MAX_KIND), readString(MAX_FILENAME))
        }
        return ArchivedDeletedMessage(chatId, messageId, text, time, attachments)
    }

    private fun messageBytes(row: ArchivedDeletedMessage): ByteArray? {
        val buffer = ByteArrayOutputStream()
        return try {
            DataOutputStream(buffer).use { out ->
                out.writeString(row.chatId)
                out.writeString(row.messageId)
                out.writeByte(if (row.text == null) 0 else 1)
                row.text?.let { out.writeString(it) }
                out.writeByte(if (row.time == null) 0 else 1)
                row.time?.let(out::writeLong)
                out.writeInt(row.attachments.size)
                for (attachment in row.attachments) {
                    out.writeString(attachment.id)
                    out.writeString(attachment.name)
                    out.writeLong(attachment.size)
                    out.writeString(attachment.kind)
                    out.writeString(attachment.filename)
                }
            }
            buffer.toByteArray()
        } catch (_: IOException) {
            null
        }
    }

    private fun DataInputStream.readCount(limit: Int): Int = readInt().also { check(it in 0..limit) }

    private fun DataInputStream.readPresence(): Boolean = when (readUnsignedByte()) {
        0 -> false
        1 -> true
        else -> error("Invalid archive presence marker")
    }

    private fun DataInputStream.readString(limit: Int): String {
        val bytes = ByteArray(readCount(limit * 4))
        readFully(bytes)
        return String(bytes, Charsets.UTF_8).also {
            check(it.length <= limit && it.toByteArray(Charsets.UTF_8).contentEquals(bytes))
        }
    }

    private fun DataOutputStream.writeString(text: String) {
        val bytes = encode(text) ?: throw IOException("Unencodable archive text")
        writeInt(bytes.size)
        write(bytes)
    }

    private fun encode(text: String): ByteArray? = text.toByteArray(Charsets.UTF_8).takeIf {
        String(it, Charsets.UTF_8) == text
    }

    private fun validMessage(row: ArchivedDeletedMessage): Boolean =
        validId(row.chatId) && validId(row.messageId) && (row.text?.length ?: 0) <= MAX_TEXT &&
            row.attachments.size <= MAX_ATTACHMENTS &&
            row.attachments.map { it.kind to it.id }.distinct().size == row.attachments.size &&
            row.attachments.map { it.filename }.distinct().size == row.attachments.size &&
            row.attachments.all { validAttachment(it) }

    private fun validAttachment(attachment: ArchivedDeletedAttachment): Boolean =
        validId(attachment.id) && attachment.name.isNotBlank() && attachment.name.length <= MAX_NAME &&
            attachment.name.none(Char::isISOControl) && attachment.size in 0..MAX_ATTACHMENT_BYTES &&
            attachment.kind.length <= MAX_KIND && kindPattern.matches(attachment.kind) &&
            attachment.filename.length <= MAX_FILENAME && filenamePattern.matches(attachment.filename)

    private fun validId(id: String): Boolean = id.isNotBlank() && id.length <= MAX_ID && id.none(Char::isISOControl)

    private class BoundedInput(input: InputStream, private var left: Int) : FilterInputStream(input) {
        override fun read(): Int {
            val byte = super.read()
            if (byte >= 0 && --left < 0) throw IOException("Archive exceeds size bound")
            return byte
        }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (left == 0) return read() // EOF, or an over-limit error.
            val count = super.read(bytes, offset, minOf(length, left))
            if (count > 0) left -= count
            return count
        }
    }

    private companion object {
        private const val MAGIC = 0x4D444D41
        private const val VERSION = 1
        private const val MAX_ID = 128
        private const val MAX_TEXT = 4096
        private const val MAX_ATTACHMENTS = 32
        private const val MAX_NAME = 255
        private const val MAX_KIND = 16
        private const val MAX_FILENAME = 80
        // Same copied-file bounds as DeletedAttachmentFiles; keep the standalone index verifier closed.
        private const val MAX_ATTACHMENT_BYTES = 9_999_999L
        private val kindPattern = Regex("[a-z][a-z0-9_-]*")
        private val filenamePattern = Regex("deleted-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\\.bin")
    }
}
