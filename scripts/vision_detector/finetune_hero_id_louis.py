#!/usr/bin/env python3
"""Finding 38, step 2: teach HeroIdCnn Луи's owned roster tile without moving anything else.

Input: /tmp/hft/data.npz from finetune_hero_id_louis_data.py (features of every Java candidate window on the
recorded reports, current head outputs as teacher). The conv layers stay byte-identical; only the dense head
is trained, by distillation to the current outputs everywhere, except the windows on Луи's tile:
  * Луи's tile is located without the model's word for it: in the 13.12 roster order (power) Луи stands
    between Клэр and Джокер, so a detection «Анни» with «Клэр» directly left and «Джокер» directly right in the
    same row is Луи (the real Анни stands two places earlier, next to Красная Леди / Шэдоу).
  * On those windows (same column, |dy| ≤ .06, teacher arg-max Анни) the target is the teacher output with the
    Анни and Луи logits swapped — same confidence pattern, other name; personal/locked outputs unchanged.
Hold-out sessions (never trained): b5939146, 06b365cc (1.0.62). The report compares, for every recorded list
frame, the Java scan result (threshold .78, NMS .28) before/after, and the personal-card identity on card frames.
"""
from __future__ import annotations

import argparse, json, sys
from collections import defaultdict
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
from cnn_ops import pack_fp16_model, round_fp16, unpack_fp16_model  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
MAGIC = b"LAHERO01"
ANNI, LOUIS, KLER, JOKER = 7, 20, 8, 11
NAMES = ["UNKNOWN", "Марлена", "Даскал", "Артур", "Зоя", "Харпер", "Синтия", "Анни", "Клэр", "Красная Леди", "Шэдоу",
         "Джокер", "Ульфрид", "Белла", "Люциус", "Гриффит", "Хастар", "Эш", "Бестар", "Робин", "Луи", "Белл", "Селия",
         "Кессо", "Сивир", "Дюран", "Уильям", "Стеллар", "Гренвальд", "Кафа", "Билли", "Николь"]
HOLDOUT = {"b5939146", "06b365cc"}


def softmax(lg):
    e = np.exp(lg - lg.max(-1, keepdims=True)); return e / e.sum(-1, keepdims=True)


def scan(out: np.ndarray, box: np.ndarray, col: np.ndarray, thr=.78):
    """Java scanHeroListGrid on precomputed outputs of one frame's windows -> list of (window index, class, conf)."""
    p = softmax(out[:, :32]); cls = p.argmax(1); conf = p.max(1); pers = 1 / (1 + np.exp(-out[:, 32]))
    idx = [i for i in np.argsort(-conf, kind="stable") if cls[i] > 0 and conf[i] >= thr and pers[i] < .70]
    kept = []
    for i in idx:
        a = box[i]; ok = True
        for j in kept:
            b = box[j]
            ix = max(0, min(a[2], b[2]) - max(a[0], b[0])); iy = max(0, min(a[3], b[3]) - max(a[1], b[1])); inter = ix * iy
            if inter / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter + 1e-6) > .28:
                ok = False; break
        if ok:
            kept.append(i)
    return [(i, int(cls[i]), float(conf[i])) for i in kept]


