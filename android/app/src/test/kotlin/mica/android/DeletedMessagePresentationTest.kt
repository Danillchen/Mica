package mica.android

import mica.network.ChatKind
import org.junit.Assert.*
import org.junit.Test

class DeletedMessagePresentationTest {
    private val chat = Chat("1", "Fixture", "", kind = ChatKind.DIALOG)
    private val incoming = ConversationMessage("4", "2", 100, "Уже полученный текст", false, false, false)

    @Test fun retainedTextIsPresentationOnlyAndDoesNotRestoreTheDeletedRow() {
        val previews = DeletedMessagePreview()
        previews.observeLive(chat.id, incoming.id, true, incoming.text)
        val removed = ConversationMerge.reconcile(incoming, incoming.copy(text = null, removed = true, partial = true))
        val bodyForDisplay = previews.observeRemoval(chat.id, removed.id)

        assertEquals(incoming.text, bodyForDisplay)
        assertTrue(removed.removed)
        assertNull(removed.text)
        assertEquals(MessageActionRights(), messageActionRights(chat, removed))
        assertEquals(removed, ConversationMerge.reconcile(removed, incoming))

        previews.setEnabled(false)
        assertNull(previews.textFor(chat.id, removed.id))
        assertEquals(MessageActionRights(), messageActionRights(chat, removed))
    }

    @Test fun explicitlyDeletedOnThisDeviceNeverShowsItsFormerIncomingText() {
        val previews = DeletedMessagePreview()
        previews.observeLive(chat.id, incoming.id, true, incoming.text)
        previews.discard(chat.id, incoming.id)
        assertNull(previews.observeRemoval(chat.id, incoming.id))
        assertTrue(previews.snapshot().isEmpty())
    }
}
