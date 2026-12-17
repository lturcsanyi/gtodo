package io.github.lturcsanyi.gtodo.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.lturcsanyi.gtodo.AppScope
import io.github.lturcsanyi.gtodo.data.CalendarInfo
import io.github.lturcsanyi.gtodo.data.CalendarRepository
import io.github.lturcsanyi.gtodo.data.Settings
import io.github.lturcsanyi.gtodo.data.SettingsStore
import io.github.lturcsanyi.gtodo.data.TodoEvent
import io.github.lturcsanyi.gtodo.widget.TodoWidget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime

data class UiState(
    val settings: Settings = Settings(),
    val calendars: List<CalendarInfo> = emptyList(),
    val events: List<TodoEvent> = emptyList(), // all tab calendars
    val hidden: Set<String> = emptySet(),      // event keys with a pending (undoable) write
    val retitled: Map<String, String> = emptyMap(), // event key → new title, while a rename is pending
    val currentTab: Long? = null,
    val showDone: Boolean = false,               // listing the Done calendar instead of a tab
    val searchQuery: String? = null,             // null = not searching
    val searchResults: List<TodoEvent>? = null,  // tabs + Done, all history; null = none yet
    val loaded: Boolean = false,
    val refreshing: Boolean = false,
) {
    val listCalendarId: Long?
        get() = if (showDone) settings.doneCalendarId else currentTab

    val visibleEvents: List<TodoEvent>
        get() = events
            .filter { it.calendarId == listCalendarId && it.key !in hidden }
            .map { e -> retitled[e.key]?.let { e.copy(title = it) } ?: e }

    // Per calendar: todos due today or earlier, and how many of them are overdue.
    fun dueByCalendar(today: LocalDate): Map<Long, Due> =
        events.filter { it.key !in hidden && it.day <= today }
            .groupBy { it.calendarId }
            .mapValues { (_, list) -> Due(list.size, list.count { it.day < today }) }
}

data class Due(val count: Int, val overdue: Int)

data class UiMessage(val text: String, val undoKey: String? = null)

private const val UNDO_WINDOW_MS = 4_500L // a bit longer than SnackbarDuration.Short
private const val SEARCH_DEBOUNCE_MS = 300L
const val SEARCH_MIN_CHARS = 2

class TodoViewModel(private val app: Application) : AndroidViewModel(app) {
    private val repo = CalendarRepository(app)
    private val _state = MutableStateFlow(UiState(settings = SettingsStore.load(app)))
    val state = _state.asStateFlow()
    private val _messages = MutableSharedFlow<UiMessage>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()
    private val pending = mutableMapOf<String, Job>()
    private var searchJob: Job? = null
    private var started = false

    // Called once calendar permission is granted.
    fun start() {
        if (started) return
        started = true
        viewModelScope.launch {
            SettingsStore.flow(app).collectLatest { settings ->
                _state.update { it.copy(settings = settings, currentTab = settings.pickTab(it.currentTab)) }
                repo.changes().collect { reload(settings) }
            }
        }
    }

    private suspend fun reload(settings: Settings) {
        try {
            val (calendars, events) = withContext(Dispatchers.IO) {
                val (from, to) = CalendarRepository.range(settings.historyDays)
                // Done is loaded too, for the Done view.
                val ids = settings.tabs.map { it.calendarId } + listOfNotNull(settings.doneCalendarId)
                repo.calendars() to repo.instances(ids, from, to)
            }
            _state.update { it.copy(calendars = calendars, events = events, loaded = true) }
            // Calendar changed (sync, a write): refresh open search results too.
            _state.value.searchQuery?.let { runSearch(it, debounce = false) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("gtodo", "load failed", e)
            _state.update { it.copy(loaded = true) }
            _messages.tryEmit(UiMessage("Could not load events: ${e.message}"))
        }
    }

    fun selectTab(calendarId: Long) {
        closeSearch()
        _state.update { it.copy(currentTab = calendarId, showDone = false) }
    }

    fun toggleDone() {
        closeSearch()
        _state.update { it.copy(showDone = !it.showDone) }
    }

    fun openSearch() {
        if (_state.value.searchQuery == null) _state.update { it.copy(searchQuery = "", searchResults = null) }
    }

    fun setSearch(query: String) {
        _state.update { it.copy(searchQuery = query) }
        runSearch(query, debounce = true)
    }

    fun closeSearch() {
        searchJob?.cancel()
        _state.update { it.copy(searchQuery = null, searchResults = null) }
    }

    // Old results stay on screen until the new ones arrive (no flicker while typing).
    private fun runSearch(query: String, debounce: Boolean) {
        searchJob?.cancel()
        val q = query.trim()
        if (q.length < SEARCH_MIN_CHARS) {
            _state.update { it.copy(searchResults = null) }
            return
        }
        searchJob = viewModelScope.launch {
            if (debounce) delay(SEARCH_DEBOUNCE_MS)
            val s = _state.value.settings
            val ids = s.tabs.map { it.calendarId } + listOfNotNull(s.doneCalendarId)
            try {
                val results = withContext(Dispatchers.IO) { repo.search(ids, q) }
                _state.update { if (it.searchQuery == query) it.copy(searchResults = results) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("gtodo", "search failed", e)
                _messages.tryEmit(UiMessage("Search failed: ${e.message}"))
            }
        }
    }

    fun refresh() {
        val s = _state.value
        val tabIds = (s.settings.tabs.map { it.calendarId } + listOfNotNull(s.settings.doneCalendarId)).toSet()
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repo.requestSync(s.calendars.filter { it.id in tabIds }) }
            reload(s.settings)
            // Sync has no completion signal; new data arrives via the observer.
            delay(1_000)
            _state.update { it.copy(refreshing = false) }
        }
    }

