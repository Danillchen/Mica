package mica.android

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ConversationCalendarTest {
    private val utc = ZoneId.of("UTC")

    @Test fun yesterdayChangesWithoutTheMessageTimestampChanging() {
        val before = Instant.parse("2026-12-19T23:59:59.999Z")
        val after = before.plusMillis(1)
        val date = LocalDate.of(2026, 12, 19)
        val oldCalendar = ConversationCalendar.at(before, utc)
        val newCalendar = ConversationCalendar.at(after, utc)

        assertEquals(1L, oldCalendar.millisUntilNextDay(before))
        assertEquals("Сегодня", oldCalendar.label(date))
        assertEquals("Вчера", newCalendar.label(date))
        assertEquals("Сегодня", newCalendar.label(date.plusDays(1)))
    }

    @Test fun messagesNearMidnightCanMoveGroupsAndHoursWhenTheZoneChanges() {
        val first = Instant.parse("2026-12-31T22:58:00Z").toEpochMilli()
        val second = Instant.parse("2026-12-31T23:01:00Z").toEpochMilli()
        val paris = ZoneId.of("Europe/Paris")

        assertEquals(messageDay(first, utc), messageDay(second, utc))
        assertNotEquals(messageDay(first, paris), messageDay(second, paris))
        assertEquals("23:01", conversationTime(second, utc))
        assertEquals("00:01", conversationTime(second, paris))
        assertEquals(LocalDate.of(2027, 1, 1), messageDay(second, paris))
    }

    @Test fun scheduleUsesLocalMidnightOnBothShortAndLongDstDays() {
        val berlin = ZoneId.of("Europe/Berlin")
        val shortDay = Instant.parse("2026-03-28T23:00:00Z")
        val longDay = Instant.parse("2026-10-24T22:00:00Z")
        assertEquals(23 * 3_600_000L, ConversationCalendar.at(shortDay, berlin).millisUntilNextDay(shortDay))
        assertEquals(25 * 3_600_000L, ConversationCalendar.at(longDay, berlin).millisUntilNextDay(longDay))
    }

    @Test fun yesterdayCrossesTheNewYearAndOlderDatesIncludeTheirYear() {
        val newYear = ConversationCalendar.at(Instant.parse("2027-01-01T10:00:00Z"), utc)
        assertEquals("Вчера", newYear.label(LocalDate.of(2026, 12, 31)))
        assertEquals("30 декабря 2026 г.", newYear.label(LocalDate.of(2026, 12, 30)))
        assertEquals("3 января", newYear.label(LocalDate.of(2027, 1, 3)))
        assertNull(messageDay(null, utc))
        assertNull(messageDay(0L, utc))
        assertEquals("", conversationTime(-1L, utc))
    }
}
