'use strict';
(async function () {
  const $ = (id) => document.getElementById(id);
  const info = await window.CRMSetup.get();
  $('site').value = info.site;
  $('ver').textContent = 'גרסה ' + info.version;
  if (!info.firstRun) {
    $('title').textContent = 'הגדרות חיבור';
    $('lead').textContent = 'אפשר לשנות כאן את כתובת האתר. כדי להחליף מנוע, הכנס כתובת מנוע וקוד גישה חדשים. אם תשאיר אותם ריקים, החיבור הקיים נשאר.';
    $('engineHint').textContent = 'ריק = בלי שינוי בחיבור הקיים.';
  }
  async function save() {
    $('err').textContent = '';
    $('save').disabled = true;
    try {
      const r = await window.CRMSetup.save({ site: $('site').value, api: $('api').value, k: $('k').value });
      if (!r || !r.ok) $('err').textContent = (r && r.error) || 'משהו לא הצליח. נסה שוב.';
    } catch (e) {
      $('err').textContent = 'משהו לא הצליח. נסה שוב.';
    }
    $('save').disabled = false;
  }
  $('save').addEventListener('click', save);
  document.addEventListener('keydown', (e) => { if (e.key === 'Enter') save(); });
})();
