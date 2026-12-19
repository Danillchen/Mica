package mica.android

import org.junit.Assert.*
import org.junit.Test

class AttachmentReplacementTest {
    @Test fun recreatedWindowRetrievesTheSameVolatileDecisionWithoutAutomaticallyConfirming() {
        val state = AttachmentReplacement<String>()
        val selection = mutableListOf("new")
        val existing = mutableSetOf("old")
        assertTrue(state.propose("chat", OutgoingAttachmentType.File, selection, existing))
        val before = requireNotNull(state.forChat("chat"))
        selection.clear()
        existing.clear()

        assertSame(before, state.forChat("chat"))
        assertEquals(listOf("new"), before.selected)
        assertEquals(setOf("old"), before.existingIds)
        assertNull(AttachmentReplacement<String>().forChat("chat"))

        assertSame(before, state.confirm(before, "chat", setOf("old")))
        assertNull(state.confirm(before, "chat", setOf("old")))
        assertNull(state.forChat("chat"))
    }

    @Test fun cancelDoesNotApplyAndCannotCancelAnotherProposal() {
        val state = AttachmentReplacement<String>()
        assertTrue(state.propose("chat", OutgoingAttachmentType.File, listOf("first"), setOf("old")))
        val first = requireNotNull(state.forChat("chat"))
        assertFalse(state.propose("chat", OutgoingAttachmentType.File, listOf("duplicate"), setOf("old")))
        state.cancel(first)
        assertNull(state.confirm(first, "chat", setOf("old")))

        assertTrue(state.propose("chat", OutgoingAttachmentType.Video, listOf("second"), setOf("old")))
        val second = requireNotNull(state.forChat("chat"))
        state.cancel(first)
        assertNull(state.confirm(first, "chat", setOf("old")))
        assertSame(second, state.forChat("chat"))
    }

    @Test fun refusalIsFinalWhenChatOrStagedAttachmentsChanged() {
        val state = AttachmentReplacement<String>()
        assertTrue(state.propose("chat", OutgoingAttachmentType.File, listOf("new"), setOf("old")))
        val oldChat = requireNotNull(state.forChat("chat"))
        state.discardOtherChat("chat")
        assertSame(oldChat, state.forChat("chat"))
        state.discardOtherChat("other chat")
        assertNull(state.forChat("chat"))
        assertNull(state.confirm(oldChat, "other chat", setOf("old")))

        assertTrue(state.propose("chat", OutgoingAttachmentType.File, listOf("new"), setOf("old")))
        val differentChat = requireNotNull(state.forChat("chat"))
        assertNull(state.confirm(differentChat, "other chat", setOf("old")))
        assertNull(state.forChat("chat"))

        assertTrue(state.propose("chat", OutgoingAttachmentType.File, listOf("new"), setOf("old")))
        val oldSet = requireNotNull(state.forChat("chat"))
        assertNull(state.confirm(oldSet, "chat", setOf("changed")))
        assertNull(state.confirm(oldSet, "chat", setOf("old")))
    }

    @Test fun pickerReplacementRemainsAcrossConfigurationButNotAnotherOpeningOrAccount() {
        val state = AttachmentReplacement<String>()
        val scoped = AttachmentPickerScope("retained-model", "account", "chat", 1L)
        val existing = setOf("old")
        assertTrue(state.propose("chat", OutgoingAttachmentType.File, listOf("new"), existing, scoped))
        val before = requireNotNull(state.forChat("chat"))
        state.discardOtherChat("chat", scoped.copy())
        assertSame(before, state.forChat("chat"))
        assertNull(state.confirm(before, "chat", existing, scoped.copy(opening = 2L)))
        assertNull(state.confirm(before, "chat", existing, scoped))

        assertTrue(state.propose("chat", OutgoingAttachmentType.File, listOf("new"), existing, scoped))
        state.discardOtherChat("chat", scoped.copy(accountId = "other"))
        assertNull(state.forChat("chat"))
    }

    @Test fun pickerReplacementCanBeExplicitlyConfirmedDuringHistoryErrorButNeverDuringLoading() {
        val state = AttachmentReplacement<String>()
        val scope = AttachmentPickerScope("retained-model", "account", "chat", 1L)
        val existing = setOf("staged-photo")
        assertTrue(state.propose("chat", OutgoingAttachmentType.File, listOf("picked-document"), existing, scope))
        val proposal = requireNotNull(state.forChat("chat"))
        assertTrue(proposal.canPrepare(scope, AttachmentPickerHistory.Failed))
        assertFalse(proposal.canPrepare(scope, AttachmentPickerHistory.Unavailable))
        assertFalse(proposal.canPrepare(scope.copy(opening = 2L), AttachmentPickerHistory.Failed))
        assertFalse(proposal.canPrepare(null, AttachmentPickerHistory.Failed))

        val confirmed = requireNotNull(state.confirm(proposal, "chat", existing, scope))
        assertEquals(listOf("picked-document"), confirmed.selected)
        assertTrue(matchesAttachmentReplacement(confirmed.existingIds, existing))
        assertFalse(matchesAttachmentReplacement(confirmed.existingIds, existing + "new-photo"))
        assertFalse(matchesAttachmentReplacement(confirmed.existingIds, emptySet()))
        assertFalse(matchesAttachmentReplacement(null, existing))
        assertFalse(matchesAttachmentReplacement(emptySet(), emptySet()))
    }

    @Test fun inAppReplacementCannotUseThePickerOnlyHistoryErrorException() {
        val state = AttachmentReplacement<String>()
        assertTrue(state.propose("chat", OutgoingAttachmentType.Photo, listOf("picked-photo"), setOf("old")))
        val proposal = requireNotNull(state.forChat("chat"))
        assertFalse(proposal.canPrepare(null, AttachmentPickerHistory.Failed))
        assertTrue(proposal.canPrepare(null, AttachmentPickerHistory.Ready))
    }
}
