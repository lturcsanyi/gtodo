package io.github.lturcsanyi.gtodo.ui

import io.github.lturcsanyi.gtodo.data.TodoEvent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

// Same labels as the PWA: English relative days, Hungarian dates/times.
private val HU = Locale.forLanguageTag("hu-HU")
private val WEEKDAY = DateTimeFormatter.ofPattern("EEEE", HU)
private val DATE = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(HU) // "2026. okt. 12."
private val TIME = DateTimeFormatter.ofPattern("HH:mm", HU)

fun dayLabel(day: LocalDate, today: LocalDate): String {
    val diff = ChronoUnit.DAYS.between(today, day)
    return when {
        diff == 0L -> "Today"
        diff == 1L -> "Tomorrow"
        diff == -1L -> "Yesterday"
        diff in 2..6 -> day.format(WEEKDAY)
        else -> day.format(DATE)
    }
}

fun timeLabel(e: TodoEvent): String =
    if (e.allDay) ""
    else Instant.ofEpochMilli(e.begin).atZone(ZoneId.systemDefault()).format(TIME)
