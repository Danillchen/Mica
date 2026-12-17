package mica.android

import mica.network.*
import mica.protocol.Packet
import mica.protocol.Value
import org.junit.Assert.*
import org.junit.Test

class MediaCompositionTests {
    private fun num(i: Int) = Value.Integer(i.toBigInteger())
    private val info = LocalContract.fields("url" to Value.Text("https://omu.okcdn.ru/upload"),
        "videoId" to num(512), "token" to Value.Text("sample"))
    private fun reply(row: Value.Object = info) = Packet(11,1,0,82,
        LocalContract.fields("info" to Value.Array(listOf(row))))

    @Test fun normalVideoAndVoiceUseDifferentUploadModes() {
        assertEquals(num(0), ChatUpload.mediaRequest(false).fields["type"])
        assertEquals(num(2), ChatUpload.mediaRequest(true).fields["type"])
        assertEquals(num(1), ChatUpload.mediaRequest(false).fields["uploaderType"])
        val target = checkNotNull(ChatUpload.mediaTarget(reply()))
        val video = ChatUpload.mediaAttachment(target)
        val voice = ChatUpload.mediaAttachment(target, 2250, ByteArray(80))
        assertEquals(num(512), voice.fields["audioId"])
        assertFalse(voice.fields.containsKey("videoId"))
        assertEquals(num(512), video.fields["videoId"])
        assertEquals(num(0), video.fields["videoType"])
        ChatSend.requestBody(1.toBigInteger(), "Клип", -1L, listOf(video))
        ChatSend.requestBody(1.toBigInteger(), "", -2L, listOf(voice), 12.toBigInteger())
        assertThrows(IllegalArgumentException::class.java) {
            ChatSend.requestBody(1.toBigInteger(), "caption", -3L, listOf(voice))
        }
    }

    @Test fun invalidTicketsAndWavesAreRejected() {
        assertNull(ChatUpload.mediaTarget(reply().copy(command=3)))
        assertNull(ChatUpload.mediaTarget(reply(Value.Object(info.fields - "token"))))
        assertNull(ChatUpload.mediaTarget(reply(Value.Object(info.fields + ("url" to Value.Text("http://omu.okcdn.ru/"))))))
        val target = checkNotNull(ChatUpload.mediaTarget(reply()))
        assertThrows(IllegalArgumentException::class.java) { ChatUpload.mediaAttachment(target,1000,ByteArray(2)) }
        assertFalse(OutgoingAttachmentLimits.acceptsSize(OutgoingAttachmentType.Video, PlaybackSource.LIMIT+1))
    }

    @Test fun voiceEnvelopeIsBoundedAndRetainsBriefPeaks() {
        val sample = VoiceDraft.envelope(List(160) { if (it==71) 32767 else 0 })
        assertEquals(80, sample.size)
        assertEquals(127, sample[35].toInt())
        assertArrayEquals(ByteArray(80),VoiceDraft.envelope(emptyList()))
        assertTrue(VoiceDraft.envelope(listOf(0,10,70)).all { it in 0..127 })
    }
}
