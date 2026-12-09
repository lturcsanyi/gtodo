package io.github.lturcsanyi.gtodo.widget

import android.content.Context
import android.provider.CalendarContract
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

private const val WORK_CHANGE = "widget-calendar-change"
private const val WORK_MIDNIGHT = "widget-midnight"

// Keeps the widget fresh without polling:
// - a content-URI-triggered job fires when anything in the calendar provider changes
//   (sync, edits in other apps);
// - a one-off job fires just after midnight so "today" rolls over.
// Both are one-shot, so the worker re-arms them after each run.
object WidgetUpdates {
    fun schedule(context: Context) {
        val wm = WorkManager.getInstance(context)
        val onChange = OneTimeWorkRequestBuilder<WidgetRefreshWorker>()
            .setConstraints(
                Constraints.Builder()
                    .addContentUriTrigger(CalendarContract.CONTENT_URI, true)
                    .setTriggerContentUpdateDelay(Duration.ofSeconds(2))
                    .build()
            )
            .build()
        wm.enqueueUniqueWork(WORK_CHANGE, ExistingWorkPolicy.REPLACE, onChange)

        val zone = ZoneId.systemDefault()
        val nextMidnight = LocalDate.now().plusDays(1).atStartOfDay(zone).plusMinutes(1)
        val midnight = OneTimeWorkRequestBuilder<WidgetRefreshWorker>()
            .setInitialDelay(Duration.between(java.time.ZonedDateTime.now(zone), nextMidnight))
            .build()
        wm.enqueueUniqueWork(WORK_MIDNIGHT, ExistingWorkPolicy.REPLACE, midnight)
    }

    fun cancel(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(WORK_CHANGE)
        wm.cancelUniqueWork(WORK_MIDNIGHT)
    }
}

class WidgetRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        TodoWidget.refreshAll(applicationContext)
        WidgetUpdates.schedule(applicationContext)
        return Result.success()
    }
}
