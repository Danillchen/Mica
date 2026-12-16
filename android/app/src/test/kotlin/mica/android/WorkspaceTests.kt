package mica.android

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class WorkspaceTests {
    private val noon = LocalDate.of(2026, 7, 10).atTime(12, 0)
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val first = ConversationMessage("1", "8", noon, "Привет", false, false, false)
    private val next = first.copy(id = "2", time = noon + 1_000)

    @Test fun compactRunRequiresSameSideAuthorAndChronology() {
        assertTrue(sameMessageRun(first, next, true))
        assertFalse(sameMessageRun(first, next.copy(senderId = "9"), true))
        assertFalse(sameMessageRun(first, next.copy(outgoing = true), false))
        assertFalse(sameMessageRun(next, first, false))
        assertFalse(sameMessageRun(null, next, false))
        assertFalse(sameMessageRun(first, null, false))
    }

    @Test fun compactRunBoundaryIsFiveMinutes() {
        assertTrue(sameMessageRun(first, next.copy(time = noon + 300_000), false))
        assertFalse(sameMessageRun(first, next.copy(time = noon + 300_001), false))
        assertFalse(sameMessageRun(first, next.copy(time = null), false))
    }

    @Test fun localMidnightStartsAnotherRun() {
        val midnight = LocalDate.of(2026, 7, 11).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertFalse(sameMessageRun(first.copy(time = midnight - 1), next.copy(time = midnight), false))
    }

    @Test fun unknownMembersAndTombstonesDoNotJoin() {
        assertFalse(sameMessageRun(first.copy(senderId = null), next.copy(senderId = null), true))
        assertFalse(sameMessageRun(first.copy(removed = true), next, false))
        assertFalse(sameMessageRun(first, next.copy(removed = true), false))
    }

    @Test fun localPinsUseSavedOrderWithoutReorderingOtherRows() {
        val chats = List(300) { Chat(it.toString(), "Чат $it", "") }
        assertSame(chats, orderLocalChats(chats, emptyList()))
        val ordered = orderLocalChats(chats, listOf("18", "missing", "3", "18"))
        assertEquals(listOf("18", "3"), ordered.filter { it.pinned }.map { it.id })
        assertEquals(chats.filterNot { it.id == "18" || it.id == "3" }, ordered.drop(2))
        assertSame(chats.first(), ordered[2])
        assertEquals(chats, orderLocalChats(ordered, emptyList()).sortedBy { it.id.toInt() })
    }

    @Test fun chatSearchRetainsTheVisiblePinOrder() {
        val rows = listOf(Chat("1", "Артём Иванов", ""), Chat("2", "Иванов Артём", ""), Chat("3", "Андрей", ""))
        val found = orderLocalChats(rows, listOf("2")).matching("АРТЕМ ива")
        assertEquals(listOf("2", "1"), found.map { it.id })
    }
}
