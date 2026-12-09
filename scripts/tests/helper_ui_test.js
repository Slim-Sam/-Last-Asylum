// NODE_PATH must include jsdom, e.g. npm install --prefix /tmp/helper-js-test jsdom@26.1.0
// NODE_PATH=/tmp/helper-js-test/node_modules node scripts/tests/helper_ui_test.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const {JSDOM} = require('jsdom');

const html = fs.readFileSync(path.join(__dirname, '../../asylum_helper_apk/assets/helper.html'), 'utf8');
const data = fs.readFileSync(path.join(__dirname, '../../asylum_helper_apk/assets/helper_data.json'), 'utf8');
let saved = '';
let oldResolutionCalls = 0;
const dom = new JSDOM(html, {
  url: 'https://helper.test/', runScripts: 'dangerously',
  beforeParse(window) {
    window.AndroidHost = {
      loadData: () => data, loadProfile: () => saved, saveProfile: s => { saved = s; return true; },
      sceneModelInputWidth: () => { oldResolutionCalls++; throw new Error('retired setting'); },
      setSceneModelInputWidth: () => { oldResolutionCalls++; throw new Error('retired setting'); },
      getScans: () => '[]', toggleOverlay: () => false, toast: () => {}, testEquipmentStorage: () => 'Тест пройден',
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
assert(doc.querySelector('#squad-view').textContent.includes('Нет подтверждённых'));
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
for (const stale of ['24 104','3 748 728','171 040','Клиника 376','подтверждённые глобальные'])assert(!unread.textContent.includes(stale));
// Read popup rows must survive as-is, with no old relic split added.
const read=doc.createElement('div');
w.renderHeroBody(read,{name:'Марлена',rarity:'UR',slots:[],attack:'12000',
  stat_popups:{attack:{total:12000,rows:[{label:'Бонус зданий',numeric:12000}]}},
  chart_sections:[{title:'Атака героя',value:'17.3%',rows:[{label:'Прочитанный источник',value:'17.3%'}]}]},'Воин');
assert(read.textContent.includes('12 000'));
assert(read.textContent.includes('Прочитанный источник'));
assert(read.textContent.includes('17.3%'));
assert(!read.textContent.includes('Внутри «Бонуса зданий»'));
assert(!read.textContent.includes('3 135'));
// Refresh after a complete and a partial saved observation: no "fresh current run" claim.
w.AndroidHost.getVerifiedHeroes=()=>JSON.stringify({ok:true,cnn_count:999,total_count:999,heroes:[
 {name:'Марлена',bm:'12000',cnn_inspected:true,inspection_complete:true},
 {name:'Люциус',bm:'11000',cnn_inspected:true,inspection_complete:false}]});
w.refreshVerifiedHeroes();
assert(doc.getElementById('acc-fresh-line').textContent.includes('наблюдениями: 2'));
assert(doc.getElementById('acc-fresh-line').textContent.includes('осмотров: 1'));
assert(!doc.getElementById('acc-fresh-line').textContent.includes('999'));
assert(!doc.getElementById('acc-fresh-line').textContent.includes('свежих'));
assert(doc.getElementById('cnn-heroes-list').textContent.includes('неполный'));
w.AndroidHost.getVerifiedHeroes=()=>{throw Error('offline');};
w.refreshVerifiedHeroes();
assert(doc.getElementById('acc-fresh-line').textContent.includes('Не удалось обновить'));
assert(doc.getElementById('cnn-heroes-list').textContent.includes('Люциус'));
w.AndroidHost.getVerifiedHeroes=()=>JSON.stringify({ok:true,heroes:[]});
w.refreshVerifiedHeroes();
assert(doc.getElementById('acc-fresh-line').textContent.includes('наблюдениями: 0'));
assert(!doc.getElementById('acc-fresh-line').textContent.includes('26'));
w.renderCl();
assert(!w.isOwned('Эш'), 'manual checklist is not proof of ownership');
assert(doc.getElementById('custhero'), 'manual checklist still works for an unread account');
dom.window.close();
console.log('OK: automatic resolution notice, no retired bridge calls; profile rows round-trip, optimizer names, escaping and quoted roster names');
