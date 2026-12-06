#!/usr/bin/env python3
"""Train & export Module 2: HeroIdCnn (31-hero + background/unknown 2D ConvNet).

Trains a 4-conv BatchNorm-folded CNN in JAX on:
  - 01.12 personal hero screens (all 31 heroes, 1080x2340, Индекс_96_снимков.json)
  - train_{all,bow,shield,magic}.jpg list-grid portraits (all 31 heroes)
  - 02.12 & 03.12 personal/list crops + hard negatives (city, map, crow, gear, dialogs)
  - Domain augmentations: scroll-edge clipping, grey-lock <-> color unlock synthesis,
    red notification dot / squad badge overlays, brightness/contrast/shift jitter.

Evaluates strictly on held-out captures never used in training:
  - test_bow.jpg (9 grid heroes)
  - test_scrolled.jpg (13 scrolled grid heroes)
  - test_map.jpg (world map -> 0 false positives)
  - 05.12 lesson videos (720x1552 list grids + personal cards + map)
  - 04.12 BlueStacks 720x1280 personal hero cards (screens_20261204_171016_ac3d53a4.zip)
  - 05.12 phone 720x1560 personal hero cards (screens_20261205_165457_2a2694c0.zip)

Exports compact IEEE-754 float16 weights to asylum_helper_apk/assets/hero_id_cnn.bin
and writes evaluation metrics to scripts/vision_detector/research/hero_id_cnn_report.json.
"""
from __future__ import annotations

import argparse
import io
import json
import random
import zipfile
from pathlib import Path
import numpy as np
from PIL import Image, ImageDraw, ImageEnhance

import jax
import jax.numpy as jnp
import optax

from cnn_ops import (
    conv2d_nhwc,
    fold_batchnorm,
    pack_fp16_model,
    resize_crop_rgb,
    round_fp16,
    unpack_fp16_model,
)

MAGIC = b"LAHERO01"
INPUT_SIDE = 40

# Visually verified 1-to-1 bijection H01..H31 <-> v1.0.124 heroId & Russian name
HERO_CATALOG = [
    (0, 0, "UNKNOWN", ""),
    (1, 30006, "Марлена", "UR"),
    (2, 50001, "Даскал", "UR"),
    (3, 10007, "Артур", "UR"),
    (4, 50003, "Зоя", "UR"),
    (5, 50002, "Харпер", "UR"),
    (6, 50006, "Синтия", "UR"),
    (7, 50011, "Анни", "UR"),
    (8, 30003, "Клэр", "UR"),
    (9, 50007, "Красная Леди", "UR"),
    (10, 50004, "Шэдоу", "UR"),
    (11, 50012, "Джокер", "UR"),
    (12, 50010, "Ульфрид", "UR"),
    (13, 30001, "Белла", "SSR"),
    (14, 10008, "Люциус", "SSR"),
    (15, 20006, "Гриффит", "SSR"),
    (16, 30007, "Хастар", "SSR"),
    (17, 40010, "Эш", "SSR"),
    (18, 30005, "Бестар", "SSR"),
    (19, 30011, "Робин", "SR"),
    (20, 50005, "Луи", "UR"),
    (21, 50008, "Белл", "UR"),
    (22, 10006, "Селия", "SSR"),
    (23, 10005, "Кессо", "SSR"),
    (24, 20009, "Сивир", "SSR"),
    (25, 40001, "Дюран", "SR"),
    (26, 40002, "Уильям", "SR"),
    (27, 20005, "Стеллар", "SSR"),
    (28, 30004, "Гренвальд", "SSR"),
    (29, 30010, "Кафа", "SR"),
    (30, 50009, "Билли", "UR"),
    (31, 50013, "Николь", "UR"),
]
NAME_TO_CLASS = {name: idx for idx, _, name, _ in HERO_CATALOG if idx > 0}
LOCKED_IN_TABS = {20, 21, 30, 31}

# Grid columns in width-normalized coordinates (Unity width-matched layout)
GRID_COLS_X0 = [0.0470, 0.2831, 0.5207, 0.7569]
GRID_BOX_W = 0.2003
GRID_BOX_H_OVER_W = 0.2251


def personal_portrait_box(w: int, h: int) -> tuple[float, float, float, float]:
    """Height-scaled orthographic hero stage portrait box (aspect-ratio invariant across 16:9 & 19.5:9)."""
    half_w = min(0.45, (0.2585 * h / float(w)) * 0.5)
    return (0.5 - half_w, 0.095, 0.5 + half_w, 0.372)


