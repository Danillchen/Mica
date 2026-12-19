package mica.android

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class AttachmentPreparationBatchTest {
    private data class File(val key: String, val size: Long? = 1L)

    @Test fun oneMixedSelectionSeparatesPreparedFailedAndAlreadyAttached() {
        val inspected = mutableListOf<String>()
        val batch = batch(listOf("existing", "new", "new", "bad", "existing"), listOf(File("existing"))) {
            inspected.add(it)
            if (it == "bad") null else File(it)
        }
        assertEquals(listOf("new", "bad"), inspected)
        assertEquals(listOf(File("new")), batch.attachments)
        assertEquals(1, batch.rejected)
        assertEquals(1, batch.alreadyAttached)
        assertEquals("Добавлено: 1. Не добавлено: 1. Уже прикреплено: 1.", batch.feedback())
    }

    @Test fun selectingOnlyStagedFilesAtCapacityIsNotAPreparationFailure() {
        val batch = batch(listOf("existing", "existing"), listOf(File("existing")), maxCount = 1) {
            fail("already attached file should not be read again")
            null
        }
        assertTrue(batch.attachments.isEmpty())
        assertEquals(0, batch.rejected)
        assertEquals(1, batch.alreadyAttached)
        assertEquals("Выбранные вложения уже прикреплены.", batch.feedback())
    }

    @Test fun allFailedMessageDoesNotImplySomeFilesSeemToHaveBeenPrepared() {
        val batch = batch(listOf("first", "second", "first")) { null }
        assertTrue(batch.attachments.isEmpty())
        assertEquals(2, batch.rejected)
        assertEquals("Не добавлено ни одного вложения: 2.", batch.feedback())
    }

    @Test fun fileAndByteLimitsKeepAcceptedOrderAndDoNotCountExistingAsNew() {
        val inspected = mutableListOf<String>()
        val batch = batch(
            listOf("oversized", "fits", "unknown", "over-count"),
            existing = listOf(File("existing", 3)),
            maxCount = 3,
            maxBytes = 10
        ) {
            inspected.add(it)
            when (it) {
                "oversized" -> File(it, 8)
                "fits" -> File(it, 7)
                else -> File(it, null)
            }
        }
        assertEquals(listOf("oversized", "fits", "unknown"), inspected)
        assertEquals(listOf(File("fits", 7), File("unknown", null)), batch.attachments)
        assertEquals(2, batch.rejected)
        assertEquals(0, batch.alreadyAttached)
        assertEquals("Добавлено: 2. Не добавлено: 2.", batch.feedback())
    }

    @Test fun cancellationAbortsTheBatchRatherThanProducingAPartialFailure() {
        val seen = mutableListOf<String>()
        assertThrows(CancellationException::class.java) {
            batch(listOf("first", "cancel", "never")) {
                seen.add(it)
                if (it == "cancel") throw CancellationException() else File(it)
            }
        }
        assertEquals(listOf("first", "cancel"), seen)
    }

    @Test fun undisturbedPreparationDoesNotShowARejectNotice() {
        val batch = batch(listOf("fresh")) { File(it) }
        assertEquals(listOf(File("fresh")), batch.attachments)
        assertNull(batch.feedback())
    }

    private fun batch(
        selected: List<String>,
        existing: List<File> = emptyList(),
        maxCount: Int = 10,
        maxBytes: Long = 100L,
        inspect: (String) -> File?
    ) = prepareAttachmentBatch(selected, existing, maxCount, maxBytes, File::key, File::size, inspect)
}
