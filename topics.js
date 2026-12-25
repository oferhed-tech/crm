/* The screen by people and topics. It is used when the engine knows topics (acScreen 'open'),
   and steps aside for the previous screen when the engine does not, so going back a version needs nothing here. */
'use strict';
const TP = { on: false, tab: 'people', f: 'פתוחים', q: '', key: '', view: 'topics', state: {}, late: {}, depts: [], groups: [], talk: {}, pending: {}, at: 0, thinking: false, left: 12, failed: '' };
const TP_PFX = typeof PFX === 'undefined' ? 'crm_' : PFX; // each address keeps its own
const TP_FLAG = TP_PFX + 'topics', TP_CACHE = TP_PFX + 'topics_cache_v2', TP_SEEN = TP_PFX + 'topics_seen';
const $t = id => document.getElementById(id);
const tpWide = () => innerWidth >= 900;
const tpStore = (k, v) => { try{ v === undefined ? localStorage.removeItem(k) : localStorage.setItem(k, v); }catch(e){} };
const tpRead = k => { try{ return JSON.parse(localStorage.getItem(k) || 'null'); }catch(e){ return null; } };
tpStore(TP_PFX + 'topics_cache_v1'); // the first version kept dates in a form that could not be read back
let TP_SAW = tpRead(TP_SEEN) || {};

/* ---------- loading ---------- */
const tpOldLoad = load, tpOldRender = render, tpOldGo = go, tpOldQueue = drawWaQueue;
const tpNoEngine = x => x && x.error && /unknown/i.test(x.error);
async function tpFetch(){
  try{ const d = await call('acScreen', 'open', {}); if(tpNoEngine(d)) return null; if(!d || !Array.isArray(d.items)) throw new Error((d && d.message) || 'אין תשובה מהמנוע'); return d; }
  catch(e){ if(/UNKNOWN_FUNCTION/.test(String(e.message || e))) return null; throw e; }
}
load = async function(){
  if(!DEMO_MODE && !CFG.api) return tpOldLoad();
  if(!DEMO_MODE && localStorage.getItem(TP_FLAG) !== '1'){ // first time: the known screen, and a look whether the engine has topics
    const old = tpOldLoad();
    try{ const d = await tpFetch(); await old.catch(() => {}); if(d){ tpTurn(true); tpApply(d); tpStore(TP_FLAG, '1'); } }catch(e){ if(TP.on){ tpTurn(false); console.error(e); tpOldLoad(); } }
    return;
  }
  tpTurn(true);
  const c = !TP.at && !DEMO_MODE && tpRead(TP_CACHE);
  let shown = false;
  if(c && c.api === CFG.api && Date.now() - c.at < 12 * 36e5) try{ tpApply(c.data, true); shown = true; }catch(e){ console.error(e); tpStore(TP_CACHE); } // a saved copy must never stop the screen from opening
  if(!shown && !TP.at) tpDraw();
  try{
    const d = await tpFetch();
    if(!d){ tpStore(TP_FLAG); tpTurn(false); return tpOldLoad(); }
    TP.failed = ''; tpApply(d);
  }catch(e){
    if(/UNAUTHORIZED|NOT_SET_UP/.test(String(e.message || e))){ tpStore(TP_CACHE); return; }
    TP.failed = String(e.message || e); tpDraw(); if(S.items.length) toast('לא הצלחתי לעדכן. מוצג מה שנטען קודם', 'נסה שוב', load, 5000);
  }
};
function tpTurn(on){ TP.on = on; document.body.classList.toggle('tp', on); const m = document.querySelector('meta[name=theme-color]'); if(m) m.content = on ? '#F4F7FC' : '#0c1b36'; }
function tpApply(d, cached){
  if(d.cfg && d.cfg.depts && d.cfg.depts.length) DEPTS = d.cfg.depts;
  if(d.cfg) MGR = { src: ['מנהל', String(d.cfg.managerSource || '').trim()].filter(Boolean), name: String(d.cfg.managerName || '').trim(), phones: (d.cfg.managerPhones || []).map(p => String(p).replace(/\D/g, '').slice(-9)) };
  const cur = S.cur && S.cur.id;
  S.items = d.items.filter(i => !isNR(i) && !staleMeeting(i)); S.templates = d.templates || [];
  Object.entries(TP.pending).forEach(([id, p]) => { const i = S.items.find(x => x.id === id); if(i) Object.assign(i, p); }); // what is still being saved stays as shown
  TP.state = d.state || {}; TP.late = d.late || {}; TP.depts = d.depts || []; TP.groups = d.groups || []; WA_Q = d.queue || [];
  if(cached){ TP.cached = true; return tpDraw(); }
  TP.cached = false; TP.at = Date.now();
  if(!DEMO_MODE) tpStore(TP_CACHE, JSON.stringify({ at: Date.now(), api: CFG.api, data: { ...d, items: d.items.filter(i => !isDone(i) && !isNR(i)) } }, (k, v) => k[0] === '_' ? undefined : v));
  if(cur){ S.cur = S.items.find(i => i.id === cur) || S.cur; }
  tpDraw(); checkDue();
  if(!OPENED_FROM_LINK && OPEN_ID){ const i = S.items.find(x => x.id === OPEN_ID); if(i){ OPENED_FROM_LINK = true; isEvent(i) ? openItem(i.id) : tpGo(tpKey(i)); } }
  if(TP.key && TP.view === 'talk' && !DEMO_MODE) tpTalkLoad(true);
  setTimeout(tpThink, 400);
}
/* the state of whoever changed is prepared in the background, a few people at a time */
async function tpThink(){
  if(TP.thinking || TP.left <= 0 || !TP.on) return;
  if(!Object.values(TP.state).some(s => s.old)){ if(!TP.grouped){ TP.grouped = true; call('acScreen', 'groups', {}).then(r => { if(r && r.groups){ TP.groups = r.groups; tpDraw(); } }).catch(() => {}); } return; }
  TP.thinking = true; TP.left--;
  let more = false;
  try{ const r = await call('acScreen', 'think', {}); if(r && r.data){ tpApply(r.data); more = r.more > 0; } }catch(e){}
  TP.thinking = false; tpMark();
  if(more) setTimeout(tpThink, 600); else if(TP.left > 0 && !TP.grouped) { TP.left = 0; TP.grouped = true; call('acScreen', 'groups', {}).then(r => { if(r && r.groups){ TP.groups = r.groups; tpDraw(); } }).catch(() => {}); }
}
document.addEventListener('visibilitychange', () => { if(TP.on && !document.hidden && TP.at && Date.now() - TP.at > 6e4){ TP.left = 12; load(); } });

