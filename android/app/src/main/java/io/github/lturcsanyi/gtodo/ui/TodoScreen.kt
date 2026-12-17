package io.github.lturcsanyi.gtodo.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import io.github.lturcsanyi.gtodo.data.Tab
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.lturcsanyi.gtodo.data.TodoEvent
import io.github.lturcsanyi.gtodo.data.openEvent
import io.github.lturcsanyi.gtodo.data.openLink
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs

private sealed interface ListRow {
    val key: String
}

private data class DayHeader(val day: LocalDate, val label: String, val isToday: Boolean, val past: Boolean) : ListRow {
    override val key get() = "day-$day"
}

private data class EventItem(val event: TodoEvent, val past: Boolean) : ListRow {
    override val key get() = event.key
}

// `anchor` = today's header, else the first future one, else the end (all past).
private class Rows(val items: List<ListRow>, val anchor: Int)

private fun buildRows(events: List<TodoEvent>, today: LocalDate): Rows {
    val items = mutableListOf<ListRow>()
    var anchor = -1
    for ((day, dayEvents) in events.groupBy { it.day }) {
        val past = day < today
        if (anchor < 0 && day >= today) anchor = items.size
        items += DayHeader(day, dayLabel(day, today), day == today, past)
        dayEvents.forEach { items += EventItem(it, past) }
    }
    if (anchor < 0) anchor = (items.size - 1).coerceAtLeast(0)
    return Rows(items, anchor)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodoScreen(vm: TodoViewModel, onOpenSettings: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val view = LocalView.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val tabs = state.settings.tabs
    val currentTab = state.currentTab
    val showDone = state.showDone
    val searching = state.searchQuery != null
    // Identifies the list on screen: a tab's calendar, or the Done view.
    val listKey: Long? = if (showDone) DONE_LIST_KEY else currentTab
    val visible = state.visibleEvents
    val today = LocalDate.now()
    val rows = remember(visible, today) { buildRows(visible, today) }
    val colors = remember(state.calendars) { state.calendars.associate { it.id to it.color } }
    val due = remember(state.events, state.hidden, today) { state.dueByCalendar(today) }
    // One list per tab: sharing it makes the outgoing tab's rows fade out over the new ones.
    // Not key(listKey) { rememberLazyListState() }: a movable group here broke the
    // remembered slots after it, so Scaffold kept stale slot lambdas on tab switch.
    val listStates = remember { mutableMapOf<Long?, LazyListState>() }
    val listState = listStates.getOrPut(listKey) { LazyListState() }
    var adding by remember { mutableStateOf(false) }

    BackHandler(enabled = showDone) { vm.toggleDone() }
    BackHandler(enabled = searching) { vm.closeSearch() } // registered last: wins over Done

    LaunchedEffect(Unit) {
        vm.messages.collect { msg ->
            // Newest message wins; otherwise snackbars queue and Undo arrives too late.
            snackbar.currentSnackbarData?.dismiss()
            launch {
                val result = snackbar.showSnackbar(
                    message = msg.text,
                    actionLabel = if (msg.undoKey != null) "Undo" else null,
                    duration = SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) msg.undoKey?.let(vm::undo)
            }
        }
    }

    // Jump to today once per tab switch, as soon as that tab has rows (not on
    // later data refreshes). Keyed on emptiness too: after first-run setup the
    // tab is set before its events arrive.
    var scrolledTab by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(listKey, rows.items.isNotEmpty()) {
        if (rows.items.isNotEmpty() && scrolledTab != listKey) {
            listState.scrollToItem(rows.anchor)
            scrolledTab = listKey
        }
    }

    fun confirmTick() {
        view.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM
            else HapticFeedbackConstants.VIRTUAL_KEY
        )
    }

    fun scrollToToday() {
        scope.launch { listState.animateScrollToItem(rows.anchor) }
    }

    // Direction to today's header when it's off screen, else null (chip hidden).
    val todayDirection by remember(listState, rows) {
        derivedStateOf {
            val visibleItems = listState.layoutInfo.visibleItemsInfo
            when {
                rows.items.isEmpty() || visibleItems.isEmpty() -> null
                rows.anchor < visibleItems.first().index -> -1
                rows.anchor > visibleItems.last().index -> 1
                else -> null
            }
        }
    }

    Scaffold(
        topBar = {
            if (searching) SearchBar(initial = state.searchQuery.orEmpty(), onChange = vm::setSearch, onClose = vm::closeSearch)
        },
        bottomBar = {
            TabBar(
                tabs = tabs,
                current = currentTab,
                showDone = showDone,
                searching = searching,
                colors = colors,
                due = due,
                onSelect = vm::selectTab,
                onSearch = vm::openSearch,
                onToday = ::scrollToToday,
                onSync = vm::refresh,
                onToggleDone = vm::toggleDone,
                onSettings = onOpenSettings,
            )
        },
        floatingActionButton = {
            if (!searching) Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TodayChip(direction = todayDirection, onClick = ::scrollToToday)
                if (!showDone && currentTab != null) {
                    FloatingActionButton(onClick = { adding = true }) {
                        Icon(Icons.Filled.Add, contentDescription = "Add todo")
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.surface,
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = vm::refresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when {
                searching -> SearchResults(
                    query = state.searchQuery.orEmpty(),
                    results = state.searchResults,
                    tagFor = { e -> if (e.calendarId == state.settings.doneCalendarId) "Done" else tabs.firstOrNull { it.calendarId == e.calendarId }?.name.orEmpty() },
                    isDone = { it.calendarId == state.settings.doneCalendarId },
                    onOpen = { e -> e.link?.let(context::openLink) ?: context.openEvent(e) },
                )
                !state.loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                rows.items.isEmpty() -> LazyColumn(Modifier.fillMaxSize()) {
                    // Scrollable so pull-to-refresh still works when empty.
                    item {
                        Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                if (showDone) "Nothing completed yet." else "No events. ✨",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
                else -> key(listKey) {
                    EventList(
                        rows = rows,
                        listState = listState,
                        done = showDone,
                        tabs = tabs,
                        returnTab = currentTab,
                        onComplete = { confirmTick(); vm.complete(it) },
                        onDelete = { confirmTick(); vm.delete(it) },
                        onRestore = { e, calendarId -> confirmTick(); vm.restore(e, calendarId) },
                        onReschedule = { e, day -> confirmTick(); vm.reschedule(e, day) },
                        onMove = { e, calendarId -> confirmTick(); vm.move(e, calendarId) },
                        onRename = vm::rename,
                        // A link todo opens its link; the event is in the long-press menu.
                        onOpen = { e -> e.link?.let(context::openLink) ?: context.openEvent(e) },
                        onOpenEvent = { context.openEvent(it) },
                    )
                }
            }
        }
    }

    if (adding) {
        AddTodoDialog(
            tabName = tabs.firstOrNull { it.calendarId == currentTab }?.name.orEmpty(),
            onAdd = { title, day, time -> adding = false; vm.add(title, day, time) },
            onDismiss = { adding = false },
        )
    }
}

private const val DONE_LIST_KEY = -1L // calendar ids are positive

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EventList(
    rows: Rows,
    listState: LazyListState,
    done: Boolean,
    tabs: List<Tab>,
    returnTab: Long?,
    onComplete: (TodoEvent) -> Unit,
    onDelete: (TodoEvent) -> Unit,
    onRestore: (TodoEvent, Long) -> Unit,
    onReschedule: (TodoEvent, LocalDate) -> Unit,
    onMove: (TodoEvent, Long) -> Unit,
    onRename: (TodoEvent, String) -> Unit,
    onOpen: (TodoEvent) -> Unit,
    onOpenEvent: (TodoEvent) -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        rows.items.forEach { row ->
            when (row) {
                is DayHeader -> stickyHeader(key = row.key) { DayHeaderView(row) }
                is EventItem -> item(key = row.key) {
                    SwipeableEventRow(
                        item = row,
                        done = done,
                        tabs = tabs,
                        returnTab = returnTab,
                        onComplete = { onComplete(row.event) },
                        onDelete = { onDelete(row.event) },
                        onRestore = { onRestore(row.event, it) },
                        onReschedule = { onReschedule(row.event, it) },
                        onMove = { onMove(row.event, it) },
                        onRename = { onRename(row.event, it) },
                        onOpen = { onOpen(row.event) },
                        onOpenEvent = { onOpenEvent(row.event) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }
}

@Composable
private fun DayHeaderView(header: DayHeader) {
    val color = when {
        header.isToday -> MaterialTheme.colorScheme.error
        header.past -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurface
    }
    Text(
        text = header.label.uppercase(),
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = color,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp),
    )
}

private const val SWIPE_FRACTION = 0.5f // of the row width

private enum class RowMenu { Actions, Restore }

// Same targets as the PWA: Today / Tomorrow / Next Monday, minus the current day.
private fun rescheduleOptions(current: LocalDate, today: LocalDate): List<Pair<String, LocalDate>> =
    listOf(
        "Today" to today,
        "Tomorrow" to today.plusDays(1),
        "Next Monday" to today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)),
    ).filter { it.second != current }

// Todo rows: tap circle / swipe right = complete, long-press = actions menu
// (reschedule, move to another tab, edit title).
// Done rows: tap circle = restore (asks which tab), swipe right = restore to the
// tab you came from. Swipe left deletes in both.
@Composable
private fun SwipeableEventRow(
    item: EventItem,
    done: Boolean,
    tabs: List<Tab>,
    returnTab: Long?,
    onComplete: () -> Unit,
    onDelete: () -> Unit,
    onRestore: (Long) -> Unit,
    onReschedule: (LocalDate) -> Unit,
    onMove: (Long) -> Unit,
    onRename: (String) -> Unit,
    onOpen: () -> Unit,
    onOpenEvent: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf<RowMenu?>(null) }
    var pickDay by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }

    fun swipeRight() {
        if (!done) onComplete()
        else (returnTab ?: tabs.firstOrNull()?.calendarId)?.let(onRestore)
    }

    fun tapCheck() {
        when {
            !done -> onComplete()
            tabs.size == 1 -> onRestore(tabs[0].calendarId)
            else -> menu = RowMenu.Restore
        }
    }

    // Deliberate drags only: a quick flick while scrolling would otherwise
    // dismiss after a short drag (Material accepts any fast fling).
    var rowWidth by remember { mutableFloatStateOf(0f) }
    lateinit var dismissState: SwipeToDismissBoxState
    dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            val farEnough = rowWidth > 0f && abs(dismissState.requireOffset()) >= rowWidth * SWIPE_FRACTION
            when {
                !farEnough -> false
                value == SwipeToDismissBoxValue.StartToEnd -> { swipeRight(); true }
                value == SwipeToDismissBoxValue.EndToStart -> { onDelete(); true }
                else -> false
            }
        },
        positionalThreshold = { it * SWIPE_FRACTION },
    )
    Box(modifier) {
        SwipeToDismissBox(
            state = dismissState,
            modifier = Modifier.onSizeChanged { rowWidth = it.width.toFloat() },
            backgroundContent = {
                val (bg, icon, align) = when (dismissState.dismissDirection) {
                    SwipeToDismissBoxValue.StartToEnd ->
                        Triple(
                            MaterialTheme.colorScheme.tertiaryContainer,
                            if (done) Icons.AutoMirrored.Filled.ArrowBack else Icons.Filled.Check,
                            Alignment.CenterStart,
                        )
                    SwipeToDismissBoxValue.EndToStart ->
                        Triple(MaterialTheme.colorScheme.errorContainer, Icons.Filled.Delete, Alignment.CenterEnd)
                    SwipeToDismissBoxValue.Settled -> Triple(Color.Transparent, null, Alignment.CenterStart)
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp, vertical = 3.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(bg)
                        .padding(horizontal = 20.dp),
                    contentAlignment = align,
                ) {
                    icon?.let { Icon(it, contentDescription = null) }
                }
            },
        ) {
            EventRow(
                item = item,
                done = done,
                onCheck = ::tapCheck,
                onOpen = onOpen,
                onLongPress = { if (!done) menu = RowMenu.Actions },
            )
        }
        DropdownMenu(expanded = menu != null, onDismissRequest = { menu = null }) {
            when (menu) {
                RowMenu.Actions -> {
                    rescheduleOptions(item.event.day, LocalDate.now()).forEach { (label, day) ->
                        DropdownMenuItem(text = { Text(label) }, onClick = { menu = null; onReschedule(day) })
                    }
                    DropdownMenuItem(
                        text = { Text("Pick a date…") },
                        leadingIcon = { Icon(Icons.Filled.DateRange, contentDescription = null) },
                        onClick = { menu = null; pickDay = true },
                    )
                    val otherTabs = tabs.filter { it.calendarId != item.event.calendarId }
                    if (otherTabs.isNotEmpty()) HorizontalDivider()
                    otherTabs.forEach { tab ->
                        DropdownMenuItem(
                            text = { Text("Move to ${tab.name}") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null) },
                            onClick = { menu = null; onMove(tab.calendarId) },
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Edit title…") },
                        leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                        onClick = { menu = null; editing = true },
                    )
                    if (item.event.link != null) {
                        DropdownMenuItem(
                            text = { Text("Open in calendar") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = null) },
                            onClick = { menu = null; onOpenEvent() },
                        )
                    }
                }
                RowMenu.Restore -> tabs.forEach { tab ->
                    DropdownMenuItem(text = { Text("Restore to ${tab.name}") }, onClick = { menu = null; onRestore(tab.calendarId) })
                }
                null -> {}
            }
        }
    }
    if (pickDay) {
        DayPickerDialog(
            initial = item.event.day,
            onPick = { pickDay = false; onReschedule(it) },
            onDismiss = { pickDay = false },
        )
    }
    if (editing) {
        EditTitleDialog(
            initial = item.event.title,
            onSave = { editing = false; onRename(it) },
            onDismiss = { editing = false },
        )
    }
}

