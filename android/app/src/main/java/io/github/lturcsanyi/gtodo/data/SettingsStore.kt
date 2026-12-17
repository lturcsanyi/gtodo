package io.github.lturcsanyi.gtodo.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

// SharedPreferences-backed settings, same shape as the PWA's `gtodo.settings.v1`
// (but calendar ids are the device's local CalendarContract ids, not Google ids).
object SettingsStore {
    const val MAX_TABS = 5
    private const val PREFS = "gtodo"
    private const val KEY = "gtodo.settings.v1"
    private const val KEY_WIDGET_PENDING = "widget.pending"

    private var cached: MutableStateFlow<Settings>? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    private fun state(context: Context): MutableStateFlow<Settings> =
        cached ?: MutableStateFlow(read(context)).also { cached = it }

    fun flow(context: Context): StateFlow<Settings> = state(context)

    fun load(context: Context): Settings = state(context).value

    fun save(context: Context, settings: Settings) {
        prefs(context).edit().putString(KEY, encode(settings)).apply()
        state(context).value = settings
    }

    fun widgetCalendarId(context: Context, appWidgetId: Int): Long? =
        prefs(context).getLong("widget.$appWidgetId", -1).takeIf { it >= 0 }

    fun setWidgetCalendarId(context: Context, appWidgetId: Int, calendarId: Long) {
        prefs(context).edit().putLong("widget.$appWidgetId", calendarId).apply()
    }

    // Widget completes waiting out their undo window, as TodoEvent.key values.
    @Synchronized
    fun widgetPending(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_WIDGET_PENDING, emptySet())!!.toSet()

    @Synchronized
    fun setWidgetPending(context: Context, key: String, pending: Boolean) {
        val next = widgetPending(context).let { if (pending) it + key else it - key }
        // commit(), not apply(): the widget re-reads this right after.
        prefs(context).edit().putStringSet(KEY_WIDGET_PENDING, next).commit()
    }

    fun clearWidget(context: Context, appWidgetId: Int) {
        prefs(context).edit().remove("widget.$appWidgetId").apply()
    }

    private fun read(context: Context): Settings {
        val raw = prefs(context).getString(KEY, null) ?: return Settings()
        return try {
            val o = JSONObject(raw)
            val arr = o.optJSONArray("tabs") ?: JSONArray()
            val tabs = (0 until arr.length()).map {
                val t = arr.getJSONObject(it)
                Tab(t.getLong("calendarId"), t.optString("name"))
            }
            Settings(
                tabs = tabs,
                defaultCalendarId = o.optLongOrNull("defaultCalendarId"),
                doneCalendarId = o.optLongOrNull("doneCalendarId"),
                historyDays = o.optLongOrNull("historyDays")?.toInt(),
            )
        } catch (e: Exception) {
            Settings()
        }
    }

    private fun encode(s: Settings): String = JSONObject().apply {
        put("tabs", JSONArray().apply {
            s.tabs.forEach { put(JSONObject().put("calendarId", it.calendarId).put("name", it.name)) }
        })
        s.defaultCalendarId?.let { put("defaultCalendarId", it) }
        s.doneCalendarId?.let { put("doneCalendarId", it) }
        s.historyDays?.let { put("historyDays", it) }
    }.toString()

    private fun JSONObject.optLongOrNull(name: String): Long? =
        if (has(name) && !isNull(name)) getLong(name) else null
}
