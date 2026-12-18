#!/usr/bin/env python3
"""Offline SR scene correction. Freeze every tensor except explicitly selected scene output columns (default: STARS).

Requires JAX/Optax and the original trainer dataset dependencies. External verified
frames are supplied through a JSON manifest (train/holdout, image, scene, group).
Never infer labels from filenames. Validation gates export; these frames must not
be described as an untouched final test after rejecting a candidate on them.
"""
import argparse
import hashlib
import io
import zipfile
import json
from pathlib import Path
import numpy as np
from PIL import Image, ImageEnhance
import jax
import jax.numpy as jnp
import optax
from scene_acceptance import acceptance_regressions, has_regression
from cnn_ops import unpack_fp16_model, pack_fp16_model, conv2d_nhwc
from train_scene_ui_cnn import build_datasets, prepare_input, SCENE_NAMES


def features(x, t):
    h = x
    for i, (ic, oc, stride) in enumerate([(5,24,2),(24,36,2),(36,48,2),(48,64,1)]):
        h = conv2d_nhwc(h, t[i*2].reshape(3,3,ic,oc), t[i*2+1], stride,stride,1,1,True)
    p = np.concatenate([h.mean((0,1)), h[:4].mean((0,1)), h[4:12].mean((0,1)), h[12:].mean((0,1))])
    return np.maximum(p @ t[8].reshape(256,80) + t[9], 0)


def probabilities(f, t):
    a = f @ t[10].reshape(80,19)[:,:13] + t[11][:13]
    p = np.exp(a-a.max(axis=1,keepdims=True))
    return p / p.sum(axis=1,keepdims=True)


def z_bytes(archive, member):
    with zipfile.ZipFile(archive) as z:
        return z.read(member)


