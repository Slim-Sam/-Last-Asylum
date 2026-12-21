// NODE_PATH must include jsdom, e.g. npm install --prefix /tmp/helper-js-test jsdom@26.1.0
// NODE_PATH=/tmp/helper-js-test/node_modules node scripts/tests/helper_ui_test.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const {JSDOM, VirtualConsole} = require('jsdom');

const html = fs.readFileSync(path.join(__dirname, '../../asylum_helper_apk/assets/helper.html'), 'utf8');
const data = fs.readFileSync(path.join(__dirname, '../../asylum_helper_apk/assets/helper_data.json'), 'utf8');
// Герои для предпросмотра переодевания (по схеме getVerifiedHeroes): 5+5, у первого источник пустой слот Меча.
function gearTestHeroes(){
  const mk = (code, name, emptyTl) => ({
    hero_code: code,
    name: name,
    slots: ['tl','bl','tr','br'].map((sk, idx) => {
      if (emptyTl && idx === 0) return {slot_key: sk, equipped: false, rarity: 'EMPTY'};
      return {slot_key: sk, equipped: true, rarity: (idx % 2 ? 'UR' : 'MR'), level: 40 + idx,
              bm: 100000 + Number(code.slice(1)) * 10 + idx, item_name_ru: 'Вещь ' + sk,
              star_label: ((idx % 5) + 1) + '★.0'};
    })
  });
  const out = [];
  for (let i = 1; i <= 5; i++) out.push(mk('H0' + i, i === 1 ? 'Марлена' : 'Источник ' + i, i === 1));
  for (let i = 6; i <= 10; i++) out.push(mk('H' + i, 'Получатель ' + i, false));
  return out;
}
let saved = '';
let oldResolutionCalls = 0;
const uiErrors = [];
const virtualConsole = new VirtualConsole();
virtualConsole.on('jsdomError', error => uiErrors.push(error.message));
const dom = new JSDOM(html, {
  url: 'https://helper.test/', runScripts: 'dangerously', virtualConsole,
  beforeParse(window) {
    window.AndroidHost = {
      loadData: () => data, loadProfile: () => saved, saveProfile: s => { saved = s; return true; },
      sceneModelInputWidth: () => { oldResolutionCalls++; throw new Error('retired setting'); },
      setSceneModelInputWidth: () => { oldResolutionCalls++; throw new Error('retired setting'); },
      getScans: () => '[]', toggleOverlay: () => false, toast: () => {}, testEquipmentStorage: () => 'Тест пройден',
      heroIcon: () => 'data:image/webp;base64,AAAA',
      exportDecisionReport: id => { window.exportedDecisionReport = id; },
      reportSessions: () => JSON.stringify({ok:true,sessions:[{id:'abc',created_ms:1700000000000}]}),
      reportSteps: () => JSON.stringify({ok:true,steps:[{number:1,seen:'<img onerror=bad>',decision:'не распознано',planned_action:'none',target:'нет',outcome:{actual:'none',verification:'not_applicable',explanation:'остановлено'}}]}),
      reportImage: () => 'data:image/jpeg;base64,/9j/AA=='
    };
  }
});
const w = dom.window, doc = w.document;
assert.strictEqual(doc.getElementById('scene-model-resolution'),null,'manual resolution choice is retired');
assert.match(doc.getElementById('recognition-auto-mode').textContent,/автоматически/);
assert.strictEqual(oldResolutionCalls,0,'UI must not read or write the retired native preference');

// The app identity is separate from the combined profile and the four destinations.
assert.strictEqual(doc.title, 'Помощник Last Asylum');
assert(doc.querySelector('header h1').textContent.includes('Помощник Last Asylum'));
assert(!doc.querySelector('header h1').textContent.includes('Карта профиля'));
assert.deepStrictEqual([...doc.querySelectorAll('nav button b')].map(b=>b.textContent),
  ['Карта профиля','Настройки','Скрипты','Скан и отправка']);
