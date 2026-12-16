package mica.android

import mica.network.ChatSend
import org.junit.Assert.*
import org.junit.Test

class ConversationExchangeTests {

    private fun message(
        id: Long,
        time: Long?,
        text: String = "Message $id",
        outgoing: Boolean = false
    ) = ConversationMessage(
        id = id.toString(),
        senderId = if (outgoing) "1" else "2",
        time = time,
        text = text,
        outgoing = outgoing,
        removed = false,
        hasAttachments = false
    )

    @Test
    fun insertsIncomingMessage() {
        val current = listOf(message(1, 100))

        val result = ConversationMerge.merge(
            current,
            listOf(message(2, 200))
        )

        assertEquals(2, result.size)
        assertEquals("2", result.last().id)
    }

    @Test
    fun deduplicatesServerAcknowledgementAndEvent() {
        val sent = message(
            10, 100,
            outgoing = true
        )

        val result = ConversationMerge.merge(
            listOf(sent),
            listOf(sent.copy())
        )

        assertEquals(1, result.size)
        assertTrue(result.first().outgoing)
    }

    @Test
    fun deduplicatesRepeatedIncomingEvents() {
        val incoming = message(1, 100)

        val result = ConversationMerge.merge(
            emptyList(),
            listOf(incoming, incoming, incoming)
        )

        assertEquals(1, result.size)
    }

    @Test
    fun preservesChronologicalOrder() {
        val result = ConversationMerge.merge(
            listOf(message(3, 300)),
            listOf(
                message(2, 200),
                message(1, 100)
            )
        )

        assertEquals(
            listOf("1", "2", "3"),
            result.map { it.id }
        )
    }

    @Test
    fun ordersEqualTimestampsByNumericId() {
        val result = ConversationMerge.merge(
            listOf(message(10, 100)),
            listOf(message(2, 100))
        )

        assertEquals(
            listOf("2", "10"),
            result.map { it.id }
        )
    }

    @Test
    fun preservesExistingConfirmedMessage() {
        val original = message(
            1, 100, "Original", true
        )

        val duplicate = message(
            1, 100, "Duplicate", false
        )

        val result = ConversationMerge.merge(
            listOf(original),
            listOf(duplicate)
        )

        assertEquals(original, result.single())
    }

    @Test
    fun handlesEmptyEventBatch() {
        val current = listOf(message(1, 100))

        val result = ConversationMerge.merge(
            current,
            emptyList()
        )

        assertEquals(current, result)
    }

    @Test
    fun acceptsOrdinaryText() {
        assertTrue(
            ChatSend.validText("Test message")
        )

        assertTrue(
            ChatSend.validText("Hello Mica")
        )
    }

    @Test
    fun acceptsMultilineText() {
        assertTrue(
            ChatSend.validText(
                "First line\nSecond line"
            )
        )
    }

    @Test
    fun rejectsBlankMessages() {
        assertFalse(ChatSend.validText(""))
        assertFalse(ChatSend.validText("   "))
        assertFalse(ChatSend.validText("\n\t"))
    }

    @Test
    fun validatesUtf8ByteLimit() {
        assertTrue(
            ChatSend.validText("a".repeat(4096))
        )

        assertFalse(
            ChatSend.validText("a".repeat(4097))
        )

        assertTrue(
            ChatSend.validText(
                "\u0410".repeat(2048)
            )
        )

        assertFalse(
            ChatSend.validText(
                "\u0410".repeat(2049)
            )
        )
    }

    @Test
    fun rejectsInvalidControlCharacters() {
        assertFalse(
            ChatSend.validText("Test\u0000message")
        )

        assertFalse(
            ChatSend.validText("Test\u001Bmessage")
        )
    }
}