def augment_patch(
    rgb_f32: np.ndarray,
    rng: np.random.Generator,
    is_hero: bool,
    is_locked: bool,
    is_personal: bool,
) -> tuple[np.ndarray, float]:
    """Apply realistic domain augmentations on [40, 40, 3] float32 patch in [0, 1]."""
    x = rgb_f32.copy()
    locked_out = 1.0 if is_locked else 0.0

    # 1. Simulate locked grey-brown tint on unlocked cards so locked state generalizes
    if is_hero and not is_locked and not is_personal and rng.random() < 0.22:
        gray = 0.299 * x[:, :, 0] + 0.587 * x[:, :, 1] + 0.114 * x[:, :, 2]
        tint = np.array([0.52, 0.45, 0.34], dtype=np.float32)
        blend = rng.uniform(0.68, 0.85)
        x = (1.0 - blend) * x + blend * (gray[:, :, None] * tint[None, None, :] * 1.35)
        locked_out = 1.0
    elif is_hero and is_locked and is_personal and rng.random() < 0.35:
        # Personal preview of locked hero has full color; warm background slightly like UR card
        locked_out = 0.0

    # 2. Brightness & contrast jitter
    gain = np.float32(rng.uniform(0.86, 1.14))
    bias = np.float32(rng.uniform(-0.05, 0.05))
    x = np.clip(x * gain + bias, 0.0, 1.0)

    # 3. Synthetic badge / red notification dot in top-right or top-left corner
    if is_hero and not is_personal and rng.random() < 0.30:
        if rng.random() < 0.5:
            # Red notification dot top-right
            yy, xx = np.ogrid[:INPUT_SIDE, :INPUT_SIDE]
            mask = (xx - 36) ** 2 + (yy - 4) ** 2 <= 16
            x[mask] = np.array([0.92, 0.18, 0.16], dtype=np.float32)
        else:
            # Squad number badge top-right
            x[0:8, 31:40] = np.array([0.82, 0.84, 0.86], dtype=np.float32)

    # 4. Synthetic scroll-clipping at top or bottom edge (up to 22% height)
    if is_hero and not is_personal and rng.random() < 0.25:
        clip_rows = int(rng.integers(2, 9))
        fill = np.array([0.11, 0.15, 0.20], dtype=np.float32)
        if rng.random() < 0.5:
            x[:clip_rows, :, :] = fill
        else:
            x[-clip_rows:, :, :] = fill

    return x.astype(np.float32), locked_out


