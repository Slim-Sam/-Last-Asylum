// Run with jsdom available, e.g. NODE_PATH=/tmp/account-map-test/node_modules node scripts/test_account_map.cjs
const assert = require('node:assert/strict');
const fs = require('node:fs');
const {JSDOM} = require('jsdom');
const html = fs.readFileSync('КАРТА_АККАУНТА.html', 'utf8');
const dom = new JSDOM(html, {runScripts: 'dangerously'});
const {document: doc} = dom.window;
const data = dom.window.eval('({tree, columns, entries, checks})');
const cols = Array.from(data.columns, ([key, title]) => [key, title]);
const col = title => cols.findIndex(([, name]) => name === title) + 1;
const rows = () => Array.from(doc.querySelectorAll('#body > tr'));
const rowFor = entry => rows()[data.entries.indexOf(entry)];
const marlena = data.entries.find(e => e.depth === 1 && e.node.name === 'Марлена');
const children = data.entries.filter(e => e.parent === marlena.id);
const source = name => children.find(e => e.node.sourceRow && e.node.name === name);
const cell = (entry, title) => rowFor(entry).children[col(title)].textContent;
assert.equal(cols.length, 43); // BM + four hero stats + 21 warrior percentage groups + 5 ranger + 5 sorcerer class columns (отряды 2–3, видео 02–03.12) + damage + three Crow stats + three generic system percentages
assert.equal(doc.querySelectorAll('#head th').length, 44);
// Колонка рейнджера стоит сразу после такой же колонки воина.
for (const stat of ['Атака героя-', 'Урон героя-', 'Здоровье героя-', 'Защита героя-']) {assert.equal(col(stat + 'колдуна ↑'), col(stat + 'воина ↑') + 1);assert.equal(col(stat + 'рейнджера ↑'), col(stat + 'воина ↑') + 2);}
assert.equal(col('Урон героя-рейнджера ↓'), col('Урон героя-воина ↓') + 2);
assert.equal(dom.window.getComputedStyle(doc.querySelector('table')).tableLayout, 'auto');
for (const th of doc.querySelectorAll('#head th')) assert.equal(dom.window.getComputedStyle(th).width, 'auto');
for (const selector of ['#head th', '#body td', '#body td.empty']) {
  const style = dom.window.getComputedStyle(doc.querySelector(selector));
  assert.equal(style.borderRightStyle, 'solid');
  assert.equal(style.borderRightWidth, '1px');
}
assert.equal(new Set(cols.map(([, title]) => title)).size, cols.length);
assert(!rowFor(source('Бонус уровня')).hidden, 'Marlena sources are visible on opening');
assert.equal(cell(marlena, 'Общая защита героя'), '74 717'); // снимок 02.12 ~20:23, архив 202431
assert.equal(cell(marlena, 'Лидерство'), '454');
assert.equal(cell(marlena, 'Атака героя-воина ↑'), '75,5%');
assert.equal(cell(source('Бонус уровня'), 'Общая защита героя'), '18 427');
assert.equal(cell(source('Бонус уровня'), 'Лидерство'), '350');
assert.equal(cell(source('Бонус снаряжения'), 'Общая защита героя'), '12 094');
assert.equal(cell(source('Бонус снаряжения'), 'Атака героя-воина ↑'), '30%');
assert.equal(cell(source('Бонус технологий'), 'Атака героя-воина ↑'), '12,5%');
assert.equal(cell(source('Бонус Ворона'), 'Шанс крита ↑'), '1%');
// Системы, которых у героя нет (HeroInfo v1.0.124), не выводятся: у Марлены нет доп. оружия, у Клэр — ни пробуждения, ни оружия.
const heroSources = name => data.entries.filter(e => e.parent === data.entries.find(h => h.depth === 1 && h.node.name === name).id && e.node.sourceRow).map(e => e.node.name);
assert(!heroSources('Марлена').includes('Эксклюзивное оружие'));
assert(heroSources('Марлена').includes('Пробуждение героя'));
assert(!heroSources('Клэр').includes('Эксклюзивное оружие') && !heroSources('Клэр').includes('Пробуждение героя'));
assert.equal(dom.window.eval("absentSystem({name:'Клэр'},{name:'Эксклюзивное оружие',atk:'5'})"), false, 'non-zero value is never hidden');
assert.equal(dom.window.eval("absentSystem({name:'Даскал'},{name:'Эксклюзивное оружие',atk:'0'})"), false);
assert.equal(dom.window.eval("absentSystem({name:'Клэр'},{name:'Эксклюзивное оружие',atk:'0'})"), true);
assert.equal(cell(source('Бонус уровня'), 'Шанс крита ↑'), '');
assert.equal(cell(source('Звёздная система'), 'Общее здоровье героя ↑'), '5%');
assert.equal(cell(source('Бонус технологий'), 'Получаемый героем физический урон ↓'), '30%');
assert(!children.some(e => ['Характеристики','Другие характеристики'].includes(e.node.name)));
assert.equal(children.filter(e => e.node.sourceRow).length, new Set(children.filter(e => e.node.sourceRow).map(e => e.node.name)).size);
// Verify every transposed input value, not just the examples above.
// Exception: a zero-valued row of a system the hero does not have (awakening / exclusive weapon) is intentionally hidden.
const hiddenZero = (heroName, name, value) => /^0(,0+)?%?$/.test(String(value).trim()) &&
  dom.window.eval(`absentSystem({name:${JSON.stringify(heroName)}},{name:sourceName(${JSON.stringify(name)})})`);
