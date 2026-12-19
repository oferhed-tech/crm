'use strict';
/*
 * CRM – Windows desktop app.
 * A small window around the CRM web app (the same site the phone uses).
 * Nothing personal is built in: the site address, the engine address and the
 * access code are entered on first run. The engine address and code are handed
 * to the site once (in the #api=…&k=… setup link it already understands) and
 * the site keeps them itself, as it does in a browser.
 */
const { app, BrowserWindow, Tray, Menu, Notification, ipcMain, shell, session, nativeImage, dialog } = require('electron');
const path = require('path');
const fs = require('fs');

const APP_ID = 'com.oferhed.crm.desktop';
const DEFAULT_SITE = 'https://oferhed-tech.github.io/crm-template/';
const ENGINE_RE = /^https:\/\/script\.google\.com\/.+\/exec$/;
const EXTERNAL_SCHEMES = new Set(['http:', 'https:', 'mailto:', 'tel:', 'sms:', 'whatsapp:', 'waze:']);
const ICON_PNG = path.join(__dirname, 'icon.png');
const ICON_ICO = path.join(__dirname, 'icon.ico');

let win = null, setupWin = null, tray = null;
let quitting = false, updateReady = false, toldAboutTray = false;

/* ---------- settings (no secrets here: only the site address and window size) ---------- */
const cfgFile = () => path.join(app.getPath('userData'), 'settings.json');
function readCfg() {
  try { return JSON.parse(fs.readFileSync(cfgFile(), 'utf8')); } catch (e) { return {}; }
}
function writeCfg(patch) {
  const c = Object.assign(readCfg(), patch);
  try { fs.mkdirSync(path.dirname(cfgFile()), { recursive: true }); fs.writeFileSync(cfgFile(), JSON.stringify(c, null, 2)); } catch (e) {}
  return c;
}
function siteUrl() {
  const s = readCfg().site;
  return isHttps(s) ? s : '';
}
function isHttps(u) {
  try { return new URL(u).protocol === 'https:'; } catch (e) { return false; }
}
function sameSite(u) {
  try { return new URL(u).origin === new URL(siteUrl()).origin; } catch (e) { return false; }
}

/* ---------- one copy only ---------- */
if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  app.on('second-instance', () => showMain());
}
app.setAppUserModelId(APP_ID);   // needed for Windows notifications

/* ---------- main window ---------- */
function createMain(loadUrl) {
  const c = readCfg();
  const b = c.bounds || {};
  win = new BrowserWindow({
    width: b.width || 1200, height: b.height || 820, x: b.x, y: b.y,
    minWidth: 380, minHeight: 500,
    title: 'CRM', icon: ICON_ICO, backgroundColor: '#ffffff', show: false,
    autoHideMenuBar: false,
    webPreferences: {
      preload: path.join(__dirname, 'preload-app.js'),
      contextIsolation: true, nodeIntegration: false, sandbox: true, spellcheck: true
    }
  });
  if (c.maximized) win.maximize();
  win.once('ready-to-show', () => { if (!startHidden()) win.show(); });

  const wc = win.webContents;
  // the site sees a normal desktop browser (no "Electron" in the user agent)
  wc.setUserAgent(wc.getUserAgent().replace(/\s*Electron\/\S+/, '').replace(/\s*crm-desktop\/\S+/, ''));

  wc.on('dom-ready', () => {
    if (!sameSite(wc.getURL())) return;
    // a notification click calls window.focus(): bring the window up from the tray.
    // Speech-to-text of the browser does not work inside desktop apps, so the site
    // falls back to its own hint (on Windows: Win+H types by voice in any box).
    wc.executeJavaScript(`(function(){
      try { window.focus = function(){ window.CRMDesktop && window.CRMDesktop.show(); }; } catch(e){}
      try { delete window.webkitSpeechRecognition; delete window.SpeechRecognition; } catch(e){}
      try { window.webkitSpeechRecognition = undefined; window.SpeechRecognition = undefined; } catch(e){}
    })();`).catch(() => {});
  });

  // links: pages of the site stay here, everything else opens outside
  wc.setWindowOpenHandler(({ url }) => {
    if (sameSite(url)) {
      return { action: 'allow', overrideBrowserWindowOptions: { icon: ICON_ICO, autoHideMenuBar: true,
        webPreferences: { contextIsolation: true, nodeIntegration: false, sandbox: true } } };
    }
    openOutside(url);
    return { action: 'deny' };
  });
  wc.on('will-navigate', (e, url) => {
    if (sameSite(url) || url.startsWith('file:')) return;
    e.preventDefault();
    openOutside(url);
  });

  wc.on('did-fail-load', (e, code, desc, url, isMain) => {
    if (!isMain || code === -3) return;   // -3 = cancelled by a newer load
    win.loadFile(path.join(__dirname, 'offline.html'), { query: { u: siteUrl() } });
  });

  win.on('close', (e) => {
    saveBounds();
    if (quitting) return;
    e.preventDefault();          // closing keeps the app in the tray, so reminders still arrive
    win.hide();
    if (!toldAboutTray && !readCfg().toldAboutTray) {
      toldAboutTray = true; writeCfg({ toldAboutTray: true });
      notify('CRM ממשיך לפעול ברקע', 'אפשר לפתוח אותו מהסמל ליד השעון. ליציאה: קליק ימני על הסמל ← יציאה.');
    }
  });

  win.loadURL(loadUrl || siteUrl()).catch(() => {});
}

