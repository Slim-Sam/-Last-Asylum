#!/usr/bin/env python3
"""Разделы аккаунта (Ворон, лаборатория, реликвии…) показываются только из моста getAccountObservations().
С 1.0.64 APK заполняет мост сам (PowerDetailsReader: окно «Подробности мощи»); пустая база — «Не считано».
Значения со снимков в helper.html не зашиты.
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
ok(A.header.kpis.every(k=>k.rows.reduce((t,x)=>t+Number(x.v.replace(/\D/g,'')),0)===Number(k.v.replace(/\D/g,''))),'пункты каждой плашки в сумме дают её мощь');
{const m=r.d.getElementById('acc-modal');ok(m.hidden,'окно разбивки закрыто по умолчанию');
 const all=[...r.d.querySelectorAll('#acc-kpis .plate-kpi.tap')];ok(all.length===5,'все 5 плашек нажимаются');
 all.forEach((el,i)=>{el.click();const K=A.header.kpis[i];
   ok(!m.hidden&&r.d.getElementById('acc-modal-title').textContent===K.k&&m.querySelectorAll('.pw-item').length===K.rows.length
     &&[...m.querySelectorAll('.pw-why')].length===K.rows.length,'окно «'+K.k+'»: '+K.rows.length+' пункт(ов) с пояснением');
   r.d.getElementById('acc-modal-x').click();ok(m.hidden,'закрывается крестиком');});
 all[0].click();m.dispatchEvent(new r.w.MouseEvent('click',{bubbles:true}));ok(m.hidden,'закрывается нажатием мимо окна');
 all[0].click();r.d.dispatchEvent(new r.w.KeyboardEvent('keydown',{key:'Escape'}));ok(m.hidden,'закрывается по Esc');
 const ev=JSON.parse(acc);ev.header.kpis[0].rows[0].why='<img src=x onerror="window.__y=1">';
 const r2=run({getAccountObservations:()=>JSON.stringify(ev)});r2.d.querySelector('#acc-kpis .plate-kpi.tap').click();
 ok(!r2.d.querySelector('#acc-modal img')&&r2.w.__y===undefined,'пояснения экранируются');}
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
// 6. Окно мощи: пункты героев раскрываются по каждому герою (формулы игры), Ворон — из данных.
{const pop=(a,d,h)=>({rows:[{label:'Бонус уровня',value:a},{label:'Бонус звездного уровня',value:d}]});
 const HP=JSON.stringify({ok:true,heroes:[
  {name:'Марлена',rarity:'UR',level:'150',skills:{levels:[36,36,36,36,1],stars:[3,3,3,3,1]},
   stat_popups:{attack:pop(33504,9567),defense:pop(18427,5262),health:pop(1644439,469760)},
   slots:[{equipped:true,slot_name_ru:'Меч',bm:355823},{equipped:true,slot_name_ru:'Броня',bm:193507},{equipped:false,bm:999}]},
  {name:'Уильям',rarity:'SR',level:'50',skills:{levels:[1,1,1,0,0],stars:[2,2,2,0,0]}}]});
 const q=run({getVerifiedHeroes:()=>HP,getAccountObservations:()=>acc});q.w.refreshVerifiedHeroes();
 q.d.querySelector('#acc-kpis .plate-kpi[data-kpi="0"]').click();
 const it=[...q.d.querySelectorAll('#acc-modal .pw-item')];
 ok(it.every(x=>x.classList.contains('has-parts')),'все 5 пунктов героев раскрываются');
 ok(!it[0].classList.contains('open'),'пункты свёрнуты по умолчанию');
 it[1].querySelector('.pw-item-top').click();ok(it[1].classList.contains('open'),'нажатие на пункт раскрывает его');
 const val=(x,i)=>x.querySelectorAll('.pw-part-v')[i].textContent.replace(/\D/g,'');
 // навыки: Марлена UR 4×(28000+1500·36)+10000=338000; Уильям SR 3×(12000+1200)=39600
 ok(val(it[1],0)==='338000'&&val(it[1],1)==='39600'&&it[1].querySelector('.pw-parts-sum').textContent.includes('377 600'),'навыки по формуле игры: 338 000 + 39 600');
 // уровень: 12,5·33504 + 7·18427 + 0,15·1644439 = 794 455
 ok(it[0].querySelectorAll('.pw-part').length===1&&val(it[0],0)==='794455','уровень: «Бонус уровня» по весам 12,5 / 7 / 0,15');
 ok(val(it[3],0)===String(Math.round(12.5*9567+7*5262+0.15*469760)),'звёзды: «Бонус звездного уровня» по весам');
 ok(val(it[4],0)==='549330','снаряжение: только надетые вещи (355 823 + 193 507)');
 ok(it[2].querySelectorAll('.pw-part').length===A.header.kpis[0].rows[2].parts.length,'диковинка: строки из данных');
 q.d.getElementById('acc-modal-x').click();q.d.querySelector('#acc-kpis .plate-kpi[data-kpi="4"]').click();
 const rv=[...q.d.querySelectorAll('#acc-modal .pw-item')];
 ok(rv[3].classList.contains('has-parts')&&!rv[0].classList.contains('has-parts'),'Ворон: эпиграфы раскрываются, уровень — нет');
 ok(q.errors.length===0,'окно мощи: без ошибок JS');}
r=run({getVerifiedHeroes:()=>H});r.w.refreshVerifiedHeroes();
ok(r.d.querySelector('#sq-power .la-acc-val').textContent==='не считано'&&r.d.getElementById('sq-power').textContent.includes('8 814 239'),'APK: мощь отряда «не считано», герои посчитаны');
// 7. APK 1.0.64: Помощник сам прочитал окно «Подробности мощи» (формат PowerDetailsReader): часть плашек,
//    без разделов и общей БМ. Непрочитанное — «Не считано»; обновление по onAccountUpdated без перезагрузки.
const APK={schema:1,sections:[],updated:1,header:{kpis_where:'Окно игры «Подробности мощи»',kpis:[
  {k:'Герой',v:'1 000',t:1,about:'a',rows:[{k:'Уровень героя',v:'600',why:'w',split:'hero_level',split_note:'n'},{k:'Навык героя',v:'400',why:'w',split:'hero_skill',split_note:'n'}]},
  {k:'Солдат',v:''},{k:'Здание',v:''},{k:'Технология',v:'77',t:1,about:'a',rows:[{k:'Технология',v:'77',why:'w'}]},{k:'Ворон',v:''}]}};
let bridgeVal='null';
r=run({getAccountObservations:()=>bridgeVal});
const kv=()=>[...r.d.querySelectorAll('#acc-kpis .plate-kpi .v')].map(x=>x.textContent);
ok(kv().every(t=>t==='Не считано')&&r.d.getElementById('acc-bm').textContent.trim()==='Не считано','APK, пустая база: все плашки и общая БМ «Не считано»');
ok(typeof r.w.onAccountUpdated==='function','страница принимает onAccountUpdated');
bridgeVal=JSON.stringify(APK);r.w.onAccountUpdated();
ok(JSON.stringify(kv())===JSON.stringify(['1 000','Не считано','Не считано','77','Не считано']),'после чтения окна: прочитанные части с числами, остальные «Не считано»: '+kv());
ok(r.d.getElementById('acc-bm').textContent.trim()==='Не считано','общую БМ окно мощи не даёт — «Не считано»');
ok(/не считано/.test(r.d.getElementById('acc-boosters').textContent),'разделы не прочитаны — «не считано» остаётся');
ok(r.d.querySelectorAll('#acc-kpis .plate-kpi.tap').length===2,'нажимаются только прочитанные плашки');
r.d.querySelector('#acc-kpis .plate-kpi.tap').click();
ok(!r.d.getElementById('acc-modal').hidden&&r.d.querySelectorAll('#acc-modal-body .pw-item').length===2,'окно разбивки открывается: 2 строки героя');
ok(r.errors.length===0,'APK-формат: без ошибок JS');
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
