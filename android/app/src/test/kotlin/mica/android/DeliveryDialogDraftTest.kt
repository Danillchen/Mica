package mica.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeliveryDialogDraftTest {
    private val scope = DeliveryDialogScope("this-process", "owner", "chat", 14, null)

    @Test fun exactActiveComposerRestoresOpenTimeAndSilentWithoutAnySendRequest() {
        val original = DeliveryDialogDraft.open().withTime(2_000).toggleSilent()
        val restored = checkNotNull(DeliveryDialogDraft.restore(scope, original.save(scope)))
        assertTrue(restored.isOpen)
        assertTrue(restored.silent)
        assertEquals(2_000L, restored.scheduledAt)
        assertEquals(original, restored)

        val immediate = DeliveryDialogDraft.open()
        assertEquals(immediate, DeliveryDialogDraft.restore(scope, immediate.save(scope)))
    }

    @Test fun ownerChatOpeningReplyAndProcessMustAllMatch() {
        val saved = DeliveryDialogDraft.open().withTime(2_000).save(scope)
        for (different in listOf(scope.copy(accountId = "other-owner"), scope.copy(accountId = null),
            scope.copy(chatId = "other-chat"), scope.copy(conversationInstance = 15),
            scope.copy(replyId = "reply-id"), scope.copy(processId = "restarted-process"))) {
            assertNull(DeliveryDialogDraft.restore(different, saved))
        }
        val reply = scope.copy(replyId = "reply-id")
        val replyOptions = DeliveryDialogDraft.open().toggleSilent()
        assertEquals(replyOptions, DeliveryDialogDraft.restore(reply, replyOptions.save(reply)))
        assertNull(DeliveryDialogDraft.restore(scope, replyOptions.save(reply)))
    }

    @Test fun closedOrUnknownIdentityCannotSaveAndAClosedDialogIgnoresPickerCallbacks() {
        val closed = DeliveryDialogDraft.Closed
        assertTrue(closed.save(scope).isEmpty())
        assertNull(DeliveryDialogDraft.restore(scope, closed.save(scope)))
        assertEquals(closed, closed.withTime(2_000).toggleSilent())
        val unknown = scope.copy(accountId = null)
        val transient = DeliveryDialogDraft.open().withTime(2_000).toggleSilent()
        assertTrue(transient.isOpen && transient.silent)
        assertTrue(transient.save(unknown).isEmpty())
        val reopened = DeliveryDialogDraft.open()
        assertNull(reopened.scheduledAt)
        assertFalse(reopened.silent)
    }

    @Test fun preservesElapsedTimeAfterRotationAndRejectsMalformedSavedOptions() {
        val saved = DeliveryDialogDraft.open().withTime(2_000).toggleSilent().save(scope)
        val restored = checkNotNull(DeliveryDialogDraft.restore(scope, saved))
        assertEquals(DeliveryScheduleStatus.Expired, deliveryScheduleStatus(restored.scheduledAt, 2_000))
        var sends = 0
        assertFalse(submitDeliveryIfCurrent(restored.scheduledAt, restored.silent, 2_001) { _, _ -> sends++ })
        assertEquals(0, sends)
        assertNull(DeliveryDialogDraft.restore(scope, saved.dropLast(1)))
        assertNull(DeliveryDialogDraft.restore(scope, saved.dropLast(1) + "not-a-boolean"))
        assertNull(DeliveryDialogDraft.restore(scope, saved.dropLast(2) + listOf("not-a-time", "silent")))
    }
}