// The title with its URL (if any) short, underlined and in the link colour.
// Same text as `displayTitle`.
private fun linkedTitle(title: String, linkColor: Color): AnnotatedString {
    val t = title.ifBlank { "(no title)" }
    val link = linkIn(t) ?: return AnnotatedString(t)
    return buildAnnotatedString {
        append(t.substring(0, link.start))
        withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) { append(shortLink(link.url)) }
        append(t.substring(link.end))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EventRow(
    item: EventItem,
    done: Boolean,
    onCheck: (() -> Unit)?, // null = read-only row (search results)
    onOpen: () -> Unit,
    onLongPress: (() -> Unit)?,
    tag: String? = null,    // tab name, shown after the title in search results
) {
    val e = item.event
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .alpha(if (item.past) 0.6f else 1f),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .heightIn(min = 56.dp)
                .combinedClickable(onClick = onOpen, onLongClick = onLongPress),
        ) {
            // Whole left zone (circle + time) completes — a bigger target than the circle.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .then(if (onCheck != null) Modifier.clickable(onClick = onCheck) else Modifier)
                    .padding(start = 12.dp, end = 6.dp, top = 16.dp, bottom = 16.dp),
            ) {
                if (done) {
                    Box(
                        Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = "Restore",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                } else {
                    Box(
                        Modifier
                            .size(22.dp)
                            .border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                    )
                }
                Text(
                    timeLabel(e),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.width(30.dp),
                )
            }
            Box(
                Modifier
                    .width(3.dp)
                    .height(24.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(e.color))
            )
            Spacer(Modifier.width(10.dp))
            val linkColor = MaterialTheme.colorScheme.primary
            Text(
                remember(e.title, linkColor) { linkedTitle(e.title, linkColor) },
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 16.dp, top = 12.dp, bottom = 12.dp),
            )
            if (tag != null) {
                Text(
                    tag,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier
                        .padding(end = 12.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
    }
}

// Replaces the (absent) top bar while searching. The query lives here, not only
// in the view model: a TextField fed from a StateFlow lags a frame and jumps the cursor.
@Composable
private fun SearchBar(initial: String, onChange: (String) -> Unit, onClose: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it; onChange(it) },
                placeholder = { Text("Search all todos") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focus),
            )
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.Close, contentDescription = "Close search")
            }
        }
    }
}

