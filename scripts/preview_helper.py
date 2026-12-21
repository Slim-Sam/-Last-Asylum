#!/usr/bin/env python3
"""Read-only Android-free UI preview. Serves only helper HTML; never opens a device/DB.

С данными игрока: сначала `python3 scripts/build_preview_profile.py` (берёт «Журналы Помощника» из origin/master и
выгружает их настоящим ProfileDb) — тогда предпросмотр показывает героев, отряды и портреты как в приложении.
Без файла .cache/preview/verified_heroes.json или с --empty — пустая база, как раньше.
"""
import argparse
import base64
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'asylum_helper_apk' / 'assets'
PROFILE = ROOT / '.cache' / 'preview' / 'verified_heroes.json'
SOURCES = ROOT / '.cache' / 'preview' / 'sources.json'
# Разделы аккаунта, разобранные вручную со снимков игрока (в APK не попадают).
ACCOUNT = ROOT / 'scripts' / 'preview_data' / 'account_from_screens.json'
USE_PROFILE = True


def preview_profile():
    """(JSON для getVerifiedHeroes, подпись для плашки) — из выгрузки ProfileDb или пустая база."""
    if USE_PROFILE and PROFILE.exists():
        try:
            ui = json.loads(PROFILE.read_text(encoding='utf-8'))
            last = ''
            if SOURCES.exists():
                m = json.loads(SOURCES.read_text(encoding='utf-8')).get('last_log', '')
                # log_YYYYMMDD_HHMMSS_xxx.json -> DD.MM HH:MM
                if len(m) >= 19:
                    last = f'{m[10:12]}.{m[8:10]} {m[13:15]}:{m[15:17]}'
            note = 'данные профиля из журналов Помощника' + (' (последний ' + last + ')' if last else '') + f' · героев: {ui.get("total_count", 0)}'
            return json.dumps(ui, ensure_ascii=True), note
        except Exception:
            pass
    return json.dumps({'ok': True, 'heroes': []}), 'пустая база'


def account_observations():
    if USE_PROFILE and ACCOUNT.exists():
        try:
            return json.dumps(json.loads(ACCOUNT.read_text(encoding='utf-8')), ensure_ascii=True)
        except Exception:
            pass
    return 'null'


def hero_icons():
    folder = ASSETS / 'hero_icons'
    if not folder.is_dir():
        return {}
    return {p.stem: 'data:image/webp;base64,' + base64.b64encode(p.read_bytes()).decode('ascii')
            for p in sorted(folder.glob('*.webp'))}


