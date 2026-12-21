#!/usr/bin/env node
/* Клик-тест браузерного предпросмотра: панель переодевания + наборы скриптов и
 * источник «Обхода города». Ловит синтаксические ошибки впрыснутого JS (например,
 * съеденный Python-ом \n — классический «кнопки не работают»).
 * Запуск:  curl -s http://127.0.0.1:8080/ > /tmp/preview.html
 *          NODE_PATH=/tmp/jsdomtest/node_modules node scripts/test_preview_buttons.js /tmp/preview.html
 * jsdom ставится один раз: npm install --prefix /tmp/jsdomtest jsdom
 */
const { JSDOM } = require('jsdom');
const fs = require('fs');
const path = process.argv[2];
if (!path) { console.error('usage: test_preview_buttons.js <saved-preview.html>'); process.exit(2); }
const html = fs.readFileSync(path, 'utf-8');
const errors = [];
const dom = new JSDOM(html, {
  runScripts: 'dangerously', url: 'https://preview.test/', pretendToBeVisual: true,
  beforeParse(w) {
    w.addEventListener('error', e => errors.push('window.error: ' + (e.error && e.error.stack || e.message)));
    const oe = w.console.error;
    w.console.error = (...a) => { errors.push('console.error: ' + a.join(' ')); oe.apply(w.console, a); };
  }
});
const w = dom.window, d = w.document;
let failed = 0;
function step(name, fn) {
  try { const r = fn(); console.log('OK  ' + name + (r !== undefined ? ' -> ' + r : '')); }
  catch (e) { console.log('FAIL ' + name + ' -> ' + e.message); failed = 1; }
}
setTimeout(() => {
  // --- Настройки скриптов: наборы и источник обхода города ---
  step('switchTab(settings)', () => { if (typeof w.switchTab === 'function') w.switchTab('settings'); else throw new Error('switchTab missing'); });
  step('source select present', () => {
    const s = d.getElementById('city-run-source');
    if (!s || !s.options.length) throw new Error('empty');
    return s.options[0].textContent;
  });
  step('open create set', () => {
    d.getElementById('ps-add-set').click();
    if (d.getElementById('ps-new-set').style.display !== 'block') throw new Error('not open');
  });
  step('add script to order', () => {
    d.getElementById('ps-script-pick').value = 'city_temple';
    d.getElementById('ps-script-add').click();
    if (!d.getElementById('ps-set-order').textContent.includes('Храм')) throw new Error('no Храм');
  });
  step('save set', () => {
    d.getElementById('ps-set-name').value = 'Тест набор';
    d.getElementById('ps-set-save').click();
    if (!d.getElementById('ps-sets').textContent.includes('Тест набор')) throw new Error('not saved');
  });
  step('source gains set option', () => {
    const s = d.getElementById('city-run-source');
    if (s.options.length < 2) throw new Error('opts=' + s.options.length);
    s.value = 'set:0';
    s.dispatchEvent(new w.Event('change'));
    if (w.localStorage.previewCitySource !== 'set:0') throw new Error('not stored');
    return s.options.length + ' options';
  });
  // --- Скрипты: панель переодевания ---
  step('switchTab(scripts)', () => { w.switchTab('scripts'); });
  const det = d.getElementById('eq-cfg-details');
  step('open details', () => { if (!det) throw new Error('missing'); det.open = true; det.dispatchEvent(new w.Event('toggle')); });
  setTimeout(() => {
    step('pairs filled', () => {
      const n = d.querySelectorAll('#eq-pairs > div').length;
      if (n < 1) throw new Error('no rows');
      return n + ' row(s)';
    });
    step('add pair', () => {
      const b = d.querySelectorAll('#eq-pairs > div').length;
      d.getElementById('eq-add-pair').click();
      const a = d.querySelectorAll('#eq-pairs > div').length;
      if (a !== b + 1) throw new Error(b + ' -> ' + a);
    });
    step('show plan', () => {
      d.getElementById('eq-show-plan').click();
      const t = d.getElementById('eq-plan-out').textContent;
      if (!t.includes('MOVE') || !t.includes('Без подтверждения')) throw new Error(t.slice(0, 100));
    });
    step('save pairs', () => {
      d.getElementById('eq-save-pairs').click();
      if (!JSON.parse(w.localStorage.eqPreviewPairs || '[]').length) throw new Error('empty');
    });
    step('self-pair STOP', () => {
      const s = d.querySelectorAll('#eq-pairs > div')[0].querySelectorAll('select');
      s[1].value = s[0].value;
      d.getElementById('eq-show-plan').click();
      if (!d.getElementById('eq-plan-out').textContent.includes('СТОП')) throw new Error('no STOP');
    });
    step('no disabled Скоро buttons', () => {
      const n = [...d.querySelectorAll('button')].filter(b => b.textContent === 'Скоро').length;
      if (n) throw new Error(n + ' left');
    });
    if (errors.length) { failed = 1; console.log('page errors: ' + errors.length); errors.slice(0, 5).forEach(e => console.log('  ' + e.slice(0, 300))); }
    else console.log('page errors: 0');
    process.exit(failed);
  }, 600);
}, 700);
