package mica.android

import java.nio.file.FileSystemException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import org.junit.AssumptionViolatedException

/** Create an actual link, or report only a confirmed fixture capability gap to JUnit. */
internal fun createTestSymbolicLink(link: Path, target: Path) {
    try {
        Files.createSymbolicLink(link, target)
    } catch (error: UnsupportedOperationException) {
        throw AssumptionViolatedException("File system provider does not support symbolic links", error)
    } catch (error: FileSystemException) {
        val defaultFileSystem = FileSystems.getDefault()
        // On OpenJDK/Windows, ERROR_PRIVILEGE_NOT_HELD (1314) is exposed as a reason,
        // not an error code. Do not treat unknown translations or general I/O failures as skips.
        val knownPrivilegeError = when (error.reason?.trim()?.removeSuffix(".")) {
            "A required privilege is not held by the client",
            "Клиент не обладает требуемыми правами" -> true
            else -> false
        }
        if (link.fileSystem != defaultFileSystem || defaultFileSystem.separator != "\\" ||
            error.javaClass != FileSystemException::class.java || !knownPrivilegeError) {
            throw error
        }
        throw AssumptionViolatedException("Windows link fixture requires symbolic-link creation privilege", error)
    }
}
