#!/usr/bin/env python3
"""Reproduce reviewed video frames locally; never upload player media.

Requires the two original private player-video ZIPs and ffmpeg 7.0.2. Writes
only to a new user-specified directory; no device, game or queue interactions.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import zipfile

ARCHIVES={
    'video1':('bdeaf001211597972660e6cc207620d6bf5c7944eca8d11c5c6812d32dd3c83b','videos/lesson_heroes_1796467326887_cb7cce24.mp4','4e5e302cb0d3e00e2e462e6db90669c71d4fcb5f076992738a9feafe7354e156'),
    'video2':('2b1545bbc2bf9dc632c61edb93f70606a187922828907b16281417ac9a301499','videos/lesson_heroes_1796467354920_7e419cfc.mp4','4d999f6d9af56a71ec46a68d0d0425eba6b4e96076c9c9a877f7c74c7f96fb4e'),
}


def digest(path):
    with path.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()


def member_bytes(path,archive_sha,member,member_sha):
    if digest(path)!=archive_sha:raise ValueError('unexpected source archive hash')
    with zipfile.ZipFile(path) as z:
        matches=[i for i in z.infolist() if i.filename==member]
        if len(matches)!=1 or matches[0].file_size>30_000_000:raise ValueError('invalid or ambiguous video member')
        blob=z.read(matches[0])
    if hashlib.sha256(blob).hexdigest()!=member_sha:raise ValueError('unexpected video hash')
    return blob


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--video1-archive',type=Path,required=True);p.add_argument('--video2-archive',type=Path,required=True)
    p.add_argument('--ffmpeg',type=Path,required=True);p.add_argument('--output',type=Path,required=True)
    p.add_argument('--manifest',type=Path,default=Path(__file__).with_name('hero_entry_manifest.json'))
    a=p.parse_args()
    if a.output.exists():p.error('output must not exist')
    # Validate all inputs before creating output; no ZIP paths are extracted.
    items={name:member_bytes(path,*ARCHIVES[name]) for name,path in (('video1',a.video1_archive),('video2',a.video2_archive))}
    data=json.loads(a.manifest.read_text(encoding='utf-8'))
    if data.get('format')!='hero-entry-research-v1':raise ValueError('invalid manifest')
    a.output.mkdir(parents=True,exist_ok=False)
    with tempfile.TemporaryDirectory(prefix='hero-entry-video-') as tmp:
        for name,blob in items.items():
            source=Path(tmp)/(name+'.mp4');source.write_bytes(blob)
            dest=a.output/(name+'-frames');dest.mkdir()
            subprocess.run([str(a.ffmpeg),'-hide_banner','-loglevel','error','-i',str(source),'-vf','fps=1,scale=360:-2','-q:v','3',str(dest/'%03d.jpg')],check=True)
    for row in data['samples']:
        if row['source'] not in ARCHIVES:continue
        name=row['image']
        if Path(name).name!=name or not name.endswith('.jpg'):raise ValueError('unsafe frame name')
        if digest(a.output/(row['source']+'-frames')/name)!=row['sha256']:raise ValueError('frame hash mismatch; check ffmpeg version')
    print('Source videos and all reviewed frame hashes verified; frames kept in:',a.output)


if __name__=='__main__':main()
