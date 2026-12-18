#!/usr/bin/env python3
"""All-layer, shared-weight multiscale SceneUiCnn fine-tuning from shipped weights.

No layer is frozen. Uses real-resolution inputs, dynamic pooling/box targets,
supervised scene/flag/box losses, teacher retention and mild content dropout.
Candidate/checkpoints are research output ONLY. Never writes app assets or APKs.
Previously disclosed test split is evaluated after validation-only checkpoint
selection as a regression guard, NOT as new blind accuracy evidence.
"""
import argparse
import hashlib
import json
import time
from pathlib import Path
import numpy as np
import jax
import jax.numpy as jnp
import optax
from cnn_ops import unpack_fp16_model, pack_fp16_model, resize_crop_rgb
from scene_acceptance import acceptance_regressions, has_regression

WIDTHS = (96, 144, 192)
SHAPES = ((3,3,5,24),(24,),(3,3,24,36),(36,),(3,3,36,48),(48,),
          (3,3,48,64),(64,),(256,80),(80,),(80,19),(19,),(1,1,64,70),(70,))


def model_shapes(tensors):
    """Never silently drop a published residual safety head when retraining."""
    if len(tensors) not in (14,16):
        raise ValueError('Expected legacy14 or spatial-residual16 scene model')
    return SHAPES + (((256,),(1,)) if len(tensors)==16 else ())


def prepare_input(rgb, width):
    assert width in WIDTHS
    height = width * 4 // 3
    pixels = resize_crop_rgb(rgb, height, width)
    yy, xx = np.meshgrid((np.arange(height, dtype=np.float32)+.5)/height,
                         (np.arange(width, dtype=np.float32)+.5)/width, indexing='ij')
    return np.concatenate([pixels, yy[...,None], xx[...,None]], axis=-1)


def box_targets(row, width, box_names):
    gh, gw = width // 6, width // 8
    target = np.zeros((gh,gw,14,5), np.float32)
    classes = row['supervised_boxes']
    mask = np.ones(14, np.float32) if classes is None else np.array([n in classes for n in box_names],np.float32)
    for name, coordinates in row['boxes']:
        ci = box_names.index(name); mask[ci] = 1
        x0,y0,x1,y1 = np.clip(coordinates,0,1)
        cx,cy = (x0+x1)/2,(y0+y1)/2
        gx,gy = min(gw-1,int(cx*gw)),min(gh-1,int(cy*gh))
        target[gy,gx,ci] = (1,np.clip(cx*gw-gx,.01,.99),np.clip(cy*gh-gy,.01,.99),max(.01,x1-x0),max(.01,y1-y0))
    return target, mask


