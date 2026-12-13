#!/usr/bin/env python3
"""Finding 38, step 1: collect HeroIdCnn features from the recorded decision reports.

The deployed hero_id_cnn.bin calls Луи's roster tile «Анни» (13.12, Луи newly owned). The original training
archive is not available, so only the dense head is adjusted and everything else is distilled from the current
model. This step reproduces the Java candidate windows of HeroIdCnn.scanHeroListGrid on every recorded frame
(restored to the phone size of step.json, as the Java tests do), runs the frozen conv layers and stores:
  feat [N,288]  conv features (gap|gmp|centre) exactly as HeroIdCnn.forwardPatch
  teach [N,34]  current head outputs (logits + personal + locked)
  meta          session, step, scene, window kind, column, box, augmentation
Card frames add the personal-portrait box (identifyPersonalCard) with small jitter.
An "unsharp" copy of every list frame approximates the phone's sharper native capture.
"""
from __future__ import annotations

import argparse, io, json, os, re, subprocess, sys, zipfile
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter

sys.path.insert(0, str(Path(__file__).resolve().parent))
from cnn_ops import resize_crop_rgb, unpack_fp16_model  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
MAGIC = b"LAHERO01"
COLS_X0 = [0.0470, 0.2831, 0.5207, 0.7569]
BOX_W, H_OVER_W = 0.2003, 0.2251


def load_tensors(path: Path):
    t = unpack_fp16_model(path.read_bytes(), MAGIC)
    shapes = [(3, 3, 3, 24), (24,), (3, 3, 24, 40), (40,), (3, 3, 40, 64), (64,), (3, 3, 64, 96), (96,),
              (288, 96), (96,), (96, 34), (34,)]
    return [a.reshape(s) for a, s in zip(t, shapes)]


def conv_features(tensors, patches: np.ndarray) -> np.ndarray:
    """Frozen conv stack on [B,40,40,3] float32 -> [B,288] (float32, same order as Java)."""
    import jax, jax.numpy as jnp
    w1, b1, w2, b2, w3, b3, w4, b4 = tensors[:8]

    @jax.jit
    def run(x):
        h = x
        for w, b, s in ((w1, b1, 2), (w2, b2, 2), (w3, b3, 2), (w4, b4, 1)):
            dn = jax.lax.conv_dimension_numbers(h.shape, w.shape, ("NHWC", "HWIO", "NHWC"))
            h = jax.lax.conv_general_dilated(h, jnp.asarray(w), (s, s), ((1, 1), (1, 1)), dimension_numbers=dn,
                                             precision=jax.lax.Precision.HIGHEST)
            h = jax.nn.relu(h + jnp.asarray(b))
        return jnp.concatenate([h.mean(axis=(1, 2)), h.max(axis=(1, 2)), h[:, 1:4, 1:4, :].mean(axis=(1, 2))], -1)

    out = []
    for i in range(0, len(patches), 4096):
        out.append(np.asarray(run(jnp.asarray(patches[i:i + 4096]))))
    return np.concatenate(out) if out else np.zeros((0, 288), np.float32)


def head(tensors, feat: np.ndarray) -> np.ndarray:
    wd1, bd1, wd2, bd2 = tensors[8:]
    d1 = np.maximum(feat @ wd1 + bd1, 0)
    return (d1 @ wd2 + bd2).astype(np.float32)


def grid_windows(w: int, h: int):
    box_h = np.float32(H_OVER_W) * np.float32(w / max(1.0, h))
    y_max = min(np.float32(0.88), np.float32(0.92) - box_h)
    for col, cx in enumerate(COLS_X0):
        for dx in (-0.006, 0.0, 0.006):
            x0 = max(np.float32(0), np.float32(cx) + np.float32(dx)); x1 = min(np.float32(1), x0 + np.float32(BOX_W))
            y = np.float32(0.135)
            while y <= y_max + np.float32(1e-6):  # float32 accumulation exactly as the Java loop
                yield col, float(x0), float(y), float(x1), float(y + box_h)
                y = np.float32(y + np.float32(0.014))


