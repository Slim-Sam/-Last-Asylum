// NODE_PATH must include jsdom, e.g. npm install --prefix /tmp/helper-js-test jsdom@26.1.0
// NODE_PATH=/tmp/helper-js-test/node_modules node scripts/tests/helper_ui_test.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const {JSDOM} = require('jsdom');

const html = fs.readFileSync(path.join(__dirname, '../../asylum_helper_apk/assets/helper.html'), 'utf8');
const data = fs.readFileSync(path.join(__dirname, '../../asylum_helper_apk/assets/helper_data.json'), 'utf8');
let saved = '';
let sceneWidth = 144, sceneSaveOk = true, sceneSaveThrows = false;
const dom = new JSDOM(html, {
  url: 'https://helper.test/', runScripts: 'dangerously',
  beforeParse(window) {
    window.AndroidHost = {
      loadData: () => data, loadProfile: () => saved, saveProfile: s => { saved = s; return true; },
      sceneModelInputWidth: () => sceneWidth,
      setSceneModelInputWidth: width => { if (sceneSaveThrows) throw new Error('write failure'); if (!sceneSaveOk) return false; sceneWidth=width; return true; },
      getScans: () => '[]', toggleOverlay: () => false, toast: () => {}, testEquipmentStorage: () => 'Тест пройден',
      exportDecisionReport: id => { window.exportedDecisionReport = id; },
      reportSessions: () => JSON.stringify({ok:true,sessions:[{id:'abc',created_ms:1700000000000}]}),
      reportSteps: () => JSON.stringify({ok:true,steps:[{number:1,seen:'<img onerror=bad>',decision:'не распознано',planned_action:'none',target:'нет',outcome:{actual:'none',verification:'not_applicable',explanation:'остановлено'}}]}),
      reportImage: () => 'data:image/jpeg;base64,/9j/AA=='
    };
  }
});
const w = dom.window, doc = w.document;
const resolution = doc.getElementById('scene-model-resolution');
assert.deepStrictEqual([...resolution.options].map(o=>o.value), ['96','144','192']);
assert.strictEqual(resolution.value,'144','previously saved model input is loaded');
assert.strictEqual(resolution.disabled,false);
resolution.value='192'; resolution.dispatchEvent(new w.Event('change'));
assert.strictEqual(sceneWidth,192,'numeric preset reaches native bridge');
sceneSaveOk=false; resolution.value='96'; resolution.dispatchEvent(new w.Event('change'));
assert.strictEqual(resolution.value,'192','failed native commit restores prior selection');
assert.strictEqual(sceneWidth,192);
sceneSaveThrows=true; resolution.value='144'; resolution.dispatchEvent(new w.Event('change'));
assert.strictEqual(resolution.value,'192','bridge exception also restores prior selection');
sceneSaveThrows=false; sceneSaveOk=true;
w.initSceneModelSettings(); assert.strictEqual(resolution.value,'192','reinitialization restores persisted preset');
sceneWidth=720; w.initSceneModelSettings(); assert.strictEqual(resolution.value,'96','unknown stored values safely display standard');
const getter=w.AndroidHost.sceneModelInputWidth;
w.AndroidHost.sceneModelInputWidth=()=>{throw new Error('read failure');}; w.initSceneModelSettings();
assert.strictEqual(resolution.disabled,true,'unreadable setting is not silently editable');
w.AndroidHost.sceneModelInputWidth=undefined; w.initSceneModelSettings();
assert.strictEqual(resolution.disabled,true,'older APK without bridge cannot pretend to save input settings');
w.AndroidHost.sceneModelInputWidth=getter;sceneWidth=96; w.initSceneModelSettings();
assert.strictEqual(resolution.disabled,false);

doc.querySelector('[onclick="testEquipmentStorage()"]').click();
assert.strictEqual(doc.getElementById('equipment-test-result').textContent, 'Тест пройден');
assert.match(doc.querySelector('#s-scan').textContent, /Герои \(авто\)/i);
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
assert.match(doc.getElementById('optout').textContent, /Сезонные дамагеры по монстрам:.*Эш/);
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
assert(doc.querySelector('#squad-view').textContent.includes('Нет подтверждённых'));
dom.window.close();
console.log('OK: model resolution presets/load/save/rollback/errors; profile rows round-trip, optimizer names, escaping and quoted roster names');