def louis_tiles(dets, box, col):
    """Луи = «Анни» with «Клэр» directly left and «Джокер» directly right in the same row."""
    out = []
    for i, c, _ in dets:
        if c != ANNI:
            continue
        row = [(int(col[j]), cj) for j, cj, _ in dets if abs(box[j][1] - box[i][1]) < .03]
        cols = dict(row)
        if cols.get(int(col[i]) - 1) == KLER and cols.get(int(col[i]) + 1) == JOKER:
            out.append(i)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", type=Path, default=Path("/tmp/hft/data.npz"))
    ap.add_argument("--layers", choices=["d2", "d1d2"], default="d1d2")
    ap.add_argument("--steps", type=int, default=8000)
    ap.add_argument("--louis-weight", type=float, default=30.0)
    ap.add_argument("--personal-weight", type=float, default=40.0, help="distillation weight of card-portrait windows")
    ap.add_argument("--border-weight", type=float, default=5.0,
                    help="distillation weight of list windows near the .78 detection threshold (either side)")
    ap.add_argument("--anni-weight", type=float, default=10.0, help="distillation weight of the real Анни windows")
    ap.add_argument("--out-bin", type=Path, default=None)
    ap.add_argument("--report", type=Path, default=Path("/tmp/hft/report.json"))
    a = ap.parse_args()
    d = np.load(a.data)
    feat, teach, sid, step, scene, kind, col, box, aug = (d[k] for k in
        ("feat", "teach", "sid", "step", "scene", "kind", "col", "box", "aug"))
    raw = (ROOT / "asylum_helper_apk/assets/hero_id_cnn.bin").read_bytes()
    t = unpack_fp16_model(raw, MAGIC)
    wd1, bd1, wd2, bd2 = t[8].reshape(288, 96), t[9], t[10].reshape(96, 34), t[11]

    # Frames of list windows
    frames = defaultdict(list)
    for i in np.where(kind == "grid")[0]:
        frames[(sid[i], int(step[i]), aug[i])].append(i)
    target = teach.copy(); weight = np.ones(len(feat), np.float32); louis_mask = np.zeros(len(feat), bool)
    tiles = {}
    for (s, st, ag), ids in frames.items():
        if ag != "plain" or scene[ids[0]] != "HERO_LIST":
            continue
        ids = np.array(ids)
        dets = scan(teach[ids], box[ids], col[ids])
        for k in louis_tiles(dets, box[ids], col[ids]):
            tiles[(s, st)] = (int(col[ids][k]), float(box[ids][k][1]))
    per_session = defaultdict(int)
    for (s, st, ag), ids in frames.items():
        if (s, st) not in tiles:
            continue
        c, y = tiles[(s, st)]
        for i in ids:
            if col[i] == c and abs(box[i][1] - y) <= .06 and teach[i, :32].argmax() == ANNI:
                target[i, [ANNI, LOUIS]] = teach[i, [LOUIS, ANNI]]
                louis_mask[i] = True
        per_session[s] += 1
    print("Луи tiles (frames per session):", dict(per_session), "windows:", int(louis_mask.sum()))
    train = ~np.isin(sid, list(HOLDOUT))
    # The real Анни must keep her confidence: her windows (teacher arg-max Анни, not on Луи's tile) weigh more.
    anni_mask = (teach[:, :32].argmax(1) == ANNI) & ~louis_mask
    # Split tiles / tile edges sit just under or over the .78 detection threshold: a small shift there would add
    # or drop a detection, so these windows weigh more too.
    pt = softmax(teach[:, :32]); border = (pt[:, 1:].max(1) >= .3) & (kind == "grid") & ~louis_mask
    weight[border] = a.border_weight
    weight[anni_mask] = a.anni_weight
    # Card identity (identifyPersonalCard, thresholds .85/.90/.92 in the engine) must not move.
    weight[np.isin(kind, ["personal", "personal_jit"])] = a.personal_weight
    weight[louis_mask] = a.louis_weight

    import jax, jax.numpy as jnp, optax
    params = {"wd2": jnp.asarray(wd2), "bd2": jnp.asarray(bd2)}
    if a.layers == "d1d2":
        params.update({"wd1": jnp.asarray(wd1), "bd1": jnp.asarray(bd1)})
    fixed_d1 = np.maximum(feat @ wd1 + bd1, 0).astype(np.float32)
    tr = np.where(train)[0]  # batches are gathered in numpy: the sandbox has ~3 GB of RAM

    def fwd(p, x, d1):
        if "wd1" in p:
            d1 = jax.nn.relu(x @ p["wd1"] + p["bd1"])
        return d1 @ p["wd2"] + p["bd2"]

    def loss(p, x, d1, y, w):
        o = fwd(p, x, d1)
        return jnp.sum(w[:, None] * (o - y) ** 2) / jnp.sum(w)

    opt = optax.adam(optax.cosine_decay_schedule(3e-4, a.steps, alpha=0.05)); st_ = opt.init(params)

    @jax.jit
    def upd(p, s, x, d1, y, w):
        l, g = jax.value_and_grad(loss)(p, x, d1, y, w); u, s = opt.update(g, s, p); return optax.apply_updates(p, u), s, l

    rng = np.random.default_rng(38)
    louis_idx = np.where(louis_mask & train)[0]
    for it in range(a.steps):
        anni_idx = np.where(anni_mask & train)[0] if it == 0 else anni_idx
        pers_idx = np.where(np.isin(kind, ["personal", "personal_jit"]) & train)[0] if it == 0 else pers_idx
        border_idx = np.where(border & train)[0] if it == 0 else border_idx
        b = np.concatenate([tr[rng.integers(0, len(tr), 8192)], rng.choice(louis_idx, 256), rng.choice(anni_idx, 256),
                            rng.choice(pers_idx, 256), rng.choice(border_idx, 1024)])
        params, st_, l = upd(params, st_, jnp.asarray(feat[b]), jnp.asarray(fixed_d1[b]), jnp.asarray(target[b]),
                             jnp.asarray(weight[b]))
        if it % 500 == 0 or it == a.steps - 1:
            print(f"step {it} loss {float(l):.4f}", flush=True)

    # Quantize exactly as exported, then evaluate everything in numpy.
    q = {k: round_fp16(np.asarray(v)) for k, v in params.items()}
    nwd1, nbd1 = (q["wd1"], q["bd1"]) if "wd1" in q else (wd1, bd1)
    new = (np.maximum(feat @ nwd1 + nbd1, 0) @ q["wd2"] + q["bd2"]).astype(np.float32)
    old = teach

    rep = {"layers": a.layers, "steps": a.steps, "louis_windows": int(louis_mask.sum()),
           "louis_frames_per_session": dict(per_session), "holdout": sorted(HOLDOUT)}
    changed, louis_ok, louis_total, frames_total = [], 0, 0, 0
    for (s, st, ag), ids in sorted(frames.items()):
        if scene[ids[0]] != "HERO_LIST":
            continue
        ids = np.array(ids); frames_total += 1
        before = scan(old[ids], box[ids], col[ids]); after = scan(new[ids], box[ids], col[ids])
        B = [(int(col[ids][i]), float(box[ids][i][1]), c) for i, c, _ in before]
        A = [(int(col[ids][i]), float(box[ids][i][1]), c) for i, c, _ in after]
        tile = tiles.get((s, st))
        problems, used = [], set()
        for cb, yb, kb in B:
            want = LOUIS if (tile and kb == ANNI and cb == tile[0] and abs(yb - tile[1]) <= .03) else kb
            if want == LOUIS:
                louis_total += 1
            m = [k for k, (ca, ya, ka) in enumerate(A) if k not in used and ca == cb and abs(ya - yb) <= .03]
            if not m:
                problems.append(f"lost {NAMES[kb]} c{cb} y{yb:.3f}"); continue
            k = min(m, key=lambda k: abs(A[k][1] - yb)); used.add(k)
            if A[k][2] != want:
                problems.append(f"c{cb} y{yb:.3f}: {NAMES[want]} -> {NAMES[A[k][2]]}")
            elif want == LOUIS:
                louis_ok += 1
        for k, (ca, ya, ka) in enumerate(A):
            if k not in used:
                problems.append(f"new {NAMES[ka]} c{ca} y{ya:.3f}")
        if problems:
            changed.append({"frame": f"{s}/{st}/{ag}", "problems": problems})
    rep["list_frames"] = frames_total
    rep["louis_tiles_recognized"] = f"{louis_ok}/{louis_total}"
    rep["list_frames_with_other_changes"] = len(changed)
    rep["list_changes"] = changed[:40]
    ho = [c for c in changed if c["frame"].split("/")[0] in HOLDOUT]
    rep["holdout_changes"] = ho
    pers = np.where(np.isin(kind, ["personal"]))[0]
    po, pn = softmax(old[pers, :32]), softmax(new[pers, :32])
    rep["personal_cards"] = int(len(pers))
    rep["personal_class_changed"] = int((po.argmax(1) != pn.argmax(1)).sum())
    cross = {}
    for thr in (.85, .90, .92):
        cross[f"{thr:.2f}_down"] = int(((po.max(1) >= thr) & (pn.max(1) < thr)).sum())
        cross[f"{thr:.2f}_up"] = int(((po.max(1) < thr) & (pn.max(1) >= thr)).sum())
    rep["personal_threshold_crossings"] = cross
    rep["personal_max_conf_delta"] = float(np.abs(po.max(1) - pn.max(1)).max()) if len(pers) else 0.0
    sig = lambda v: 1 / (1 + np.exp(-v))
    rep["personal_domain_max_delta_all_windows"] = float(np.abs(sig(old[:, 32]) - sig(new[:, 32])).max())
    rep["locked_max_delta_all_windows"] = float(np.abs(sig(old[:, 33]) - sig(new[:, 33])).max())
    po_all, pn_all = softmax(old[~louis_mask, :32]), softmax(new[~louis_mask, :32])
    rep["argmax_changed_non_louis_windows"] = int((po_all.argmax(1) != pn_all.argmax(1)).sum())
    rep["argmax_changed_non_louis_confident_windows"] = int(((po_all.argmax(1) != pn_all.argmax(1)) &
                                                             ((po_all.max(1) >= .78) | (pn_all.max(1) >= .78))).sum())
    rep["non_louis_windows"] = int((~louis_mask).sum())
    print(json.dumps({k: v for k, v in rep.items() if k not in ("list_changes",)}, ensure_ascii=False, indent=1)[:4000])
    a.report.write_text(json.dumps(rep, ensure_ascii=False, indent=1))
    if a.out_bin:
        t2 = list(t)
        if "wd1" in q:
            t2[8], t2[9] = q["wd1"].reshape(-1), q["bd1"].reshape(-1)
        t2[10], t2[11] = q["wd2"].reshape(-1), q["bd2"].reshape(-1)
        blob, sha = pack_fp16_model(MAGIC, [np.asarray(x, np.float32) for x in t2])
        a.out_bin.write_bytes(blob); print("wrote", a.out_bin, sha)


if __name__ == "__main__":
    main()
