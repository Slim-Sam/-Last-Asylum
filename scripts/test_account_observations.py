#!/usr/bin/env python3
"""Разделы аккаунта (Ворон, лаборатория, реликвии…) показываются только из моста getAccountObservations().
В APK этого метода нет: страница остаётся «Не считано», значения со снимков в helper.html не зашиты.
Браузерный предпросмотр отдаёт scripts/preview_data/account_from_screens.json. Даты и источники хранятся в данных,
на странице не показываются (игрок 14.12: служебных текстов не надо).
jsdom, без устройства и сборки APK."""
import json, os, subprocess, sys, tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
HTML = ROOT / 'asylum_helper_apk/assets/helper.html'
DATA = ROOT / 'scripts/preview_data/account_from_screens.json'

JS = r'''
const fs=require('fs');const {JSDOM,VirtualConsole}=require(process.argv[2]);
const html=fs.readFileSync(process.argv[3],'utf8');const acc=fs.readFileSync(process.argv[4],'utf8');const data=fs.readFileSync(process.argv[5],'utf8');
const ok=(c,m)=>{if(!c){console.error('FAIL '+m);process.exit(1);}console.log('OK  '+m);};
function run(extra){
  const errors=[];const vc=new VirtualConsole();vc.on('jsdomError',e=>errors.push(e.message));
  const dom=new JSDOM(html,{url:'https://helper.test/',runScripts:'dangerously',virtualConsole:vc,beforeParse(w){
    w.AndroidHost=Object.assign({loadData:()=>data,loadProfile:()=>'',saveProfile:()=>true,getScans:()=>'[]',
      getVerifiedHeroes:()=>JSON.stringify({ok:true,heroes:[]}),reportSessions:()=>'{}',reportSteps:()=>'{}'},extra||{});
  }});
  return {w:dom.window,d:dom.window.document,errors};
}
const A=JSON.parse(acc);
// 1. APK: метода нет — всё как было.
let r=run();
ok(r.d.getElementById('acc-bm').textContent.trim()==='Не считано','APK без getAccountObservations: общая БМ «Не считано»');
ok(/не считано/.test(r.d.getElementById('acc-boosters').textContent),'APK: усилители «не считано»');
ok(!r.d.body.textContent.includes(A.header.total_bm.value),'APK: значение со снимков на странице отсутствует');
ok(r.errors.length===0,'APK: без ошибок JS');
// 2. Мост вернул мусор / бросил исключение — тоже «Не считано», без ошибок.
for (const bad of [()=>'не json',()=>'{"schema":2,"sections":[]}',()=>{throw Error('x')}]) {
  r=run({getAccountObservations:bad});
  ok(r.d.getElementById('acc-bm').textContent.trim()==='Не считано'&&r.errors.length===0,'плохой ответ моста -> «Не считано»');
}
// 3. Предпросмотр: данные со снимков с датами.
r=run({getAccountObservations:()=>acc});
ok(r.d.getElementById('acc-bm').textContent.trim()===A.header.total_bm.value,'общая БМ без служебных пометок');
ok(r.d.getElementById('acc-name').textContent===A.header.title+A.header.badge&&r.d.querySelector('#acc-name .acc-badge').textContent===A.header.badge,'шапка: ник и значок VIP из данных');
ok(r.d.getElementById('acc-fresh-line').style.display==='none','пустая строка под ником скрыта');
ok([...r.d.querySelectorAll('#acc-kpis .plate-kpi .s')].length===A.header.kpis.filter(k=>k.sub).length,'подписи под плашками');
ok(r.d.querySelectorAll('#acc-kpis .plate-kpi').length===5&&r.d.getElementById('acc-kpis').classList.contains('n5'),'5 частей мощи, как в игре');
{const k0=r.d.querySelector('#acc-kpis .plate-kpi.tap');k0.click();const det=r.d.getElementById('acc-kpi-detail');
 ok(det.classList.contains('on')&&det.querySelectorAll('.la-row').length===A.header.kpis[0].rows.length,'нажатие на плашку раскрывает её строки');
 k0.click();ok(!det.classList.contains('on'),'повторное нажатие сворачивает');}
const secs=[...r.d.querySelectorAll('#acc-boosters [data-acc-obs]')];
ok(secs.length===A.sections.length,'разделов '+secs.length);
const rows=[...r.d.querySelectorAll('#acc-boosters .la-row')];
ok(rows.length===A.sections.reduce((n,s)=>n+s.rows.length,0),'все строки разделов на месте');
ok(!/снимок|вручную|Источник:/.test(r.d.getElementById('s-map').textContent),'служебных пометок (снимок, вручную, источник) нет — решение игрока 14.12');
ok(secs[0].classList.contains('open')&&!secs[1].classList.contains('open'),'первый раздел раскрыт');
secs[1].querySelector('.la-acc-hdr').click();ok(secs[1].classList.contains('open'),'раздел раскрывается по нажатию');
ok(r.errors.length===0,'предпросмотр: без ошибок JS');
// 4. Экранирование: разметка из данных не исполняется.
const evil=JSON.parse(acc);evil.sections[0].rows[0].v='<img src=x onerror="window.__x=1">';evil.header.title='<b id="inj">x</b>';
r=run({getAccountObservations:()=>JSON.stringify(evil)});
ok(!r.d.querySelector('#acc-boosters img')&&!r.d.getElementById('inj')&&r.w.__x===undefined,'HTML из данных экранируется');
// 5. Мощь отряда: БМ героев + солдаты (лидерство × БМ солдата) + Ворон + эпиграф; без моста — «не считано».
const H=JSON.stringify({ok:true,heroes:[
  {name:'Марлена',rarity:'UR',bm:'4498908',leadership:'454',level:'150',squad:'1',squad_source:'hero_inspector'},
  {name:'Даскал',rarity:'UR',bm:'4315331',leadership:'454',level:'150',squad:'1',squad_source:'hero_inspector'}]});
r=run({getVerifiedHeroes:()=>H,getAccountObservations:()=>acc});
r.w.refreshVerifiedHeroes();
const sp=A.squad_power, ep=sp.epigraphs.find(e=>e.squad===1);
const want=4498908+4315331+908*sp.soldier_bm+sp.crow_bm+ep.bm;
const pv=r.d.querySelector('#sq-power .la-acc-val');
ok(pv&&pv.textContent.replace(/\D/g,'')===String(want),'мощь отряда = герои + солдаты + Ворон + эпиграф ('+want+')');
ok(r.d.querySelectorAll('#sq-power .la-row').length===4,'состав мощи: 4 строки');
ok(!r.d.getElementById('sq-power').classList.contains('open'),'состав мощи свёрнут');
r.d.querySelector('#sq-power .la-acc-hdr').click();ok(r.d.getElementById('sq-power').classList.contains('open'),'состав мощи раскрывается');
r.d.getElementById('squad-sheet-hdr').click();ok(r.d.getElementById('squad-sheet').classList.contains('collapsed'),'блок отрядов сворачивается');
ok(r.errors.length===0,'отряды: без ошибок JS');
r=run({getVerifiedHeroes:()=>H});r.w.refreshVerifiedHeroes();
ok(r.d.querySelector('#sq-power .la-acc-val').textContent==='не считано'&&r.d.getElementById('sq-power').textContent.includes('8 814 239'),'APK: мощь отряда «не считано», герои посчитаны');
process.exit(0);
'''


