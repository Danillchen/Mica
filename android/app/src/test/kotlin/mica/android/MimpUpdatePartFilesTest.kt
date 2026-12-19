package mica.android

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MimpUpdatePartFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun reclaimsFreshAbandonedPartsAfterProcessDeathButNotOtherCacheFiles() {
        val staging = folder.newFolder("mimp-updates")
        val priorProcess = MimpUpdatePartFiles()
        val orphan = priorProcess.create(staging).file.apply { writeText("interrupted") }
        val legacy = File(staging, "mimp-update-18446744073709551615.part").apply { writeText("older app") }
        val foreign = File(staging, "mimp-update-2273.gzip.part").apply { writeText("not ours") }
        val outsideNameRange = File(staging, "mimp-update-18446744073709551616.part").apply { writeText("not ours") }
        val apk = File(staging, "Mimp-0.2.20-3eb14825-77a2-4c0c-89e9-b7be6d91d130.apk").apply { writeText("verified") }
        val directory = File(staging, "mimp-update-91.part").apply { mkdir() }

        assertEquals(2, MimpUpdatePartFiles().pruneAbandoned(staging))
        assertFalse(orphan.exists())
        assertFalse(legacy.exists())
        assertTrue(foreign.isFile)
        assertTrue(outsideNameRange.isFile)
        assertEquals("verified", apk.readText())
        assertTrue(directory.isDirectory)
    }

    @Test fun oneProcessCannotSweepAnotherWorkersActiveLease() {
        val staging = folder.newFolder("mimp-updates")
        val stagingFiles = MimpUpdatePartFiles()
        val ready = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val later = worker.submit<File> {
                stagingFiles.create(staging).use { lease ->
                    lease.file.writeText("working")
                    ready.countDown()
                    check(finish.await(5, TimeUnit.SECONDS))
                    check(lease.file.isFile)
                    lease.file
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            val unrelatedOrphan = File(staging, "mimp-update-5.part").apply { writeText("orphan") }
            assertEquals(1, stagingFiles.pruneAbandoned(staging))
            assertFalse(unrelatedOrphan.exists())
            finish.countDown()
            val noLongerLeased = later.get(5, TimeUnit.SECONDS)
            assertEquals("working", noLongerLeased.readText())
            assertEquals(1, stagingFiles.pruneAbandoned(staging))
        } finally {
            finish.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun resolvesOnlyTheTrustedCacheParentAlias() {
        val realCache = folder.newFolder("actual-cache")
        val staging = File(realCache, "mimp-updates").apply { mkdir() }
        val cacheAlias = File(folder.newFolder(), "cache-alias")
        createTestSymbolicLink(cacheAlias.toPath(), realCache.toPath())
        try {
            val partial = File(staging, "mimp-update-13.part").apply { writeText("interrupted") }
            val directory = MimpUpdatePartFiles.directoryIn(cacheAlias)
            assertEquals(staging.canonicalFile, directory)
            assertEquals(1, MimpUpdatePartFiles().pruneAbandoned(directory))
            assertFalse(partial.exists())
        } finally {
            Files.deleteIfExists(cacheAlias.toPath())
        }
    }

    @Test fun ignoresOtherDirectories() {
        val outside = folder.newFolder("foreign-cache")
        val target = File(outside, "mimp-update-11.part").apply { writeText("protected") }
        assertEquals(0, MimpUpdatePartFiles().pruneAbandoned(outside))
        assertEquals("protected", target.readText())
    }

    @Test fun ignoresSymlinks() {
        val staging = folder.newFolder("mimp-updates")
        val outside = folder.newFolder("foreign-cache")
        val target = File(outside, "mimp-update-11.part").apply { writeText("protected") }
        val link = File(staging, "mimp-update-12.part")
        val linkedRoot = File(folder.newFolder(), "mimp-updates")
        createTestSymbolicLink(link.toPath(), target.toPath())
        try {
            createTestSymbolicLink(linkedRoot.toPath(), outside.toPath())
            val files = MimpUpdatePartFiles()
            assertEquals(0, files.pruneAbandoned(staging))
            assertEquals(0, files.pruneAbandoned(linkedRoot))
            assertTrue(Files.isSymbolicLink(link.toPath()))
            assertEquals("protected", target.readText())
        } finally {
            Files.deleteIfExists(link.toPath())
            Files.deleteIfExists(linkedRoot.toPath())
        }
    }
}
