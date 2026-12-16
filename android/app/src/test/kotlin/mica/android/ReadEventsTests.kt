package mica.android

import mica.protocol.Packet
import mica.protocol.Value
import mica.network.ChatRead
import org.junit.Assert.*
import org.junit.Test

class ReadEventsTests {

    private val ownId = 1.toBigInteger()
    private val timestamp = 1796068800000L

    private fun number(value: Long) =
        Value.Integer(value.toBigInteger())

    private fun body(
        vararg fields: Pair<String, Value>
    ) = Value.Object(mapOf(*fields))

    private fun event(
        userId: Long = 1,
        unread: Long = 0,
        mark: Long = timestamp,
        setAsUnread: Boolean = false
    ) = Packet(
        10, 0, 1, 130,
        body(
            "chatId" to number(7),
            "userId" to number(userId),
            "mark" to number(mark),
            "unread" to number(unread),
            "setAsUnread" to Value.Bool(setAsUnread)
        )
    )

    @Test
    fun parsesOwnReadEvent() {
        val result = requireNotNull(
            ReadEvents.parse(event(), ownId)
        )

        assertTrue(result.ownRead)
        assertEquals("7", result.chatId)
        assertEquals(ownId, result.userId)
    }

    @Test
    fun parsesPeerReadEvent() {
        val result = requireNotNull(
            ReadEvents.parse(
                event(userId = 2),
                ownId
            )
        )

        assertFalse(result.ownRead)
        assertEquals(2.toBigInteger(), result.userId)
    }

    @Test
    fun preservesServerUnreadCount() {
        val result = requireNotNull(
            ReadEvents.parse(
                event(unread = 5),
                ownId
            )
        )

        assertEquals(5, result.unread)
    }

    @Test
    fun acceptsZeroUnreadCount() {
        val result = requireNotNull(
            ReadEvents.parse(event(), ownId)
        )

        assertEquals(0, result.unread)
    }

    @Test
    fun rejectsNegativeUnreadCount() {
        val result = requireNotNull(
            ReadEvents.parse(
                event(unread = -1),
                ownId
            )
        )

        assertNull(result.unread)
    }

    @Test
    fun preventsUnreadIntegerOverflow() {
        val result = requireNotNull(
            ReadEvents.parse(
                event(unread = Long.MAX_VALUE),
                ownId
            )
        )

        assertEquals(
            Int.MAX_VALUE,
            result.unread
        )
    }

    @Test
    fun preservesObservedMark() {
        val result = requireNotNull(
            ReadEvents.parse(event(), ownId)
        )

        assertEquals(timestamp, result.mark)
    }

    @Test
    fun rejectsNegativeMark() {
        val result = requireNotNull(
            ReadEvents.parse(
                event(mark = -1),
                ownId
            )
        )

        assertNull(result.mark)
    }

    @Test
    fun detectsSetAsUnread() {
        val result = requireNotNull(
            ReadEvents.parse(
                event(
                    unread = 1,
                    setAsUnread = true
                ),
                ownId
            )
        )

        assertEquals(true, result.setAsUnread)
    }

    @Test
    fun ignoresDifferentOpcode() {
        assertNull(
            ReadEvents.parse(
                event().copy(opcode = 128),
                ownId
            )
        )
    }

    @Test
    fun ignoresUnexpectedCommand() {
        assertNull(
            ReadEvents.parse(
                event().copy(command = 1),
                ownId
            )
        )
    }

    @Test
    fun rejectsUnknownOwnUser() {
        assertNull(
            ReadEvents.parse(event(), null)
        )
    }

    @Test
    fun rejectsMissingUserId() {
        val packet = event().copy(
            body = body(
                "chatId" to number(7)
            )
        )

        assertNull(
            ReadEvents.parse(packet, ownId)
        )
    }

    @Test
    fun rejectsErrorEvent() {
        val packet = event().copy(
            body = body(
                "chatId" to number(7),
                "userId" to number(1),
                "error" to Value.Text("Test error")
            )
        )

        assertNull(
            ReadEvents.parse(packet, ownId)
        )
    }

    @Test
    fun buildsReadRequest() {
        val request = ChatRead.requestBody(
            7.toBigInteger(),
            42.toBigInteger(),
            timestamp
        )

        assertEquals(50, ChatRead.OPCODE)

        assertEquals(
            Value.Text("READ_MESSAGE"),
            request.fields["type"]
        )

        assertEquals(
            number(7),
            request.fields["chatId"]
        )

        assertEquals(
            number(42),
            request.fields["messageId"]
        )

        assertEquals(
            number(timestamp),
            request.fields["mark"]
        )
    }

    @Test
    fun acceptsConfirmedReadResponse() {
        val packet = Packet(
            10, 1, 1, 50,
            body(
                "unread" to number(2),
                "mark" to number(timestamp)
            )
        )

        val result = requireNotNull(
            ChatRead.result(packet)
        )

        assertEquals(
            2.toBigInteger(),
            result.unread
        )

        assertEquals(
            timestamp.toBigInteger(),
            result.mark
        )
    }

    @Test
    fun rejectsUnconfirmedReadResponse() {
        val packet = Packet(
            10, 3, 1, 50,
            body(
                "error" to Value.Text("Rejected")
            )
        )

        assertNull(ChatRead.result(packet))
    }

    @Test
    fun rejectsIncompleteReadResponse() {
        val packet = Packet(
            10, 1, 1, 50,
            body(
                "mark" to number(timestamp)
            )
        )

        assertNull(ChatRead.result(packet))
    }
}