/* ---------- people ---------- */
const tpKey = i => i.pk || (digits(phoneOf(i)).slice(-9) || (i.name ? 'n:' + i.name : 'id:' + i.id));
const tpOpen = p => p.items.filter(i => !isDone(i));
const tpS = i => (TP.state[tpKey(i)] || { topics: {} }).topics[i.id] || {};
const tpTitle = i => tpS(i).title || String(i.summary || i.lastMsg || 'בלי תיאור').replace(/^[📧✉️\s]+/u, '').split('\n')[0].slice(0, 70);
const tpC = n => `style="--c:var(--t${((n % 4) + 4) % 4})"`;
const tpNew = i => { const t = +(lastTouch(i) || 0); return !isDone(i) && (TP_SAW[i.id] ? t > TP_SAW[i.id] : (i.status || 'חדש').trim() === 'חדש'); };
const tpClose = i => { const s = tpS(i); return !isDone(i) && s.next === 'סגירה' && !s.choice; };
function tpPeople(){
  const o = {};
  S.items.filter(i => !isEvent(i)).forEach(i => { const k = tpKey(i); (o[k] = o[k] || { key: k, items: [] }).items.push(i); });
  return Object.values(o).map(p => {
    p.items.sort((a, b) => (cachedDate(a, 'opened', '_openedDate') || 0) - (cachedDate(b, 'opened', '_openedDate') || 0) || a.row - b.row);
    p.at = Math.max(...p.items.map(i => +(lastTouch(i) || 0)));
    p.name = (p.items.find(i => i.name) || {}).name || phoneOf(p.items[0]) || 'ללא שם'; p.phone = p.items.map(phoneOf).find(Boolean) || ''; p.email = p.items.map(i => i.email).find(Boolean) || '';
    return p;
  }).sort((a, b) => b.at - a.at);
}
const TP_F = {
  'פתוחים': p => tpOpen(p).length, 'חדשים': p => p.items.some(tpNew), 'דחופים': p => tpOpen(p).some(isUrgent), 'אפשר לסגור': p => p.items.some(tpClose),
  'מחכים למחלקה': p => tpOpen(p).some(i => { const h = handOf(i); return h && h.sent && !h.answered; }), 'שבוע בלי טיפול': p => p.items.some(isStale),
  'וואטסאפ': p => tpOpen(p).some(i => chanOf(i) === 'וואטסאפ'), 'מייל': p => tpOpen(p).some(i => chanOf(i) === 'מייל'), 'שיחות': p => tpOpen(p).some(i => chanOf(i) === 'שיחות'),
  '⭐ המנהל': p => tpOpen(p).some(isEli), 'טופלו': p => p.items.some(isDone)
};
function tpPill(i){
  if(isDone(i)) return ['טופל', 'done'];
  if(tpClose(i)) return ['אפשר לסגור?', 'done'];
  if(isUrgent(i)) return ['דחוף', 'urg'];
  const h = handOf(i);
  if(h && !h.answered) return h.sent ? [TP.late[i.id] ? 'אין תשובה ' + TP.late[i.id] + ' ימים' : 'אצל ' + h.dept, 'wait'] : ['לשלוח ל' + h.dept, 'wait'];
  return [i.status || 'חדש', i.status === 'ממתין' ? 'wait' : ''];
}
const tpPillH = i => { const p = tpPill(i); return `<em class="tp-st ${p[1]}">${esc(p[0])}</em>`; };
function tpWhen(ms){ if(!ms) return ''; const d = new Date(ms), t = new Date(); t.setHours(0,0,0,0); return d >= t ? pad(d.getHours()) + ':' + pad(d.getMinutes()) : d >= t - 864e5 ? 'אתמול' : d.getDate() + '/' + (d.getMonth() + 1); }
const tpIni = n => String(n).replace(/[^\p{L}\s]/gu, '').trim().split(/\s+/).map(w => w[0] || '').slice(0, 2).join('') || '#';
const tpN = (n, one, many) => n === 1 ? one : n + ' ' + many;

/* ---------- drawing ---------- */
const tpHost = document.createElement('div'); tpHost.id = 'tpApp';
tpHost.innerHTML = '<div class="tp-wrap"><div class="tp-list" id="tpL"></div><div class="tp-person" id="tpP"></div></div><nav class="tp-nav" id="tpN"></nav>';
document.body.insertBefore(tpHost, $t('detail'));
const tpSheetEl = document.createElement('div'); tpSheetEl.className = 'sheet'; tpSheetEl.id = 'tpSheet'; tpSheetEl.innerHTML = '<div class="box tp-box" id="tpB" role="dialog" aria-modal="true"></div>';
tpSheetEl.onclick = e => { if(e.target === tpSheetEl) closeSheet('tpSheet'); }; document.body.appendChild(tpSheetEl);
addEventListener('keydown', e => { if(e.key === 'Escape') closeSheet('tpSheet'); });
function tpSheet(h){ $t('toast').classList.remove('show'); $t('tpB').innerHTML = h; tpSheetEl.classList.add('open'); $t('tpB').scrollTop = 0; }

