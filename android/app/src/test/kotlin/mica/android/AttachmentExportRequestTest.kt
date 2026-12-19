package mica.android

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class AttachmentExportRequestTest {
    @Test
    fun consumesExactSourceOnlyOnceAndRemainsBusyDuringCopy() {
        val retained = AttachmentExportRequest<Any>()
        val source = Any()
        val ticket = requireNotNull(retained.begin(source, 7L))

        // Another Activity instance receives the result with the same retained holder.
        val recreated = retained
        assertTrue(recreated.keepsSession(7L))
        assertNull(recreated.begin(Any(), 7L))
        assertSame(ticket, recreated.complete(7L, hasDestination = true))
        assertSame(source, ticket.source)
        assertNull(recreated.complete(7L, hasDestination = true))
        assertTrue(recreated.busy)
        recreated.finish(ticket)
        assertFalse(recreated.busy)
    }

    @Test
    fun cancelDoesNotSupplySourceAndUnblocksNextPicker() {
        val retained = AttachmentExportRequest<String>()
        assertNotNull(retained.begin("first", 7L))
        assertNull(retained.complete(7L, hasDestination = false))
        assertFalse(retained.busy)
        val next = requireNotNull(retained.begin("next", 7L))
        assertSame(next, retained.complete(7L, hasDestination = true))
        assertEquals("next", next.source)
    }

    @Test
    fun restorationWithoutRetainedStateDoesNotUseAnOldPickerResult() {
        val newProcess = AttachmentExportRequest<String>()
        assertNull(newProcess.complete(7L, hasDestination = true))
        assertFalse(newProcess.busy)
    }

    @Test
    fun abandonedPickerResultCannotBindTheNextAccountSource() {
        val retained = AttachmentExportRequest<String>()
        assertNotNull(retained.begin("original", 7L))
        assertFalse(retained.invalidate(null)) // No active copy to cancel.
        assertFalse(retained.keepsSession(7L))
        assertTrue(retained.busy) // Wait to drain the old callback.
        assertNull(retained.begin("new source", 8L))
        assertNull(retained.complete(8L, hasDestination = true))
        assertFalse(retained.busy)
        assertNotNull(retained.begin("new source", 8L))
    }

    @Test
    fun mismatchedResultWithoutPriorInvalidationDoesNotExport() {
        val retained = AttachmentExportRequest<String>()
        assertNotNull(retained.begin("original", 7L))
        assertNull(retained.complete(8L, hasDestination = true))
        assertFalse(retained.busy)
    }

    @Test
    fun invalidatedCopyRemainsBlockedUntilItActuallyFinishes() {
        val retained = AttachmentExportRequest<String>()
        val ticket = requireNotNull(retained.begin("before reset", 7L))
        assertSame(ticket, retained.complete(7L, hasDestination = true))
        assertTrue(retained.invalidate(null))
        assertNull(retained.begin("after reset", 8L))
        retained.finish(ticket)
        assertFalse(retained.busy)
    }

    @Test
    fun firstPickerLaunchFailureUnblocksAndLateCleanupDoesNotCancelCurrentRequest() {
        val retained = AttachmentExportRequest<String>()
        val first = requireNotNull(retained.begin("first", 7L))
        retained.launchFailed(first)
        assertFalse(retained.busy)
        val next = requireNotNull(retained.begin("second", 7L))
        retained.launchFailed(first)
        retained.finish(first)
        assertTrue(retained.busy)
        assertSame(next, retained.complete(7L, hasDestination = true))
    }

    @Test
    fun exportCopiesBytesExactlyAndClosesTheDestination() = withCache { cache, source ->
        val bytes = ByteArray(150_000) { (it * 17).toByte() }
        source.writeBytes(bytes)
        var closed = false
        val destination = object : ByteArrayOutputStream() {
            override fun close() { closed = true; super.close() }
        }
        copyAttachmentExport(cache, source, bytes.size.toLong(), {}, { destination })
        assertArrayEquals(bytes, destination.toByteArray())
        assertTrue(closed)
    }

    @Test
    fun exportNeverOpensTheDestinationForMissingChangedOrUnrelatedSource() = withCache { cache, source ->
        val outside = File(cache, "outside.bin").apply { writeBytes(byteArrayOf(1)) }
        val invalidSources = listOf(source to 4L, outside to 1L)
        source.writeBytes(byteArrayOf(1, 2, 3))
        var opened = false
        for ((file, size) in invalidSources) {
            assertThrows(IllegalStateException::class.java) {
                copyAttachmentExport(cache, file, size, {}, {
                    opened = true
                    ByteArrayOutputStream()
                })
            }
        }
        assertTrue(source.delete())
        assertThrows(IllegalStateException::class.java) {
            copyAttachmentExport(cache, source, 3L, {}, {
                opened = true
                ByteArrayOutputStream()
            })
        }
        assertFalse(opened)
    }

    @Test
    fun cancellationBeforeDestinationLeavesItUntouched() = withCache { cache, source ->
        source.writeBytes(byteArrayOf(1))
        var verified = 0
        var opened = false
        assertThrows(CancellationException::class.java) {
            copyAttachmentExport(cache, source, 1L, {
                if (++verified == 2) throw CancellationException()
            }, {
                opened = true
                ByteArrayOutputStream()
            })
        }
        assertFalse(opened)
    }

    @Test
    fun cancellationBetweenChunksStopsWritingAndClosesStream() = withCache { cache, source ->
        source.writeBytes(ByteArray(200_000) { 0x7f })
        var written = 0
        var closed = false
        val destination = object : OutputStream() {
            override fun write(value: Int) { written++ }
            override fun write(data: ByteArray, offset: Int, length: Int) { written += length }
            override fun close() { closed = true }
        }
        assertThrows(CancellationException::class.java) {
            copyAttachmentExport(cache, source, source.length(), {
                if (written != 0) throw CancellationException()
            }, { destination })
        }
        assertTrue(written in 1 until 200_000)
        assertTrue(closed)
    }

    private fun withCache(block: (File, File) -> Unit) {
        val dir = Files.createTempDirectory("mimp-export-test").toFile()
        try {
            val documents = File(dir, "mica-attachments")
            check(documents.mkdir())
            block(dir, File(documents, "fixture.bin"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