function saveBounds() {
  if (!win || win.isDestroyed()) return;
  const maximized = win.isMaximized();
  writeCfg({ maximized, bounds: maximized ? readCfg().bounds : win.getBounds() });
}

function startHidden() {
  if (process.argv.includes('--hidden')) return true;
  try { return !!app.getLoginItemSettings().wasOpenedAtLogin; } catch (e) { return false; }
}

function showMain() {
  if (setupWin && !setupWin.isDestroyed()) { setupWin.show(); setupWin.focus(); return; }
  if (!win || win.isDestroyed()) { if (siteUrl()) createMain(); else openSetup(); return; }
  if (win.isMinimized()) win.restore();
  win.show(); win.focus();
}

function openOutside(url) {
  let u;
  try { u = new URL(url); } catch (e) { return; }
  if (!EXTERNAL_SCHEMES.has(u.protocol)) return;
  // WhatsApp: if WhatsApp for Windows is installed, open the chat there and not in the browser
  if (u.protocol === 'https:' && /(^|\.)wa\.me$/.test(u.hostname)) {
    let hasApp = false;
    try { hasApp = !!app.getApplicationNameForProtocol('whatsapp://'); } catch (e) {}
    if (hasApp) {
      const phone = u.pathname.replace(/\D/g, '');
      const text = u.searchParams.get('text') || '';
      url = 'whatsapp://send?' + (phone ? 'phone=' + phone + '&' : '') + 'text=' + encodeURIComponent(text);
    }
  }
  shell.openExternal(url).catch(() => {});
}

/* ---------- first run / settings window ---------- */
function openSetup() {
  if (setupWin && !setupWin.isDestroyed()) { setupWin.show(); setupWin.focus(); return; }
  setupWin = new BrowserWindow({
    width: 560, height: 680, resizable: true, title: 'הגדרת CRM', icon: ICON_ICO,
    autoHideMenuBar: true, backgroundColor: '#f4f6fb',
    webPreferences: { preload: path.join(__dirname, 'preload-local.js'), contextIsolation: true, nodeIntegration: false, sandbox: true }
  });
  setupWin.setMenu(null);
  setupWin.loadFile(path.join(__dirname, 'setup.html'));
  setupWin.webContents.setWindowOpenHandler(({ url }) => { openOutside(url); return { action: 'deny' }; });
  setupWin.webContents.on('will-navigate', (e, url) => { if (!url.startsWith('file:')) { e.preventDefault(); openOutside(url); } });
  setupWin.on('closed', () => {
    setupWin = null;
    if (!siteUrl()) { quitting = true; app.quit(); }   // closed before finishing the first setup
  });
}

ipcMain.handle('setup:get', () => ({
  site: siteUrl() || DEFAULT_SITE,
  defaultSite: DEFAULT_SITE,
  firstRun: !siteUrl(),
  version: app.getVersion()
}));

