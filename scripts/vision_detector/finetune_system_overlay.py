#!/usr/bin/env python3
"""Constrained residual system/helper head on frozen spatial CNN features.

Original replay/evaluation are reused regression guards. New Lucius sessions are
correlated, not blind device acceptance. All guards take part in candidate gating.
All original tensors stay bitwise intact; only the new additive system/helper
head is trained. Scene logits, other safety flags and danger boxes do not change.
Writes a research candidate, NOT an app asset/APK. No network/downloads.
"""
import argparse
import hashlib
import json
from importlib.metadata import version
from pathlib import Path
import numpy as np
from PIL import Image, ImageEnhance
from scipy.optimize import minimize, LinearConstraint, Bounds
from scipy.special import expit, logit
import jax
import jax.numpy as jnp
from cnn_ops import unpack_fp16_model, pack_fp16_model
from train_scene_ui_cnn import build_datasets, synthesize_overlays
from train_scene_multiscale import prepare_input as multiscale_input, SHAPES

ROOT = Path(__file__).resolve().parents[2]
COLUMN = 13
BASE_SHA = '289f22745c85999839a4129bbfb0a2d3da569618a93ccbd422cad77bc8a7b5fb'


def frozen_except_system(base, candidate):
    assert len(base)==14 and len(candidate)==16
    for before,after in zip(base,candidate[:14]):
        np.testing.assert_array_equal(before,after)
    assert candidate[14].shape==(256,) and candidate[15].shape==(1,)
    assert max(np.max(abs(candidate[14])),np.max(abs(candidate[15])))<=4.


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    for key in ('base', 'model-zip', 'media', 'work-dir', 'output', 'report'):
        ap.add_argument('--'+key, type=Path, required=True)
    a = ap.parse_args()
    base_raw = a.base.read_bytes()
    assert hashlib.sha256(base_raw).hexdigest() == BASE_SHA, 'Wrong published53 baseline'
    base = unpack_fp16_model(base_raw, b'LASCEN01')
    a.work_dir.mkdir(parents=True, exist_ok=True)
    params = [jnp.array(v.reshape(shape)) for v,shape in zip(base,SHAPES)]
    @jax.jit
    def embedding(x):
        h = x[None]
        for i,s in enumerate((2,2,2,1)):
            h = jax.nn.relu(jax.lax.conv_general_dilated(h,params[2*i],(s,s),((1,1),(1,1)),dimension_numbers=('NHWC','HWIO','NHWC'))+params[2*i+1])
        gh = h.shape[1]
        p = jnp.concatenate([h.mean((1,2)),h[:,:gh//4].mean((1,2)),h[:,gh//4:3*gh//4].mean((1,2)),h[:,3*gh//4:].mean((1,2))],axis=-1)
        return jnp.concatenate([p[0],jax.nn.relu(p@params[8]+params[9])[0]])
    fs=[]; labels=[]; tags=[]; types=[]
    def add(x, label, tag, kind):
        fs.append(np.asarray(embedding(x)));labels.append(label);tags.append(tag);types.append(kind)
    replay, evaluation = build_datasets(ROOT, a.model_zip, a.media)
    assert (len(replay),len(evaluation)) == (931,23), 'Incomplete historical media'
    for i,r in enumerate(replay+evaluation):
        add(r[0],r[2][0],r[6],'historical')
        if i%100==0:print('historical features',i,flush=True)
    # Additional previously used route fixtures: retain every baseline veto
    # and do not add vetoes to frames that previously passed. Labels unknown.
    for folder in ('emulator42','emulator43','emulator44','emulator45','emulator46','emulator47','emulator48','emulator49','hero_tabs_35','hero_skills','live52_tabs','locked_boundary','model_input','scene_multiscale'):
        for path in sorted((ROOT/'scripts/fixtures'/folder).iterdir()):
            if path.suffix.lower() not in ('.png','.jpg'):continue
            image=Image.open(path).convert('RGB')
            for width in (96,144,192):
                add(multiscale_input(np.asarray(image),width),-1,f'{folder}/{path.name}@{width}','guard')
        print('guard features',folder,len(fs),flush=True)
    manifest=json.loads((ROOT/'scripts/fixtures/live53_overlay/manifest.json').read_text())
    for row in manifest['samples']:
        path=ROOT/row['image'];assert hashlib.sha256(path.read_bytes()).hexdigest()==row['sha256']
        image=Image.open(path).convert('RGB')
        training=row['split']=='recovery_train'
        for brightness in ((.90, .95, 1., 1.05, 1.10) if training else (1.,)):
            clean=np.asarray(ImageEnhance.Brightness(image).enhance(brightness))
            for variant in ('clean','helper_pill','system_volume'):
                rgb=clean if variant=='clean' else synthesize_overlays(clean,np.random.default_rng(53),variant)
                for width in (96,144,192):
                    add(multiscale_input(rgb,width),int(variant!='clean'),f'{path.name}:{brightness}:{variant}@{width}',('recovery' if training else 'validation')+('_clean' if variant=='clean' else '_overlay'))
    f=np.stack(fs); labels=np.array(labels);tags=np.array(tags);types=np.array(types)
    tags=tags.tolist();types=types.tolist()
    # An additive learned logit head sees the 256 spatial CNN features BEFORE
    # the legacy 80-unit bottleneck. This avoids large cancelling coefficients
    # forced by trying to separate overlays in the compressed embedding alone.
    # The entire published model stays bitwise frozen; only this residual learns.
    x=np.column_stack([f[:,:256],np.ones(len(f))]).astype(np.float64)
    before=f[:,256:].astype(np.float64)@base[10].reshape(80,19)[:,COLUMN]+float(base[11][COLUMN])
    boundary=logit(.55)
    lower=np.full(len(x),-np.inf);upper=np.full(len(x),np.inf)
    for i,(label,kind) in enumerate(zip(labels,types)):
        if kind.endswith('_clean'):
            upper[i]=logit(.15)
        elif kind.endswith('_overlay'):
            lower[i]=logit(.85)
        elif label==1:
            # Retain every labelled real/synthetic overlay, including old misses.
            lower[i]=max(logit(.60),before[i]-.03)
        elif before[i]>=boundary:
            # Unknown guard flags remain vetoes; no hidden recovery by name/scene.
            lower[i]=max(boundary+.06,before[i]-.03)
        else:
            upper[i]=min(boundary-.06,before[i]+.30)
    # Strict bounded correction; no threshold changes and no per-hero routing.
    constraints=LinearConstraint(x,lower-before+.08,upper-before-.08)
    objective=lambda d:(.5*d@d,d)
    fit=minimize(objective,np.zeros(257),jac=True,constraints=[constraints],bounds=Bounds(-4.,4.),method='SLSQP',options={'maxiter':2000,'ftol':1e-10})
    print('optimizer',fit.success,fit.message,'max_abs_residual',float(np.max(abs(fit.x))),flush=True)
    assert fit.success, 'No feasible bounded residual repair; do not export'
    candidate=[t.copy() for t in base]+[fit.x[:256].astype(np.float32),np.array([fit.x[256]],np.float32)]
    raw,sha=pack_fp16_model(b'LASCEN01',candidate);q=unpack_fp16_model(raw,b'LASCEN01')
    frozen_except_system(base,q)
    after=before+x@np.r_[q[14],q[15]]
    assert np.all(after>=lower-1e-5) and np.all(after<=upper+1e-5), 'FP16 margin regression; do not export'
    rows=[dict(tag=tag,kind=kind,label=int(label),before=float(expit(b)),after=float(expit(c)))for tag,kind,label,b,c in zip(tags,types,labels,before,after)]
    report=dict(base_sha256=BASE_SHA,sha256=sha,changed='all original 14 tensors bitwise frozen; new tensors14[256],15[1] residual system/helper logit head',thresholds_unchanged=True,
        optimizer='SLSQP minimum L2 residual weights, each abs<=4; hard logit constraints; no runtime exceptions',
        fixture_sources=manifest['samples'], model_zip_sha256=hashlib.sha256(a.model_zip.read_bytes()).hexdigest(),
        trainer_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
        versions={name:version(name)for name in ('numpy','Pillow','scipy','jax','jaxlib')},
        counts={kind:types.count(kind) for kind in sorted(set(types))},
        limitations='All old evaluation reused as guards. Two new sessions same hero/device, correlated validation; synthetic overlays/brightness/scales not independent device evidence. Full device acceptance still required.',
        max_abs_residual_weight=float(np.max(abs(np.r_[q[14],q[15]]))),
        minimum_fp16_constraint_margin=float(min(np.min(after-lower),np.min(upper-after))),rows=rows)
    a.report.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n');a.output.write_bytes(raw)
    print(json.dumps({k:v for k,v in report.items()if k!='rows'},ensure_ascii=False),flush=True)


if __name__=='__main__':main()
