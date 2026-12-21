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
    # Без служебной полосы: предпросмотр имитирует полноценную версию (решение игрока 14.12).
    return html.encode('utf-8')


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        route = self.path.split('?', 1)[0]
        if route.startswith('/assets/'):
            rel = route[len('/assets/'):]
            target = (ASSETS / rel).resolve()
            if '..' in Path(rel).parts or ASSETS.resolve() not in target.parents and target != ASSETS.resolve():
                self.send_error(404); return
            if not target.is_file():
                self.send_error(404); return
            ctype = {'png': 'image/png', 'jpg': 'image/jpeg', 'jpeg': 'image/jpeg',
                     'webp': 'image/webp', 'css': 'text/css', 'js': 'text/javascript'}.get(
                         target.suffix.lstrip('.').lower(), 'application/octet-stream')
            data = target.read_bytes()
            self.send_response(200)
            self.send_header('Content-Type', ctype)
            self.send_header('Content-Length', str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            return
        if route not in ('/', '/helper.html'):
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
