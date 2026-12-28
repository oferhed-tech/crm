/**
 * "המוקד שלי": the window to the app, in a Google Sheet of your own.
 *
 * Setup, once:
 *  1. In a new Google Sheet: Extensions > Apps Script, paste this file, save.
 *  2. Run the function setup() and allow it. It makes the tabs and a connection code (tab "חיבור").
 *  3. Deploy > New deployment > Web app: Execute as "Me", Who has access "Anyone". Copy the URL.
 *  4. In the app: Settings > חלון לגיליון: paste the URL and the connection code.
 *
 * "ארכיון" keeps every ticket forever, one row per ticket, updated in place: rows are never
 * removed, so years later you can see who was handled and how.
 *
 * Every few minutes the app writes its tickets and manager tasks here, and takes the rows of
 * "בקשות שינוי" that were not handled yet. Nothing here can send a message to anyone.
 *
 * Gmail directly: when the app asks, new mails in the Primary inbox, and mails you sent, since the
 * time the app names are handed to it in full (sender, subject, text), so it does not depend on the
 * phone's notifications and nothing is lost when a sync breaks. Nothing is changed in Gmail.
 *
 * The same Web app address, opened in a computer's browser with ?k=<connection code>, is the
 * tickets screen for the computer: the same tabs and statuses as the phone. A change made there
 * is written to "בקשות שינוי" and reaches the phone within minutes.
 */

var TABS = {
  tickets: ['מזהה', 'שם', 'סטטוס', 'אגף', 'מחלקה', 'דחוף', 'סיכום', 'הודעה אחרונה', 'עדכון אחרון', 'טלפון', 'מקורות', 'הודעות'],
  tasks: ['מזהה', 'משימה', 'עדיפות', 'יעד', 'בוצעה', 'מאת', 'נוצרה'],
  requests: ['זמן', 'מזהה או שם', 'שדה', 'ערך', 'מי ביקש', 'מצב'],
  archive: ['מזהה', 'שם', 'סטטוס', 'איך נסגר', 'בארכיון', 'אגף', 'מחלקה', 'דחוף', 'סיכום', 'הודעה אחרונה', 'עדכון אחרון', 'טלפון', 'מקורות', 'הודעות', 'נשמר בגיליון']
};

function setup() {
  var ss = SpreadsheetApp.getActiveSpreadsheet();
  tab_(ss, 'פניות', TABS.tickets);
  tab_(ss, 'משימות מנהל', TABS.tasks);
  var req = tab_(ss, 'בקשות שינוי', TABS.requests);
  req.getRange('A1').setNote(
    'כדי לשנות משהו באפליקציה מוסיפים כאן שורה:\n' +
    'מזהה או שם: המזהה מלשונית פניות או משימות מנהל, או שם התושב כמו בפנייה.\n' +
    'שדה: סטטוס / אגף / מחלקה / הערה / דחוף / טלפון. למשימות: בוצעה / עדיפות / יעד, או "משימה חדשה" (הערך הוא המשימה).\n' +
    'סטטוס: חדשה, בטיפול, אצל מחלקה, מחכה לתושב, סגורה. עדיפות: דחוף, רגיל, כשיהיה זמן. דחוף ובוצעה: כן או לא.\n' +
    'משאירים את "מצב" ריק. האפליקציה תכתוב בו כשהבקשה הועברה.');
  var props = PropertiesService.getScriptProperties();
  var code = props.getProperty('CODE');
  if (!code) { code = Utilities.getUuid().replace(/-/g, '').slice(0, 16); props.setProperty('CODE', code); }
  var info = tab_(ss, 'חיבור', ['קוד חיבור לאפליקציה', 'הסבר']);
  info.getRange(2, 1, 1, 2).setValues([[code, 'להעתיק את הקוד ואת כתובת ה-Web app להגדרות האפליקציה, בחלון לגיליון.']]);
}

function tab_(ss, name, head) {
  var sh = ss.getSheetByName(name) || ss.insertSheet(name);
  sh.getRange(1, 1, 1, head.length).setValues([head]).setFontWeight('bold');
  sh.setFrozenRows(1);
  sh.setRightToLeft(true);
  return sh;
}

function out_(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}

