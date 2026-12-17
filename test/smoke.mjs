// Smoke test for the PWA: headless Chrome against a fake Calendar API and a
// stubbed Google sign-in. Dev-only; the app itself has no build step.
//
//   npm --prefix test install      (once)
//   node test/smoke.mjs            (CHROME_PATH=… if Chrome isn't in the macOS default place)
//
// Screenshots go to test/out/. Exit code 1 when a check fails.
import http from 'node:http';
import { mkdir, readFile } from 'node:fs/promises';
import { extname, join, normalize } from 'node:path';
import { fileURLToPath } from 'node:url';
import puppeteer from 'puppeteer-core';

const ROOT = fileURLToPath(new URL('..', import.meta.url));
const OUT = fileURLToPath(new URL('./out/', import.meta.url));
const CHROME = process.env.CHROME_PATH || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';
const UNDO_WAIT = 5200; // a bit more than the app's UNDO_MS

const sleep = (ms) => new Promise(r => setTimeout(r, ms));
const results = [];
function check(name, ok, extra = '') {
  results.push(`${ok ? 'PASS' : 'FAIL'}  ${name}${!ok && extra ? '  — ' + extra : ''}`);
}

// ---- static server for the app ----
const TYPES = {
  '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml',
  '.webmanifest': 'application/manifest+json', '.json': 'application/json', '.png': 'image/png',
};
const server = http.createServer(async (req, res) => {
  const path = decodeURIComponent(new URL(req.url, 'http://x').pathname);
  const file = normalize(join(ROOT, path.endsWith('/') ? path + 'index.html' : path));
  if (!file.startsWith(ROOT)) return res.writeHead(403).end();
  try {
    const body = await readFile(file);
    res.writeHead(200, { 'Content-Type': TYPES[extname(file)] || 'application/octet-stream' }).end(body);
  } catch {
    res.writeHead(404).end();
  }
});
await new Promise(r => server.listen(0, '127.0.0.1', r));
const BASE = `http://127.0.0.1:${server.address().port}/`;

// ---- fake calendar ----
const pad = (n) => String(n).padStart(2, '0');
function day(offset) {
  const d = new Date(); d.setHours(0, 0, 0, 0); d.setDate(d.getDate() + offset);
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}
function timed(offset, hh, mm, dur = 60) {
  const s = new Date(); s.setHours(hh, mm, 0, 0); s.setDate(s.getDate() + offset);
  const e = new Date(s.getTime() + dur * 60000);
  return { start: { dateTime: s.toISOString(), timeZone: 'Europe/Budapest' }, end: { dateTime: e.toISOString(), timeZone: 'Europe/Budapest' } };
}
let nextId = 1;
const ev = (summary, times, extra = {}) => ({ id: 'ev' + (nextId++), summary, htmlLink: 'https://calendar.google.com/x', ...times, ...extra });
const INSTA = 'https://www.instagram.com/p/DZIASmFEyex/?img_index=5&igsh=abc';
const store = {
  'work@x': [
    ev('Overdue report', timed(-2, 9, 0)),
    ev('Plain today', timed(0, 10, 0)),
    ev('All-day today', { start: { date: day(0) }, end: { date: day(1) } }),
    ev('Standup (recurring)', timed(0, 8, 30, 15), { id: 'rec_20261215', recurringEventId: 'rec' }),
    ev('Delete me', timed(1, 11, 0)),
    ev('Snooze me', timed(0, 15, 0)),
    ev('Move me', timed(2, 9, 0)),
    ev('Move series', timed(3, 9, 0), { id: 'rec2_20261220', recurringEventId: 'rec2', reminders: { useDefault: true } }),
    ev('Rename me', timed(4, 9, 0)),
  ],
  'home@x': [
    ev('Groceries', timed(0, 18, 0)),
    ev(INSTA, timed(1, 9, 0)),
    ev('Read https://example.com/article. later', timed(1, 10, 0)),
  ],
  'done@x': [ev('Old done (no stamp)', timed(-1, 12, 0))],
};
const calls = []; // writes
const lists = []; // event-list GETs (path + query), to check history window and search