def main():
    html = HTML.read_text(encoding='utf-8')
    acc = json.loads(DATA.read_text(encoding='utf-8'))
    assert acc['schema'] == 1 and acc['sections']
    # Значения со снимков не зашиты в страницу (игрок запретил зашитые данные аккаунта).
    leaked = [v for v in [acc['header']['total_bm']['value']] + [s['value'] for s in acc['sections'] if any(ch.isdigit() for ch in s['value'])] if v in html]
    assert not leaked, f'значения со снимков попали в helper.html: {leaked}'
    for refuted in ('[KTG]', 'SlimSam', 'Сервер #35'):
        assert refuted not in DATA.read_text(encoding='utf-8'), refuted
    for s in acc['sections']:
        assert s.get('date') and s.get('source'), s['title']
        for r in s['rows']:
            assert r.get('date'), (s['title'], r['k'])
    print('OK  данные: у каждого раздела источник и дата, у каждой строки дата; опровергнутых полей нет; в helper.html не зашиты')
    jsdom = None
    for c in [str(Path(p) / 'jsdom') for p in os.environ.get('NODE_PATH', '').split(os.pathsep) if p] + \
             ['/tmp/helper-js-test/node_modules/jsdom', '/tmp/helper-browser/node_modules/jsdom', str(ROOT / 'node_modules/jsdom')]:
        if Path(c).exists():
            jsdom = c; break
    assert jsdom, 'jsdom not found'
    with tempfile.NamedTemporaryFile('w', suffix='.js', delete=False) as f:
        f.write(JS)
    subprocess.run(['node', f.name, jsdom, str(HTML), str(DATA), str(ROOT / 'asylum_helper_apk/assets/helper_data.json')], check=True, timeout=180)
    print('test_account_observations: OK')


if __name__ == '__main__':
    main()
