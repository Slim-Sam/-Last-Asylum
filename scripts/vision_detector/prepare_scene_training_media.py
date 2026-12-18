#!/usr/bin/env python3
"""Reproduce all ten video inputs expected by the original scene label builder.

Writes only to --work-dir (use an ignored cache). Never deletes repository data.
Existing complete frame directories are reused. Missing videos fail closed.
"""
import argparse
from pathlib import Path
import subprocess
import zipfile
import imageio_ffmpeg

TRAIN_VIDEOS = {
    'screens_20261203_200557_21029b1f.zip': [
        'lesson_heroes_1796302742643_34bd771d', 'lesson_heroes_1796302798520_8ebc709d',
        'lesson_heroes_1796302842597_471a6df7'],
    'screens_20261203_200625_7f3818de.zip': [
        'lesson_heroes_1796302949671_5b1e28d7', 'lesson_heroes_1796303036169_49da95b0',
        'lesson_heroes_1796303113280_08e6318b'],
    'screens_20261203_212916_e62466c5.zip': ['lesson_heroes_1796308118335_46097024'],
    'screens_20261203_222420_3e8cb988.zip': ['lesson_heroes_1796310163710_e34f07ca'],
}
EVAL_VIDEOS = {
    'videos_20261205_175628_9a163175.zip': 'lesson_heroes_1796467326887_cb7cce24',
    'videos_20261205_175717_c8cd46da.zip': 'lesson_heroes_1796467354920_7e419cfc',
}


def extract(archive, member, destination):
    marker = destination / 'complete.txt'
    if marker.exists():
        return
    destination.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(archive) as source:
        raw = source.read(member)
    video = destination / 'source.mp4'
    video.write_bytes(raw)
    subprocess.run([imageio_ffmpeg.get_ffmpeg_exe(), '-loglevel', 'error', '-y',
                    '-i', str(video), '-vf', 'fps=1', '-q:v', '2',
                    str(destination / '%03d.jpg')], check=True)
    marker.write_text(str(archive) + '::' + member + '\n')
    print('extracted', destination.name, len(list(destination.glob('*.jpg'))), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--work-dir', type=Path, required=True)
    args = parser.parse_args()
    for archive, names in TRAIN_VIDEOS.items():
        for name in names:
            extract(args.repo / 'helper_data/scans' / archive, 'screens/' + name + '.mp4',
                    args.work_dir / 'videos_dec03' / name)
    for archive, name in EVAL_VIDEOS.items():
        extract(args.repo / 'helper_data/videos' / archive, 'videos/' + name + '.mp4',
                args.work_dir / 'videos_raw' / name)


if __name__ == '__main__':
    main()
