package io.github.lturcsanyi.gtodo.data

import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.widget.Toast

// Generic VIEW intent: Android routes it to the user's calendar app (pick one
// with "Always" in the chooser), not specifically Google Calendar.
fun eventViewIntent(eventId: Long, begin: Long, end: Long): Intent =
    Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId))
        // Without these, recurring events open on the first instance.
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)

fun Context.openEvent(event: TodoEvent) {
    try {
        startActivity(eventViewIntent(event.eventId, event.begin, event.end))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(this, "No calendar app can open this event", Toast.LENGTH_SHORT).show()
    }
}

// A link todo's URL: browser, or the app that owns the link (Instagram, …).
fun Context.openLink(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(this, "No app can open this link", Toast.LENGTH_SHORT).show()
    }
}