function doPost(e) {
  var lock = LockService.getScriptLock();
  try {
    lock.waitLock(20000);
    var body = JSON.parse(e.postData.contents);
    var code = PropertiesService.getScriptProperties().getProperty('CODE');
    if (!code || body.code !== code) return out_({ ok: false, error: 'קוד חיבור שגוי' });
    var ss = SpreadsheetApp.getActiveSpreadsheet();
    var changes = takeRequests_(ss);
    var g = { me: '', mails: [], error: '' };
    if (body.gmail) { try { g = body.mailSince ? mailsSince_(Number(body.mailSince), body.mailSeen || []) : newMails_(); } catch (ge) { g.error = String(ge).slice(0, 200); } }
    if (body.tickets) write_(ss, 'פניות', TABS.tickets, body.tickets.map(function (t) {
      return [t.id, t.name, t.status, t.div, t.dep, t.urgent, t.summary, t.last, t.updated, t.phone, t.srcs, t.count];
    }));
    if (body.tickets) keep_(ss, body.tickets);
    if (body.tasks) write_(ss, 'משימות מנהל', TABS.tasks, body.tasks.map(function (k) {
      return [k.id, k.text, k.prio, k.due, k.done, k.from, k.created];
    }));
    var gt = '', gr = { done: [], left: 0 };
    if (body.gt) { try { gr = gtSync_(body.gt, body.gtGone || []); } catch (te) { gt = String(te).slice(0, 200); } }
    return out_({ ok: true, changes: changes, mails: g.mails, gmail: g.me, gmailError: g.error, mailMore: g.more === true, mailVersion: 2, gtasksError: gt, gtVersion: 2, gtDone: gr.done, gtLeft: gr.left });
  } catch (err) {
    return out_({ ok: false, error: String(err) });
  } finally {
    try { lock.releaseLock(); } catch (x) {}
  }
}

function write_(ss, name, head, rows) {
  var sh = ss.getSheetByName(name) || tab_(ss, name, head);
  var last = sh.getLastRow();
  if (last > 1) sh.getRange(2, 1, last - 1, head.length).clearContent();
  if (rows.length) sh.getRange(2, 1, rows.length, head.length).setValues(rows.map(function (r) {
    return r.map(function (v) { return v === undefined || v === null ? '' : String(v).replace(/^([=+\-@])/, "'$1"); });
  }));
}

/** Every ticket, forever: updates the ticket's row by its id, adds new ones, never removes a row. */
function keep_(ss, tickets) {
  var head = TABS.archive;
  var sh = ss.getSheetByName('ארכיון') || tab_(ss, 'ארכיון', head);
  var last = sh.getLastRow();
  var rows = last > 1 ? sh.getRange(2, 1, last - 1, head.length).getDisplayValues() : [];
  var at = {};
  for (var i = 0; i < rows.length; i++) at[rows[i][0]] = i;
  var stamp = Utilities.formatDate(new Date(), Session.getScriptTimeZone(), 'dd/MM/yyyy HH:mm');
  var clean = function (v) { return v === undefined || v === null ? '' : String(v).replace(/^([=+\-@])/, "'$1"); };
  var changed = false;
  tickets.forEach(function (t) {
    if (!t.id) return;
    var row = [t.id, t.name, t.status, t.reason, t.archived, t.div, t.dep, t.urgent, t.summary, t.last, t.updated, t.phone, t.srcs, t.count].map(clean);
    var k = at[t.id];
    if (k === undefined) { at[t.id] = rows.length; rows.push(row.concat([stamp])); changed = true; return; }
    if (rows[k].slice(0, row.length).join('\u0001') !== row.join('\u0001')) { rows[k] = row.concat([stamp]); changed = true; }
  });
  if (changed && rows.length) sh.getRange(2, 1, rows.length, head.length).setNumberFormat('@').setValues(rows);
}

/**
 * Every task of the app's "משימות" tab also goes to Google Tasks (the default list of this Google account),
 * once each. "בוצע" goes both ways: ticked in the app it is ticked there, and the other way round.
 * What each task looked like at the last sync is kept in the script's properties (GT_<id>), and that tells
 * which side changed. Only tasks the app itself made are touched; the user's own Google tasks never are.
 *
 * items: [{ id, text, notes, due, done }], gone: ids the user deleted in the app.
 * Returns the ticks to copy to the app, and how many tasks still wait for the next sync.
 */
