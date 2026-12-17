// Entry point. Wires together store / auth / api / ui.
(function () {
  const UNDO_MS = 4500;          // writes wait this long so Undo can cancel them (as on Android)
  const STALE_MS = 60 * 1000;    // refetch on resume when the data is older than this
  const CACHE_KEY = 'gtodo.cache.v1';
  const FROM_PROP = 'gtodoFrom'; // extendedProperties.private: tab a completed event came from

  let calendarsCache = [];
  let calendarsById = new Map();
  let colorsCache = null;
  let eventsCache = [];
  let currentTab = ''; // calendarId of the active tab
  let doneMode = false; // showing the Done calendar instead of a tab
  let doneEvents = null; // Done calendar events; null = not loaded yet / stale
  let lastFetchAt = 0;
  let renderedDay = ''; // dayKey of "today" at the last render, to notice midnight
  let searchQuery = null; // search box text; null = not searching
  let searchResults = null; // matches across tabs + Done; null = none yet
  let searchSeq = 0; // drops answers to outdated searches
  let searchTimer = null;

  // Writes waiting out their undo window, by eventKey. Meanwhile `overrides`
  // hides the event (null) or shows its new version, also across refreshes.
  const pendingWrites = new Map();
  const overrides = new Map();

  function eventKey(e) {
    return `${e._calendarId}\n${e.id}`;
  }

  function titleOf(e) {
    return UI.displayTitle(e);
  }

  // Per-event color: event.colorId wins, else the source calendar's color.
  function colorFor(event) {
    const evColorId = event.colorId;
    if (evColorId && colorsCache && colorsCache.event && colorsCache.event[evColorId]) {
      return colorsCache.event[evColorId].background;
    }
    const cal = calendarsById.get(event._calendarId);
    return cal ? cal.colorBackground : 'transparent';
  }

  const els = {
    appbar: document.querySelector('.appbar'),
    appTitle: document.getElementById('app-title'),
    refreshBtn: document.getElementById('refresh-btn'),
    todayBtn: document.getElementById('today-btn'),
    doneBtn: document.getElementById('done-btn'),
    searchBtn: document.getElementById('search-btn'),
    searchBar: document.getElementById('search-bar'),
    searchInput: document.getElementById('search-input'),
    searchClose: document.getElementById('search-close'),
    settingsBtn: document.getElementById('settings-btn'),
    viewList: document.getElementById('view-list'),
    eventList: document.getElementById('event-list'),
    emptyMsg: document.getElementById('empty-msg'),
    addBtn: document.getElementById('add-btn'),
    todayChip: document.getElementById('today-chip'),
    ptr: document.getElementById('ptr'),

    // quick add
    addDialog: document.getElementById('add-dialog'),
    addForm: document.getElementById('add-form'),
    addTabName: document.getElementById('add-tab-name'),
    addTitle: document.getElementById('add-title'),
    addDate: document.getElementById('add-date'),
    addTime: document.getElementById('add-time'),
    addCancel: document.getElementById('add-cancel'),

    // edit title
    editDialog: document.getElementById('edit-dialog'),
    editForm: document.getElementById('edit-form'),
    editTitle: document.getElementById('edit-title'),
    editCancel: document.getElementById('edit-cancel'),

    // onboarding
    clientIdInput: document.getElementById('client-id-input'),
    clientIdSave: document.getElementById('client-id-save'),

    // sign-in
    signinBtn: document.getElementById('signin-btn'),

    // pickcals
    pickcalsTabs: document.getElementById('pickcals-tabs'),
    pickcalsAddTab: document.getElementById('pickcals-add-tab'),
    doneCalSelect: document.getElementById('done-cal-select'),
    pickcalsSave: document.getElementById('pickcals-save'),

    // settings drawer
    settingsDrawer: document.getElementById('settings-drawer'),
    settingsClose: document.getElementById('settings-close'),
    settingsSave: document.getElementById('settings-save'),
    settingsTabs: document.getElementById('settings-tabs'),
    settingsAddTab: document.getElementById('settings-add-tab'),
    settingsDoneSelect: document.getElementById('settings-done-select'),
    settingsHistory: document.getElementById('settings-history'),
    settingsClientId: document.getElementById('settings-client-id'),
    settingsClientIdSave: document.getElementById('settings-client-id-save'),
    accountInfo: document.getElementById('account-info'),
    signoutBtn: document.getElementById('signout-btn'),

    // tab bar (buttons built dynamically)
    tabbar: document.getElementById('tabbar'),
  };

  function listVisible() {
    return !els.viewList.classList.contains('hidden');
  }

  function haptic() {
    if (navigator.vibrate) navigator.vibrate(10);
  }

  // Sticky day headers and scroll anchors sit just below the app bar.
  function syncAppbarHeight() {
    document.documentElement.style.setProperty('--appbar-h', els.appbar.offsetHeight + 'px');
  }

  function todayAnchor() {
    // Prefer the explicit "today" header; otherwise the next future one.
    return els.eventList.querySelector('[data-today]') || els.eventList.querySelector('[data-future]');
  }

  function scrollToToday(behavior = 'smooth') {
    const target = todayAnchor();
    if (target) target.scrollIntoView({ block: 'start', behavior });
  }

  // Floating "↑ Today" / "↓ Today" chip, shown only while today is off screen.
  let anchorObserver = null;
  function observeTodayAnchor() {
    if (anchorObserver) anchorObserver.disconnect();
    els.todayChip.classList.add('hidden');
    const anchor = todayAnchor();
    if (!anchor) return;
    const top = els.appbar.offsetHeight;
    const bottom = els.tabbar.classList.contains('hidden') ? 0 : els.tabbar.offsetHeight;
    anchorObserver = new IntersectionObserver(([entry]) => {
      const off = !entry.isIntersecting;
      els.todayChip.classList.toggle('hidden', !off);
      if (off) els.todayChip.textContent = (entry.boundingClientRect.top < top ? '↑' : '↓') + ' Today';
    }, { rootMargin: `-${top}px 0px -${bottom}px 0px` });
    anchorObserver.observe(anchor);
  }

  function showError(msg) {
    UI.toast(msg, { error: true });
  }

  // Only a click can open Google's consent popup, so a lost session sends the
  // user to the sign-in button instead of opening it from a background request.
  function requireSignIn() {
    els.tabbar.classList.add('hidden');
    document.body.classList.remove('has-tabbar');
    UI.showOnly('view-signin');
  }

  function handleError(prefix, err) {
    if (err && err.authRequired) {
      console.warn('[gtodo]', prefix, err);
      requireSignIn();
      return;
    }
    console.error(err);
    showError(`${prefix}: ${err && err.message}`);
  }

  // ---- Local cache: instant start + offline reading ----

  function slim(e) {
    const { id, summary, start, end, colorId, htmlLink, recurringEventId, extendedProperties, _calendarId } = e;
    return { id, summary, start, end, colorId, htmlLink, recurringEventId, extendedProperties, _calendarId };
  }

  function saveCache() {
    try {
      localStorage.setItem(CACHE_KEY, JSON.stringify({
        events: eventsCache.map(slim),
        calendars: calendarsCache,
        colors: colorsCache ? { event: colorsCache.event } : null,
      }));
    } catch (err) {
      console.warn('[gtodo] could not cache events', err);
    }
  }

  function loadCache() {
    try {
      const c = JSON.parse(localStorage.getItem(CACHE_KEY));
      return c && Array.isArray(c.events) ? c : null;
    } catch {
      return null;
    }
  }

  // ---- Loading + rendering ----

  async function loadAndRender({ scroll = false } = {}) {
    const settings = Store.load();
    if (!settings.tabs.length) {
      UI.showOnly('view-pickcals');
      return;
    }
    document.body.classList.add('refreshing');
    try {
      const idsToFetch = settings.tabs.map(t => t.calendarId);
      // Fetch events, calendars, and the color palette in parallel.
      // Calendars + palette are needed to resolve per-event colors for the row accent.
      const [events, , , done] = await Promise.all([
        Api.listEvents(idsToFetch, { daysBefore: settings.historyDays }),
        refreshCalendarList(),
        colorsCache ? Promise.resolve(colorsCache) : Api.getColors().then(c => { colorsCache = c; return c; }),
        doneMode ? Api.listEvents([settings.doneCalendarId], { daysBefore: settings.historyDays }) : Promise.resolve(null),
      ]);
      eventsCache = events;
      doneEvents = done;
      lastFetchAt = Date.now();

      // Finish migration from the old model: fill any blank tab names from the
      // calendar list, then persist once so this stops running.
      let namesChanged = false;
      for (const t of settings.tabs) {
        if (!t.name) {
          const cal = calendarsById.get(t.calendarId);
          t.name = (cal && cal.summary) || t.calendarId;
          namesChanged = true;
        }
      }
      if (namesChanged) Store.patch({ tabs: settings.tabs });

      saveCache();
      showList(settings, { scroll });
    } catch (err) {
      handleError('Could not load events', err);
    } finally {
      document.body.classList.remove('refreshing');
    }
  }

  function showList(settings, { scroll }) {
    UI.showOnly('view-list');
    buildTabbar(settings.tabs, settings.defaultCalendarId);
    renderCurrentTab({ scroll });
  }

  function buildTabbar(tabs, defaultCalendarId) {
    const ids = tabs.map(t => t.calendarId);
    // Keep the current tab if still valid; otherwise fall back to the configured
    // default, then the first tab. (Cold start has currentTab === '', so a full
    // reload always lands on the default.)
    if (!ids.includes(currentTab)) {
      currentTab = ids.includes(defaultCalendarId) ? defaultCalendarId : ids[0];
    }
    els.tabbar.innerHTML = '';
    for (const t of tabs) {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'tab';
      btn.dataset.tab = t.calendarId;
      const dot = document.createElement('span');
      dot.className = 'tab-dot';
      const cal = calendarsById.get(t.calendarId);
      dot.style.background = cal ? cal.colorBackground : 'transparent';
      const label = document.createElement('span');
      label.className = 'tab-label';
      label.textContent = t.name || t.calendarId;
      const badge = document.createElement('span');
      badge.className = 'tab-badge hidden';
      btn.append(dot, label, badge);
      els.tabbar.appendChild(btn);
    }
    // A single-tab bar adds nothing; only show it once there's a choice.
    const visible = tabs.length >= 2;
    els.tabbar.classList.toggle('hidden', !visible);
    document.body.classList.toggle('has-tabbar', visible);
  }

  // Per-tab count of todos due today or overdue; red when any is overdue.
  function updateTabBadges() {
    const todayKey = UI.dayKey(new Date());
    const counts = new Map(); // calendarId → { due, overdue }
    for (const e of applyOverrides(eventsCache)) {
      const key = UI.dayKey(UI.eventStartDate(e));
      if (key > todayKey) continue;
      const c = counts.get(e._calendarId) || { due: 0, overdue: 0 };
      c.due++;
      if (key < todayKey) c.overdue++;
      counts.set(e._calendarId, c);
    }
    els.tabbar.querySelectorAll('.tab').forEach(t => {
      const c = counts.get(t.dataset.tab);
      const badge = t.querySelector('.tab-badge');
      badge.textContent = c ? String(c.due) : '';
      badge.classList.toggle('hidden', !c);
      badge.classList.toggle('overdue', !!c && c.overdue > 0);
      t.title = c ? `${c.overdue} overdue, ${c.due - c.overdue} today` : '';
    });
  }

  function applyOverrides(list) {
    const out = [];
    for (const e of list) {
      const key = eventKey(e);
      if (!overrides.has(key)) out.push(e);
      else if (overrides.get(key)) out.push(overrides.get(key));
    }
    return out;
  }

  // `scroll`: jump to today (first render, tab switch). Otherwise keep the
  // scroll position, so refreshes and actions don't lose your place.
  function renderCurrentTab({ scroll = false } = {}) {
    if (searchQuery !== null) return renderSearch({ scroll });
    const source = doneMode ? (doneEvents || []) : eventsCache.filter(e => e._calendarId === currentTab);
    const list = applyOverrides(source);
    const y = window.scrollY;
    UI.renderEventList(els.eventList, list, {
      mode: doneMode ? 'done' : 'todo',
      onComplete: doneMode ? handleRestore : handleComplete,
      onDelete: handleDelete,
      onMore: handleMore,
      colorFor,
    });
    els.emptyMsg.textContent = doneMode
      ? (doneEvents === null ? 'Loading…' : 'Nothing completed yet.')
      : 'No events. ✨';
    els.emptyMsg.classList.toggle('hidden', list.length > 0);
    els.tabbar.querySelectorAll('.tab').forEach(t => t.classList.toggle('active', !doneMode && t.dataset.tab === currentTab));
    updateTabBadges();
    els.doneBtn.classList.toggle('active', doneMode);
    els.appTitle.textContent = doneMode ? 'Done' : 'gtodo';
    els.addBtn.classList.toggle('hidden', doneMode);
    renderedDay = UI.dayKey(new Date());
    if (scroll) scrollToToday('auto');
    else window.scrollTo(0, y);
    observeTodayAnchor();
  }

  // ---- Search (tabs + Done, all history; Google's full-text search) ----

  function renderSearch({ scroll }) {
    const settings = Store.load();
    const names = new Map(settings.tabs.map(t => [t.calendarId, t.name]));
    const isDone = (e) => e._calendarId === settings.doneCalendarId;
    const y = window.scrollY;
    UI.renderEventList(els.eventList, searchResults || [], {
      mode: 'search',
      colorFor,
      isDone,
      labelFor: (e) => (isDone(e) ? 'Done' : names.get(e._calendarId) || ''),
    });
    const short = searchQuery.trim().length < 2;
    els.emptyMsg.textContent = short ? 'Type at least 2 letters.' : searchResults === null ? 'Searching…' : 'No matches.';
    els.emptyMsg.classList.toggle('hidden', !short && !!searchResults && searchResults.length > 0);
    els.addBtn.classList.add('hidden');
    els.tabbar.querySelectorAll('.tab').forEach(t => t.classList.remove('active'));
    updateTabBadges();
    if (scroll) scrollToToday('auto');
    else window.scrollTo(0, y);
    observeTodayAnchor();
  }

  function openSearch() {
    if (searchQuery !== null) return;
    searchQuery = '';
    searchResults = null;
    els.searchInput.value = '';
    document.body.classList.add('searching');
    renderCurrentTab({ scroll: true });
    els.searchInput.focus();
  }

  // Leaves search mode; the caller renders what comes next.
  function closeSearch() {
    if (searchQuery === null) return;
    searchQuery = null;
    searchResults = null;
    searchSeq++;
    clearTimeout(searchTimer);
    document.body.classList.remove('searching');
  }

  async function runSearch() {
    clearTimeout(searchTimer);
    const seq = ++searchSeq;
    const q = searchQuery.trim();
    if (q.length < 2) return;
    const settings = Store.load();
    const ids = [...new Set([...settings.tabs.map(t => t.calendarId), settings.doneCalendarId].filter(Boolean))];
    try {
      const results = await Api.listEvents(ids, { q });
      if (seq !== searchSeq) return;
      searchResults = results;
      renderCurrentTab({ scroll: true });
    } catch (err) {
      if (seq === searchSeq) handleError('Search failed', err);
    }
  }

  function removeFromCaches(event) {
    const key = eventKey(event);
    eventsCache = eventsCache.filter(e => eventKey(e) !== key);
    if (doneEvents) doneEvents = doneEvents.filter(e => eventKey(e) !== key);
  }

  function replaceInCache(event, updated) {
    const key = eventKey(event);
    eventsCache = eventsCache.map(e => (eventKey(e) === key ? updated : e));
  }

  // ---- Undoable writes ----

  // Hide (or replace) the event now, write after UNDO_MS; the toast's Undo
  // cancels. `write` returns the API result, passed to `onSuccess`.
  function schedule(event, { text, failText, replacement = null, write, onSuccess }) {
    const key = eventKey(event);
    if (pendingWrites.has(key)) return; // double trigger (swipe + tap)
    overrides.set(key, replacement);
    renderCurrentTab();
    const run = async () => {
      pendingWrites.delete(key);
      try {
        onSuccess(await write());
        saveCache();
      } catch (err) {
        handleError(failText, err);
      } finally {
        overrides.delete(key);
        if (listVisible()) renderCurrentTab();
      }
    };
    pendingWrites.set(key, { run, timer: setTimeout(run, UNDO_MS) });
    UI.toast(text, { onUndo: () => undo(key), duration: UNDO_MS - 500 });
  }

  function undo(key) {
    const p = pendingWrites.get(key);
    if (!p) return; // already written
    clearTimeout(p.timer);
    pendingWrites.delete(key);
    overrides.delete(key);
    renderCurrentTab();
  }

  // Page going to the background: write now, it may never come back.
  function flushPending() {
    for (const p of [...pendingWrites.values()]) {
      clearTimeout(p.timer);
      p.run();
    }
    UI.hideToast();
  }

  // Short check/fade feedback before the row leaves the list.
  function animateOut(rowEl, checked, then) {
    if (rowEl.classList.contains('fading')) return;
    if (checked) rowEl.querySelector('.event-check').classList.add('checked');
    rowEl.classList.add('fading');
    setTimeout(then, 180);
  }

  function handleComplete(event, rowEl) {
    const settings = Store.load();
    if (!settings.doneCalendarId) {
      showError('Pick a Done calendar in settings first.');
      return;
    }
    haptic();
    const from = event._calendarId;
    animateOut(rowEl, true, () => schedule(event, {
      text: `Done: ${titleOf(event)}`,
      failText: 'Complete failed',
      write: () => Api.relocateEvent(from, event, settings.doneCalendarId, { privateProps: { [FROM_PROP]: from }, finished: true }),
      onSuccess: () => {
        removeFromCaches(event);
        doneEvents = null; // reload the Done view next time it opens
      },
    }));
  }

  function handleDelete(event, rowEl) {
    haptic();
    animateOut(rowEl, false, () => schedule(event, {
      text: `Deleted: ${titleOf(event)}`,
      failText: 'Delete failed',
      write: () => Api.deleteEvent(event._calendarId, event.id),
      onSuccess: () => removeFromCaches(event),
    }));
  }

  function reschedule(event, day) {
    if (UI.dayKey(day) === UI.dayKey(UI.eventStartDate(event))) return;
    const times = UI.shiftedTimes(event, day);
    haptic();
    schedule(event, {
      text: `Moved to ${UI.dayLabel(day)}: ${titleOf(event)}`,
      failText: 'Reschedule failed',
      replacement: { ...event, ...times },
      write: () => Api.patchEvent(event._calendarId, event.id, times),
      onSuccess: (res) => replaceInCache(event, slim({ ...res, _calendarId: event._calendarId })),
    });
  }

  // ⋯ on a row: reschedule, move to another tab, edit the title.
  function handleMore(event) {
    const settings = Store.load();
    const today = UI.startOfDay(new Date());
    const current = UI.dayKey(UI.eventStartDate(event));
    // Next Monday, or a week from today when today is Monday.
    const toMonday = ((8 - today.getDay()) % 7) || 7;
    const days = [
      { label: 'Today', day: today },
      { label: 'Tomorrow', day: UI.addDays(today, 1) },
      { label: 'Next Monday', day: UI.addDays(today, toMonday) },
    ].filter(o => UI.dayKey(o.day) !== current);
    const otherTabs = settings.tabs.filter(t => t.calendarId !== event._calendarId);
    const actions = [
      { section: 'Reschedule' },
      ...days.map(o => ({ label: o.label, onClick: () => reschedule(event, o.day) })),
      { label: 'Pick a date…', date: true, onPick: (value) => reschedule(event, UI.parseDay(value)) },
    ];
    if (otherTabs.length) {
      actions.push({ section: 'Move to' }, ...otherTabs.map(t => ({
        label: t.name,
        onClick: () => sendToTab(event, t.calendarId, { verb: 'Moved', failText: 'Move failed' }),
      })));
    }
    actions.push({ section: 'More' }, { label: 'Edit title…', onClick: () => openEdit(event) });
    // A link todo's row opens the link, so the event itself is reached from here.
    if (UI.linkIn(event.summary) && event.htmlLink) {
      actions.push({ label: 'Open in Google Calendar', onClick: () => window.open(event.htmlLink, '_blank', 'noopener') });
    }
    UI.actionSheet(titleOf(event), actions);
  }

  // Done view: send the event back to the tab it was completed from (stamped
  // at complete time); ask when that's unknown.
  function handleRestore(event) {
    const settings = Store.load();
    const tabIds = settings.tabs.map(t => t.calendarId);
    const priv = (event.extendedProperties && event.extendedProperties.private) || {};
    const from = priv[FROM_PROP];
    if (tabIds.includes(from)) return restoreTo(event, from);
    if (tabIds.length === 1) return restoreTo(event, tabIds[0]);
    UI.actionSheet(`Restore "${titleOf(event)}" to…`,
      settings.tabs.map(t => ({ label: t.name, onClick: () => restoreTo(event, t.calendarId) })));
  }

  function restoreTo(event, calendarId) {
    sendToTab(event, calendarId, { verb: 'Restored', failText: 'Restore failed' });
  }

  // Move the event into a tab's calendar: between tabs, or back from Done.
  function sendToTab(event, calendarId, { verb, failText }) {
    const tab = Store.load().tabs.find(t => t.calendarId === calendarId);
    haptic();
    schedule(event, {
      text: `${verb} to ${tab ? tab.name : 'tab'}: ${titleOf(event)}`,
      failText,
      write: () => Api.relocateEvent(event._calendarId, event, calendarId),
      onSuccess: (res) => {
        removeFromCaches(event);
        eventsCache.push(slim({ ...res, _calendarId: calendarId }));
      },
    });
  }

  async function setDoneMode(on) {
    if (on === doneMode) return;
    doneMode = on;
    renderCurrentTab({ scroll: true });
    if (!on || doneEvents !== null) return;
    try {
      const settings = Store.load();
      doneEvents = await Api.listEvents([settings.doneCalendarId], { daysBefore: settings.historyDays });
      if (doneMode) renderCurrentTab({ scroll: true });
    } catch (err) {
      handleError('Could not load Done', err);
    }
  }

  // ---- Quick add ----

  function syncAddChips() {
    els.addForm.querySelectorAll('.chip[data-offset]').forEach(c => {
      c.classList.toggle('active', els.addDate.value === UI.dayKey(UI.addDays(new Date(), Number(c.dataset.offset))));
    });
  }

  function openAdd() {
    const settings = Store.load();
    const tab = settings.tabs.find(t => t.calendarId === currentTab);
    els.addTabName.textContent = tab ? tab.name : '';
    els.addTitle.value = '';
    els.addTime.value = '';
    els.addDate.value = UI.dayKey(new Date());
    syncAddChips();
    els.addDialog.showModal();
    els.addTitle.focus();
  }

  async function submitAdd() {
    const summary = els.addTitle.value.trim();
    if (!summary || !els.addDate.value) return;
    const calendarId = currentTab;
    const body = { summary, ...UI.newEventTimes(els.addDate.value, els.addTime.value) };
    els.addDialog.close();
    try {
      const created = await Api.insertEvent(calendarId, body);
      eventsCache.push(slim({ ...created, _calendarId: calendarId }));
      saveCache();
      if (listVisible()) renderCurrentTab();
      UI.toast(`Added: ${summary}`);
    } catch (err) {
      handleError(`Could not add "${summary}"`, err);
    }
  }

  // ---- Edit title ----

  let editing = null; // the event the edit dialog renames

  function openEdit(event) {
    editing = event;
    els.editTitle.value = event.summary || '';
    els.editDialog.showModal();
    els.editTitle.focus();
    els.editTitle.select();
  }

  function submitEdit() {
    const event = editing;
    const summary = els.editTitle.value.trim();
    editing = null;
    els.editDialog.close();
    if (!event || !summary || summary === event.summary) return;
    const updated = { ...event, summary };
    haptic();
    schedule(event, {
      text: `Renamed: ${titleOf(updated)}`,
      failText: 'Rename failed',
      replacement: updated,
      write: () => Api.patchEvent(event._calendarId, event.id, { summary }),
      onSuccess: (res) => replaceInCache(event, slim({ ...res, _calendarId: event._calendarId })),
    });
  }

  // ---- Calendars + settings ----

  async function refreshCalendarList() {
    calendarsCache = await Api.listCalendars();
    calendarsById = new Map(calendarsCache.map(c => [c.id, c]));
    return calendarsCache;
  }

  async function showPickCals() {
    const settings = Store.load();
    const cals = await refreshCalendarList();
    UI.renderTabsEditor(els.pickcalsTabs, cals, settings.tabs, settings.defaultCalendarId, els.pickcalsAddTab);
    UI.renderCalendarSelect(els.doneCalSelect, cals, settings.doneCalendarId);
    UI.showOnly('view-pickcals');
  }

  // Validate + normalize the tabs editor result. Returns null (after showing an
  // error) when invalid, else { tabs, defaultCalendarId }.
  function collectTabs(container, doneCalendarId) {
    // alert() (not a toast) so the message can't be missed behind the drawer.
    const { tabs, defaultCalendarId } = UI.readTabsEditor(container);
    if (!tabs.length || tabs.length > Store.MAX_TABS) {
      alert(`Pick 1–${Store.MAX_TABS} calendars.`);
      return null;
    }
    if (tabs.some(t => !t.calendarId)) {
      alert('Every tab needs a calendar.');
      return null;
    }
    const ids = tabs.map(t => t.calendarId);
    if (new Set(ids).size !== ids.length) {
      alert('Each calendar can only be used once.');
      return null;
    }
    if (!doneCalendarId) {
      alert('Pick a Done calendar.');
      return null;
    }
    const named = tabs.map(t => ({
      calendarId: t.calendarId,
      name: t.name || (calendarsById.get(t.calendarId)?.summary) || t.calendarId,
    }));
    return { tabs: named, defaultCalendarId: ids.includes(defaultCalendarId) ? defaultCalendarId : ids[0] };
  }

  async function openSettings() {
    const settings = Store.load();
    els.settingsClientId.value = settings.clientId;
    els.settingsHistory.value = settings.historyDays ? String(settings.historyDays) : '';
    if (Auth.isSignedIn()) {
      const email = Auth.getEmail();
      els.accountInfo.textContent = email ? `Signed in as ${email}` : 'Signed in.';
    } else {
      els.accountInfo.textContent = 'Not signed in.';
    }
    els.signoutBtn.classList.toggle('hidden', !Auth.isSignedIn());

    if (Auth.isSignedIn()) {
      try {
        const cals = await refreshCalendarList();
        UI.renderTabsEditor(els.settingsTabs, cals, settings.tabs, settings.defaultCalendarId, els.settingsAddTab);
        UI.renderCalendarSelect(els.settingsDoneSelect, cals, settings.doneCalendarId);
      } catch (err) {
        handleError('Could not list calendars', err);
      }
    }
    els.settingsDrawer.classList.remove('hidden');
  }

  function closeSettings() {
    els.settingsDrawer.classList.add('hidden');
  }

  // ---- Event wiring ----

  els.clientIdSave.addEventListener('click', () => {
    const id = els.clientIdInput.value.trim();
    if (!id) return;
    Store.patch({ clientId: id });
    boot();
  });

  els.signinBtn.addEventListener('click', async () => {
    try {
      await Auth.signIn();
      // After first sign-in, force calendar pick if not yet set.
      const settings = Store.load();
      if (!settings.tabs.length || !settings.doneCalendarId) {
        await showPickCals();
      } else {
        await loadAndRender({ scroll: true });
      }
    } catch (err) {
      showError('Sign-in failed: ' + err.message);
    }
  });

  els.pickcalsSave.addEventListener('click', async () => {
    const doneCalendarId = els.doneCalSelect.value;
    const result = collectTabs(els.pickcalsTabs, doneCalendarId);
    if (!result) return;
    Store.patch({ tabs: result.tabs, defaultCalendarId: result.defaultCalendarId, doneCalendarId });
    await loadAndRender({ scroll: true });
  });

  els.refreshBtn.addEventListener('click', () => loadAndRender());
  els.todayBtn.addEventListener('click', () => scrollToToday('smooth'));
  els.todayChip.addEventListener('click', () => scrollToToday('smooth'));
  els.doneBtn.addEventListener('click', () => setDoneMode(!doneMode));
  els.searchBtn.addEventListener('click', openSearch);
  els.searchClose.addEventListener('click', () => {
    closeSearch();
    renderCurrentTab({ scroll: true });
  });
  // Typing: keep the last results until new ones arrive.
  els.searchInput.addEventListener('input', () => {
    searchQuery = els.searchInput.value;
    clearTimeout(searchTimer);
    if (searchQuery.trim().length < 2) {
      searchSeq++;
      searchResults = null;
      renderCurrentTab();
      return;
    }
    searchTimer = setTimeout(runSearch, 300);
  });
  els.searchBar.addEventListener('submit', (e) => {
    e.preventDefault();
    els.searchInput.blur(); // hides the keyboard
    runSearch();
  });
  els.searchInput.addEventListener('keydown', (e) => {
    if (e.key !== 'Escape') return;
    closeSearch();
    renderCurrentTab({ scroll: true });
  });
  els.settingsBtn.addEventListener('click', () => openSettings());
  els.settingsClose.addEventListener('click', closeSettings);
  els.settingsDrawer.addEventListener('click', (e) => {
    if (e.target === els.settingsDrawer) closeSettings();
  });

  els.settingsSave.addEventListener('click', async () => {
    const doneCalendarId = els.settingsDoneSelect.value;
    const result = collectTabs(els.settingsTabs, doneCalendarId);
    if (!result) return;
    const historyDays = els.settingsHistory.value ? Number(els.settingsHistory.value) : null;
    const prev = Store.load();
    if (doneCalendarId !== prev.doneCalendarId || historyDays !== prev.historyDays) doneEvents = null;
    Store.patch({ tabs: result.tabs, defaultCalendarId: result.defaultCalendarId, doneCalendarId, historyDays });
    closeSettings();
    await loadAndRender({ scroll: true });
  });

  els.tabbar.addEventListener('click', (e) => {
    const btn = e.target.closest('.tab');
    if (!btn) return;
    const next = btn.dataset.tab;
    if (next === currentTab && !doneMode && searchQuery === null) return;
    closeSearch();
    currentTab = next;
    doneMode = false;
    renderCurrentTab({ scroll: true });
  });

  els.addBtn.addEventListener('click', openAdd);
  els.addCancel.addEventListener('click', () => els.addDialog.close());
  els.addDialog.addEventListener('click', (e) => { if (e.target === els.addDialog) els.addDialog.close(); });
  els.addForm.addEventListener('submit', (e) => {
    e.preventDefault();
    submitAdd();
  });
  els.addDate.addEventListener('change', syncAddChips);
  els.editCancel.addEventListener('click', () => els.editDialog.close());
  els.editDialog.addEventListener('click', (e) => { if (e.target === els.editDialog) els.editDialog.close(); });
  els.editForm.addEventListener('submit', (e) => {
    e.preventDefault();
    submitEdit();
  });
  els.addForm.querySelectorAll('.chip[data-offset]').forEach(chip => {
    chip.addEventListener('click', () => {
      els.addDate.value = UI.dayKey(UI.addDays(new Date(), Number(chip.dataset.offset)));
      syncAddChips();
    });
  });

  els.settingsClientIdSave.addEventListener('click', () => {
    const id = els.settingsClientId.value.trim();
    if (!id) return;
    Store.patch({ clientId: id });
    alert('Client ID updated. Reload the app.');
    location.reload();
  });

  els.signoutBtn.addEventListener('click', () => {
    Auth.signOut();
    localStorage.removeItem(CACHE_KEY);
    closeSettings();
    boot();
  });

  UI.enablePullToRefresh(
    els.ptr,
    () => listVisible() && els.settingsDrawer.classList.contains('hidden') && !document.querySelector('dialog[open]'),
    () => loadAndRender(),
  );

  // Coming back to the app: refetch stale data; re-label the days after midnight.
  // Leaving: run pending writes now (the page may be killed in the background).
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'hidden') {
      flushPending();
      return;
    }
    if (!listVisible()) return;
    const dayChanged = UI.dayKey(new Date()) !== renderedDay;
    if (Date.now() - lastFetchAt > STALE_MS) loadAndRender({ scroll: dayChanged });
    else if (dayChanged) renderCurrentTab({ scroll: true });
  });

  window.addEventListener('resize', syncAppbarHeight);
  syncAppbarHeight();

  // ---- Boot ----

  async function boot() {
    els.tabbar.classList.add('hidden');
    document.body.classList.remove('has-tabbar');
    const settings = Store.load();
    if (!settings.clientId) {
      UI.showOnly('view-onboarding');
      return;
    }
    const ready = settings.tabs.length > 0 && !!settings.doneCalendarId;

    // Show the last list at once (also offline); fresh data replaces it below.
    const cached = ready ? loadCache() : null;
    if (cached) {
      eventsCache = cached.events;
      calendarsCache = cached.calendars || [];
      calendarsById = new Map(calendarsCache.map(c => [c.id, c]));
      colorsCache = cached.colors || null;
      showList(settings, { scroll: true });
    }

    // Reads localStorage only, so it works before GIS has loaded (or offline).
    const hasToken = Auth.loadCachedToken();
    await Auth.whenReady();
    Auth.init(settings.clientId);

    // 1) Reuse a still-valid cached access token (no network).
    // 2) Else try silent refresh (no UI if user has prior consent + active Google session).
    // 3) Else show the sign-in button.
    if (!hasToken) {
      try {
        await Auth.silentRefresh();
      } catch {
        requireSignIn();
        return;
      }
    }

    if (!ready) {
      await showPickCals();
      return;
    }
    await loadAndRender({ scroll: !cached });
  }

  boot();
})();
