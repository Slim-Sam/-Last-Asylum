#!/usr/bin/env python3
"""Тест только обвязки: фиктивный движок, не проверяет визуальную модель."""
from pathlib import Path
import json
import subprocess
import sys
import tempfile

script = Path(__file__).with_name('benchmark_vision.py')
with tempfile.TemporaryDirectory(prefix='vision-eval-test-') as tmp:
    d = Path(tmp)
    cli = d/'fake-cli'
    cli.write_text('''#!/usr/bin/env python3
import sys
name=sys.argv[sys.argv.index('--image')+1].split('/')[-1]
print({'a.jpg':'HERO_CARD','b.jpg':'Maybe STATS_DIALOG','c.jpg':'STATS_DIALOG'}[name])
''')
    cli.chmod(0o755)
    for f in ('a.jpg', 'b.jpg', 'c.jpg', 'model.gguf', 'mmproj.gguf'):
        (d/f).write_bytes(b'test')
    manifest = d/'manifest.json'
    manifest.write_text(json.dumps([{'image':'a.jpg','expected':'HERO_CARD'},
                                    {'image':'b.jpg','expected':'STATS_DIALOG'},
                                    {'image':'c.jpg','expected':'STATS_DIALOG'}]))
    p = subprocess.run([sys.executable, str(script), '--cli', str(cli), '--model', str(d/'model.gguf'),
                        '--mmproj', str(d/'mmproj.gguf'), '--manifest', str(manifest)], capture_output=True, text=True)
    assert p.returncode == 1, p.stderr
    report = json.loads(p.stdout)
    assert (report['correct'], report['unknown'], report['samples']) == (2, 1, 3), report
    assert report['results'][1]['actual'] == 'UNKNOWN' and report['results'][1]['error'] == 'invalid_response', report
    manifest.write_text(json.dumps([{'image':'b.jpg','expected':'UNKNOWN'}]))
    p = subprocess.run([sys.executable, str(script), '--cli', str(cli), '--model', str(d/'model.gguf'),
                        '--mmproj', str(d/'mmproj.gguf'), '--manifest', str(manifest)], capture_output=True, text=True)
    assert p.returncode == 1 and json.loads(p.stdout)['correct'] == 0
    manifest.write_text(json.dumps([{'image':'a.jpg','expected':'invented'}]))
    p = subprocess.run([sys.executable, str(script), '--cli', str(cli), '--model', str(d/'model.gguf'),
                        '--mmproj', str(d/'mmproj.gguf'), '--manifest', str(manifest)], capture_output=True, text=True)
    assert p.returncode == 2
print('OK: invalid output refused and malformed labels rejected (fake model only)')
