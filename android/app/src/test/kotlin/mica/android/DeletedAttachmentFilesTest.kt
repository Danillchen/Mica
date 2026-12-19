package mica.android

import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeletedAttachmentFilesTest {
    @get:Rule val folder = TemporaryFolder()

    private class Fixture(root: File) {
        val cache = File(root, "mica-attachments").apply { check(mkdir()) }
        val noBackup = File(root, "no_backup").apply { check(mkdir()) }
        val archive = File(noBackup, "deleted-media")
        fun store(budget: Long = DeletedAttachmentFiles.DEFAULT_BYTE_BUDGET) =
            DeletedAttachmentFiles(cache, archive, budget)
        fun document(bytes: ByteArray, name: String = "${UUID.randomUUID()}.bin") =
            File(cache, name).apply { writeBytes(bytes) }
    }

    private fun fixture() = Fixture(folder.root.canonicalFile)

    @Test fun exactCompletedCopyIsIndependentOfCacheAndResolvesAfterRestart() {
        val f = fixture()
        val bytes = "incoming document".toByteArray()
        val source = f.document(bytes)
        val filename = checkNotNull(f.store().copyCompleted(source, bytes.size.toLong()))
        assertTrue(DeletedAttachmentFiles.isArchiveFilename(filename))
        assertNotEquals(source.name, filename)
        assertTrue(source.delete())

        val restarted = f.store()
        assertArrayEquals(bytes, checkNotNull(restarted.resolve(filename, bytes.size.toLong())).readBytes())
        assertNull(restarted.resolve(filename, bytes.size.toLong() - 1))
        assertEquals(listOf(filename), f.archive.list().orEmpty().toList())
    }

    @Test fun decimalLimitIsStrictAndAllowsACompleteEmptyDocument() {
        val f = fixture()
        val store = f.store()
        val empty = f.document(byteArrayOf())
        assertNotNull(store.copyCompleted(empty, 0))

        val file = f.document(byteArrayOf())
        val limit = 10_000_000L
        RandomAccessFile(file, "rw").use { it.setLength(limit) }
        assertNull(store.copyCompleted(file, limit))
        assertNull(store.copyCompleted(file, limit - 1))
        assertNull(store.copyCompleted(file, -1))
        RandomAccessFile(file, "rw").use { it.setLength(limit - 1) }
        val saved = checkNotNull(store.copyCompleted(file, limit - 1))
        assertEquals(limit - 1, checkNotNull(store.resolve(saved, limit - 1)).length())
        assertNull(store.resolve(saved, limit))
    }

    @Test fun rejectsIncompleteNonDocumentAndOutsideCacheFiles() {
        val f = fixture()
        val store = f.store()
        val bytes = byteArrayOf(1, 2, 3)
        val partial = f.document(bytes, "${UUID.randomUUID()}.part")
        val thumbnail = f.document(bytes, "thumbnail.bin")
        val misplaced = File(f.noBackup, "${UUID.randomUUID()}.bin").apply { writeBytes(bytes) }
        val nested = File(f.cache, "sub").apply { check(mkdir()) }
        val nestedDocument = File(nested, "${UUID.randomUUID()}.bin").apply { writeBytes(bytes) }
        for (file in listOf(partial, thumbnail, misplaced, nestedDocument)) {
            assertNull(store.copyCompleted(file, bytes.size.toLong()))
        }
        assertNull(store.copyCompleted(f.document(bytes), 4))
        assertFalse(f.archive.exists())
    }

    @Test fun archiveAndSourceDoNotFollowLinks() {
        val f = fixture()
        val store = f.store()
        val real = f.document(byteArrayOf(1))
        val link = File(f.cache, "${UUID.randomUUID()}.bin")
        createTestSymbolicLink(link.toPath(), real.toPath())
        assertNull(store.copyCompleted(link, 1))

        val name = checkNotNull(store.copyCompleted(real, 1))
        val stored = checkNotNull(store.resolve(name, 1))
        assertTrue(stored.delete())
        createTestSymbolicLink(stored.toPath(), real.toPath())
        assertNull(store.resolve(name, 1))
        assertTrue(store.clear())
        assertArrayEquals(byteArrayOf(1), real.readBytes())
    }

    @Test fun archiveDoesNotAcceptManifestPaths() {
        val f = fixture()
        val store = f.store()
        val name = checkNotNull(store.copyCompleted(f.document(byteArrayOf(1)), 1))
        assertNull(store.resolve("../$name", 1))
        assertNull(store.resolve("/$name", 1))
        assertFalse(store.remove("../$name"))
        assertNotNull(store.resolve(name, 1))
    }

    @Test fun archiveDirectoryMustNotBeAnAliasForAnotherDirectory() {
        val f = fixture()
        val other = File(f.noBackup, "unrelated").apply { check(mkdir()) }
        createTestSymbolicLink(f.archive.toPath(), other.toPath())
        assertNull(f.store().copyCompleted(f.document(byteArrayOf(1)), 1))
        assertNull(f.store().copyCompletedBytes(byteArrayOf(1)))
        assertFalse(f.store().clear())
        assertTrue(other.list().orEmpty().isEmpty())
    }

    @Test fun photoBytesUseSameQuotaAndReopenWithExactOriginalBytes() {
        val f = fixture()
        val store = f.store(budget = 9)
        val file = checkNotNull(store.copyCompleted(f.document(ByteArray(5)), 5))
        val photo = byteArrayOf(7, 6, 5, 4, 3)
        assertNull(store.copyCompletedBytes(byteArrayOf()))
        assertNull(store.copyCompletedBytes(ByteArray(10_000_000)))
        assertNull(store.copyCompletedBytes(photo))
        assertTrue(store.remove(file))

        val photoName = checkNotNull(store.copyCompletedBytes(photo))
        val reopened = checkNotNull(f.store(budget = 9).resolve(photoName, photo.size.toLong()))
        assertArrayEquals(photo, reopened.readBytes())
        assertNull(store.copyCompleted(f.document(ByteArray(5)), 5))
    }

    @Test fun pruneKeepsOnlyReferencedCopiesAndCleansInterruptedTemporaryFiles() {
        val f = fixture()
        val store = f.store()
        val keep = checkNotNull(store.copyCompletedBytes(byteArrayOf(1, 2)))
        val old = checkNotNull(store.copyCompletedBytes(byteArrayOf(3, 4)))
        val orphanTemp = File(f.archive, "deleted-${UUID.randomUUID()}.tmp").apply { writeText("partial") }
        val unrelated = File(f.archive, "readme").apply { writeText("not owned") }

        assertTrue(store.prune(setOf(keep, orphanTemp.name)))
        assertNotNull(store.resolve(keep, 2))
        assertNull(store.resolve(old, 2))
        assertFalse(orphanTemp.exists())
        assertTrue(unrelated.isFile)
    }

    @Test fun independentStoreInstancesDoNotOvercommitSharedQuota() {
        val f = fixture()
        val pool = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(1)
        try {
            val writes = List(2) { pool.submit<String?> {
                ready.await()
                f.store(budget = 8).copyCompletedBytes(ByteArray(5))
            } }
            ready.countDown()
            val successful = writes.mapNotNull { it.get() }
            assertEquals(1, successful.size)
            assertNotNull(f.store().resolve(successful.single(), 5))
            assertEquals(1, f.archive.list().orEmpty().size)
        } finally {
            pool.shutdownNow()
        }
    }
}