const TP_NAV = [['people','אנשים','<circle cx="9" cy="8" r="3.5"/><path d="M2.5 20c0-3.6 2.9-6 6.5-6s6.5 2.4 6.5 6M16 4.8a3.5 3.5 0 0 1 0 6.4M18 14.4c2.1.9 3.5 2.9 3.5 5.6"/>'],['cal','יומן','<rect x="3.5" y="5" width="17" height="15.5" rx="3"/><path d="M3.5 10h17M8 3v4M16 3v4"/>'],['send','לשליחה','<path d="M20.5 3.5 10 14M20.5 3.5 14 20.5 10 14 3.5 10z"/>'],['dept','מחלקות','<path d="M4 20.500V5.500A1.500 1.500 0 0 1 5.500 4h7A1.500 1.500 0 0 1 14 5.500v15M14 10h4.500a1.500 1.500 0 0 1 1.500 1.500v9M2.500 20.500h19M7.500 8h3M7.500 12h3M7.500 16h3"/>']];
render = function(){ TP.on ? tpDraw() : tpOldRender(); };
drawWaQueue = function(){ TP.on ? tpDraw() : tpOldQueue(); };
go = function(tab){ if(!TP.on) return tpOldGo(tab); if(S.cur) closeItem(); tpTab(tab === 'agenda' ? 'cal' : 'people'); };
function tpTab(t){ TP.tab = t; document.body.classList.remove('tp-in-person'); if(!tpWide()) TP.key = ''; tpDraw(); scrollTo(0, 0); }
function tpDraw(){
  if(!TP.on) return;
  document.body.classList.toggle('tp-solo', TP.tab !== 'people');
  const today = new Date(); today.setHours(24,0,0,0);
  const badge = { cal: S.items.filter(i => isEvent(i) && !isDone(i) && whenOf(i) && whenOf(i) < today).length, send: WA_Q.length };
  $t('tpN').innerHTML = TP_NAV.map(([k,t,g]) => `<button class="${TP.tab===k?'on':''}" ${TP.tab===k?'aria-current="page"':''} onclick="tpTab('${k}')"><svg viewBox="0 0 24 24" aria-hidden="true">${g}</svg>${t}${badge[k]?`<em>${badge[k]}</em>`:''}</button>`).join('');
  ({ people: tpList, cal: tpCal, send: tpSend, dept: tpDept })[TP.tab]();
  if(TP.tab === 'people') tpPerson();
}
const tpTools = '<div class="tp-top"><button class="tp-b main" onclick="openNew()">חדש</button><button class="tp-b" onclick="tpMore()">עוד</button></div>';
function tpMark(){ const e = $t('tpMark'); if(e) e.textContent = tpNote(); }
function tpNote(){ return TP.failed && !S.items.length ? 'לא הצלחתי לטעון. ' + TP.failed : !TP.at && !TP.cached ? 'טוען…' : TP.cached ? 'מעדכן…' : TP.thinking ? 'מכין את הצעד הבא…' : ''; }
function tpList(){
  const all = tpPeople(), op = all.filter(p => tpOpen(p).length), n = op.reduce((a, p) => a + tpOpen(p).length, 0);
  if(!$t('tpQ')){
    $t('tpL').innerHTML = `<div class="tp-head"><h1 id="tpH"></h1><p id="tpMark" role="status"></p>${tpTools}<input class="tp-in" id="tpQ" type="search" placeholder="חיפוש שם, טלפון או נושא" aria-label="חיפוש שם, טלפון או נושא"></div><div class="tp-chips" id="tpF"></div><div id="tpG"></div><div id="tpR"></div>`;
    $t('tpQ').value = TP.q; $t('tpQ').oninput = e => { TP.q = e.target.value; tpRows(); };
  }
  $t('tpH').innerHTML = `${tpN(op.length, 'אדם אחד מחכה', 'אנשים מחכים')}<b>${tpN(n, 'נושא פתוח אחד', 'נושאים פתוחים')}</b>`; tpMark();
  $t('tpG').innerHTML = TP.groups.map((g, k) => `<button class="tp-p" onclick="tpGroup(${k})"><div class="tp-row"><span class="tp-nm">${esc(g.title)}<small>אותה תקלה אצל ${g.ids.length} אנשים</small></span><span class="tp-st">עדכון לכולם</span></div></button>`).join('');
  tpRows(all);
}
function tpRows(all){
  all = all || tpPeople();
  const chips = Object.keys(TP_F).map(k => [k, all.filter(TP_F[k]).length]).filter(([k, c]) => c || k === 'פתוחים' || k === TP.f || (k === '⭐ המנהל' && hasMgr()));
  $t('tpF').innerHTML = chips.map(([k, c]) => `<button class="tp-chip ${TP.f===k?'on':''}" aria-pressed="${TP.f===k}" onclick="TP.f='${k}';tpRows()">${k === '⭐ המנהל' ? '⭐ ' + esc((MGR.name || 'מנהל').split(' ')[0]) : k}${k === 'פתוחים' ? '' : ' ' + c}</button>`).join('');
  const q = TP.q.trim().toLowerCase(), qd = q.replace(/\D/g, '');
  const rows = all.filter(p => q ? (p.name + ' ' + p.items.map(i => searchText(i) + ' ' + tpTitle(i)).join(' ')).toLowerCase().includes(q) || (qd.length > 3 && digits(p.phone).includes(qd.replace(/^0/, ''))) : TP_F[TP.f](p));
  const lim = TP.lim || 60;
  $t('tpR').innerHTML = (rows.slice(0, lim).map(p => { const show = TP.f === 'טופלו' || (q && !tpOpen(p).length) ? p.items : tpOpen(p), ch = [...new Set(show.map(chanOf))].join(', ');
    return `<button class="tp-p ${TP.key===p.key?'sel':''}" onclick="tpGo('${jsq(p.key)}')"><div class="tp-row"><span class="tp-av" aria-hidden="true">${esc(tpIni(p.name))}</span><span class="tp-nm">${p.items.some(tpNew)?'<span class="tp-new" title="הודעה חדשה"></span>':''}${esc(p.name)}<small>${esc(ch)}</small></span><span class="tp-tm">${tpWhen(p.at)}</span></div>${show.map(i => `<div class="tp-strand" ${tpC(p.items.indexOf(i))}><i></i><span>${esc(tpTitle(i))}</span>${tpPillH(i)}</div>`).join('')}</button>`; }).join('')
    || `<div class="tp-empty">${TP.at || TP.cached ? 'אין כאן אף אחד כרגע' : TP.failed ? '<button class="tp-b main" onclick="load()">נסה שוב</button>' : 'טוען…'}</div>`) + (rows.length > lim ? `<div style="padding:0 14px"><button class="tp-b" style="width:100%" onclick="TP.lim=${lim+60};tpRows()">הצג עוד ${rows.length-lim}</button></div>` : '');
}
function tpGo(k){
  TP.key = k; TP.view = 'topics';
  const p = tpPeople().find(x => x.key === k);
  if(p){ p.items.forEach(i => { TP_SAW[i.id] = +(lastTouch(i) || 1); }); const ids = new Set(S.items.map(i => i.id)); Object.keys(TP_SAW).forEach(id => { if(!ids.has(id)) delete TP_SAW[id]; }); tpStore(TP_SEEN, JSON.stringify(TP_SAW)); }
  if(TP.tab !== 'people') TP.tab = 'people';
  if(!tpWide()){ if(!document.body.classList.contains('tp-in-person')){ TP.scroll = scrollY; history.pushState({ tp: 1 }, ''); } document.body.classList.add('tp-in-person'); }
  tpDraw(); if(!tpWide()) scrollTo(0, 0);
}
function tpBack(){ history.back(); }
onpopstate = () => { if(S.cur) return closeItem(); if(TP.on && document.body.classList.contains('tp-in-person')){ document.body.classList.remove('tp-in-person'); TP.key = ''; tpDraw(); scrollTo(0, TP.scroll || 0); } };

