package mica.android

import org.junit.Assert.*
import org.junit.Test

class AttachmentPickerRequestTest {
    @Test fun restorePreservesChatAndExactPicker() {
        for (type in listOf(OutgoingAttachmentType.Photo, OutgoingAttachmentType.Video, OutgoingAttachmentType.File)) {
            val request = AttachmentPickerRequest("original-chat", type)
            assertEquals(request, AttachmentPickerRequest.restore(request.save()))
        }
    }

    @Test fun resultIsNotReroutedToAnotherOrMissingChat() {
        val request = AttachmentPickerRequest("original-chat", OutgoingAttachmentType.Photo)
        assertEquals("original-chat", request.resultChat("original-chat"))
        assertNull(request.resultChat("another-chat"))
        assertNull(request.resultChat(null))
    }

    @Test fun malformedOrUnsupportedStateIsIgnored() {
        for (saved in listOf(null, emptyList(), listOf("chat"), listOf("", "Photo"),
            listOf("chat", "Voice"), listOf("chat", "Other"), listOf("chat", "Photo", "extra"))) {
            assertNull(AttachmentPickerRequest.restore(saved))
        }
    }
}