for (const hero of data.tree.flatMap(squad => squad.children || [])) {
  const stats = hero.children?.find(b => b.name === 'Характеристики');
  if (!stats) continue;
  const e = data.entries.find(e => e.depth === 1 && e.node.name === hero.name);
  assert.equal(rowFor(e).querySelector('.note'), null, 'No explanatory paragraphs under hero names');
  assert.equal(e.node.note, '');
  const sources = data.entries.filter(c => c.parent === e.id && c.node.sourceRow);
  for (const stat of stats.children || []) {
    const key = ['atk','hp','def','lead'].find(k => stat[k] != null);
    for (const s of stat.children || []) {
      if (s[key] == null) continue;
      const row = sources.find(r => r.node.name === s.name);
      if (!row) { assert(hiddenZero(hero.name, s.name, s[key]), hero.name + ' / ' + s.name); continue; }
      assert.equal(row.node[key], s[key]);
    }
  }
  const extra = hero.children.find(b => b.name === 'Другие характеристики');
  for (const stat of extra?.children || []) {
    const key = cols.find(([, title]) => title === stat.name)[0];
    const getPercent = note => note.match(/^\s*([+−-]?\d+(?:[.,]\d+)?%)/)?.[1] ?? null;
    assert.equal(e.node[key], getPercent(stat.note));
    for (const s of stat.children || []) {
      const normalized = dom.window.eval(`sourceName(${JSON.stringify(s.name)})`);
      const row = sources.find(r => r.node.name === normalized);
      if (!row) { assert(hiddenZero(hero.name, normalized, getPercent(s.note)), hero.name + ' / ' + normalized); continue; }
      assert.equal(row.node[key], getPercent(s.note));
    }
  }
}
// Only actual multi-object compositions have children; no placeholder branches.
assert.equal(doc.querySelectorAll('#body .note').length,0);


const honor=source('Бонус Зала чести');
const honorMembers=data.entries.filter(e=>e.parent===honor.id);
assert.equal(honorMembers.length,15);
assert.equal(cell(honor,'Общее здоровье героя'),'153 440');
assert.equal(honorMembers.reduce((sum,e)=>sum+Number(e.node.hp.replace(/ /g,'')),0),153440);
assert.equal(honorMembers.find(e=>e.node.name.startsWith('Марлена ·')).node.hp,'11 520');
assert.equal(honorMembers.find(e=>e.node.name.startsWith('Клэр ·')).node.hp,'69 120');
for(const e of honorMembers){
 assert.equal(e.node.children,undefined);
 assert.equal(rowFor(e).querySelector('.note'),null);
 assert.equal(Number(e.node.hp.replace(/ /g,'')),e.node.honorLevel*e.node.healthPerHonorLevel);
}
assert(honorMembers.every(e=>rowFor(e).hidden));
rowFor(honor).querySelector('button').click();
assert(honorMembers.every(e=>!rowFor(e).hidden));
rowFor(honor).querySelector('button').click();
const awakening=source('Пробуждение героя');
assert.equal(awakening.node.children, undefined);
assert.equal(rowFor(awakening).querySelector('button'), null);
assert.equal(rowFor(awakening).querySelector('.note'), null);
assert.equal(rowFor(awakening).querySelector('.label').textContent, 'Пробуждение героя · ур. 21 · предел навыка 35');
assert.equal(cell(awakening, 'Общая атака героя'), '4 753');
assert.equal(cell(awakening, 'Общее здоровье героя'), '476 586');
assert.equal(cell(awakening, 'Общая защита героя'), '6 506');
assert.equal(cell(awakening, 'Сопротивление физическому урону'), '3%');
assert.equal(cell(awakening, 'Сопротивление энергетическому урону'), '3%');
for(const e of data.entries.filter(e=>e.node.sourceRow && e.node.name==='Пробуждение героя')) {
 assert.equal(e.node.children, undefined, 'No split awakening property rows for any hero');
 assert.equal(rowFor(e).querySelector('.note'), null);
}
const gear = source('Бонус снаряжения');
const gearItems = data.entries.filter(e => e.parent === gear.id);
assert.equal(gearItems.length, 4, 'Only the shown four items, no historical loadouts');
for(const hero of data.entries.filter(e => e.depth === 1)) {
 const src=data.entries.find(e => e.parent === hero.id && e.node.name === 'Бонус снаряжения');
 if(!src)continue;
 const items=data.entries.filter(e => e.parent === src.id);
 assert(!items.some(e => /Комплект в бою|Другой комплект/.test(e.node.name)));
}
const expectedStars={
 'Даскал':[[0,0],[2,2],[0,0],[2,0]],
 'Артур':[[0,1],[2,0],[0,0],[2,0]],
 'Марлена':[[5,0],[0,0],[5,0],[0,0]],
 'Клэр':[[4,0],[0,0],[4,0],[0,0]],
 'Харпер':[[0,0],[0,0],[0,0],[0,0]]
};
for (const [heroName, readings] of Object.entries(expectedStars)) {
 const raw = data.tree[0].children.find(h => h.name === heroName);
 const rawItems=raw.children.find(b => b.name === 'Снаряжение').children;
 ['Меч','Броня','Перчатки / наручи','Сапоги'].forEach((slot,i)=>{
  const item=rawItems.find(x=>x.name===slot);
  assert.equal(item.fullStars,readings[i][0]);assert.equal(item.starStep,readings[i][1]);
  assert(item.starEvidence.file.endsWith('.png'));
  const label=dom.window.equipmentDetail(item).name;
  assert(!label.includes('?'), 'All shown equipment star steps have been read');
  if(item.fullStars<5)assert(label.endsWith(`${item.fullStars}★ + ${item.starStep}/5`));
 });
}
const progressFixture={name:'Меч',note:'UR · ур. 44 · 2★',starStep:3};
assert(dom.window.equipmentDetail(progressFixture).name.endsWith('2★ + 3/5'));
assert(dom.window.equipmentDetail({...progressFixture,starStep:0}).name.endsWith('2★ + 0/5'));
assert(dom.window.equipmentDetail({...progressFixture,starStep:undefined}).name.endsWith('2★ + ?/5'));

