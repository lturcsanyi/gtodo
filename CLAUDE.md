# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A single-user PWA that treats Google Calendar events as a todo list. Pure HTML/JS/CSS — **no build step, no bundler, no package manager, no test suite, no linter**. Hosted on GitHub Pages; runs locally from any static server.

## Common commands

Local dev:
```bash
python3 -m http.server 8000
```
`http://localhost:8000` must be in the OAuth client's Authorized JavaScript origins (Google Cloud Console) or sign-in fails.

Deploy: `git push` to `main`. GitHub Pages serves from repo root.

Exception to "no build step": `android/` is a standalone Gradle project (native app + widget, see below). Build: `cd android && ./gradlew assembleRelease`. It doesn't affect the PWA or Pages.

## Architecture

Five JS files, each an IIFE that attaches a single global (`Store`, `Auth`, `Api`, `UI`, plus `app.js` which has no global). **Script load order in `index.html` matters** — `app.js` must load last; the others are referenced by name at runtime.

Boot flow (`js/app.js` → `boot()`):
1. No `clientId` in localStorage → onboarding view (paste OAuth Client ID).
2. Try cached token (`Auth.loadCachedToken`) → else silent refresh (`Auth.silentRefresh`, empty `prompt`) → else sign-in view.
3. No tabs configured or no Done calendar picked → tab-setup view.
4. Otherwise → fetch events and render.

Layer responsibilities:
- **`store.js`** — localStorage settings under key `gtodo.settings.v1` (`clientId`, `tabs[]` of `{calendarId, name}` (1–5, ordered), `defaultCalendarId`, `doneCalendarId`). `load()` one-time-migrates the old `sourceCalendarIds[]`/`importantCalendarId` model into `tabs[]`; `MAX_TABS` is exported.
- **`auth.js`** — Google Identity Services token client. Caches `{token, expiresAt, email}` under `gtodo.auth.v1`. GIS has one shared callback, so concurrent callers join one in-flight request (`waiters[]`) and all settle together; `error_callback` settles popup failures. `ensureToken()` (used by `api.js`) is cached token → silent refresh, and **never** opens the consent popup (blocked without a click): it throws an error with `authRequired: true`, and `app.js` shows the sign-in button.
- **`api.js`** — Thin `fetch` wrapper over Calendar REST v3; a 401 drops the token and retries once. `listEvents()` fans out across calendars in parallel, tags each event with `_calendarId`, paginates fully, requests only `LIST_FIELDS`. Default window is **1000 days back, 365 days ahead** (wide, by design — the app is also a history viewer). One failing calendar is logged and skipped, but auth errors and an all-calendars failure throw (an empty result would wipe the cache). `relocateEvent()` = move to another calendar (see Event actions).
- **`ui.js`** — Day-grouped rendering (all-day first within a day). Headers are sticky and get `data-today` / `data-future` attributes; `app.js` uses these as scroll anchors and for the floating Today chip. Date/time formatting is hardcoded to `'hu-HU'` locale; all-day dates are parsed as local dates. Owns the row swipe gesture, toast, action sheet (`<dialog id="sheet">`), pull-to-refresh, date helpers (`shiftedTimes`, `newEventTimes`), and the **tabs editor** (`renderTabsEditor`/`readTabsEditor`): one row per tab (default radio, calendar select, name, ▲▼ reorder, × remove), reused by both the picker and settings drawer.
- **`app.js`** — Builds the bottom tab bar from `settings.tabs` (one button per calendar with its colour dot; bar shown only when ≥2 tabs). `currentTab` is the active calendarId; `renderCurrentTab` filters `eventsCache` by it, or shows `doneEvents` in **Done mode** (✓ button). A full reload lands on `defaultCalendarId`; in-session refresh keeps the current tab and scroll position. The last list is cached under `gtodo.cache.v1` and rendered before auth on boot (cleared on sign-out). On `visibilitychange`: hidden → flush pending writes; visible → refetch if older than `STALE_MS`, re-label days after midnight.
- **`sw.js`** — App-shell cache, network-first for same-origin, never touches cross-origin (Google APIs/GIS pass through).

Event actions (all undoable: `schedule()` hides/replaces the row via `overrides`, writes after `UNDO_MS`; the toast's Undo cancels; `overrides` survive refreshes):
- **Complete** = `Api.relocateEvent` to the Done calendar, stamping `extendedProperties.private.gtodoFrom = <source calendarId>`. Plain events: patch the stamp, then `events.move`. Recurring instances (`recurringEventId` set; we list with `singleEvents=true`): `events.move` acts on the series, so insert a copy into Done + `events.delete` the instance id (cancels just that one).
- **Delete** = `events.delete`. Works on single instances.
- **Reschedule** = `events.patch` with new `start`/`end` (`UI.shiftedTimes`: keeps time of day + duration; all-day keeps its span). On an instance id this changes just that instance.
- **Restore** (Done mode) = `relocateEvent` back to the `gtodoFrom` tab; asks via the action sheet when the stamp is missing or not a current tab.
- **Quick add** = `events.insert` into the current tab (all-day, or 30 min at the given time).
- **Row tap** opens `e.htmlLink` in a new tab.

## When changing JS or CSS files

Bump the cache name in `sw.js` (`const CACHE = 'gtodo-shell-vN'`) — otherwise installed PWAs keep serving stale code from the cache. If you add/remove a file in `js/` or `css/`, also update the `SHELL` array in `sw.js`.

## OAuth / deployment notes

- OAuth runs in Google's **Testing** mode (single user). Refresh tokens expire every ~7 days; user re-signs in.
- The OAuth Client ID is a public identifier — the only reason it lives in localStorage (not in the repo) is to keep the repo independent of any one user's Google project.
- Scope requested: `https://www.googleapis.com/auth/calendar` (full read/write, required for `events.move` and `events.delete`).

## Android app (`android/`)

Kotlin + Compose + Glance widget. Uses the on-device calendar provider (`CalendarContract`), not REST/OAuth — Android's account sync talks to Google.
- `data/CalendarRepository.kt` — queries `Instances` (same 1000d back / 365d ahead window; tabs + Done). `moveTo()` = insert copy into the target calendar + remove instance in one `applyBatch` (plain event → delete; recurring → cancelled exception; existing exception → set CANCELED); `complete()` and restore use it. `reschedule()` updates DTSTART/DTEND in place, except a recurring instance (copy at the new time + cancel). `insert()` for quick add. `changes()` is a ContentObserver flow.
- `data/SettingsStore.kt` — SharedPreferences JSON, same shape as the PWA's `gtodo.settings.v1` but with local `Long` calendar ids; also per-widget tab.
- `ui/TodoViewModel.kt` — writes (complete, delete, reschedule, restore) are delayed `UNDO_WINDOW_MS` on `AppScope` (process-wide) so Undo can cancel them. `showDone` switches the list to the Done calendar. No origin stamp on Android (ExtendedProperties is sync-adapter-only), so restore asks for the tab.
- `ui/Dialogs.kt` — quick-add dialog, date and time pickers. Long-press a row = reschedule menu.
- `widget/` — `WidgetUpdates` arms a content-URI-triggered WorkManager job + a just-after-midnight job; the worker re-arms both.
- Row tap = generic `ACTION_VIEW` on the event URI → user's default calendar app.
- No tests; verify on a device.

