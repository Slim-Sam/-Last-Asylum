#!/usr/bin/env python3
"""Report 1.0.70 (15.12, BlueStacks 720x1280): the clean «Характеристики» card of the SSR hero «Стеллар» gets a false
system/helper overlay flag (0.60-0.79 at 96x128; helper pixels and banner pixels absent), six waits and STOP — both hero
walks of the evening ended there. The archive shows the same on 11.12-13.12 (0.54-0.91). Same class of error as Lucius
after 1.0.53 (finetune_system_overlay.py).

Only the additive system/helper residual head (tensors 14 [256] and 15 [1], added to the overlay_system_or_helper logit)
changes; tensors 0-13 (convolutions, dense head, every scene column, the other five flags, danger boxes) stay bitwise
identical. Minimum-L2 change of the residual (convex QP, Clarabel) under hard logit constraints, 0.08 logit margin,
|weights| <= 4; no threshold change, no per-hero routing:

  * «Стеллар» run 1 (scan copies 360x640 steps 520, 535-541; report frames 37e0a08f/438, f93ab4de/3), brightness
    .90-1.10, widths 96/144/192: flag <= 0.15; with a synthetic helper pill / system volume bar >= 0.85 at 96 and never
    weaker than before at 144/192 (the overlay is still seen);
  * REVIEWED: every other «Стеллар» card in the scan/report archives (found by embedding similarity, checked by eye):
    train ones <= 0.40; five under the Helper's own status pill never weaker (a veto stays a veto); four clean «Люциус»
    cards that sat just above 0.55 <= 0.50;
  * historical labelled media of the original trainer (931 + 23): every labelled overlay keeps >= max(.60, before-.03),
    every clean frame stays < .55 as before (as in the Lucius repair); Lucius live53 recovery/validation as there;
  * every other frame we have — all decision-report frames (96, restored to phone size), all scan screenshots (96), every
    fixture image (96/144/192) — keeps its side of 0.55 with a 0.06 logit margin (a veto stays a veto);
  * hold-out (not constrained): run 2 (scan steps 25, 40-46; report 561c3814) and the 13.12 sessions 202029, 203634 and
    4d1447da must fall < .55.

Writes the candidate and a report; the app asset is replaced only by hand after the gates pass. Embeddings of the
frozen tensors are cached in --work-dir. Reads helper_data/ and origin/master (git), no network.
"""
import argparse
import hashlib
import io
import json
import re
import subprocess
import zipfile
from importlib.metadata import version
from pathlib import Path

import jax
import jax.numpy as jnp
import numpy as np
from PIL import Image, ImageEnhance
import clarabel
from scipy import sparse
from scipy.special import expit, logit

from cnn_ops import pack_fp16_model, unpack_fp16_model
from train_scene_multiscale import SHAPES, prepare_input as multiscale_input
from train_scene_ui_cnn import build_datasets, synthesize_overlays

