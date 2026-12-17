package io.github.lturcsanyi.gtodo.ui

import android.net.Uri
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

// ---- Link todos: same rules as the PWA (ui.js linkIn / shortLink) ----

private val URL_RE = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)

class TitleLink(val url: String, val start: Int, val end: Int)

// First URL in `text`, or null. Trailing punctuation ("see https://x.com/a.")
// is not part of it.
fun linkIn(text: String): TitleLink? {
    val m = URL_RE.find(text) ?: return null
    val url = m.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']')
    return TitleLink(url, m.range.first, m.range.first + url.length)
}

// "https://www.instagram.com/p/DZIASmFEyex/?img_index=5" → "instagram.com/p/DZIASmFEyex"
fun shortLink(url: String): String {
    val uri = Uri.parse(url)
    val host = uri.host?.removePrefix("www.") ?: return url
    val s = host + uri.encodedPath.orEmpty().trimEnd('/')
    return if (s.length > 40) s.take(39) + "…" else s
}

val TodoEvent.link: String? get() = linkIn(title)?.url

// Title for rows, messages and the widget, with the URL (if any) in its short form.
val TodoEvent.displayTitle: String
    get() {
        val t = title.ifBlank { "(no title)" }
        val link = linkIn(t) ?: return t
        return t.substring(0, link.start) + shortLink(link.url) + t.substring(link.end)
    }
