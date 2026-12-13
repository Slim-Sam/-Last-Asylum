#!/usr/bin/env python3
"""Finding 39, step 2: correct HERO_CARD_STATS vs HERO_CARD_LOCKED for «Кафа» on the 16:9 phone.

Trainable: the dense layer 256->80 (tensors 8, 9) and the HERO_CARD_STATS (4) / HERO_CARD_LOCKED (5)
output columns of tensor 10 with their biases in tensor 11. The convolutions, every other output
column (other scenes and the six flags), the danger detector (12, 13) and the system/helper head
(14, 15) stay bitwise identical (asserted after the fp16 export). A change of the last-layer columns
alone could not separate Кафа from real locked cards without moving dozens of other frames. The original scene training media is not in the repository, so the change is
distilled to the previous model (e711057, 2ea02dfa…250cf) on every recorded decision-report frame
(finetune_scene_kafa_data.py) and every screenshot of the scan archives (finetune_scene_kafa_scans.py, which
hold the only real locked cards of 16:9 screens) while the verified Кафа frames get the label HERO_CARD_STATS.
Result: scene_ui_cnn.bin dac04b22…51d5c8, report research/scene_ui_cnn_kafa_report.json.

Labels (seen by eye, see the audit log): 16:9 frames of the owned SR hero «Кафа» on the
«Характеристики» tab, Lv.111, four equipped items with level badges, «Улучшить» button.
Train: 878127de/130, 8ed738e4/119, a82895dc/1, a82895dc/2 (+ brightness/scale/JPEG/shift variants).
+ their 360x640 copies in the scan archives (SCAN_KAFA_TRAIN).
Hold-out: 4d1447da/53 (separate walk, 15 minutes later) and its 360x640 copy (SCAN_KAFA_HOLDOUT).

Gates (the candidate is written only if all pass):
  * hold-out Кафа: HERO_CARD_STATS >= 0.90 (hero-tab threshold 0.75, no multiscale retry);
  * no other report or scan frame changes its scene unless it is uncertain (< 0.55) before and after;
  * no other frame crosses 0.55 / 0.75 / 0.90 on its scene by more than fp16 noise (0.0105), except
    the crossings in REVIEWED (looked at frame by frame, reason recorded);
  * real locked cards (p >= 0.90 before) stay a confirmed boundary (p >= 0.90, margin >= 0.20);
  * no flag crosses a threshold the Java code applies to it (.20/.45/.52/.55/.80) by more than noise,
    except REVIEWED;
  * 20:9 Кафа cards keep HERO_CARD_STATS >= 0.99.
"""
import argparse
import hashlib
import io
import json
import re
import subprocess
import zipfile
from pathlib import Path

import jax
import jax.numpy as jnp
import numpy as np
import optax
from PIL import Image, ImageEnhance

from cnn_ops import pack_fp16_model, unpack_fp16_model
from finetune_scene_kafa_data import BASE_COMMIT, pooled
from finetune_scene_sr import prepare_input
from train_scene_ui_cnn import SCENE_NAMES

ROOT = Path(__file__).resolve().parents[2]
STATS, LOCKED = SCENE_NAMES.index("HERO_CARD_STATS"), SCENE_NAMES.index("HERO_CARD_LOCKED")
COLUMNS = [STATS, LOCKED]
TRAIN = [("878127de", 130), ("8ed738e4", 119), ("a82895dc", 1), ("a82895dc", 2)]
HOLDOUT = [("4d1447da", 53)]
# The same Кафа captures stored as the previous step's after.jpg (byte-identical to the before.jpg above).
KAFA_AFTER = [("878127de", 129), ("8ed738e4", 118), ("4d1447da", 52), ("a82895dc", 1)]
# The phone also uploads every decision frame at 360x640 in the scan archives (screens_20261213_*.zip):
# the same four Кафа stops (train) and the 4d1447da stop (hold-out), identified by eye (audit log, finding 39).
SCAN_KAFA_TRAIN = ["cnn_step_1797144825113_692-", "cnn_step_1797167541788_724-", "cnn_step_1797167841091_1-",
                   "cnn_step_1797167843710_2-"]