def extract_datasets(repo: Path, model_zip: Path, work_dir: Path):
    rng = np.random.default_rng(20261206)
    X_list, y_cls, y_pers, y_lock = [], [], [], []

    def add_sample(patch: np.ndarray, cls_id: int, personal: float, locked: float, n_aug: int):
        X_list.append(patch)
        y_cls.append(cls_id)
        y_pers.append(personal)
        y_lock.append(locked)
        for _ in range(n_aug):
            aug_p, aug_lock = augment_patch(patch, rng, cls_id > 0, locked > 0.5, personal > 0.5)
            X_list.append(aug_p)
            y_cls.append(cls_id)
            y_pers.append(personal)
            y_lock.append(aug_lock)

    # 1. Train list grids from model_zip (train_all, train_bow, train_shield, train_magic)
    xs_724 = [26, 197, 369, 540]
    ys_724 = [304, 594, 884, 1174]
    train_tabs = {
        "heroes_tabs/train_all.jpg": [[1, 2, 3, 4], [5, 6, 7, 8], [9, 10, 11, 12], [13, 14, 15, 16]],
        "heroes_tabs/train_bow.jpg": [[6, 9, 10, 15], [17, 18, 19, 20], [21]],
        "heroes_tabs/train_shield.jpg": [[1, 2, 3, 4], [5, 8, 13, 14], [22, 23, 24, 25], [26]],
        "heroes_tabs/train_magic.jpg": [[7, 11, 12, 16], [27, 28, 29, 30], [31]],
    }
    with zipfile.ZipFile(model_zip) as mz:
        for rel_name, rows in train_tabs.items():
            im = Image.open(io.BytesIO(mz.read(rel_name))).convert("RGB")
            rgb = np.asarray(im, dtype=np.uint8)
            h_orig, w_orig = rgb.shape[:2]
            h_724 = round(h_orig * 724 / w_orig)
            pos_boxes = []
            for r_idx, row in enumerate(rows):
                for c_idx, hid in enumerate(row):
                    bx0 = (xs_724[c_idx] + 8) / 724.0
                    by0 = (ys_724[r_idx] + 12) / float(h_724)
                    bx1 = (xs_724[c_idx] + 153) / 724.0
                    by1 = (ys_724[r_idx] + 175) / float(h_724)
                    pos_boxes.append((bx0, by0, bx1, by1))
                    is_lk = 1.0 if hid in LOCKED_IN_TABS else 0.0
                    base_patch = resize_crop_rgb(rgb, INPUT_SIDE, INPUT_SIDE, bx0, by0, bx1, by1)
                    add_sample(base_patch, hid, 0.0, is_lk, n_aug=18)
                    # Multi-jitter crops around ground-truth box (tolerance to scroll/column shifts)
                    for _ in range(18):
                        dx0 = rng.uniform(-0.016, 0.016)
                        dy0 = rng.uniform(-0.018, 0.018)
                        dx1 = rng.uniform(-0.016, 0.016)
                        dy1 = rng.uniform(-0.018, 0.018)
                        jp = resize_crop_rgb(
                            rgb,
                            INPUT_SIDE,
                            INPUT_SIDE,
                            max(0.0, bx0 + dx0),
                            max(0.0, by0 + dy0),
                            min(1.0, bx1 + dx1),
                            min(1.0, by1 + dy1),
                        )
                        aug_p, aug_lk = augment_patch(jp, rng, True, is_lk > 0.5, False)
                        X_list.append(aug_p)
                        y_cls.append(hid)
                        y_pers.append(0.0)
                        y_lock.append(aug_lk)

            # Negative crops from list screens (headers, tabs, between-row gaps, bottom bar, half-cards)
            for _ in range(450):
                cw = GRID_BOX_W * rng.uniform(0.8, 1.25)
                ch = (GRID_BOX_H_OVER_W * w_orig / h_orig) * rng.uniform(0.8, 1.25)
                cx0 = rng.uniform(0.0, max(0.01, 1.0 - cw))
                cy0 = rng.uniform(0.0, max(0.01, 1.0 - ch))
                cand = (cx0, cy0, cx0 + cw, cy0 + ch)
                max_iou = 0.0
                for pb in pos_boxes:
                    ix = max(0.0, min(cand[2], pb[2]) - max(cand[0], pb[0]))
                    iy = max(0.0, min(cand[3], pb[3]) - max(cand[1], pb[1]))
                    inter = ix * iy
                    union = cw * ch + (pb[2] - pb[0]) * (pb[3] - pb[1]) - inter + 1e-9
                    max_iou = max(max_iou, inter / union)
                if max_iou < 0.22:
                    npatch = resize_crop_rgb(rgb, INPUT_SIDE, INPUT_SIDE, *cand)
                    add_sample(npatch, 0, 0.0, 0.0, n_aug=0)

        # Negative crops from hero_detector/train.jpg (city screen) + negative_city.json hard negatives
        city_im = Image.open(io.BytesIO(mz.read("hero_detector/train.jpg"))).convert("RGB")
        city_rgb = np.asarray(city_im, dtype=np.uint8)
        ch_o, cw_o = city_rgb.shape[:2]
        for _ in range(700):
            cw = rng.uniform(0.16, 0.58)
            ch = cw * (cw_o / ch_o) * rng.uniform(0.85, 1.2)
            cx0 = rng.uniform(0.0, max(0.01, 1.0 - cw))
            cy0 = rng.uniform(0.0, max(0.01, 1.0 - ch))
            X_list.append(resize_crop_rgb(city_rgb, INPUT_SIDE, INPUT_SIDE, cx0, cy0, cx0 + cw, cy0 + ch))
            y_cls.append(0)
            y_pers.append(0.0)
            y_lock.append(0.0)
        neg_city = json.loads(mz.read("unified_search/negative_city.json").decode("utf-8"))
        h_city724 = round(ch_o * 724 / cw_o)
        for hit in neg_city.get("detections", []):
            b = hit["box"]
            bx0, by0, bx1, by1 = b[0] / 724.0, b[1] / h_city724, b[2] / 724.0, b[3] / h_city724
            for _ in range(10):
                dx, dy = rng.uniform(-0.015, 0.015), rng.uniform(-0.015, 0.015)
                X_list.append(
                    resize_crop_rgb(
                        city_rgb,
                        INPUT_SIDE,
                        INPUT_SIDE,
                        np.clip(bx0 + dx, 0, 0.95),
                        np.clip(by0 + dy, 0, 0.95),
                        np.clip(bx1 + dx, 0.05, 1.0),
                        np.clip(by1 + dy, 0.05, 1.0),
                    )
                )
                y_cls.append(0)
                y_pers.append(0.0)
                y_lock.append(0.0)

    # 2. All 31 personal hero screens from 01.12 Индекс_96_снимков.json (1080x2340)
    idx96 = json.loads((repo / "helper_data/scans/Индекс_96_снимков.json").read_text())
    locked_91_96 = {91: "Зоя", 92: "Луи", 93: "Белл", 94: "Билли", 95: "Ульфрид", 96: "Николь"}
    for entry in idx96:
        n_num = entry["n"]
        hero_name = None
        if "hero_observation" in entry:
            hero_name = entry["hero_observation"]["name_on_screen"]
        elif n_num in locked_91_96:
            hero_name = locked_91_96[n_num]
        zf_path = repo / entry["archive"]
        with zipfile.ZipFile(zf_path) as zf:
            im = Image.open(io.BytesIO(zf.read(entry["file"]))).convert("RGB")
        rgb = np.asarray(im, dtype=np.uint8)
        h_o, w_o = rgb.shape[:2]
        if hero_name and hero_name in NAME_TO_CLASS:
            hid = NAME_TO_CLASS[hero_name]
            px0, py0, px1, py1 = personal_portrait_box(w_o, h_o)
            p_base = resize_crop_rgb(rgb, INPUT_SIDE, INPUT_SIDE, px0, py0, px1, py1)
            add_sample(p_base, hid, 1.0, 0.0, n_aug=18)
            # Multi-scale & Spine idle-breathing jitter around orthographic stage box
            for _ in range(32):
                dx0, dy0 = rng.uniform(-0.045, 0.045), rng.uniform(-0.030, 0.030)
                dx1, dy1 = rng.uniform(-0.045, 0.045), rng.uniform(-0.030, 0.030)
                jp = resize_crop_rgb(
                    rgb,
                    INPUT_SIDE,
                    INPUT_SIDE,
                    max(0.0, px0 + dx0),
                    max(0.0, py0 + dy0),
                    min(1.0, px1 + dx1),
                    min(1.0, py1 + dy1),
                )
                aug_p, aug_lk = augment_patch(jp, rng, True, False, True)
                X_list.append(aug_p)
                y_cls.append(hid)
                y_pers.append(1.0)
                y_lock.append(aug_lk)
        elif n_num in (1, 2, 10, 12):
            # World map, buildings, Hall of Honor -> negative crops
            for _ in range(80):
                cw = rng.uniform(0.18, 0.60)
                ch = cw * (w_o / h_o)
                cx0 = rng.uniform(0.0, max(0.01, 1.0 - cw))
                cy0 = rng.uniform(0.0, max(0.01, 1.0 - ch))
                X_list.append(resize_crop_rgb(rgb, INPUT_SIDE, INPUT_SIDE, cx0, cy0, cx0 + cw, cy0 + ch))
                y_cls.append(0)
                y_pers.append(0.0)
                y_lock.append(0.0)

    # 3. 03.12 BlueStacks 720x1280 video personal cards (6169: Sintiya, Shadow, Griffit, Kesso, Duran, Lui, Ulfrid, Nikol)
    v6169_labels = [
        ("001.jpg", "Синтия"),
        ("005.jpg", "Шэдоу"),
        ("009.jpg", "Гриффит"),
        ("013.jpg", "Кессо"),
        ("017.jpg", "Дюран"),
        ("021.jpg", "Луи"),
        ("025.jpg", "Ульфрид"),
        ("029.jpg", "Николь"),
    ]
    v6169_dir = work_dir / "videos_dec03/lesson_heroes_1796303036169_49da95b0"
    if v6169_dir.is_dir():
        for fname, hname in v6169_labels:
            fp = v6169_dir / fname
            if fp.is_file():
                rgb = np.asarray(Image.open(fp).convert("RGB"), dtype=np.uint8)
                h_o, w_o = rgb.shape[:2]
                px0, py0, px1, py1 = personal_portrait_box(w_o, h_o)
                hid = NAME_TO_CLASS[hname]
                add_sample(resize_crop_rgb(rgb, INPUT_SIDE, INPUT_SIDE, px0, py0, px1, py1), hid, 1.0, 0.0, n_aug=16)

    # Negative crops from Crow Drone & Equipment/Stats dialogs (02.12)
    for zname, limit in [("screens_20261202_200934_14d173af.zip", 15), ("screens_20261201_233723_f8a1fca1.zip", 13)]:
        with zipfile.ZipFile(repo / "helper_data/scans" / zname) as zf:
            imgs = sorted(n for n in zf.namelist() if n.endswith((".jpg", ".png")))[:limit]
            for n in imgs:
                rgb = np.asarray(Image.open(io.BytesIO(zf.read(n))).convert("RGB"), dtype=np.uint8)
                h_o, w_o = rgb.shape[:2]
                for _ in range(35):
                    cw = rng.uniform(0.18, 0.60)
                    ch = min(0.95, cw * (w_o / h_o))
                    cx0 = rng.uniform(0.0, max(0.01, 1.0 - cw))
                    cy0 = rng.uniform(0.0, max(0.01, 1.0 - ch))
                    X_list.append(resize_crop_rgb(rgb, INPUT_SIDE, INPUT_SIDE, cx0, cy0, cx0 + cw, cy0 + ch))
                    y_cls.append(0)
                    y_pers.append(0.0)
                    y_lock.append(0.0)

    X = np.stack(X_list, axis=0).astype(np.float32)
    yc = np.array(y_cls, dtype=np.int32)
    yp = np.array(y_pers, dtype=np.float32)
    yl = np.array(y_lock, dtype=np.float32)
    return X, yc, yp, yl


