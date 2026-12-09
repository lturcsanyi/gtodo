package io.github.lturcsanyi.gtodo.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import io.github.lturcsanyi.gtodo.MainActivity
import io.github.lturcsanyi.gtodo.R
import io.github.lturcsanyi.gtodo.data.eventViewIntent
import io.github.lturcsanyi.gtodo.ui.displayTitle
import io.github.lturcsanyi.gtodo.ui.timeLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

class TodoWidget : GlanceAppWidget() {
    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val initial = withContext(Dispatchers.IO) { WidgetData.load(context, appWidgetId) }
        provideContent {
            // Glance keeps the session alive between updates and does not re-run
            // provideGlance, so reload whenever refresh() bumps the version.
            val version = currentState(VERSION) ?: 0L
            val data by produceState(initial, version) {
                value = withContext(Dispatchers.IO) { WidgetData.load(context, appWidgetId) }
            }
            GlanceTheme {
                Content(data)
            }
        }
    }

    companion object {
        private val VERSION = longPreferencesKey("version")

        // Use instead of update()/updateAll(): those only recompose with stale data.
        suspend fun refreshAll(context: Context) {
            GlanceAppWidgetManager(context).getGlanceIds(TodoWidget::class.java).forEach { refresh(context, it) }
        }

        suspend fun refresh(context: Context, id: GlanceId) {
            updateAppWidgetState(context, id) { it[VERSION] = System.nanoTime() }
            TodoWidget().update(context, id)
        }
    }
}

@Composable
private fun Content(data: WidgetData) {
    val textColor = GlanceTheme.colors.onSurface
    val dimColor = GlanceTheme.colors.onSurfaceVariant
    Column(
        GlanceModifier
            .fillMaxSize()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(24.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        when (data) {
            WidgetData.NoPermission -> Message("Open gtodo to allow calendar access")
            WidgetData.NotSetUp -> Message("Open gtodo to set up tabs")
            is WidgetData.Ready -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = GlanceModifier.fillMaxWidth().padding(bottom = 4.dp),
                ) {
                    Text(
                        "${data.tabName} · Today",
                        maxLines = 1,
                        style = TextStyle(color = textColor, fontSize = 17.sp, fontWeight = FontWeight.Bold),
                        modifier = GlanceModifier.defaultWeight().clickable(actionStartActivity<MainActivity>()),
                    )
                    Image(
                        provider = ImageProvider(R.drawable.ic_refresh),
                        contentDescription = "Sync",
                        colorFilter = ColorFilter.tint(dimColor),
                        modifier = GlanceModifier.size(22.dp).clickable(actionRunCallback<RefreshAction>()),
                    )
                }
                if (data.items.isEmpty()) {
                    Message("Nothing for today ✨")
                } else {
                    LazyColumn(GlanceModifier.defaultWeight()) {
                        items(data.items, itemId = { it.begin * 31 + it.eventId }) { e ->
                            val overdue = e.day < data.today
                            val pending = e.key in data.pending
                            val params = actionParametersOf(
                                CompleteAction.EventId to e.eventId,
                                CompleteAction.Begin to e.begin,
                                CompleteAction.End to e.end,
                                CompleteAction.AllDay to e.allDay,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = GlanceModifier.fillMaxWidth().padding(vertical = 4.dp),
                            ) {
                                Image(
                                    provider = ImageProvider(if (pending) R.drawable.ic_check_circle else R.drawable.ic_circle),
                                    contentDescription = if (pending) "Undo" else "Complete",
                                    colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                                    modifier = GlanceModifier.size(24.dp).clickable(
                                        if (pending) actionRunCallback<UndoCompleteAction>(params)
                                        else actionRunCallback<CompleteAction>(params)
                                    ),
                                )
                                Spacer(GlanceModifier.width(10.dp))
                                Text(
                                    e.displayTitle,
                                    maxLines = 1,
                                    style = TextStyle(
                                        color = if (pending) dimColor else textColor,
                                        fontSize = 16.sp,
                                        textDecoration = if (pending) TextDecoration.LineThrough else TextDecoration.None,
                                    ),
                                    modifier = GlanceModifier
                                        .defaultWeight()
                                        .clickable(actionStartActivity(eventViewIntent(e.eventId, e.begin, e.end))),
                                )
                                if (pending) {
                                    Text(
                                        "Undo",
                                        style = TextStyle(
                                            color = GlanceTheme.colors.primary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                        modifier = GlanceModifier
                                            .padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 4.dp)
                                            .clickable(actionRunCallback<UndoCompleteAction>(params)),
                                    )
                                } else {
                                    Text(
                                        if (overdue) "overdue" else if (e.allDay) "" else timeLabel(e),
                                        style = TextStyle(
                                            color = if (overdue) GlanceTheme.colors.error else dimColor,
                                            fontSize = 14.sp,
                                        ),
                                        // End padding keeps the list's scrollbar off the label.
                                        modifier = GlanceModifier.padding(start = 6.dp, end = 8.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                if (data.tomorrowCount > 0) {
                    Text(
                        "+${data.tomorrowCount} tomorrow",
                        style = TextStyle(color = dimColor, fontSize = 14.sp),
                        modifier = GlanceModifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Box(GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 16.sp))
    }
}