SCAN_KAFA_HOLDOUT = ["cnn_step_1797168945700_60-"]
# Frames a candidate pushed across a threshold in the wrong direction; replayed with --protect-weight.
# heroes_marlena_stats_1796651505483: squad-setup screen whose false HERO_CARD_AWAKEN rose 0.515 -> 0.559.
PROTECT = ["heroes_marlena_stats_1796651505483_b6be16a4.jpg"]
KAFA_20_9 = [("16299962", 31), ("62a58ff6", 46), ("85a433b9", 27), ("8ad67a46", 27), ("afd4f945", 31),
             ("cc192e88", 31), ("f0b182c9", 31)]


# Crossings of at most NOISE (fp16 export level) are not counted. Larger ones are accepted only if they were
# looked at frame by frame (finding 39 audit log) and are harmless for the decision that uses the value.
NOISE = .0105
REVIEWED = {
    "878127de/122/before flag0": "окно «Защита» Дюрана без какого-либо оверлея: ложный системный оверлей 0.555 снижается",
    "e8c7a43b/1/after HERO_LIST": "настоящий список героев; рост уверенности 0.894 -> 0.905",
    "e8c7a43b/2/before HERO_LIST": "тот же кадр списка героев (before следующего шага)",
    "26eb897a/53/after HERO_CARD_STARS": "на кадре открыто окно «Лидерство» Зои (STAT_POPUP); ложный STARS 0.550 уходит ниже 0.55 (ожидание)",
    "scan:20261204_171016/917/step_1796378909262_26.jpg HERO_CARD_LOCKED": "это Кафа (STATS) под баннером; ложный LOCKED 0.577 -> 0.54 (ожидание)",
    "scan:20261207_160624/1866/cnn_step_1796633768242_81.jpg HERO_CARD_STATS": "карточка Зои с подсказкой «Общая Защита»: сцена спорная, ниже 0.55 — ожидание",
    "scan:20261208_173040/3197/events_1796725257973_7f8d7d68.jpg STAT_POPUP": "чат альянса; ложный STAT_POPUP 0.594 снижается",
    "scan:20261208_234627/3579/cnn_step_1796748263532_2.jpg HERO_LIST": "настоящий список героев; уверенность растёт 0.865 -> 0.90",
    "scan:20261213_202029/6526/cnn_step_1797167522589_719-fd97331771ea40b6a984a61db2dc18d5.jpg HERO_CARD_SKILL": "настоящая вкладка «Навык» Дюрана; уверенность растёт",
    "scan:20261213_202029/6520/cnn_step_1797167496430_712-fd97331771ea40b6a984a61db2dc18d5.jpg flag0": "подсказка «Общая Защита» Дюрана без системного окна; ложный флаг оверлея 0.569 снижается",
    "scan:20261202_212950/743/heroes_sintiya_skills_1796221723688_61486d2a.jpg flag3": "вкладка «Навык» Синтии; флаг вкладки «Все» решает только на списке героев",
    "scan:20261201_125951/9/heroes_1796104455105.png flag3": "экран «Зал чести», не список героев; флаг вкладки «Все» здесь не используется",
}


def report_frames(wanted):
    names = subprocess.run(["git", "-C", str(ROOT), "ls-tree", "-r", "--name-only", "origin/master",
                            "helper_data/decision_reports/"], capture_output=True, text=True, check=True).stdout.split()
    out = {}
    for n in names:
        sid = n.rsplit("/", 1)[-1].split("_")[1][:8]
        if not n.endswith(".zip") or sid not in {s for s, _ in wanted}:
            continue
        z = zipfile.ZipFile(io.BytesIO(subprocess.run(["git", "-C", str(ROOT), "show", "origin/master:" + n],
                                                      capture_output=True, check=True).stdout))
        for s, k in wanted:
            base = f"raw/{k:06d}"
            if s == sid and base + "/before.jpg" in z.namelist():
                j = json.loads(z.read(base + "/step.json"))
                raw = z.read(base + "/before.jpg")
                out[(s, k)] = (Image.open(io.BytesIO(raw)).convert("RGB"), j["width"], j["height"],
                               hashlib.sha256(raw).hexdigest())
    missing = [w for w in wanted if w not in out]
    assert not missing, missing
    return out