// Read-only matches from the tabs + Done, all history, each tagged with its tab.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchResults(
    query: String,
    results: List<TodoEvent>?,
    tagFor: (TodoEvent) -> String,
    isDone: (TodoEvent) -> Boolean,
    onOpen: (TodoEvent) -> Unit,
) {
    val today = LocalDate.now()
    val rows = remember(results, today) { buildRows(results.orEmpty(), today) }
    val listState = rememberLazyListState()
    LaunchedEffect(rows) { if (rows.items.isNotEmpty()) listState.scrollToItem(rows.anchor) }
    if (rows.items.isEmpty()) {
        val text = when {
            query.trim().length < SEARCH_MIN_CHARS -> "Type at least $SEARCH_MIN_CHARS letters."
            results == null -> "Searching…"
            else -> "No matches."
        }
        // Scrollable so pull-to-refresh still works when empty.
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                    Text(text, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    } else {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            rows.items.forEach { row ->
                when (row) {
                    is DayHeader -> stickyHeader(key = row.key) { DayHeaderView(row) }
                    is EventItem -> item(key = row.key) {
                        EventRow(
                            item = row,
                            done = isDone(row.event),
                            onCheck = null,
                            onOpen = { onOpen(row.event) },
                            onLongPress = null,
                            tag = tagFor(row.event),
                        )
                    }
                }
            }
        }
    }
}