/* ---------- one person ---------- */
function tpPerson(){
  const el = $t('tpP'), p = tpPeople().find(x => x.key === TP.key);
  if(!p){ el.innerHTML = tpWide() ? '<div class="tp-empty">בחר אדם מהרשימה</div>' : ''; if(TP.key && !tpWide()){ TP.key = ''; document.body.classList.remove('tp-in-person'); } return; }
  const n = tpOpen(p).length, st = TP.state[p.key] || {}, d = digits(p.phone);
  el.innerHTML = `<div class="tp-ph"><button class="tp-ic tp-back" onclick="tpBack()">חזרה</button><b>${esc(p.name)}<small>${n ? tpN(n, 'נושא פתוח אחד', 'נושאים פתוחים') : 'הכול טופל'}</small></b>${d ? `<a class="tp-ic" href="tel:+${esc(d)}">חייג</a>` : ''}</div>
  <div class="tp-now"><h3>מה קורה עכשיו</h3><p>${esc(!n ? 'כל הנושאים טופלו.' : st.now || (TP.thinking || st.old ? 'מכין סיכום…' : tpTitle(tpOpen(p)[0])))}</p></div>
  <div class="tp-seg"><button class="${TP.view==='topics'?'on':''}" onclick="tpView('topics')">נושאים</button><button class="${TP.view==='talk'?'on':''}" onclick="tpView('talk')">השיחה</button></div><div id="tpV"></div>`;
  $t('tpV').innerHTML = TP.view === 'talk' ? tpTalkH(p) : p.items.map((i, k) => [i, k]).sort((a, b) => isDone(a[0]) - isDone(b[0])).map(([i, k]) => tpCard(i, k)).join('');
}
function tpView(v){ TP.view = v; tpPerson(); if(v === 'talk') tpTalkLoad(); }
function tpCard(i, k){
  const s = tpS(i), id = jsq(i.id), h = handOf(i), more = `<button class="tp-b" onclick="openItem('${id}')">פרטים</button>`;
  const about = String(i.summary || i.lastMsg || '').trim(), title = tpTitle(i);
  let next = s.step || (i.task || '').split('\n')[0], main = `<button class="tp-b main" onclick="tpReply('${id}')">${s.next === 'פרטים' ? 'בקש פרטים' : 'השב'}</button>`, extra = '';
  if(h && !h.answered){
    if(!h.sent){ next = 'לשלוח את ההודעה שהוכנה למחלקת ' + h.dept; extra = `<button class="tp-b ok" onclick="handMark('${id}','transferred')">שלחתי למחלקה</button>`; }
    else { next = TP.late[i.id] ? 'להזכיר למחלקת ' + h.dept + ', עברו ' + TP.late[i.id] + ' ימים' : 'מחכים לתשובה ממחלקת ' + h.dept; extra = (TP.late[i.id] ? `<button class="tp-b main" onclick="tpNudge('${id}')">הזכר למחלקה</button>` : '') + `<button class="tp-b" onclick="handMark('${id}','answered')">התקבלה תשובה</button>`; if(TP.late[i.id]) main = main.replace(' main', ''); }
  }
  const body = isDone(i) ? `<div class="tp-bs"><button class="tp-b" onclick="tpStatus('${id}','בטיפול')">פתח מחדש</button>${more}</div>`
    : tpClose(i) ? `<div class="tp-prop"><b>נראה שזה טופל</b>${esc(s.quote ? 'נכתב: "' + s.quote + '"' : s.why || s.state)}<div class="tp-bs"><button class="tp-b ok" onclick="tpChoose('${id}','סגירה')">סגור נושא</button><button class="tp-b" onclick="tpChoose('${id}','לא נכון')">עוד לא</button></div></div><div class="tp-bs"><button class="tp-b" onclick="tpReply('${id}')">השב</button>${more}</div>`
    : `${next ? `<p class="tp-next"><b>הצעד הבא:</b> ${esc(next)}</p>` : ''}${s.next === 'פרטים' && s.missing ? `<p class="tp-next"><b>חסר:</b> ${esc(s.missing)}</p>` : ''}<div class="tp-bs">${extra}${main}<button class="tp-b" onclick="openTransfer('${id}')">העבר</button><button class="tp-b" onclick="tpStatus('${id}','טופל')">טופל</button>${more}</div>`;
  return `<div class="tp-t ${isDone(i)?'closed':''}" ${tpC(k)}><div class="tp-tt"><b>${esc(title)}</b>${tpPillH(i)}</div>${about && about.replace(/\s+/g,' ').slice(0, 60) !== title.slice(0, 60) ? `<p>${esc(about.slice(0, 400))}</p>` : ''}${s.state && s.state !== about && !isDone(i) && !tpClose(i) ? `<p>${esc(s.state)}</p>` : ''}${body}</div>`;
}