def main():
    ap=argparse.ArgumentParser()
    for name in ['base','model-zip','work-dir','manifest','output','report']:
        ap.add_argument('--'+name, required=True, type=Path)
    ap.add_argument('--columns', default='6', help='Comma-separated trainable scene column indices; safety columns forbidden')
    a=ap.parse_args()
    columns = [int(i) for i in a.columns.split(',')]
    assert columns and len(set(columns)) == len(columns) and all(0 <= i < 13 for i in columns)
    t=unpack_fp16_model(a.base.read_bytes(),b'LASCEN01')
    replay, hold = build_datasets(Path(__file__).resolve().parents[2], a.model_zip, a.work_dir)
    manifest=json.loads(a.manifest.read_text())
    tg={r['group'] for r in manifest if r['split']=='train'}
    assert not tg.intersection(r['group'] for r in manifest if r['split']=='holdout')
    rf=np.stack([features(r[0],t) for r in replay]); ry=np.array([r[1] for r in replay])
    hf=[features(r[0],t) for r in hold]; hy=[r[1] for r in hold]; tags=[r[6] for r in hold]
    nf=[]; ny=[]; groups=[]
    for r in manifest:
        if 'archive' in r:
            archive = Path(r['archive'])
            if not archive.is_file():
                archive = a.work_dir / archive.name
            with zipfile.ZipFile(archive) as z:
                img = Image.open(io.BytesIO(z.read(r['member']))).convert('RGB')
            if 'sha256' in r:
                assert hashlib.sha256(z_bytes(archive, r['member'])).hexdigest() == r['sha256']
        else:
            img = Image.open(r['image']).convert('RGB')
        y=SCENE_NAMES.index(r['scene'])
        f=features(prepare_input(np.asarray(img)),t)
        if r['split']=='train':
            for brightness in [.90,.95,1.,1.05,1.1]:
                nf.append(features(prepare_input(np.asarray(ImageEnhance.Brightness(img).enhance(brightness))),t));ny.append(y)
            groups.append(r['group'])
        else:
            hf.append(f);hy.append(y);tags.append(r['group']+':'+Path(r.get('image',r.get('member'))).name)
    hf=np.stack(hf);hy=np.array(hy);nf=np.stack(nf)
    w0=t[10].reshape(80,19)[:,:13].copy();b0=t[11][:13].copy()
    teacher=jax.nn.softmax(jnp.array(rf@w0+b0));xf=jnp.array(rf);yf=jnp.array(ry);xn=jnp.array(nf);yn=jnp.array(ny)
    opt=optax.adam(.002);params=(jnp.zeros_like(jnp.array(w0)),jnp.zeros_like(jnp.array(b0)));state=opt.init(params)
    def loss(p):
        dw,db=p
        # Frozen safety columns and all unselected scene logits stay identical.
        mask=jnp.sum(jax.nn.one_hot(jnp.array(columns),13),axis=0)
        w=w0+dw*mask; b=b0+db*mask
        z=xf@w+b
        # Distillation is primary replay objective; verified labels provide light supervision.
        replay_loss=optax.softmax_cross_entropy(z,teacher).mean()
        label_loss=optax.softmax_cross_entropy_with_integer_labels(z,yf).mean()
        new_loss=optax.softmax_cross_entropy_with_integer_labels(xn@w+b,yn).mean()
        reg=jnp.mean((w-w0)**2)+jnp.mean((b-b0)**2)
        return 4*replay_loss+.2*label_loss+8*new_loss+.2*reg
    @jax.jit
    def step(p,s):
        value,g=jax.value_and_grad(loss)(p);u,s=opt.update(g,s,p)
        return optax.apply_updates(p,u),s,value
    for i in range(800):
        params,state,value=step(params,state)
    out=[v.copy() for v in t]
    out[10].reshape(80,19)[:,columns] += np.asarray(params[0])[:,columns];out[11][columns] += np.asarray(params[1])[columns]
    raw,sha=pack_fp16_model(b'LASCEN01',out);q=unpack_fp16_model(raw,b'LASCEN01')
    for i in list(range(10))+[12,13]:assert np.array_equal(q[i],t[i])
    assert np.array_equal(q[10].reshape(80,19)[:,13:],t[10].reshape(80,19)[:,13:])
    assert np.array_equal(q[11][13:],t[11][13:])
    frozen_cols = [i for i in range(19) if i not in columns]
    assert np.array_equal(q[10].reshape(80,19)[:,frozen_cols],t[10].reshape(80,19)[:,frozen_cols])
    assert np.array_equal(q[11][frozen_cols],t[11][frozen_cols])
    bp=probabilities(hf,t);cp=probabilities(hf,q)
    rows=[dict(tag=tag,expected=SCENE_NAMES[y],baseline=SCENE_NAMES[int(b.argmax())],candidate=SCENE_NAMES[int(c.argmax())],baseline_p=float(b[y]),candidate_p=float(c[y])) for tag,y,b,c in zip(tags,hy,bp,cp)]
    regressions=[r for r in rows if r['baseline']==r['expected'] and r['candidate']!=r['expected']]
    rp=probabilities(rf,q);oldrp=probabilities(rf,t)
    report=dict(base_sha256=hashlib.sha256(a.base.read_bytes()).hexdigest(),sha256=sha,steps=800,lr=.002,seed='deterministic full batch, no stochastic ops',replay_count=len(replay),original_holdout_count=len(hold),train_groups=sorted(set(groups)),new_train_images=sum(r['split']=='train' for r in manifest),augmentation='brightness 0.90/0.95/1/1.05/1.10; training only',trainable_columns=columns,frozen='all tensors and unselected output columns bitwise unchanged',holdout=rows,regressions=regressions,replay_baseline_correct=int((oldrp.argmax(1)==ry).sum()),replay_candidate_correct=int((rp.argmax(1)==ry).sum()),loss=float(value),manifest=manifest)
    # Correct argmax/count alone misses regressions like Arthur AWAKEN in 34/35.
    report['runtime_acceptance'] = {
        'replay': acceptance_regressions(oldrp, rp, ry),
        'evaluation': acceptance_regressions(bp, cp, hy),
    }
    a.report.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    assert not any(has_regression(v) for v in report['runtime_acceptance'].values()), 'Runtime threshold regression; candidate not exported'
    assert not regressions, 'Holdout regression; candidate not exported'
    assert ((cp[np.arange(len(hy)),hy] >= .75) | (bp[np.arange(len(hy)),hy] < .75)).all(), 'Lost accepted scene'
    assert report['replay_candidate_correct'] >= report['replay_baseline_correct'], 'Replay regression'
    assert all(r['candidate']==r['expected'] and r['candidate_p']>=.75 for r in rows[len(hold):]), 'Independent SR check failed'
    # Recovery examples must pass after fp16 export too (not an independent quality estimate).
    assert (probabilities(nf,q)[np.arange(len(ny)),np.array(ny)]>=.75).all(), 'Training recovery failed'
    a.output.write_bytes(raw)
    print(json.dumps({k:report[k] for k in ['sha256','replay_count','original_holdout_count','replay_baseline_correct','replay_candidate_correct','loss']}),flush=True)
    for r in rows:print(r,flush=True)

if __name__=='__main__':main()