def init_params(key):
    keys = jax.random.split(key, 6)
    def conv_init(k, kh, kw, ic, oc):
        scale = np.sqrt(2.0 / (kh * kw * ic))
        return {
            "w": jax.random.normal(k, (kh, kw, ic, oc), dtype=jnp.float32) * scale,
            "gamma": jnp.ones((oc,), dtype=jnp.float32),
            "beta": jnp.zeros((oc,), dtype=jnp.float32),
        }
    def dense_init(k, in_d, out_d, scale_mult=1.0):
        scale = np.sqrt(2.0 / in_d) * scale_mult
        return {
            "w": jax.random.normal(k, (in_d, out_d), dtype=jnp.float32) * scale,
            "b": jnp.zeros((out_d,), dtype=jnp.float32),
        }
    params = {
        "c1": conv_init(keys[0], 3, 3, 3, 24),
        "c2": conv_init(keys[1], 3, 3, 24, 40),
        "c3": conv_init(keys[2], 3, 3, 40, 64),
        "c4": conv_init(keys[3], 3, 3, 64, 96),
        "d1": dense_init(keys[4], 96 * 3, 96),
        "d2": dense_init(keys[5], 96, 34, scale_mult=0.5),
    }
    bn_state = {
        f"c{i}": {
            "mean": jnp.zeros((ch,), dtype=jnp.float32),
            "var": jnp.ones((ch,), dtype=jnp.float32),
        }
        for i, ch in [(1, 24), (2, 40), (3, 64), (4, 96)]
    }
    return params, bn_state