assert.strictEqual(doc.getElementById('s-prof'), null, 'Heroes is not a separate destination');
const sectionOf = id => doc.getElementById(id).closest('main > section').id;
for (const id of ['cnn-heroes-list','hero-search','hero-cls-filter','squad-view','acc-fresh-line','pb','ph','pt','cal','s-guide','cnn-scan-summary']) {
  assert.strictEqual(sectionOf(id),'s-map',id+' belongs to profile');
}
for (const id of ['upload-settings-button','updbtn','equipment-test-result']) {
  assert.strictEqual(sectionOf(id),'s-settings',id+' belongs to settings');
}
for (const id of ['scripts-list','script-settings','hero-script-cleanup','script-settings-status','recognition-auto-mode','sets-storage-note','sets-list','sets-editor','sets-status','sets-source','sets-order','sets-available','decision-report-list','decision-report-content']) {
  assert.strictEqual(sectionOf(id),'s-scripts',id+' belongs to scripts');
}
assert.strictEqual(sectionOf('cl'),'s-scan');
const ids=[...doc.querySelectorAll('[id]')].map(n=>n.id);
assert.strictEqual(new Set(ids).size,ids.length,'no duplicate controls after moving sections');
for (const tab of ['settings','scripts','scan','map']) {
  doc.querySelector('nav [data-t="'+tab+'"]').click();
  assert.deepStrictEqual([...doc.querySelectorAll('main > section.on')].map(n=>n.id),['s-'+tab]);
  assert.deepStrictEqual([...doc.querySelectorAll('nav button.on')].map(n=>n.dataset.t),[tab]);
  assert.strictEqual(doc.querySelector('nav [aria-current="page"]').dataset.t,tab);
}
let reportRefreshCalls=0;
const originalReportSessions=w.AndroidHost.reportSessions;
w.AndroidHost.reportSessions=()=>{reportRefreshCalls++;return originalReportSessions();};
w.switchTab('scripts');
assert.strictEqual(reportRefreshCalls,1);
w.refreshScans();
assert.strictEqual(reportRefreshCalls,2,'returning to scripts refreshes reports');
w.switchTab('map');
w.refreshScans();
assert.strictEqual(reportRefreshCalls,2,'other destinations do not load hidden script reports');
w.switchTab('missing');
assert.strictEqual(doc.querySelector('main > section.on').id,'s-map','unknown destination must not blank UI');
w.switchTab('prof');
assert.strictEqual(doc.querySelector('main > section.on').id,'s-map','legacy hero links resolve to combined profile');
doc.querySelector('#s-map [onclick="switchTab(\'scripts\')"]').click();
assert.strictEqual(doc.querySelector('main > section.on').id,'s-scripts');
assert.strictEqual(sectionOf('script-settings'),'s-scripts','настройки и наборы скриптов — на вкладке Скрипты, без перехода');
assert.strictEqual(sectionOf('gear-rotation'),'s-scripts','переодевание остаётся рядом со скриптами');
let cleanupSetting=false,cleanupWrites=0;
w.AndroidHost.heroScriptCleanupEnabled=()=>cleanupSetting;
w.AndroidHost.setHeroScriptCleanupEnabled=value=>{cleanupSetting=value;cleanupWrites++;return true;};
w.switchTab('settings');
const cleanupBox=doc.getElementById('hero-script-cleanup');
assert.strictEqual(cleanupBox.checked,false,'settings reread native preference');
assert.strictEqual(cleanupWrites,0,'opening settings must not write preferences');
cleanupBox.click();
assert.strictEqual(cleanupSetting,true);
assert.strictEqual(cleanupWrites,1);
w.AndroidHost.setHeroScriptCleanupEnabled=()=>false;
cleanupBox.click();
assert.strictEqual(cleanupBox.checked,true,'failed save rolls the checkbox back');
let uploadSettingsCalls=0,updateCalls=0,gameCalls=0;
w.AndroidHost.uploadSettings=()=>{uploadSettingsCalls++;};
w.AndroidHost.updateApk=()=>{updateCalls++;};
w.AndroidHost.toggleOverlay=()=>{gameCalls++;};
doc.getElementById('upload-settings-button').click();
assert.strictEqual(uploadSettingsCalls,1);
doc.getElementById('updbtn').click();
assert.strictEqual(updateCalls,1);
w.onUpdateStatus('Проверка обновлений',true,false);
assert.strictEqual(doc.getElementById('updbtn').disabled,true);
w.onUpdateStatus('Обновлений нет',false,false);
assert.strictEqual(doc.getElementById('updbtn').disabled,false);
doc.querySelector('#scripts-list [onclick="window.triggerGoToGame()"]').click();
assert.strictEqual(gameCalls,1,'script entry still opens game via native bridge');
// Наборы скриптов: создание/порядок/источник в интерфейсе; запуска здесь нет — он только на плашке.
{
  const note = doc.getElementById('sets-storage-note');
  assert.strictEqual(note.style.display, '', 'без моста видна пометка «только в этом браузере»');
  assert.match(doc.getElementById('sets-source-wrap').textContent, /Источник «Обход города»/);
  assert.match(doc.getElementById('sets-list').textContent, /Наборов ещё нет/);
  doc.getElementById('sets-add').click();
  const ed = doc.getElementById('sets-editor');
  assert.strictEqual(ed.style.display, '', 'редактор открылся');
  doc.getElementById('sets-title').value = 'Ночной обход';
  let avail = doc.querySelectorAll('#sets-available button');
  assert.ok(avail.length >= 2, 'пул скриптов для добавления: ' + avail.length);
  avail[0].click();
  avail = doc.querySelectorAll('#sets-available button');
  avail[0].click();
  assert.strictEqual(doc.querySelectorAll('#sets-order .sets-orow').length, 2, 'два скрипта в порядке');
  doc.querySelectorAll('#sets-order .sets-orow button')[1].click(); // ▼ первого ряда
  doc.getElementById('sets-save').click();
  const rows = doc.querySelectorAll('#sets-list .sets-row');
  assert.strictEqual(rows.length, 1, 'набор в списке');
  assert.match(rows[0].textContent, /Ночной обход/);
  assert.match(rows[0].textContent, /· 2 скр\./, 'счётчик скриптов в строке');
  assert.strictEqual(ed.style.display, 'none', 'редактор закрылся после сохранения');
  assert.match(doc.getElementById('sets-status').textContent, /Запуск — на плашке/);
  const srcBtns = doc.querySelectorAll('#sets-source button');
  assert.strictEqual(srcBtns.length, 2, 'источник: Авто + набор');
  srcBtns[1].click();
  assert.match(doc.querySelectorAll('#sets-source button')[1].textContent, /✓/, 'источник переключен на набор');
  doc.querySelector('#sets-list .sets-row button').click(); // ✎
  assert.strictEqual(ed.style.display, '', 'правка: редактор открылся');
  assert.strictEqual(doc.getElementById('sets-title').value, 'Ночной обход', 'правка подставляет название');
  doc.getElementById('sets-cancel').click();
  assert.strictEqual(ed.style.display, 'none', 'отмена закрывает редактор');
  doc.querySelectorAll('#sets-list .sets-row button')[1].click(); // ✕
  assert.strictEqual(doc.querySelectorAll('#sets-list .sets-row').length, 0, 'набор удалён');
  assert.match(doc.querySelectorAll('#sets-source button')[0].textContent, /Авто/, 'после удаления источник сброшен');
  assert.ok(!doc.getElementById('sets-list').innerHTML.includes('\u25b6'), 'запуска в интерфейсе нет — только на плашке');
}
// Сценарий переодевания: два «Перенести» с разными парами + один «Вернуть» (шаги замораживают пары).
{
  w.AndroidHost.getVerifiedHeroes = () => JSON.stringify({ok:true, total_count:10, heroes: gearTestHeroes()});
  w.gearSetPairs(5);
  for (let i = 0; i < 5; i++) {
    w.gearPickSet('src', i, 'H0' + (i + 1));
    w.gearPickSet('dst', i, 'H' + (i + 6));
  }
  doc.getElementById('sets-add').click();
  doc.getElementById('sets-title').value = 'Снять и вернуть';
  const btnFor = id => [...doc.querySelectorAll('#sets-available button')]
    .find(b => (b.getAttribute('onclick') || '').includes("'" + id + "'"));
  btnFor('gear_transfer').click();
  assert.match(doc.getElementById('sets-status').textContent, /Шаг запомнил пары/, 'пары запомнились при добавлении');
  w.gearSetPairs(1);
  w.gearPickSet('src', 0, 'H02');
  w.gearPickSet('dst', 0, 'H7');
  btnFor('gear_transfer').click();
  btnFor('gear_restore').click();
  let orows = doc.querySelectorAll('#sets-order .sets-orow');
  assert.strictEqual(orows.length, 3, 'три шага: два переноса и возврат');
  assert.match(orows[0].textContent, /Перенести экипировку · .*→/, 'первый шаг показывает свои пары');
  assert.match(orows[1].textContent, /→/, 'второй шаг показывает пару');
  assert.ok(!orows[2].textContent.includes('→'), 'возврат — без пар');
  doc.getElementById('sets-save').click();
  const saved = w.setsLoad().sets.find(x => x.title === 'Снять и вернуть');
  assert.ok(saved, 'набор сохранён');
  assert.strictEqual(saved.steps.length, 3, 'три шага в состоянии');
  assert.strictEqual(saved.steps[0].pairs.sources.length, 5, 'первый перенос помнит пять пар');
  assert.strictEqual(saved.steps[0].pairs.sources[0], 'H01');
  assert.strictEqual(saved.steps[0].pairs.recipients[4], 'H10');
  assert.strictEqual(saved.steps[1].pairs.sources.length, 1, 'второй перенос — одна пара');
  assert.strictEqual(saved.steps[1].pairs.sources[0], 'H02');
  assert.strictEqual(saved.steps[1].pairs.recipients[0], 'H7');
  assert.strictEqual(saved.steps[2].pairs, undefined, 'возврат без пар');
  const raw = JSON.parse(w.localStorage.getItem('scriptSets') || '{"sets":[]}');
  const txt = (raw.sets.find(x => x.title === 'Снять и вернуть') || {}).text || '';
  assert.match(txt, /"schema":7/, 'набор с переодеванием пишется схемой 7');
  assert.match(txt, /"pairs":\{"sources":\["H01"/, 'пары живут внутри текста шага');
  // без заполненных пар «Перенести» в набор не добавляется
  doc.querySelector('#sets-list .sets-row button').click(); // ✎
  w.gearSetPairs(1);
  w.gearPickSet('src', 0, '');
  w.gearPickSet('dst', 0, '');
  btnFor('gear_transfer').click();
  assert.match(doc.getElementById('sets-status').textContent, /Сначала настрой пары/, 'без пар — отказ с подсказкой');
  assert.strictEqual(doc.querySelectorAll('#sets-order .sets-orow').length, 3, 'шаг не добавился');
  doc.getElementById('sets-cancel').click();
  doc.querySelectorAll('#sets-list .sets-row button')[1].click(); // ✕ — убрать за собой
  assert.strictEqual(doc.querySelectorAll('#sets-list .sets-row').length, 0, 'тестовый набор удалён');
  w.gearPicksClear();          // не тащим выбранные пары в чужие блоки теста
  w.gearSetPairs(1);
}
w.switchTab('map');
doc.querySelector('[onclick="testEquipmentStorage()"]').click();
assert.strictEqual(doc.getElementById('equipment-test-result').textContent, 'Тест пройден');
assert.match(doc.querySelector('#s-scripts').textContent, /Скрипт ▼» → «Обход героев/i);
assert(!/Герои \(авто\)/i.test(doc.body.textContent), 'old «Герои (авто)» button is gone from the texts');
w.refreshDecisionReports();
doc.querySelector('#decision-report-list button').click();
assert.match(doc.querySelector('#decision-report-content').textContent,/Действий в игре не было/);
assert.match(doc.querySelector('#decision-report-content').textContent,/<img onerror=bad>/);
const reportButtons=[...doc.querySelectorAll('#decision-report-content button')];
reportButtons.find(b=>b.textContent.includes('Сохранить этот отчёт')).click();
assert.strictEqual(w.exportedDecisionReport,'abc');
reportButtons.find(b=>b.textContent.includes('Показать снимок до')).click();
assert.strictEqual(doc.querySelectorAll('#decision-report-content img').length,1);
assert.strictEqual(doc.querySelector('#decision-report-content img').getAttribute('onerror'),null);
doc.querySelectorAll('#ph .row').forEach(row => row.remove());
const name = `Эш "<герой>" & O'Neil`;
w.addRow('ph', name, '50 ★');
assert.strictEqual(doc.querySelectorAll('#ph .row').length, 1);
const inputs = doc.querySelectorAll('#ph .row input');
assert.strictEqual(inputs.length, 2);
assert.strictEqual(inputs[0].value, name);
assert.strictEqual(inputs[1].value, '50 ★');
w.saveProfile(false);
assert.deepStrictEqual(JSON.parse(saved).heroes, [name + ' = 50 ★']);
doc.querySelectorAll('#ph .row').forEach(row => row.remove());
w.restoreProfile();
assert.strictEqual(doc.querySelector('#ph .row input').value, name);
w.optRun();
assert(!doc.getElementById('optout').textContent.includes('Эш'), 'unread account must not own a bundled hero');
w.eval("VERIFIED_DB={ok:true,heroes:[{name:'Эш',bm:'123',cnn_inspected:true}]};");
w.optRun();
assert.match(doc.getElementById('optout').textContent, /Сезонные дамагеры по монстрам:.*Эш/);
assert(!doc.getElementById('optout').textContent.includes('−20%'));
assert(doc.getElementById('optout').textContent.includes('не считаны'));
const custom = `O'Neil "<x>"`;
doc.getElementById('custhero').value = custom;
w.addCustHero();
let roster = [...doc.querySelectorAll('[data-roster]')].find(el => el.dataset.roster === custom);
assert(roster && roster.textContent.includes(custom));
assert.strictEqual(roster.querySelector('x'), null);
const selectedBefore = roster.classList.contains('g');
roster.click();
roster = [...doc.querySelectorAll('[data-roster]')].find(el => el.dataset.roster === custom);
assert.notStrictEqual(roster.classList.contains('g'), selectedBefore, 'quoted name must toggle correctly');
// Current squad view must be DB-derived and must never write assignments.
const beforeSquadRender = saved;
w.eval(`VERIFIED_DB={ok:true,heroes:[
 {name:'Новый <герой>',squad:'2',squad_source:'hero_inspector',bm:'123',squad_updated:'сейчас'},
 {name:'Старый',squad:'2',bm:'999'},
 {name:'Снят',squad:'',squad_source:'hero_inspector',bm:'100'}]};
 ACTIVE_SQUAD=2;renderSquadView();`);
assert(doc.querySelector('#squad-view').textContent.includes('Новый <герой>'));
assert(!doc.querySelector('#squad-view').textContent.includes('Старый'));
assert(!doc.querySelector('#squad-view').textContent.includes('Снят'));
assert.strictEqual(doc.querySelector('#squad-view герой'), null);
assert.strictEqual(w.squadIndexOfHero('Новый <герой>'),2);
assert.strictEqual(w.squadIndexOfHero('Старый'),0);
assert.strictEqual(w.squadIndexOfHero('Снят'),0);
w.eval(`VERIFIED_DB.heroes[0].squad_observation={status:'unknown'};renderSquadView();`);
assert(w.document.getElementById('squad-view').textContent.includes('Последнее чтение неуверенное'), 'Unknown observation must be visible, not masquerade as a fresh assignment');
assert.strictEqual(saved,beforeSquadRender,'Rendering squads is read-only');
w.eval('ACTIVE_SQUAD=1;renderSquadView();');
assert(doc.querySelector('#squad-view').textContent.includes('пока нет героев'));
// No account constants or hidden seed values on a clean installation.
for (const stale of ['[KTG]','SlimSam','Сервер #35','96 908 179','376★','Ворон 135','Срез аккаунта: 05.12']) {
  assert(!doc.body.textContent.includes(stale), 'stale account text: '+stale);
}
assert(doc.getElementById('cal').textContent.includes('не считаны'));
assert.strictEqual(w.eval('resolveHeroSkillState({name:"Марлена"})'), null);
assert.strictEqual(w.eval('resolveHeroSkillState({name:"Люциус"})'), null);
const unread=doc.createElement('div');
w.renderHeroBody(unread,{name:'Марлена',rarity:'UR',slots:[]},'Воин');
assert(unread.textContent.includes('Процентные параметры не считаны'));
assert.strictEqual(unread.querySelector('.sk-lv.max'),null,'unread skill reference must not look personally maxed');
const liveMax=doc.createElement('div');
w.renderHeroBody(liveMax,{name:'Марлена',rarity:'UR',slots:[],skills:{levels:[30,30,30,30,1],stars:[3,3,3,3,1],max_level:30,slot5_unlocked:true}},'Воин');
assert(liveMax.querySelector('.sk-lv.max'),'actually read maxed skills retain their max indicator');
for (const stale of ['24 104','3 748 728','171 040','Клиника 376','подтверждённые глобальные'])assert(!unread.textContent.includes(stale));
// Read popup rows must survive as-is, with no old relic split added.
const read=doc.createElement('div');
w.renderHeroBody(read,{name:'Марлена',rarity:'UR',slots:[],attack:'12000',
  stat_popups:{attack:{total:12000,rows:[{label:'Бонус зданий',numeric:12000}]}},
  chart_sections:[{title:'Атака героя',total:'17.3%',is_percent:true,verified:true,rows:[{label:'Прочитанный источник',value:'17.3%'}]},
    {title:'Защита героя-воина ↑',total:'58.0%',is_percent:true,verified:false,rows:[]},
    {title:'Общая Защита героя ↑',total:'50.6%',is_percent:true,rows:[{label:'Звездная система',value:'50.6%'}]}]},'Воин');
assert(read.textContent.includes('12 000'));
assert(read.textContent.includes('Прочитанный источник'));
assert(read.textContent.includes('17.3%'));
// The engine's real field is `total`; only verified percent sections are shown (old records lack the flag).
assert(read.textContent.includes('Процентные и боевые параметры'));
assert(!read.textContent.includes('прочитано с экрана'), 'no service counters in the hero body');
assert(!read.textContent.includes('Защита героя-воина'), 'unverified section must not be shown');
assert(!read.textContent.includes('50.6%'), 'old unflagged section must not be shown');
assert(!read.textContent.includes('Внутри «Бонуса зданий»'));
assert(!read.textContent.includes('3 135'));
// Refresh after a complete and a partial saved observation: no "fresh current run" claim.
w.AndroidHost.getVerifiedHeroes=()=>JSON.stringify({ok:true,cnn_count:999,total_count:999,heroes:[
 {name:'Марлена',bm:'12000',cnn_inspected:true,inspection_complete:true},
 {name:'Люциус',bm:'11000',cnn_inspected:true,inspection_complete:false}]});
w.refreshVerifiedHeroes();
assert(doc.getElementById('cnn-heroes-meta').textContent.includes('Героев: 2'));
assert(!doc.body.textContent.includes('999'));
assert(!doc.getElementById('acc-fresh-line').textContent.includes('наблюдениями'), 'no service counters on the account plate');
assert(doc.getElementById('cnn-scan-summary').style.display === 'none', 'no summary line without an error');
assert(doc.getElementById('cnn-heroes-list').textContent.includes('неполный осмотр'));
assert(!doc.getElementById('cnn-heroes-list').textContent.includes('CNN ·'), 'no service badge on complete heroes');
w.AndroidHost.getVerifiedHeroes=()=>{throw Error('offline');};
w.refreshVerifiedHeroes();
assert(doc.getElementById('cnn-scan-summary').textContent.includes('Не удалось обновить'));
assert(doc.getElementById('cnn-heroes-list').textContent.includes('Люциус'));
w.AndroidHost.getVerifiedHeroes=()=>JSON.stringify({ok:true,heroes:[]});
w.refreshVerifiedHeroes();
assert(doc.getElementById('cnn-heroes-meta').textContent.includes('«Скрипт» → «Обход героев»'));
assert(!doc.getElementById('acc-fresh-line').textContent.includes('26'));
w.renderCl();
assert(!w.isOwned('Эш'), 'manual checklist is not proof of ownership');
assert(doc.getElementById('custhero'), 'manual checklist still works for an unread account');
// Демо переодевания в предпросмотре: сохранение двух пятёрок, состояния, журнал, блокировки.
w.AndroidHost.getVerifiedHeroes = () => JSON.stringify({ok:true, total_count:10, heroes: gearTestHeroes()});
w.refreshVerifiedHeroes();
w.gearRenderAll();
assert.notStrictEqual(doc.getElementById('gear-demo').style.display, 'none', 'демо-панель видна только в предпросмотре');
const gkey = 'helper_gear_rotation_v1';
const gst = () => JSON.parse(w.localStorage.getItem(gkey));
// Структура: по умолчанию одна пара; «+» добавляет до пяти; каждая пара — два пикера.
assert(doc.getElementById('gear-pick-src-0') && doc.getElementById('gear-pick-dst-0'), 'пикиры пары на месте');
assert.strictEqual(doc.querySelectorAll('.gear-pair').length, 1, 'по умолчанию одна пара');
assert(doc.getElementById('gear-pair-add'), 'кнопка «+» есть');
for (let i = 0; i < 4; i++) w.gearPairAdd();
assert.strictEqual(doc.querySelectorAll('.gear-pair').length, 5, 'пять пар после «+»');
assert.strictEqual(doc.getElementById('gear-pair-add').disabled, true, 'на пяти парах «+» отключён');
// Регрессия: клик по полю открывает МОДАЛЬНОЕ окно; в строках — доспехи иконками со звёздами, без цифр.
{
  const c0 = doc.getElementById('gear-pick-src-0-cur');
  c0.click();
  const modal = doc.getElementById('gear-hero-modal');
  assert.strictEqual(modal.hidden, false, 'клик по полю открывает окно выбора героя');
  const rows = modal.querySelectorAll('.gear-hrow');
  assert.strictEqual(rows.length, 10, 'пока ничего не выбрано — в окне все герои');
  const r0 = rows[0];
  assert.ok(r0.querySelector('.gear-hrow-name').textContent.includes('Марлена'), 'имя героя в строке');
  const chips = r0.querySelectorAll('.gear-chip');
  assert.strictEqual(chips.length, 4, 'четыре иконки доспехов в строке');
  assert.ok(chips[0].querySelector('.gear-chip-ico').textContent.length > 0, 'иконка слота есть');
  const chipHtml = w.gearGearChips(w.gearHeroes()[0]);
  assert.match(chipHtml, /src="data:image\/png;base64,[A-Za-z0-9+/=]+"/,
    'чип несёт реальную иконку игры data-URI (CSP img-src data:)');
  assert.ok(w.GEAR_ICON_DATA && Object.keys(w.GEAR_ICON_DATA).length >= 10,
    'GEAR_ICON_DATA вшит в страницу');
  assert.match(chipHtml, /onerror="this\.replaceWith\(document\.createTextNode\(&apos;/,
    'если файл не отдастся — на месте эмодзи-фолбэк');
  assert.match(r0.querySelector('.gear-hrow-gear').textContent, /★/, 'звёзды на доспехах отображаются');
  assert.ok(!/10001\d/.test(r0.textContent), 'цифр БМ в окне нет');
  rows[1].click();
  assert.strictEqual(modal.hidden, true, 'выбор героя закрывает окно');
  assert.ok(doc.getElementById('gear-pick-src-0-cur').textContent.includes('Источник 2'),
    'после выбора в поле имя выбранного героя');
}
for (let i = 0; i < 5; i++) {
  w.gearPickSet('src', i, 'H0' + (i + 1));
  w.gearPickSet('dst', i, 'H' + (i + 6));
}
// Все десять уже выбраны парами — в окне никого нет и понятная подсказка.
{
  doc.getElementById('gear-pick-src-0-cur').click();
  const modal = doc.getElementById('gear-hero-modal');
  assert.strictEqual(modal.hidden, false, 'окно открывается');
  assert.strictEqual(modal.querySelectorAll('.gear-hrow').length, 0, 'выбранные в окне не показываются');
  assert.match(modal.textContent, /уже выбраны/, 'подсказка, когда всех разобрали');
  w.gearHeroModalClose();
  assert.strictEqual(modal.hidden, true, 'кнопка ✕ закрывает окно');
}
// Закрытое поле: иконка сверху, имя под ней, без цифр.
{
  const cur0 = doc.getElementById('gear-pick-src-0-cur');
  assert.match(cur0.innerHTML, /<img class="gear-pick-ico"/, 'в закрытом поле иконка');
  assert.ok(cur0.textContent.includes('Марлена'), 'под иконкой имя');
  assert.ok(!/\d{4,}/.test(cur0.textContent), 'в поле нет длинных чисел');
  assert.strictEqual(cur0.querySelectorAll('.gear-chip').length, 4, 'доспехи героя в закрытом поле');
  assert.match(cur0.innerHTML, /src="data:image\/png;base64,/, 'иконки доспехов data-URI в поле');
}
w.gearSave();
assert.strictEqual(gst().phase, 'ready', 'после сохранения — «готово», снимок на месте');
assert.strictEqual(gst().config.sources.length, 5);
w.gearDemo('transfer');
assert.strictEqual(gst().phase, 'transferring', 'демо-перенос стартовал');
w.gearDemo('transfer');
{
  const s = gst();
  assert.strictEqual(s.phase, 'transferred', 'демо-перенос завершён');
  assert(s.journal.length >= 30, 'журнал переноса: ' + s.journal.length + ' записей');
  assert(s.journal.some(j => j.action === 'skip'), 'пустой слот-источник пропущен в журнале');
  assert(s.journal.some(j => j.action === 'replace' && j.before && j.before !== 'пусто'), 'вытесненная вещь отражена в журнале');
  assert.notDeepStrictEqual(s.expected, s.snapshot, 'ожидание после переноса отличается от снимка');
}
w.gearDemo('transfer');
assert.match(doc.getElementById('gear-demo-msg').textContent, /перенос уже выполнен/, 'повторный перенос блокируется');
w.gearDemo('restore');
assert.strictEqual(gst().phase, 'restoring', 'демо-возврат стартовал');
w.gearDemo('restore');
{
  const s = gst();
  assert.strictEqual(s.phase, 'restored', 'демо-возврат завершён');
  assert(s.journal.length > 0, 'журнал возврата непуст');
  assert.deepStrictEqual(s.expected, s.snapshot, 'после возврата ожидание = снимку базы');
}
w.gearDemo('restore');
assert.match(doc.getElementById('gear-demo-msg').textContent, /уже возвращена/, 'повторный возврат блокируется');
// Стоп-ветки: прерванный перенос блокирует возврат; прерванный возврат блокирует новый перенос.
w.gearDemo('reset');
assert.strictEqual(gst().phase, 'ready');
w.gearDemo('transfer');
w.gearDemo('stop');
{
  const s = gst();
  assert.strictEqual(s.phase, 'stopped');
  assert.strictEqual(s.op, 'transfer');
}
w.gearDemo('restore');
assert.match(doc.getElementById('gear-demo-msg').textContent, /перенос был прерван/, 'возврат без завершённого переноса запрещён');
w.gearDemo('transfer');
w.gearDemo('restore');
assert.match(doc.getElementById('gear-demo-msg').textContent, /перенос ещё выполняется/, 'возврат во время переноса рано');
w.gearDemo('transfer');
w.gearDemo('restore');
w.gearDemo('stop');
{
  const s = gst();
  assert.strictEqual(s.phase, 'stopped');
  assert.strictEqual(s.op, 'restore');
}
w.gearDemo('transfer');
assert.match(doc.getElementById('gear-demo-msg').textContent, /возврат был прерван/, 'новый перенос при прерванном возврате запрещён');
w.gearDemo('restore');
w.gearDemo('restore');
assert.strictEqual(gst().phase, 'restored', 'повторный запуск возврата после остановки доводит до конца');
// Убирание пар и одиночный поток: 5 → 1 пара, сохранение, демо-перенос/возврат, назад к пяти.
while (doc.querySelectorAll('.gear-pair').length > 1) w.gearPairRemove(0);
assert.strictEqual(doc.querySelectorAll('.gear-pair').length, 1, 'осталась одна пара');
assert(!doc.getElementById('gear-pick-src-1'), 'второй пары нет');
assert(doc.getElementById('gear-pair-add') && !doc.getElementById('gear-pair-add').disabled,
  'после удаления «+» снова доступен');
w.gearPickSet('src', 0, 'H02');
w.gearPickSet('dst', 0, 'H7');
// Исключение: выбранные в парах герои в окне выбора не показываются.
{
  doc.getElementById('gear-pick-src-0-cur').click();
  const modal = doc.getElementById('gear-hero-modal');
  const txt = modal.textContent;
  assert.strictEqual(modal.hidden, false, 'окно открылось');
  assert.ok(!txt.includes('Источник 2'), 'выбранный источник не в окне');
  assert.ok(!txt.includes('Получатель 7'), 'выбранный получатель не в окне');
  assert.ok(txt.includes('Марлена'), 'остальные герои в окне есть');
  w.gearHeroModalClose();
}
w.gearSave();
{
  const s = gst();
  assert.strictEqual(s.config.sources.length, 1, 'одиночная пара: один источник');
  assert.strictEqual(s.config.recipients.length, 1, 'одиночная пара: один получатель');
  assert.strictEqual(s.phase, 'ready', 'одиночное состояние — готово');
  assert.strictEqual(Object.keys(s.snapshot).length, 2, 'одиночный снимок — два героя');
  assert.strictEqual(w.gearStateLoad().plan.length, 4, 'одиночный план — 4 записи');
}
w.gearDemo('transfer');
w.gearDemo('transfer');
{
  const s = gst();
  assert.strictEqual(s.phase, 'transferred', 'одиночный демо-перенос завершён');
  assert.strictEqual(s.journal.length, 8, 'одиночный журнал: 4 слота × 2 записи, got ' + s.journal.length);
}
w.gearDemo('restore');
w.gearDemo('restore');
{
  const s = gst();
  assert.strictEqual(s.phase, 'restored', 'одиночный демо-возврат завершён');
  assert.deepStrictEqual(s.expected, s.snapshot, 'одиночный возврат: ожидание = снимку');
}
for (let i = 0; i < 4; i++) w.gearPairAdd();
assert.strictEqual(doc.querySelectorAll('.gear-pair').length, 5, 'снова пять пар после «+»');
w.AndroidHost.getVerifiedHeroes=()=>JSON.stringify({ok:true,heroes:[{name:'Марлена',cnn_inspected:true,bm:'123',squad:'1',squad_source:'hero_inspector'}]});
w.switchTab('scripts');
const oldTimeout=w.setTimeout;
w.setTimeout=callback=>{callback();return 0;};
w.jumpToHero('Марлена');
w.setTimeout=oldTimeout;
assert.strictEqual(doc.querySelector('main > section.on').id,'s-map');
assert(doc.querySelector('[data-hero-card="Марлена"]').classList.contains('open'));
assert.deepStrictEqual(uiErrors,[],'no script errors during navigation, refreshes and actions');
dom.window.close();
console.log('OK: four-tab structure/navigation, settings bridges and rollback, script entry/reports, squad-to-hero links; profile round-trip, account provenance, escaping; no JS errors');
