#!/usr/bin/env python3
"""Собирает профиль игрока для браузерного предпросмотра (scripts/preview_helper.py) из «Журналов Помощника».

Источник — helper_data/logs/log_*.json из origin/master (их присылает приложение). По каждому герою берётся
самая свежая запись осмотра (cnn_heroes) и самая свежая запись отряда (heroes). Из них собирается
profile_db.json того же вида, что на телефоне, и выгружается настоящим ProfileDb.verifiedHeroesUiJson() —
ровно то, что приложение отдаёт странице через AndroidHost.getVerifiedHeroes().

Результат: .cache/preview/verified_heroes.json (+ profile_db.json, sources.json). В git не попадает.
Без устройства, без игры, без сборки APK.
"""
import argparse, ast, json, os, subprocess, sys, tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
OUT = ROOT / '.cache/preview'
JAR = Path('/tmp/helper-env/json.jar')

EXPORT = r'''
package ru.doublejoy.asylumhelper;
import java.io.*; import java.nio.file.*; import android.content.Context;
public class PreviewExport {
  public static void main(String[] a) throws Exception {
    ProfileDb db = ProfileDb.get(new Context(new File(a[0])));
    Files.write(Paths.get(a[1]), db.verifiedHeroesUiJson().toString(1).getBytes("UTF-8"));
  }
}
'''


def git_logs(ref):
    names = subprocess.run(['git', 'ls-tree', '--name-only', ref, 'helper_data/logs/'], cwd=ROOT, check=True,
                           capture_output=True, text=True).stdout.split()
    for n in sorted(n for n in names if n.endswith('.json')):
        raw = subprocess.run(['git', 'show', f'{ref}:{n}'], cwd=ROOT, check=True, capture_output=True).stdout
        try:
            yield Path(n).name, json.loads(raw.decode('utf-8'))
        except Exception:
            continue


def merge(logs):
    cnn, squad, changes, src = {}, {}, [], {}
    first_seen = {}  # имя -> (отпечаток записи, «дд.ММ ЧЧ:мм» первого журнала с этой записью)
    order = []
    for fname, d in logs:  # имена log_YYYYMMDD_HHMMSS_* сортируются по времени
        p = d.get('profile') or {}
        for cv in p.get('cnn_heroes') or []:
            n = (cv.get('name') or '').strip()
            if not n or n in ('?', 'UNKNOWN'):
                continue
            prev = cnn.get(n)
            # Неполный осмотр не затирает полный: на телефоне ProfileDb так же сохраняет полные поля.
            if prev is not None and prev.get('inspection_complete') and not cv.get('inspection_complete'):
                merged = dict(prev)
                for k in ('squad', 'squad_source', 'squad_observation', 'awaken_level', 'card_rarity'):
                    if k in cv:
                        merged[k] = cv[k]
                cv = merged
            cnn[n] = cv
            src.setdefault(n, {})['cnn'] = fname
            sig = json.dumps(cv, sort_keys=True, ensure_ascii=False)
            if first_seen.get(n, (None,))[0] != sig and len(fname) >= 19:
                first_seen[n] = (sig, f'{fname[10:12]}.{fname[8:10]} {fname[13:15]}:{fname[15:17]}')
            if n not in order:
                order.append(n)
        for h in p.get('heroes') or []:
            n = (h.get('name') or '').strip()
            if n and n != '?':
                squad[n] = h
                src.setdefault(n, {})['squad'] = fname
        for c in p.get('changes') or []:
            if c not in changes:
                changes.append(c)
    # Журнал не передаёт поле updated героя (на телефоне ProfileDb ставит его при записи) — берём время
    # последней записи «Добавлен герой (CNN): «Имя»» из журнала изменений, формат тот же: «дд.ММ ЧЧ:мм».
    saved_at = {}
    for c in changes:
        w = c.get('what') or ''
        if w.startswith('Добавлен герой (CNN): «') and w.endswith('»'):
            saved_at[w[len('Добавлен герой (CNN): «'):-1]] = c.get('t', '')
    heroes = []
    for n in order:
        h = dict(squad.get(n) or {'name': n})
        h['cnn_verified'] = cnn[n]
        # Более позднее из: записи «Добавлен герой» и первого журнала, где появилась текущая запись героя.
        cands = [w for w in (saved_at.get(n), first_seen.get(n, (None, ''))[1]) if w and len(w) == 11]
        when = max(cands, key=lambda w: (w[3:5], w[0:2], w[6:])) if cands else ''
        if when and not h.get('updated'):
            h['updated'] = when
        heroes.append(h)
    for n, h in squad.items():
        if n not in cnn and h.get('squad_source') == 'hero_inspector':
            heroes.append(dict(h))
    return {'v': 1, 'heroes': heroes, 'gear': [], 'changes': changes[-200:]}, src


