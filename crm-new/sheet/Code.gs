/**
 * "המוקד שלי": the window to the app, in a Google Sheet of your own.
 *
 * Setup, once:
 *  1. In a new Google Sheet: Extensions > Apps Script, paste this file, save.
 *  2. Run the function setup() and allow it. It makes the tabs and a connection code (tab "חיבור").
 *  3. Deploy > New deployment > Web app: Execute as "Me", Who has access "Anyone". Copy the URL.
 *  4. In the app: Settings > חלון לגיליון: paste the URL and the connection code.
 *
 * Every few minutes the app writes its tickets and manager tasks here, and takes the rows of
 * "בקשות שינוי" that were not handled yet. Nothing here can send a message to anyone.
 *
 * The same Web app address, opened in a computer's browser with ?k=<connection code>, is the
 * tickets screen for the computer: the same tabs and statuses as the phone. A change made there
 * is written to "בקשות שינוי" and reaches the phone within minutes.
 */

var TABS = {
  tickets: ['מזהה', 'שם', 'סטטוס', 'אגף', 'מחלקה', 'דחוף', 'סיכום', 'הודעה אחרונה', 'עדכון אחרון', 'טלפון', 'מקורות', 'הודעות'],
  tasks: ['מזהה', 'משימה', 'עדיפות', 'יעד', 'בוצעה', 'מאת', 'נוצרה'],
  requests: ['זמן', 'מזהה או שם', 'שדה', 'ערך', 'מי ביקש', 'מצב']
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
    if (body.tickets) write_(ss, 'פניות', TABS.tickets, body.tickets.map(function (t) {
      return [t.id, t.name, t.status, t.div, t.dep, t.urgent, t.summary, t.last, t.updated, t.phone, t.srcs, t.count];
    }));
    if (body.tasks) write_(ss, 'משימות מנהל', TABS.tasks, body.tasks.map(function (k) {
      return [k.id, k.text, k.prio, k.due, k.done, k.from, k.created];
    }));
    return out_({ ok: true, changes: changes });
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
