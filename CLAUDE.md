# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A single-user PWA that treats Google Calendar events as a todo list. Pure HTML/JS/CSS — **no build step, no bundler, no package manager, no linter**. Hosted on GitHub Pages; runs locally from any static server. The only tests are smoke tests (dev-only, see below).

## Common commands

Local dev:
```bash
python3 -m http.server 8000
```
`http://localhost:8000` must be in the OAuth client's Authorized JavaScript origins (Google Cloud Console) or sign-in fails.

Deploy: `git push` to `main`. GitHub Pages serves from repo root.

Exception to "no build step": `android/` is a standalone Gradle project (native app + widget, see below). Build: `cd android && ./gradlew assembleRelease`. It doesn't affect the PWA or Pages.

Smoke tests (run after changes):
```bash
npm --prefix test install   # once; dev-only (puppeteer-core), not used by the app
node test/smoke.mjs         # PWA: headless Chrome + fake Calendar API + stubbed GIS; serves the repo itself
android/smoke-test.sh       # Android: instrumented UI test on the connected phone (adb), read-only
```
`test/smoke.mjs` needs Google Chrome (`CHROME_PATH` to override); screenshots land in `test/out/`. `android/smoke-test.sh` installs the release build + test APK and runs `am instrument`; don't use `connectedAndroidTest`, it uninstalls the app (and its settings) afterwards.

## Architecture

Five JS files, each an IIFE that attaches a single global (`Store`, `Auth`, `Api`, `UI`, plus `app.js` which has no global). **Script load order in `index.html` matters** — `app.js` must load last; the others are referenced by name at runtime.

Boot flow (`js/app.js` → `boot()`):
1. No `clientId` in localStorage → onboarding view (paste OAuth Client ID).
2. Try cached token (`Auth.loadCachedToken`) → else silent refresh (`Auth.silentRefresh`, empty `prompt`) → else sign-in view.
3. No tabs configured or no Done calendar picked → tab-setup view.
4. Otherwise → fetch events and render.

Layer responsibilities:
- **`store.js`** — localStorage settings under key `gtodo.settings.v1` (`clientId`, `tabs[]` of `{calendarId, name}` (1–5, ordered), `defaultCalendarId`, `doneCalendarId`, `historyDays`: 365 / 1095 / null = all). `load()` one-time-migrates the old `sourceCalendarIds[]`/`importantCalendarId` model into `tabs[]`; `MAX_TABS` is exported.
- **`auth.js`** — Google Identity Services token client. Caches `{token, expiresAt, email}` under `gtodo.auth.v1`. GIS has one shared callback, so concurrent callers join one in-flight request (`waiters[]`) and all settle together; `error_callback` settles popup failures. `ensureToken()` (used by `api.js`) is cached token → silent refresh, and **never** opens the consent popup (blocked without a click): it throws an error with `authRequired: true`, and `app.js` shows the sign-in button.
- **`api.js`** — Thin `fetch` wrapper over Calendar REST v3; a 401 drops the token and retries once. `listEvents()` fans out across calendars in parallel, tags each event with `_calendarId`, paginates fully, requests only `LIST_FIELDS`. `listEvents(ids, { daysBefore, daysAhead = 365, q })`: `daysBefore` null = no `timeMin` (all history; the default, from `settings.historyDays`); `q` = Google full-text search. One failing calendar is logged and skipped, but auth errors and an all-calendars failure throw (an empty result would wipe the cache). `relocateEvent()` = move to another calendar (see Event actions).
- **`ui.js`** — Day-grouped rendering (all-day first within a day). Headers are sticky and get `data-today` / `data-future` attributes; `app.js` uses these as scroll anchors and for the floating Today chip. Date/time formatting is hardcoded to `'hu-HU'` locale; all-day dates are parsed as local dates. Owns the row swipe gesture, toast, action sheet (`<dialog id="sheet">`, with `{ section }` headings), pull-to-refresh, date helpers (`shiftedTimes`, `newEventTimes`), link-todo helpers (`linkIn`, `displayTitle`: a URL in a title shows as `host/path`), and the **tabs editor** (`renderTabsEditor`/`readTabsEditor`): one row per tab (default radio, calendar select, name, ▲▼ reorder, × remove), reused by both the picker and settings drawer.
- **`app.js`** — Builds the bottom tab bar from `settings.tabs` (one button per calendar with its colour dot and a badge: todos due today or overdue, red when any is overdue; bar shown only when ≥2 tabs). `currentTab` is the active calendarId; `renderCurrentTab` filters `eventsCache` by it, or shows `doneEvents` in **Done mode** (✓ button). A full reload lands on `defaultCalendarId`; in-session refresh keeps the current tab and scroll position. The last list is cached under `gtodo.cache.v1` and rendered before auth on boot (cleared on sign-out). On `visibilitychange`: hidden → flush pending writes; visible → refetch if older than `STALE_MS`, re-label days after midnight. **Search** (`searchQuery` non-null; `body.searching` swaps the app bar for `#search-bar`): debounced `Api.listEvents(tabs + Done, { q })`, all history, rendered by `renderEventList` in `mode: 'search'` (read-only rows, tab tag, filled check for Done); a tab click closes it.
- **`sw.js`** — App-shell cache, network-first for same-origin, never touches cross-origin (Google APIs/GIS pass through).

