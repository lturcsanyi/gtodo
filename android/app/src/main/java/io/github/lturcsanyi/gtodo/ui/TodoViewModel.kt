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

data class UiState(
    val settings: Settings = Settings(),
    val calendars: List<CalendarInfo> = emptyList(),
    val events: List<TodoEvent> = emptyList(), // all tab calendars
    val hidden: Set<String> = emptySet(),      // event keys with a pending (undoable) write
    val currentTab: Long? = null,
    val loaded: Boolean = false,
    val refreshing: Boolean = false,
) {
    val visibleEvents: List<TodoEvent>
        get() = events.filter { it.calendarId == currentTab && it.key !in hidden }
}

data class UiMessage(val text: String, val undoKey: String? = null)

private const val UNDO_WINDOW_MS = 4_500L // a bit longer than SnackbarDuration.Short

class TodoViewModel(private val app: Application) : AndroidViewModel(app) {
    private val repo = CalendarRepository(app)
    private val _state = MutableStateFlow(UiState(settings = SettingsStore.load(app)))
    val state = _state.asStateFlow()
    private val _messages = MutableSharedFlow<UiMessage>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()
    private val pending = mutableMapOf<String, Job>()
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
                val (from, to) = CalendarRepository.defaultRange()
                repo.calendars() to repo.instances(settings.tabs.map { it.calendarId }, from, to)
            }
            _state.update { it.copy(calendars = calendars, events = events, loaded = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("gtodo", "load failed", e)
            _state.update { it.copy(loaded = true) }
            _messages.tryEmit(UiMessage("Could not load events: ${e.message}"))
        }
    }

    fun selectTab(calendarId: Long) {
        _state.update { it.copy(currentTab = calendarId) }
    }

    fun refresh() {
        val s = _state.value
        val tabIds = s.settings.tabs.map { it.calendarId }.toSet()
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

    // Hide now, write after the undo window.
    private fun schedule(event: TodoEvent, text: String, errorText: String, write: () -> Unit) {
        val key = event.key
        // Guards against a double trigger (e.g. swipe + tap) for the same row.
        if (key in _state.value.hidden) return
        _state.update { it.copy(hidden = it.hidden + key) }
        pending[key] = AppScope.launch {
            delay(UNDO_WINDOW_MS)
            try {
                write()
                TodoWidget.refreshAll(app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("gtodo", errorText, e)
                _state.update { it.copy(hidden = it.hidden - key) }
                _messages.tryEmit(UiMessage("$errorText: ${e.message}"))
            }
        }
        _messages.tryEmit(UiMessage(text, undoKey = key))
    }

    fun undo(key: String) {
        pending.remove(key)?.cancel()
        _state.update { it.copy(hidden = it.hidden - key) }
    }

    fun saveSettings(settings: Settings) {
        SettingsStore.save(app, settings)
        AppScope.launch { TodoWidget.refreshAll(app) }
    }
}

val TodoEvent.displayTitle: String get() = title.ifBlank { "(no title)" }
