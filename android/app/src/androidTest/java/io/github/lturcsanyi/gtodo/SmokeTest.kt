package io.github.lturcsanyi.gtodo

import android.Manifest
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.github.lturcsanyi.gtodo.data.CalendarRepository
import io.github.lturcsanyi.gtodo.data.Settings
import io.github.lturcsanyi.gtodo.data.SettingsStore
import io.github.lturcsanyi.gtodo.data.TodoEvent
import io.github.lturcsanyi.gtodo.ui.displayTitle
import io.github.lturcsanyi.gtodo.ui.link
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.time.LocalDate

// UI smoke test on a real phone, with your own calendars and settings.
// Read-only: it switches tabs and opens/cancels menus and dialogs, but never
// writes. Run it with android/smoke-test.sh, which keeps the installed app
// (`connectedAndroidTest` would uninstall it, settings included).
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SmokeTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(GrantPermissionRule.grant(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
        .around(compose)

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var settings: Settings

    @Before
    fun waitForList() {
        settings = SettingsStore.load(context)
        assumeTrue("set up gtodo on the phone first", settings.isComplete)
        compose.waitUntil(15_000) {
            compose.onAllNodes(isTab).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
                    .fetchSemanticsNodes().isEmpty()
        }
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun tab(name: String) = compose.onNode(isTab and hasText(name))

    private fun events(calendarId: Long): List<TodoEvent> {
        val (from, to) = CalendarRepository.range(settings.historyDays)
        return CalendarRepository(context).instances(listOf(calendarId), from, to)
    }

    // The row the list scrolls to on open: the first todo from today on, else
    // the last one (all in the past). Its title proves which list is shown.
    private fun anchorTitle(calendarId: Long, empty: String): String {
        val events = events(calendarId)
        val today = LocalDate.now()
        return (events.firstOrNull { it.day >= today } ?: events.lastOrNull())?.displayTitle ?: empty
    }

    private fun waitForText(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun displayedNode(text: String): SemanticsNodeInteraction {
        waitForText(text)
        val nodes = compose.onAllNodes(hasText(text))
        val count = nodes.fetchSemanticsNodes().size
        return (0 until count).map { nodes[it] }.first { it.isDisplayed() }
    }

    // The bug from 2026-12-16: tapping a tab changed the state but not the screen.
    @Test
    fun tabsSwitchTheList() {
        val tabs = settings.tabs
        assumeTrue("needs 2+ tabs", tabs.size >= 2)
        for (t in tabs + tabs.first()) {
            tab(t.name).performClick()
            compose.waitForIdle()
            tab(t.name).assertIsSelected()
            tabs.filter { it != t }.forEach { tab(it.name).assertIsNotSelected() }
            waitForText(anchorTitle(t.calendarId, empty = "No events. ✨"))
        }
    }

    @Test
    fun badgesCountTodosDueTodayOrEarlier() {
        val today = LocalDate.now()
        for (t in settings.tabs) {
            val due = events(t.calendarId).count { it.day <= today }
            val texts = tab(t.name).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
            val expected = if (due == 0) listOf(t.name) else listOf(t.name, "$due")
            check(texts == expected) { "tab ${t.name}: shows $texts, expected $expected" }
        }
    }

    @Test
    fun doneViewOpensFromMenuAndBackReturns() {
        val first = settings.tabs.first()
        tab(first.name).performClick()
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        tab("Done").assertIsSelected()
        settings.tabs.forEach { tab(it.name).assertIsNotSelected() }
        waitForText(anchorTitle(settings.doneCalendarId!!, empty = "Nothing completed yet."))

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        check(compose.onAllNodes(isTab and hasText("Done")).fetchSemanticsNodes().isEmpty()) { "Done pill still shown" }
        tab(first.name).assertIsSelected()
    }

    @Test
    fun longPressMenuAndEditDialogOpenAndCancel() {
        val t = settings.tabs.firstOrNull { events(it.calendarId).isNotEmpty() }
        assumeTrue("needs a todo", t != null)
        tab(t!!.name).performClick()
        val event = events(t.calendarId).let { list -> list.firstOrNull { it.day >= LocalDate.now() } ?: list.last() }

        displayedNode(event.displayTitle).performTouchInput { longClick() }
        compose.onNodeWithText("Pick a date…").assertIsDisplayed()
        settings.tabs.filter { it != t }.forEach { compose.onNodeWithText("Move to ${it.name}").assertIsDisplayed() }

        compose.onNodeWithText("Edit title…").performClick()
        compose.onNodeWithText("Edit title").assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText(event.title)).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        check(compose.onAllNodes(hasText("Edit title")).fetchSemanticsNodes().isEmpty()) { "edit dialog still open" }
    }

    @Test
    fun searchFindsATodoTaggedWithItsTabAndCloses() {
        val t = settings.tabs.firstOrNull { tab -> events(tab.calendarId).any { it.link == null && it.title.isNotBlank() } }
        assumeTrue("needs a todo", t != null)
        val event = events(t!!.calendarId).first { it.link == null && it.title.isNotBlank() }
        tab(t.name).performClick()

        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNodeWithText("Search").performClick()
        compose.onNode(hasSetTextAction()).performTextInput(event.title.trim().take(40))
        // A result row = title + tab tag in one merged node (the search field holds the query too).
        val row = hasText(event.displayTitle) and hasText(t.name) and !hasSetTextAction()
        compose.waitUntil(10_000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        settings.tabs.forEach { tab(it.name).assertIsNotSelected() }
        check(compose.onAllNodes(hasContentDescription("Add todo")).fetchSemanticsNodes().isEmpty()) { "FAB shown while searching" }

        compose.onNodeWithContentDescription("Close search").performClick()
        compose.waitForIdle()
        check(compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty()) { "search still open" }
        tab(t.name).assertIsSelected()

        // Back closes search too.
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNodeWithText("Search").performClick()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        check(compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty()) { "back didn't close search" }
        tab(t.name).assertIsSelected()
    }

    @Test
    fun addDialogNamesTheCurrentTab() {
        val t = settings.tabs.last()
        tab(t.name).performClick()
        compose.onNodeWithContentDescription("Add todo").performClick()
        compose.onNodeWithText("New todo · ${t.name}").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        check(compose.onAllNodes(hasText("New todo · ${t.name}")).fetchSemanticsNodes().isEmpty()) { "add dialog still open" }
    }
}
