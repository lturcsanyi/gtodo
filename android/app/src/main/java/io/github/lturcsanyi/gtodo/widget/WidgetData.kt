package io.github.lturcsanyi.gtodo.widget

import android.content.Context
import io.github.lturcsanyi.gtodo.data.CalendarRepository
import io.github.lturcsanyi.gtodo.data.SettingsStore
import io.github.lturcsanyi.gtodo.data.TodoEvent
import io.github.lturcsanyi.gtodo.hasCalendarPermission
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

sealed interface WidgetData {
    data object NoPermission : WidgetData
    data object NotSetUp : WidgetData
    data class Ready(
        val tabName: String,
        val items: List<TodoEvent>, // overdue + today
        val tomorrowCount: Int,
        val today: LocalDate,
        val pending: Set<String>, // completed in the widget, still undoable
    ) : WidgetData

    companion object {
        fun load(context: Context, appWidgetId: Int): WidgetData {
            if (!hasCalendarPermission(context)) return NoPermission
            val settings = SettingsStore.load(context)
            // Configured tab, else the default tab (also when the configured one was removed).
            val calendarId = SettingsStore.widgetCalendarId(context, appWidgetId)
                ?.takeIf { id -> settings.tabs.any { it.calendarId == id } }
                ?: settings.pickTab(null)
                ?: return NotSetUp
            val tab = settings.tabs.first { it.calendarId == calendarId }

            val today = LocalDate.now()
            val now = System.currentTimeMillis()
            // +1 day of slack: all-day events are UTC-based, the filter below uses `day`.
            val to = today.plusDays(3).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val events = CalendarRepository(context)
                .instances(listOf(calendarId), now - TimeUnit.DAYS.toMillis(1000), to)
            return Ready(
                tabName = tab.name,
                items = events.filter { it.day <= today },
                tomorrowCount = events.count { it.day == today.plusDays(1) },
                today = today,
                pending = SettingsStore.widgetPending(context),
            )
        }
    }
}