assert.equal(cell(gear, 'БМ'), '1 131 456');
assert.equal(gear.node.bm, '1 131 456');
assert.equal(marlena.node.bm, '4 451 787', 'Gear total must not replace hero power');
const rawMarlena = data.tree[0].children.find(h => h.name === 'Марлена');
assert.equal(dom.window.equipmentPower(rawMarlena), '1 131 456');
const incompleteGear = JSON.parse(JSON.stringify(rawMarlena));
incompleteGear.children.find(b => b.name === 'Снаряжение').children.find(i => i.name === 'Меч').bm = null;
assert.equal(dom.window.equipmentPower(incompleteGear), null, 'Missing BM must not produce a partial total');
const historicalGear = JSON.parse(JSON.stringify(rawMarlena));
historicalGear.children.find(b => b.name === 'Снаряжение').children.push({name:'Исторический комплект',bm:'999999999'});
assert.equal(dom.window.equipmentPower(historicalGear), '1 131 456');

assert(gearItems.some(e => e.node.name === 'Меч · MR · ур. 60 · 5★'));
assert(gearItems.some(e => e.node.name === 'Перчатки / наручи · MR · ур. 60 · 5★'));
assert(gearItems.some(e => e.node.name === 'Броня · UR · ур. 44 · 0★ + 0/5'));
assert(gearItems.some(e => e.node.name === 'Сапоги · UR · ур. 44 · 0★ + 0/5'));
const sword = gearItems.find(e => e.node.name.startsWith('Меч ·'));
const armor = gearItems.find(e => e.node.name.startsWith('Броня ·'));
const gloves = gearItems.find(e => e.node.name.startsWith('Перчатки / наручи ·'));
assert.equal(cell(sword, 'Общая атака героя'), '12 904');
assert.equal(cell(sword, 'Общая защита героя'), '7 663');
assert.equal(cell(sword, 'Атака героя-воина ↑'), '15%');
assert.equal(cell(sword, 'Шанс крита ↑'), '40%');
assert.equal(cell(sword, 'Урон контратаки ↑'), '10%');
assert.equal(cell(sword, 'Общая атака героя ↑'), '', 'Do not confuse equipment attack with the general star-system multiplier');
assert.equal(cell(armor, 'Здоровье героя-воина ↑'), '8,5%');
assert.equal(cell(armor, 'Защита героя-воина ↑'), '8,5%');
assert.equal(cell(armor, 'Сопротивление физическому урону'), '20%');
assert.equal(cell(gloves, 'Атака героя-воина ↑'), '15%');
assert.equal(cell(gloves, 'Получаемый от контратаки урон ↓'), '5%');
assert.equal(cell(gloves, 'Сопротивление физическому урону'), '20%');
assert.equal(cell(gloves, 'Сопротивление энергетическому урону'), '20%');
for(const item of gearItems.slice(0,4)) {
  assert.equal(item.node.children, undefined, 'Equipment items are single total rows');
  assert.equal(data.entries.some(e => e.parent === item.id), false);
  assert.equal(rowFor(item).querySelector('button'), null);
  assert.equal(rowFor(item).querySelector('.note'), null);
}
assert(rawMarlena.children.find(b => b.name === 'Снаряжение').children[0].children.some(c => c.name === 'Базовые характеристики'), 'Keep original evidence in raw data');
assert(gearItems.every(e => rowFor(e).hidden));
rowFor(gear).querySelector('button').click();
assert(gearItems.every(e => !rowFor(e).hidden));
rowFor(gear).querySelector('button').click();
assert(gearItems.every(e => rowFor(e).hidden));
for(const sourceName of ['Бонус уровня','Бонус звёздного уровня']) {
 const parent=source(sourceName);
 assert.equal(parent.node.children,undefined,'Single object stays in one row');
 assert(rowFor(parent).querySelector('.label').textContent.includes(sourceName==='Бонус уровня'?'ур. 150':'10★'));
}
const relics=source('Реликвии');
assert.equal(relics,undefined,'Unknown hero relic contribution is not replaced by account collection');
assert(!children.some(e => ['Снаряжение','Навыки','Пробуждение','Эксклюзивное оружие'].includes(e.node.name) && !e.node.sourceRow));
// 02.12: Даскал (202431), Артур и Клэр (205321), Харпер и Синтия (212950) сняты полностью — героев отряда 1 без разбора нет.
const harper = data.entries.find(e => e.depth === 1 && e.node.name === 'Харпер');
assert.equal(harper.node.bm, '3 245 153');
assert.equal(cell(harper, 'Атака героя-воина ↑'), '62,5%');
assert.equal(cell(harper, 'Сопротивление физическому урону'), '30,8%');
assert(data.entries.some(e=>e.parent===harper.id&&e.node.name==='Бонус уровня'));
// Синтия — отряд 2 (рейнджер): подсказки ATK/HP/DEF (212950) + панель процентов из видео 232441/232536.
const squad2 = data.entries.find(e => e.depth === 0 && e.node.name === 'Отряд 2');
assert(squad2, 'Second squad row');
const cynthia = data.entries.find(e => e.parent === squad2.id && e.node.name === 'Синтия');
assert.equal(cynthia.node.bm, '2 821 041');
assert.equal(cell(cynthia, 'Атака героя-воина ↑'), '', 'Ranger has no warrior percentage values');
assert.equal(cell(cynthia, 'Атака героя-рейнджера ↑'), '52%');
assert.equal(cell(cynthia, 'Защита героя-рейнджера ↑'), '45%');
assert.equal(cell(cynthia, 'Сопротивление физическому урону'), '7%');
assert.equal(cell(harper, 'Атака героя-рейнджера ↑'), '', 'Warrior has no ranger percentage values');
const cynSource = name => data.entries.find(e => e.parent === cynthia.id && e.node.name === name);
assert.equal(cell(cynSource('Бонус снаряжения'), 'Атака героя-рейнджера ↑'), '10%');
assert.equal(cell(cynSource('Пробуждение героя'), 'Сопротивление энергетическому урону'), '1%');
assert.equal(cell(cynSource('Бонус технологий'), 'Защита героя-рейнджера ↑'), '7%');
const cynAwake = data.entries.find(e => e.parent === cynthia.id && e.node.name === 'Пробуждение героя');
assert.equal(cell(cynAwake, 'Общее здоровье героя'), '84 480');
assert(rowFor(cynAwake).querySelector('.label').textContent.includes('ур. 1'));
assert(!data.entries.some(e => e.parent === cynthia.id && e.node.name === 'Эксклюзивное оружие'), 'No exclusive weapon row for Cynthia');
const arthur = data.entries.find(e => e.depth === 1 && e.node.name === 'Артур');
assert.equal(arthur.node.bm, '3 727 503');
assert.equal(cell(arthur, 'Атака героя-воина ↑'), '62,6%');
const arthurAwake = data.entries.find(e => e.parent === arthur.id && e.node.name === 'Пробуждение героя');
assert.equal(cell(arthurAwake, 'Общая атака героя'), '0', 'Arthur has the awakening system at level 0: explicit zero stays');
assert(rowFor(arthurAwake).querySelector('.label').textContent.includes('ур. 0'));
const daskal = data.entries.find(e => e.depth === 1 && e.node.name === 'Даскал');
const daskalSrc = name => data.entries.find(e => e.parent === daskal.id && e.node.sourceRow && e.node.name === name);
assert.equal(daskal.node.bm, '4 229 746');
assert.equal(cell(daskal, 'Общее здоровье героя'), '12 457 432');
assert.equal(cell(daskal, 'Атака героя-воина ↑'), '72,5%');
assert.equal(cell(daskalSrc('Эксклюзивное оружие'), 'Общее здоровье героя'), '806 400');
assert.equal(cell(daskalSrc('Эксклюзивное оружие'), 'Получаемый героем физический урон ↓'), '10%');
assert.equal(daskalSrc('Пробуждение героя'), undefined, 'Daskal has no awakening system: zero row hidden');
assert.equal(cell(daskalSrc('Бонус Ворона'), 'Общая атака героя'), '24 104');
assert.equal(cell(source('Бонус Ворона'), 'Общее здоровье героя'), '3 748 728', 'Marlena Crow bonus = Crow own share + hero bonus (02.12)');
// 03.12: отряды 2 и 3 полностью (экран «Отряды» ~01:17; герои — ЗНАНИЯ/34).
const squadHeroes=name=>{const sq=data.entries.find(e=>e.depth===0&&e.node.name===name);return [...data.entries.filter(e=>e.parent===sq.id&&!e.node.referenceOnly).map(e=>e.node.name)]};
assert.deepEqual(squadHeroes('Отряд 2'),['Синтия','Красная Леди','Шэдоу','Гриффит','Эш']);
assert.deepEqual(squadHeroes('Отряд 3'),['Анни','Джокер','Хастар','Белла','Селия']);
const annie=data.entries.find(e=>e.depth===1&&e.node.name==='Анни');
assert.equal(cell(annie,'Атака героя-колдуна ↑'),'43%');assert.equal(cell(annie,'Атака героя-воина ↑'),'');
assert.equal(cell(data.entries.find(e=>e.parent===annie.id&&e.node.name==='Пробуждение героя'),'Общая атака героя'),'760');
doc.getElementById('collapse').click();
assert.equal(rows().filter(r => !r.hidden).length, 4, 'Collapsed: three squad rows + account systems row');
doc.getElementById('expand').click();
assert(rows().every(r => !r.hidden));
for (const row of rows()) assert.equal(row.children.length, cols.length + 1);
for (const cell of doc.querySelectorAll('td.empty')) assert.equal(cell.textContent, '');
// Same parser/formatter and exact fixed-point arithmetic everywhere.
for(const [input,output] of [['1 234,50','1 234,5'],['+5.175%','5,175%'],['0','0'],['0,0%','0%'],['−2','-2']])assert.equal(dom.window.formatMetric(input),output);
for(const input of [null,undefined,'','неизвестно','+250 ATK','1,2345678'])assert.equal(dom.window.metricNumber(input),null);
assert.equal(dom.window.metricNumber('0,1%')+dom.window.metricNumber('0,2%'),dom.window.metricNumber('0,3%'));
const checks=Array.from(data.checks);
const mismatches=checks.filter(c=>c.state==='mismatch');
// 02.12 21:29: разница 3 (> допуска ±2) — значения сверены по подсказке и панели; храним как есть, не подгоняем.
assert.deepEqual(mismatches.map(c=>[c.scope,c.key,c.delta]),[['Харпер','atk',3e6],['Харпер','hp',3e6],['Синтия','hp',3e6],['Селия','hp',3e6]]);
const rounded=checks.filter(c=>c.state==='rounding');assert.equal(rounded.length,107); // 03.12: +63 герои отрядов 2–3 (ЗНАНИЯ/34)
 // 02.12 20:23: +7 Даскал; 20:48: +7 Артур, +3 Клэр (здоровье героя и вещей, защита вещей)