def variants(img, w, h):
    """Training-only views of one capture: phone-size restore, brightness, JPEG, 1-2% shifts/zoom."""
    full = img.resize((w, h), Image.Resampling.BILINEAR)
    views = [full]
    for b in (.9, .95, 1.05, 1.1):
        views.append(ImageEnhance.Brightness(full).enhance(b))
    for q in (55, 75):
        buf = io.BytesIO(); full.save(buf, "JPEG", quality=q); views.append(Image.open(buf).convert("RGB"))
    for dx, dy, s in ((.01, 0, 1), (-.01, 0, 1), (0, .008, 1), (0, -.008, 1), (0, 0, 1.02), (0, 0, .98)):
        cw, ch = w / s, h / s
        x0, y0 = (w - cw) / 2 + dx * w, (h - ch) / 2 + dy * h
        views.append(full.transform((w, h), Image.Transform.EXTENT, (x0, y0, x0 + cw, y0 + ch), Image.Resampling.BILINEAR))
    return views


def probs(f, w, b):
    a = f @ w + b
    e = np.exp(a - a.max(1, keepdims=True))
    return e / e.sum(1, keepdims=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", type=Path, default=Path("/tmp/sft/data256.npz"))
    ap.add_argument("--scans", type=Path, default=Path("/tmp/sft/scans256.npz"),
                    help="features of the uploaded scan screenshots (finetune_scene_kafa_scans.py); replayed and gated like report frames")
    ap.add_argument("--flag-weight", type=float, default=2000.0)
    ap.add_argument("--near-weight", type=float, default=20.0, help="extra weight of frames near a runtime threshold")
    ap.add_argument("--steps", type=int, default=4000)
    ap.add_argument("--kafa-weight", type=float, default=2.0)
    ap.add_argument("--replay-weight", type=float, default=2000.0)
    ap.add_argument("--boundary-weight", type=float, default=1000.0, help="extra replay weight of confirmed locked cards")
    ap.add_argument("--protect-weight", type=float, default=200.0)
    ap.add_argument("--out-bin", type=Path, default=None)
    ap.add_argument("--report", type=Path, default=Path("/tmp/sft/report.json"))
    a = ap.parse_args()
    # Teacher/base: the scene model before finding 39 (not the asset, which may already hold the result).
    base_raw = subprocess.run(["git", "-C", str(ROOT), "show", BASE_COMMIT + ":asylum_helper_apk/assets/scene_ui_cnn.bin"],
                              capture_output=True, check=True).stdout
    t = unpack_fp16_model(base_raw, b"LASCEN01")
    d = np.load(a.data)
    feat, logits, sid, step, kind = d["feat"], d["logits"], d["sid"], d["step"], d["kind"]
    sc = np.load(a.scans)
    # Scan screenshots join the replay and every gate as sid "scan:<archive>", step = index, kind = member.
    feat = np.concatenate([feat, sc["feat"]]); logits = np.concatenate([logits, sc["logits"]])
    sid = np.concatenate([sid, np.array(["scan:" + n.split(":", 1)[0][8:23] for n in sc["name"]])])
    step = np.concatenate([step, np.arange(len(sc["name"]))])
    kind = np.concatenate([kind, np.array([n.split(":", 1)[1].rsplit("/", 1)[-1] for n in sc["name"]])])
    sm = lambda z: np.exp(z - z.max(1, keepdims=True)) / np.exp(z - z.max(1, keepdims=True)).sum(1, keepdims=True)
    teach = sm(logits[:, :13]); tflag = 1 / (1 + np.exp(-logits[:, 13:]))
    kafa_keys = set(TRAIN + HOLDOUT)
    is_kafa = np.array([((s, int(k)) in kafa_keys and kd == "before") or ((s, int(k)) in KAFA_AFTER and kd == "after")
                        for s, k, kd in zip(sid, step, kind)])
    assert is_kafa.sum() == len(kafa_keys) + len(KAFA_AFTER), is_kafa.sum()
    n_rep = len(d["feat"])
    scan_train = np.array([i >= n_rep and any(k in kind[i] for k in SCAN_KAFA_TRAIN) for i in range(len(kind))])
    scan_hold = np.array([i >= n_rep and any(k in kind[i] for k in SCAN_KAFA_HOLDOUT) for i in range(len(kind))])
    assert scan_train.sum() == len(SCAN_KAFA_TRAIN) and scan_hold.sum() == len(SCAN_KAFA_HOLDOUT)
    is_kafa = is_kafa | scan_train | scan_hold
    frames = report_frames(TRAIN + HOLDOUT + KAFA_20_9)
    restore = lambda key: np.asarray(frames[key][0].resize(frames[key][1:3], Image.Resampling.BILINEAR))
    xt = np.stack([pooled(prepare_input(np.asarray(v)), t) for key in TRAIN for v in variants(*frames[key][:3])])
    xtr = np.stack([pooled(prepare_input(restore(k)), t) for k in TRAIN])
    xh = np.concatenate([np.stack([pooled(prepare_input(restore(k)), t) for k in HOLDOUT]), feat[scan_hold]])
    xt = np.concatenate([xt, feat[scan_train]])
    x20 = np.stack([pooled(prepare_input(restore(k)), t) for k in KAFA_20_9])

    W8 = t[8].reshape(256, 80); B8 = t[9]; W10 = t[10].reshape(80, 19); B11 = t[11]
    keep = ~is_kafa
    xr = jnp.array(feat[keep]); tr = jnp.array(teach[keep]); tf = jnp.array(tflag[keep])
    # Frames where STATS or LOCKED matter most are replayed with a higher weight.
    tk = teach[keep]; srt = np.sort(tk, 1)
    boundary = (tk.argmax(1) == LOCKED) & (tk.max(1) >= .9) & (srt[:, -1] - srt[:, -2] >= .2)
    wr = np.where(boundary, a.boundary_weight, np.where(tk[:, [STATS, LOCKED]].max(1) > .05, 4.0, 1.0))
    # Frames whose scene confidence or a flag lies near a threshold the Java code applies.
    near_scene = np.min(np.abs(tk.max(1)[:, None] - np.array([.55, .75, .90])), 1) < .03
    fk = tflag[keep]
    near_flag = np.zeros((len(fk), 6), bool)
    for j, thrs in {0: (.55,), 1: (.55,), 2: (.45, .55), 3: (.20, .52, .80), 4: (.20, .80), 5: (.20, .80)}.items():
        near_flag[:, j] = np.min(np.abs(fk[:, j:j + 1] - np.array(thrs)), 1) < .05
    protect = np.array([any(k == x for k in PROTECT) for x in kind[keep]])
    assert protect.sum() == len(PROTECT)
    wr = jnp.array(wr * np.where(near_scene, a.near_weight, 1.0) * np.where(protect, a.protect_weight, 1.0))
    wf = jnp.array(np.where(near_flag, a.near_weight, 1.0))
    xk = jnp.array(xt); mask = jnp.zeros(19).at[jnp.array(COLUMNS)].set(1.0)
    opt = optax.adam(optax.cosine_decay_schedule(1e-3, a.steps))
    params = (jnp.zeros((256, 80)), jnp.zeros(80), jnp.zeros((80, 19)), jnp.zeros(19)); state = opt.init(params)

    def fwd(p, x):
        f = jax.nn.relu(x @ (W8 + p[0]) + B8 + p[1])
        return f @ (W10 + p[2] * mask) + B11 + p[3] * mask

    def loss(p):
        z = fwd(p, xr)
        replay = (optax.softmax_cross_entropy(z[:, :13], tr) * wr).sum() / wr.sum()
        flags = ((optax.sigmoid_binary_cross_entropy(z[:, 13:], tf) - optax.sigmoid_binary_cross_entropy(
            jnp.log(tf + 1e-7) - jnp.log1p(-tf + 1e-7), tf)) * wf).sum() / wf.sum()
        label = optax.softmax_cross_entropy_with_integer_labels(fwd(p, xk)[:, :13], jnp.full(len(xt), STATS)).mean()
        reg = sum(jnp.mean(v ** 2) for v in p)
        return a.replay_weight * replay + a.flag_weight * flags + a.kafa_weight * label + .05 * reg

    @jax.jit
    def upd(p, s):
        v, g = jax.value_and_grad(loss)(p); u, s = opt.update(g, s, p)
        return optax.apply_updates(p, u), s, v

    for i in range(a.steps):
        params, state, value = upd(params, state)
        if i % 500 == 0 or i == a.steps - 1:
            print(f"step {i} loss {float(value):.5f}", flush=True)

    out = [v.copy() for v in t]
    out[8] = (W8 + np.asarray(params[0])).reshape(-1).astype(t[8].dtype); out[9] = (B8 + np.asarray(params[1])).astype(t[9].dtype)
    out[10].reshape(80, 19)[:, COLUMNS] += np.asarray(params[2])[:, COLUMNS]
    out[11][COLUMNS] += np.asarray(params[3])[COLUMNS]
    raw, sha = pack_fp16_model(b"LASCEN01", out)
    q = unpack_fp16_model(raw, b"LASCEN01")
    frozen = [i for i in range(19) if i not in COLUMNS]
    for i in range(len(t)):
        if i not in (8, 9, 10, 11):
            assert np.array_equal(q[i], t[i]), i
    assert np.array_equal(q[10].reshape(80, 19)[:, frozen], t[10].reshape(80, 19)[:, frozen])
    assert np.array_equal(q[11][frozen], t[11][frozen])

    def run(tt, x):
        f = np.maximum(x @ tt[8].reshape(256, 80) + tt[9], 0)
        z = f @ tt[10].reshape(80, 19) + tt[11]
        return sm(z[:, :13]), 1 / (1 + np.exp(-z[:, 13:]))
    po, fo = run(t, feat); pn, fn = run(q, feat)
    o_arg, n_arg = po.argmax(1), pn.argmax(1)
    rep = {"base_sha256": hashlib.sha256(base_raw).hexdigest(), "sha256": sha, "bytes": len(raw), "steps": a.steps,
           "kafa_weight": a.kafa_weight, "replay_weight": a.replay_weight, "flag_weight": a.flag_weight, "near_weight": a.near_weight, "boundary_weight": a.boundary_weight, "trainable": "tensors 8, 9 (dense 256->80); tensor 10 columns 4,5 and tensor 11 entries 4,5",
           "report_frames": int(len(feat) - len(sc["name"])), "scan_frames": int(len(sc["name"])), "kafa_train": [f"{s}/{k}" for s, k in TRAIN],
           "kafa_train_views": int(len(xt)), "kafa_holdout": [f"{s}/{k}" for s, k in HOLDOUT] + SCAN_KAFA_HOLDOUT,
           "kafa_scan_train": SCAN_KAFA_TRAIN,
           "kafa_sha256": {f"{s}/{k}": frames[(s, k)][3] for s, k in TRAIN + HOLDOUT}}
    rows = []
    for name, x in (("train", xtr), ("holdout", xh), ("kafa_20_9", x20)):
        a0, a1 = run(t, x)[0], run(q, x)[0]
        rows.append({"set": name, "before": [f"{SCENE_NAMES[int(p.argmax())]} {p.max():.3f}" for p in a0],
                     "after": [f"{SCENE_NAMES[int(p.argmax())]} {p.max():.3f}" for p in a1],
                     "stats_after_min": float(a1[:, STATS].min())})
    rep["kafa"] = rows
    other = ~is_kafa
    changed = np.flatnonzero(other & (o_arg != n_arg))
    rep["other_frames_scene_changed"] = [f"{sid[i]}/{step[i]}/{kind[i]}: {SCENE_NAMES[o_arg[i]]} {po[i].max():.3f} -> "
                                         f"{SCENE_NAMES[n_arg[i]]} {pn[i].max():.3f}" for i in changed]
    cross = {}
    for thr in (.55, .75, .90):
        down = np.flatnonzero(other & (o_arg == n_arg) & (po.max(1) >= thr) & (pn.max(1) < thr))
        up = np.flatnonzero(other & (o_arg == n_arg) & (po.max(1) < thr) & (pn.max(1) >= thr))
        cross[f"{thr:.2f}"] = {"down": [f"{sid[i]}/{step[i]}/{kind[i]} {SCENE_NAMES[o_arg[i]]} {po[i].max():.3f}->{pn[i].max():.3f}" for i in down],
                               "up": [f"{sid[i]}/{step[i]}/{kind[i]} {SCENE_NAMES[o_arg[i]]} {po[i].max():.3f}->{pn[i].max():.3f}" for i in up]}
    rep["other_frames_threshold_crossings"] = cross
    srt_o, srt_n = np.sort(po, 1), np.sort(pn, 1)
    bound_o = (o_arg == LOCKED) & (po.max(1) >= .9) & (srt_o[:, -1] - srt_o[:, -2] >= .2)
    bound_n = (n_arg == LOCKED) & (pn.max(1) >= .9) & (srt_n[:, -1] - srt_n[:, -2] >= .2)
    rep["locked_boundary_frames_before"] = int(bound_o.sum())
    rep["locked_boundary_frames_after"] = int(bound_n.sum())
    rep["locked_boundary_lost"] = [f"{sid[i]}/{step[i]}/{kind[i]}" for i in np.flatnonzero(bound_o & ~bound_n)]
    rep["locked_boundary_new"] = [f"{sid[i]}/{step[i]}/{kind[i]}" for i in np.flatnonzero(bound_n & ~bound_o)]
    rep["locked_boundary_min_p_after"] = float(pn[bound_o].max(1).min()) if bound_o.any() else None
    rep["max_abs_prob_delta_other_frames"] = float(np.abs(po[other] - pn[other]).max())
    rep["max_abs_flag_delta_all_frames"] = float(np.abs(fo - fn).max())
    fc = []
    # Thresholds the Java code applies to each flag (decisions .45/.52/.55; report-image expectations .20/.80).
    flag_thr = {0: (.55,), 1: (.55,), 2: (.45, .55), 3: (.20, .52, .80), 4: (.20, .80), 5: (.20, .80)}
    for j, thrs in flag_thr.items():
        for thr in thrs:
            for i in np.flatnonzero((fo[:, j] >= thr) != (fn[:, j] >= thr)):
                fc.append(f"{sid[i]}/{step[i]}/{kind[i]} flag{j} {fo[i, j]:.3f}->{fn[i, j]:.3f} @{thr}")
    rep["flag_threshold_crossings"] = fc
    rep["loss"] = float(value)
    a.report.parent.mkdir(parents=True, exist_ok=True)
    a.report.write_text(json.dumps(rep, ensure_ascii=False, indent=1) + "\n")
    print(json.dumps({k: rep[k] for k in ("sha256", "report_frames", "locked_boundary_frames_before",
                                          "locked_boundary_frames_after", "max_abs_prob_delta_other_frames")}, ensure_ascii=False))
    for r in rows:
        print(r)
    print("changed", len(changed), rep["other_frames_scene_changed"][:10])
    print("crossings", {k: (len(v["down"]), len(v["up"])) for k, v in cross.items()}, "flags", len(fc),
          "flag_delta", round(rep["max_abs_flag_delta_all_frames"], 4), "boundary lost/new", rep["locked_boundary_lost"], rep["locked_boundary_new"])
    def delta(x):
        a0, a1 = re.search(r"([\d.]+)->([\d.]+)", x).groups()
        return abs(float(a1) - float(a0))

    def key(x):
        return " ".join(x.split(" ")[:2])
    # A scene change is tolerated only where the frame is uncertain before AND after (< 0.55: every
    # decision path treats it as unconfirmed and waits/retries at higher resolution).
    bad_changes = [rep["other_frames_scene_changed"][n] for n, i in enumerate(changed) if po[i].max() >= .55 or pn[i].max() >= .55]
    unreviewed = [x for v in cross.values() for x in v["down"] + v["up"] if delta(x) > NOISE and key(x) not in REVIEWED]
    unreviewed += [x for x in fc if delta(x) > NOISE and key(x) not in REVIEWED]
    rep["noise_tolerance"] = NOISE
    rep["reviewed_crossings"] = REVIEWED
    rep["confident_scene_changes"] = bad_changes
    rep["unreviewed_crossings"] = unreviewed
    print("confident scene changes", bad_changes, "unreviewed", unreviewed)
    ok = (rows[1]["stats_after_min"] >= .90 and rows[2]["stats_after_min"] >= .99 and not bad_changes
          and not unreviewed and not rep["locked_boundary_lost"] and not rep["locked_boundary_new"])
    a.report.write_text(json.dumps(rep, ensure_ascii=False, indent=1) + "\n")
    print("GATES", "PASS" if ok else "FAIL")
    if ok and a.out_bin:
        a.out_bin.write_bytes(raw)
        print("written", a.out_bin)


if __name__ == "__main__":
    main()
