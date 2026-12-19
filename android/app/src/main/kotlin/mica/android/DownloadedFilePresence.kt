package mica.android

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

internal data class DownloadedFilePresence(val file: File, val expectedBytes: Long) {
    fun isPresent(): Boolean {
        if (expectedBytes < 0L) return false
        return try {
            // Read existence, type and length together. Missing files must not look like empty files.
            val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            attributes.isRegularFile && attributes.size() == expectedBytes
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}

/** Input contains only completed records within the chosen chat, never active transfers. */
internal fun <K, T : Any> missingDownloadedFileRecords(
    snapshot: Map<K, T>,
    file: (T) -> DownloadedFilePresence?
): Map<K, T> = snapshot.filterValues { file(it)?.isPresent() != true }

/** Prune only the exact objects checked or tapped, since the transfer may have been replaced. */
internal fun <K, T : Any> pruneMissingDownloadedFiles(current: Map<K, T>, missing: Map<K, T>): Map<K, T> {
    val stillMissing = missing.filter { (key, checked) -> current[key] === checked }.keys
    return if (stillMissing.isEmpty()) current else current - stillMissing
}