def stubs():
    wanted = {'android/graphics/Bitmap.java', 'android/content/res/AssetManager.java', 'android/content/Context.java',
              'android/util/AtomicFile.java'}
    out = {}
    for n in ast.walk(ast.parse((ROOT / 'scripts/test_cnn_vision_and_route.py').read_text())):
        if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'write_text' and n.args:
            dest = n.func.value
            if isinstance(dest, ast.BinOp) and isinstance(dest.right, ast.Constant) and dest.right.value in wanted:
                out[dest.right.value] = ast.literal_eval(n.args[0])
    assert set(out) == wanted, set(out)
    return out


def export(db, out_json):
    with tempfile.TemporaryDirectory(prefix='preview-profile-') as t:
        work = Path(t)
        for name, text in stubs().items():
            f = work / 'src' / name; f.parent.mkdir(parents=True, exist_ok=True); f.write_text(text)
        (work / 'src/PreviewExport.java').write_text(EXPORT)
        files = [str(f) for f in (work / 'src').rglob('*.java')]
        files += [str(SRC / f'{n}.java') for n in ('ProfileDb', 'DigitOcr')]
        classes = work / 'classes'; classes.mkdir()
        subprocess.run(['javac', '-encoding', 'UTF-8', '-nowarn', '-cp', str(JAR), '-d', str(classes), *files], check=True)
        data = work / 'data'; data.mkdir()
        (data / 'profile_db.json').write_text(json.dumps(db, ensure_ascii=False), encoding='utf-8')
        subprocess.run(['java', '-Dfile.encoding=UTF-8', '-cp', f'{classes}{os.pathsep}{JAR}',
                        'ru.doublejoy.asylumhelper.PreviewExport', str(data), str(out_json)], check=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--ref', default='origin/master', help='ветка с журналами (по умолчанию origin/master)')
    args = ap.parse_args()
    subprocess.run(['git', 'fetch', '-q', 'origin', 'master'], cwd=ROOT, check=False, timeout=120)
    logs = list(git_logs(args.ref))
    if not logs:
        sys.exit('Журналы не найдены')
    db, src = merge(logs)
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / 'profile_db.json').write_text(json.dumps(db, ensure_ascii=False, indent=1), encoding='utf-8')
    export(db, OUT / 'verified_heroes.json')
    ui = json.loads((OUT / 'verified_heroes.json').read_text(encoding='utf-8'))
    meta = {'logs': len(logs), 'last_log': logs[-1][0], 'heroes': src}
    (OUT / 'sources.json').write_text(json.dumps(meta, ensure_ascii=False, indent=1), encoding='utf-8')
    squads = {}
    for h in ui.get('heroes', []):
        if h.get('squad_source') == 'hero_inspector' and h.get('squad'):
            squads.setdefault(str(h['squad']), []).append(h['name'])
    print(f"журналов {len(logs)}, последний {logs[-1][0]}; героев {ui.get('total_count')} (осмотрено {ui.get('cnn_count')})")
    for k in sorted(squads):
        print(f'  отряд {k}: ' + ', '.join(squads[k]))


if __name__ == '__main__':
    main()
