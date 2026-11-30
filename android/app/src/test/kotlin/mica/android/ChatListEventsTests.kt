package mica.android

import mica.protocol.Packet
import mica.protocol.Value
import org.junit.Assert.*
import org.junit.Test

class ChatListEventsTests {

    private fun number(value: Long) =
        Value.Integer(value.toBigInteger())

    private fun message(
        id: Long,
        sender: Long,
        time: Long
    ): Packet = Packet(
        10, 0, 0, 128,
        Value.Object(
            mapOf(
                "chatId" to number(5),
                "id" to number(id),
                "sender" to number(sender),
                "time" to number(time),
                "text" to Value.Text("Synthetic")
            )
        )
    )

    @Test
    fun incomingUpdatesAndDeduplicates() {
        val updater = ChatListEvents(7.toBigInteger())

        val chats = listOf(
            Chat("6", "Other", "", messageTime = 200),
            Chat("5", "Test", "", unread = 0, messageTime = 100)
        )

        val event = message(1, 8, 300)
        val result = updater.apply(chats, event) { "12:00" }

        assertEquals("5", result.first().id)
        assertEquals("Synthetic", result.first().preview)
        assertEquals(1, result.first().unread)

        assertSame(
            result,
            updater.apply(result, event) { "12:00" }
        )
    }

    @Test
    fun ownMessageDoesNotIncreaseUnread() {
        val updater = ChatListEvents(7.toBigInteger())
        val chats = listOf(Chat("5", "Test", "", unread = 2))

        val result = updater.apply(
            chats, message(1, 7, 300)
        ) { "12:00" }

        assertEquals(2, result.first().unread)
        assertEquals("Synthetic", result.first().preview)
    }

    @Test
    fun unknownUnreadRemainsAnEstimate() {
        val updater = ChatListEvents(7.toBigInteger())
        val chats = listOf(Chat("5", "Test", ""))

        val result = updater.apply(
            chats, message(1, 8, 300)
        ) { "12:00" }

        assertEquals(1, result.first().unread)
        assertTrue(result.first().unreadLowerBound)
    }

    @Test
    fun olderEventDoesNotReplaceLatest() {
        val updater = ChatListEvents(7.toBigInteger())
        val chats = listOf(
            Chat("5", "Test", "", messageTime = 500)
        )

        assertSame(
            chats,
            updater.apply(
                chats, message(1, 8, 300)
            ) { "12:00" }
        )
    }
}