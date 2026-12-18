# Обучение двух голов модели «какое здание»: картинка (40x40) и надпись (24x96). JAX на CPU, без BatchNorm,
# веса float16 в формате CnnOps (LABLDG01). Проверка — обход 46704620, которого сеть не видела.
import json, sys, time
from pathlib import Path
import numpy as np
import jax, jax.numpy as jnp, optax
sys.path.insert(0, str(Path(__file__).resolve().parent)); sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from common import WORK
from instances import TYPES
from cnn_ops import pack_fp16_model, round_fp16
NT = len(TYPES)
CH = [24, 40, 64, 96]; EMB = 96

def init(key, inc=3):
    ks = jax.random.split(key, 6); p = []
    c0 = inc
    for i, c in enumerate(CH):
        p += [jax.random.normal(ks[i], (3, 3, c0, c)) * np.sqrt(2 / (9 * c0)), jnp.zeros(c)]; c0 = c
    p += [jax.random.normal(ks[4], (288, EMB)) * np.sqrt(2 / 288), jnp.zeros(EMB)]
    p += [jax.random.normal(ks[5], (EMB, NT)) * np.sqrt(1 / EMB), jnp.zeros(NT)]
    return p

def conv(x, w, b, s):
    y = jax.lax.conv_general_dilated(x, w, (s, s), ((1, 1), (1, 1)), dimension_numbers=('NHWC', 'HWIO', 'NHWC'))
    return jax.nn.relu(y + b)

def features(p, x, plate):
    h = conv(x, p[0], p[1], 2); h = conv(h, p[2], p[3], 2); h = conv(h, p[4], p[5], 2); h = conv(h, p[6], p[7], 1)
    avg = h.mean((1, 2)); mx = h.max((1, 2))
    cen = h[:, 1:2, :, :].mean((1, 2)) if plate else h[:, 1:4, 1:4, :].mean((1, 2))
    return jnp.concatenate([avg, mx, cen], -1)

def logits(p, x, plate, drop_key=None):
    f = features(p, x, plate)
    if drop_key is not None: f = f * jax.random.bernoulli(drop_key, 0.8, f.shape) / 0.8
    d = jax.nn.relu(f @ p[8] + p[9])
    return d @ p[10] + p[11]

def train(X, y, wts, plate, epochs, Xt, yt, seed=0, lr=2e-3):
    key = jax.random.PRNGKey(seed); p = init(key)
    steps = epochs * (len(X) // 128 + 1)
    opt = optax.adamw(optax.cosine_onecycle_schedule(steps, lr), weight_decay=2e-4); st = opt.init(p)
    def loss(p, xb, yb, wb, k):
        lg = logits(p, xb, plate, k)
        ls = optax.softmax_cross_entropy_with_integer_labels(lg, yb)
        return (ls * wb).sum() / wb.sum()
    @jax.jit
    def step(p, st, xb, yb, wb, k):
        l, g = jax.value_and_grad(loss)(p, xb, yb, wb, k)
        u, st = opt.update(g, st, p); return optax.apply_updates(p, u), st, l
    pred = jax.jit(lambda p, x: jax.nn.softmax(logits(p, x, plate)))
    rng = np.random.default_rng(seed); t0 = time.time()
    for ep in range(epochs):
        idx = rng.permutation(len(X)); tl = []
        for i in range(0, len(X) - 127, 128):
            b = idx[i:i + 128]; key, k = jax.random.split(key)
            xb = X[b].astype(np.float32)
            p, st, l = step(p, st, xb, y[b], wts[b], k); tl.append(float(l))
        if ep % 5 == 4 or ep == epochs - 1:
            acc = (np.asarray(pred(p, Xt.astype(np.float32))).argmax(1) == yt).mean()
            print(f'  ep{ep+1} loss {np.mean(tl):.3f} test acc {acc:.3f} ({time.time()-t0:.0f}s)', flush=True)
    return p, pred

def main():
    d = np.load(WORK / 'ds.npz')
    tr = d['img_run'] != 2; te = ~tr
    Xi = np.concatenate([d['img_X'][tr], d['spr_X']]); yi = np.concatenate([d['img_y'][tr], d['spr_y']])
    wi = np.concatenate([np.ones(tr.sum()), np.full(len(d['spr_y']), 0.4)]).astype(np.float32)
    print('картинка: обучение', len(Xi), 'проверка', te.sum())
    pi, predi = train(Xi, yi, wi, False, int(sys.argv[1]) if len(sys.argv) > 1 else 40, d['img_X'][te], d['img_y'][te])
    trp = d['plate_run'] != 2; tep = ~trp
    Xp = np.concatenate([d['plate_X'][trp], d['syn_X']]); yp = np.concatenate([d['plate_y'][trp], d['syn_y']])
    wp = np.concatenate([np.ones(trp.sum()), np.full(len(d['syn_y']), 0.5)]).astype(np.float32)
    print('надпись: обучение', len(Xp), 'проверка', tep.sum())
    pp, predp = train(Xp, yp, wp, True, int(sys.argv[2]) if len(sys.argv) > 2 else 30, d['plate_X'][tep], d['plate_y'][tep], seed=1)
    tensors = [np.asarray(t, np.float32) for t in pi] + [np.asarray(t, np.float32) for t in pp]
    raw, sha = pack_fp16_model(b'LABLDG01', tensors)
    (WORK / 'building_id_cnn.bin').write_bytes(raw)
    print('экспорт', len(raw), 'байт sha256', sha)

if __name__ == '__main__': main()