const CORS = { 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': '*', 'Access-Control-Allow-Methods': 'GET,POST,PATCH,DELETE,OPTIONS' };
function json(body, status = 200) {
  return { status, contentType: 'application/json', headers: CORS, body: JSON.stringify(body) };
}

function handleApi(req) {
  const url = new URL(req.url());
  const method = req.method();
  const path = decodeURIComponent(url.pathname.replace('/calendar/v3', ''));
  if (method === 'OPTIONS') return { status: 204, headers: CORS, body: '' };
  if (url.pathname === '/oauth2/v3/userinfo') return json({ email: 'me@example.com' });
  if (method !== 'GET') calls.push(`${method} ${path}${url.search}`);
  if (path === '/users/me/calendarList') {
    return json({ items: [
      { id: 'work@x', summary: 'Work', backgroundColor: '#e67c73', accessRole: 'owner' },
      { id: 'home@x', summary: 'Home', backgroundColor: '#33b679', accessRole: 'owner' },
      { id: 'done@x', summary: 'Done', backgroundColor: '#616161', accessRole: 'owner' },
    ] });
  }
  if (path === '/colors') return json({ event: { '1': { background: '#a4bdfc' } } });
  let m;
  if ((m = path.match(/^\/calendars\/([^/]+)\/events$/))) {
    const cal = m[1];
    if (method === 'GET') {
      lists.push(`${cal}${url.search}`);
      const q = (url.searchParams.get('q') || '').toLowerCase();
      return json({ items: (store[cal] || []).filter(e => !q || (e.summary || '').toLowerCase().includes(q)) });
    }
    if (method === 'POST') {
      const body = JSON.parse(req.postData());
      const e = { id: 'new' + (nextId++), htmlLink: 'https://calendar.google.com/x', ...body };
      store[cal].push(e);
      return json(e);
    }
  }
  if ((m = path.match(/^\/calendars\/([^/]+)\/events\/([^/]+)\/move$/))) {
    const [, cal, id] = m;
    const e = store[cal].find(x => x.id === id);
    if (!e) return json({ error: { message: 'Not Found' } }, 404);
    if (e.recurringEventId) return json({ error: { message: 'Cannot move instance' } }, 400);
    store[cal] = store[cal].filter(x => x !== e);
    store[url.searchParams.get('destination')].push(e);
    return json(e);
  }
  if ((m = path.match(/^\/calendars\/([^/]+)\/events\/([^/]+)$/))) {
    const [, cal, id] = m;
    const e = store[cal].find(x => x.id === id);
    if (!e) return json({ error: { message: 'Not Found' } }, 404);
    if (method === 'GET') return json(e);
    if (method === 'DELETE') { store[cal] = store[cal].filter(x => x !== e); return { status: 204, headers: CORS, body: '' }; }
    if (method === 'PATCH') {
      const body = JSON.parse(req.postData());
      if (body.extendedProperties) {
        e.extendedProperties = { private: { ...((e.extendedProperties || {}).private || {}), ...body.extendedProperties.private } };
        delete body.extendedProperties;
      }
      Object.assign(e, body);
      return json(e);
    }
  }
  return json({ error: { message: 'unhandled ' + method + ' ' + path } }, 500);
}

// GIS stub: `window.__gis.mode` = 'ok' | 'fail' | 'popup'. Calls back once
// per requestAccessToken, after a delay (like the real popup flow).
const GIS_STUB = `
window.__gis = { mode: 'ok', requests: 0 };
window.google = { accounts: { oauth2: {
  initTokenClient(cfg) {
    return { requestAccessToken(opts) {
      window.__gis.requests++;
      setTimeout(() => {
        if (window.__gis.mode === 'ok') cfg.callback({ access_token: 'tok' + window.__gis.requests, expires_in: 3600 });
        else if (window.__gis.mode === 'fail') cfg.callback({ error: 'interaction_required' });
        else cfg.error_callback && cfg.error_callback({ type: 'popup_failed_to_open', message: 'Failed to open popup window' });
      }, 150);
    } };
  },
  revoke() {},
} } };
`;

await mkdir(OUT, { recursive: true });
const browser = await puppeteer.launch({ executablePath: CHROME, headless: true, args: ['--no-first-run'] });
const page = await browser.newPage();
await page.emulate({
  viewport: { width: 400, height: 800, deviceScaleFactor: 2, isMobile: true, hasTouch: true },
  userAgent: 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130 Mobile Safari/537.36',
});
await page.emulateTimezone('Europe/Budapest');
const pageErrors = [];
page.on('pageerror', e => pageErrors.push(e.message));
page.on('console', m => { if (m.type() === 'error') pageErrors.push('console: ' + m.text()); });
let hangApi = false;
await page.setRequestInterception(true);
page.on('request', (req) => {
  const u = req.url();
  if (u.startsWith('https://accounts.google.com/gsi/client')) return req.respond({ status: 200, contentType: 'text/javascript', body: GIS_STUB });
  if (u.startsWith('https://www.googleapis.com/')) { if (hangApi) return; return req.respond(handleApi(req)); }
  if (u.includes('sw.js')) return req.respond({ status: 404, body: '' }); // no service worker in the test
  req.continue();
});

// Seed settings + a valid token before the app boots.
await page.evaluateOnNewDocument(() => {
  if (sessionStorage.getItem('seeded')) return;
  sessionStorage.setItem('seeded', '1');
  localStorage.clear();
  localStorage.setItem('gtodo.settings.v1', JSON.stringify({
    clientId: 'test.apps.googleusercontent.com',
    tabs: [{ calendarId: 'work@x', name: 'Work' }, { calendarId: 'home@x', name: 'Home' }],
    defaultCalendarId: 'work@x',
    doneCalendarId: 'done@x',
  }));
  localStorage.setItem('gtodo.auth.v1', JSON.stringify({ token: 'tok0', expiresAt: Date.now() + 3600e3, email: 'me@example.com' }));
});

const shot = (name) => page.screenshot({ path: join(OUT, name) });
const titles = () => page.$$eval('#event-list .event-title', els => els.map(e => e.textContent));
const rowByTitle = async (t) => {
  for (const r of await page.$$('#event-list .event-row')) {
    if ((await r.$eval('.event-title', e => e.textContent)) === t) return r;
  }
  return null;
};
const toastText = () => page.$eval('#toast', el => el.classList.contains('hidden') ? '' : el.querySelector('.toast-text').textContent);
const badge = (cal) => page.$eval(`#tabbar .tab[data-tab="${cal}"] .tab-badge`, b => ({
  text: b.classList.contains('hidden') ? '' : b.textContent,
  overdue: b.classList.contains('overdue'),
}));
const openMore = async (title) => {
  await (await rowByTitle(title)).$eval('.event-more', b => b.click());
  await sleep(200);
};
const sheetButtons = () => page.$$eval('#sheet .sheet-btn', els => els.map(e => e.textContent));
const clickSheet = (label) => page.$$eval('#sheet .sheet-btn', (els, l) => els.find(e => e.textContent === l).click(), label);
const clickTab = async (cal) => {
  await page.$eval(`#tabbar .tab[data-tab="${cal}"]`, b => b.click());
  await sleep(200);
};

try {
  await page.goto(BASE, { waitUntil: 'networkidle0' });
  await sleep(300);

  // 1) Initial render
  check('default history = all: no timeMin', lists.length > 0 && lists.every(l => !l.includes('timeMin=')), JSON.stringify(lists));
  let t = await titles();
  check('renders Work tab', t.includes('Plain today') && !t.includes('Groceries'), JSON.stringify(t));
  const idxAllDay = t.indexOf('All-day today'), idxStandup = t.indexOf('Standup (recurring)');
  check('all-day first within the day', idxAllDay >= 0 && idxAllDay < idxStandup);
  check('tab bar has colour dots', (await page.$$('#tabbar .tab-dot')).length === 2);
  check('FAB visible', await page.$eval('#add-btn', e => !e.classList.contains('hidden')));
  check('day headers are sticky', await page.$eval('.day-header', e => getComputedStyle(e).position === 'sticky'));
  let b = await badge('work@x');
  check('Work badge: 5 due, red (1 overdue)', b.text === '5' && b.overdue, JSON.stringify(b));
  b = await badge('home@x');
  check('Home badge: 1 due, not red', b.text === '1' && !b.overdue, JSON.stringify(b));
  await shot('1-list.png');

  // 2) Complete plain event: hidden at once, written after the undo window
  let before = calls.length;
  await (await rowByTitle('Plain today')).$eval('.event-complete', b => b.click());
  await sleep(400);
  t = await titles();
  check('complete hides row immediately', !t.includes('Plain today'));
  check('toast shows Done + Undo', (await toastText()).startsWith('Done: Plain today'));
  check('badge counts down at once', (await badge('work@x')).text === '4');
  check('no write before undo window', calls.length === before);
  await shot('2-toast.png');
  await sleep(UNDO_WAIT);
  const plainCalls = calls.slice(before);
  check('complete = stamp + move', plainCalls.some(c => c.startsWith('PATCH /calendars/work@x/events/')) && plainCalls.some(c => c.includes('/move?destination=done%40x')), JSON.stringify(plainCalls));
  check('done event stamped with origin', store['done@x'].some(e => e.summary === 'Plain today' && e.extendedProperties?.private?.gtodoFrom === 'work@x'));

  // 3) Complete recurring instance: copy + delete instance
  before = calls.length;
  await (await rowByTitle('Standup (recurring)')).$eval('.event-complete', b => b.click());
  await sleep(UNDO_WAIT);
  let c = calls.slice(before);
  check('recurring complete = insert into Done + delete instance',
    c.includes('POST /calendars/done@x/events') && c.includes('DELETE /calendars/work@x/events/rec_20261215'), JSON.stringify(c));
  check('recurring copy stamped + no reminders', store['done@x'].some(e => e.summary === 'Standup (recurring)' && e.extendedProperties?.private?.gtodoFrom === 'work@x' && e.reminders?.useDefault === false));

  // 4) Delete + Undo: no write, row comes back
  before = calls.length;
  await (await rowByTitle('Delete me')).$eval('.event-delete', b => b.click());
  await sleep(400);
  check('delete hides row (no confirm dialog)', !(await titles()).includes('Delete me'));
  await page.$eval('#toast .toast-undo', b => b.click());
  await sleep(UNDO_WAIT);
  check('undo restores row', (await titles()).includes('Delete me'));
  check('undo cancels the write', calls.length === before, JSON.stringify(calls.slice(before)));

  // 5) ⋯ sheet + reschedule to Tomorrow
  before = calls.length;
  await openMore('Snooze me');
  const sections = await page.$$eval('#sheet .sheet-section', els => els.map(e => e.textContent));
  check('⋯ sheet sections', JSON.stringify(sections) === '["Reschedule","Move to","More"]', JSON.stringify(sections));
  const labels = await sheetButtons();
  check('⋯ sheet actions', JSON.stringify(labels) === JSON.stringify(['Tomorrow', 'Next Monday', 'Pick a date…', 'Home', 'Edit title…']), JSON.stringify(labels));
  await shot('3-sheet.png');
  await clickSheet('Tomorrow');
  await sleep(300);
  const tomorrowRows = await page.$$eval('#event-list > *', els => {
    const out = []; let header = '';
    for (const el of els) { if (el.classList.contains('day-header')) header = el.textContent; else out.push(header + '|' + el.querySelector('.event-title').textContent); }
    return out;
  });
  check('rescheduled row shows under Tomorrow at once', tomorrowRows.includes('Tomorrow|Snooze me'), JSON.stringify(tomorrowRows));
  await sleep(UNDO_WAIT);
  const patch = calls.slice(before).find(x => x.startsWith('PATCH'));
  const sd = new Date(store['work@x'].find(e => e.summary === 'Snooze me').start.dateTime);
  check('reschedule PATCH keeps time of day', !!patch && sd.getHours() === 15 && sd.getDate() === new Date(Date.now() + 864e5).getDate(), `${patch} ${sd}`);

  // 6) Move to another tab: plain event = events.move
  before = calls.length;
  await openMore('Move me');
  await clickSheet('Home');
  await sleep(300);
  check('move hides row in the source tab', !(await titles()).includes('Move me'));
  check('move toast names the tab', (await toastText()).startsWith('Moved to Home: Move me'), await toastText());
  await sleep(UNDO_WAIT);
  c = calls.slice(before);
  check('move = events.move to the other tab', c.some(x => x.startsWith('POST /calendars/work@x/events/') && x.includes('/move?destination=home%40x')) && !c.some(x => x.startsWith('PATCH')), JSON.stringify(c));

  // 7) Move a recurring instance: copy (reminders kept) + delete instance
  before = calls.length;
  await openMore('Move series');
  await clickSheet('Home');
  await sleep(UNDO_WAIT);
  c = calls.slice(before);
  check('recurring move = insert into Home + delete instance',
    c.includes('POST /calendars/home@x/events') && c.includes('DELETE /calendars/work@x/events/rec2_20261220'), JSON.stringify(c));
  check('recurring move keeps reminders', store['home@x'].some(e => e.summary === 'Move series' && e.reminders?.useDefault === true));

  // 8) Edit title
  before = calls.length;
  await openMore('Rename me');
  await clickSheet('Edit title…');
  await sleep(200);
  check('edit dialog prefilled', await page.$eval('#edit-dialog', d => d.open && d.querySelector('#edit-title').value === 'Rename me'));
  await page.$eval('#edit-title', i => { i.value = ''; });
  await page.type('#edit-title', 'Renamed task');
  await page.keyboard.press('Enter');
  await sleep(300);
  t = await titles();
  check('renamed row shows the new title at once', t.includes('Renamed task') && !t.includes('Rename me'), JSON.stringify(t));
  check('rename toast', (await toastText()).startsWith('Renamed: Renamed task'), await toastText());
  check('no rename write before undo window', calls.length === before);
  await sleep(UNDO_WAIT);
  check('rename = PATCH summary', calls.slice(before).some(x => x.startsWith('PATCH /calendars/work@x/events/')) && store['work@x'].some(e => e.summary === 'Renamed task'), JSON.stringify(calls.slice(before)));
  check('renamed row stays after the write', (await titles()).includes('Renamed task'));

  // 9) Quick add
  await page.$eval('#add-btn', b => b.click());
  await sleep(200);
  check('add dialog opens with Today chip active', await page.$eval('#add-dialog', d => d.open && d.querySelector('.chip[data-offset="0"]').classList.contains('active')));
  await shot('4-add.png');
  await page.$eval('.chip[data-offset="1"]', b => b.click());
  await page.type('#add-title', 'Buy milk');
  await page.keyboard.press('Enter');
  await sleep(500);
  const added = store['work@x'].find(e => e.summary === 'Buy milk');
  check('quick add inserts all-day tomorrow', !!added && added.start.date === day(1) && added.end.date === day(2), JSON.stringify(added));
  check('added row visible', (await titles()).includes('Buy milk'));

  // 10) Done view + restore
  await page.$eval('#done-btn', b => b.click());
  await sleep(500);
  t = await titles();
  check('Done view lists completed events', t.includes('Plain today') && t.includes('Old done (no stamp)'), JSON.stringify(t));
  check('Done view: title + FAB hidden', (await page.$eval('#app-title', e => e.textContent)) === 'Done' && await page.$eval('#add-btn', e => e.classList.contains('hidden')));
  await shot('5-done.png');
  before = calls.length;
  await (await rowByTitle('Plain today')).$eval('.event-complete', b => b.click());
  await sleep(200);
  check('restore with stamp needs no sheet', !(await page.$eval('#sheet', d => d.open)));
  check('restore toast names the tab', (await toastText()).startsWith('Restored to Work'), await toastText());
  await sleep(UNDO_WAIT);
  check('restore moves back to origin', calls.slice(before).some(x => x.startsWith('POST /calendars/done@x/events/') && x.includes('destination=work%40x')), JSON.stringify(calls.slice(before)));
  await (await rowByTitle('Old done (no stamp)')).$eval('.event-complete', b => b.click());
  await sleep(200);
  const restoreOpts = await sheetButtons();
  check('restore without stamp asks for the tab', JSON.stringify(restoreOpts) === '["Work","Home"]', JSON.stringify(restoreOpts));
  await page.$eval('#sheet .sheet-cancel', b => b.click());
  await clickTab('work@x');
  check('tab click leaves Done view', (await titles()).includes('Plain today') && (await page.$eval('#app-title', e => e.textContent)) === 'gtodo');

  // 11) Home tab: moved todos arrived; link todos show short and open the link
  await clickTab('home@x');
  t = await titles();
  check('moved todos show in Home', t.includes('Move me') && t.includes('Move series'), JSON.stringify(t));
  check('link title shown short', t.includes('instagram.com/p/DZIASmFEyex'), JSON.stringify(t));
  check('link inside text: short, trailing dot kept as text', t.includes('Read example.com/article. later'), JSON.stringify(t));
  await page.evaluate(() => { window.__opened = []; window.open = (u) => { window.__opened.push(u); return null; }; });
  await (await rowByTitle('instagram.com/p/DZIASmFEyex')).$eval('.event-title', el => el.click());
  let opened = await page.evaluate(() => window.__opened);
  check('tapping a link todo opens the link', opened[0] === INSTA, JSON.stringify(opened));
  await openMore('instagram.com/p/DZIASmFEyex');
  check('link todo sheet offers the calendar event', (await sheetButtons()).includes('Open in Google Calendar'));
  await clickSheet('Open in Google Calendar');
  opened = await page.evaluate(() => window.__opened);
  check('…which opens htmlLink', opened[1] === 'https://calendar.google.com/x', JSON.stringify(opened));
  await (await rowByTitle('Groceries')).$eval('.event-title', el => el.click());
  opened = await page.evaluate(() => window.__opened);
  check('plain row still opens the event', opened[2] === 'https://calendar.google.com/x', JSON.stringify(opened));
  await shot('6-links.png');
  await clickTab('work@x');

  // 12) Token race: expired token + refresh with 2 calendars must not hang
  await page.evaluate(() => { Auth.invalidate(); window.__gis.requests = 0; });
  await page.$eval('#refresh-btn', b => b.click());
  await sleep(1500);
  const refreshing = await page.evaluate(() => document.body.classList.contains('refreshing'));
  const gisReqs = await page.evaluate(() => window.__gis.requests);
  check('expired token: refresh finishes (no hang)', !refreshing, `refreshing=${refreshing}`);
  check('expired token: one GIS request for all callers', gisReqs === 1, `requests=${gisReqs}`);

  // 13) Silent refresh fails via error_callback → sign-in view, no hang
  await page.evaluate(() => { Auth.invalidate(); window.__gis.mode = 'popup'; window.__gis.requests = 0; });
  await page.$eval('#refresh-btn', b => b.click());
  await sleep(1000);
  check('popup failure → sign-in view', await page.$eval('#view-signin', e => !e.classList.contains('hidden')));
  check('no consent popup without a click', await page.evaluate(() => window.__gis.requests) === 1);
  await page.evaluate(() => { window.__gis.mode = 'ok'; });
  await page.$eval('#signin-btn', b => b.click());
  await sleep(800);
  check('sign-in button restores the list', await page.$eval('#view-list', e => !e.classList.contains('hidden')));

  // 14) Swipe right completes (touch)
  const row = await rowByTitle('Overdue report');
  await row.scrollIntoView();
  const box = await row.boundingBox();
  const y = box.y + box.height / 2;
  await page.touchscreen.touchStart(box.x + 40, y);
  for (let i = 1; i <= 10; i++) { await page.touchscreen.touchMove(box.x + 40 + i * 30, y); await sleep(16); }
  await shot('7-swipe.png');
  await page.touchscreen.touchEnd();
  await sleep(600);
  check('swipe right completes', !(await titles()).includes('Overdue report') && (await toastText()).startsWith('Done: Overdue report'), await toastText());
  check('badge loses the red with the last overdue todo', !(await badge('work@x')).overdue, JSON.stringify(await badge('work@x')));

  // 15) Search: all tabs + Done, no date limit, read-only rows tagged with the tab
  await page.$eval('#search-btn', b => b.click());
  await sleep(200);
  check('search replaces the app bar', await page.$eval('#search-bar', f => getComputedStyle(f).display === 'flex') && await page.$eval('#app-title', h => getComputedStyle(h).display === 'none'));
  before = lists.length;
  await page.type('#search-input', 'ME');
  await sleep(700);
  const searched = lists.slice(before);
  check('search asks every tab + Done with q, no timeMin',
    ['work@x', 'home@x', 'done@x'].every(cal => searched.some(l => l.startsWith(cal + '?') && l.includes('q=ME') && !l.includes('timeMin='))), JSON.stringify(searched));
  t = await titles();
  check('search results tagged with their tab', t.includes('Move meHome') && t.includes('Delete meWork') && !t.some(x => x.startsWith('Groceries')), JSON.stringify(t));
  check('search rows are read-only', await page.$$eval('#event-list .event-row', rows => rows.length > 0 && rows.every(r => !r.querySelector('button'))));
  check('FAB hidden while searching', await page.$eval('#add-btn', e => e.classList.contains('hidden')));
  await shot('8-search.png');
  await page.$eval('#search-input', i => { i.value = ''; });
  await page.type('#search-input', 'stamp');
  await sleep(700);
  check('done results tagged Done with a filled check',
    JSON.stringify(await titles()) === '["Old done (no stamp)Done"]' && await page.$eval('#event-list .event-row .event-check', c => c.classList.contains('checked')), JSON.stringify(await titles()));
  await page.$eval('#search-input', i => { i.value = ''; });
  await page.type('#search-input', 'zzz-nothing');
  await sleep(700);
  check('no matches message', (await page.$eval('#empty-msg', e => e.classList.contains('hidden') ? '' : e.textContent)) === 'No matches.');
  await page.$eval('#search-close', b => b.click());
  await sleep(200);
  t = await titles();
  check('closing search brings the tab back', t.includes('Buy milk') && await page.$eval('#add-btn', e => !e.classList.contains('hidden')), JSON.stringify(t));

  // 16) History setting: 1 year → lists start a year back
  await page.$eval('#settings-btn', b => b.click());
  await sleep(300);
  check('history setting defaults to All', (await page.$eval('#settings-history', s => s.value)) === '');
  await page.select('#settings-history', '365');
  before = lists.length;
  await page.$eval('#settings-save', b => b.click());
  await sleep(600);
  const yearAgo = Date.now() - 365 * 864e5;
  const windowed = lists.slice(before).filter(l => l.startsWith('work@x?'));
  const tmin = windowed.length && new URL('http://x/?' + windowed[0].split('?')[1]).searchParams.get('timeMin');
  check('1 year setting sends timeMin ≈ a year ago', !!tmin && Math.abs(new Date(tmin) - yearAgo) < 864e5, JSON.stringify(windowed));
  check('history setting saved', await page.evaluate(() => Store.load().historyDays === 365));

  // 17) Cache: reload shows the list before the network answers
  await sleep(UNDO_WAIT);
  hangApi = true; // network never answers
  await page.reload({ waitUntil: 'domcontentloaded' });
  await sleep(800);
  t = await titles().catch(() => []);
  check('reload with dead network shows cached list', t.includes('Buy milk') && t.includes('Renamed task') && !t.includes('Overdue report'), JSON.stringify(t));

  check('no page errors', pageErrors.length === 0, pageErrors.join(' | '));
} catch (err) {
  check('test run', false, err.stack);
} finally {
  await browser.close();
  server.close();
}

console.log(results.join('\n'));
const failed = results.filter(r => r.startsWith('FAIL')).length;
console.log(`\n${results.length - failed}/${results.length} passed`);
process.exitCode = failed ? 1 : 0;