def forward_train(params, bn_state, x, is_training: bool):
    new_bn = {}
    h = x
    for idx, stride in [(1, 2), (2, 2), (3, 2), (4, 1)]:
        name = f"c{idx}"
        layer = params[name]
        st = bn_state[name]
        dn = jax.lax.conv_dimension_numbers(h.shape, layer["w"].shape, ("NHWC", "HWIO", "NHWC"))
        h = jax.lax.conv_general_dilated(
            h, layer["w"], window_strides=(stride, stride), padding=((1, 1), (1, 1)), dimension_numbers=dn
        )
        if is_training:
            mean = jnp.mean(h, axis=(0, 1, 2))
            var = jnp.var(h, axis=(0, 1, 2))
            new_bn[name] = {
                "mean": 0.92 * st["mean"] + 0.08 * mean,
                "var": 0.92 * st["var"] + 0.08 * var,
            }
        else:
            mean, var = st["mean"], st["var"]
            new_bn[name] = st
        h = (h - mean) / jnp.sqrt(var + 1e-5) * layer["gamma"] + layer["beta"]
        h = jax.nn.relu(h)

    # h is [B, 5, 5, 96]
    gap = jnp.mean(h, axis=(1, 2))
    gmp = jnp.max(h, axis=(1, 2))
    center = jnp.mean(h[:, 1:4, 1:4, :], axis=(1, 2))
    feat = jnp.concatenate([gap, gmp, center], axis=-1)
    d1 = jax.nn.relu(feat @ params["d1"]["w"] + params["d1"]["b"])
    out = d1 @ params["d2"]["w"] + params["d2"]["b"]
    return out, new_bn


def export_folded_tensors(params, bn_state) -> list[np.ndarray]:
    tensors = []
    for idx in (1, 2, 3, 4):
        name = f"c{idx}"
        wf, bf = fold_batchnorm(
            np.asarray(params[name]["w"]),
            None,
            np.asarray(params[name]["gamma"]),
            np.asarray(params[name]["beta"]),
            np.asarray(bn_state[name]["mean"]),
            np.asarray(bn_state[name]["var"]),
        )
        tensors.extend([wf, bf])
    for dname in ("d1", "d2"):
        tensors.append(round_fp16(np.asarray(params[dname]["w"])))
        tensors.append(round_fp16(np.asarray(params[dname]["b"])))
    return tensors


def infer_quantized_numpy(tensors: list[np.ndarray], patch_40x40: np.ndarray) -> tuple[np.ndarray, float, float]:
    """Exact float32 inference using quantized float16 tensors (matches HeroIdCnn.java)."""
    w1, b1, w2, b2, w3, b3, w4, b4, wd1, bd1, wd2, bd2 = tensors
    h = conv2d_nhwc(patch_40x40, w1.reshape(3, 3, 3, 24), b1, stride_h=2, stride_w=2, pad_h=1, pad_w=1, relu=True)
    h = conv2d_nhwc(h, w2.reshape(3, 3, 24, 40), b2, stride_h=2, stride_w=2, pad_h=1, pad_w=1, relu=True)
    h = conv2d_nhwc(h, w3.reshape(3, 3, 40, 64), b3, stride_h=2, stride_w=2, pad_h=1, pad_w=1, relu=True)
    h = conv2d_nhwc(h, w4.reshape(3, 3, 64, 96), b4, stride_h=1, stride_w=1, pad_h=1, pad_w=1, relu=True)
    gap = h.mean(axis=(0, 1))
    gmp = h.max(axis=(0, 1))
    center = h[1:4, 1:4, :].mean(axis=(0, 1))
    feat = np.concatenate([gap, gmp, center], axis=0).astype(np.float32)
    d1 = np.maximum(feat @ wd1.reshape(288, 96) + bd1, np.float32(0.0))
    out = (d1 @ wd2.reshape(96, 34) + bd2).astype(np.float32)
    logits = out[:32]
    ex = np.exp(logits - np.max(logits))
    probs = (ex / np.sum(ex)).astype(np.float32)
    p_pers = float(1.0 / (1.0 + np.exp(-float(out[32]))))
    p_lock = float(1.0 / (1.0 + np.exp(-float(out[33]))))
    return probs, p_pers, p_lock