/* ---------- saving: shown at once, stored behind ---------- */
function tpSave(id, fields, note, msg, undo){
  const i = S.items.find(x => x.id === id); if(!i) return;
  const was = {}; Object.keys(fields).forEach(k => { was[k] = i[k] === undefined ? '' : i[k]; });
  Object.assign(i, fields); TP.pending[id] = { ...TP.pending[id], ...fields };
  tpDraw(); if(msg) toast(msg, undo ? 'בטל' : '', undo || null, undo ? 6000 : 2200);
  const clear = () => { const p = TP.pending[id]; if(p){ Object.keys(fields).forEach(k => { if(p[k] === fields[k]) delete p[k]; }); if(!Object.keys(p).length) delete TP.pending[id]; } };
  return call('updateItem', id, i.row, fields, note || '').then(u => { clear(); if(u) Object.assign(i, u, TP.pending[id] || {}); }).catch(e => {
    clear(); Object.keys(was).forEach(k => { if(i[k] === fields[k]) i[k] = was[k]; }); tpDraw();
    /NOT_FOUND/.test(String(e.message || e)) ? toast('הנושא כבר עבר לארכיון') : toast('לא נשמר', 'נסה שוב', () => tpSave(id, fields, note, msg, undo), 8000);
  });
}
function tpStatus(id, s){
  const i = S.items.find(x => x.id === id), was = (i && i.status) || 'חדש';
  tpSave(id, { status: s }, 'סטטוס: ' + s, s === 'טופל' ? '"' + tpTitle(i) + '" נסגר' : 'הנושא נפתח', () => tpSave(id, { status: was }, 'סטטוס: ' + was, 'הוחזר'));
}
function tpChoose(id, choice){
  const i = S.items.find(x => x.id === id), s = tpS(i); s.choice = choice;
  call('acScreen', 'chose', { id, choice }).catch(() => {});
  choice === 'סגירה' ? tpStatus(id, 'טופל') : tpDraw();
}
function tpOut(url){ IS_ANDROID || /^mailto:/.test(url) ? (location.href = url) : window.open(url, '_blank'); }

/* ---------- prepared reply ---------- */
function tpReply(id){
  const i = S.items.find(x => x.id === id), s = tpS(i), p = tpPeople().find(x => x.key === tpKey(i)) || {}, d = digits(phoneOf(i) || p.phone), mail = !d && (i.email || p.email);
  tpSheet(`<h2>${s.next === 'פרטים' ? 'בקשת פרטים' : 'תשובה'} אל ${esc(p.name || displayName(i))}</h2><p>${esc(tpTitle(i))}</p><textarea class="tp-in" id="tpText" rows="6" aria-label="נוסח ההודעה">${esc(s.text || i.draft)}</textarea>
  ${S.templates.length ? `<div class="tp-chips" style="padding:10px 0 0">${S.templates.map((t, k) => `<button class="tp-chip" onclick="tpTpl(${k},'${jsq(id)}')">${esc(t.topic)}</button>`).join('')}</div>` : ''}
  <div class="tp-bs"><button class="tp-b main" onclick="tpSendReply('${jsq(id)}')">${mail ? 'פתח במייל' : 'פתח בוואטסאפ'}</button><button class="tp-b" onclick="tpDraftSave('${jsq(id)}')">שמור טיוטה</button><button class="tp-b" onclick="closeSheet('tpSheet')">בטל</button></div>${mail && !d ? '' : d ? '' : '<p style="margin-top:8px">אין מספר טלפון, ולכן בוחרים איש קשר בשלב הבא.</p>'}`);
}
function tpTpl(k, id){ const i = S.items.find(x => x.id === id); $t('tpText').value = String(S.templates[k].text || '').replace(/\{שם\}/g, firstName(i)); }
function tpDraftSave(id){ tpSave(id, { draft: $t('tpText').value }, '', 'הטיוטה נשמרה'); closeSheet('tpSheet'); }
function tpSendReply(id){
  const i = S.items.find(x => x.id === id), p = tpPeople().find(x => x.key === tpKey(i)) || {}, text = $t('tpText').value.trim(), d = digits(phoneOf(i) || p.phone), mail = !d && (i.email || p.email);
  if(!text) return toast('ההודעה ריקה');
  closeSheet('tpSheet');
  if(!d && !mail){ tpSave(id, { draft: text }, ''); return openWa(i.name, text); }
  tpSave(id, { draft: text }, mail ? 'נפתח מייל עם תשובה' : 'נפתח וואטסאפ עם תשובה');
  tpOut(mail ? 'mailto:' + encodeURIComponent(mail) + '?subject=' + encodeURIComponent('בעניין ' + tpTitle(i)) + '&body=' + encodeURIComponent(text) : waUrl(d, text));
}
async function tpNudge(id){
  tpSheet('<h2>תזכורת למחלקה</h2><p>מכין…</p>');
  let r; try{ r = await call('acScreen', 'nudge', { id }); }catch(e){ r = { error: 1, message: 'לא הצלחתי להכין. נסה שוב' }; }
  if(!r || r.error) return tpSheet(`<h2>תזכורת למחלקה</h2><p>${esc((r && r.message) || 'לא הצלחתי להכין')}</p><div class="tp-bs"><button class="tp-b main" onclick="closeSheet('tpSheet');tpTab('dept')">למסך המחלקות</button><button class="tp-b" onclick="closeSheet('tpSheet')">סגור</button></div>`);
  tpSheet(`<h2>תזכורת אל ${esc(r.to)}</h2><textarea class="tp-in" id="tpText" rows="7" aria-label="נוסח התזכורת">${esc(r.text)}</textarea><div class="tp-bs"><button class="tp-b main" id="tpNg">${r.mail ? 'פתח במייל' : 'פתח בוואטסאפ'}</button><button class="tp-b" onclick="closeSheet('tpSheet')">בטל</button></div>`);
  $t('tpNg').onclick = () => { const t = $t('tpText').value; closeSheet('tpSheet'); tpSave(id, {}, 'נפתחה תזכורת למחלקה'); tpOut(r.mail ? 'mailto:' + encodeURIComponent(r.address) + '?subject=' + encodeURIComponent(r.subject) + '&body=' + encodeURIComponent(t) : waUrl(digits(r.address), t)); };
}

