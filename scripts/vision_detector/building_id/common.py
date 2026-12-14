"""Общие пути модели «какое здание». BLD — распакованные архивы обходов (prepare_frames.py), SPRITES — игровые вырезки игрока."""
import json, os
from pathlib import Path
HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
DATA = HERE / 'data'
WORK = Path(os.environ.get('BLDID_WORK', ROOT / '.cache/bldid')); WORK.mkdir(parents=True, exist_ok=True)
BLD = os.environ.get('BLD', '/tmp/bld')
SPRITES = os.environ.get('SPRITES', '/tmp/sprites')
RUNS = ['screens_20261214_205527_c664db28', 'screens_20261214_205950_8a4a8d3e', 'screens_20261214_210355_46704620']

def load(name):
    return json.loads((DATA / name).read_text(encoding='utf-8').replace('{BLD}', BLD))