var GT_MAX = 25; // changes in Google Tasks per sync, so the app is not kept waiting

function gtSync_(items, gone) {
  var props = PropertiesService.getScriptProperties();
  var saved = props.getProperties();
  var started = new Date();
  var google = gtRead_(saved.GT_LAST);
  var writes = 0, left = 0, done = [];

  gone.forEach(function (id) {
    var s = gtState_(saved['GT_' + id]);
    if (!s) return;
    try { Tasks.Tasks.remove('@default', s.g); } catch (x) { if (!gtMissing_(x)) throw x; }
    props.deleteProperty('GT_' + id);
    delete saved['GT_' + id];
  });

  items.forEach(function (k) {
    if (!k.id || gone.indexOf(k.id) >= 0) return;
    var key = 'GT_' + k.id;
    var s = gtState_(saved[key]);
    var hash = gtHash_(k);
    if (!s) {
      if (k.done) return; // finished before it ever got there
      if (writes >= GT_MAX) { left++; return; }
      var t = { title: String(k.text).slice(0, 1000), notes: String(k.notes || '').slice(0, 4000) };
      if (k.due) t.due = k.due;
      var made = Tasks.Tasks.insert(t, '@default'); writes++;
      props.setProperty(key, JSON.stringify({ g: made.id, d: 0, h: hash }));
      return;
    }
    if (s.x) return; // the user deleted it in Google Tasks: it is not put back
    var a = k.done ? 1 : 0;
    var g = google[s.g];
    if (g === 'deleted') { s.x = 1; props.setProperty(key, JSON.stringify(s)); return; }
    // what Google has now: read just now, waiting for the app since an earlier sync, or as it was
    if (g === undefined) g = s.p === undefined ? s.d : s.p;
    var before = JSON.stringify(s);
    var patch = null;
    if (g === a) { s.d = a; delete s.p; }
    else if (a !== s.d) { patch = a ? { status: 'completed' } : { status: 'needsAction', completed: null }; }
    else { s.p = g; done.push({ id: k.id, done: g === 1 }); } // changed in Google Tasks
    if (s.h !== hash) {
      // a task from before this version has no mark yet: it is only marked, unless it is still open
      if (s.h || !a) { patch = patch || {}; patch.title = String(k.text).slice(0, 1000); patch.notes = String(k.notes || '').slice(0, 4000); patch.due = k.due || null; }
      else s.h = hash;
    }
    if (patch) {
      if (writes >= GT_MAX) { left++; if (s.p !== undefined && JSON.stringify(s) !== before) props.setProperty(key, JSON.stringify(s)); return; }
      writes++;
      try { Tasks.Tasks.patch(patch, '@default', s.g); } catch (x) { if (!gtMissing_(x)) throw x; s.x = 1; }
      if (patch.status) { s.d = a; delete s.p; }
      s.h = hash;
    }
    if (JSON.stringify(s) !== before) props.setProperty(key, JSON.stringify(s));
  });
  // a minute of overlap, so nothing falls between two syncs
  props.setProperty('GT_LAST', new Date(started.getTime() - 60000).toISOString());
  return { done: done, left: left };
}

/** The saved mark of a task. The first version of this script kept "<google id>" or "<google id>|done". */
function gtState_(v) {
  if (!v) return null;
  if (v.charAt(0) === '{') return JSON.parse(v);
  var p = v.split('|');
  return { g: p[0], d: p[1] === 'done' ? 1 : 0, h: '' };
}

function gtHash_(k) {
  var b = Utilities.computeDigest(Utilities.DigestAlgorithm.MD5, [k.text, k.notes, k.due].join('\u0001'), Utilities.Charset.UTF_8);
  return Utilities.base64Encode(b).slice(0, 12);
}

function gtMissing_(x) { return /not found|404|notFound/i.test(String(x)); }

/** What changed in Google Tasks since the last sync (everything, the first time): id -> 1 done, 0 open, 'deleted'. */
function gtRead_(since) {
  var out = {}, page = null, n = 0;
  do {
    var q = { maxResults: 100, showCompleted: true, showHidden: true, showDeleted: true };
    if (since) q.updatedMin = since;
    if (page) q.pageToken = page;
    var r = Tasks.Tasks.list('@default', q);
    (r.items || []).forEach(function (t) { out[t.id] = t.deleted ? 'deleted' : (t.status === 'completed' ? 1 : 0); });
    page = r.nextPageToken;
  } while (page && ++n < 30);
  return out;
}

