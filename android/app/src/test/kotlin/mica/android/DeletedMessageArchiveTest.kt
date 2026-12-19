package mica.android

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class DeletedMessageArchiveTest {
    private val filename = "deleted-00000000-0000-0000-0000-000000000001.bin"
    private val attachment = ArchivedDeletedAttachment("file-1", "После удаления.jpg", 99L, "photo", filename)

    @Test fun textAndLocalAttachmentMetadataSurviveOpeningANewArchiveForTheExactOwner() = withIndex { file ->
        val rows = listOf(
            ArchivedDeletedMessage("chat-a", "one", "Входящее 😀", 123L),
            ArchivedDeletedMessage("chat-b", "two", null, null, listOf(attachment))
        )
        assertEquals(rows, DeletedMessageArchive(file).save("owner-a", rows))
        val reopened = DeletedMessageArchive(file)
        assertEquals(rows, reopened.load("owner-a"))
        assertTrue(reopened.load("owner-b").isEmpty())
        assertTrue(reopened.load("owner-a ").isEmpty())
        assertEquals(rows, reopened.load("owner-a"))
    }

    @Test fun successiveNonemptySnapshotsReplaceTheIndexAcrossReopens() = withIndex { file ->
        val before = listOf(message("a"), message("b", "before"))
        val after = listOf(message("b", "after"), message("c"))
        assertEquals(before, DeletedMessageArchive(file).save("owner", before))
        val reopened = DeletedMessageArchive(file)
        assertEquals(before, reopened.load("owner"))
        assertEquals(after, reopened.save("owner", after))
        assertEquals(after, DeletedMessageArchive(file).load("owner"))
    }

    @Test fun failedReplacementDoesNotDisturbTheDestinationOrLeaveAPendingIndex() = withIndex { file ->
        check(file.mkdir())
        val sentinel = File(file, "existing").apply { writeText("keep") }
        val store = DeletedMessageArchive(file)
        assertNull(store.save("owner", listOf(message("replacement"))))
        assertEquals("keep", sentinel.readText())
        assertFalse(File(file.parentFile, "${file.name}.pending").exists())
    }

    @Test fun newestDistinctRowsWinTheRecordLimitWithoutResorting() = withIndex { file ->
        val store = DeletedMessageArchive(file, maxRecords = 2)
        val oldest = message("a", "old")
        val b = message("b", "second")
        val c = message("c", "third")
        val updated = message("a", "new")
        val expected = listOf(c, updated)
        assertEquals(expected, store.save("owner", listOf(oldest, b, c, updated)))
        assertEquals(expected, store.load("owner"))
    }

    @Test fun byteBudgetKeepsOnlyRowsThatActuallyFit() = withIndex { file ->
        val store = DeletedMessageArchive(file, maxBytes = 120)
        val small = message("1", "Небольшое")
        val tooLarge = message("2", "x".repeat(256))
        assertEquals(listOf(small), store.save("owner", listOf(small, tooLarge)))
        assertTrue(file.length() <= 120)
        assertEquals(listOf(small), store.load("owner"))
        assertTrue(DeletedMessageArchive(file, maxBytes = 32).load("owner").isEmpty())
    }

    @Test fun onlyGeneratedFilenamesAndBoundedMetadataEnterTheIndex() = withIndex { file ->
        val store = DeletedMessageArchive(file)
        val valid = message("keep").copy(attachments = listOf(attachment))
        val traversal = message("path").copy(attachments = listOf(attachment.copy(filename = "../$filename")))
        val originalName = message("named").copy(attachments = listOf(attachment.copy(filename = "holiday.jpg")))
        val oversized = message("big").copy(attachments = listOf(attachment.copy(size = 10_000_000L)))
        assertEquals(listOf(valid), store.save("owner", listOf(traversal, originalName, oversized, valid)))
        assertEquals(listOf(valid), store.load("owner"))

        val bytes = file.readBytes()
        val tokenStart = indexOf(bytes, filename.toByteArray())
        assertTrue(tokenStart >= 0)
        bytes[tokenStart] = '/'.code.toByte()
        file.writeBytes(bytes)
        assertTrue(store.load("owner").isEmpty())
    }

    @Test fun attachmentIdsAreScopedByKindAndRowsCanHaveThirtyTwoAttachments() = withIndex { file ->
        val store = DeletedMessageArchive(file)
        val copies = List(32) { index ->
            attachment.copy(
                id = "shared-${index / 2}",
                kind = if (index % 2 == 0) "photo" else "video",
                filename = "deleted-00000000-0000-0000-0000-${(index + 1).toString().padStart(12, '0')}.bin"
            )
        }
        val row = message("valid").copy(attachments = copies)
        val oversized = message("oversized").copy(attachments = copies + attachment)
        assertEquals(listOf(row), store.save("owner", listOf(oversized, row)))
        assertEquals(listOf(row), store.load("owner"))
    }

    @Test fun truncatedTrailingOrInvalidUtf8DataIsNeverPartiallyRestored() = withIndex { file ->
        val store = DeletedMessageArchive(file)
        assertNotNull(store.save("owner", listOf(message("one", "UniqueText"), message("two", "second text"))))
        val good = file.readBytes()
        file.writeBytes(good.copyOf(good.size - 1))
        assertTrue(store.load("owner").isEmpty())
        file.writeBytes(good + byteArrayOf(1))
        assertTrue(store.load("owner").isEmpty())
        val textStart = indexOf(good, "UniqueText".toByteArray())
        assertTrue(textStart >= 0)
        good[textStart] = 0xc0.toByte()
        file.writeBytes(good)
        assertTrue(store.load("owner").isEmpty())
    }

    @Test fun failedStagingLeavesThePreviousIndexAloneAndClearRemovesTheStore() = withIndex { file ->
        val store = DeletedMessageArchive(file)
        val before = listOf(message("original"))
        assertEquals(before, store.save("owner", before))
        val staging = File(file.parentFile, "${file.name}.pending")
        check(staging.mkdir())
        val blocker = File(staging, "blocker").apply { writeText("synthetic") }
        assertNull(store.save("owner", listOf(message("replaced"))))
        assertEquals(before, store.load("owner"))
        assertTrue(blocker.delete())
        assertTrue(staging.delete())
        staging.writeText("interrupted write")
        assertTrue(store.clear())
        assertFalse(file.exists())
        assertFalse(staging.exists())
        assertTrue(store.load("owner").isEmpty())
    }

    @Test fun invalidOwnerCannotReplaceStorageAndEmptyCommitClearsItsRows() = withIndex { file ->
        val store = DeletedMessageArchive(file)
        val previous = listOf(message("1"))
        assertEquals(previous, store.save("owner", previous))
        assertNull(store.save("", listOf(message("new"))))
        assertEquals(previous, store.load("owner"))
        assertEquals(emptyList<ArchivedDeletedMessage>(), store.save("owner", emptyList()))
        assertTrue(file.isFile)
        assertTrue(DeletedMessageArchive(file).load("owner").isEmpty())
    }

    private fun message(id: String, text: String = id) = ArchivedDeletedMessage("chat", id, text, 1L)

    private fun indexOf(bytes: ByteArray, target: ByteArray): Int =
        (0..bytes.size - target.size).firstOrNull { offset ->
            target.indices.all { i -> bytes[offset + i] == target[i] }
        } ?: -1

    private fun withIndex(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("deleted-archive-test").toFile()
        try {
            block(File(dir, "index"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
