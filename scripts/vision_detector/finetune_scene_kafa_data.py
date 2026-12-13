#!/usr/bin/env python3
"""Finding 39, step 1: SceneUiCnn features of every recorded decision-report frame.

On the 16:9 phone (720x1280, 13.12) the owned SR hero «Кафа» on the «Характеристики» tab was read as
HERO_CARD_LOCKED (p 0.73-0.79) and three walks stopped there. The original scene training media
(model zip) is not in the repository, so the correction distils the shipped model on the recorded
report frames. This step restores every before/after JPEG of every report to the phone size from
step.json (the phone uploads them 640 wide), runs the frozen layers of the standard 96x128 pass
(identical to SceneUiCnn.analyzeAtWidth(.., 96), checked against Java) and stores the 256-d pooled
features plus the shipped 19 head logits (13 scenes, 6 flags).

Output (default /tmp/sft/data.npz): feat (256), logits (19), sid, step, kind (before/after), seen (scene in
step.json), w, h. Reads the reports with `git show origin/master:...`; no network.
"""
import argparse
import io
import json
import os
import re
import subprocess
import zipfile
from pathlib import Path

import numpy as np
from PIL import Image

from cnn_ops import conv2d_nhwc
from finetune_scene_sr import features, prepare_input, unpack_fp16_model

ROOT = Path(__file__).resolve().parents[2]


def pooled(x, t):
    """256-d pooled conv features (input of tensor 8), as in finetune_scene_sr.features."""
    h = x
    for i, (ic, oc, stride) in enumerate([(5, 24, 2), (24, 36, 2), (36, 48, 2), (48, 64, 1)]):
        h = conv2d_nhwc(h, t[i * 2].reshape(3, 3, ic, oc), t[i * 2 + 1], stride, stride, 1, 1, True)
    return np.concatenate([h.mean((0, 1)), h[:4].mean((0, 1)), h[4:12].mean((0, 1)), h[12:].mean((0, 1))])


def head(p, t):
    """Scene logits (13) and flag logits (6) of the shipped dense head."""
    f = np.maximum(p @ t[8].reshape(256, 80) + t[9], 0)
    return f @ t[10].reshape(80, 19) + t[11]


BASE_COMMIT = "e711057"  # teacher: scene model before finding 39 (sha 2ea02dfa…250cf)


def base_model():
    raw = subprocess.run(["git", "-C", str(ROOT), "show", BASE_COMMIT + ":asylum_helper_apk/assets/scene_ui_cnn.bin"],
                         capture_output=True, check=True).stdout
    return unpack_fp16_model(raw, b"LASCEN01")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=Path, default=Path("/tmp/sft/data.npz"))
    a = ap.parse_args()
    a.out.parent.mkdir(parents=True, exist_ok=True)
    t = base_model()
    names = subprocess.run(["git", "-C", str(ROOT), "ls-tree", "-r", "--name-only", "origin/master",
                            "helper_data/decision_reports/"], capture_output=True, text=True, check=True).stdout.split()
    feats, metas = [], []
    for zi, n in enumerate(names):
        if not n.endswith(".zip"):
            continue
        sid = os.path.basename(n).split("_")[1][:8]
        z = zipfile.ZipFile(io.BytesIO(subprocess.run(["git", "-C", str(ROOT), "show", "origin/master:" + n],
                                                      capture_output=True, check=True).stdout))
        nl = set(z.namelist())
        for m in sorted(nl):
            if not m.endswith("step.json"):
                continue
            j = json.loads(z.read(m))
            w, h = j.get("width"), j.get("height")
            sc = re.search(r"scene=(\w+)", j.get("seen", ""))
            base = m.rsplit("/", 1)[0]
            for kind, jp in (("before", base + "/before.jpg"), ("after", base + "/outcome/after.jpg")):
                if jp not in nl or not w or not h:
                    continue
                im = Image.open(io.BytesIO(z.read(jp))).convert("RGB")
                if im.size != (w, h):
                    im = im.resize((w, h), Image.Resampling.BILINEAR)
                x = prepare_input(np.asarray(im)); pp = pooled(x, t)
                assert np.allclose(np.maximum(pp @ t[8].reshape(256, 80) + t[9], 0), features(x, t), atol=1e-4)
                feats.append(pp)
                metas.append((sid, int(base.rsplit("/", 1)[-1]), kind, sc.group(1) if sc else "?", w, h))
        print(f"  {zi + 1}/{len(names)} {sid}: {len(feats)} frames", flush=True)
    feat = np.stack(feats).astype(np.float32)
    m = np.array(metas, dtype=object)
    np.savez_compressed(a.out, feat=feat, logits=head(feat, t).astype(np.float32),
                        sid=m[:, 0].astype(str), step=m[:, 1].astype(int), kind=m[:, 2].astype(str),
                        seen=m[:, 3].astype(str), w=m[:, 4].astype(int), h=m[:, 5].astype(int))
    print("saved", a.out, feat.shape)


if __name__ == "__main__":
    main()
