package io.github.lturcsanyi.gtodo.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

data class Tab(val calendarId: Long, val name: String)

data class Settings(
    val tabs: List<Tab> = emptyList(),  // ordered, 1..MAX_TABS
    val defaultCalendarId: Long? = null, // tab shown on cold start
    val doneCalendarId: Long? = null,    // "Complete" copies the event here
    val historyDays: Int? = null,        // how far back the lists go; null = all history
) {
    val isComplete: Boolean get() = tabs.isNotEmpty() && doneCalendarId != null

    // Keep `current` if it's still a tab; else the default; else the first tab.
    fun pickTab(current: Long?): Long? {
        val ids = tabs.map { it.calendarId }
        return when {
            current in ids -> current
            defaultCalendarId in ids -> defaultCalendarId
            else -> ids.firstOrNull()
        }
    }
}

data class CalendarInfo(
    val id: Long,
    val name: String,
    val accountName: String,
    val accountType: String,
    val color: Int,
    val writable: Boolean,
)

// One instance of an event (recurring events expand to many).
data class TodoEvent(
    val eventId: Long,
    val calendarId: Long,
    val title: String,
    val begin: Long,
    val end: Long,
    val allDay: Boolean,
    val color: Int,
) {
    val key: String get() = "$eventId@$begin"

    // All-day instances are stored as UTC midnights, so read their date in UTC.
    val day: LocalDate
        get() = Instant.ofEpochMilli(begin)
            .atZone(if (allDay) ZoneOffset.UTC else ZoneId.systemDefault())
            .toLocalDate()

    // begin/end moved to `target`, keeping the time of day and length
    // (DST-safe: shifts by calendar days in the event's zone).
    fun shiftedTo(target: LocalDate): Pair<Long, Long> {
        val zone = if (allDay) ZoneOffset.UTC else ZoneId.systemDefault()
        val days = ChronoUnit.DAYS.between(day, target)
        fun shift(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).plusDays(days).toInstant().toEpochMilli()
        return shift(begin) to shift(end)
    }
}