/* ---------- the conversation ---------- */
async function tpTalkLoad(quiet){
  const k = TP.key; if(!k) return;
  try{ const p = tpPeople().find(x => x.key === k) || {}, r = await call('acScreen', 'talk', { key: k, name: p.name, phone: p.phone }); if(!r || r.error) throw new Error(r && r.message); TP.talk[k] = r; }
  catch(e){ if(!quiet && !TP.talk[k]) TP.talk[k] = { bad: true, talk: [], history: [] }; }
  if(TP.key === k && TP.view === 'talk') tpPerson();
}
function tpTalkH(p){
  const r = TP.talk[p.key]; if(!r) return '<div class="tp-empty">טוען את השיחה…</div>';
  if(r.bad) return `<div class="tp-empty">השיחה לא נטענה<div class="tp-bs"><button class="tp-b" onclick="delete TP.talk[TP.key];tpView('talk')">נסה שוב</button></div></div>`;
  let day = '', out = '';
  r.talk.forEach((m, n) => {
    const d = new Date(m.at), s = d.toDateString(), k = p.items.findIndex(i => i.id === m.id);
    if(s !== day){ day = s; out += `<div class="tp-day">${tpWhen(m.at).includes(':') ? 'היום' : tpWhen(m.at)}</div>`; }
    out += `<div class="tp-m ${m.out?'out':''}"><button class="tp-bub" ${k < 0 ? 'style="--c:#9AA7BF"' : tpC(k)} onclick="tpMoveAsk(${n})">${esc(m.text)}<small><b>${k < 0 ? 'נושא קודם' : esc(tpTitle(p.items[k]).slice(0, 34))}</b><span>${pad(d.getHours())}:${pad(d.getMinutes())}</span></small></button></div>`;
  });
  return (r.talk.length ? '<div class="tp-day">לחיצה על הודעה מעבירה אותה לנושא אחר</div>' + out : '<div class="tp-empty">עוד אין הודעות בשיחה</div>')
    + (r.history.length ? `<div class="tp-day">נושאים קודמים</div>` + r.history.map(h => `<div class="tp-t closed" style="--c:#9AA7BF"><div class="tp-tt"><b>${esc(h.summary || h.id)}</b><em class="tp-st done">${esc(h.status || '')}</em></div><p class="tp-next">${esc(String(h.opened || '').slice(0, 10))} ${esc(h.dept || '')}</p></div>`).join('') : '');
}
function tpMoveAsk(n){
  const p = tpPeople().find(x => x.key === TP.key), m = TP.talk[TP.key].talk[n];
  if(m.kind === 'רישום') return toast('זה רישום של הטיפול, ולא הודעה');
  tpSheet(`<h2>לאיזה נושא זה שייך?</h2><p>${esc(m.text.slice(0, 200))}</p>` + p.items.filter(i => !isDone(i) || i.id === m.id).map(i => `<button class="tp-opt" onclick="tpMove(${n},'${jsq(i.id)}')">${esc(tpTitle(i))}${i.id === m.id ? '<small>הנושא הנוכחי</small>' : ''}</button>`).join('') + `<button class="tp-opt" onclick="tpMove(${n},'new')">נושא חדש</button><div class="tp-bs"><button class="tp-b" onclick="closeSheet('tpSheet')">בטל</button></div>`);
}
async function tpMove(n, to){
  const m = TP.talk[TP.key].talk[n], was = m.id; closeSheet('tpSheet'); if(to === was) return;
  if(to !== 'new'){ m.id = to; tpPerson(); }
  toast(to === 'new' ? 'פותח נושא חדש…' : 'ההודעה עברה', '', null, 5000);
  try{ const r = await call('acScreen', 'move', { ...m, id: was, to }); if(r.error) throw new Error(r.message); m.id = r.id; TP.left = Math.max(TP.left, 2); tpApply(r.data); if(to === 'new') toast('נפתח נושא חדש'); tpTalkLoad(true); }
  catch(e){ m.id = was; tpPerson(); toast('לא הועבר. ' + (e.message || '')); }
}