def personal_box(w: int, h: int):
    half = min(0.45, (0.2585 * h / max(1.0, w)) * 0.5)
    return 0.5 - half, 0.095, 0.5 + half, 0.372


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=Path, default=Path("/tmp/hft/data.npz"))
    ap.add_argument("--card-frames", type=int, default=900, help="card/dialog frames sampled for distillation")
    a = ap.parse_args()
    a.out.parent.mkdir(parents=True, exist_ok=True)
    tensors = load_tensors(ROOT / "asylum_helper_apk/assets/hero_id_cnn.bin")
    names = subprocess.run(["git", "-C", str(ROOT), "ls-tree", "-r", "--name-only", "origin/master",
                            "helper_data/decision_reports/"], capture_output=True, text=True, check=True).stdout.split()
    rng = np.random.default_rng(38)
    frames = []
    for n in names:
        if not n.endswith(".zip"):
            continue
        sid = os.path.basename(n).split("_")[1][:8]
        z = zipfile.ZipFile(io.BytesIO(subprocess.run(["git", "-C", str(ROOT), "show", "origin/master:" + n],
                                                      capture_output=True, check=True).stdout))
        nl = set(z.namelist())
        for m in sorted(nl):
            if not m.endswith("step.json"):
                continue
            jp = m.rsplit("/", 1)[0] + "/before.jpg"
            if jp not in nl:
                continue
            j = json.loads(z.read(m))
            sc = re.search(r"scene=(\w+)", j.get("seen", ""))
            frames.append((sid, int(m.rsplit("/", 2)[-2]), sc.group(1) if sc else "?", j.get("width"), j.get("height"),
                           j.get("created_ms", 0), z.read(jp)))
    cards = [i for i, f in enumerate(frames) if f[2] != "HERO_LIST"]
    keep_cards = set(rng.choice(cards, size=min(a.card_frames, len(cards)), replace=False).tolist())
    feats, metas, patches = [], [], []

    def flush():
        if patches:
            feats.append(conv_features(tensors, np.stack(patches))); patches.clear()

    for i, (sid, step, scene, w, h, ms, jpg) in enumerate(frames):
        if scene != "HERO_LIST" and i not in keep_cards:
            continue
        im = Image.open(io.BytesIO(jpg)).convert("RGB")
        if im.size != (w, h):
            im = im.resize((w, h), Image.Resampling.BILINEAR)
        variants = [("plain", np.asarray(im))]
        if scene == "HERO_LIST":
            variants.append(("unsharp", np.asarray(im.filter(ImageFilter.UnsharpMask(radius=1.2, percent=90, threshold=0)))))
        for aug, rgb in variants:
            wins = list(grid_windows(w, h))
            if scene != "HERO_LIST":
                wins = [wins[k] for k in rng.choice(len(wins), size=48, replace=False)]
            for col, x0, y0, x1, y1 in wins:
                patches.append(resize_crop_rgb(rgb, 40, 40, x0, y0, x1, y1))
                metas.append((sid, step, scene, "grid", col, x0, y0, x1, y1, aug, ms))
            if scene != "HERO_LIST":
                bx0, by0, bx1, by1 = personal_box(w, h)
                for k, (ddx, ddy) in enumerate([(0, 0), (-.01, 0), (.01, 0), (0, -.006), (0, .006)]):
                    patches.append(resize_crop_rgb(rgb, 40, 40, bx0 + ddx, by0 + ddy, bx1 + ddx, by1 + ddy))
                    metas.append((sid, step, scene, "personal" if k == 0 else "personal_jit", -1, bx0 + ddx, by0 + ddy,
                                  bx1 + ddx, by1 + ddy, aug, ms))
        if len(patches) >= 20000:
            flush(); print(f"  {i+1}/{len(frames)} frames, {sum(len(f) for f in feats)} windows", flush=True)
    flush()
    feat = np.concatenate(feats).astype(np.float32)
    teach = head(tensors, feat)
    m = np.array(metas, dtype=object)
    np.savez_compressed(a.out, feat=feat, teach=teach, sid=m[:, 0].astype(str), step=m[:, 1].astype(int),
                        scene=m[:, 2].astype(str), kind=m[:, 3].astype(str), col=m[:, 4].astype(int),
                        box=m[:, 5:9].astype(np.float32), aug=m[:, 9].astype(str), ms=m[:, 10].astype(np.int64),
                        wh=np.array([[f[3], f[4]] for f in frames], dtype=np.int32))
    print("saved", a.out, feat.shape)


if __name__ == "__main__":
    main()
