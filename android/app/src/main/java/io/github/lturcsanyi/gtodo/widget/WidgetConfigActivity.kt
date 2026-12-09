package io.github.lturcsanyi.gtodo.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.lifecycle.lifecycleScope
import io.github.lturcsanyi.gtodo.data.SettingsStore
import io.github.lturcsanyi.gtodo.data.Tab
import io.github.lturcsanyi.gtodo.ui.GtodoTheme
import kotlinx.coroutines.launch

// Shown when adding the widget (Android < 12) or via "Reconfigure" on long-press.
class WidgetConfigActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appWidgetId = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        // Backing out cancels adding the widget.
        setResult(RESULT_CANCELED, resultIntent(appWidgetId))

        val settings = SettingsStore.load(this)
        val current = SettingsStore.widgetCalendarId(this, appWidgetId) ?: settings.pickTab(null)
        enableEdgeToEdge()
        setContent {
            GtodoTheme {
                Scaffold(topBar = { TopAppBar(title = { Text("Widget tab") }) }) { padding ->
                    if (settings.tabs.isEmpty()) {
                        Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                            Text("Open gtodo and set up tabs first.")
                        }
                    } else {
                        LazyColumn(Modifier.padding(padding)) {
                            items(settings.tabs) { tab ->
                                ListItem(
                                    headlineContent = { Text(tab.name) },
                                    leadingContent = { RadioButton(selected = tab.calendarId == current, onClick = null) },
                                    modifier = Modifier.clickable { pick(appWidgetId, tab) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun pick(appWidgetId: Int, tab: Tab) {
        SettingsStore.setWidgetCalendarId(this, appWidgetId, tab.calendarId)
        lifecycleScope.launch {
            val glanceId = GlanceAppWidgetManager(this@WidgetConfigActivity).getGlanceIdBy(appWidgetId)
            TodoWidget.refresh(this@WidgetConfigActivity, glanceId)
            WidgetUpdates.schedule(this@WidgetConfigActivity)
            setResult(RESULT_OK, resultIntent(appWidgetId))
            finish()
        }
    }

    private fun resultIntent(appWidgetId: Int) =
        Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
}
