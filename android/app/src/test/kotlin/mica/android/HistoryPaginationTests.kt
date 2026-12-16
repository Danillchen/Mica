package mica.android

import org.junit.Assert.*
import org.junit.Test

class HistoryPaginationTests {

    private fun message(
        id: Long,
        time: Long?,
        text: String = "Message $id"
    ) = ConversationMessage(
        id = id.toString(),
        senderId = "1",
        time = time,
        text = text,
        outgoing = false,
        removed = false,
        hasAttachments = false
    )

    @Test
    fun prependsOlderMessages() {
        val current = listOf(
            message(3, 300),
            message(4, 400)
        )

        val older = listOf(
            message(1, 100),
            message(2, 200)
        )

        val result = HistoryPagination.merge(
            current, older, 300
        )

        assertEquals(
            listOf("1", "2", "3", "4"),
            result.messages.map { it.id }
        )

        assertTrue(result.hasMore)
    }

    @Test
    fun removesDuplicateMessages() {
        val current = listOf(
            message(2, 200),
            message(3, 300)
        )

        val older = listOf(
            message(1, 100),
            message(1, 100),
            message(2, 200)
        )

        val result = HistoryPagination.merge(
            current, older, 200
        )

        assertEquals(
            listOf("1", "2", "3"),
            result.messages.map { it.id }
        )
    }

    @Test
    fun sortsChronologically() {
        val result = HistoryPagination.merge(
            current = listOf(
                message(4, 400),
                message(3, 300)
            ),
            older = listOf(
                message(2, 200),
                message(1, 100)
            ),
            oldest = 300
        )

        assertEquals(
            listOf(100L, 200L, 300L, 400L),
            result.messages.map { it.time }
        )
    }

    @Test
    fun sortsEqualTimestampsByNumericId() {
        val result = HistoryPagination.merge(
            current = listOf(
                message(10, 100)
            ),
            older = listOf(
                message(2, 100),
                message(1, 50)
            ),
            oldest = 100
        )

        assertEquals(
            listOf("1", "2", "10"),
            result.messages.map { it.id }
        )

        assertTrue(result.hasMore)
    }

    @Test
    fun handlesEmptyServerResponse() {
        val current = listOf(
            message(1, 100)
        )

        val result = HistoryPagination.merge(
            current, emptyList(), 100
        )

        assertEquals(current, result.messages)
        assertFalse(result.hasMore)
    }

    @Test
    fun stopsWhenServerRepeatsSamePage() {
        val current = listOf(
            message(1, 100),
            message(2, 200)
        )

        val result = HistoryPagination.merge(
            current, current, 100
        )

        assertEquals(current, result.messages)
        assertFalse(result.hasMore)
    }

    @Test
    fun handlesMissingTimestamps() {
        val result = HistoryPagination.merge(
            current = listOf(
                message(3, 300)
            ),
            older = listOf(
                message(1, null),
                message(2, 200)
            ),
            oldest = 300
        )

        assertEquals(
            listOf("1", "2", "3"),
            result.messages.map { it.id }
        )

        assertTrue(result.hasMore)
    }

    @Test
    fun preservesExistingMessageContent() {
        val current = listOf(
            message(2, 200, "Original content")
        )

        val older = listOf(
            message(1, 100),
            message(2, 200, "Duplicate content")
        )

        val result = HistoryPagination.merge(
            current, older, 200
        )

        assertEquals(
            "Original content",
            result.messages.last().text
        )
    }
}