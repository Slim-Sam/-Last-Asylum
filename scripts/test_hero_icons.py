#!/usr/bin/env python3
"""Player request: hero portraits in «Боевые отряды», changing after awakening 40 (_jx) and after elevation to UR
(_sj: Клэр, Эш). Java: rarity label on real report cards + the strict asset whitelist of the heroIcon() bridge.
JS (jsdom): which portrait is chosen; without the bridge method the page renders exactly as before.
No device/game, no APK build."""
import ast, hashlib, json, re, subprocess, sys, tempfile
from pathlib import Path
from PIL import Image
from test_cnn_vision_and_route import write_raw_rgb

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/helper-env/json.jar')
FX = ROOT / 'scripts/fixtures'
FRAMES = [FX / f'hero_card_fields/card_{i:02d}.jpg' for i in range(3, 30)] + [
    FX / 'live63_kafa/grenwald_878127de_034.jpg', FX / 'live63_kafa/kafa_4d1447da_053.jpg',
    FX / 'live63_kafa/kafa209_16299962_031.jpg', FX / 'live65_ur_slots/daskal_card_clean.jpg',
    FX / 'live65_ur_slots/zoya_card_no_weapon.jpg', FX / 'live65_ur_slots/marlena_frost_1560_card.jpg',
    FX / 'live64_awaken/sh_stats_s3_030.jpg', FX / 'live64_awaken/sh_stars_s3_031.jpg']


def java_part():
    wanted = {'android/graphics/Bitmap.java', 'android/content/res/AssetManager.java', 'android/content/Context.java', 'android/util/AtomicFile.java'}
    stubs = {}
    for n in ast.walk(ast.parse((ROOT / 'scripts/test_cnn_vision_and_route.py').read_text())):
        if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'write_text' and n.args:
            dest = n.func.value
            if isinstance(dest, ast.BinOp) and isinstance(dest.right, ast.Constant) and dest.right.value in wanted:
                stubs[dest.right.value] = ast.literal_eval(n.args[0])
    assert set(stubs) == wanted
    with tempfile.TemporaryDirectory(prefix='hero-icons-') as temp:
        work = Path(temp)
        for name, text in stubs.items():
            p = work / name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(text)
        for p in FRAMES:
            im = Image.open(p).convert('RGB')
            write_raw_rgb(im.resize((720, round(im.height * 720 / im.width)), Image.Resampling.BILINEAR), work / (p.stem + '.raw'))
        classes = work / 'classes'; classes.mkdir()
        files = [str(p) for p in work.rglob('*.java')]
        files += [str(SRC / (n + '.java')) for n in ('ErrorPlate', 'HeroScreen', 'DigitOcr', 'CnnOps', 'HeroIdCnn', 'SceneUiCnn', 'RuTextOcrCnn',
                                                     'EquipmentObservationStore', 'VerifiedEquipmentCache', 'EquipmentTable', 'HeroInspectorEngine', 'ProfileDb', 'HeroIcons')]
        files += [str(ROOT / 'scripts/tests/HeroIconsTest.java')]
        subprocess.run(['javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-nowarn', '-cp', str(JAR), '-d', str(classes), *files], check=True)
        subprocess.run(['java', '-Dfile.encoding=UTF-8', '-cp', f'{classes}:{JAR}', 'ru.doublejoy.asylumhelper.HeroIconsTest',
                        str(ROOT / 'asylum_helper_apk/assets'), str(work)], check=True)


def static_part():
    main = (SRC / 'MainActivity.java').read_text(encoding='utf-8')
    m = re.search(r'public String heroIcon\(String key\) \{(.*?)\n        \}\n', main, re.S)
    assert m, 'heroIcon bridge'
    body = m.group(1)
    assert 'HeroIcons.assetPath(key)' in body and 'if (path == null) return "";' in body, 'whitelist first'
    assert 'HeroIcons.isSafeWebp' in body and 'data:image/webp;base64,' in body
    html = (ROOT / 'asylum_helper_apk/assets/helper.html').read_text(encoding='utf-8')
    csp = re.search(r'Content-Security-Policy" content="([^"]+)"', html).group(1)
    img = re.search(r"img-src([^;]*)", csp).group(1).split()
    assert img == ['data:'], f'CSP img-src must stay data: only, got {img}'
    assert main.count('shouldInterceptRequest(') == 2, 'WebView interceptor unchanged'
    print('OK  bridge: whitelist + WebP check; CSP img-src data: only; interceptor unchanged')