    fun complete(event: TodoEvent) {
        val doneId = _state.value.settings.doneCalendarId ?: return
        schedule(event, "Done: ${event.displayTitle}", "Complete failed") { repo.complete(event, doneId) }
    }

    fun delete(event: TodoEvent) {
        schedule(event, "Deleted: ${event.displayTitle}", "Delete failed") { repo.delete(event) }
    }

    fun reschedule(event: TodoEvent, day: LocalDate) {
        if (day == event.day) return
        val label = dayLabel(day, LocalDate.now())
        schedule(event, "Moved to $label: ${event.displayTitle}", "Reschedule failed") { repo.reschedule(event, day) }
    }

    // Done view: send the event back to a tab's calendar.
    fun restore(event: TodoEvent, calendarId: Long) {
        schedule(event, "Restored to ${tabName(calendarId)}: ${event.displayTitle}", "Restore failed") {
            repo.moveTo(event, calendarId)
        }
    }

    // To another tab's calendar.
    fun move(event: TodoEvent, calendarId: Long) {
        schedule(event, "Moved to ${tabName(calendarId)}: ${event.displayTitle}", "Move failed") {
            repo.moveTo(event, calendarId)
        }
    }

    fun rename(event: TodoEvent, title: String) {
        if (title == event.title) return
        val renamed = event.copy(title = title)
        schedule(event, "Renamed: ${renamed.displayTitle}", "Rename failed", newTitle = title) { repo.rename(event, title) }
    }

    private fun tabName(calendarId: Long) =
        _state.value.settings.tabs.firstOrNull { it.calendarId == calendarId }?.name ?: "tab"

    // Quick add into the current tab. No undo: delete it if it was a mistake.
    fun add(title: String, day: LocalDate, time: LocalTime?) {
        val calendarId = _state.value.currentTab ?: return
        AppScope.launch {
            try {
                repo.insert(calendarId, title, day, time)
                TodoWidget.refreshAll(app)
                _messages.tryEmit(UiMessage("Added: $title"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("gtodo", "Add failed", e)
                _messages.tryEmit(UiMessage("Add failed: ${e.message}"))
            }
        }
    }

    // Hide the row now (or show its `newTitle`), write after the undo window.
    private fun schedule(event: TodoEvent, text: String, errorText: String, newTitle: String? = null, write: () -> Unit) {
        val key = event.key
        // Guards against a double trigger (e.g. swipe + tap) for the same row.
        if (key in _state.value.hidden || key in _state.value.retitled) return
        _state.update {
            if (newTitle == null) it.copy(hidden = it.hidden + key)
            else it.copy(retitled = it.retitled + (key to newTitle))
        }
        pending[key] = AppScope.launch {
            delay(UNDO_WINDOW_MS)
            try {
                write()
                TodoWidget.refreshAll(app)
                if (newTitle != null) {
                    // The row stays; drop the override only once the list has the new title.
                    reload(_state.value.settings)
                    _state.update { it.copy(retitled = it.retitled - key) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("gtodo", errorText, e)
                _state.update { it.copy(hidden = it.hidden - key, retitled = it.retitled - key) }
                _messages.tryEmit(UiMessage("$errorText: ${e.message}"))
            }
        }
        _messages.tryEmit(UiMessage(text, undoKey = key))
    }

    fun undo(key: String) {
        pending.remove(key)?.cancel()
        _state.update { it.copy(hidden = it.hidden - key, retitled = it.retitled - key) }
    }

    fun saveSettings(settings: Settings) {
        SettingsStore.save(app, settings)
        AppScope.launch { TodoWidget.refreshAll(app) }
    }
}
