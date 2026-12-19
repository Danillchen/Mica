package mica.android

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class ConversationCalendar(val zone: ZoneId, val today: LocalDate) {
    fun label(day: LocalDate): String = when {
        day == today -> "Сегодня"
        day == today.minusDays(1) -> "Вчера"
        day.year == today.year -> day.format(dayFormat)
        else -> day.format(yearFormat) + " г."
    }

    fun millisUntilNextDay(now: Instant): Long = Duration.between(
        now, today.plusDays(1).atStartOfDay(zone).toInstant()
    ).toMillis().coerceAtLeast(1L)

    companion object {
        private val russian = Locale.forLanguageTag("ru-RU")
        private val dayFormat = DateTimeFormatter.ofPattern("d MMMM", russian)
        private val yearFormat = DateTimeFormatter.ofPattern("d MMMM yyyy", russian)

        fun at(now: Instant, zone: ZoneId): ConversationCalendar =
            ConversationCalendar(zone, now.atZone(zone).toLocalDate())
    }
}

internal fun messageDay(timestamp: Long?, zone: ZoneId = ZoneId.systemDefault()): LocalDate? =
    timestamp?.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")

internal fun conversationTime(timestamp: Long?, zone: ZoneId): String =
    timestamp?.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).format(timeFormat) }.orEmpty()
