package mica.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutgoingAttachmentRemovalLabelTest {
    @Test fun singleAttachmentKeepsConciseRemovalAction() {
        assertEquals("Удалить вложение", outgoingAttachmentRemovalLabel(0, 1, "отчёт.pdf"))
    }

    @Test fun matchingNamesStillHaveDistinctActions() {
        assertEquals("Удалить вложение 1 из 2: отчёт.pdf", outgoingAttachmentRemovalLabel(0, 2, "отчёт.pdf"))
        assertEquals("Удалить вложение 2 из 2: отчёт.pdf", outgoingAttachmentRemovalLabel(1, 2, "отчёт.pdf"))
    }

    @Test fun missingNameStillAnnouncesThePosition() {
        assertEquals("Удалить вложение 2 из 3", outgoingAttachmentRemovalLabel(1, 3, "  "))
    }

    @Test fun longFileNameIsShortenedWithoutSplittingSupplementaryCharacters() {
        val visibleName = "a".repeat(63) + "📎"
        val file = " $visibleName остаток.pdf "
        assertEquals("Удалить вложение 1 из 2: $visibleName…", outgoingAttachmentRemovalLabel(0, 2, file))
    }

    @Test fun localRemovalStripIsOnlyForActiveHistoryErrorWithAttachments() {
        val scope = ErrorDraftAttachmentScope("chat", "account", 7L)
        fun controls(failed: Boolean, active: Boolean, ids: List<String>) =
            ErrorDraftAttachmentControls.forHistoryError(scope, failed, active, locked = false, stagedIds = ids)
        assertNull(controls(failed = false, active = true, ids = listOf("file"))) // Loading/Ready use their existing UI.
        assertNull(controls(failed = true, active = false, ids = listOf("file")))
        assertNull(controls(failed = true, active = true, ids = emptyList()))
        assertTrue(checkNotNull(controls(failed = true, active = true, ids = listOf("file"))).removalEnabled)
    }

    @Test fun historyErrorTargetsOnlyTheExactStillStagedItemInThatOpening() {
        val scope = ErrorDraftAttachmentScope("chat", "account", 7L)
        val staged = mutableListOf("file-a", "file-b")
        val original = checkNotNull(ErrorDraftAttachmentControls.forHistoryError(scope, true, true, false, staged))
        assertEquals("file-a", original.removalId(scope, "file-a"))
        staged.remove("file-a") // Synthetic result; there is no filesystem or outgoing operation in this test.
        val current = checkNotNull(ErrorDraftAttachmentControls.forHistoryError(scope, true, true, false, staged))
        assertNull(current.removalId(scope, "file-a"))
        assertEquals("file-b", current.removalId(scope, "file-b"))
        assertNull(current.removalId(scope.copy(opening = 8L), "file-b"))
        assertNull(current.removalId(scope.copy(accountId = "other"), "file-b"))
        assertNull(current.removalId(scope.copy(chatId = "other"), "file-b"))
    }

    @Test fun voiceIsRemovableByItsExactIdOnlyWhileTheLocalDraftIsUnlocked() {
        val scope = ErrorDraftAttachmentScope("chat", "account", 7L)
        val locked = checkNotNull(ErrorDraftAttachmentControls.forHistoryError(scope, true, true, true, listOf("voice-recording")))
        assertFalse(locked.removalEnabled)
        assertNull(locked.removalId(scope, "voice-recording"))
        val ready = checkNotNull(ErrorDraftAttachmentControls.forHistoryError(scope, true, true, false, listOf("voice-recording")))
        assertEquals("voice-recording", ready.removalId(scope, "voice-recording"))
        assertNull(ready.removalId(scope, "voice.ogg"))
    }
}
