package mica.android

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class DeletedArchiveControllerTest {
    @Test
    fun fullDocumentAndTextRestoreForTheSameOwnerInANewInstance() = withFixture {
        val source = source()
        val downloadedFile = requireNotNull(source.file)
        val originalBytes = downloadedFile.readBytes()
        val first = controller()
        first.selectOwner(OWNER)
        first.record(message("original"), listOf(source))
        val saved = first.awaitRow("original")
        val stored = saved.attachments.single()
        assertEquals(source.id, stored.id)
        assertEquals(source.name, stored.name)
        assertEquals(originalBytes.size.toLong(), stored.size)
        assertTrue(DeletedAttachmentFiles.isArchiveFilename(stored.filename))
        val archivedFile = requireNotNull(first.fileFor(CHAT, "original", stored))
        assertNotEquals(downloadedFile, archivedFile)
        stop(first)
        // A restart cannot depend on the source still being in the ordinary download cache.
        assertTrue(downloadedFile.delete())

        val reopened = controller()
        reopened.selectOwner(OWNER)
        assertEquals(saved, reopened.awaitRow("original"))
        assertArrayEquals(originalBytes, requireNotNull(reopened.fileFor(CHAT, "original", stored)).readBytes())
    }

    @Test
    fun onlyACompleteCacheSourceAndExactMemberAreReadable() = withFixture {
        val first = controller()
        first.selectOwner(OWNER)
        val completed = source()
        val partial = File(downloads, UUID_FILE.replace(".bin", ".part")).apply { writeBytes(BYTES) }
        val outside = File(archive.parentFile, UUID_FILE).apply { writeBytes(BYTES) }
        first.record(message("known"), listOf(
            completed.copy(id = "partial", file = partial),
            completed.copy(id = "outside", file = outside),
            completed.copy(id = "wrong-size", size = BYTES.size.toLong() + 1),
            completed
        ))
        val stored = first.awaitRow("known").attachments.single()
        assertEquals(completed.id, stored.id)
        assertNotNull(first.fileFor(CHAT, "known", stored))
        assertNull(first.fileFor("other-chat", "known", stored))
        assertNull(first.fileFor(CHAT, "other-message", stored))
        assertNull(first.fileFor(CHAT, "known", stored.copy(id = "not-a-member")))
    }

    @Test
    fun switchingOwnerDoesNotExposeThePriorRowsAndClearsTheirCopies() = withFixture {
        val first = controller()
        first.selectOwner(OWNER)
        first.record(message("old"), listOf(source()))
        val stored = first.awaitRow("old").attachments.single()
        val oldFile = requireNotNull(first.fileFor(CHAT, "old", stored))

        first.selectOwner(OTHER_OWNER)
        assertEquals(OTHER_OWNER, first.snapshot.value.owner)
        assertTrue(first.snapshot.value.rows.isEmpty())
        assertNull(first.fileFor(CHAT, "old", stored))
        first.record(message("other-owner"), emptyList())
        first.awaitRow("other-owner")
        assertEquals(listOf("other-owner"), first.snapshot.value.rows.map { it.messageId })
        assertFalse(oldFile.exists())
        stop(first)

        val reopened = controller()
        reopened.selectOwner(OWNER)
        reopened.record(message("new"), emptyList())
        reopened.awaitRow("new")
        assertEquals(listOf("new"), reopened.snapshot.value.rows.map { it.messageId })
        assertNull(reopened.fileFor(CHAT, "old", stored))
    }

    @Test
    fun disablingDrainsOldWorkAndDoesNotAllowLateRowsToReappear() = withFixture {
        val first = controller()
        first.selectOwner(OWNER)
        val source = source()
        first.record(message("before"), listOf(source))
        val stored = first.awaitRow("before").attachments.single()
        val oldFile = requireNotNull(first.fileFor(CHAT, "before", stored))

        first.record(message("queued"), listOf(source))
        first.selectOwner(null, purge = true)
        assertNull(first.snapshot.value.owner)
        assertTrue(first.snapshot.value.rows.isEmpty())
        assertNull(first.fileFor(CHAT, "before", stored))
        first.record(message("while-disabled"), listOf(source))
        first.selectOwner(OWNER)
        // This observable row is queued after purge and re-enable, avoiding timing-based sleeps.
        first.record(message("after"), emptyList())
        first.awaitRow("after")
        assertEquals(listOf("after"), first.snapshot.value.rows.map { it.messageId })
        assertFalse(oldFile.exists())
        stop(first)

        val reopened = controller()
        reopened.selectOwner(OWNER)
        reopened.awaitRow("after")
        assertEquals(listOf("after"), reopened.snapshot.value.rows.map { it.messageId })
        assertTrue(archive.listFiles().orEmpty().none { DeletedAttachmentFiles.isArchiveFilename(it.name) })
    }

    @Test
    fun restartCompletesAnInterruptedPurgeBeforeShowingSameOwnerArchive() = withFixture {
        val first = controller()
        first.selectOwner(OWNER)
        first.record(message("before-clear"), listOf(source()))
        val stored = first.awaitRow("before-clear")
        val archivedFile = requireNotNull(first.fileFor(CHAT, "before-clear", stored.attachments.single()))
        stop(first)

        // Durable fence exists but the earlier process did not finish its IO cleanup.
        check(File(archive, "clear-pending").createNewFile())
        val restarted = controller()
        restarted.selectOwner(OWNER)
        restarted.record(message("after-restart"), emptyList())
        restarted.awaitRow("after-restart")
        assertFalse(archivedFile.exists())
        assertFalse(File(archive, "clear-pending").exists())
        assertFalse(restarted.snapshot.value.rows.any { it.messageId == "before-clear" })
    }

    private suspend fun DeletedArchiveController.awaitRow(id: String): ArchivedDeletedMessage =
        snapshot.first { snapshot -> snapshot.rows.any { it.chatId == CHAT && it.messageId == id } }
            .rows.single { it.chatId == CHAT && it.messageId == id }

    private fun message(id: String) = ArchivedDeletedMessage(CHAT, id, "Полученный текст $id", 100L)

    private fun withFixture(block: suspend Fixture.() -> Unit) {
        runBlocking {
            val root = Files.createTempDirectory("mimp-deleted-controller-test").toFile()
            val fixture = Fixture(root)
            try {
                withTimeout(10_000L) { fixture.block() }
            } finally {
                withContext(NonCancellable) {
                    fixture.stopAll()
                    root.deleteRecursively()
                }
            }
        }
    }

    private class Fixture(root: File) {
        val archive = File(root, "archive")
        val downloads = File(root, "mica-attachments").apply { check(mkdir()) }
        private val owners = mutableMapOf<DeletedArchiveController, Job>()

        fun controller(): DeletedArchiveController {
            val job = SupervisorJob()
            return DeletedArchiveController(archive, downloads, CoroutineScope(job)).also { owners[it] = job }
        }

        suspend fun stop(controller: DeletedArchiveController) {
            owners.remove(controller)?.cancelAndJoin()
        }

        suspend fun stopAll() {
            for (controller in owners.keys.toList()) stop(controller)
        }

        fun source(): DeletedArchiveController.Source {
            val file = File(downloads, UUID_FILE).apply { writeBytes(BYTES) }
            return DeletedArchiveController.Source("document-id", "fixture.txt", "document", file.length(), file)
        }
    }

    private companion object {
        const val OWNER = "100"
        const val OTHER_OWNER = "200"
        const val CHAT = "10"
        const val UUID_FILE = "00000000-0000-0000-0000-000000000001.bin"
        val BYTES = ByteArray(150_003) { (it * 17).toByte() }
    }
}
