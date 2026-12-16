package mica.android

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mica.network.ChatSend
import mica.network.ChatUpload
import mica.network.SendState
import mica.protocol.Packet
import mica.protocol.Value
import org.junit.Assert.*
import org.junit.Test

class AttachmentUploadTests {
    private val chatId = 42.toBigInteger()
    private val fileId = 123.toBigInteger()
    private val photoUrl = "https://iu.oneme.ru/upload?token=synthetic"
    private val fileUrl = "https://fu2.oneme.ru/upload?token=synthetic"

    private fun packet(opcode: Int, vararg fields: Pair<String, Value>) =
        Packet(11, 1, 0, opcode, Value.Object(mapOf(*fields)))

    @Test
    fun requestsOneOrdinaryUploadTarget() {
        assertEquals(
            mapOf(
                "count" to Value.Integer(1.toBigInteger()),
                "type" to Value.Integer(0.toBigInteger()),
                "uploaderType" to Value.Integer(0.toBigInteger()),
                "profile" to Value.Bool(false)
            ),
            ChatUpload.requestBody().fields
        )
    }

    @Test
    fun parsesPhotoTarget() {
        assertEquals(photoUrl, ChatUpload.photoTarget(
            packet(80, "url" to Value.Text(photoUrl))
        )?.url)
        assertNull(ChatUpload.photoTarget(packet(87, "url" to Value.Text(photoUrl))))
    }

    @Test
    fun parsesDocumentTarget() {
        val info = Value.Object(mapOf(
            "url" to Value.Text(fileUrl), "fileId" to Value.Integer(fileId)
        ))
        val target = ChatUpload.fileTarget(packet(87, "info" to Value.Array(listOf(info))))
        assertEquals(fileUrl, target?.url)
        assertEquals(fileId, target?.fileId)
        assertNull(ChatUpload.fileTarget(packet(87, "info" to Value.Array(listOf(info, info)))))
    }

    @Test
    fun readsOnlyValidDocumentReadyEvents() {
        assertEquals(fileId, ChatUpload.readyFileId(packet(136, "fileId" to Value.Integer(fileId))))
        assertNull(ChatUpload.readyFileId(packet(87, "fileId" to Value.Integer(fileId))))
        assertNull(ChatUpload.readyFileId(packet(136, "fileId" to Value.Integer(0.toBigInteger()))))
        assertNull(ChatUpload.readyFileId(packet(136, "fileId" to Value.Integer(fileId),
            "error" to Value.Text("synthetic"))))
    }

    @Test
    fun createsPhotoAndDocumentAttachments() {
        assertEquals(mapOf("_type" to Value.Text("PHOTO"), "photoToken" to Value.Text("synthetic")),
            ChatUpload.photoAttachment("synthetic").fields)
        assertEquals(mapOf("_type" to Value.Text("FILE"), "fileId" to Value.Integer(fileId)),
            ChatUpload.fileAttachment(fileId).fields)
    }

    @Test
    fun buildsAttachmentOnlyMessageAndRejectsEmptyMessage() {
        val attachments = listOf(ChatUpload.fileAttachment(fileId))
        val body = ChatSend.requestBody(chatId, "", -7, attachments)
        val message = body.fields["message"] as Value.Object
        assertEquals(Value.Text(""), message.fields["text"])
        assertEquals(Value.Array(attachments), message.fields["attaches"])
        assertFalse(ChatSend.validContent("", 0))
    }

    @Test
    fun enforcesPhotoDocumentAndCountLimits() {
        assertTrue(ChatSend.validContent("", 10))
        assertFalse(ChatSend.validContent("", 11))
        for ((type, limit) in listOf(
            OutgoingAttachmentType.Photo to 25L * 1024 * 1024,
            OutgoingAttachmentType.File to 512L * 1024 * 1024
        )) {
            assertTrue(OutgoingAttachmentLimits.acceptsSize(type, limit))
            assertFalse(OutgoingAttachmentLimits.acceptsSize(type, limit + 1))
            assertFalse(OutgoingAttachmentLimits.acceptsSize(type, 0))
        }
    }

    @Test
    fun rejectsInvalidUploadUrls() {
        for (url in listOf(
            "http://iu.oneme.ru/upload", "https://user@iu.oneme.ru/upload",
            "https://iu.oneme.ru:8443/upload", "https://iu.oneme.ru/upload#fragment"
        )) {
            assertNull(ChatUpload.photoTarget(packet(80, "url" to Value.Text(url))))
        }
    }

    @Test
    fun rejectsUnknownHostsBeforeResolvingThem() {
        assertThrows(IllegalArgumentException::class.java) {
            OutgoingAttachmentUploader.validateUrl("https://iu.oneme.ru.example/upload", setOf("iu.oneme.ru"))
        }
    }

    @Test
    fun mismatchedAndIncompleteRepliesLeaveSendUnconfirmed() {
        assertEquals(SendState.UNCONFIRMED, ChatSend.result(packet(64), chatId, -7))
        assertEquals(SendState.UNCONFIRMED, ChatSend.result(packet(64,
            "id" to Value.Integer(fileId), "cid" to Value.Integer((-8).toBigInteger())), chatId, -7))
    }

    @Test
    fun cancellationReleasesInFlightUpload() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var cleanedUp = false
        val job = launch {
            withUploadConnection({}) {
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    cleanedUp = true
                }
            }
        }
        withTimeout(2_000) { started.await() }
        job.cancelAndJoin()
        assertTrue(cleanedUp)
    }

    @Test
    fun connectionLossInterruptsInFlightUpload() = runBlocking {
        var connected = true
        var cleanedUp = false
        val failure = runCatching {
            withTimeout(2_000) {
                withUploadConnection({ if (!connected) throw IOException() }) {
                    try {
                        connected = false
                        awaitCancellation()
                    } finally {
                        cleanedUp = true
                    }
                }
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertTrue(cleanedUp)
    }
}
