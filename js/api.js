// Thin Google Calendar REST v3 wrapper.
// Exposes `Api` globally.
(function () {
  const BASE = 'https://www.googleapis.com/calendar/v3';

  async function call(path, opts = {}, retried = false) {
    const token = await Auth.ensureToken();
    const url = path.startsWith('http') ? path : BASE + path;
    const res = await fetch(url, {
      ...opts,
      headers: {
        'Authorization': `Bearer ${token}`,
        ...(opts.body ? { 'Content-Type': 'application/json' } : {}),
        ...(opts.headers || {}),
      },
    });
    // Token revoked or expired early: get a fresh one and retry once.
    if (res.status === 401 && !retried) {
      Auth.invalidate();
      return call(path, opts, true);
    }
    if (res.status === 204) return null;
    const text = await res.text();
    if (!res.ok) {
      let msg;
      try { msg = JSON.parse(text).error.message; } catch { msg = text || res.statusText; }
      throw new Error(`${res.status}: ${msg}`);
    }
    return text ? JSON.parse(text) : null;
  }

  // List all calendars in the user's calendarList.
  async function listCalendars() {
    const data = await call('/users/me/calendarList?minAccessRole=writer&maxResults=250');
    return (data.items || []).map(c => ({
      id: c.id,
      summary: c.summary,
      colorBackground: c.backgroundColor || '#888',
      primary: !!c.primary,
      accessRole: c.accessRole,
    }));
  }

  // Only what the list, reschedule and restore need (keeps the payload and the
  // localStorage cache small). complete() re-reads the full event when it copies.
  const LIST_FIELDS = 'nextPageToken,items(id,summary,start,end,colorId,htmlLink,recurringEventId,extendedProperties)';

  // List events from a single calendar up to `timeMax` (ISO), from `timeMin`
  // (null = no lower bound), matching `q` if given. Paginates fully.
  async function listEventsForCalendar(calendarId, timeMin, timeMax, q) {
    const items = [];
    let pageToken = null;
    do {
      const params = new URLSearchParams({
        timeMax,
        singleEvents: 'true',
        orderBy: 'startTime',
        maxResults: '2500',
        fields: LIST_FIELDS,
      });
      if (timeMin) params.set('timeMin', timeMin);
      if (q) params.set('q', q); // Google's full-text search: title, description, location
      if (pageToken) params.set('pageToken', pageToken);
      const data = await call(`/calendars/${encodeURIComponent(calendarId)}/events?${params}`);
      for (const e of (data.items || [])) items.push({ ...e, _calendarId: calendarId });
      pageToken = data.nextPageToken || null;
    } while (pageToken);
    return items;
  }

  // Fan-out across multiple calendars; merged + sorted by start time.
  // `daysBefore` = the history setting (null = all history); 365 days ahead.
  // `q` = search instead of listing.
  async function listEvents(calendarIds, { daysBefore = null, daysAhead = 365, q = '' } = {}) {
    const now = new Date();
    const timeMin = daysBefore ? new Date(now.getTime() - daysBefore * 24 * 60 * 60 * 1000).toISOString() : null;
    const timeMax = new Date(now.getTime() + daysAhead  * 24 * 60 * 60 * 1000).toISOString();
    console.log(`[gtodo] fetching events: ${timeMin || 'all history'}  →  ${timeMax}${q ? ` matching "${q}"` : ''}  across ${calendarIds.length} calendar(s)`);
    const errors = [];
    const results = await Promise.all(
      calendarIds.map(async id => {
        try {
          const items = await listEventsForCalendar(id, timeMin, timeMax, q);
          console.log(`[gtodo] ${id}: ${items.length} events`);
          return items;
        } catch (err) {
          console.warn('[gtodo] Failed to load calendar', id, err);
          errors.push(err);
          return [];
        }
      })
    );
    // One bad calendar shouldn't blank the list, but a sign-in problem or a
    // total failure (offline) must surface — an empty result would wipe the cache.
    const authErr = errors.find(e => e.authRequired);
    if (authErr) throw authErr;
    if (calendarIds.length && errors.length === calendarIds.length) throw errors[0];
    const all = results.flat();
    console.log(`[gtodo] total: ${all.length} events`);
    all.sort((a, b) => {
      const aTs = new Date(a.start.dateTime || a.start.date).getTime();
      const bTs = new Date(b.start.dateTime || b.start.date).getTime();
      return aTs - bTs;
    });
    return all;
  }

  // Color palettes used by Calendar. Returns { calendar: {id: {background, foreground}}, event: {...} }.
  // `colorId` on a calendar or event references these maps.
  async function getColors() {
    return await call('/colors');
  }

  function eventPath(calId, eventId) {
    return `/calendars/${encodeURIComponent(calId)}/events/${encodeURIComponent(eventId)}`;
  }

  // Move an event to a different calendar.
  async function moveEvent(srcCalId, eventId, destCalId) {
    return await call(`${eventPath(srcCalId, eventId)}/move?destination=${encodeURIComponent(destCalId)}`, { method: 'POST' });
  }

  // Delete an event. On a recurring instance id this cancels just that instance.
  async function deleteEvent(calId, eventId) {
    return await call(eventPath(calId, eventId), { method: 'DELETE' });
  }

  async function getEvent(calId, eventId) {
    return await call(eventPath(calId, eventId));
  }

  async function insertEvent(calId, body) {
    return await call(`/calendars/${encodeURIComponent(calId)}/events`, { method: 'POST', body: JSON.stringify(body) });
  }

  // Partial update. On a recurring instance id this changes just that instance.
  async function patchEvent(calId, eventId, body) {
    return await call(eventPath(calId, eventId), { method: 'PATCH', body: JSON.stringify(body) });
  }

  // Move one event to another calendar. `events.move` acts on a whole series,
  // so a recurring instance is copied to `destCalId` and then cancelled at the
  // source (same trick as the Android app). `privateProps` are merged into
  // extendedProperties.private of the result (complete stamps the origin tab
  // there so "restore" knows where to send it back). `finished`: the copy of a
  // completed todo gets no reminders.
  async function relocateEvent(srcCalId, event, destCalId, { privateProps = {}, finished = false } = {}) {
    if (event.recurringEventId) {
      const src = await getEvent(srcCalId, event.id);
      const copy = await insertEvent(destCalId, {
        summary: src.summary,
        description: src.description,
        location: src.location,
        colorId: src.colorId,
        transparency: src.transparency,
        visibility: src.visibility,
        start: src.start,
        end: src.end,
        extendedProperties: {
          private: { ...((src.extendedProperties || {}).private || {}), ...privateProps },
        },
        reminders: finished ? { useDefault: false } : src.reminders,
      });
      try {
        await deleteEvent(srcCalId, event.id);
      } catch (err) {
        // Don't leave a duplicate behind.
        await deleteEvent(destCalId, copy.id).catch(() => {});
        throw err;
      }
      return copy;
    }
    if (Object.keys(privateProps).length) {
      // Best effort: losing the stamp only means restore asks for the tab.
      try {
        await patchEvent(srcCalId, event.id, { extendedProperties: { private: privateProps } });
      } catch (err) {
        if (err.authRequired) throw err;
        console.warn('[gtodo] could not stamp event before move', err);
      }
    }
    return await moveEvent(srcCalId, event.id, destCalId);
  }

  window.Api = {
    listCalendars, listEvents, getColors,
    moveEvent, deleteEvent, getEvent, insertEvent, patchEvent, relocateEvent,
  };
})();