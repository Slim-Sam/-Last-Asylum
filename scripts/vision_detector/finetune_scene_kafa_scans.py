#!/usr/bin/env python3
"""Finding 39, step 1b: SceneUiCnn features of every screenshot in the uploaded scan archives.

The decision reports alone held no real locked card of a 16:9 phone, so a first candidate lowered the real
16:9 LOCKED cards in helper_data/scans (Луи/Николь/Белл, 0.98 -> 0.64-0.80) without any gate noticing. This
collects every jpg/png of every screens_*.zip (the branch copy plus the archives that exist only on
origin/master) at its own size, with the same frozen 96x128 features and teacher logits as step 1.

Output (default /tmp/sft/scans256.npz): feat (256), logits (19), name (archive:member), w, h.
"""
import argparse
import io
import subprocess
import zipfile
from pathlib import Path

import numpy as np
from PIL import Image

from finetune_scene_kafa_data import ROOT, base_model, head, pooled
from finetune_scene_sr import prepare_input


def archives():
    local = sorted((ROOT / "helper_data/scans").glob("screens_*.zip"))
    seen = {p.name for p in local}
    for p in local:
        yield p.name, (lambda p=p: p.read_bytes())
    names = subprocess.run(["git", "-C", str(ROOT), "ls-tree", "--name-only", "origin/master", "helper_data/scans/"],
                           capture_output=True, text=True, check=True).stdout.split("\n")
    for n in sorted(names):
        b = n.rsplit("/", 1)[-1]
        if b.startswith("screens_") and b.endswith(".zip") and b not in seen:
            yield b, (lambda n=n: subprocess.run(["git", "-C", str(ROOT), "show", "origin/master:" + n],
                                                 capture_output=True, check=True).stdout)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=Path, default=Path("/tmp/sft/scans256.npz"))
    a = ap.parse_args()
    t = base_model()
    feats, names, ws, hs = [], [], [], []
    for i, (name, read) in enumerate(archives()):
        try:
            z = zipfile.ZipFile(io.BytesIO(read()))
        except zipfile.BadZipFile:
            print("  bad zip", name)
            continue
        for m in sorted(z.namelist()):
            if not m.lower().endswith((".jpg", ".jpeg", ".png")):
                continue
            try:
                im = Image.open(io.BytesIO(z.read(m))).convert("RGB")
            except Exception:
                continue
            if im.width < 200 or im.height < im.width:  # portrait phone screenshots only
                continue
            feats.append(pooled(prepare_input(np.asarray(im)), t))
            names.append(name + ":" + m); ws.append(im.width); hs.append(im.height)
        print(f"  {i + 1} {name}: {len(feats)} frames", flush=True)
    feat = np.stack(feats).astype(np.float32)
    np.savez_compressed(a.out, feat=feat, logits=head(feat, t).astype(np.float32), name=np.array(names),
                        w=np.array(ws), h=np.array(hs))
    print("saved", a.out, feat.shape)


if __name__ == "__main__":
    main()