// Compact replacement for NavigationBar (80dp): one pill per tab, the selected
// one filled.
@Composable
private fun TabBar(
    tabs: List<Tab>,
    current: Long?,
    showDone: Boolean,
    searching: Boolean,
    colors: Map<Long, Int>,
    due: Map<Long, Due>,
    onSelect: (Long) -> Unit,
    onSearch: () -> Unit,
    onToday: () -> Unit,
    onSync: () -> Unit,
    onToggleDone: () -> Unit,
    onSettings: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .height(52.dp)
                .padding(horizontal = 8.dp),
        ) {
            tabs.forEach { tab ->
                TabPill(
                    label = tab.name,
                    selected = !showDone && !searching && tab.calendarId == current,
                    onClick = { onSelect(tab.calendarId) },
                    badge = due[tab.calendarId],
                ) {
                    ColorDot(colors[tab.calendarId]?.let(::Color) ?: Color.Gray, 8)
                }
            }
            if (showDone) {
                TabPill(label = "Done", selected = !searching, onClick = {}) {
                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(14.dp))
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Menu")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (!searching) {
                        DropdownMenuItem(
                            text = { Text("Search") },
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                            onClick = { menuOpen = false; onSearch() },
                        )
                        DropdownMenuItem(
                            text = { Text("Today") },
                            leadingIcon = { Icon(Icons.Filled.DateRange, contentDescription = null) },
                            onClick = { menuOpen = false; onToday() },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (showDone) "Back to todos" else "Done") },
                        leadingIcon = { Icon(Icons.Filled.Check, contentDescription = null) },
                        onClick = { menuOpen = false; onToggleDone() },
                    )
                    DropdownMenuItem(
                        text = { Text("Sync") },
                        leadingIcon = { Icon(Icons.Filled.Refresh, contentDescription = null) },
                        onClick = { menuOpen = false; onSync() },
                    )
                    DropdownMenuItem(
                        text = { Text("Settings") },
                        leadingIcon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                        onClick = { menuOpen = false; onSettings() },
                    )
                }
            }
        }
    }
}