/* ---------- diary, messages to send, the same fault ---------- */
function tpCal(){
  $t('tpL').innerHTML = `<div class="tp-head"><h1>יומן</h1></div><div id="tpCal"></div>`;
  renderAgenda($t('tpCal'), S.items.filter(i => isEvent(i) && !isDone(i)));
}
function tpSend(){
  $t('tpL').innerHTML = `<div class="tp-head"><h1>לשליחה</h1><p>${WA_Q.length ? 'הודעות מוכנות. אתה לוחץ שליחה' : 'אין הודעות שמחכות'}</p><div class="tp-top"><button class="tp-b" onclick="openWa()">הודעה לאיש קשר</button></div></div>` + WA_Q.map((m, k) => { const d = digits(m.phone);
    return `<div class="tp-t" ${tpC(k)}><div class="tp-tt"><b>אל ${esc(m.name || m.phone || '?')}</b></div><p style="white-space:pre-wrap">${esc(m.text)}</p><div class="tp-bs">${d ? `<a class="tp-b main" target="_blank" rel="noopener" href="${waUrl(d, m.text)}" onclick="setTimeout(()=>waQDone(${+m.row},false),300)">פתח בוואטסאפ</a>` : `<button class="tp-b main" onclick="waQPick(${k})">בחר למי לשלוח</button>`}<button class="tp-b" onclick="waQDone(${+m.row},true)">לא לשלוח</button></div></div>`; }).join('');
}
function tpGroup(k){
  const g = TP.groups[k], l = g.ids.map(id => S.items.find(i => i.id === id)).filter(Boolean);
  tpSheet(`<h2>${esc(g.title)}</h2><p>${l.map(i => esc(displayName(i))).join(', ')}</p><textarea class="tp-in" id="tpText" rows="5" aria-label="הודעה לכולם">שלום {שם}, רציתי לעדכן בעניין ${esc(g.title)}: </textarea><p style="margin-top:6px">במקום {שם} ייכנס השם של כל אחד. ההודעות יחכו בלשונית "לשליחה", ואתה שולח כל אחת.</p><div class="tp-bs"><button class="tp-b main" onclick="tpGroupQ(${k},this)">הכן הודעה לכל אחד</button><button class="tp-b" onclick="tpGroupClose(${k})">סגור את הנושא אצל כולם</button><button class="tp-b" onclick="closeSheet('tpSheet')">בטל</button></div>`);
}
async function tpGroupQ(k, b){
  const text = $t('tpText').value.trim(), l = TP.groups[k].ids.map(id => S.items.find(i => i.id === id)).filter(Boolean); if(!text) return toast('ההודעה ריקה');
  b.disabled = true;
  try{ const r = await call('acScreen', 'queue', { list: l.map(i => ({ name: i.name, phone: phoneOf(i), text: text.replace(/ ?\{שם\}/g, firstName(i) ? ' ' + firstName(i) : '') })) }); if(r.error) throw new Error(r.message); WA_Q = r.queue || []; closeSheet('tpSheet'); tpTab('send'); }
  catch(e){ b.disabled = false; toast('לא הוכן. ' + (e.message || 'נסה שוב')); }
}
function tpGroupClose(k){
  const l = TP.groups[k].ids.map(id => S.items.find(i => i.id === id)).filter(i => i && !isDone(i)), was = l.map(i => i.status || 'חדש'); closeSheet('tpSheet'); TP.groups.splice(k, 1);
  l.forEach(i => tpSave(i.id, { status: 'טופל' }, 'סטטוס: טופל'));
  toast('הנושא נסגר אצל ' + l.length + ' אנשים', 'בטל', () => { l.forEach((i, n) => tpSave(i.id, { status: was[n] }, 'סטטוס: ' + was[n])); toast('הוחזר'); }, 6000);
}
function tpMore(){
  const b = (t, s, f) => `<button class="tp-opt" onclick="closeSheet('tpSheet');${f}">${t}<small>${s}</small></button>`;
  tpSheet('<h2>עוד</h2>' + b('רענון', 'טעינה מחדש של הכול', 'TP.left=12;load()') + b('דוח מצב', 'כמה פתוחים, דחופים ותקועים', 'openReports()') + b('וואטסאפ לאיש קשר', 'גם למי שאין לו נושא', 'openWa()') + b('הגדרות חיבור', 'כתובת המנוע וחיבור מכשיר נוסף', 'showSetup()'));
}

/* ---------- departments ---------- */
function tpDept(){
  $t('tpL').innerHTML = `<div class="tp-head"><h1>מחלקות</h1><p>לכאן מעבירים נושאים. לחיצה על מחלקה פותחת אותה לעריכה</p><div class="tp-top"><button class="tp-b main" onclick="tpEdit(-1)">הוסף מחלקה</button></div></div>` + TP.depts.map((d, k) => `<button class="tp-p" onclick="tpEdit(${k})"><div class="tp-row"><span class="tp-nm">${esc(d.dept)}<small>${esc([d.name, d.email].filter(Boolean).join(', ')) || 'אין איש קשר'}</small></span>${d.phone ? `<span class="tp-tm" dir="ltr">${esc(d.phone)}</span>` : ''}${d.phone || d.email ? '' : '<span class="tp-st wait">חסר טלפון</span>'}</div></button>`).join('');
}
function tpEdit(k){
  const d = TP.depts[k] || {}, f = (id, t, y, v) => `<label class="tp-fl">${t}<input class="tp-in" id="tpD${id}" type="${y}" ${y === 'text' ? '' : 'dir="ltr" style="text-align:right"'} value="${esc(v)}"></label>`;
  tpSheet(`<h2>${k < 0 ? 'מחלקה חדשה' : 'עריכת מחלקה'}</h2>${f('d', 'שם המחלקה', 'text', d.dept)}${f('n', 'איש קשר', 'text', d.name)}${f('p', 'טלפון', 'tel', d.phone)}${f('e', 'מייל', 'email', d.email)}<div class="tp-bs"><button class="tp-b main" onclick="tpDeptSave(${k},this)">שמור</button>${k < 0 ? '' : `<button class="tp-b bad" onclick="tpDeptDel(${k})">מחק מחלקה</button>`}<button class="tp-b" onclick="closeSheet('tpSheet')">בטל</button></div>`);
}
async function tpDeptSave(k, b){
  const v = x => $t('tpD' + x).value.trim(), n = v('d'); if(!n){ $t('tpDd').focus(); return toast('חסר שם מחלקה'); }
  b.disabled = true;
  try{ const r = await call('acScreen', 'deptSave', { old: k < 0 ? '' : TP.depts[k].dept, dept: n, name: v('n'), phone: v('p'), email: v('e') }); if(r.error) throw new Error(r.message); tpDeptSet(r.depts); closeSheet('tpSheet'); toast('"' + n + '" נשמרה'); }
  catch(e){ b.disabled = false; toast(e.message || 'לא נשמר. נסה שוב', '', null, 4000); }
}
function tpDeptSet(l){ TP.depts = l; DEPTS = DEPTS.concat(l.map(d => d.dept)).filter((d, k, a) => a.indexOf(d) === k); tpDraw(); }
async function tpDeptDel(k){
  const d = TP.depts[k]; closeSheet('tpSheet'); TP.depts = TP.depts.filter(x => x !== d); tpDraw(); toast('מוחק…', '', null, 9000);
  try{ const r = await call('acScreen', 'deptDelete', { dept: d.dept }); if(r.error) throw new Error(r.message); tpDeptSet(r.depts);
    toast('"' + d.dept + '" נמחקה', 'בטל מחיקה', async () => { try{ const b = await call('acScreen', 'deptSave', r.was); if(b.error) throw new Error(b.message); tpDeptSet(b.depts); toast('המחלקה חזרה'); }catch(e){ toast('לא הוחזרה. ' + (e.message || '')); } }, 8000); }
  catch(e){ TP.depts.push(d); tpDraw(); toast('לא נמחקה. ' + (e.message || 'נסה שוב')); }
}