def scan_hero_list_numpy(tensors: list[np.ndarray], rgb: np.ndarray, threshold: float = 0.80) -> list[dict]:
    """Adaptive 4-column list-grid detector matching HeroIdCnn.scanHeroList in Java."""
    h, w = rgb.shape[:2]
    box_w = GRID_BOX_W
    box_h = GRID_BOX_H_OVER_W * (w / float(h))
    stride_y = 0.014
    y_min = 0.135
    y_max = min(0.88, 0.92 - box_h)

    # Batch evaluate candidate windows for fast Python verification
    cands = []
    patches = []
    for col_idx, cx0_base in enumerate(GRID_COLS_X0):
        for dx in (-0.006, 0.000, 0.006):
            x0 = max(0.0, cx0_base + dx)
            x1 = min(1.0, x0 + box_w)
            y = y_min
            while y <= y_max + 1e-6:
                patches.append(resize_crop_rgb(rgb, INPUT_SIDE, INPUT_SIDE, x0, y, x1, y + box_h))
                cands.append((col_idx, x0, y, x1, y + box_h))
                y += stride_y

    hits = []
    for (col_idx, x0, y0, x1, y1), patch in zip(cands, patches):
        probs, p_pers, p_lock = infer_quantized_numpy(tensors, patch)
        cls_id = int(np.argmax(probs))
        score = float(probs[cls_id])
        if cls_id > 0 and score >= threshold and p_pers < 0.70:
            _, hero_id, ru_name, rarity = HERO_CATALOG[cls_id]
            hits.append({
                "class_index": cls_id,
                "hero_id": hero_id,
                "name": ru_name,
                "rarity": rarity,
                "score": score,
                "locked": p_lock >= 0.5,
                "col": col_idx,
                "xyxy": [round(x0, 5), round(y0, 5), round(x1, 5), round(y1, 5)],
            })

    hits.sort(key=lambda d: -d["score"])
    kept = []
    for h_cand in hits:
        ax0, ay0, ax1, ay1 = h_cand["xyxy"]
        overlap = False
        for prev in kept:
            bx0, by0, bx1, by1 = prev["xyxy"]
            ix = max(0.0, min(ax1, bx1) - max(ax0, bx0))
            iy = max(0.0, min(ay1, by1) - max(ay0, by0))
            inter = ix * iy
            union = (ax1 - ax0) * (ay1 - ay0) + (bx1 - bx0) * (by1 - by0) - inter + 1e-9
            if inter / union >= 0.28:
                overlap = True
                break
        if not overlap:
            kept.append(h_cand)
    return kept


