package io.github.lturcsanyi.gtodo.widget

import android.content.Context
import android.util.Log
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.lturcsanyi.gtodo.data.CalendarRepository
import io.github.lturcsanyi.gtodo.data.SettingsStore
import io.github.lturcsanyi.gtodo.data.TodoEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

// Same idea as the app's undo: mark the row now, write after the window.
// The delayed write is a WorkManager job, since a widget has no process to wait in.
private const val UNDO_WINDOW_SECONDS = 5L

private fun eventFrom(parameters: ActionParameters): TodoEvent? {
    return TodoEvent(
        eventId = parameters[CompleteAction.EventId] ?: return null,
        calendarId = -1, // not needed by complete()
        title = "",
        begin = parameters[CompleteAction.Begin] ?: return null,
        end = parameters[CompleteAction.End] ?: return null,
        allDay = parameters[CompleteAction.AllDay] ?: false,
        color = 0,
    )
}

private fun workName(key: String) = "widget-complete-$key"

class CompleteAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val event = eventFrom(parameters) ?: return
        SettingsStore.setWidgetPending(context, event.key, true)
        val work = OneTimeWorkRequestBuilder<WidgetCompleteWorker>()
            .setInitialDelay(UNDO_WINDOW_SECONDS, TimeUnit.SECONDS)
            .setInputData(
                workDataOf(
                    "eventId" to event.eventId,
                    "begin" to event.begin,
                    "end" to event.end,
                    "allDay" to event.allDay,
                )
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(event.key), ExistingWorkPolicy.KEEP, work)
        TodoWidget.refreshAll(context)
    }

    companion object {
        val EventId = ActionParameters.Key<Long>("eventId")
        val Begin = ActionParameters.Key<Long>("begin")
        val End = ActionParameters.Key<Long>("end")
        val AllDay = ActionParameters.Key<Boolean>("allDay")
    }
}

class UndoCompleteAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val event = eventFrom(parameters) ?: return
        WorkManager.getInstance(context).cancelUniqueWork(workName(event.key))
        SettingsStore.setWidgetPending(context, event.key, false)
        TodoWidget.refreshAll(context)
    }
}

class WidgetCompleteWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val event = TodoEvent(
            eventId = inputData.getLong("eventId", -1),
            calendarId = -1,
            title = "",
            begin = inputData.getLong("begin", 0),
            end = inputData.getLong("end", 0),
            allDay = inputData.getBoolean("allDay", false),
            color = 0,
        )
        val context = applicationContext
        // ⚠ Undo tapped just as the job started: cancel can't stop it, so re-check here.
        if (event.key !in SettingsStore.widgetPending(context)) return Result.success()
        val doneId = SettingsStore.load(context).doneCalendarId
        withContext(Dispatchers.IO) {
            try {
                if (doneId != null) CalendarRepository(context).complete(event, doneId)
            } catch (e: Exception) {
                Log.e("gtodo", "widget complete failed", e)
            }
        }
        SettingsStore.setWidgetPending(context, event.key, false)
        TodoWidget.refreshAll(context)
        return Result.success()
    }
}

class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        withContext(Dispatchers.IO) {
            val repo = CalendarRepository(context)
            val tabIds = SettingsStore.load(context).tabs.map { it.calendarId }.toSet()
            repo.requestSync(repo.calendars().filter { it.id in tabIds })
        }
        TodoWidget.refreshAll(context)
    }
}