Event actions (all undoable: `schedule()` hides/replaces the row via `overrides`, writes after `UNDO_MS`; the toast's Undo cancels; `overrides` survive refreshes):
- **Complete** = `Api.relocateEvent` to the Done calendar, stamping `extendedProperties.private.gtodoFrom = <source calendarId>`. Plain events: patch the stamp, then `events.move`. Recurring instances (`recurringEventId` set; we list with `singleEvents=true`): `events.move` acts on the series, so insert a copy into Done + `events.delete` the instance id (cancels just that one).
- **Delete** = `events.delete`. Works on single instances.
- **Reschedule** = `events.patch` with new `start`/`end` (`UI.shiftedTimes`: keeps time of day + duration; all-day keeps its span). On an instance id this changes just that instance.
- **Move to another tab** = `relocateEvent` without a stamp (a recurring copy keeps its reminders; a completed one gets none).
- **Restore** (Done mode) = `relocateEvent` back to the `gtodoFrom` tab; asks via the action sheet when the stamp is missing or not a current tab.
- **Edit title** = `events.patch` `{summary}` (`<dialog id="edit-dialog">`); the row shows the new title during the undo window.
- **Quick add** = `events.insert` into the current tab (all-day, or 30 min at the given time).
- **Row ⋯** = action sheet: reschedule, move to, edit title (+ "Open in Google Calendar" for link todos).
- **Row tap** opens the title's URL for a link todo, else `e.htmlLink`, in a new tab.

## When changing JS or CSS files

Bump the cache name in `sw.js` (`const CACHE = 'gtodo-shell-vN'`) — otherwise installed PWAs keep serving stale code from the cache. If you add/remove a file in `js/` or `css/`, also update the `SHELL` array in `sw.js`.

## OAuth / deployment notes

- OAuth runs in Google's **Testing** mode (single user). Refresh tokens expire every ~7 days; user re-signs in.
- The OAuth Client ID is a public identifier — the only reason it lives in localStorage (not in the repo) is to keep the repo independent of any one user's Google project.
- Scope requested: `https://www.googleapis.com/auth/calendar` (full read/write, required for `events.move` and `events.delete`).

## Android app (`android/`)

Kotlin + Compose + Glance widget. Uses the on-device calendar provider (`CalendarContract`), not REST/OAuth — Android's account sync talks to Google.
- `data/CalendarRepository.kt` — queries `Instances` over `range(historyDays)` (null = from 0, i.e. all history; 365d ahead; tabs + Done; the widget uses the same lower bound). `search()` = all history, title contains (filtered in Kotlin: SQL LIKE doesn't fold case for accented letters). `moveTo()` = insert copy (+ its reminders, except on complete) into the target calendar + remove instance in one `applyBatch` (plain event → delete; recurring → cancelled exception; existing exception → set CANCELED); complete, restore and move-to-tab use it. `reschedule()` updates DTSTART/DTEND in place, except a recurring instance (copy at the new time + cancel). `rename()` updates TITLE (one instance of a series → exception via `CONTENT_EXCEPTION_URI`). `insert()` for quick add. `changes()` is a ContentObserver flow.
- `data/SettingsStore.kt` — SharedPreferences JSON, same shape as the PWA's `gtodo.settings.v1` but with local `Long` calendar ids; also per-widget tab. `historyDays` (null = all) is set by the History chips in Settings.
- `ui/TodoViewModel.kt` — writes (complete, delete, reschedule, restore, move, rename) are delayed `UNDO_WINDOW_MS` on `AppScope` (process-wide) so Undo can cancel them; meanwhile the row is hidden (`hidden`) or shows its new title (`retitled`). `showDone` switches the list to the Done calendar. `dueByCalendar()` feeds the tab badges. Search: `searchQuery` (null = closed) / `searchResults`, debounced, re-run after each reload; `selectTab`/`toggleDone` close it. UI: `SearchBar` replaces the (absent) top bar, `SearchResults` is a read-only list with tab tags; menu → Search, Back closes. No origin stamp on Android (ExtendedProperties is sync-adapter-only), so restore asks for the tab.
- `ui/Dialogs.kt` — quick-add, edit-title, date and time dialogs. Long-press a row = actions menu (reschedule, move to tab, edit title, open in calendar for link todos).
- `ui/Format.kt` — day/time labels and link todos (`linkIn`, `shortLink`, `displayTitle`; same rules as the PWA).
- `widget/` — `WidgetUpdates` arms a content-URI-triggered WorkManager job + a just-after-midnight job; the worker re-arms both.
- Row tap = the title's URL for a link todo, else generic `ACTION_VIEW` on the event URI → user's default calendar app.
- Tab pills use `selectable(role = Role.Tab)`: the smoke test finds them by that.
- `versionCode` = git commit count (`versionName` 1.0.N, shown at the bottom of Settings).
- ⚠ Compose: don't wrap a remembered value in `key(...)` in the middle of `TodoScreen` (`val x = key(k) { remember… }`). It recreated the remembered values after it and left Scaffold slots stale (tab switching broke). Per-tab list states live in a remembered map instead.
- `app/src/androidTest/…/SmokeTest.kt` — read-only UI smoke test on the real device (tabs, badges, Done + back, long-press menu, edit and add dialogs). Run with `android/smoke-test.sh`.