def evaluate_holdouts(tensors: list[np.ndarray], repo: Path, model_zip: Path, work_dir: Path) -> dict:
    report = {}
    xs_724 = [26, 197, 369, 540]
    grid_tests = {
        "heroes_tabs/test_bow.jpg": ([304, 594, 884, 1174], [[6, 9, 10, 15], [17, 18, 19, 20], [21]]),
        "heroes_tabs/test_scrolled.jpg": ([229, 519, 809, 1099], [[1, 2, 3, 4], [5, 8, 13, 14], [22, 23, 24, 25], [26]]),
    }
    with zipfile.ZipFile(model_zip) as mz:
        for rel_name, (row_ys, rows) in grid_tests.items():
            im = Image.open(io.BytesIO(mz.read(rel_name))).convert("RGB")
            rgb = np.asarray(im, dtype=np.uint8)
            h_o, w_o = rgb.shape[:2]
            h_724 = round(h_o * 724 / w_o)
            dets = scan_hero_list_numpy(tensors, rgb, threshold=0.82)
            gt = []
            for r_idx, row in enumerate(rows):
                for c_idx, hid in enumerate(row):
                    gt.append({
                        "class_index": hid,
                        "xyxy": [
                            (xs_724[c_idx] + 8) / 724.0,
                            (row_ys[r_idx] + 12) / float(h_724),
                            (xs_724[c_idx] + 153) / 724.0,
                            (row_ys[r_idx] + 175) / float(h_724),
                        ],
                    })
            matched = set()
            fp = 0
            for d in dets:
                ax0, ay0, ax1, ay1 = d["xyxy"]
                best_iou, best_j = 0.0, -1
                for j, g in enumerate(gt):
                    if j in matched or g["class_index"] != d["class_index"]:
                        continue
                    bx0, by0, bx1, by1 = g["xyxy"]
                    ix = max(0.0, min(ax1, bx1) - max(ax0, bx0))
                    iy = max(0.0, min(ay1, by1) - max(ay0, by0))
                    inter = ix * iy
                    union = (ax1 - ax0) * (ay1 - ay0) + (bx1 - bx0) * (by1 - by0) - inter + 1e-9
                    iou = inter / union
                    if iou > best_iou:
                        best_iou, best_j = iou, j
                if best_iou >= 0.40:
                    matched.add(best_j)
                else:
                    fp += 1
            report[Path(rel_name).name] = {
                "expected": len(gt),
                "matched": len(matched),
                "false_positives": fp,
            }

        # Held-out world map negative test
        map_im = Image.open(io.BytesIO(mz.read("hero_detector/test_map.jpg"))).convert("RGB")
        map_dets = scan_hero_list_numpy(tensors, np.asarray(map_im, dtype=np.uint8), threshold=0.82)
        report["test_map_false_positives"] = len(map_dets)

    # Held-out 04.12 BlueStacks 360x640 (16:9) full 31-hero sweep + city negative (step_1..32)
    import re
    expected_step_order = [
        "UNKNOWN",
        "Марлена", "Даскал", "Артур", "Зоя", "Харпер", "Синтия", "Анни", "Клэр",
        "Красная Леди", "Шэдоу", "Джокер", "Ульфрид", "Белла", "Люциус", "Гриффит", "Хастар",
        "Селия", "Эш", "Стеллар", "Кессо", "Сивир", "Гренвальд", "Бестар", "Дюран",
        "Кафа", "Уильям", "Робин", "Луи", "Белл", "Билли", "Николь",
    ]
    with zipfile.ZipFile(repo / "helper_data/scans/screens_20261204_171016_ac3d53a4.zip") as zf:
        step_files = sorted(
            (n for n in zf.namelist() if "/step_" in n),
            key=lambda s: int(re.search(r"_(\d+)\.jpg$", s).group(1)),
        )[:32]
        top1_correct = 0
        confident_correct = 0
        min_hero_score = 1.0
        for fname, exp_name in zip(step_files, expected_step_order):
            rgb = np.asarray(Image.open(io.BytesIO(zf.read(fname))).convert("RGB"), dtype=np.uint8)
            h_o, w_o = rgb.shape[:2]
            patch = resize_crop_rgb(rgb, INPUT_SIDE, INPUT_SIDE, *personal_portrait_box(w_o, h_o))
            probs, _, _ = infer_quantized_numpy(tensors, patch)
            pred_cls = int(np.argmax(probs))
            exp_cls = 0 if exp_name == "UNKNOWN" else NAME_TO_CLASS[exp_name]
            if pred_cls == exp_cls:
                top1_correct += 1
                if probs[pred_cls] >= 0.80:
                    confident_correct += 1
            if exp_cls > 0:
                min_hero_score = min(min_hero_score, float(probs[exp_cls]))
        report["holdout_04dec_bluestacks_360x640_all31_plus_city"] = {
            "top1_correct": top1_correct,
            "confident_ge_080": confident_correct,
            "total": len(expected_step_order),
            "min_true_hero_score": round(min_hero_score, 4),
        }

    # Held-out 05.12 phone 720x1560 Marlena & 05.12 video 720x1552 Sintiya + Marlena + list grids
    with zipfile.ZipFile(repo / "helper_data/scans/screens_20261205_165457_2a2694c0.zip") as zf:
        m_card = np.asarray(
            Image.open(io.BytesIO(zf.read("screens/step_1796464468367_2.jpg"))).convert("RGB"),
            dtype=np.uint8,
        )
        probs, _, _ = infer_quantized_numpy(
            tensors, resize_crop_rgb(m_card, INPUT_SIDE, INPUT_SIDE, *personal_portrait_box(m_card.shape[1], m_card.shape[0]))
        )
        report["holdout_05dec_marlena_720x1560"] = {
            "predicted": HERO_CATALOG[int(np.argmax(probs))][2],
            "score": round(float(np.max(probs)), 4),
        }

    v1_list = work_dir / "videos_raw/lesson_heroes_1796467326887_cb7cce24/003.jpg"
    if v1_list.is_file():
        rgb_v1 = np.asarray(Image.open(v1_list).convert("RGB"), dtype=np.uint8)
        dets_v1 = scan_hero_list_numpy(tensors, rgb_v1, threshold=0.82)
        names_v1 = [d["name"] for d in dets_v1]
        report["holdout_05dec_video_list_720x1552"] = {
            "detected_count": len(dets_v1),
            "marlena_found": "Марлена" in names_v1,
            "top_names": names_v1[:8],
        }

    return report


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo", type=Path, default=Path("/home/user/-Last-Asylum"))
    ap.add_argument("--model-zip", type=Path, default=Path("/tmp/arena-coding-uploads/model_i_kod_polnyy.txt"))
    ap.add_argument("--work-dir", type=Path, default=Path("/tmp/vision_work"))
    ap.add_argument("--out-bin", type=Path, default=Path("/home/user/-Last-Asylum/asylum_helper_apk/assets/hero_id_cnn.bin"))
    ap.add_argument("--out-report", type=Path, default=Path("/home/user/-Last-Asylum/scripts/vision_detector/research/hero_id_cnn_report.json"))
    ap.add_argument("--epochs", type=int, default=28)
    args = ap.parse_args()

    print("Extracting training samples...")
    X, yc, yp, yl = extract_datasets(args.repo, args.model_zip, args.work_dir)
    print(f"Dataset shape: X={X.shape}, classes={len(set(yc.tolist()))} (pos={(yc>0).sum()}, neg={(yc==0).sum()})")

    key = jax.random.PRNGKey(20261206)
    params, bn_state = init_params(key)
    batch_size = 128
    steps_per_epoch = len(X) // batch_size
    total_steps = steps_per_epoch * args.epochs
    sched = optax.cosine_decay_schedule(init_value=2.5e-3, decay_steps=total_steps, alpha=0.03)
    opt = optax.adamw(learning_rate=sched, weight_decay=2e-4)
    opt_state = opt.init(params)

    @jax.jit
    def train_step(params, bn_state, opt_state, bx, byc, byp, byl):
        def loss_fn(p):
            out, new_bn = forward_train(p, bn_state, bx, is_training=True)
            logits_cls = out[:, :32]
            loss_cls = jnp.mean(optax.softmax_cross_entropy_with_integer_labels(logits_cls, byc))
            hero_mask = (byc > 0).astype(jnp.float32)
            denom = jnp.maximum(jnp.sum(hero_mask), 1.0)
            loss_pers = jnp.sum(optax.sigmoid_binary_cross_entropy(out[:, 32], byp) * hero_mask) / denom
            loss_lock = jnp.sum(optax.sigmoid_binary_cross_entropy(out[:, 33], byl) * hero_mask) / denom
            return loss_cls + 0.25 * loss_pers + 0.25 * loss_lock, (new_bn, logits_cls)

        (loss, (new_bn, logits)), grads = jax.value_and_grad(loss_fn, has_aux=True)(params)
        updates, new_opt_state = opt.update(grads, opt_state, params)
        new_params = optax.apply_updates(params, updates)
        acc = jnp.mean((jnp.argmax(logits, axis=-1) == byc).astype(jnp.float32))
        return new_params, new_bn, new_opt_state, loss, acc

    rng = np.random.default_rng(1206)
    for ep in range(1, args.epochs + 1):
        perm = rng.permutation(len(X))
        losses, accs = [], []
        for s in range(steps_per_epoch):
            idx = perm[s * batch_size : (s + 1) * batch_size]
            params, bn_state, opt_state, l_val, a_val = train_step(
                params, bn_state, opt_state, X[idx], yc[idx], yp[idx], yl[idx]
            )
            losses.append(float(l_val))
            accs.append(float(a_val))
        if ep in (1, 5, 10, 15, 20, args.epochs):
            print(f"Epoch {ep:02d}/{args.epochs}: loss={np.mean(losses):.4f}, train_acc={np.mean(accs)*100:.2f}%")

    tensors = export_folded_tensors(params, bn_state)
    raw_bytes, sha256 = pack_fp16_model(MAGIC, tensors)
    unpacked = unpack_fp16_model(raw_bytes, MAGIC)
    args.out_bin.parent.mkdir(parents=True, exist_ok=True)
    args.out_bin.write_bytes(raw_bytes)
    print(f"Saved {args.out_bin} ({len(raw_bytes)} bytes, sha256={sha256})")

    holdout_metrics = evaluate_holdouts(unpacked, args.repo, args.model_zip, args.work_dir)
    print("Holdout evaluation:", json.dumps(holdout_metrics, ensure_ascii=False, indent=2))

    summary = {
        "model": "HeroIdCnn",
        "asset": args.out_bin.name,
        "bytes": len(raw_bytes),
        "sha256": sha256,
        "tensor_counts": [int(t.size) for t in unpacked],
        "hero_catalog": [
            {"index": i, "hero_id": hid, "name": nm, "rarity": rar}
            for i, hid, nm, rar in HERO_CATALOG
        ],
        "holdout_evaluation": holdout_metrics,
    }
    args.out_report.parent.mkdir(parents=True, exist_ok=True)
    args.out_report.write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