ROOT = Path(__file__).resolve().parents[2]
COLUMN = 13  # overlay_system_or_helper logit (13 scenes, then the flags)
BASE_COMMIT = 'f7d5572'  # finding 39 «Кафа» model, the published baseline
BASE_SHA = 'dac04b22049074443e83906f43c8e2f888a664f46356d52dbcd2619d0351d5c8'
# run 1 (scan 18:36:49 + reports 37e0a08f, f93ab4de) trains; run 2 (scan 18:41:13 + report 561c3814) is held out.
STELLAR_TRAIN = ('screens_20261215_183649_17d580ec.zip', {520, *range(535, 542)})
STELLAR_HOLDOUT = ('screens_20261215_184113_5523a293.zip', {25, *range(40, 47)})
STELLAR_REPORTS = {('37e0a08f', 438): 'train', ('f93ab4de', 3): 'train', ('561c3814', 25): 'holdout', ('561c3814', 40): 'holdout'}
BOUNDARY = float(logit(.55))
# Every other «Стеллар» «Характеристики» frame we have (scan + decision-report archives 11.12-15.12, phones and BlueStacks),
# found by embedding similarity to the run-1 frames and reviewed by eye one by one (top strip included): 31 clean cards
# (13.12 session 202029 / 203634 / 4d1447da and run 2 held out; train ones <= 0.40), and 5 frames under the Helper's own status pill
# («Обход · Шаг 9: …», a real helper overlay — may not get weaker). Base values 0.29-0.89; 13.12 already had four STOPs here.
REVIEWED = {
    'report:561c3814/39/after': 'holdout',
    'report:37e0a08f/437/after': 'train',
    'report:561c3814/24/after': 'holdout',
    'scan:screens_20261213_202012_ebc6cc62.zip:screens/cnn_step_1797144447325_535-8847171f9aef4660aa90cf23f4087a85.jpg': 'train',
    'report:8ed738e4/2/before': 'train',
    'scan:screens_20261211_151227_80336be8.zip:screens/cnn_step_1796976591519_390-2e3ec635c9d342f384231f0184f9c021.jpg': 'train',
    'report:a3d55f7e/383/before': 'train',
    'report:f93ab4de/2/after': 'train',
    'report:bdd75bab/437/before': 'train',
    'report:8ed738e4/8/before': 'train',
    'scan:screens_20261213_202012_ebc6cc62.zip:screens/cnn_step_1797144398600_516-8847171f9aef4660aa90cf23f4087a85.jpg': 'train',
    'report:1aae9a2b/26/before': 'train',
    'report:4d1447da/26/before': 'holdout',
    'report:878127de/23/before': 'train',
    'scan:screens_20261213_202029_b24c4c8a.zip:screens/cnn_step_1797167064744_586-fd97331771ea40b6a984a61db2dc18d5.jpg': 'holdout',
    'scan:screens_20261213_202012_ebc6cc62.zip:screens/cnn_step_1797144473572_552-8847171f9aef4660aa90cf23f4087a85.jpg': 'train',
    'scan:screens_20261211_163849_9f8c5a06.zip:screens/cnn_step_1796981716379_27-1a20dee343eb46e0a685e247eafbe34c.jpg': 'train',
    'scan:screens_20261213_202012_ebc6cc62.zip:screens/cnn_step_1797144467935_547-8847171f9aef4660aa90cf23f4087a85.jpg': 'train',
    'scan:screens_20261213_202012_ebc6cc62.zip:screens/cnn_step_1797144469969_549-8847171f9aef4660aa90cf23f4087a85.jpg': 'train',
    'scan:screens_20261213_203634_a7eb8579.zip:screens/cnn_step_1797168875577_26-79fc0bc43a3549bcb8e2c397ea082e8f.jpg': 'holdout',
    'report:878127de/29/before': 'helper_pill',
    'scan:screens_20261213_202029_b24c4c8a.zip:screens/cnn_step_1797167103162_601-fd97331771ea40b6a984a61db2dc18d5.jpg': 'helper_pill',
    'scan:screens_20261213_202012_ebc6cc62.zip:screens/cnn_step_1797144471071_550-8847171f9aef4660aa90cf23f4087a85.jpg': 'train',
    'scan:screens_20261213_202012_ebc6cc62.zip:screens/cnn_step_1797144445089_533-8847171f9aef4660aa90cf23f4087a85.jpg': 'train',
    'scan:screens_20261213_202012_ebc6cc62.zip:screens/cnn_step_1797144472062_551-8847171f9aef4660aa90cf23f4087a85.jpg': 'train',
    'scan:screens_20261213_202029_b24c4c8a.zip:screens/cnn_step_1797167099289_599-fd97331771ea40b6a984a61db2dc18d5.jpg': 'helper_pill',
    'report:1aae9a2b/25/after': 'train',
    'scan:screens_20261211_151227_80336be8.zip:screens/cnn_step_1796976590533_389-2e3ec635c9d342f384231f0184f9c021.jpg': 'train',
    'report:a3d55f7e/364/after': 'train',
    'report:4d1447da/25/after': 'holdout',
    'scan:screens_20261213_202029_b24c4c8a.zip:screens/cnn_step_1797167097766_598-fd97331771ea40b6a984a61db2dc18d5.jpg': 'helper_pill',
    'report:a3d55f7e/380/before': 'train',
    'scan:screens_20261213_202012_ebc6cc62.zip:screens/cnn_step_1797144444322_532-8847171f9aef4660aa90cf23f4087a85.jpg': 'train',
    'report:bdd75bab/436/after': 'train',
    'report:8ed738e4/7/after': 'train',
    'scan:screens_20261213_202012_ebc6cc62.zip:screens/cnn_step_1797144468975_548-8847171f9aef4660aa90cf23f4087a85.jpg': 'train',
    'scan:screens_20261213_202012_ebc6cc62.zip:screens/cnn_step_1797144467070_546-8847171f9aef4660aa90cf23f4087a85.jpg': 'train',
    'scan:screens_20261211_151227_80336be8.zip:screens/cnn_step_1796976585084_385-2e3ec635c9d342f384231f0184f9c021.jpg': 'train',
    'report:8ed738e4/1/after': 'train',
    'scan:screens_20261213_202029_b24c4c8a.zip:screens/cnn_step_1797167100862_600-fd97331771ea40b6a984a61db2dc18d5.jpg': 'holdout',
    'report:878127de/4/after': 'helper_pill',
    'scan:screens_20261213_202029_b24c4c8a.zip:screens/cnn_step_1797167096404_597-fd97331771ea40b6a984a61db2dc18d5.jpg': 'holdout',
    'scan:screens_20261213_202012_ebc6cc62.zip:screens/cnn_step_1797144446100_534-8847171f9aef4660aa90cf23f4087a85.jpg': 'train',
    # clean «Люциус» cards (the 1.0.53 hero) that sat just above 0.55 and so blocked the repair; reviewed by eye
    'report:bdd75bab/340/after': 'lucius',
    'report:bdd75bab/325/after': 'lucius',
    'report:4d1447da/20/after': 'lucius',
    'scan:screens_20261213_202012_ebc6cc62.zip:screens/cnn_step_1797144133423_409-8847171f9aef4660aa90cf23f4087a85.jpg': 'lucius',
}