/** Run once from the editor to let the script keep the tasks in Google Tasks. */
function allowGoogleTasks() { Tasks.Tasklists.list({ maxResults: 1 }); }

function takeRequests_(ss) {
  var sh = ss.getSheetByName('בקשות שינוי');
  if (!sh || sh.getLastRow() < 2) return [];
  var n = sh.getLastRow() - 1;
  var vals = sh.getRange(2, 1, n, 6).getValues();
  var out = [];
  var stamp = Utilities.formatDate(new Date(), Session.getScriptTimeZone(), 'dd/MM HH:mm');
  for (var i = 0; i < n; i++) {
    var r = vals[i];
    if (String(r[5]).trim() !== '' || String(r[2]).trim() === '') continue;
    out.push({ id: String(r[1]), field: String(r[2]), value: String(r[3]), by: String(r[4]) });
    sh.getRange(i + 2, 6).setValue('הועבר לאפליקציה ' + stamp);
  }
  return out;
}

/* ---------- the screen for the computer ---------- */

function doGet(e) {
  var code = PropertiesService.getScriptProperties().getProperty('CODE');
  var k = (e && e.parameter && e.parameter.k) || '';
  if (!code || k !== code) {
    return HtmlService.createHtmlOutput('<div dir="rtl" style="font-family:Arial;padding:30px">צריך לפתוח את הכתובת עם קוד החיבור בסופה (?k=...). הקוד נמצא בלשונית "חיבור" בגיליון.</div>')
      .setTitle('המוקד שלי');
  }
  var t = HtmlService.createTemplateFromFile('Screen');
  t.k = k;
  return t.evaluate().setTitle('המוקד שלי').addMetaTag('viewport', 'width=device-width, initial-scale=1')
    .setXFrameOptionsMode(HtmlService.XFrameOptionsMode.DEFAULT);
}

function check_(k) {
  var code = PropertiesService.getScriptProperties().getProperty('CODE');
  if (!code || k !== code) throw new Error('קוד חיבור שגוי');
}

/** Tickets and tasks as the phone last wrote them. */
function screenData(k) {
  check_(k);
  var ss = SpreadsheetApp.getActiveSpreadsheet();
  function rows(name, n) {
    var sh = ss.getSheetByName(name);
    if (!sh || sh.getLastRow() < 2) return [];
    return sh.getRange(2, 1, sh.getLastRow() - 1, n).getDisplayValues();
  }
  var pending = rows('בקשות שינוי', 6).filter(function (r) { return String(r[5]).trim() === ''; }).length;
  return { tickets: rows('פניות', TABS.tickets.length), tasks: rows('משימות מנהל', TABS.tasks.length), pending: pending,
           when: Utilities.formatDate(new Date(), Session.getScriptTimeZone(), 'HH:mm') };
}

/** A change from the computer screen: a row in "בקשות שינוי", taken by the phone on its next sync. */
function screenChange(k, id, field, value) {
  check_(k);
  var allowed = ['סטטוס', 'אגף', 'מחלקה', 'הערה', 'דחוף', 'טלפון', 'בוצעה', 'עדיפות', 'יעד', 'משימה חדשה'];
  if (allowed.indexOf(field) < 0) throw new Error('שדה לא מוכר');
  var sh = SpreadsheetApp.getActiveSpreadsheet().getSheetByName('בקשות שינוי');
  sh.appendRow([new Date(), String(id).replace(/^([=+\-@])/, "'$1"), field, String(value).replace(/^([=+\-@])/, "'$1"), 'מסך המחשב', '']);
  return true;
}

/* ---------- Gmail, read directly ---------- */

/** Gmail, read only: the built-in Gmail service (scope gmail.readonly in appsscript.json). */
function text_(part) {
  if (!part) return '';
  if (part.mimeType === 'text/plain' && part.body && part.body.data) {
    var d = part.body.data;
    var bytes = (typeof d === 'string') ? Utilities.base64DecodeWebSafe(d) : d;
    return Utilities.newBlob(bytes).getDataAsString('UTF-8');
  }
  var out = '';
  (part.parts || []).forEach(function (p) { if (!out) out = text_(p); });
  return out;
}

