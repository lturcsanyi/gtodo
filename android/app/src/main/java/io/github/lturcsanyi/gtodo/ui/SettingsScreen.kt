package io.github.lturcsanyi.gtodo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lturcsanyi.gtodo.data.CalendarInfo
import io.github.lturcsanyi.gtodo.data.Settings
import io.github.lturcsanyi.gtodo.data.SettingsStore
import io.github.lturcsanyi.gtodo.data.Tab

private data class TabDraft(val calendarId: Long?, val name: String)

// Same choices as the PWA's History select; null = all history.
private val HISTORY_OPTIONS = listOf("1 year" to 365, "3 years" to 1095, "All" to null)

// Same rules as the PWA's collectTabs(). Returns an error message or the result.
private fun validate(
    drafts: List<TabDraft>,
    defaultIndex: Int,
    doneId: Long?,
    calendars: List<CalendarInfo>,
): Pair<String?, Settings?> {
    if (drafts.isEmpty() || drafts.size > SettingsStore.MAX_TABS) return "Pick 1–${SettingsStore.MAX_TABS} calendars." to null
    if (drafts.any { it.calendarId == null }) return "Every tab needs a calendar." to null
    val ids = drafts.map { it.calendarId!! }
    if (ids.toSet().size != ids.size) return "Each calendar can only be used once." to null
    if (doneId == null) return "Pick a Done calendar." to null
    val byId = calendars.associateBy { it.id }
    val tabs = drafts.map { d ->
        Tab(d.calendarId!!, d.name.trim().ifEmpty { byId[d.calendarId]?.name ?: "Tab" })
    }
    return null to Settings(tabs, ids[defaultIndex.coerceIn(ids.indices)], doneId)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    calendars: List<CalendarInfo>,
    initial: Settings,
    onSave: (Settings) -> Unit,
    onClose: (() -> Unit)?, // null on first run: there's nothing to go back to
) {
    var drafts by remember {
        mutableStateOf(initial.tabs.map { TabDraft(it.calendarId, it.name) }.ifEmpty { listOf(TabDraft(null, "")) })
    }
    var defaultIndex by remember {
        mutableStateOf(initial.tabs.indexOfFirst { it.calendarId == initial.defaultCalendarId }.coerceAtLeast(0))
    }
    var doneId by remember { mutableStateOf(initial.doneCalendarId) }
    var historyDays by remember { mutableStateOf(initial.historyDays) }
    var error by remember { mutableStateOf<String?>(null) }

    fun move(from: Int, to: Int) {
        if (to !in drafts.indices) return
        drafts = drafts.toMutableList().apply { add(to, removeAt(from)) }
        // The default follows its tab.
        defaultIndex = when (defaultIndex) {
            from -> to
            to -> from
            else -> defaultIndex
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (onClose == null) "Set up gtodo" else "Settings") },
                navigationIcon = {
                    if (onClose != null) {
                        IconButton(onClick = onClose) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text("Tabs", style = MaterialTheme.typography.titleMedium)
            Text(
                "One tab per calendar. The selected radio is the tab shown on start.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            drafts.forEachIndexed { i, draft ->
                Card {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
                        RadioButton(selected = i == defaultIndex, onClick = { defaultIndex = i })
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            CalendarPicker(
                                calendars = calendars,
                                selectedId = draft.calendarId,
                                placeholder = "Pick calendar",
                                onSelect = { cal ->
                                    val oldName = calendars.firstOrNull { it.id == draft.calendarId }?.name
                                    // Follow the calendar name unless the user typed their own.
                                    val name = if (draft.name.isBlank() || draft.name == oldName) cal.name else draft.name
                                    drafts = drafts.toMutableList().apply { set(i, TabDraft(cal.id, name)) }
                                },
                            )
                            OutlinedTextField(
                                value = draft.name,
                                onValueChange = { v -> drafts = drafts.toMutableList().apply { set(i, draft.copy(name = v)) } },
                                label = { Text("Name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Column {
                            IconButton(onClick = { move(i, i - 1) }, enabled = i > 0) {
                                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move up")
                            }
                            IconButton(onClick = { move(i, i + 1) }, enabled = i < drafts.lastIndex) {
                                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Move down")
                            }
                            IconButton(
                                onClick = {
                                    drafts = drafts.toMutableList().apply { removeAt(i) }
                                    if (defaultIndex >= i && defaultIndex > 0) defaultIndex--
                                },
                                enabled = drafts.size > 1,
                            ) {
                                Icon(Icons.Filled.Close, contentDescription = "Remove")
                            }
                        }
                    }
                }
            }
            if (drafts.size < SettingsStore.MAX_TABS) {
                TextButton(onClick = { drafts = drafts + TabDraft(null, "") }) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Add tab")
                }
            }

            Text("Done calendar", style = MaterialTheme.typography.titleMedium)
            Text(
                "Complete copies the event here and removes it from its tab.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            CalendarPicker(
                calendars = calendars.filter { it.writable },
                selectedId = doneId,
                placeholder = "Pick Done calendar",
                onSelect = { doneId = it.id },
            )

            Text(
                "A calendar is missing? Turn on sync for it in your calendar app or in Android account settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text("History", style = MaterialTheme.typography.titleMedium)
            Text(
                "How far back the lists go. Search always covers everything.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HISTORY_OPTIONS.forEach { (label, days) ->
                    FilterChip(selected = historyDays == days, onClick = { historyDays = days }, label = { Text(label) })
                }
            }

            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            Button(
                onClick = {
                    val (err, result) = validate(drafts, defaultIndex, doneId, calendars)
                    error = err
                    result?.let { onSave(it.copy(historyDays = historyDays)) }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Save")
            }

            val context = LocalContext.current
            val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            Text(
                "gtodo $version",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}

@Composable
private fun CalendarPicker(
    calendars: List<CalendarInfo>,
    selectedId: Long?,
    placeholder: String,
    onSelect: (CalendarInfo) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val selected = calendars.firstOrNull { it.id == selectedId }
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            if (selected != null) {
                ColorDot(Color(selected.color))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                selected?.name ?: placeholder,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            calendars.forEach { cal ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(cal.name)
                            Text(
                                cal.accountName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    leadingIcon = { ColorDot(Color(cal.color)) },
                    onClick = {
                        onSelect(cal)
                        open = false
                    },
                )
            }
        }
    }
}