for(const name of ['Марлена','Клэр'])assert.equal(rounded.find(c=>c.scope===name&&c.key==='atk').delta,2e6);
assert.equal(rounded.find(c=>c.scope==='Клэр'&&c.key==='def').delta,2e6);
assert.equal(rounded.find(c=>c.scope==='Марлена'&&c.key==='def').delta,1e6);
for(const [key,delta] of [['atk',2],['hp',2],['def',1]])assert.equal(rounded.find(c=>c.scope==='Даскал'&&c.key===key).delta,delta*1e6);
assert.equal(checks.find(c=>c.scope==='Даскал'&&c.key==='lead').state,'match');
assert.equal(rounded.find(c=>c.scope==='Марлена'&&c.key==='hp').delta,2e6);
const claireHp=checks.find(c=>c.scope==='Клэр'&&c.key==='hp');
assert.equal(claireHp.state,'rounding');assert.equal(claireHp.delta,2e6,'02.12: new panel has no survivor HP row, sum is complete');
for(const [key,delta] of [['atk',1],['hp',1],['def',2]])assert.equal(rounded.find(c=>c.scope==='Марлена / снаряжение'&&c.key===key).delta,delta*1e6);
assert.equal(checks.filter(c=>c.state==='match').length,519); // 03.12: +273 герои отрядов 2–3 // 03.12: +46 технологии лаборатории (5 воинов × 8 колонок + Синтия × 6) // видео 23:24: +21 проценты Синтии, +4 вещи Синтии (ATK/HP/DEF рейнджера, крит) // 21:29: +37 Харпер и Синтия // 02.12: +33 Даскал; 20:48: +40 Артур и Клэр
// 03.12: «Бонус технологий» раскрывается до узлов лаборатории (уровни — снимки 02.12, значения — CollegeTechLevel).
const labChecks=checks.filter(c=>c.scope.endsWith(' / технологии'));
assert.equal(labChecks.filter(c=>['Марлена','Даскал','Артур','Клэр','Харпер','Синтия'].includes(c.scope.split(' / ')[0])).length,46);assert(labChecks.every(c=>c.state==='match'),'tech rows sum exactly to the hero window');
assert.equal(checks.filter(c=>c.state==='derived').length,31); // 03.12: +8 суммы личных экранов отрядов 2–3, +9 БМ вещей новых героев // +2 Харпер 663 388, Синтия 225 939 // +1 БМ вещей Даскала 897 472; +2 Артур 896 089, Клэр 1 067 817
assert.equal(checks.filter(c=>c.state==='partial').length,55); // 03.12: +43 — проценты, которых нет на вещах (SSR, урон по монстрам) или не сняты (Селия: лидерство) // −4: проценты вещей Синтии теперь сверяются с панелью
assert.equal(doc.querySelectorAll('#checks-body tr').length,checks.length);
assert.equal(rowFor(marlena).querySelectorAll('.mismatch').length,0);
assert.equal(rowFor(gear).querySelectorAll('.mismatch').length,0);
const systems=data.entries.find(e=>e.node.name==='Аккаунт · общие системы (справочно, не отряд)');
assert.equal(systems.depth,0,'Account systems are not inside a squad');
const sysChildren=data.entries.filter(e=>e.parent===systems.id);
const crowPower=sysChildren.find(e=>e.node.name==='Ворон · БМ · ур. 135');
assert(crowPower);
const powerParts=data.entries.filter(e=>e.parent===crowPower.id);
assert.deepEqual(Array.from(powerParts,e=>[e.node.name,e.node.bm]),[
 ['Уровень Ворона','4 037 083'],['Снаряжение Ворона','2 214 430'],['Набор Ворона','97 300'],['Навык эпиграфа Ворона','2 410 000']
]);
assert.equal(cell(crowPower,'БМ'),'8 758 813');
assert.equal(powerParts.reduce((sum,e)=>sum+dom.window.metricNumber(e.node.bm),0),dom.window.metricNumber(crowPower.node.bm));
for(const e of powerParts){
 assert.equal(e.node.children,undefined,'BM categories are terminal rows');
 assert.equal(rowFor(e).querySelector('button'),null);
 assert.equal(e.node.evidence.file,'screens/troops_1796114673756.png');
 for(const title of ['Общая атака героя','Общее здоровье героя','Общая защита героя'])assert.equal(cell(e,title),'');
}
const powerCheck=checks.find(c=>c.scope==='Аккаунт / БМ Ворона');
assert.equal(powerCheck.state,'match');assert.equal(powerCheck.delta,0);
const crowPanels=sysChildren.find(e=>e.node.name==='Ворон · панели характеристик, не состав БМ');
assert(crowPanels);assert.equal(cell(crowPanels,'БМ'),'');
// Reveal just Crow's actual breakdown, independently of reference panels.
doc.getElementById('collapse').click();
rowFor(data.entries[0]).querySelector('button').click();
rowFor(systems).querySelector('button').click();
assert(!rowFor(crowPower).hidden);assert(powerParts.every(e=>rowFor(e).hidden));
rowFor(crowPower).querySelector('button').click();
assert(powerParts.every(e=>!rowFor(e).hidden));
assert(data.entries.filter(e=>e.parent===crowPanels.id).every(e=>rowFor(e).hidden));
rowFor(crowPower).querySelector('button').click();
assert(powerParts.every(e=>rowFor(e).hidden));
doc.getElementById('expand').click();
const vip=sysChildren.find(e=>e.node.name==='VIP · ур. 11');
assert.equal(cell(vip,'Атака героя ↑ · панель системы'),'2,5%');
assert.equal(cell(vip,'Атака героя-воина ↑'),'','Do not infer generic system bonus classification');
assert.equal(cell(vip,'Общая атака героя ↑'),'','Do not confuse generic bonus labels with the star-system multiplier');
const crow=data.entries.find(e=>e.node.name.startsWith('Развитие Ворона'));
assert.equal(cell(crow,'Атака Ворона'),'8 153');assert.equal(cell(crow,'Общая атака героя'),'');
const crowGear=data.entries.find(e=>e.parent===crowPanels.id&&e.node.name.startsWith('Снаряжение Ворона'));
assert.equal(cell(crowGear,'Наносимый героем урон ↑'),'5,175%');
assert.equal(cell(crowGear,'Здоровье героя ↑ · панель системы'),'8%');
assert.equal(cell(crowGear,'Атака героя ↑ · панель системы'),'5%');
// Реликвии: каждая открытая реликвия — строка; закрытые не выводим; итог «Обзора» = сумма реликвий (floor).
const relicView=data.entries.find(e=>e.node.name.startsWith('Реликвии · коллекция аккаунта'));
const relicList=data.entries.filter(e=>e.parent===relicView.id);
assert.equal(relicList.length,24);assert(!data.entries.some(e=>['Сфинкс','Глаз демона','Синий Щелкунчик'].includes(e.node.name)),'Closed relics are hidden');
const knight=relicList.find(e=>e.node.name==='Тяжелый рыцарь');
assert.equal(cell(knight,'Общее здоровье героя'),'51 000');assert.equal(cell(knight,'Урон крита ↑'),'','Level 2 has no crit bonus');
assert.notEqual(knight.node.hp,'102 000','Do not use upgrade previews');
assert(rowFor(relicList.find(e=>e.node.name==='Карманные часы')).querySelector('.label').textContent.includes('Очередь отправки на Тайные операции +3'));
for(const [name,title,value] of [['Панацея','Общая защита героя','2 153'],['Панацея','Урон по монстрам ↑','1,54%'],['Эполет колдуна','Общая атака героя','409'],['Эполет воина','Общее здоровье героя','60 066'],['Эполет рейнджера','Общая защита героя','403'],['Зуб зверя','Общее здоровье героя','59 814'],['Светоч эпохи','Лидерство','2']])
 assert.equal(cell(relicList.find(e=>e.node.name===name),title),value);
