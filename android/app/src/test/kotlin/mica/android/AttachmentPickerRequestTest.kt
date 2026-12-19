package mica.android

import org.junit.Assert.*
import org.junit.Test

class AttachmentPickerRequestTest {
    private val scope = AttachmentPickerScope("retained-model", "account", "original-chat", 7L)

    @Test fun configurationRecreationPreservesOnlyExactPickerRoutingMetadata() {
        for (type in listOf(OutgoingAttachmentType.Photo, OutgoingAttachmentType.Video, OutgoingAttachmentType.File)) {
            val request = AttachmentPickerRequest(scope, type)
            val saved = request.save()
            assertEquals(listOf("retained-model", "account", "original-chat", "7", type.name), saved)
            val restored = checkNotNull(AttachmentPickerRequest.restore(saved))
            assertEquals(request, restored)
            assertTrue(restored.matches(scope.copy(), type))
        }
    }

    @Test fun resultCannotMoveToAnotherOpeningAccountProcessChatOrPicker() {
        val request = AttachmentPickerRequest(scope, OutgoingAttachmentType.Photo)
        assertTrue(request.matches(scope, OutgoingAttachmentType.Photo))
        for (different in listOf(null, scope.copy(chatId = "other"), scope.copy(accountId = "other"),
            scope.copy(ownerLifetime = "new-process"), scope.copy(opening = 8L))) {
            assertFalse(request.matches(different, OutgoingAttachmentType.Photo))
        }
        assertFalse(request.matches(scope, OutgoingAttachmentType.File))
    }

    @Test fun sameOpeningCanKeepFilesLocallyEvenWhenCachedHistoryRefreshFails() {
        val request = AttachmentPickerRequest(scope, OutgoingAttachmentType.File)
        assertTrue(request.canStageLocally(scope, request.type, AttachmentPickerHistory.Ready))
        assertTrue(request.canStageLocally(scope.copy(), request.type, AttachmentPickerHistory.Failed))
        assertFalse(request.canStageLocally(scope, request.type, AttachmentPickerHistory.Unavailable))
        assertFalse(request.canStageLocally(scope.copy(opening = 8L), request.type, AttachmentPickerHistory.Failed))
        assertFalse(request.canStageLocally(scope, OutgoingAttachmentType.Photo, AttachmentPickerHistory.Failed))
    }

    @Test fun missingObservedAccountDoesNotMakeAnUnscopedResult() {
        val accountNotReported = scope.copy(accountId = null)
        val request = AttachmentPickerRequest(accountNotReported, OutgoingAttachmentType.Video)
        assertEquals(request, AttachmentPickerRequest.restore(request.save()))
        assertTrue(request.matches(accountNotReported, request.type))
        assertFalse(request.matches(scope, request.type))
        assertFalse(request.matches(accountNotReported.copy(ownerLifetime = "new-process"), request.type))
    }

    @Test fun malformedOrUnsupportedStateIsIgnored() {
        for (saved in listOf(null, emptyList(), listOf("chat"), listOf("chat", "Photo"),
            listOf("owner", "account", "chat", "1", "Voice"), listOf("owner", "account", "chat", "1", "Other"),
            listOf("owner", "account", "chat", "0", "Photo"), listOf("owner", " ", "chat", "1", "Photo"),
            listOf("", "account", "chat", "1", "Photo"), listOf("owner", "account", "", "1", "Photo"))) {
            assertNull(AttachmentPickerRequest.restore(saved))
        }
    }
}