// One pill in the tab bar, filled when selected. `leading` = colour dot or icon;
// `badge` = todos due today or overdue (red when any is overdue).
@Composable
private fun RowScope.TabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    badge: Due? = null,
    leading: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .weight(1f)
            .height(38.dp)
            .clip(RoundedCornerShape(19.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .selectable(selected = selected, onClick = onClick, role = Role.Tab)
            .padding(horizontal = 10.dp),
    ) {
        leading()
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
            else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false), // the label shrinks, not the badge
        )
        if (badge != null) {
            val overdue = badge.overdue > 0
            Spacer(Modifier.width(5.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 18.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 5.dp),
            ) {
                Text(
                    "${badge.count}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (overdue) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// Floating "↑ Today" / "↓ Today" pill, shown only while today is off screen.
@Composable
private fun TodayChip(direction: Int?, onClick: () -> Unit) {
    // Remember the last direction so the arrow doesn't vanish during fade-out.
    var lastDirection by remember { mutableStateOf(1) }
    if (direction != null) lastDirection = direction
    AnimatedVisibility(visible = direction != null, enter = fadeIn(), exit = fadeOut()) {
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shadowElevation = 3.dp,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
            ) {
                Icon(
                    if (lastDirection < 0) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("Today", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
fun ColorDot(color: Color, sizeDp: Int = 10) {
    Box(
        Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(color)
    )
}