ipcMain.handle('setup:save', async (e, data) => {
  let site = String((data && data.site) || '').trim();
  let api = String((data && data.api) || '').trim();
  let k = String((data && data.k) || '').trim();
  // a full setup link (…/#api=…&k=…) may be pasted in the site box
  try {
    const u = new URL(site);
    const h = new URLSearchParams(u.hash.slice(1));
    if (h.get('api') && h.get('k')) { api = api || h.get('api'); k = k || h.get('k'); }
    u.hash = ''; u.search = '';
    site = u.toString();
  } catch (err) { return { ok: false, error: 'כתובת האתר לא תקינה. היא צריכה להתחיל ב-https://' }; }
  if (!isHttps(site)) return { ok: false, error: 'כתובת האתר צריכה להתחיל ב-https://' };
  if (!site.endsWith('/') && !/\.[a-z0-9]+$/i.test(new URL(site).pathname)) site += '/';
  if ((api || k) && !(api && k)) return { ok: false, error: 'כדי לחבר את המנוע צריך גם את כתובת המנוע וגם את קוד הגישה (או להשאיר את שניהם ריקים).' };
  if (api && !ENGINE_RE.test(api)) return { ok: false, error: 'כתובת המנוע צריכה להיראות כך: https://script.google.com/…/exec' };

  const changedSite = siteUrl() !== site;
  writeCfg({ site });
  let loadUrl = site;
  if (api && k) {
    // the site takes a new engine only when it has none saved, so clear what it saved before
    try { await session.defaultSession.clearStorageData({ origin: new URL(site).origin, storages: ['localstorage'] }); } catch (err) {}
    loadUrl = site + '#api=' + encodeURIComponent(api) + '&k=' + encodeURIComponent(k);
  }
  if (win && !win.isDestroyed()) {
    if (changedSite || api) win.loadURL(loadUrl).catch(() => {});
    win.show(); win.focus();
  } else {
    createMain(loadUrl);
    win.once('ready-to-show', () => { win.show(); win.focus(); });
  }
  if (setupWin && !setupWin.isDestroyed()) setupWin.close();
  buildTrayMenu();
  return { ok: true };
});

ipcMain.handle('app:show', () => { showMain(); });
ipcMain.handle('app:retry', () => { if (win && !win.isDestroyed()) win.loadURL(siteUrl()).catch(() => {}); });
ipcMain.handle('app:openExternal', (e, url) => { openOutside(url); });

/* ---------- permissions: notifications, microphone for meeting recordings ---------- */
function setPermissions() {
  const allowed = new Set(['notifications', 'media', 'clipboard-sanitized-write', 'fullscreen', 'openExternal']);
  const fromSite = (wc, origin) => {
    try { return sameSite(origin || (wc && wc.getURL()) || ''); } catch (e) { return false; }
  };
  session.defaultSession.setPermissionRequestHandler((wc, permission, cb, details) => {
    if (permission === 'openExternal') {
      let ok = false;
      try { ok = EXTERNAL_SCHEMES.has(new URL(details.externalURL).protocol); } catch (e) {}
      if (ok) openOutside(details.externalURL);
      return cb(false);   // we opened it ourselves (with the WhatsApp fix)
    }
    if (permission === 'media' && details.mediaTypes && details.mediaTypes.some(t => t !== 'audio')) return cb(false);
    cb(allowed.has(permission) && fromSite(wc, details && details.requestingUrl));
  });
  session.defaultSession.setPermissionCheckHandler((wc, permission, origin) => {
    return allowed.has(permission) && fromSite(wc, origin);
  });
}

/* ---------- tray ---------- */
function trayIcon() {
  let img = nativeImage.createFromPath(ICON_ICO);
  if (img.isEmpty()) img = nativeImage.createFromPath(ICON_PNG).resize({ width: 16, height: 16 });
  return img;
}
function buildTrayMenu() {
  if (!tray) return;
  let atLogin = false;
  try { atLogin = app.getLoginItemSettings().openAtLogin; } catch (e) {}
  const items = [
    { label: 'פתח את CRM', click: showMain },
    { label: 'רענן', click: () => { if (win && !win.isDestroyed()) { win.webContents.reload(); showMain(); } } },
    { type: 'separator' },
    { label: 'הפעלה עם Windows', type: 'checkbox', checked: atLogin, click: (mi) => setAtLogin(mi.checked) },
    { label: 'הגדרות חיבור…', click: openSetup },
    { label: 'בדיקת עדכונים', click: () => checkUpdates(true) }
  ];
  if (updateReady) items.push({ label: 'התקן עדכון והפעל מחדש', click: installUpdate });
  items.push({ type: 'separator' }, { label: 'יציאה', click: () => { quitting = true; app.quit(); } });
  tray.setContextMenu(Menu.buildFromTemplate(items));
}
function setAtLogin(on) {
  try { app.setLoginItemSettings({ openAtLogin: on, args: ['--hidden'] }); } catch (e) {}
  writeCfg({ atLoginChosen: true });
  buildTrayMenu();
}
function createTray() {
  tray = new Tray(trayIcon());
  tray.setToolTip('CRM');
  tray.on('click', showMain);
  tray.on('double-click', showMain);
  buildTrayMenu();
}

