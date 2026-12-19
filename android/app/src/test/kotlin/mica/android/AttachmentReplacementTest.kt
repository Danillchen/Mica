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
}