def preview_html():
    html = (ASSETS / 'helper.html').read_text(encoding='utf-8')
    data = json.dumps(json.loads((ASSETS / 'helper_data.json').read_text(encoding='utf-8')), ensure_ascii=True)
    heroes, _note = preview_profile()
    icons = json.dumps(hero_icons())
    account = account_observations()
    # Inline data avoids weakening the production connect-src CSP for a preview.
    bridge = '''<script>
window.AndroidHost = {
 loadData: () => JSON.stringify(@@DATA@@),
 getVerifiedHeroes: () => JSON.stringify(@@HEROES@@),
 heroIcon: key => (@@ICONS@@[key] || ''),
 getAccountObservations: () => JSON.stringify(@@ACCOUNT@@),
 getScans: () => '[]', reportSessions: () => JSON.stringify({ok:true,sessions:[]}),
 loadProfile: () => localStorage.previewProfile || '',
 saveProfile: value => { localStorage.previewProfile = value; return true; },
 heroScriptCleanupEnabled: () => localStorage.previewCleanup !== 'false',
 setHeroScriptCleanupEnabled: value => { localStorage.previewCleanup = String(value); return true; },
 toggleOverlay: () => { setStatus('Предпросмотр: запуск игры доступен только в Android-приложении.', false); return false; },
 updateApk: () => { setStatus('Предпросмотр: обновление APK доступно только в Android-приложении.', false); return false; },
 uploadSettings: () => setStatus('Предпросмотр: настройки GitHub доступны только в Android-приложении.', false),
 uploadToGithub: () => setStatus('Предпросмотр: отправка отключена.', false),
 exportScans: () => setStatus('Предпросмотр: экспорт отключён.', false),
 makeScanFor: () => setStatus('Предпросмотр: съёмка доступна только в Android-приложении.', false),
 pickFor: () => setStatus('Предпросмотр: выбор файлов отключён.', false),
 testEquipmentStorage: () => 'Предпросмотр: хранилище устройства недоступно.'
};
</script>
'''.replace('@@ICONS@@', icons).replace('@@ACCOUNT@@', account.replace('</', '<\\/')).replace('@@HEROES@@', heroes.replace('</', '<\\/')).replace('@@DATA@@', data.replace('</', '<\\/'))
    html = html.replace('<script>\n/* Безопасный мост:', bridge + '<script>\n/* Безопасный мост:', 1)
    # Предпросмотр новых скриптов переодевания (только предпросмотр, в APK не попадает).
    new_scripts = '''<div class="plate-top">
        <div><b>Скрипт → Переодевание героев</b><div class="muted">Перенос доспехов по подтверждённому плану (донор → получатель, все 4 слота)</div><div class="muted">Распознавание карточки готово (тест на реальных кадрах); остались список вещей, UI подтверждения и живая приёмка</div></div>
        <span class="muted">в разработке</span>
      </div>
      <details style="margin:4px 0 10px 0">
        <summary style="cursor:pointer"><b>Демо: как Помощник читает карточку и строит план</b></summary>
        <pre style="white-space:pre-wrap;background:#0f1420;color:#d7e3f4;padding:8px;border-radius:6px;font-size:12px;margin:6px 0">Распознавание — реальный кадр карточки Артура (720 px), JVM-тест:
герой: Артур, conf=0.9999654, margin=0.9999534
SWORD  OCCUPIED  sg:55aab494007be356
GLOVES OCCUPIED  sg:42f69c5129acbe53
ARMOR  OCCUPIED  sg:d0d90be469185416
BOOTS  OCCUPIED  sg:9f906a07575541ba
sg: — стабильная ссылка предмета: повторное чтение даёт ту же; два одинаковых
на вид предмета → дубликат → стоп, без угадывания.</pre>
        <pre style="white-space:pre-wrap;background:#0f1420;color:#d7e3f4;padding:8px;border-radius:6px;font-size:12px;margin:6px 0">Предпросмотр плана — демо-пара Марлена → Клэр (предметы условные):
Переодевание: 1 пар(ы)
Донор: Марлена -> Получатель: Клэр
Операции: 2
MOVE Марлена SWORD -> Клэр SWORD (m-sword)
EXCHANGE Марлена ARMOR (m-armor) <-> Клэр ARMOR (d-armor)
Пропуск: Марлена -> Клэр GLOVES: слот донора пуст, пропущен
Пропуск: Марлена -> Клэр BOOTS: слот донора пуст, пропущен
Подтверждение: 4a8afe4f6eed…
Без подтверждения ничего не нажимается.</pre>
        <div class="muted">Так тот же текст дают JVM-тесты: python3 scripts/test_equipment_screen_reader.py и scripts/test_equipment_plan_preview.py. В предпросмотре нет нажатий и доступа к игре.</div>
      </details>
      <details style="margin:4px 0 10px 0" id="eq-cfg-details">
        <summary style="cursor:pointer"><b>Настройка: Переодевание героев</b> — пары «донор → получатель»</summary>
        <div style="margin:8px 0">
          <div class="muted" style="margin-bottom:6px">Пара: герой слева отдаёт свои доспехи герою справа. Все 4 слота; пустой слот донора пропускается и показывается в плане; занятый слот получателя — «Заменить»/«Удалить» отдельными шагами с подтверждением.</div>
          <div id="eq-pairs"></div>
          <button type="button" class="act gray" id="eq-add-pair">+ Добавить пару</button>
          <div style="margin-top:6px">Слоты: <label><input type="checkbox" checked disabled> меч</label> · <label><input type="checkbox" checked disabled> перчатки</label> · <label><input type="checkbox" checked disabled> броня</label> · <label><input type="checkbox" checked disabled> сапоги</label> <span class="muted">— все четыре (решение 20.12)</span></div>
          <div style="margin-top:8px">
            <button type="button" class="act" id="eq-show-plan">Показать план</button>
            <button type="button" class="act gray" id="eq-save-pairs">Сохранить в браузере</button>
          </div>
          <pre id="eq-plan-out" style="white-space:pre-wrap;background:#0f1420;color:#d7e3f4;padding:8px;border-radius:6px;font-size:12px;margin:6px 0;display:none"></pre>
          <div class="muted">В предпросмотре пары хранятся только в этом браузере (localStorage), на телефон не уходят. Здесь состояние вещей условное (демо): реальные вещи Помощник читает обходом героев, а план строит по свежему кадру. Нажатий нет.</div>
        </div>
      </details>
      <script>
      (function(){
        var SLOTS=['SWORD','GLOVES','ARMOR','BOOTS'];
        var DONOR={SWORD:1,ARMOR:1,GLOVES:0,BOOTS:0}, RECIPI={ARMOR:1};
        var saved=null;
        try{ saved=JSON.parse(localStorage.eqPreviewPairs||'null'); }catch(e){}
        function names(){
          var hs=(typeof VERIFIED_DB==='object'&&VERIFIED_DB&&Array.isArray(VERIFIED_DB.heroes))?VERIFIED_DB.heroes:[];
          return hs.map(function(h){return h.name;}).filter(function(n){return n&&n!=='?'&&n!=='UNKNOWN';});
        }
        function sel(val,list){
          var s=document.createElement('select');
          list.forEach(function(n){var o=document.createElement('option');o.textContent=n;if(n===val)o.selected=true;s.appendChild(o);});
          if(val&&list.indexOf(val)<0){var o=document.createElement('option');o.textContent=val;o.selected=true;s.appendChild(o);}
          return s;
        }
        function row(d,r,list){
          var div=document.createElement('div');
          div.style.cssText='display:flex;gap:6px;align-items:center;margin:4px 0;flex-wrap:wrap';
          div.appendChild(sel(d,list));
          var b=document.createElement('b'); b.textContent='→'; div.appendChild(b);
          div.appendChild(sel(r,list));
          var rm=document.createElement('button'); rm.type='button'; rm.className='act gray'; rm.textContent='−';
          rm.onclick=function(){div.remove();};
          div.appendChild(rm);
          return div;
        }
        function fill(list,keep){
          var box=document.getElementById('eq-pairs');
          var cur=keep?pairs():[];
          box.innerHTML='';
          var src=cur.length?cur:(saved&&saved.length?saved:[['','']]);
          src.forEach(function(p){box.appendChild(row(p[0]||list[0]||'',p[1]||list[1]||list[0]||'',list));});
        }
        function pairs(){
          return Array.prototype.map.call(document.querySelectorAll('#eq-pairs > div'),function(d){
            var s=d.querySelectorAll('select');
            return s.length>=2?[s[0].value,s[1].value]:null;
          }).filter(Boolean);
        }
        function initFill(attempt){
          var list=names();
          if(!list.length&&attempt<25){setTimeout(function(){initFill(attempt+1);},400);return;}
          fill(list,false);
        }
        document.getElementById('eq-add-pair').onclick=function(){
          var list=names(); var box=document.getElementById('eq-pairs');
          box.appendChild(row(list[0]||'',list[1]||list[0]||'',list));
        };
        document.getElementById('eq-save-pairs').onclick=function(){
          localStorage.eqPreviewPairs=JSON.stringify(pairs());
          this.textContent='Сохранено ✓';
        };
        document.getElementById('eq-show-plan').onclick=function(){
          var list=pairs(), out=document.getElementById('eq-plan-out');
          out.style.display='block';
          if(!list.length){out.textContent='Нет пар — добавь хотя бы одну.';return;}
          var L=['Демо-план (состояние вещей условное; в APK — по свежему чтению):','Переодевание: '+list.length+' пар(ы)'];
          list.forEach(function(p){L.push('Донор: '+p[0]+' -> Получатель: '+p[1]);});
          var bad=null;
          list.forEach(function(p){if(p[0]===p[1]&&!bad)bad=p[0];});
          if(bad){L.push('СТОП: в паре один и тот же герой «'+bad+'» — план не строится.');}
          else{
            var ops=[],skips=[];
            list.forEach(function(p){
              SLOTS.forEach(function(k){
                if(!DONOR[k])skips.push('Пропуск: '+p[0]+' -> '+p[1]+' '+k+': слот донора пуст, пропущен');
                else if(RECIPI[k])ops.push('EXCHANGE '+p[0]+' '+k+' (демо) <-> '+p[1]+' '+k+' (демо)');
                else ops.push('MOVE '+p[0]+' '+k+' -> '+p[1]+' '+k+' (демо)');
              });
            });
            L.push('Операции: '+ops.length);
            ops.forEach(function(o){L.push(o);});
            skips.forEach(function(s){L.push(s);});
            L.push('Подтверждение: демо (в APK — SHA-256 плана)');
          }
          L.push('Без подтверждения ничего не нажимается.');
          out.textContent=L.join('\\n');
        };
        var opened=false;
        document.getElementById('eq-cfg-details').ontoggle=function(){
          if(this.open&&!opened){opened=true;initFill(0);}
        };
      })();
      </script>
      <div class="plate-top">
        <div><b>Скрипт → Восстановить</b><div class="muted">Возврат доспехов по журналу переодеваний (обратный план после подтверждения)</div><div class="muted">В разработке: журнал и восстановление готовы в ядре</div></div>
        <span class="muted">в разработке</span>
      </div>'''
    html = html.replace('<div class="la-sheet-hdr"><span>Скрипты</span><small>1 доступен</small></div>',
                        '<div class="la-sheet-hdr"><span>Скрипты</span><small>3 доступно (2 в разработке)</small></div>', 1)
    html = html.replace('<p class="muted">Запуск: «В игру» → на плашке Помощника «Скрипт ▼» → «Обход героев». Переход в игру сам по себе не запускает обход.</p>',
                        new_scripts + '\n      <p class="muted">Запуск: «В игру» → на плашке Помощника «Скрипт ▼» → «Обход героев». Переход в игру сам по себе не запускает обход.</p>', 1)
    # Наборы скриптов и источник «Обхода города» (только предросмотр; на телефоне — оверлей APK).
    new_settings = '''<div class="la-sheet-hdr" style="margin-top:14px"><span>Наборы скриптов</span><small>и источник «Обхода города»</small></div>
      <label style="display:flex;align-items:center;gap:8px;margin-top:8px;flex-wrap:wrap">
        <span>При нажатии «Обхода города» запускать:</span>
        <select id="city-run-source" style="max-width:100%"></select>
      </label>
      <div id="ps-sets" style="margin-top:8px"></div>
      <button type="button" class="act gray" id="ps-add-set" style="margin-top:6px">+ Создать набор</button>
      <div id="ps-new-set" style="display:none;margin-top:8px;padding:8px;border:1px dashed #64748b;border-radius:6px">
        <input id="ps-set-name" placeholder="Название набора" style="width:100%;box-sizing:border-box">
        <div class="muted" style="margin-top:6px">Порядок запуска — стрелки меняют порядок</div>
        <div id="ps-set-order" style="margin-top:4px"></div>
        <div style="display:flex;gap:6px;margin-top:6px;flex-wrap:wrap">
          <select id="ps-script-pick" style="flex:1;min-width:180px"></select>
          <button type="button" class="act gray" id="ps-script-add">+ В набор</button>
          <button type="button" class="act" id="ps-set-save">Сохранить набор</button>
        </div>
      </div>
      <div class="la-subnote">Набор — упорядоченный список известных скриптов, выполняются по порядку (на телефоне — глубина до 8, циклы запрещены). В предпросмотре наборы и источник хранятся только в этом браузере; на телефоне они живут в приложении («Скрипт ▼» → «Наборы скриптов») и с браузером не синхронизируются.</div>'''
    new_settings_js = '''<script>
      (function(){
        var KNOWN=[["city_sweep","Обход города (Авто)"],["city_profile","Профиль (VIP, аватар, общий БМ)"],["city_temple","Храм"],["city_hall","Зал чести"],["city_res","Резиденция"],["city_sanct","Святилище"],["city_lord","Статуя лорда"],["city_relics","Зал реликвий"],["city_crow","Гнездо ворона"],["city_lab","Лаборатория"],["heroes","Обход героев"]];
        function nameOf(id){for(var i=0;i<KNOWN.length;i++){if(KNOWN[i][0]===id){return KNOWN[i][1];}}return id;}
        function load(){try{return JSON.parse(localStorage.previewScriptSets||'[]');}catch(e){return[];}}
        function save(a){localStorage.previewScriptSets=JSON.stringify(a);}
        function el(id){return document.getElementById(id);}
        function mk(txt,fn){var b=document.createElement('button');b.type='button';b.className='act gray';b.textContent=txt;b.onclick=fn;return b;}
        var sets=load();
        var order=[];
        function renderSets(){
          var box=el('ps-sets');box.innerHTML='';
          if(!sets.length){box.innerHTML='<div class="muted">Наборов пока нет.</div>';}
          sets.forEach(function(s,ix){
            var d=document.createElement('div');
            d.style.cssText='border:1px solid #334155;border-radius:6px;padding:6px;margin:4px 0';
            var t=document.createElement('div');t.innerHTML='<b></b>';t.firstChild.textContent=s.name;d.appendChild(t);
            var ul=document.createElement('div');ul.className='muted';
            s.scripts.forEach(function(id,ix2){
              var r=document.createElement('div');r.style.cssText='display:flex;gap:6px;align-items:center';
              var sp=document.createElement('span');sp.style.flex='1';sp.textContent=(ix2+1)+'. '+nameOf(id);r.appendChild(sp);
              r.appendChild(mk('▲',function(){var t=s.scripts[ix2-1];if(t!==undefined){s.scripts[ix2-1]=s.scripts[ix2];s.scripts[ix2]=t;save(sets);renderSets();renderSource();}}));
              r.appendChild(mk('▼',function(){var t=s.scripts[ix2+1];if(t!==undefined){s.scripts[ix2+1]=s.scripts[ix2];s.scripts[ix2]=t;save(sets);renderSets();renderSource();}}));
              r.appendChild(mk('−',function(){s.scripts.splice(ix2,1);save(sets);renderSets();renderSource();}));
              ul.appendChild(r);
            });
            d.appendChild(ul);
            d.appendChild(mk('Удалить набор',function(){sets.splice(ix,1);save(sets);renderSets();renderSource();}));
            box.appendChild(d);
          });
        }
        function renderSource(){
          var s=el('city-run-source');
          var cur=s.value||localStorage.previewCitySource||'auto';
          s.innerHTML='';
          var o=document.createElement('option');o.value='auto';o.textContent='Авто (Обход города целиком)';s.appendChild(o);
          sets.forEach(function(st,ix){var o=document.createElement('option');o.value='set:'+ix;o.textContent='Набор: '+st.name;s.appendChild(o);});
          s.value=cur;
          if(s.value!==cur){s.value='auto';}
          localStorage.previewCitySource=s.value;
        }
        function renderPick(){
          var s=el('ps-script-pick');s.innerHTML='';
          KNOWN.forEach(function(k){var o=document.createElement('option');o.value=k[0];o.textContent=k[1];s.appendChild(o);});
        }
        function renderOrder(){
          var box=el('ps-set-order');box.innerHTML='';
          if(!order.length){box.innerHTML='<div class="muted">Список пуст.</div>';return;}
          order.forEach(function(id,ix){
            var r=document.createElement('div');r.style.cssText='display:flex;gap:6px;align-items:center;margin:2px 0';
            var sp=document.createElement('span');sp.style.flex='1';sp.textContent=(ix+1)+'. '+nameOf(id);r.appendChild(sp);
            r.appendChild(mk('▲',function(){var t=order[ix-1];if(t!==undefined){order[ix-1]=order[ix];order[ix]=t;renderOrder();}}));
            r.appendChild(mk('▼',function(){var t=order[ix+1];if(t!==undefined){order[ix+1]=order[ix];order[ix]=t;renderOrder();}}));
            r.appendChild(mk('−',function(){order.splice(ix,1);renderOrder();}));
            box.appendChild(r);
          });
        }
        el('ps-add-set').onclick=function(){
          var n=el('ps-new-set');
          if(n.style.display==='none'||n.style.display===''){n.style.display='block';order=[];el('ps-set-name').value='';renderOrder();}
          else{n.style.display='none';}
        };
        el('ps-script-add').onclick=function(){order.push(el('ps-script-pick').value);renderOrder();};
        el('ps-set-save').onclick=function(){
          var nm=(el('ps-set-name').value||'').trim();
          if(!nm||!order.length){return;}
          sets.push({name:nm,scripts:order.slice()});save(sets);
          el('ps-new-set').style.display='none';renderSets();renderSource();
        };
        el('city-run-source').onchange=function(){localStorage.previewCitySource=this.value;};
        renderSets();renderPick();renderOrder();renderSource();
      })();
      </script>'''
    anchor = 'выбирать разрешение вручную не нужно.</div>'
    html = html.replace(anchor, anchor + new_settings + new_settings_js, 1)
    # Без служебной полосы: предпросмотр имитирует полноценную версию (решение игрока 14.12).
    return html.encode('utf-8')


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.split('?', 1)[0] not in ('/', '/helper.html'):
            self.send_error(404)
            return
        body = preview_html()
        self.send_response(200)
        self.send_header('Content-Type', 'text/html; charset=utf-8')
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Cache-Control', 'no-store')
        self.end_headers()
        self.wfile.write(body)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', type=int, default=8080)
    parser.add_argument('--empty', action='store_true', help='пустая база, без данных профиля')
    args = parser.parse_args()
    USE_PROFILE = not args.empty
    print(f'Helper UI preview on 0.0.0.0:{args.port}; no game or account connection', flush=True)
    ThreadingHTTPServer(('0.0.0.0', args.port), Handler).serve_forever()