/* ---------- app menu (Hebrew) ---------- */
function buildAppMenu() {
  const t = [
    { label: 'קובץ', submenu: [
      { label: 'הגדרות חיבור…', click: openSetup },
      { label: 'בדיקת עדכונים', click: () => checkUpdates(true) },
      { type: 'separator' },
      { label: 'סגור לחלון ברקע', accelerator: 'CmdOrCtrl+W', click: () => win && win.hide() },
      { label: 'יציאה', accelerator: 'CmdOrCtrl+Q', click: () => { quitting = true; app.quit(); } }
    ] },
    { label: 'עריכה', submenu: [
      { role: 'undo', label: 'בטל' }, { role: 'redo', label: 'בצע שוב' }, { type: 'separator' },
      { role: 'cut', label: 'גזור' }, { role: 'copy', label: 'העתק' }, { role: 'paste', label: 'הדבק' },
      { role: 'selectAll', label: 'בחר הכול' }
    ] },
    { label: 'תצוגה', submenu: [
      { role: 'reload', label: 'רענן' },
      { role: 'forceReload', label: 'רענון מלא', accelerator: 'CmdOrCtrl+Shift+R' },
      { type: 'separator' },
      { role: 'zoomIn', label: 'הגדל', accelerator: 'CmdOrCtrl+=' },
      { role: 'zoomOut', label: 'הקטן' },
      { role: 'resetZoom', label: 'גודל רגיל' },
      { type: 'separator' },
      { role: 'togglefullscreen', label: 'מסך מלא' }
    ] },
    { label: 'עזרה', submenu: [
      { label: 'אודות', click: () => dialog.showMessageBox(win || undefined, {
        type: 'info', title: 'CRM', message: 'CRM למחשב', detail: 'גרסה ' + app.getVersion() +
          '\nהקלדה בקול בכל תיבה: Win+H', buttons: ['סגור'] }) }
    ] }
  ];
  Menu.setApplicationMenu(Menu.buildFromTemplate(t));
}

/* ---------- notifications from the app itself ---------- */
function notify(title, body, onClick) {
  if (!Notification.isSupported()) return;
  const n = new Notification({ title, body, icon: ICON_PNG });
  n.on('click', onClick || showMain);
  n.show();
}

/* ---------- updates from GitHub Releases ---------- */
let updater = null;
function setupUpdater() {
  if (!app.isPackaged) return;
  try { updater = require('electron-updater').autoUpdater; } catch (e) { return; }
  updater.autoDownload = true;
  updater.autoInstallOnAppQuit = true;
  updater.disableDifferentialDownload = true;
  updater.on('update-downloaded', (info) => {
    updateReady = true; buildTrayMenu();
    notify('יש גרסה חדשה של CRM', 'גרסה ' + info.version + ' מוכנה. לחץ כאן כדי להתקין עכשיו, או שהיא תותקן ביציאה הבאה.', installUpdate);
  });
  updater.on('error', () => {});
  setTimeout(() => checkUpdates(false), 20 * 1000);
  setInterval(() => checkUpdates(false), 6 * 60 * 60 * 1000);
}
async function checkUpdates(manual) {
  if (!updater) {
    if (manual) dialog.showMessageBox(win || undefined, { type: 'info', title: 'CRM', message: 'עדכונים נבדקים רק בגרסה המותקנת.', buttons: ['סגור'] });
    return;
  }
  try {
    const r = await updater.checkForUpdates();
    if (manual) {
      const newer = r && r.updateInfo && r.updateInfo.version !== app.getVersion();
      dialog.showMessageBox(win || undefined, { type: 'info', title: 'CRM',
        message: newer ? 'נמצאה גרסה ' + r.updateInfo.version + '. היא יורדת עכשיו ותודיע כשתהיה מוכנה.' : 'יש לך את הגרסה האחרונה (' + app.getVersion() + ').',
        buttons: ['סגור'] });
    }
  } catch (e) {
    if (manual) dialog.showMessageBox(win || undefined, { type: 'warning', title: 'CRM', message: 'לא הצלחתי לבדוק עדכונים כרגע. בדוק את החיבור לאינטרנט ונסה שוב.', buttons: ['סגור'] });
  }
}
function installUpdate() {
  if (!updater) return;
  quitting = true;
  setImmediate(() => updater.quitAndInstall(true, true));
}

/* ---------- start ---------- */
app.whenReady().then(() => {
  setPermissions();
  buildAppMenu();
  createTray();
  if (siteUrl()) createMain(); else openSetup();
  // first time after install: start with Windows (can be turned off from the tray)
  if (!readCfg().atLoginChosen && app.isPackaged) setAtLogin(true);
  setupUpdater();
});

app.on('before-quit', () => { quitting = true; saveBounds(); });
app.on('window-all-closed', () => { /* stay in the tray */ });
