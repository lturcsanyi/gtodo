// Rendering helpers. Exposes `UI` globally.
(function () {
  function startOfDay(d) {
    const x = new Date(d);
    x.setHours(0, 0, 0, 0);
    return x;
  }

  function dayKey(d) {
    return startOfDay(d).toISOString().slice(0, 10);
  }

  function dayLabel(d) {
    const today = startOfDay(new Date());
    const that = startOfDay(d);
    const diffDays = Math.round((that - today) / (24 * 60 * 60 * 1000));
    if (diffDays === 0)  return 'Today';
    if (diffDays === 1)  return 'Tomorrow';
    if (diffDays === -1) return 'Yesterday';
    if (diffDays > 1 && diffDays < 7) return that.toLocaleDateString('hu-HU', { weekday: 'long' });
    // Hungarian date format with year: "2026. máj. 22."
    return that.toLocaleDateString('hu-HU', { year: 'numeric', month: 'short', day: 'numeric' });
  }

  function eventStartDate(e) {
    return new Date(e.start.dateTime || e.start.date);
  }

  function eventIsAllDay(e) {
    return !!e.start.date && !e.start.dateTime;
  }

  function timeLabel(e) {
    if (eventIsAllDay(e)) return '——';
    const d = eventStartDate(e);
    return d.toLocaleTimeString('hu-HU', { hour: '2-digit', minute: '2-digit', hour12: false });
  }

  // Group events into ordered { dayKey, label, items[] }.
  function groupByDay(events) {
    const groups = new Map();
    for (const e of events) {
      const d = eventStartDate(e);
      const key = dayKey(d);
      if (!groups.has(key)) {
        groups.set(key, { dayKey: key, label: dayLabel(d), date: startOfDay(d), items: [] });
      }
      groups.get(key).items.push(e);
    }
    return Array.from(groups.values()).sort((a, b) => a.date - b.date);
  }

  function renderEventList(container, events, handlers) {
    container.innerHTML = '';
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

        // Whole left zone (circle + time, everything left of the color bar) is
        // one big tap target for "complete" — the 20px circle alone is too small.
        const completeBtn = document.createElement('button');
        completeBtn.className = 'event-complete';
        completeBtn.title = 'Complete (move to Done)';
        completeBtn.setAttribute('aria-label', 'Complete');
        completeBtn.addEventListener('click', (ev) => {
          ev.stopPropagation();
          handlers.onComplete(e, row);
        });

        const check = document.createElement('span');
        check.className = 'event-check';
        completeBtn.appendChild(check);

        const time = document.createElement('span');
        time.className = 'event-time';
        time.textContent = timeLabel(e);
        completeBtn.appendChild(time);

        row.appendChild(completeBtn);

        const accent = document.createElement('span');
        accent.className = 'event-color';
        accent.style.background = colorFor(e);
        row.appendChild(accent);

        const title = document.createElement('span');
        title.className = 'event-title';
        title.textContent = e.summary || '(no title)';
        row.appendChild(title);

        const del = document.createElement('button');
        del.className = 'event-delete';
        del.innerHTML = '×';
        del.title = 'Delete';
        del.setAttribute('aria-label', 'Delete');
        del.addEventListener('click', (ev) => {
          ev.stopPropagation();
          handlers.onDelete(e, row);
        });
        row.appendChild(del);

        // Tap on the row body (title/time area) opens the event in Calendar.
        // Skip if the user is selecting text — copying shouldn't navigate.
        row.addEventListener('click', () => {
          if (window.getSelection && window.getSelection().toString().length > 0) return;
          if (e.htmlLink) window.open(e.htmlLink, '_blank', 'noopener');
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

  // Remove an event row, plus the preceding day-header if this was its last event.
  // Day headers and event rows are flat siblings inside the list container, so
  // we walk backwards to find the header that owns this row, then check whether
  // anything between that header and the next header/end remains.
  function removeEventRow(rowEl) {
    let header = rowEl.previousElementSibling;
    while (header && !header.classList.contains('day-header')) {
      header = header.previousElementSibling;
    }
    rowEl.remove();
    if (header) {
      const next = header.nextElementSibling;
      if (!next || next.classList.contains('day-header')) {
        header.remove();
      }
    }
  }

  window.UI = {
    renderEventList,
    renderTabsEditor,
    readTabsEditor,
    renderCalendarSelect,
    showOnly,
    removeEventRow,
  };
})();