JS = r'''
const fs=require('fs'); const {JSDOM,VirtualConsole}=require(process.argv[2]);
const html=fs.readFileSync(process.argv[3],'utf8');
const calls=[];
function run(withIcon){
  const errors=[];const vc=new VirtualConsole();vc.on('jsdomError',e=>errors.push(e.message));
  const dom=new JSDOM(html,{url:'https://helper.test/',runScripts:'dangerously',virtualConsole:vc,beforeParse(w){
    w.AndroidHost={loadData:()=>fs.readFileSync(process.argv[4],'utf8'),loadProfile:()=>'',saveProfile:()=>true,getScans:()=>'[]',
      getVerifiedHeroes:()=>JSON.stringify({ok:true,cnn_count:0,total_count:0,heroes:[]}),reportSessions:()=>'{}',reportSteps:()=>'{}'};
    if(withIcon) w.AndroidHost.heroIcon=function(k){calls.push(k); return k==='08'?'data:text/html;base64,PHNjcmlwdD4=':(k==='13'?'':'data:image/webp;base64,UklGRk'+k.replace('_','')+'A=');};
  }});
  dom.window.__errors=errors;
  return dom.window;
}
const ok=(c,m)=>{ if(!c){ console.error('FAIL '+m); process.exit(1);} console.log('OK  '+m); };
const w=run(true);
const k=h=>w.eval('heroIconKey')(h);
ok(k({name:'Марлена',awaken_level:23})==='10','Марлена, пробуждение 23 -> обычный портрет 10');
ok(k({name:'Марлена',awaken_level:40})==='10_jx','Марлена, пробуждение 40 -> 10_jx');
ok(k({name:'Шэдоу',awaken_tab:{present:true,level:45,level_read:true}})==='19_jx','Шэдоу, пробуждение 45 из вкладки -> 19_jx');
ok(k({name:'Шэдоу',awaken_tab:{present:true,level:45,level_read:false}})==='19','уровень не прочитан -> обычный портрет');
ok(k({name:'Даскал',awaken_level:60})==='24','у Даскала нет облика _jx -> 24');
ok(k({name:'Эш',rarity:'SSR'})==='14','Эш SSR -> 14');
ok(k({name:'Эш',rarity:'SSR',card_rarity:'UR'})==='14_sj','Эш возвышен до UR (надпись на карточке) -> 14_sj');
ok(k({hero_id:40010,name:'?',rarity:'UR'})==='14_sj','по hero_id: Эш UR -> 14_sj');
ok(k({name:'Клэр',rarity:'UR'})==='04_sj','Клэр UR -> 04_sj');
ok(k({name:'Гриффит',rarity:'UR'})==='12','у Гриффита нет облика _sj -> 12');
ok(k({name:'Неизвестный'})==='','нет героя в таблице -> без иконки');
const html1=w.eval('heroIconHtml')({name:'Марлена',awaken_level:40},'sq-ico');
ok(/^<img class="sq-ico" alt="" src="data:image\/webp;base64,/.test(html1),'есть файл -> <img>');
ok(w.eval('heroIconHtml')({name:'Сивир'},'sq-ico')==='','мост вернул не WebP-data -> без иконки');
ok(w.eval('heroIconHtml')({name:'Стеллар'},'sq-ico')==='','мост вернул пусто -> без иконки');
const n0=calls.length; w.eval('heroIconHtml')({name:'Марлена',awaken_level:40},'sq-ico');
ok(calls.length===n0,'ответы моста кэшируются');
const w2=run(false);
ok(w2.eval('heroIconHtml')({name:'Марлена'},'sq-ico')==='','старый APK без heroIcon() -> без иконки, без ошибок');
ok(w.__errors.length===0&&w2.__errors.length===0,'страница без ошибок JS: '+JSON.stringify(w.__errors.concat(w2.__errors)));
w.close();w2.close();process.exit(0);
'''


def js_part():
    jsdom = None
    import os
    cands = [str(Path(p) / 'jsdom') for p in os.environ.get('NODE_PATH', '').split(os.pathsep) if p]
    for c in cands + ['/tmp/helper-js-test/node_modules/jsdom', '/tmp/helper-browser/node_modules/jsdom', str(ROOT / 'node_modules/jsdom')]:
        if Path(c).exists(): jsdom = c; break
    assert jsdom, 'jsdom not found'
    with tempfile.NamedTemporaryFile('w', suffix='.js', delete=False) as f:
        f.write(JS); js = f.name
    subprocess.run(['node', js, jsdom, str(ROOT / 'asylum_helper_apk/assets/helper.html'), str(ROOT / 'asylum_helper_apk/assets/helper_data.json')], check=True, timeout=180)


if __name__ == '__main__':
    static_part()
    js_part()
    java_part()
    print('test_hero_icons: OK')
