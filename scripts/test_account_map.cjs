// Run with jsdom available, e.g. NODE_PATH=/tmp/account-map-test/node_modules node scripts/test_account_map.cjs
const assert = require('node:assert/strict');
const fs = require('node:fs');
const {JSDOM} = require('jsdom');
const html = fs.readFileSync('КАРТА_АККАУНТА.html', 'utf8');
const dom = new JSDOM(html, {runScripts: 'dangerously'});
const {document: doc} = dom.window;
const data = dom.window.eval('({tree, columns, entries})');
const cols = Array.from(data.columns, ([key, title]) => [key, title]);
const col = title => cols.findIndex(([, name]) => name === title) + 1;
const rows = () => Array.from(doc.querySelectorAll('#body > tr'));
const rowFor = entry => rows()[data.entries.indexOf(entry)];
const marlena = data.entries.find(e => e.depth === 1 && e.node.name === 'Марлена');
const children = data.entries.filter(e => e.parent === marlena.id);
const source = name => children.find(e => e.node.sourceRow && e.node.name === name);
const cell = (entry, title) => rowFor(entry).children[col(title)].textContent;
assert.equal(cols.length, 26); // BM + four absolute stats + 21 percentage groups
assert.equal(doc.querySelectorAll('#head th').length, 27);
assert.equal(dom.window.getComputedStyle(doc.querySelector('table')).tableLayout, 'auto');
for (const th of doc.querySelectorAll('#head th')) assert.equal(dom.window.getComputedStyle(th).width, 'auto');
for (const selector of ['#head th', '#body td', '#body td.empty']) {
  const style = dom.window.getComputedStyle(doc.querySelector(selector));
  assert.equal(style.borderRightStyle, 'solid');
  assert.equal(style.borderRightWidth, '1px');
}
assert.equal(new Set(cols.map(([, title]) => title)).size, cols.length);
assert(!rowFor(source('Бонус уровня')).hidden, 'Marlena sources are visible on opening');
assert.equal(cell(marlena, 'Общая защита героя'), '74 504');
assert.equal(cell(marlena, 'Лидерство'), '454');
assert.equal(cell(marlena, 'Атака героя-воина ↑'), '75,5%');
assert.equal(cell(source('Бонус уровня'), 'Общая защита героя'), '18 427');
assert.equal(cell(source('Бонус уровня'), 'Лидерство'), '350');
assert.equal(cell(source('Бонус снаряжения'), 'Общая защита героя'), '12 094');
assert.equal(cell(source('Бонус снаряжения'), 'Атака героя-воина ↑'), '30,0%');
assert.equal(cell(source('Бонус технологий'), 'Атака героя-воина ↑'), '12,5%');
assert.equal(cell(source('Бонус Ворона'), 'Шанс крита ↑'), '1,0%');
assert.equal(cell(source('Эксклюзивное оружие'), 'Общая защита героя'), '0');
assert.equal(cell(source('Бонус уровня'), 'Шанс крита ↑'), '');
assert.equal(cell(source('Звёздная система'), 'Общее здоровье героя ↑'), '5,0%');
assert.equal(cell(source('Бонус технологий'), 'Получаемый героем физический урон ↓'), '30,0%');
assert(!children.some(e => ['Характеристики','Другие характеристики'].includes(e.node.name)));
assert.equal(children.filter(e => e.node.sourceRow).length, new Set(children.filter(e => e.node.sourceRow).map(e => e.node.name)).size);
// Verify every transposed input value, not just the examples above.
for (const hero of data.tree[0].children) {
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
      assert.equal(sources.find(r => r.node.name === s.name).node[key], s[key]);
    }
  }
  const extra = hero.children.find(b => b.name === 'Другие характеристики');
  for (const stat of extra?.children || []) {
    const key = cols.find(([, title]) => title === stat.name)[0];
    const getPercent = note => note.match(/^\s*([+−-]?\d+(?:[.,]\d+)?%)/)?.[1] ?? null;
    assert.equal(e.node[key], getPercent(stat.note));
    for (const s of stat.children || []) {
      const normalized = dom.window.eval(`sourceName(${JSON.stringify(s.name)})`);
      assert.equal(sources.find(r => r.node.name === normalized).node[key], getPercent(s.note));
    }
  }
}
// Each source now opens its actual composition in the same table.
for (const s of children.filter(e => e.node.sourceRow && e.node.name !== 'Пробуждение героя')) assert(s.node.children?.length);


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
assert.equal(cell(awakening, 'Сопротивление физическому урону'), '3,0%');
assert.equal(cell(awakening, 'Сопротивление энергетическому урону'), '3,0%');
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
assert.equal(marlena.node.bm, '4 442 461', 'Gear total must not replace hero power');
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
assert(source('Бонус технологий').node.children[0].name.includes('не установлен'));
assert(source('Бонус звёздного уровня').node.children.some(c => c.name === 'Звёзды героя · 10'));
assert(source('Бонус уровня').node.children.some(c => c.name === 'Уровень героя · 150'));
for (const sourceName of ['Бонус уровня','Бонус звёздного уровня']) {
 const parent=source(sourceName);
 const child=data.entries.find(e=>e.parent===parent.id);
 assert(child);
 assert(['atk','hp','def','lead'].some(k=>child.node[k]!=null));
 for(const [key,title] of cols.filter(([key])=>['atk','hp','def','lead'].includes(key))) {
  assert.equal(child.node[key],parent.node[key]);
  assert.equal(cell(child,title),cell(parent,title));
 }
}
for(const e of data.entries.filter(e=>/^(Уровень героя ·|Звёзды героя ·)/.test(e.node.name))) {
 assert(['atk','hp','def','lead'].some(k=>e.node[k]!=null), 'No empty level/star detail rows');
}

const relics = source('Реликвии');
assert.equal(relics.node.atk, undefined, 'Do not assign the collection bonus to the hero');
assert(relics.node.children[0].children.some(c => c.name === 'Тяжёлый рыцарь'));
assert(!children.some(e => ['Снаряжение','Навыки','Пробуждение','Эксклюзивное оружие'].includes(e.node.name) && !e.node.sourceRow));
const daskal = data.entries.find(e => e.depth === 1 && e.node.name === 'Даскал');
assert.equal(daskal.node.bonus0, undefined, 'Unknown hero bonuses must not become zero');
assert.equal(cell(data.entries.find(e => e.parent === daskal.id && e.node.name === 'Бонус уровня'), 'Общая защита героя'), '');
doc.getElementById('collapse').click();
assert(rows().slice(1).every(r => r.hidden));
doc.getElementById('expand').click();
assert(rows().every(r => !r.hidden));
for (const row of rows()) assert.equal(row.children.length, cols.length + 1);
for (const cell of doc.querySelectorAll('td.empty')) assert.equal(cell.textContent, '');
console.log('PASS: 26 stat columns; all source values, zeros/unknowns, source composition, gear metadata, default expansion and expand/collapse');
dom.window.close();
