# gtodo

A personal productivity tool that treats your Google Calendar events as a todo list.

- Dense, Things-style list view (Today, Tomorrow, later days)
- Bottom tab bar with one tab per calendar (up to 5, reorderable, with a default; the bar only appears when you have 2+). Each tab shows how many todos are due today or overdue (red when any is overdue).
- Tap an event → opens it in Google Calendar. **Link todos**: a URL in the title shows short (`instagram.com/p/…`) and tapping opens the link instead
- **Complete** → moves the event to your "Done" calendar (tap the circle or swipe right). Works on single instances of recurring events too.
- **Delete** → removes the event (× or swipe left)
- **Undo**: every change waits ~4 s with an Undo toast before writing
- **Quick add** (+): title, Today / Tomorrow / any date, optional time (no time = all day)
- **⋯ on a row**: reschedule (Today / Tomorrow / Next Monday / pick a date; keeps the time of day), **move to another tab**, **edit title**
- **Done view** (✓ in the top bar): completed events; tap the filled circle to restore one to the tab it came from
- **Search** (🔍 in the top bar): finds todos in every tab and in Done, across all history (Google's full-text search: title, description, location). Results are read-only and tagged with their tab
- **History** setting: how far back the lists go — 1 year, 3 years or **All** (default; no lower bound)
- Opens instantly from a local copy of the last list (readable offline), then refreshes; also refreshes when you come back to the app
- Installable as a PWA on Android (and desktop)
- Pure HTML + JS, no build step, hosted on GitHub Pages

This is a single-user app. The OAuth client runs in **testing** mode with you as the only test user — no Google verification needed.

---

## 1. Google Cloud setup (one-time)

You need an OAuth 2.0 Client ID before the app can talk to Google Calendar.

### 1.1 Create a project
1. Open the [Google Cloud Console](https://console.cloud.google.com/).
2. Top bar → project dropdown → **New Project**. Name it `gtodo` (or whatever). Create.
3. Make sure the new project is selected in the top bar.

### 1.2 Enable the Calendar API
1. Left nav → **APIs & Services** → **Library**.
2. Search for **Google Calendar API**. Open it. Click **Enable**.

### 1.3 Configure the OAuth consent screen
1. Left nav → **APIs & Services** → **OAuth consent screen**.
2. User type: **External**. Create.
3. Fill in:
   - **App name**: `gtodo` (or anything)
   - **User support email**: your email
   - **Developer contact**: your email
4. Save and continue through the "Scopes" step (you don't need to pre-declare scopes here — the app requests them at runtime).
5. **Test users** step: click **Add users**, add your own Google account email. Save.
6. The app will stay in **Testing** mode. That's fine for personal use; tokens will expire every 7 days and you'll just re-sign-in. No verification needed.

### 1.4 Create the OAuth Client ID
1. Left nav → **APIs & Services** → **Credentials**.
2. **+ Create credentials** → **OAuth client ID**.
3. Application type: **Web application**.
4. Name: `gtodo web client`.
5. **Authorized JavaScript origins** — add both:
   - `https://<your-github-username>.github.io` (for GitHub Pages)
   - `http://localhost:8000` (for local dev)
6. **Authorized redirect URIs**: leave empty. The app uses the Google Identity Services token client which doesn't use redirects.
7. Create. Copy the **Client ID** (looks like `1234567890-abc...apps.googleusercontent.com`).

You'll paste this Client ID into the app's settings on first run — it's not stored in the repo, so the repo stays safe to push public.

---

## 2. Deploy to GitHub Pages

1. Create a new GitHub repo (e.g. `gtodo`).
2. Push this folder to it:
   ```bash
   cd /Users/laszloturcsanyi/personal/git/gtodo
   git init
   git add .
   git commit -m "Initial commit"
   git branch -M main
   git remote add origin git@github.com:<your-username>/gtodo.git
   git push -u origin main
   ```
3. On GitHub → repo → **Settings** → **Pages**.
4. Source: **Deploy from a branch**, branch `main`, folder `/ (root)`. Save.
5. Wait a minute, then visit `https://<your-username>.github.io/gtodo/`.

---

## 3. First-run setup in the app

1. Open the app URL on your phone or desktop.
2. You'll see a settings screen. Paste the OAuth **Client ID** from step 1.4. Save.
3. Click **Sign in with Google**. Google will warn that the app isn't verified — that's expected in Testing mode. Click **Continue**.
4. Grant calendar access.
5. A tab-setup screen appears. Each **tab** shows the events of one calendar:
   - Add 1–5 calendars (work cal, personal cal, etc.). Each becomes a tab in the bottom bar (shown only when you have 2+).
   - Optionally rename each tab and reorder them with ▲▼.
   - Pick which tab is the **default** (shown on load) with the radio button.
   - Choose your **Done** calendar (where Complete moves events to). Create a calendar called "Done" in Google Calendar first if you don't have one.
6. Save. Your events appear as a todo list. Reopen this anytime from the settings drawer.

### Install as a PWA on Android
1. Open the GitHub Pages URL in Chrome on Android.
2. Menu → **Install app** (or **Add to Home Screen**).
3. Launch from the home screen — it runs full-screen like a native app.

---

## 4. Local development

Any static server works. From this folder:

```bash
python3 -m http.server 8000
```

Then open `http://localhost:8000`. Make sure `http://localhost:8000` is in the **Authorized JavaScript origins** list (step 1.4) or sign-in will fail.

Smoke test (needs Node and Google Chrome; no real Google account involved):

```bash
npm --prefix test install   # once
node test/smoke.mjs         # prints PASS/FAIL per check; screenshots in test/out/
```

---

## 5. Project layout

```
gtodo/
├── index.html              # app shell
├── manifest.webmanifest    # PWA manifest
├── sw.js                   # service worker (caches app shell)
├── icons/icon.svg          # PWA icon
├── css/style.css           # dense list styling
├── apps-script/            # optional nightly automation (see apps-script/README.md)
├── android/                # optional native Android app + widget (see section 7)
├── test/                   # dev-only smoke test (headless Chrome, fake Calendar API)
└── js/
    ├── app.js              # entry, orchestrates everything
    ├── auth.js             # Google Identity Services token client
    ├── api.js              # Google Calendar REST v3 wrapper
    ├── store.js            # localStorage settings
    └── ui.js               # rendering + day grouping
```

---

## 6. Notes & caveats

- **Testing mode token lifetime**: refresh tokens issued in Testing mode expire after 7 days. You'll need to sign in again roughly weekly. To get longer-lived tokens, you'd have to put the app through Google's verification process.
- **Recurring events**: `events.move` acts on a whole series, so completing one instance instead copies it into Done and cancels that instance (same as the Android app). The copy has a new id and no reminders or attendees. Delete and reschedule act on the single instance.
- **Restore** sends an event back to the tab it was completed from (the PWA stamps the tab in the event's private extended properties). Events completed before this, or by the Android app, ask which tab.
- **Time zones**: events are rendered in your browser's local time zone.
- **Optional automation**: [`apps-script/`](apps-script/) holds a standalone Google Apps Script that runs nightly *as you* and rolls unfinished todos in a chosen calendar forward to the next day, so overdue items don't get buried. It runs server-side on a schedule (the PWA can't — it only runs while open) and isn't affected by the 7-day token expiry. See [its README](apps-script/README.md) to set up.
- The OAuth Client ID is a **public** identifier — even if you commit it, it's not a secret. The app keeps it in localStorage just to avoid polluting the repo.

---

## 7. Native Android app (optional)

`android/` is a separate Kotlin + Jetpack Compose app with a home-screen widget. It does **not** use the Calendar REST API or OAuth: it reads and writes the calendars already synced to the phone (`CalendarContract`), and Android's account sync pushes changes to Google. So no Client ID, no weekly re-sign-in, and it works offline.

Build and install (needs JDK 17+ and the Android SDK; set `sdk.dir` in `android/local.properties` or `ANDROID_HOME`):

```bash
cd android
./gradlew assembleRelease     # app/build/outputs/apk/release/app-release.apk
adb install -r app/build/outputs/apk/release/app-release.apk
```

The release build is signed with the debug key (fine for sideloading, not for Play). Its version code is the git commit count; Settings shows the version.

UI smoke test on the connected phone (read-only, uses your real calendars; keeps the app installed):

```bash
android/smoke-test.sh
```

Differences from the PWA:
- **Complete** = copy the event into the Done calendar + remove this instance (Android can't move events between calendars). The copy has a new id, no reminders, no attendees. Works on single instances of recurring events too. **Move to another tab** works the same way, but keeps the reminders.
- **Delete** and Complete wait ~4 s with an **Undo** snackbar before writing. Swipe right = complete, swipe left = delete.
- **Quick add**: the + button adds to the current tab.
- **Long-press a row**: reschedule, move to another tab, edit title (and "Open in calendar" for link todos). Rescheduling one instance of a recurring event copies it to the new day and cancels the instance.
- **Done view**: menu → Done. Tap the filled circle to pick the tab to restore to; swipe right restores to the tab you opened Done from.
- **Search**: menu → Search. Matches titles only (case-insensitive), in every tab and Done, all history. **History** setting as in the PWA.
- **Row tap** opens the event in your default calendar app (choose it once with "Always"), or the link of a link todo.
- Settings are separate from the PWA (local calendar ids); set tabs again on first run. Only calendars with sync on appear.
- **Widget**: overdue + today for one tab (default tab, or pick via "Reconfigure"). Tapping the circle completes immediately, without undo.

