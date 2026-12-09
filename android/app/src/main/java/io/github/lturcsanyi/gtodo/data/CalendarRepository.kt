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
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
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

    // Android can't move an event between calendars, so "complete" = insert a
    // copy into the Done calendar + remove this instance, in one batch.
    fun complete(event: TodoEvent, doneCalendarId: Long) {
        val src = readEvent(event.eventId) ?: error("Event not found")
        val copy = ContentValues().apply {
            put(Events.CALENDAR_ID, doneCalendarId)
            put(Events.TITLE, src.title)
            put(Events.DESCRIPTION, src.description)
            put(Events.EVENT_LOCATION, src.location)
            put(Events.DTSTART, event.begin)
            put(Events.DTEND, event.end)
            put(Events.ALL_DAY, if (event.allDay) 1 else 0)
            put(Events.EVENT_TIMEZONE, if (event.allDay) "UTC" else src.timeZone ?: TimeZone.getDefault().id)
            // No reminders on finished todos.
            put(Events.HAS_ALARM, 0)
        }
        val ops = arrayListOf(ContentProviderOperation.newInsert(Events.CONTENT_URI).withValues(copy).build())
        ops += removeOps(event, src)
        resolver.applyBatch(CalendarContract.AUTHORITY, ops)
    }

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
        )
        return resolver.query(ContentUris.withAppendedId(Events.CONTENT_URI, eventId), projection, null, null, null)
            ?.use { c ->
                if (!c.moveToFirst()) return null
                EventRow(
                    title = c.getString(0),
                    description = c.getString(1),
                    location = c.getString(2),
                    timeZone = c.getString(3),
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
        // Same wide window as the PWA: the app is also a history viewer.
        fun defaultRange(now: Long = System.currentTimeMillis()): Pair<Long, Long> =
            (now - TimeUnit.DAYS.toMillis(1000)) to (now + TimeUnit.DAYS.toMillis(365))
    }
}
