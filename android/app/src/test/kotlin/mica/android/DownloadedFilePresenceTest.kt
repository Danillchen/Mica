package mica.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadedFilePresenceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun requiresTheExactSizeOfARegularFileAndAllowsAnExistingEmptyFile() {
        val doc = folder.newFile("doc.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val empty = folder.newFile("empty.bin")
        assertTrue(DownloadedFilePresence(doc, 3).isPresent())
        assertFalse(DownloadedFilePresence(doc, 4).isPresent())
        assertFalse(DownloadedFilePresence(doc, 2).isPresent())
        assertFalse(DownloadedFilePresence(doc, -1).isPresent())
        assertFalse(DownloadedFilePresence(folder.newFolder(), 0).isPresent())
        assertTrue(DownloadedFilePresence(empty, 0).isPresent())
        assertTrue(empty.delete())
        assertFalse(DownloadedFilePresence(empty, 0).isPresent())
    }

    @Test fun cacheRemovalAndTruncationInvalidateOnlyTheAffectedReceipts() {
        val intact = folder.newFile("intact.bin").apply { writeText("good") }
        val cleared = folder.newFile("cleared.bin").apply { writeText("done") }
        val truncated = folder.newFile("truncated.bin").apply { writeText("lost") }
        val snapshot = mapOf(
            "intact" to DownloadedFilePresence(intact, 4),
            "cleared" to DownloadedFilePresence(cleared, 4),
            "truncated" to DownloadedFilePresence(truncated, 4),
            "no file" to DownloadedFilePresence(File(folder.root, "never.bin"), 0)
        )
        assertTrue(cleared.delete())
        truncated.writeText("l")
        val missing = missingDownloadedFileRecords(snapshot) { it }
        assertEquals(setOf("cleared", "truncated", "no file"), missing.keys)
        assertEquals(mapOf("intact" to snapshot["intact"]), pruneMissingDownloadedFiles(snapshot, missing))
    }

    @Test fun doesNotPruneReplacementDownloadInProgressOrAnUncheckedChat() {
        data class Transfer(val state: String)

        val missing = Transfer("downloaded")
        val replaced = Transfer("downloaded")
        val nowInFlight = Transfer("downloading")
        val uncheckedChat = Transfer("downloaded")
        val completedWithoutFile = Transfer("downloaded")
        val snapshot = mapOf("lost" to missing, "replaced" to missing, "in flight" to missing,
            "no receipt" to completedWithoutFile)
        val missingReceipts = missingDownloadedFileRecords(snapshot) { null }
        val current = mapOf("lost" to missing, "replaced" to replaced, "in flight" to nowInFlight,
            "other chat" to uncheckedChat, "no receipt" to completedWithoutFile)

        assertEquals(missing, replaced) // Identity matters even if a replacement compares equal.
        val remaining = pruneMissingDownloadedFiles(current, missingReceipts)
        assertEquals(setOf("replaced", "in flight", "other chat"), remaining.keys)
        assertSame(replaced, remaining["replaced"])
        assertSame(nowInFlight, remaining["in flight"])
        assertSame(uncheckedChat, remaining["other chat"])
        assertSame(remaining, pruneMissingDownloadedFiles(remaining, missingReceipts))
    }
}
