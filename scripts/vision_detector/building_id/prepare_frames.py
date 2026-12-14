"""Достаёт три обхода города 14.12 из master (helper_data/scans) в $BLD и игровые вырезки игрока в $SPRITES."""
import subprocess, zipfile, io, sys, os
from common import ROOT, BLD, SPRITES, RUNS
for r in RUNS:
    out = os.path.join(BLD, r)
    if os.path.isdir(out): continue
    raw = subprocess.run(['git', '-C', str(ROOT), 'show', f'origin/master:helper_data/scans/{r}.zip'], capture_output=True, check=True).stdout
    zipfile.ZipFile(io.BytesIO(raw)).extractall(out); print('обход', r)
up = sys.argv[1] if len(sys.argv) > 1 else '/tmp/arena-coding-uploads'
for n in ['05_city_game_assets_A', 'city_assets_B_part1', 'city_assets_B_part2']:
    src = os.path.join(up, n + '.txt'); out = os.path.join(SPRITES, n)
    if os.path.isfile(src) and not os.path.isdir(out): zipfile.ZipFile(src).extractall(out); print('вырезки', n)
