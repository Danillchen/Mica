package mica.android

import org.junit.Assert.*
import org.junit.Test

class ConversationEditTargetTest {
    private data class Row(val id: String, val text: String = id, val removed: Boolean = false)
    private val edit = ConversationComposerScope("chat", 7L, "12", 4L)
    private val ordinary = ConversationComposerScope("chat", 7L, null)

    @Test fun oldSaveAndEditInputCannotActOnTheOrdinaryComposerAfterDeletion() {
        assertTrue(edit.matches("chat", 7L, "12", 4L))
        assertFalse(edit.matches("chat", 7L, null, null))
        assertFalse(ordinary.matches("chat", 7L, "12", 4L))
        assertTrue(ordinary.matches("chat", 7L, null, null))
    }

    @Test fun aDifferentRowChatOrReopenedConversationCannotReuseTheAction() {
        assertFalse(edit.matches("chat", 7L, "13", 4L))
        assertFalse(edit.matches("another", 7L, "12", 4L))
        assertFalse(edit.matches("chat", 8L, "12", 4L))
    }

    @Test fun reopeningSameEditorDoesNotReactivateAnyOldComposerCallback() {
        val reopened = ConversationComposerScope("chat", 7L, "12", 5L)
        assertFalse(edit.matches("chat", 7L, "12", 5L))
        assertTrue(reopened.matches("chat", 7L, "12", 5L))
        assertNotEquals(edit, reopened)
        assertFalse(ConversationComposerScope("chat", 7L, "12").matches("chat", 7L, "12", null))
    }

    @Test fun confirmedRemovalRestoresTheSeparateOrdinaryTextAndMarks() {
        val restored = restoreOrdinaryDraftForRemovedEdit("chat", "12", "chat", "12",
            "separate draft", listOf("bold", "mention"))
        assertEquals(RestoredOrdinaryDraft("separate draft", listOf("bold", "mention")), restored)
        assertEquals(RestoredOrdinaryDraft<String>("", emptyList()),
            restoreOrdinaryDraftForRemovedEdit("chat", "12", "chat", "12", "", emptyList<String>()))
    }

    @Test fun deletionDoesNotRestoreOverAnUnrelatedEditOrOrdinaryDraft() {
        assertNull(restoreOrdinaryDraftForRemovedEdit("chat", "12", "chat", "13", "ordinary", listOf("bold")))
        assertNull(restoreOrdinaryDraftForRemovedEdit("chat", "12", "another", "12", "ordinary", listOf("bold")))
        assertNull(restoreOrdinaryDraftForRemovedEdit("chat", null, "chat", "12", "ordinary", listOf("bold")))
    }

    @Test fun saveResolvesTheFreshUniqueExactMessage() {
        val latest = Row("12", "updated during edit")
        assertSame(latest, resolve(listOf(Row("13"), latest)))
        assertNull(resolve(listOf(Row("13"))))
        assertNull(resolve(listOf(Row("12"), latest)))
    }

    @Test fun tombstoneOrAlreadyObservedBufferedRemovalBlocksSave() {
        val old = Row("12", "old timeline row")
        assertNull(resolve(listOf(old.copy(removed = true))))
        assertNull(resolve(listOf(old), removalObserved = true))
        assertNull(resolve(listOf(old, old.copy(removed = true))))
        assertSame(old, resolve(listOf(old)))
    }

    @Test fun unversionedAcknowledgementCannotBorrowNewerKnownRevision() {
        assertEquals(EditAcknowledgementRevision.PreserveCanonical, acknowledgement(90L, 91L, null))
        assertEquals(EditAcknowledgementRevision.PreserveCanonical, acknowledgement(null, 91L, null))
        assertEquals(EditAcknowledgementRevision.PreserveCanonical, acknowledgement(90L, 90L, null, changed = true))
    }

    @Test fun unversionedAckCannotOverwriteAnEditThatIsStillBuffered() {
        assertEquals(EditAcknowledgementRevision.PreserveCanonical,
            editAcknowledgementRevision(null, null, null, canonicalContentChanged = false, bufferedMutationChanged = true))
    }

    @Test fun unversionedAcknowledgementCanUseOnlyUnchangedDispatchBasis() {
        assertEquals(EditAcknowledgementRevision.Apply(90L), acknowledgement(90L, 90L, null))
        assertEquals(EditAcknowledgementRevision.Apply(90L), acknowledgement(90L, 89L, null))
        assertEquals(EditAcknowledgementRevision.Apply(null), acknowledgement(null, null, null))
    }

    @Test fun versionedAcknowledgementUsesItsOwnRevisionWithoutOverwritingLaterEdit() {
        assertEquals(EditAcknowledgementRevision.PreserveCanonical, acknowledgement(90L, 92L, 91L))
        assertEquals(EditAcknowledgementRevision.PreserveCanonical, acknowledgement(91L, null, 90L))
        assertEquals(EditAcknowledgementRevision.Apply(93L), acknowledgement(90L, 92L, 93L, changed = true))
    }

    private fun acknowledgement(basis: Long?, current: Long?, response: Long?, changed: Boolean = false) =
        editAcknowledgementRevision(basis, current, response, changed)

    private fun resolve(timeline: List<Row>, removalObserved: Boolean = false) =
        resolveLiveEditMessage("12", timeline, removalObserved, Row::id, Row::removed)
}