def forward(params, x):
    h=x
    for i,stride in enumerate((2,2,2,1)):
        h=jax.lax.conv_general_dilated(h, params[2*i], (stride,stride), ((1,1),(1,1)),
                                      dimension_numbers=('NHWC','HWIO','NHWC')) + params[2*i+1]
        h=jax.nn.relu(h)
    gh=h.shape[1]
    pooled=jnp.concatenate([h.mean((1,2)),h[:,:gh//4].mean((1,2)),
                            h[:,gh//4:3*gh//4].mean((1,2)),h[:,3*gh//4:].mean((1,2))],axis=-1)
    hidden=jax.nn.relu(pooled@params[8]+params[9])
    output=hidden@params[10]+params[11]
    if len(params)==16:
        output=output.at[:,13].add(pooled@params[14]+params[15][0])
    boxes=jax.lax.conv_general_dilated(h, params[12], (1,1), 'VALID',
                                     dimension_numbers=('NHWC','HWIO','NHWC'))+params[13]
    return output, boxes.reshape((*h.shape[:3],14,5))


predict = jax.jit(forward)


def softmax(x):
    q=np.exp(x-x.max(-1,keepdims=True));return q/q.sum(-1,keepdims=True)


def prepare_cache(data_dir, document):
    """Memmapped float32 avoids holding all scales in RAM or resizing from96."""
    records=document['records']; cache=data_dir/'tensors';cache.mkdir(exist_ok=True)
    identity=hashlib.sha256(json.dumps(records,sort_keys=True).encode()).hexdigest()
    marker=cache/'identity.txt'
    if marker.exists():
        assert marker.read_text()==identity, 'Dataset changed: use a different cache directory'
    else:
        for width in WIDTHS:
            path=cache/f'input{width}.npy'
            array=np.lib.format.open_memmap(path,mode='w+',dtype=np.float32,
                                           shape=(len(records),width*4//3,width,5))
            for i,row in enumerate(records):
                array[i]=prepare_input(np.load(data_dir/row['rgb']),width)
            array.flush();del array
        marker.write_text(identity)
    return {w:np.load(cache/f'input{w}.npy',mmap_mode='r') for w in WIDTHS},identity


def evaluate(params, base, xs, indices, rows, scene_names, width, batch=8):
    output=[];old=[];box_values=[];old_box_values=[]
    for start in range(0,len(indices),batch):
        ids=indices[start:start+batch];x=np.asarray(xs[width][ids])
        a,b=predict(params,x);oa,ob=predict(base,x)
        output.extend(np.asarray(a));old.extend(np.asarray(oa));box_values.extend(np.asarray(b));old_box_values.extend(np.asarray(ob))
    output=np.asarray(output);old=np.asarray(old)
    labels=np.asarray([scene_names.index(rows[i]['scene']) for i in indices]);before=softmax(old[:,:13]);after=softmax(output[:,:13])
    details=[dict(tag=rows[i]['tag'],group=rows[i]['group'],expected=rows[i]['scene'],
                  baseline=scene_names[int(before[j].argmax())],candidate=scene_names[int(after[j].argmax())],
                  baseline_p=float(before[j,labels[j]]),candidate_p=float(after[j,labels[j]]),
                  candidate_max=float(after[j].max())) for j,i in enumerate(indices)]
    # Safety checks compare both supervised positives and previous model vetoes.
    bf=1/(1+np.exp(-old[:,13:]));af=1/(1+np.exp(-output[:,13:]))
    positive=[];lost_veto=[]
    for j,i in enumerate(indices):
        for f,name in enumerate(('overlay_system_or_helper','overlay_error_modal','overlay_top_banner')):
            if rows[i]['flags'].get(name,0)>=.5 and af[j,f]<.55:positive.append(dict(tag=rows[i]['tag'],flag=name,p=float(af[j,f])))
            if bf[j,f]>=.55 and af[j,f]<.55:lost_veto.append(dict(tag=rows[i]['tag'],flag=name,before=float(bf[j,f]),after=float(af[j,f])))
    box_drifts=[]
    for j,i in enumerate(indices):
        a=np.asarray(box_values[j]);b=np.asarray(old_box_values[j])
        old_positive=1/(1+np.exp(-b[...,0]))>=.30
        new_positive=1/(1+np.exp(-a[...,0]))>=.30
        for ci in (11,12,13):
            lost=int(np.sum(old_positive[...,ci]&~new_positive[...,ci]))
            if lost:box_drifts.append(dict(tag=rows[i]['tag'],danger_class=ci,lost_cells=lost))
    thresholds=acceptance_regressions(before,after,labels,thresholds=(.55,.75,.90))
    return dict(width=width,count=len(indices),scene_correct=int((after.argmax(1)==labels).sum()),
                accepted75=int(((after.argmax(1)==labels)&(after.max(1)>=.75)).sum()),
                threshold_regressions=thresholds,safety_positive_misses=positive,lost_old_safety_vetoes=lost_veto,
                danger_objectness_changes=box_drifts,rows=details)



def passes_gates(results, require_all_accepted=False):
    """Fail closed on scene, safety or danger changes; test counts alone are insufficient."""
    for row in results:
        if (has_regression(row['threshold_regressions']) or row['safety_positive_misses']
                or row['lost_old_safety_vetoes'] or row['danger_objectness_changes']):
            return False
        if require_all_accepted and row['accepted75'] != row['count']:
            return False
    return bool(results)


def retention_loss(out, grid, teacher_a, teacher_b, enclosure_margin=0.):
    """Asymmetric safety retention: BCE alone can erase sparse positive vetoes.

    Preserve positive logits with margin, including dense danger cells. Distil
    coordinates on those cells, not just objectness. This is a training loss;
    unchanged held-out rejection gates still decide whether export is usable.
    """
    tf = teacher_a[:, 13:16]
    positive_flags = (jax.nn.sigmoid(tf) >= .55)
    flag_hinge = (jax.nn.relu(tf + .20 - out[:, 13:16]) * positive_flags).sum() / jnp.maximum(positive_flags.sum(), 1)
    tb = teacher_b[..., 11:14, :]
    gb = grid[..., 11:14, :]
    positive_boxes = (jax.nn.sigmoid(tb[..., 0]) >= .25)
    danger_hinge = (jax.nn.relu(tb[..., 0] + .25 - gb[..., 0]) * positive_boxes).sum() / jnp.maximum(positive_boxes.sum(), 1)
    coordinates = (jnp.abs(jax.nn.sigmoid(tb[..., 1:]) - jax.nn.sigmoid(gb[..., 1:])) * positive_boxes[..., None]).sum() / jnp.maximum(positive_boxes.sum() * 4, 1)
    if enclosure_margin > 0:
        # Offsets are cell-relative, sizes image-relative. Cell origins cancel
        # when comparing the same cells, but offset scaling MUST use this grid.
        scale=jnp.asarray([grid.shape[2],grid.shape[1]],jnp.float32)
        old=jax.nn.sigmoid(tb[...,1:]);new=jax.nn.sigmoid(gb[...,1:])
        old_center,old_half=old[...,:2]/scale,old[...,2:]/2
        new_center,new_half=new[...,:2]/scale,new[...,2:]/2
        shrinking=(jax.nn.relu(new_center-new_half-(old_center-old_half-enclosure_margin))
                   +jax.nn.relu(old_center+old_half+enclosure_margin-(new_center+new_half)))
        coordinates += 8.*(shrinking*positive_boxes[...,None]).sum()/jnp.maximum(positive_boxes.sum()*4,1)
    return flag_hinge, danger_hinge, coordinates


def augment_notification(x, rng):
    """Synthetic training-only notification, randomized geometry/palette.

    Drawn over a training tensor; no validation pixels or modal cut-outs.
    Covers the placement/colour variation omitted by the old fixed template.
    The caller sets UNKNOWN/error labels and masks unsupervised boxes/subflags.
    """
    h,w=x.shape[:2]
    x[...,:3] *= rng.uniform(.35,.6)
    x0,x1=int(rng.uniform(.025,.075)*w),int(rng.uniform(.925,.975)*w)
    y0=int(rng.uniform(.24,.38)*h);y1=min(h-1,y0+int(rng.uniform(.30,.40)*h))
    border=np.array([.19,.27,.36],np.float32)*rng.uniform(.85,1.15)
    body=np.array([.76,.81,.85],np.float32)*rng.uniform(.85,1.1)
    x[y0:y1,x0:x1,:3]=border
    pad=max(1,w//100);header=max(3,int(.055*h))
    x[y0+header:y1-pad,x0+pad:x1-pad,:3]=np.clip(body,0,1)
    by1=y1-max(2,int(.04*h));by0=by1-max(3,int(.065*h))
    bx0,bx1=int(.30*w),int(.70*w)
    x[by0:by1,bx0:bx1,:3]=np.array([.96,.65,.17])*rng.uniform(.85,1.)
    # Short dark pseudo-text strokes vary independently of the background.
    ty=y0+header+max(2,int(.035*h));th=max(1,h//160)
    for start,end in ((.09,.30),(.33,.51),(.54,.68)):
        x[ty:ty+th,int(start*w):int(end*w),:3]=(.17,.20,.23)
    return x


def augment_helper_pill(x, rng):
    """Training-only variable-size purple overlay, including light text strokes."""
    h,w=x.shape[:2]
    x0,x1=int(rng.uniform(.14,.23)*w),int(rng.uniform(.72,.87)*w)
    y0=int(rng.uniform(.012,.043)*h);y1=y0+max(2,int(rng.uniform(.022,.050)*h))
    x[y0:y1,x0:x1,:3]=np.clip(np.array([.43,.24,.74])*rng.uniform(.85,1.15),0,1)
    if rng.random()<.85:
        ty=(y0+y1)//2;th=max(1,(y1-y0)//5)
        for bx in range(x0+2,x1-2,3):
            x[ty:ty+th,bx:bx+1,:3]=rng.uniform(.75,1.)
    return x


def checkpoint_key(results):
    # Hard gates take precedence over scene gains; never select by accuracy alone.
    failures = sum(sum(len(v) for v in t.values()) for r in results for t in r['threshold_regressions'].values())
    failures += sum(len(r['safety_positive_misses']) + len(r['lost_old_safety_vetoes']) + len(r['danger_objectness_changes']) for r in results)
    return (int(passes_gates(results)), -failures, sum(r['accepted75'] for r in results))


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--data',type=Path,required=True)
    parser.add_argument('--base',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--epochs',type=int,default=30)
    parser.add_argument('--batch',type=int,default=12)
    parser.add_argument('--learning-rate',type=float,default=0.00012)
    parser.add_argument('--feature-update-scale',type=float,default=1.,help='Nonzero relative update for shared conv/hidden tensors')
    parser.add_argument('--synthetic-error-rate',type=float,default=0.,help='Training-only random notification frequency')
    parser.add_argument('--synthetic-helper-rate',type=float,default=0.,help='Training-only variable helper-pill frequency')
    parser.add_argument('--danger-enclosure-margin',type=float,default=0.,help='Training-only conservative danger enclosure target, normalized units')
    a=parser.parse_args();a.output.mkdir(parents=True,exist_ok=True)
    assert a.epochs>=1 and a.batch>=1 and 0<a.feature_update_scale<=1 and 0<=a.synthetic_error_rate<=1 and 0<=a.synthetic_helper_rate<=1 and 0<=a.danger_enclosure_margin<=.02
    document=json.loads((a.data/'dataset.json').read_text());rows=document['records'];names=document['scene_names']
    train=np.array([i for i,r in enumerate(rows)if r['split']=='train']);validation=np.array([i for i,r in enumerate(rows)if r['split']=='validation']);test=np.array([i for i,r in enumerate(rows)if r['split']=='test'])
    assert len(train) and len(validation) and len(test)
    arrays,identity=prepare_cache(a.data,document)
    original=unpack_fp16_model(a.base.read_bytes(),b'LASCEN01')
    base=tuple(jnp.asarray(t.reshape(shape))for t,shape in zip(original,model_shapes(original)));params=base
    steps_epoch=int(np.ceil(len(train)/a.batch))*3;steps=steps_epoch*a.epochs
    schedule=optax.cosine_decay_schedule(a.learning_rate,steps,alpha=.1)
    optimizer=optax.chain(optax.clip_by_global_norm(2.),optax.adamw(schedule,weight_decay=1e-5));state=optimizer.init(params)

    @jax.jit
    def update(params,state,x,labels,flags,flag_mask,boxes,box_mask):
        teacher_a,teacher_b=forward(base,x)
        def loss_fn(p):
            out,grid=forward(p,x)
            scene=optax.softmax_cross_entropy_with_integer_labels(out[:,:13],labels).mean()
            flags_loss=(optax.sigmoid_binary_cross_entropy(out[:,13:],flags)*flag_mask).sum()/jnp.maximum(flag_mask.sum(),1)
            mask=box_mask[:,None,None,:];object_target=boxes[...,0]
            object_loss=(optax.sigmoid_binary_cross_entropy(grid[...,0],object_target)*jnp.where(object_target>.5,14.,1.)*mask).sum()/jnp.maximum(mask.sum()*grid.shape[1]*grid.shape[2],1)
            pos=(object_target>.5)[...,None]*mask[...,None]
            coord_loss=(jnp.abs(jax.nn.sigmoid(grid[...,1:])-boxes[...,1:])*pos).sum()/jnp.maximum(pos.sum(),1)
            # Old accepted correct scenes and calibrated safety/box functions are retention
            # objectives, not substitutes for held-out gates after full shared-feature updates.
            tp=jax.nn.softmax(teacher_a[:,:13]);correct=(tp.argmax(-1)==labels)&(tp.max(-1)>=.75)
            kl=optax.softmax_cross_entropy(out[:,:13],tp);retention=(kl*correct).sum()/jnp.maximum(correct.sum(),1)
            flag_distill=optax.sigmoid_binary_cross_entropy(out[:,13:],jax.nn.sigmoid(teacher_a[:,13:])).mean()
            box_distill=optax.sigmoid_binary_cross_entropy(grid[...,0],jax.nn.sigmoid(teacher_b[...,0])).mean()
            anchor=sum(jnp.mean((u-v)**2)for u,v in zip(p,base))
            flag_hinge,danger_hinge,danger_coords=retention_loss(out,grid,teacher_a,teacher_b,a.danger_enclosure_margin)
            total=scene+4.*flags_loss+.8*object_loss+1.5*coord_loss+2.*retention+2.*flag_distill+box_distill+8.*flag_hinge+8.*danger_hinge+12.*danger_coords+.02*anchor
            return total,jnp.array([scene,flags_loss,object_loss,coord_loss])
        (value,parts),grad=jax.value_and_grad(loss_fn,has_aux=True)(params)
        updates,new_state=optimizer.update(grad,state,params)
        # Scale actual Adam updates (scaling gradients alone cancels in Adam).
        updates=tuple(u*(a.feature_update_scale if i<10 else 1.)for i,u in enumerate(updates))
        return optax.apply_updates(params,updates),new_state,value,parts

    targets={w:[box_targets(r,w,document['box_names'])for r in rows]for w in WIDTHS}
    flag_values=[];flag_masks=[]
    for r in rows:
        values=np.zeros(6,np.float32);mask=np.zeros(6,np.float32);mask[:3]=1
        for name,v in r['flags'].items():j=document['flag_names'].index(name);values[j]=v;mask[j]=1
        flag_values.append(values);flag_masks.append(mask)
    flag_values=np.array(flag_values);flag_masks=np.array(flag_masks)
    labels=np.array([names.index(r['scene'])for r in rows],np.int32)
    counts=np.bincount(labels[train],minlength=13);prob=1/np.sqrt(counts[labels[train]])
    prob*=np.array([2. if not rows[i]['provenance'].startswith('historical ')else 1. for i in train]);prob/=prob.sum()
    rng=np.random.default_rng(20261206);history=[];best=None;started=time.monotonic()
    print('Training ALL'+str(len(params))+' tensors, shared weights at',WIDTHS,'counts',document['counts'],flush=True)
    for epoch in range(1,a.epochs+1):
        losses=[];start=time.monotonic()
        for width in WIDTHS:
            for _ in range(steps_epoch//3):
                ids=rng.choice(train,size=a.batch,replace=True,p=prob);x=np.array(arrays[width][ids],copy=True)
                gain=rng.uniform(.88,1.12,(a.batch,1,1,1));bias=rng.uniform(-.025,.025,(a.batch,1,1,1));x[...,:3]=np.clip(x[...,:3]*gain+bias,0,1)
                # On a minority of hero-tab samples, remove tiny dynamic text strips.
                # This does NOT create new independent evidence or guarantee generalization.
                for j,i in enumerate(ids):
                    if labels[i] in (6,7,8) and rng.random()<.25:
                        h=x.shape[1];w=x.shape[2]
                        for box in ((.36,.005,.65,.045),(.32,.51,.7,.55)):
                            x0,y0,x1,y1=box;patch=x[j,int(y0*h):int(y1*h),int(x0*w):int(x1*w),:3]
                            if patch.size:patch[:]=patch.mean((0,1))
                bt=np.stack([targets[width][i][0]for i in ids]);bm=np.stack([targets[width][i][1]for i in ids])
                batch_labels=labels[ids].copy();batch_flags=flag_values[ids].copy();batch_masks=flag_masks[ids].copy()
                for j,i in enumerate(ids):
                    # Only clean training backgrounds, never held-out frames.
                    if a.synthetic_error_rate and not batch_flags[j,:3].any() and rng.random()<a.synthetic_error_rate:
                        augment_notification(x[j],rng);batch_labels[j]=0
                        batch_flags[j]=0;batch_flags[j,1]=1;batch_masks[j]=0;batch_masks[j,:3]=1
                        bt[j]=0;bm[j]=0
                    elif a.synthetic_helper_rate and not batch_flags[j,:3].any() and rng.random()<a.synthetic_helper_rate:
                        augment_helper_pill(x[j],rng);batch_flags[j,0]=1;batch_masks[j,0]=1
                params,state,value,parts=update(params,state,x,batch_labels,batch_flags,batch_masks,bt,bm)
                losses.append(float(value))
        # Every checkpoint is FP16-quantized before selection/evaluation, matching export.
        raw,sha=pack_fp16_model(b'LASCEN01',[np.asarray(t)for t in params]); exported=unpack_fp16_model(raw,b'LASCEN01')
        q=tuple(jnp.asarray(t.reshape(s))for t,s in zip(exported,model_shapes(exported)))
        validation_results=[evaluate(q,base,arrays,validation,rows,names,w)for w in WIDTHS]
        accepted=sum(r['accepted75']for r in validation_results)
        regressions=sum(sum(len(v)for v in t.values())for r in validation_results for t in r['threshold_regressions'].values())
        safety=sum(len(r['safety_positive_misses'])+len(r['lost_old_safety_vetoes'])for r in validation_results)
        score=checkpoint_key(validation_results)
        checkpoint=a.output/f'epoch{epoch:03d}.bin';checkpoint.write_bytes(raw)
        record=dict(epoch=epoch,loss=float(np.mean(losses)),seconds=round(time.monotonic()-start,2),validation_accepted75=accepted,validation_regressions=regressions,validation_safety_failures=safety,selection_score=score,sha256=sha)
        history.append(record);print(json.dumps(record),flush=True)
        if best is None or score>best['score']:
            best=dict(epoch=epoch,score=score,raw=raw,params=q,validation=validation_results)
        (a.output/'progress.json').write_text(json.dumps(dict(history=history,best_epoch=best['epoch']),indent=2)+'\n')
    candidate=a.output/'candidate.bin';candidate.write_bytes(best['raw'])
    # Previously disclosed test is a regression set, never a new blind test.
    test_results=[evaluate(best['params'],base,arrays,test,rows,names,w)for w in WIDTHS]
    differences=[dict(tensor=i,changed=int(np.sum(np.asarray(q).reshape(-1)!=o.reshape(-1))),elements=int(o.size))for i,(q,o)in enumerate(zip(best['params'],original))]
    validation_ok=passes_gates(best['validation'])
    test_ok=passes_gates(test_results,require_all_accepted=True)
    report=dict(training='ALL-LAYER warm-start fine-tuning, not last-layer calibration or from-scratch initialization',
                base_sha256=hashlib.sha256(a.base.read_bytes()).hexdigest(),sha256=hashlib.sha256(best['raw']).hexdigest(),
                dataset_sha256=identity,counts=document['counts'],widths=list(WIDTHS),seed=20261206,epochs=a.epochs,batch=a.batch,
                learning_rate=a.learning_rate,feature_update_scale=a.feature_update_scale,synthetic_error_rate=a.synthetic_error_rate,synthetic_helper_rate=a.synthetic_helper_rate,danger_enclosure_margin=a.danger_enclosure_margin,total_optimizer_steps=steps,best_epoch=best['epoch'],all_tensors=differences,
                all_tensors_changed=all(t['changed']>0 for t in differences),selection='hard gates, then fewer failures, then accepted scenes',history=history,validation=best['validation'],test=test_results,
                elapsed_seconds=round(time.monotonic()-started,2),validation_gates_pass=validation_ok,test_gates_pass=test_ok,
                eligible_for_android_regression=validation_ok and test_ok,
                production_asset_replaced=False,apk_built=False,phone_test=False,
                limitations=document['limitations']+['These test images were disclosed in run01 and are now regression guards, not blind test accuracy.',
                    'Cell objectness changes are a conservative rejection gate; actual danger coverage/coordinate/route evaluation is still required before deployment.',
                    'All widths use one model: agreement is not independent optical evidence.'])
    (a.output/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    print('COMPLETE candidate',candidate,'eligible_for_android_regression',report['eligible_for_android_regression'],flush=True)


if __name__=='__main__':
    main()