var MAIL_PAGE = 30; // mails in one answer; the app asks again at once when there are more

/** Everything that came to the Primary inbox or was sent since [since] (ms), the oldest first. The app keeps the
 *  mark and moves it only after it saved a mail, so what did not reach it is handed over again. */
function mailsSince_(since, seen) {
  var me = (Gmail.Users.getProfile('me').emailAddress || '').toLowerCase();
  var after = Math.floor(since / 1000) - 120; // two minutes of overlap
  var ids = [], sent = {};
  [['in:inbox category:primary', false], ['in:sent', true]].forEach(function (q) {
    var page = null, n = 0;
    do {
      var a = { maxResults: 100, q: q[0] + ' after:' + after };
      if (page) a.pageToken = page;
      var r = Gmail.Users.Messages.list('me', a);
      (r.messages || []).forEach(function (x) {
        if (q[1]) sent[x.id] = true;
        if (seen.indexOf(x.id) < 0 && ids.indexOf(x.id) < 0) ids.push(x.id);
      });
      page = r.nextPageToken;
    } while (page && ++n < 10);
  });
  // a Gmail id grows with time: the oldest ones go first
  ids.sort(function (a, b) { return a.length - b.length || (a < b ? -1 : a > b ? 1 : 0); });
  var out = [];
  ids.slice(0, MAIL_PAGE).forEach(function (id) {
    var m;
    try { m = Gmail.Users.Messages.get('me', id, { format: 'full' }); } catch (x) { if (/not found|404/i.test(String(x))) return; throw x; }
    var h = {};
    (m.payload.headers || []).forEach(function (y) { h[y.name.toLowerCase()] = y.value; });
    var from = h['from'] || '';
    var mail = (from.match(/<([^>]+)>/) || [null, from])[1].trim().toLowerCase();
    var mine = sent[id] === true || mail === me;
    var to = ((h['to'] || '') + ',' + (h['cc'] || '')).toLowerCase().match(/[\w.+-]+@[\w-]+(\.[\w-]+)+/g) || [];
    // a mail to yourself is not an answer to anyone
    if (mine && !to.some(function (t) { return t !== me; })) to = [];
    var name = from.replace(/<[^>]+>/, '').replace(/"/g, '').trim() || mail;
    out.push({ id: m.id, name: name, mail: mail, to: to, mine: mine, subject: h['subject'] || '',
      text: (text_(m.payload) || m.snippet || '').slice(0, 6000), at: Number(m.internalDate) });
  });
  return { me: me, mails: out, error: '', more: ids.length > MAIL_PAGE };
}

/** For an app before version 59.
 *  New mails in the Primary inbox since the last check, and the account they come from.
 *  The first check only marks the time, so mails already seen on the phone are not brought twice.
 *  Nothing in Gmail is changed. */
function newMails_() {
  var props = PropertiesService.getScriptProperties();
  var now = Math.floor(Date.now() / 1000);
  var me = (Gmail.Users.getProfile('me').emailAddress || '').toLowerCase();
  var last = props.getProperty('LASTMAIL');
  if (!last) { props.setProperty('LASTMAIL', String(now)); return { me: me, mails: [], error: '' }; }
  var since = Number(last);
  var list = Gmail.Users.Messages.list('me', { maxResults: 30, q: 'in:inbox category:primary after:' + since });
  var out = [];
  (list.messages || []).forEach(function (x) {
    var m = Gmail.Users.Messages.get('me', x.id, { format: 'full' });
    var at = Math.floor(Number(m.internalDate) / 1000);
    if (at <= since) return;
    var h = {};
    (m.payload.headers || []).forEach(function (y) { h[y.name.toLowerCase()] = y.value; });
    var from = h['from'] || '';
    var mail = (from.match(/<([^>]+)>/) || [null, from])[1].trim().toLowerCase();
    if (mail === me) return;
    var name = from.replace(/<[^>]+>/, '').replace(/"/g, '').trim() || mail;
    out.push({ id: m.id, name: name, mail: mail, subject: h['subject'] || '', text: (text_(m.payload) || m.snippet || '').slice(0, 3000), at: at * 1000 });
  });
  props.setProperty('LASTMAIL', String(now));
  return { me: me, mails: out, error: '' };
}
