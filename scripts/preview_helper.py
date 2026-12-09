#!/usr/bin/env python3
"""Read-only Android-free UI preview. Serves only helper HTML; never opens a device/DB."""
import argparse
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ASSETS = Path(__file__).resolve().parents[1] / 'asylum_helper_apk' / 'assets'


def preview_html():
    html = (ASSETS / 'helper.html').read_text(encoding='utf-8')
    data = json.dumps(json.loads((ASSETS / 'helper_data.json').read_text(encoding='utf-8')), ensure_ascii=True)
    # Inline data avoids weakening the production connect-src CSP for a preview.
    bridge = '''<script>
window.AndroidHost = {
 loadData: () => JSON.stringify(DATA),
 getVerifiedHeroes: () => JSON.stringify({ok:true,heroes:[]}),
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
'''.replace('DATA', data.replace('</', '<\\/'))
    html = html.replace('<script>\n/* Безопасный мост:', bridge + '<script>\n/* Безопасный мост:', 1)
    banner = ('<div style="background:#573c13;color:#fff3d9;padding:8px 12px;font:12px/1.4 sans-serif" '
              'role="note">Предпросмотр интерфейса · пустая база · без подключения к игре. '
              'Изменения настроек и заметок остаются только в этом браузере.</div>')
    return html.replace('<body>', '<body>' + banner, 1).encode('utf-8')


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
    args = parser.parse_args()
    print(f'Helper UI preview on 0.0.0.0:{args.port}; no game or account connection', flush=True)
    ThreadingHTTPServer(('0.0.0.0', args.port), Handler).serve_forever()