def git_bytes(path):
    return subprocess.run(['git', '-C', str(ROOT), 'show', 'origin/master:' + path], capture_output=True, check=True).stdout


def git_names(prefix):
    return subprocess.run(['git', '-C', str(ROOT), 'ls-tree', '-r', '--name-only', 'origin/master', prefix],
                          capture_output=True, text=True, check=True).stdout.split()


def step_of(member):
    m = re.search(r'_(\d+)-[0-9a-f]+\.jpg$', member)
    return int(m.group(1)) if m else -1


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    for key in ('model-zip', 'media', 'work-dir', 'output', 'report'):
        ap.add_argument('--' + key, type=Path, required=True)
    a = ap.parse_args()
    a.work_dir.mkdir(parents=True, exist_ok=True)
    base_raw = subprocess.run(['git', '-C', str(ROOT), 'show', BASE_COMMIT + ':asylum_helper_apk/assets/scene_ui_cnn.bin'],
                              capture_output=True, check=True).stdout
    assert hashlib.sha256(base_raw).hexdigest() == BASE_SHA, 'unexpected scene model baseline'
    base = unpack_fp16_model(base_raw, b'LASCEN01')
    assert len(base) == 16
    params = [jnp.array(v.reshape(s)) for v, s in zip(base[:14], SHAPES)]

    @jax.jit
    def embedding(x):
        h = x[None]
        for i, s in enumerate((2, 2, 2, 1)):
            h = jax.nn.relu(jax.lax.conv_general_dilated(h, params[2 * i], (s, s), ((1, 1), (1, 1)),
                                                         dimension_numbers=('NHWC', 'HWIO', 'NHWC')) + params[2 * i + 1])
        gh = h.shape[1]
        p = jnp.concatenate([h.mean((1, 2)), h[:, :gh // 4].mean((1, 2)), h[:, gh // 4:3 * gh // 4].mean((1, 2)),
                             h[:, 3 * gh // 4:].mean((1, 2))], axis=-1)
        return jnp.concatenate([p[0], jax.nn.relu(p @ params[8] + params[9])[0]])

    fs, labels, tags, kinds = [], [], [], []
    cache = a.work_dir / f'features_{BASE_SHA[:8]}.npz'  # embeddings only (frozen tensors 0-9); delete to rebuild
    if cache.exists():
        z = np.load(cache, allow_pickle=False)
        fs, labels, tags, kinds = list(z['f']), list(z['labels']), list(z['tags']), list(z['kinds'])
    else:
        collect(a, embedding, fs, labels, tags, kinds)
        np.savez(cache, f=np.stack(fs), labels=np.array(labels), tags=np.array(tags), kinds=np.array(kinds))
    fit_and_export(a, base, fs, labels, tags, kinds)


def collect(a, embedding, fs, labels, tags, kinds):

    def add(x, label, tag, kind):
        fs.append(np.asarray(embedding(jnp.asarray(x, jnp.float32))))
        labels.append(label); tags.append(tag); kinds.append(kind)

    def add_rgb(rgb, label, tag, kind, widths=(96,)):
        for w in widths:
            add(multiscale_input(rgb, w), label, f'{tag}@{w}', kind)

    # 1) historical labelled media (original trainer)
    replay, evaluation = build_datasets(ROOT, a.model_zip, a.media)
    print('historical', len(replay), len(evaluation), flush=True)
    assert (len(replay), len(evaluation)) == (931, 23), 'incomplete historical media'
    for r in replay + evaluation:
        add(r[0], int(r[2][0]), r[6], 'historical')
    # 2) Lucius live53 (as in the Lucius repair)
    manifest = json.loads((ROOT / 'scripts/fixtures/live53_overlay/manifest.json').read_text())
    for row in manifest['samples']:
        path = ROOT / row['image']; assert hashlib.sha256(path.read_bytes()).hexdigest() == row['sha256']
        image = Image.open(path).convert('RGB'); training = row['split'] == 'recovery_train'
        for b in ((.90, .95, 1., 1.05, 1.10) if training else (1.,)):
            clean = np.asarray(ImageEnhance.Brightness(image).enhance(b))
            for variant in ('clean', 'helper_pill', 'system_volume'):
                rgb = clean if variant == 'clean' else synthesize_overlays(clean, np.random.default_rng(53), variant)
                add_rgb(rgb, int(variant != 'clean'), f'{path.name}:{b}:{variant}', ('recovery' if training else 'validation')
                        + ('_clean' if variant == 'clean' else '_overlay'), (96, 144, 192))
    print('live53', len(fs), flush=True)
    # 3) «Стеллар» train / hold-out (scan copies) and every other scan screenshot
    scans = {p.name: p.read_bytes for p in sorted((ROOT / 'helper_data/scans').glob('screens_*.zip'))}
    for n in git_names('helper_data/scans/'):
        b = n.rsplit('/', 1)[-1]
        if b.startswith('screens_') and b.endswith('.zip') and b not in scans:
            scans[b] = (lambda n=n: git_bytes(n))
    stellar_seen = {'train': 0, 'holdout': 0}
    for zi, (name, read) in enumerate(sorted(scans.items())):
        try:
            z = zipfile.ZipFile(io.BytesIO(read()))
        except zipfile.BadZipFile:
            continue
        for m in sorted(z.namelist()):
            if not m.lower().endswith(('.jpg', '.jpeg', '.png')):
                continue
            try:
                im = Image.open(io.BytesIO(z.read(m))).convert('RGB')
            except Exception:
                continue
            if im.width < 200 or im.height < im.width:
                continue
            tag = f'scan:{name}:{m}'
            if name == STELLAR_TRAIN[0] and step_of(m) in STELLAR_TRAIN[1]:
                stellar_seen['train'] += 1
                for b in (.90, .95, 1., 1.05, 1.10):
                    clean = np.asarray(ImageEnhance.Brightness(im).enhance(b))
                    add_rgb(clean, 0, f'{tag}:{b}', 'stellar_clean', (96, 144, 192))
                    if b == 1.:
                        for variant in ('helper_pill', 'system_volume'):
                            add_rgb(synthesize_overlays(clean, np.random.default_rng(70), variant), 1, f'{tag}:{variant}',
                                    'stellar_overlay', (96, 144, 192))
                continue
            if name == STELLAR_HOLDOUT[0] and step_of(m) in STELLAR_HOLDOUT[1]:
                stellar_seen['holdout'] += 1
                add_rgb(np.asarray(im), 0, tag, 'stellar_holdout', (96, 144, 192))
                continue
            add_rgb(np.asarray(im), -1, tag, 'scan')
        print(f'  scans {zi + 1}/{len(scans)} {name}: {len(fs)}', flush=True)
    assert stellar_seen == {'train': 8, 'holdout': 8}, stellar_seen
    # 4) decision-report frames (restored to the phone size, 96 = runtime standard pass)
    stellar_reports_seen = set()
    for zi, n in enumerate(git_names('helper_data/decision_reports/')):
        if not n.endswith('.zip'):
            continue
        sid = n.rsplit('/', 1)[-1].split('_')[1][:8]
        z = zipfile.ZipFile(io.BytesIO(git_bytes(n))); nl = set(z.namelist())
        for m in sorted(nl):
            if not m.endswith('step.json'):
                continue
            j = json.loads(z.read(m)); w, h = j.get('width'), j.get('height'); bdir = m.rsplit('/', 1)[0]
            step = int(bdir.rsplit('/', 1)[-1])
            for kind, jp in (('before', bdir + '/before.jpg'), ('after', bdir + '/outcome/after.jpg')):
                if jp not in nl or not w or not h:
                    continue
                im = Image.open(io.BytesIO(z.read(jp))).convert('RGB')
                if im.size != (w, h):
                    im = im.resize((w, h), Image.Resampling.BILINEAR)
                role = STELLAR_REPORTS.get((sid, step)) if kind == 'before' else None
                tag = f'report:{sid}/{step}/{kind}'
                if role == 'train':
                    for b in (.90, 1., 1.10):
                        add_rgb(np.asarray(ImageEnhance.Brightness(im).enhance(b)), 0, f'{tag}:{b}', 'stellar_clean', (96, 144, 192))
                elif role == 'holdout':
                    add_rgb(np.asarray(im), 0, tag, 'stellar_holdout', (96, 144, 192))
                else:
                    add_rgb(np.asarray(im), -1, tag, 'report')
                stellar_reports_seen.add((sid, step)) if role else None
        print(f'  reports {zi + 1}: {len(fs)}', flush=True)
    assert stellar_reports_seen == set(STELLAR_REPORTS), stellar_reports_seen
    # 5) every fixture image at the three widths (live70_stellar holds copies of the «Стеллар» frames above)
    for folder in sorted(p for p in (ROOT / 'scripts/fixtures').iterdir() if p.is_dir() and p.name != 'live70_stellar'):
        for path in sorted(folder.rglob('*')):
            if path.suffix.lower() not in ('.png', '.jpg', '.jpeg'):
                continue
            try:
                im = Image.open(path).convert('RGB')
            except Exception:
                continue
            if im.width < 200 or im.height < im.width:
                continue
            add_rgb(np.asarray(im), -1, f'fixture:{path.relative_to(ROOT / "scripts/fixtures")}', 'guard', (96, 144, 192))
        print(f'  fixtures {folder.name}: {len(fs)}', flush=True)



def fit_and_export(a, base, fs, labels, tags, kinds):
    kinds = list(kinds); found = set()
    for i, t in enumerate(tags):
        key = str(t)[:-3]
        if kinds[i] in ('scan', 'report') and str(t).endswith('@96') and key in REVIEWED:
            kinds[i] = {'train': 'stellar_reviewed', 'holdout': 'stellar_holdout', 'helper_pill': 'stellar_helper_pill',
                        'lucius': 'lucius_reviewed'}[REVIEWED[key]]
            found.add(key)
    assert found == set(REVIEWED), set(REVIEWED) - found
    f = np.stack(fs).astype(np.float64); labels = np.array(labels)
    x = np.column_stack([f[:, :256], np.ones(len(f))])
    w0 = np.r_[base[14], base[15]].astype(np.float64)
    before = f[:, 256:] @ base[10].reshape(80, 19)[:, COLUMN] + float(base[11][COLUMN]) + x @ w0
    lower = np.full(len(x), -np.inf); upper = np.full(len(x), np.inf)
    for i, (label, kind) in enumerate(zip(labels, kinds)):
        if kind in ('stellar_holdout',):
            continue
        if kind == 'stellar_reviewed':
            upper[i] = logit(.40)
        elif kind == 'lucius_reviewed':
            upper[i] = logit(.50)
        elif kind == 'stellar_helper_pill':  # a vetoed pill stays vetoed, a weak one gets no weaker
            lower[i] = min(before[i] - .03, BOUNDARY + .06) if before[i] >= BOUNDARY else before[i] - .03
        elif kind == 'stellar_overlay' and not str(tags[i]).endswith('@96'):
            lower[i] = min(logit(.85), before[i] - .03)  # base misses the volume bar at 144/192 too; never weaker
        elif kind.endswith('_clean'):
            upper[i] = logit(.15)
        elif kind.endswith('_overlay'):
            lower[i] = logit(.85)
        elif label == 1:
            lower[i] = max(logit(.60), before[i] - .03)
        elif before[i] >= BOUNDARY:
            lower[i] = max(BOUNDARY + .06, before[i] - .03)
        else:
            upper[i] = min(BOUNDARY - .06, before[i] + .30)
    lo, hi = lower - before + .08, upper - before - .08  # constraint on x @ d
    # Convex QP: min 1/2 |d|^2 subject to every finite logit bound and |w0 + d| <= 4 (Clarabel interior point).
    rows_lo = np.where(np.isfinite(lo))[0]; rows_hi = np.where(np.isfinite(hi))[0]
    a_ub = np.vstack([-x[rows_lo], x[rows_hi], np.eye(257), -np.eye(257)])
    b_ub = np.r_[-lo[rows_lo], hi[rows_hi], 4. - w0, 4. + w0]
    quiet = clarabel.DefaultSettings(); quiet.verbose = False
    solver = clarabel.DefaultSolver(sparse.csc_matrix(np.eye(257)), np.zeros(257), sparse.csc_matrix(a_ub), b_ub,
                                    [clarabel.NonnegativeConeT(len(b_ub))], quiet)
    solution = solver.solve()
    print('QP', solution.status, len(rows_lo), len(rows_hi), flush=True)
    if str(solution.status) != 'Solved':
        # Diagnosis only: elastic version (every logit bound may be violated at a cost) -> list the conflicting frames.
        n = len(rows_lo) + len(rows_hi)
        a_el = sparse.vstack([sparse.hstack([sparse.csr_matrix(a_ub[:n]), -sparse.eye(n)]),
                              sparse.hstack([sparse.csr_matrix((n, 257)), -sparse.eye(n)]),
                              sparse.hstack([sparse.csr_matrix(a_ub[n:]), sparse.csr_matrix((514, n))])]).tocsc()
        b_el = np.r_[b_ub[:n], np.zeros(n), b_ub[n:]]
        el = clarabel.DefaultSolver(sparse.block_diag([sparse.eye(257), sparse.csr_matrix((n, n))]).tocsc(),
                                    np.r_[np.zeros(257), np.full(n, 100.)], a_el, b_el,
                                    [clarabel.NonnegativeConeT(len(b_el))], quiet).solve()
        slack = np.asarray(el.x[257:]); rows = np.r_[rows_lo, rows_hi]; dd = np.asarray(el.x[:257])
        for j in np.argsort(-slack)[:60]:
            if slack[j] < 1e-4: break
            i = rows[j]
            print(f'conflict {slack[j]:.3f} {kinds[i]} {tags[i]} before={expit(before[i]):.3f} elastic={expit(before[i] + x[i] @ dd):.3f}')
        raise SystemExit(('no feasible bounded repair; do not export', str(solution.status)))
    d = np.asarray(solution.x)
    v = x @ d
    assert np.all(v >= lo - 1e-6) and np.all(v <= hi + 1e-6)
    candidate = [t.copy() for t in base]
    candidate[14] = (w0[:256] + d[:256]).astype(np.float32); candidate[15] = np.array([w0[256] + d[256]], np.float32)
    raw, sha = pack_fp16_model(b'LASCEN01', candidate); q = unpack_fp16_model(raw, b'LASCEN01')
    for i in range(14):
        np.testing.assert_array_equal(q[i], base[i])
    assert max(np.max(abs(q[14])), np.max(abs(q[15]))) <= 4.
    after = before - x @ w0 + x @ np.r_[q[14], q[15]].astype(np.float64)
    assert np.all(after >= lower - 1e-5) and np.all(after <= upper + 1e-5), 'fp16 margin regression; do not export'
    hold = [i for i, k in enumerate(kinds) if k == 'stellar_holdout']
    hold_max = float(np.max(expit(after[hold])))
    assert hold_max < .55, ('hold-out «Стеллар» still vetoed', hold_max)
    crossings = [dict(tag=tags[i], kind=kinds[i], before=float(expit(before[i])), after=float(expit(after[i])))
                 for i in range(len(x)) if (before[i] >= BOUNDARY) != (after[i] >= BOUNDARY)]
    unexpected = [c for c in crossings if not c['kind'].startswith(('stellar', 'lucius'))]
    assert not unexpected, ('an unreviewed frame changed its side of 0.55', unexpected[:5])
    rows = [dict(tag=t, kind=k, label=int(l), before=float(expit(b)), after=float(expit(c)))
            for t, k, l, b, c in zip(tags, kinds, labels, before, after)
            if k != 'scan' and k != 'report' and k != 'guard' or b >= BOUNDARY - .5]
    report = dict(base_sha256=BASE_SHA, sha256=sha, thresholds_unchanged=True,
                  changed='tensors 0-13 bitwise frozen; residual system/helper head 14[256], 15[1] re-fitted (minimum L2 change)',
                  optimizer='Clarabel convex QP (minimum L2 change), hard logit constraints with 0.08 margin, |weights| <= 4',
                  counts={k: kinds.count(k) for k in sorted(set(kinds))},
                  stellar_holdout_max=hold_max, stellar_train_max=float(np.max(expit(after[[i for i, k in enumerate(kinds) if k == 'stellar_clean']]))),
                  stellar_overlay_min_96=float(np.min(expit(after[[i for i, k in enumerate(kinds) if k == 'stellar_overlay' and str(tags[i]).endswith('@96')]]))),
                  stellar_overlay_max_by_frame_min=float(min(max(expit(after[i]) for i in range(len(x)) if kinds[i] == 'stellar_overlay' and str(tags[i]).rsplit('@', 1)[0] == key)
                                                             for key in {str(tags[i]).rsplit('@', 1)[0] for i in range(len(x)) if kinds[i] == 'stellar_overlay'})),
                  stellar_reviewed_max=float(np.max(expit(after[[i for i, k in enumerate(kinds) if k == 'stellar_reviewed']]))),
                  stellar_helper_pill=[[str(tags[i]), float(expit(before[i])), float(expit(after[i]))] for i in range(len(x)) if kinds[i] == 'stellar_helper_pill'],
                  holdout=[[str(tags[i]), float(expit(before[i])), float(expit(after[i]))] for i in hold],
                  crossings=crossings, delta_l2=float(np.linalg.norm(d)),
                  minimum_fp16_constraint_margin=float(min(np.min(after - lower), np.min(upper - after))),
                  model_zip_sha256=hashlib.sha256(a.model_zip.read_bytes()).hexdigest(),
                  trainer_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
                  versions={n: version(n) for n in ('numpy', 'Pillow', 'scipy', 'jax', 'jaxlib', 'clarabel')},
                  limitations='One hero (plus four Lucius cards); hold-out = another 15.12 run and three 13.12 sessions of the same player '
                              '(correlated). Unknown-label frames only keep '
                              'their side of 0.55. Device acceptance still required.',
                  rows=rows)
    a.report.write_text(json.dumps(report, ensure_ascii=False, indent=1) + '\n')
    a.output.write_bytes(raw)
    print(json.dumps({k: v for k, v in report.items() if k not in ('rows', 'crossings')}, ensure_ascii=False), flush=True)
    print('crossings (all reviewed «Стеллар»/«Люциус»):', len(crossings))


if __name__ == '__main__':
    main()
