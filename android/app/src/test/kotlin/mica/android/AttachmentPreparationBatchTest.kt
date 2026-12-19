package mica.android

import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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

    @Test fun leavingAndReopeningSameChatReleasesItsSpinnerBeforeOldProviderCompletes() {
        val slot = AttachmentPreparationSlot()
        val first = checkNotNull(slot.begin("chat", 1L))
        assertTrue("chat" in slot)
        assertNull(slot.begin("chat", 1L))

        assertTrue(slot.retire())
        assertFalse("chat" in slot)
        assertFalse(slot.canPublish(first, "chat", 2L))
        val second = checkNotNull(slot.begin("chat", 2L))
        assertTrue("chat" in slot)
        assertFalse(slot.finish(first))
        assertTrue("chat" in slot)
        assertTrue(slot.canPublish(second, "chat", 2L))
        assertTrue(slot.finish(second))
        assertFalse("chat" in slot)
    }

    @Test fun latePriorResultCannotReplaceStagedFilesAfterNewerResultFinishesFirst() {
        val slot = AttachmentPreparationSlot()
        val first = checkNotNull(slot.begin("chat", 1L))
        val staged = mutableListOf("already staged")
        fun complete(attempt: AttachmentPreparationSlot.Attempt, file: String) {
            if (slot.canPublish(attempt, "chat", 2L)) staged.add(file)
            slot.finish(attempt)
        }

        slot.retire()
        assertEquals(listOf("already staged"), staged)
        val second = checkNotNull(slot.begin("chat", 2L))
        complete(second, "current result")
        complete(first, "obsolete result")
        assertEquals(listOf("already staged", "current result"), staged)
        assertFalse("chat" in slot)
    }

    @Test fun preparationRequiresExactOpeningAndCannotClearOtherChatOrSameGenerationRetry() {
        val slot = AttachmentPreparationSlot()
        val previous = checkNotNull(slot.begin("chat", 1L))
        assertFalse(slot.canPublish(previous, null, 1L))
        assertFalse(slot.canPublish(previous, "other chat", 1L))
        assertFalse(slot.canPublish(previous, "chat", 2L))
        assertTrue(slot.finish(previous))

        val retry = checkNotNull(slot.begin("chat", 1L))
        assertFalse(slot.canPublish(previous, "chat", 1L))
        assertFalse(slot.finish(previous))
        assertTrue(slot.canPublish(retry, "chat", 1L))
        assertTrue(slot.retire())
        assertFalse(slot.retire())
        val other = checkNotNull(slot.begin("other chat", 2L))
        assertFalse(slot.finish(retry))
        assertTrue(slot.canPublish(other, "other chat", 2L))
        assertFalse("chat" in slot)
        assertTrue("other chat" in slot)
    }

    @Test fun retiredWorkerStillCountsButAnotherWorkerCanRetryWithoutQueueingAThird() {
        val workers = AttachmentPreparationWorkers(2)
        val firstEntered = CountDownLatch(1)
        val finishFirst = CountDownLatch(1)
        val ui = AttachmentPreparationSlot()
        val firstOpening = checkNotNull(ui.begin("chat", 1L))
        val pool = Executors.newSingleThreadExecutor()
        val first = pool.submit<Boolean> {
            workers.runIfAvailable {
                firstEntered.countDown()
                check(finishFirst.await(5, TimeUnit.SECONDS))
                true
            } ?: false
        }
        try {
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS))
            assertTrue(ui.retire())
            val retry = checkNotNull(ui.begin("chat", 2L))
            assertFalse(ui.canPublish(firstOpening, "chat", 2L))
            assertTrue(ui.canPublish(retry, "chat", 2L))
            assertEquals("retry completed", workers.runIfAvailable {
                assertNull(workers.runIfAvailable { error("busy lane must not enter or queue provider work") })
                "retry completed"
            })
            assertFalse(first.isDone)
            assertEquals("another retry", workers.runIfAvailable { "another retry" })
            finishFirst.countDown()
            assertTrue(first.get(5, TimeUnit.SECONDS))
            assertEquals("both slots free", workers.runIfAvailable {
                assertEquals("second slot", workers.runIfAvailable { "second slot" })
                "both slots free"
            })
        } finally {
            finishFirst.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun workerReleasesExactlyOnceOnFailureOrCancellation() {
        val workers = AttachmentPreparationWorkers(1)
        assertThrows(IllegalStateException::class.java) {
            workers.runIfAvailable { error("provider failed") }
        }
        assertThrows(CancellationException::class.java) {
            workers.runIfAvailable { throw CancellationException() }
        }
        repeat(2) {
            assertEquals("available once", workers.runIfAvailable {
                assertNull(workers.runIfAvailable { "would exceed capacity" })
                "available once"
            })
        }
    }

    private fun batch(
        selected: List<String>,
        existing: List<File> = emptyList(),
        maxCount: Int = 10,
        maxBytes: Long = 100L,
        inspect: (String) -> File?
    ) = prepareAttachmentBatch(selected, existing, maxCount, maxBytes, File::key, File::size, inspect)
}
