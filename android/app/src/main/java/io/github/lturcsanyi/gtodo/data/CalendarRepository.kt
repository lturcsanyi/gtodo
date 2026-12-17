package io.github.lturcsanyi.gtodo.data

import android.accounts.Account
import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CalendarContract.Reminders
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import java.util.concurrent.TimeUnit

// Reads/writes the on-device calendar provider. Android's account sync adapter
// pushes our writes to Google; no network or OAuth here. All calls block — run
// them off the main thread.
class CalendarRepository(context: Context) {
    private val resolver = context.applicationContext.contentResolver

    fun calendars(): List<CalendarInfo> {
        val projection = arrayOf(
            Calendars._ID,
            Calendars.CALENDAR_DISPLAY_NAME,
            Calendars.ACCOUNT_NAME,
            Calendars.ACCOUNT_TYPE,
            Calendars.CALENDAR_COLOR,
            Calendars.CALENDAR_ACCESS_LEVEL,
        )
        // Calendars with sync off on this device have no events locally; hide them.
        return resolver.query(
            Calendars.CONTENT_URI, projection, "${Calendars.SYNC_EVENTS} = 1", null,
            "${Calendars.ACCOUNT_NAME}, ${Calendars.CALENDAR_DISPLAY_NAME}",
        )?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        CalendarInfo(
                            id = c.getLong(0),
                            name = c.getString(1).orEmpty(),
                            accountName = c.getString(2).orEmpty(),
                            accountType = c.getString(3).orEmpty(),
                            color = c.getInt(4),
                            writable = c.getInt(5) >= Calendars.CAL_ACCESS_CONTRIBUTOR,
                        )
                    )
                }
            }
        } ?: emptyList()
    }

    // Instances overlapping [from, to), sorted by day, all-day first, then start time.
    fun instances(calendarIds: Collection<Long>, from: Long, to: Long): List<TodoEvent> {
        if (calendarIds.isEmpty()) return emptyList()
        val uri = Instances.CONTENT_URI.buildUpon()
            .also { ContentUris.appendId(it, from); ContentUris.appendId(it, to) }
            .build()
        val projection = arrayOf(
            Instances.EVENT_ID,
            Instances.CALENDAR_ID,
            Instances.TITLE,
            Instances.BEGIN,
            Instances.END,
            Instances.ALL_DAY,
            Instances.DISPLAY_COLOR,
        )
        val selection = "${Instances.CALENDAR_ID} IN (${calendarIds.joinToString(",")}) " +
            "AND ${Instances.STATUS} IS NOT ${Events.STATUS_CANCELED}"
        val events = resolver.query(uri, projection, selection, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        TodoEvent(
                            eventId = c.getLong(0),
                            calendarId = c.getLong(1),
                            title = c.getString(2).orEmpty(),
                            begin = c.getLong(3),
                            end = c.getLong(4),
                            allDay = c.getInt(5) == 1,
                            color = c.getInt(6),
                        )
                    )
                }
            }
        } ?: emptyList()
        return events.sortedWith(compareBy<TodoEvent>({ it.day }, { !it.allDay }, { it.begin }))
    }

    // Title search across all history (same 365 days ahead as the lists). Filtered
    // here, not with SQL LIKE: LIKE doesn't ignore case for accented letters (É, Ő).
    fun search(calendarIds: Collection<Long>, query: String): List<TodoEvent> =
        instances(calendarIds, 0, range(null).second).filter { it.title.contains(query, ignoreCase = true) }

    // A finished todo needs no reminders.
    fun complete(event: TodoEvent, doneCalendarId: Long) = moveTo(event, doneCalendarId, keepReminders = false)

    // Android can't move an event between calendars, so "move" = insert a copy
    // into `calendarId` + remove this instance, in one batch. Used by complete
    // (tab → Done), restore (Done → tab) and move (tab → tab).
    fun moveTo(event: TodoEvent, calendarId: Long, keepReminders: Boolean = true) {
        val src = readEvent(event.eventId) ?: error("Event not found")
        val reminders = if (keepReminders) readReminders(event.eventId) else emptyList()
        val ops = ArrayList(insertCopyOps(src, event, calendarId, event.begin, event.end, reminders))
        ops += removeOps(event, src)
        resolver.applyBatch(CalendarContract.AUTHORITY, ops)
    }

    // Puts this instance on `day`, keeping its time of day and length.
    fun reschedule(event: TodoEvent, day: LocalDate) {
        val src = readEvent(event.eventId) ?: error("Event not found")
        val (begin, end) = event.shiftedTo(day)
        val ops = if (src.isRecurring) {
            // One instance of a series: copy it to the new time, cancel this one
            // (same as complete).
            ArrayList(insertCopyOps(src, event, event.calendarId, begin, end, readReminders(event.eventId)))
                .apply { addAll(removeOps(event, src)) }
        } else {
            // Plain event or an existing exception: change its times in place.
            val update = ContentProviderOperation.newUpdate(ContentUris.withAppendedId(Events.CONTENT_URI, event.eventId))
                .withValue(Events.DTSTART, begin)
            // An event with DURATION keeps its length; setting DTEND too is invalid.
            if (src.duration == null) update.withValue(Events.DTEND, end)
            arrayListOf(update.build())
        }
        resolver.applyBatch(CalendarContract.AUTHORITY, ops)
    }

    // New title for this instance only: a plain event or an existing exception
    // changes in place; one instance of a series gets an exception.
    fun rename(event: TodoEvent, title: String) {
        val src = readEvent(event.eventId) ?: error("Event not found")
        if (src.isRecurring) {
            val values = ContentValues().apply {
                put(Events.ORIGINAL_INSTANCE_TIME, event.begin)
                put(Events.TITLE, title)
            }
            resolver.insert(ContentUris.withAppendedId(Events.CONTENT_EXCEPTION_URI, event.eventId), values)
                ?: error("Rename failed")
        } else {
            val values = ContentValues().apply { put(Events.TITLE, title) }
            val uri = ContentUris.withAppendedId(Events.CONTENT_URI, event.eventId)
            if (resolver.update(uri, values, null, null) == 0) error("Rename failed")
        }
    }

    // New todo: all-day when `time` is null, else 30 minutes from `time`.
    fun insert(calendarId: Long, title: String, day: LocalDate, time: LocalTime?) {
        val values = ContentValues().apply {
            put(Events.CALENDAR_ID, calendarId)
            put(Events.TITLE, title)
            if (time == null) {
                // All-day events are stored as UTC midnights.
                put(Events.ALL_DAY, 1)
                put(Events.DTSTART, day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
                put(Events.DTEND, day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
                put(Events.EVENT_TIMEZONE, "UTC")
            } else {
                val zone = ZoneId.systemDefault()
                val start = day.atTime(time).atZone(zone).toInstant().toEpochMilli()
                put(Events.ALL_DAY, 0)
                put(Events.DTSTART, start)
                put(Events.DTEND, start + TimeUnit.MINUTES.toMillis(30))
                put(Events.EVENT_TIMEZONE, zone.id)
            }
        }
        resolver.insert(Events.CONTENT_URI, values) ?: error("Insert failed")
    }

    // A standalone copy of this instance in `calendarId` at [begin, end), with
    // `reminders`. Must come first in its batch: the reminder rows refer back
    // to op 0 for their event id.
    private fun insertCopyOps(
        src: EventRow,
        event: TodoEvent,
        calendarId: Long,
        begin: Long,
        end: Long,
        reminders: List<ReminderRow>,
    ): List<ContentProviderOperation> {
        val copy = ContentValues().apply {
            put(Events.CALENDAR_ID, calendarId)
            put(Events.TITLE, src.title)
            put(Events.DESCRIPTION, src.description)
            put(Events.EVENT_LOCATION, src.location)
            put(Events.DTSTART, begin)
            put(Events.DTEND, end)
            put(Events.ALL_DAY, if (event.allDay) 1 else 0)
            put(Events.EVENT_TIMEZONE, if (event.allDay) "UTC" else src.timeZone ?: TimeZone.getDefault().id)
            put(Events.HAS_ALARM, if (reminders.isEmpty()) 0 else 1)
        }
        return listOf(ContentProviderOperation.newInsert(Events.CONTENT_URI).withValues(copy).build()) +
            reminders.map { r ->
                ContentProviderOperation.newInsert(Reminders.CONTENT_URI)
                    .withValueBackReference(Reminders.EVENT_ID, 0)
                    .withValue(Reminders.MINUTES, r.minutes)
                    .withValue(Reminders.METHOD, r.method)
                    .build()
            }
    }

    private class ReminderRow(val minutes: Int, val method: Int)

    private fun readReminders(eventId: Long): List<ReminderRow> =
        resolver.query(
            Reminders.CONTENT_URI, arrayOf(Reminders.MINUTES, Reminders.METHOD),
            "${Reminders.EVENT_ID} = ?", arrayOf(eventId.toString()), null,
        )?.use { c ->
            buildList { while (c.moveToNext()) add(ReminderRow(c.getInt(0), c.getInt(1))) }
        } ?: emptyList()

    fun delete(event: TodoEvent) {
        val src = readEvent(event.eventId) ?: return
        resolver.applyBatch(CalendarContract.AUTHORITY, ArrayList(removeOps(event, src)))
    }

    // Removes just this instance, so recurring series stay intact.
    private fun removeOps(event: TodoEvent, src: EventRow): List<ContentProviderOperation> {
        val eventUri = ContentUris.withAppendedId(Events.CONTENT_URI, event.eventId)
        return when {
            // Already an exception of a series: cancel it. Deleting the row would
            // bring the original instance back.
            src.isException -> listOf(
                ContentProviderOperation.newUpdate(eventUri)
                    .withValue(Events.STATUS, Events.STATUS_CANCELED)
                    .build()
            )
            // Recurring series: add a cancelled exception for this one instance.
            src.isRecurring -> listOf(
                ContentProviderOperation
                    .newInsert(ContentUris.withAppendedId(Events.CONTENT_EXCEPTION_URI, event.eventId))
                    .withValue(Events.ORIGINAL_INSTANCE_TIME, event.begin)
                    .withValue(Events.STATUS, Events.STATUS_CANCELED)
                    .build()
            )
            else -> listOf(ContentProviderOperation.newDelete(eventUri).build())
        }
    }

    private class EventRow(
        val title: String?,
        val description: String?,
        val location: String?,
        val timeZone: String?,
        val duration: String?,
        val isRecurring: Boolean,
        val isException: Boolean,
    )

    private fun readEvent(eventId: Long): EventRow? {
        val projection = arrayOf(
            Events.TITLE,
            Events.DESCRIPTION,
            Events.EVENT_LOCATION,
            Events.EVENT_TIMEZONE,
            Events.RRULE,
            Events.ORIGINAL_ID,
            Events.DURATION,
        )
        return resolver.query(ContentUris.withAppendedId(Events.CONTENT_URI, eventId), projection, null, null, null)
            ?.use { c ->
                if (!c.moveToFirst()) return null
                EventRow(
                    title = c.getString(0),
                    description = c.getString(1),
                    location = c.getString(2),
                    timeZone = c.getString(3),
                    duration = c.getString(6),
                    isRecurring = !c.isNull(4),
                    isException = !c.isNull(5),
                )
            }
    }

    // Emits once immediately, then on every change in the calendar provider
    // (our writes, sync results, edits in other apps).
    fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer)
        trySend(Unit)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate()

    // Asks Android to sync these calendars' accounts now. Fire-and-forget: there's
    // no completion callback, results arrive through `changes()`.
    fun requestSync(calendars: Collection<CalendarInfo>) {
        val extras = Bundle().apply {
            putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
            putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
        }
        calendars.map { Account(it.accountName, it.accountType) }.distinct().forEach {
            ContentResolver.requestSync(it, CalendarContract.AUTHORITY, extras)
        }
    }

    companion object {
        // Same window as the PWA: `historyDays` back (null = all history), 365 days ahead.
        fun range(historyDays: Int?, now: Long = System.currentTimeMillis()): Pair<Long, Long> =
            (historyDays?.let { now - TimeUnit.DAYS.toMillis(it.toLong()) } ?: 0L) to
                (now + TimeUnit.DAYS.toMillis(365))
    }
}
