// Rendering helpers. Exposes `UI` globally.
(function () {
  const DAY_MS = 24 * 60 * 60 * 1000;
  const SWIPE_FRACTION = 0.5; // of the row width, same as Android

  function pad(n) { return String(n).padStart(2, '0'); }

  function startOfDay(d) {
    const x = new Date(d);
    x.setHours(0, 0, 0, 0);
    return x;
  }

  function addDays(d, n) {
    const x = startOfDay(d);
    x.setDate(x.getDate() + n);
    return x;
  }

  // Local calendar date as 'YYYY-MM-DD' (sorts as a string).
  function dayKey(d) {
    const x = new Date(d);
    return `${x.getFullYear()}-${pad(x.getMonth() + 1)}-${pad(x.getDate())}`;
  }

  // 'YYYY-MM-DD' → local midnight. (`new Date('YYYY-MM-DD')` would be UTC midnight.)
  function parseDay(s) {
    const [y, m, d] = s.split('-').map(Number);
    return new Date(y, m - 1, d);
  }

  function dayLabel(d) {
    const today = startOfDay(new Date());
    const that = startOfDay(d);
    const diffDays = Math.round((that - today) / DAY_MS);
    if (diffDays === 0)  return 'Today';
    if (diffDays === 1)  return 'Tomorrow';
    if (diffDays === -1) return 'Yesterday';
    if (diffDays > 1 && diffDays < 7) return that.toLocaleDateString('hu-HU', { weekday: 'long' });
    // Hungarian date format with year: "2026. máj. 22."
    return that.toLocaleDateString('hu-HU', { year: 'numeric', month: 'short', day: 'numeric' });
  }

  function eventIsAllDay(e) {
    return !!e.start.date && !e.start.dateTime;
  }

  function eventStartDate(e) {
    return eventIsAllDay(e) ? parseDay(e.start.date) : new Date(e.start.dateTime);
  }

  function timeLabel(e) {
    if (eventIsAllDay(e)) return '——';
    const d = eventStartDate(e);
    return d.toLocaleTimeString('hu-HU', { hour: '2-digit', minute: '2-digit', hour12: false });
  }

  function withTimeZone(dateTime) {
    return { dateTime, timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone };
  }

  // start/end that put event `e` on `day`: timed events keep their time of
  // day and duration, all-day events stay all-day with the same span.
  function shiftedTimes(e, day) {
    const target = startOfDay(day);
    if (eventIsAllDay(e)) {
      const span = Math.max(1, Math.round((parseDay(e.end.date) - parseDay(e.start.date)) / DAY_MS));
      return { start: { date: dayKey(target) }, end: { date: dayKey(addDays(target, span)) } };
    }
    const s = new Date(e.start.dateTime);
    const duration = new Date(e.end.dateTime) - s;
    const ns = new Date(target);
    ns.setHours(s.getHours(), s.getMinutes(), s.getSeconds(), 0);
    return {
      start: withTimeZone(ns.toISOString()),
      end: withTimeZone(new Date(ns.getTime() + duration).toISOString()),
    };
  }

  // start/end for a new todo: all-day when `time` ('HH:MM') is empty, else 30 min.
  function newEventTimes(date, time) {
    if (!time) return { start: { date }, end: { date: dayKey(addDays(parseDay(date), 1)) } };
    const [h, m] = time.split(':').map(Number);
    const s = parseDay(date);
    s.setHours(h, m, 0, 0);
    return {
      start: withTimeZone(s.toISOString()),
      end: withTimeZone(new Date(s.getTime() + 30 * 60 * 1000).toISOString()),
    };
  }

  // ---- Link todos: a URL in the title shows short and opens on tap ----

  const URL_RE = /https?:\/\/[^\s<>"]+/i;

  // First URL in `text` as { url, start, end }, or null. Trailing punctuation
  // ("see https://x.com/a.") is not part of it.
  function linkIn(text) {
    const m = URL_RE.exec(text || '');
    if (!m) return null;
    const url = m[0].replace(/[.,;:!?)\]]+$/, '');
    return { url, start: m.index, end: m.index + url.length };
  }

  // "https://www.instagram.com/p/DZIASmFEyex/?img_index=5" → "instagram.com/p/DZIASmFEyex"
  function shortLink(url) {
    try {
      const u = new URL(url);
      const s = u.hostname.replace(/^www\./, '') + u.pathname.replace(/\/+$/, '');
      return s.length > 40 ? s.slice(0, 39) + '…' : s;
    } catch {
      return url;
    }
  }

  // Title for rows and toasts, with the URL (if any) in its short form.
  function displayTitle(e) {
    const title = e.summary || '(no title)';
    const link = linkIn(title);
    return link ? title.slice(0, link.start) + shortLink(link.url) + title.slice(link.end) : title;
  }

  // Group events into ordered { dayKey, label, items[] }; within a day all-day
  // events come first, then by start time (same as Android).
  function groupByDay(events) {
    const groups = new Map();
    for (const e of events) {
      const d = eventStartDate(e);
      const key = dayKey(d);
      if (!groups.has(key)) {
        groups.set(key, { dayKey: key, label: dayLabel(d), items: [] });
      }
      groups.get(key).items.push(e);
    }
    const sorted = Array.from(groups.values()).sort((a, b) => (a.dayKey < b.dayKey ? -1 : a.dayKey > b.dayKey ? 1 : 0));
    for (const g of sorted) {
      g.items.sort((a, b) =>
        (eventIsAllDay(b) - eventIsAllDay(a)) || (eventStartDate(a) - eventStartDate(b)));
    }
    return sorted;
  }

  // Horizontal swipe on a row: right → onRight, left → onLeft, once the drag
  // passes SWIPE_FRACTION of the width. Touch/pen only; vertical drags scroll.
  function attachSwipe(row, content, onRight, onLeft) {
    let tracking = false, swiping = false, pointerId = null;
    let startX = 0, startY = 0, dx = 0;

    function reset() {
      tracking = swiping = false;
      row.classList.remove('swiping', 'swipe-armed');
      delete row.dataset.swipe;
    }

    row.addEventListener('pointerdown', (ev) => {
      if (ev.pointerType === 'mouse' || row.classList.contains('fading')) return;
      tracking = true;
      swiping = false;
      pointerId = ev.pointerId;
      startX = ev.clientX;
      startY = ev.clientY;
      dx = 0;
    });

    row.addEventListener('pointermove', (ev) => {
      if (!tracking || ev.pointerId !== pointerId) return;
      const mx = ev.clientX - startX;
      const my = ev.clientY - startY;
      if (!swiping) {
        if (Math.abs(my) > 10 && Math.abs(my) >= Math.abs(mx)) { tracking = false; return; }
        if (Math.abs(mx) < 10) return;
        swiping = true;
        row.setPointerCapture(pointerId);
        row.classList.add('swiping');
      }
      dx = mx;
      content.style.transform = `translateX(${dx}px)`;
      row.dataset.swipe = dx > 0 ? 'right' : 'left';
      row.classList.toggle('swipe-armed', Math.abs(dx) >= row.offsetWidth * SWIPE_FRACTION);
    });

    function finish(ev) {
      if (!tracking || ev.pointerId !== pointerId) return;
      if (!swiping) { tracking = false; return; }
      const armed = ev.type === 'pointerup' && Math.abs(dx) >= row.offsetWidth * SWIPE_FRACTION;
      const right = dx > 0;
      // The tap that ends a drag must not open the event.
      row.dataset.swiped = '1';
      setTimeout(() => { delete row.dataset.swiped; }, 350);
      if (armed) {
        content.style.transform = `translateX(${right ? '' : '-'}110%)`;
        tracking = swiping = false;
        row.classList.remove('swiping');
        setTimeout(() => (right ? onRight() : onLeft()), 150);
        // Normally the list re-renders without this row. If the action was
        // cancelled (sheet dismissed, error), slide the row back.
        setTimeout(() => {
          if (!row.isConnected) return;
          content.style.transform = '';
          reset();
        }, 700);
      } else {
        content.style.transform = '';
        reset();
      }
    }
    row.addEventListener('pointerup', finish);
    row.addEventListener('pointercancel', finish);
  }

  // mode 'todo': check = complete, ⋯ = actions (reschedule, move, edit). mode
  // 'done': the check is filled and tapping it restores. Swipe right does the
  // check's action, swipe left deletes. mode 'search': read-only rows from any
  // calendar, tagged with `labelFor(e)`, filled check when `isDone(e)`.
  function renderEventList(container, events, handlers) {
    container.innerHTML = '';
    const done = handlers.mode === 'done';
    const search = handlers.mode === 'search';
    const todayKey = dayKey(new Date());
    let firstFutureMarked = false;
    const colorFor = handlers.colorFor || (() => 'transparent');
    const groups = groupByDay(events);
    for (const g of groups) {
      const header = document.createElement('div');
      header.className = 'day-header';
      header.textContent = g.label;
      if (g.dayKey === todayKey) {
        header.dataset.today = '';
      } else if (!firstFutureMarked && g.dayKey > todayKey) {
        // Marks the first future day so we can anchor scroll there when there's no event today.
        header.dataset.future = '';
        firstFutureMarked = true;
      }
      if (g.dayKey < todayKey) header.classList.add('past');
      container.appendChild(header);

      for (const e of g.items) {
        const row = document.createElement('div');
        row.className = 'event-row';
        if (g.dayKey < todayKey) row.classList.add('past');
        row.dataset.eventId = e.id;

        // Revealed behind the row while swiping.
        const bg = document.createElement('div');
        bg.className = 'swipe-bg';
        bg.innerHTML = `<span class="swipe-icon swipe-icon-right">${done ? '↺' : '✓'}</span><span class="swipe-icon swipe-icon-left">🗑</span>`;
        row.appendChild(bg);

        const content = document.createElement('div');
        content.className = 'event-content';
        row.appendChild(content);

        // Whole left zone (circle + time, everything left of the color bar) is
        // one big tap target — the 20px circle alone is too small.
        const completeBtn = document.createElement(search ? 'span' : 'button');
        completeBtn.className = 'event-complete';
        if (!search) {
          completeBtn.title = done ? 'Restore' : 'Complete (move to Done)';
          completeBtn.setAttribute('aria-label', done ? 'Restore' : 'Complete');
          completeBtn.addEventListener('click', (ev) => {
            ev.stopPropagation();
            handlers.onComplete(e, row);
          });
        }

        const check = document.createElement('span');
        check.className = 'event-check' + (done || (search && handlers.isDone(e)) ? ' checked' : '');
        completeBtn.appendChild(check);

        const time = document.createElement('span');
        time.className = 'event-time';
        time.textContent = timeLabel(e);
        completeBtn.appendChild(time);

        content.appendChild(completeBtn);

        const accent = document.createElement('span');
        accent.className = 'event-color';
        accent.style.background = colorFor(e);
        content.appendChild(accent);

        const title = document.createElement('span');
        title.className = 'event-title';
        const link = linkIn(e.summary);
        if (link) {
          const a = document.createElement('span');
          a.className = 'event-link';
          a.textContent = shortLink(link.url);
          title.append(e.summary.slice(0, link.start), a, e.summary.slice(link.end));
        } else {
          title.textContent = e.summary || '(no title)';
        }
        if (search) {
          const tag = document.createElement('span');
          tag.className = 'event-tag';
          tag.textContent = handlers.labelFor(e);
          title.appendChild(tag);
        }
        content.appendChild(title);

        const actions = document.createElement('span');
        actions.className = 'event-actions';
        if (!done && !search && handlers.onMore) {
          const more = document.createElement('button');
          more.className = 'event-more';
          more.innerHTML = '<svg viewBox="0 0 24 24" width="18" height="18" fill="currentColor" aria-hidden="true"><circle cx="5" cy="12" r="2"/><circle cx="12" cy="12" r="2"/><circle cx="19" cy="12" r="2"/></svg>';
          more.title = 'Reschedule, move, edit';
          more.setAttribute('aria-label', 'More actions');
          more.addEventListener('click', (ev) => {
            ev.stopPropagation();
            handlers.onMore(e, row);
          });
          actions.appendChild(more);
        }
        if (!search) {
          const del = document.createElement('button');
          del.className = 'event-delete';
          del.textContent = '×';
          del.title = 'Delete';
          del.setAttribute('aria-label', 'Delete');
          del.addEventListener('click', (ev) => {
            ev.stopPropagation();
            handlers.onDelete(e, row);
          });
          actions.appendChild(del);
        }
        content.appendChild(actions);

        if (!search) attachSwipe(row, content, () => handlers.onComplete(e, row), () => handlers.onDelete(e, row));

        // Tap on the row body opens the link of a link todo, else the event in
        // Calendar. Skip if the user is selecting text — copying shouldn't navigate.
        row.addEventListener('click', () => {
          if (row.dataset.swiped) return;
          if (window.getSelection && window.getSelection().toString().length > 0) return;
          const target = link ? link.url : e.htmlLink;
          if (target) window.open(target, '_blank', 'noopener');
        });

        container.appendChild(row);
      }
    }
  }

  // ---- Tabs editor ----
  // Renders one editable row per tab (default radio, calendar select, name,
  // ▲▼ reorder, × remove) into `container`, plus wires the external `addBtn`.
  // Read the result back with `readTabsEditor`.

  function makeTabRow(container, tab) {
    const calendars = container._calendars || [];
    const row = document.createElement('div');
    row.className = 'tab-edit-row';

    const radio = document.createElement('input');
    radio.type = 'radio';
    radio.className = 'tab-default';
    radio.name = container._radioName;
    radio.title = 'Default tab';
    if (tab && tab.isDefault) radio.checked = true;
    row.appendChild(radio);

    const select = document.createElement('select');
    select.className = 'tab-cal';
    renderCalendarSelect(select, calendars, tab ? tab.calendarId : '');
    row.appendChild(select);

    const name = document.createElement('input');
    name.type = 'text';
    name.className = 'tab-name';
    name.placeholder = 'Tab name';
    name.value = tab ? (tab.name || '') : '';
    row.appendChild(name);

    for (const [cls, label, title] of [
      ['tab-up', '▲', 'Move up'],
      ['tab-down', '▼', 'Move down'],
      ['tab-remove', '×', 'Remove'],
    ]) {
      const b = document.createElement('button');
      b.type = 'button';
      b.className = cls + ' icon-btn';
      b.textContent = label;
      b.title = title;
      row.appendChild(b);
    }
    return row;
  }

  function updateTabControls(container) {
    const rows = Array.from(container.querySelectorAll('.tab-edit-row'));
    rows.forEach((row, i) => {
      row.querySelector('.tab-up').disabled = i === 0;
      row.querySelector('.tab-down').disabled = i === rows.length - 1;
      row.querySelector('.tab-remove').disabled = rows.length === 1;
    });
    if (container._addBtn) container._addBtn.disabled = rows.length >= Store.MAX_TABS;
    // Keep exactly one default selected.
    const radios = container.querySelectorAll('.tab-default');
    if (radios.length && ![...radios].some(r => r.checked)) radios[0].checked = true;
  }

  function renderTabsEditor(container, calendars, tabs, defaultCalendarId, addBtn) {
    container.innerHTML = '';
    container._calendars = calendars;
    container._radioName = container.id + '-default';
    container._addBtn = addBtn;

    const list = (tabs && tabs.length) ? tabs : [{ calendarId: '', name: '' }];
    for (const t of list) {
      container.appendChild(makeTabRow(container, {
        ...t,
        isDefault: !!t.calendarId && t.calendarId === defaultCalendarId,
      }));
    }

    if (!container.dataset.wired) {
      container.dataset.wired = '1';
      container.addEventListener('click', (e) => {
        const row = e.target.closest('.tab-edit-row');
        if (!row || !container.contains(row)) return;
        if (e.target.closest('.tab-remove')) {
          const wasDefault = row.querySelector('.tab-default').checked;
          row.remove();
          if (wasDefault) {
            const first = container.querySelector('.tab-default');
            if (first) first.checked = true;
          }
          updateTabControls(container);
        } else if (e.target.closest('.tab-up')) {
          const prev = row.previousElementSibling;
          if (prev) container.insertBefore(row, prev);
          updateTabControls(container);
        } else if (e.target.closest('.tab-down')) {
          const next = row.nextElementSibling;
          if (next) container.insertBefore(next, row);
          updateTabControls(container);
        }
      });
      container.addEventListener('change', (e) => {
        if (!e.target.classList.contains('tab-cal')) return;
        const row = e.target.closest('.tab-edit-row');
        const nameInput = row.querySelector('.tab-name');
        if (!nameInput.value.trim()) {
          const cal = (container._calendars || []).find(c => c.id === e.target.value);
          if (cal) nameInput.value = cal.summary;
        }
      });
    }

    if (addBtn && !addBtn.dataset.wired) {
      addBtn.dataset.wired = '1';
      addBtn.addEventListener('click', () => {
        if (container.querySelectorAll('.tab-edit-row').length >= Store.MAX_TABS) return;
        container.appendChild(makeTabRow(container, null));
        updateTabControls(container);
      });
    }

    updateTabControls(container);
  }

  function readTabsEditor(container) {
    let defaultCalendarId = '';
    const tabs = Array.from(container.querySelectorAll('.tab-edit-row')).map((row) => {
      const calendarId = row.querySelector('.tab-cal').value;
      const name = row.querySelector('.tab-name').value.trim();
      if (row.querySelector('.tab-default').checked) defaultCalendarId = calendarId;
      return { calendarId, name };
    });
    return { tabs, defaultCalendarId };
  }

  function renderCalendarSelect(select, calendars, selectedId) {
    select.innerHTML = '';
    const blank = document.createElement('option');
    blank.value = '';
    blank.textContent = '— select —';
    select.appendChild(blank);
    for (const cal of calendars) {
      const opt = document.createElement('option');
      opt.value = cal.id;
      opt.textContent = cal.summary + (cal.primary ? ' (primary)' : '');
      if (cal.id === selectedId) opt.selected = true;
      select.appendChild(opt);
    }
  }

  function showOnly(viewId) {
    document.querySelectorAll('.view').forEach(v => v.classList.toggle('hidden', v.id !== viewId));
  }

  // ---- Toast (one at a time; the newest replaces the previous) ----

  let toastTimer = null;

  function hideToast() {
    clearTimeout(toastTimer);
    document.getElementById('toast').classList.add('hidden');
    document.body.classList.remove('toast-open');
  }

  function toast(text, { onUndo = null, error = false, duration = 4000 } = {}) {
    const el = document.getElementById('toast');
    el.querySelector('.toast-text').textContent = text;
    const undo = el.querySelector('.toast-undo');
    undo.classList.toggle('hidden', !onUndo);
    undo.onclick = onUndo ? () => { hideToast(); onUndo(); } : null;
    el.classList.toggle('error', error);
    el.classList.remove('hidden');
    document.body.classList.add('toast-open');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(hideToast, error ? 6000 : duration);
  }

  // ---- Action sheet (bottom sheet with a list of choices) ----
  // actions: { label, onClick } | { label, date: true, onPick('YYYY-MM-DD') }
  //          | { section: 'Heading' } (a small label above the next buttons)

  function actionSheet(title, actions) {
    const dlg = document.getElementById('sheet');
    dlg.querySelector('.sheet-title').textContent = title;
    const list = dlg.querySelector('.sheet-actions');
    list.innerHTML = '';
    for (const a of actions) {
      if (a.section) {
        const h = document.createElement('div');
        h.className = 'sheet-section';
        h.textContent = a.section;
        list.appendChild(h);
        continue;
      }
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'sheet-btn';
      btn.textContent = a.label;
      if (a.date) {
        // Native date picker, opened from the button (needs the click's user activation).
        const input = document.createElement('input');
        input.type = 'date';
        input.className = 'sheet-date';
        input.tabIndex = -1;
        input.addEventListener('change', () => {
          if (!input.value) return;
          dlg.close();
          a.onPick(input.value);
        });
        btn.addEventListener('click', () => {
          try { input.showPicker(); } catch { input.focus(); }
        });
        list.appendChild(input);
      } else {
        btn.addEventListener('click', () => {
          dlg.close();
          a.onClick();
        });
      }
      list.appendChild(btn);
    }
    if (!dlg.dataset.wired) {
      dlg.dataset.wired = '1';
      dlg.querySelector('.sheet-cancel').addEventListener('click', () => dlg.close());
      // Tap on the backdrop closes.
      dlg.addEventListener('click', (e) => { if (e.target === dlg) dlg.close(); });
    }
    dlg.showModal();
  }

  // ---- Pull-to-refresh (only from the very top of the page, like Android) ----

  function enablePullToRefresh(indicator, canStart, onRefresh) {
    const THRESHOLD = 70;
    let startX = 0, startY = null, pulled = 0;

    function reset() {
      startY = null;
      pulled = 0;
      indicator.classList.add('hidden');
      indicator.classList.remove('armed');
      indicator.style.transform = '';
    }

    window.addEventListener('touchstart', (e) => {
      if (window.scrollY > 0 || e.touches.length !== 1 || !canStart()) return;
      startX = e.touches[0].clientX;
      startY = e.touches[0].clientY;
      pulled = 0;
    }, { passive: true });

    window.addEventListener('touchmove', (e) => {
      if (startY === null) return;
      const dx = e.touches[0].clientX - startX;
      pulled = e.touches[0].clientY - startY;
      if (pulled <= 0 || window.scrollY > 0 || Math.abs(dx) > pulled) { reset(); return; }
      indicator.classList.remove('hidden');
      indicator.classList.toggle('armed', pulled >= THRESHOLD);
      indicator.style.transform = `translateX(-50%) translateY(${Math.min(pulled, THRESHOLD * 1.5) * 0.6}px)`;
    }, { passive: true });

    window.addEventListener('touchend', () => {
      const go = startY !== null && pulled >= THRESHOLD;
      reset();
      if (go) onRefresh();
    }, { passive: true });
    window.addEventListener('touchcancel', reset, { passive: true });
  }

  window.UI = {
    renderEventList,
    renderTabsEditor,
    readTabsEditor,
    renderCalendarSelect,
    showOnly,
    toast,
    hideToast,
    actionSheet,
    enablePullToRefresh,
    displayTitle,
    linkIn,
    // date helpers
    startOfDay,
    addDays,
    dayKey,
    parseDay,
    dayLabel,
    eventStartDate,
    shiftedTimes,
    newEventTimes,
  };
})();