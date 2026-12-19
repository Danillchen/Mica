package mica.android

import org.junit.Assert.*
import org.junit.Test

class MessagePinIntentTest {
    private data class Row(val id: String, val text: String = id, val removed: Boolean = false)
    private val a = Row("a")
    private val b = Row("b")
    private val pin = MessagePinIntent("chat", a.id, MessagePinOperation.Pin)
    private val unpin = MessagePinIntent("chat", a.id, MessagePinOperation.Unpin)

    @Test fun unpinDoesNotRetargetToAReplacementOrEmptyHeader() {
        assertEquals(MessagePinResolution.Unpin, resolve(unpin, a.id, listOf(a, b)))
        assertNull(resolve(unpin, b.id, listOf(a, b)))
        assertNull(resolve(unpin, null, listOf(a, b)))
    }

    @Test fun unpinOutsideLoadedHistoryStillUsesTheExactHeaderButRejectsTombstone() {
        assertEquals(MessagePinResolution.Unpin, resolve(unpin, a.id, listOf(b)))
        assertNull(resolve(unpin, a.id, listOf(a.copy(removed = true), b)))
    }

    @Test fun pinUsesFreshExactMessageAndDoesNotConvertToUnpin() {
        val refreshed = a.copy(text = "edited after opening")
        assertSame(refreshed, (resolve(pin, b.id, listOf(b, refreshed)) as MessagePinResolution.Pin).message)
        assertNull(resolve(pin, a.id, listOf(refreshed, b)))
    }

    @Test fun pinCannotSwitchToAReplacementRowOrUseADeletedSnapshot() {
        assertNull(resolve(pin, null, listOf(b)))
        assertNull(resolve(pin, null, listOf(a.copy(removed = true), b)))
        assertNull(resolve(pin, null, listOf(a, a.copy(removed = true))))
        assertNull(resolve(pin, null, listOf(a.copy(removed = true), a)))
    }

    @Test fun differentConversationCannotConfirmEitherIntentEvenWithSameMessageId() {
        assertNull(resolve(pin, null, listOf(a), currentChat = "different"))
        assertNull(resolve(unpin, a.id, listOf(a), currentChat = "different"))
    }

    @Test fun ambiguousOrBlankTargetFailsClosed() {
        assertNull(resolve(pin, null, listOf(a, a.copy(text = "duplicate"))))
        assertNull(resolve(unpin, a.id, listOf(a, a.copy(text = "duplicate"))))
        assertNull(resolve(MessagePinIntent("chat", " ", MessagePinOperation.Pin), null, listOf(Row(" "))))
    }

    private fun resolve(intent: MessagePinIntent, header: String?, rows: List<Row>, currentChat: String = "chat") =
        intent.resolve(currentChat, header, rows, Row::id, Row::removed)
}