for(const scope of ['Марлена / реликвии','Даскал / реликвии','Артур / реликвии','Клэр / реликвии','Аккаунт / реликвии']){
 const own=checks.filter(c=>c.scope===scope);assert.equal(own.length,5);
 assert.deepEqual(own.map(c=>c.state),['match','rounding','rounding','match','match']); // 02.12: защита 4 444 против 4 443
}
const claire=data.entries.find(e=>e.depth===1&&e.node.name==='Клэр');
const building=data.entries.find(e=>e.parent===claire.id&&e.node.name==='Бонус зданий');
const [hall,sanct,statue,rest]=data.entries.filter(e=>e.parent===building.id);
assert.equal(hall.node.name,'Зал реликвий · открытые реликвии');
assert.equal(data.entries.filter(e=>e.parent===hall.id).length,23,'Economy-only relic is not a hero stat row');
assert.equal(sanct.node.name,'Святилище · ур. 30');
for(const [title,value] of [['Общая атака героя','723'],['Общее здоровье героя','50 500'],['Общая защита героя','723'],['Лидерство','']])assert.equal(cell(sanct,title),value);
assert.equal(statue.node.name,'Статуя воина · ур. 30');
for(const [title,value] of [['Общая атака героя','723'],['Общее здоровье героя','151 500'],['Общая защита героя','723'],['Лидерство','100']])assert.equal(cell(statue,title),value);
// Клэр 02.12 20:48: здания 4 581/695 551/5 904/102 − реликвии 3 135/493 551/4 443/2 − Святилище − статуя: остаётся только защита 15.
assert.equal(rest.node.name,'Остаток · источник не установлен');
for(const [title,value] of [['Общая атака героя',''],['Общее здоровье героя',''],['Общая защита героя','15'],['Лидерство','']])assert.equal(cell(rest,title),value);
const gearOf=name=>{const hero=data.entries.find(e=>e.depth===1&&e.node.name===name);const g=data.entries.find(e=>e.parent===hero.id&&e.node.name==='Бонус снаряжения');return data.entries.filter(e=>e.parent===g.id)};
const claireSword=gearOf('Клэр').find(e=>e.node.name.startsWith('Меч'));
assert.equal(cell(claireSword,'Общая атака героя'),'12 195');assert.equal(cell(claireSword,'Шанс крита ↑'),'39%');
// 02.12 20:48: броня и сапоги Клэр сняты напрямую (раньше — только сравнение с вещами Марлены).
assert.equal(cell(gearOf('Клэр').find(e=>e.node.name.startsWith('Броня')),'Общее здоровье героя'),'536 715');
assert.equal(cell(gearOf('Клэр').find(e=>e.node.name.startsWith('Перчатки')),'Общая атака героя'),'8 770');
assert.equal(cell(gearOf('Артур').find(e=>e.node.name.startsWith('Броня')),'Общее здоровье героя'),'991 747');
const daskalArmor=gearOf('Даскал').find(e=>e.node.name.startsWith('Броня'));
assert.equal(cell(daskalArmor,'Общее здоровье героя'),'1 009 747');assert.equal(cell(daskalArmor,'Сопротивление физическому урону'),'30%');
// 02.12 20:23: все четыре вещи Даскала с карточек (архив 202431, кадры 53–68).
const daskalGear=gearOf('Даскал');
assert.equal(cell(daskalGear.find(e=>e.node.name.startsWith('Меч')),'Общая атака героя'),'3 936');
assert.equal(cell(daskalGear.find(e=>e.node.name.startsWith('Перчатки')),'Сопротивление энергетическому урону'),'10,8%');
assert.equal(cell(daskalGear.find(e=>e.node.name.startsWith('Сапоги')),'Общая защита героя'),'6 302');
assert.equal(data.entries.find(e=>e.parent===daskal.id&&e.node.name==='Бонус снаряжения').node.bm,'897 472');
assert.equal(data.entries.filter(e=>/^(Меч|Броня|Перчатки \/ наручи|Сапоги) ·/.test(e.node.name)).length,60); // 20 отряда 1 + 4 Синтии + 36 героев отрядов 2–3 (03.12)
// 02.12 21:29: вещи Харпер и Синтии с карточек (архив 212950).
assert.equal(cell(gearOf('Харпер').find(e=>e.node.name.startsWith('Меч')),'Общая атака героя'),'3 936');
assert.equal(cell(gearOf('Харпер').find(e=>e.node.name.startsWith('Меч')),'Шанс крита ↑'),'22%');
const cynGear=gearOf('Синтия');
assert(cynGear.find(e=>e.node.name.startsWith('Меч')).node.name.includes('ур. 20'));
assert.equal(cell(cynGear.find(e=>e.node.name.startsWith('Броня')),'Общее здоровье героя'),'223 210');
assert.equal(cell(cynGear.find(e=>e.node.name.startsWith('Броня')),'Здоровье героя-воина ↑'),'','Ranger item percent stays out of warrior columns');
assert.equal(cell(cynGear.find(e=>e.node.name.startsWith('Броня')),'Здоровье героя-рейнджера ↑'),'3,75%','Ranger item percent goes to ranger column');
assert.equal(cell(cynGear.find(e=>e.node.name.startsWith('Меч')),'Атака героя-рейнджера ↑'),'5%');
assert.equal(checks.find(c=>c.scope==='Синтия / снаряжение'&&c.key===cols[col('Атака героя-рейнджера ↑')-1][0]).state,'match','Sword 5% + bracers 5% = panel 10%');
assert.equal(cell(cynGear.find(e=>e.node.name.startsWith('Перчатки')),'Сопротивление физическому урону'),'6%');
for(const e of data.entries){
 const descendants=data.entries.filter(c=>c.parent===e.id);
 assert.equal(new Set(descendants.map(c=>c.node.name)).size,descendants.length,'No duplicate direct objects');
 if(!descendants.length&&!dom.window.hasMetrics(e.node)&&!e.node.economyOnly)assert(/^(Меч|Броня|Перчатки \/ наручи|Сапоги) ·/.test(e.node.name),'No blank placeholders beyond known equipment objects');
}
// Rebuilding must not change raw evidence or recursively count descendants.
const rawBefore=JSON.stringify(data.tree);dom.window.tableView(data.tree);assert.equal(JSON.stringify(data.tree),rawBefore);assert.equal(dom.window.eval('checks.length'),checks.length,'Rebuild is idempotent');
dom.window.compareTotal({name:'partial',hp:'10'},'hp',[{hp:'10'},{hp:null}]);
assert.equal(dom.window.eval('checks.at(-1).state'),'partial','Matching known parts must not hide an unknown');
dom.window.compareTotal({name:'zero',hp:'0'},'hp',[{hp:'0'}]);
assert.equal(dom.window.eval('checks.at(-1).state'),'match','Explicit zeros are valid values');
for(const delta of [-3,-2,-1,0,1,2,3]){
 dom.window.compareTotal({name:'tolerance',hp:String(10+delta)},'hp',[{hp:'10'}]);
 assert.equal(dom.window.eval('checks.at(-1).state'),delta===0?'match':Math.abs(delta)<=2?'rounding':'mismatch');
 assert.equal(dom.window.eval('checks.at(-1).delta'),delta*1e6);
}
dom.window.compareTotal({name:'percent',bonus0:'12%'},'bonus0',[{bonus0:'10%'}]);
assert.equal(dom.window.eval('checks.at(-1).state'),'mismatch','Absolute tolerance is not a 2 percentage point tolerance');
dom.window.compareTotal({name:'partial tolerance',hp:'12'},'hp',[{hp:'10'},{hp:null}]);
assert.equal(dom.window.eval('checks.at(-1).state'),'partial','Rounding does not hide missing components');
assert(doc.querySelector('#checks-summary').textContent.includes('107 в пределах округления · 4 расхождений'));
console.log('PASS: 43 metric columns (5 ranger, 5 sorcerer); squads 1–3 (15 heroes), account systems outside squads; unified formatting/calculation, 107 rounding tolerances, 24 relics, 4 known mismatches (delta 3), partial/derived checks, Crow BM breakdown, all heroes/systems, 60 gear items, zeros/unknowns, controls');
dom.window.close();