/* ---------- demo: invented people ---------- */
if(DEMO_MODE) (() => {
  const z = n => String(n).padStart(2, '0'), at = h => { const d = new Date(Date.now() - h * 36e5); return `${z(d.getDate())}/${z(d.getMonth() + 1)}/${d.getFullYear()} ${z(d.getHours())}:${z(d.getMinutes())}:00`; }, old = DEMO.acScreen, one = DEMO.getData().items;
  const it = (row, id, name, phone, summary, h, o) => ({ row, id, name, phone, summary, opened: at(h + 30), updated: at(h), status: 'בטיפול', urgency: 'רגיל', dept: 'אחר', msgCount: '1', log: '', draft: '', ...o });
  const A = [it(2,'T-1','נועה דמו','0500000011','בור במדרכה ליד המעבר',3), it(3,'T-2','נועה דמו','0500000011','מבקשת גיזום ליד הכניסה לגן הילדים',1,{status:'חדש'}), it(4,'T-3','אבי דמו','0500000012','האישור שלו פג, והוא מבקש הארכה',2,{urgency:'דחוף',source:'Outlook'}), it(5,'T-4','רונית דמו','0500000013','ספסל שבור בגינה',100,{source:'שיחה',log:`➡️ ${at(100).slice(0,5)} 10:00 - הועבר לגינון: מיכל דמו, וואטסאפ`}), one.find(i => i.type)];
  let D = [{dept:'גינון',name:'מיכל דמו',phone:'0500000001',email:'ginun@example.com'},{dept:'תאורה',name:'',phone:'',email:''}];
  const T = (title, next, state, step, text, o) => ({ title, next, state, step, text, why: '', quote: '', missing: '', ...o }), pk = i => String(i.phone).slice(-9);
  const st = { '500000011': { now: 'מחכה למועד לגיזום. הבור תוקן, והיא כתבה תודה.', topics: { 'T-1': T('בור במדרכה','סגירה','תוקן אתמול','','',{quote:'ראיתי שתיקנו, תודה רבה'}), 'T-2': T('גיזום עצים ליד הגן','תשובה','מחכה לתשובה מתי יגיעו','לענות מתי מגיעים לגזום','היי נועה, אני בודק מתי מגיעים לגזום ומעדכן אותך.') } }, '500000012': { now: 'ביקש הארכה במייל ושאל עליה.', topics: { 'T-3': T('אישור חניה לתושב','פרטים','אי אפשר להעביר בלי מספר רכב','לבקש מספר רכב','היי אבי, כדי לטפל בהארכה אני צריך את מספר הרכב. תודה',{missing:'מספר רכב'}) } }, '500000013': { now: 'הועבר למחלקת הגינון, ועוד אין תשובה.', topics: { 'T-4': T('ספסל שבור בגינה','המתנה','מחכים למחלקה','','') } } };
  const openD = () => ({ topics: 1, items: A.map(i => ({ ...i, pk: i.type ? '' : pk(i) })), templates: DEMO.getData().templates, cfg: { depts: DEPTS }, state: st, late: { 'T-4': 4 }, depts: D, queue: DEMO.getWaQueue(), groups: [{ title: 'תקלה בגינה', ids: ['T-1','T-4'] }] });
  DEMO.updateItem = (id, row, f) => { Object.assign(A.find(i => i.id === id) || {}, f); return null; };
  DEMO.acScreen = (w, p) => w === 'open' ? openD() : w === 'think' ? { more: 0, data: null } : w === 'groups' ? { groups: openD().groups } : w === 'chose' ? { message: '' }
    : w === 'talk' ? { key: p.key, history: [], talk: [{ at: Date.now() - 27 * 36e5, out: false, kind: 'וואטסאפ', text: 'שלום, יש בור במדרכה ליד המעבר', id: 'T-1' }, { at: Date.now() - 26 * 36e5, out: true, kind: 'וואטסאפ', text: 'תודה שעדכנת, מעביר לטיפול', id: 'T-1' }, { at: Date.now() - 36e5, out: false, kind: 'וואטסאפ', text: 'ועוד משהו, אפשר לגזום את העצים ליד הגן?', id: 'T-2' }] }
    : w === 'move' ? (p.to === 'new' && A.push(it(9, 'T-9', 'נועה דמו', '0500000011', p.text, 0)), { id: p.to === 'new' ? 'T-9' : p.to, data: openD() })
    : w === 'queue' ? { queue: p.list.map((m, k) => ({ row: 20 + k, ...m })) } : w === 'nudge' ? { id: p.id, mail: false, to: 'מיכל דמו', address: '0500000001', text: 'שלום מיכל, מה קורה עם הספסל השבור?' }
    : w === 'deptSave' ? (D = D.filter(d => d.dept !== (p.old || p.dept)).concat({ dept: p.dept, name: p.name, phone: p.phone, email: p.email }), { depts: D }) : w === 'deptDelete' ? (() => { const was = D.find(d => d.dept === p.dept); D = D.filter(d => d !== was); return { depts: D, was }; })()
    : old(w, p);
})();
