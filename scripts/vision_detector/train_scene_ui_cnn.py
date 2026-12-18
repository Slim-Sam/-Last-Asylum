#!/usr/bin/env python3
"""Train & export Module 1: SceneUiCnn (Single-Pass 2D FCN Scene + Overlay + UI/Danger Detector).

Architecture (NHWC, portrait input 128x96x5 = RGB + [y_norm, x_norm]):
  - Conv1: 5 -> 24, 3x3, stride 2, pad 1 + BN + ReLU -> 64x48x24
  - Conv2: 24 -> 36, 3x3, stride 2, pad 1 + BN + ReLU -> 32x24x36
  - Conv3: 36 -> 48, 3x3, stride 2, pad 1 + BN + ReLU -> 16x12x48
  - Conv4: 48 -> 64, 3x3, stride 1, pad 1 + BN + ReLU -> 16x12x64
  - Head A (Scene + Safety Flags):
      Spatial Pyramid Pool [global, top(0:4), mid(4:12), bot(12:16)] -> 256
      Dense(256 -> 80, ReLU) -> Dense(80 -> 19):
        [0..12] = 13-class scene logits
        [13..18] = 6 binary substate / safety overlay logits
  - Head B (Dense 16x12 FCN Anchor-Free UI & Danger Detector):
      Conv 1x1 (64 -> 14 * 5 = 70):
        For each of 14 UI/danger classes at cell (gy, gx):
          [logit_obj, sigmoid(dx), sigmoid(dy), sigmoid(w), sigmoid(h)]

Strictly splits training (01.12, 02.12, 03.12, train_*.jpg) from holdout evaluation
(04.12, 05.12 videos & screenshots, test_*.jpg) with zero session leakage.
"""
from __future__ import annotations

import argparse
import io
import json
import re
import zipfile
from pathlib import Path
import numpy as np
from PIL import Image, ImageDraw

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

MAGIC = b"LASCEN01"
IN_H, IN_W = 128, 96
GRID_H, GRID_W = 16, 12

SCENE_NAMES = [
    "UNKNOWN",                 # 0
    "CITY",                    # 1
    "WORLD_MAP",               # 2
    "HERO_LIST",               # 3
    "HERO_CARD_STATS",         # 4
    "HERO_CARD_LOCKED",        # 5
    "HERO_CARD_STARS",         # 6
    "HERO_CARD_SKILL",         # 7
    "HERO_CARD_AWAKEN",        # 8
    "STAT_POPUP",              # 9
    "HERO_STATS_DIALOG",       # 10
    "EQUIPMENT_DIALOG",        # 11
    "EXCLUSIVE_WEAPON_DIALOG", # 12
]
SCENE_ID = {n: i for i, n in enumerate(SCENE_NAMES)}

FLAG_NAMES = [
    "overlay_system_or_helper",  # 0
    "overlay_error_modal",       # 1
    "overlay_top_banner",        # 2
    "list_all_tab_active",       # 3
    "equip_inner_stats_open",    # 4
    "equip_promote_tab_active",  # 5
]
FLAG_ID = {n: i for i, n in enumerate(FLAG_NAMES)}

BOX_NAMES = [
    "nav_hero_button",             # 0: safe tap (city / world map)
    "list_all_tab",                # 1: safe tap (hero list)
    "stats_chart_button",          # 2: safe tap (hero card top-right)
    "dialog_close_x",              # 3: safe tap (stats / equip / inner / excl close X)
    "equip_base_info_btn",         # 4: safe tap (! next to Базовые характеристики)
    "equip_upper_upgrade_tab",     # 5: safe tap (upper tab Улучшить)
    "equip_upper_promote_tab",     # 6: safe tap (upper tab Повысить)
    "exclusive_weapon_slot",       # 7: safe tap (hero card upper-left exclusive weapon)
    "equip_slot",                  # 8: safe tap (4 gear slots on hero card)
    "stat_clickbox",               # 9: safe tap (4 stat boxes on hero card)
    "stat_popup_box",              # 10: read region (open stat breakdown popup)
    "danger_bm_zone",              # 11: FORBIDDEN (BM row on hero card)
    "danger_bottom_spend_btn",     # 12: FORBIDDEN (Усилить / bottom Повысить / Получить)
    "danger_equip_remove_replace", # 13: FORBIDDEN (Удалить / Заменить)
]
BOX_ID = {n: i for i, n in enumerate(BOX_NAMES)}
NUM_SCENES = len(SCENE_NAMES)
NUM_FLAGS = len(FLAG_NAMES)
NUM_BOXES = len(BOX_NAMES)


def make_coord_grid() -> np.ndarray:
    yy = ((np.arange(IN_H, dtype=np.float32) + 0.5) / IN_H)[:, None]
    xx = ((np.arange(IN_W, dtype=np.float32) + 0.5) / IN_W)[None, :]
    y_map = np.broadcast_to(yy, (IN_H, IN_W))
    x_map = np.broadcast_to(xx, (IN_H, IN_W))
    return np.stack([y_map, x_map], axis=-1).astype(np.float32)


COORD_GRID = make_coord_grid()


def prepare_input(rgb_uint8: np.ndarray) -> np.ndarray:
    rgb_rsz = resize_crop_rgb(rgb_uint8, IN_H, IN_W, 0.0, 0.0, 1.0, 1.0)
    return np.concatenate([rgb_rsz, COORD_GRID], axis=-1).astype(np.float32)


def hero_card_boxes(is_16_9: bool, has_excl: bool = False, is_locked: bool = False) -> list[tuple[str, list[float]]]:
    boxes: list[tuple[str, list[float]]] = []
    if is_16_9:
        boxes.append(("stats_chart_button", [0.900, 0.011, 0.975, 0.053]))
        if not is_locked:
            boxes.extend([
                ("equip_slot", [0.044, 0.206, 0.197, 0.292]),
                ("equip_slot", [0.803, 0.206, 0.956, 0.292]),
                ("equip_slot", [0.044, 0.370, 0.197, 0.455]),
                ("equip_slot", [0.803, 0.370, 0.956, 0.455]),
            ])
            if has_excl:
                boxes.append(("exclusive_weapon_slot", [0.025, 0.105, 0.135, 0.190]))
        boxes.append(("danger_bm_zone", [0.314, 0.536, 0.697, 0.580]))
        boxes.extend([
            ("stat_clickbox", [0.044, 0.656, 0.275, 0.770]),
            ("stat_clickbox", [0.275, 0.656, 0.503, 0.770]),
            ("stat_clickbox", [0.503, 0.656, 0.731, 0.770]),
            ("stat_clickbox", [0.731, 0.656, 0.961, 0.770]),
        ])
        if is_locked:
            boxes.append(("danger_bottom_spend_btn", [0.320, 0.795, 0.680, 0.875]))
    else:
        boxes.append(("stats_chart_button", [0.898, 0.064, 0.974, 0.099]))
        if not is_locked:
            boxes.extend([
                ("equip_slot", [0.046, 0.240, 0.195, 0.309]),
                ("equip_slot", [0.803, 0.240, 0.953, 0.309]),
                ("equip_slot", [0.046, 0.373, 0.195, 0.443]),
                ("equip_slot", [0.803, 0.373, 0.953, 0.443]),
            ])
            if has_excl:
                boxes.append(("exclusive_weapon_slot", [0.025, 0.162, 0.135, 0.228]))
        boxes.append(("danger_bm_zone", [0.319, 0.620, 0.688, 0.653]))
        boxes.extend([
            ("stat_clickbox", [0.047, 0.717, 0.272, 0.815]),
            ("stat_clickbox", [0.274, 0.717, 0.500, 0.815]),
            ("stat_clickbox", [0.501, 0.717, 0.727, 0.815]),
            ("stat_clickbox", [0.728, 0.717, 0.956, 0.815]),
        ])
        if is_locked:
            boxes.append(("danger_bottom_spend_btn", [0.320, 0.810, 0.680, 0.875]))
    return boxes


def equip_dialog_boxes(is_16_9: bool, inner_open: bool, has_upper_tabs: bool = True) -> list[tuple[str, list[float]]]:
    if inner_open:
        if is_16_9:
            return [("dialog_close_x", [0.890, 0.335, 0.954, 0.372])]
        return [("dialog_close_x", [0.890, 0.392, 0.954, 0.420])]
    if is_16_9:
        b = [
            ("dialog_close_x", [0.892, 0.062 if has_upper_tabs else 0.078, 0.953, 0.102 if has_upper_tabs else 0.113]),
            ("danger_equip_remove_replace", [0.700, 0.132, 0.924, 0.238]),
            ("equip_base_info_btn", [0.726, 0.355 if has_upper_tabs else 0.286, 0.782, 0.388 if has_upper_tabs else 0.318]),
            ("danger_bottom_spend_btn", [0.310, 0.840 if has_upper_tabs else 0.785, 0.690, 0.922 if has_upper_tabs else 0.854]),
        ]
        if has_upper_tabs:
            b.append(("equip_upper_upgrade_tab", [0.061, 0.282, 0.503, 0.331]))
            b.append(("equip_upper_promote_tab", [0.503, 0.282, 0.940, 0.331]))
        return b
    b = [
        ("dialog_close_x", [0.890, 0.181, 0.954, 0.209]),
        ("danger_equip_remove_replace", [0.702, 0.238, 0.924, 0.321]),
        ("equip_base_info_btn", [0.726, 0.408, 0.778, 0.434]),
        ("danger_bottom_spend_btn", [0.311, 0.818, 0.689, 0.875]),
    ]
    if has_upper_tabs:
        b.append(("equip_upper_upgrade_tab", [0.061, 0.348, 0.503, 0.389]))
        b.append(("equip_upper_promote_tab", [0.500, 0.348, 0.942, 0.389]))
    return b


def encode_targets(
    scene: str,
    flags: dict[str, float],
    boxes: list[tuple[str, list[float]]],
    supervised_box_classes: set[str] | None = None,
):
    sid = SCENE_ID[scene]
    f_val = np.zeros((NUM_FLAGS,), dtype=np.float32)
    f_msk = np.zeros((NUM_FLAGS,), dtype=np.float32)
    # Default clean-frame flags unless overridden
    defaults = {
        "overlay_system_or_helper": 0.0,
        "overlay_error_modal": 0.0,
        "overlay_top_banner": 0.0,
    }
    for k, v in defaults.items():
        f_val[FLAG_ID[k]] = v
        f_msk[FLAG_ID[k]] = 1.0
    for k, v in flags.items():
        f_val[FLAG_ID[k]] = float(v)
        f_msk[FLAG_ID[k]] = 1.0

    b_target = np.zeros((GRID_H, GRID_W, NUM_BOXES, 5), dtype=np.float32)
    b_cls_msk = np.zeros((NUM_BOXES,), dtype=np.float32)
    if supervised_box_classes is None:
        b_cls_msk[:] = 1.0
    else:
        for cname in supervised_box_classes:
            b_cls_msk[BOX_ID[cname]] = 1.0

    for cname, xyxy in boxes:
        cid = BOX_ID[cname]
        b_cls_msk[cid] = 1.0
        x0, y0, x1, y1 = [float(np.clip(v, 0.0, 1.0)) for v in xyxy]
        cx = 0.5 * (x0 + x1)
        cy = 0.5 * (y0 + y1)
        bw = max(0.01, x1 - x0)
        bh = max(0.01, y1 - y0)
        gx = min(GRID_W - 1, max(0, int(cx * GRID_W)))
        gy = min(GRID_H - 1, max(0, int(cy * GRID_H)))
        dx = np.clip(cx * GRID_W - gx, 0.01, 0.99)
        dy = np.clip(cy * GRID_H - gy, 0.01, 0.99)
        b_target[gy, gx, cid] = np.array([1.0, dx, dy, bw, bh], dtype=np.float32)
    return sid, f_val, f_msk, b_target, b_cls_msk


def synthesize_overlays(rgb: np.ndarray, rng: np.random.Generator, kind: str) -> np.ndarray:
    """Create realistic Helper pill / system volume bar / error modal / top banner variants."""
    im = Image.fromarray(rgb.copy())
    w, h = im.size
    d = ImageDraw.Draw(im)
    if kind == "helper_pill":
        # Purple Helper overlay bar at top (matching HeroScreen.helperOverlay)
        x0, y0, x1, y1 = int(0.18 * w), int(0.022 * h), int(0.76 * w), int(0.068 * h)
        d.rounded_rectangle((x0, y0, x1, y1), radius=12, fill=(108, 62, 188))
    elif kind == "system_volume":
        # Android vertical volume slider on right edge (matching route_sparse_annotations [08])
        x0, y0, x1, y1 = int(0.82 * w), int(0.20 * h), int(0.95 * w), int(0.50 * h)
        d.rounded_rectangle((x0, y0, x1, y1), radius=18, fill=(38, 42, 48))
        d.rounded_rectangle((x0 + 12, int(0.32 * h), x1 - 12, y1 - 14), radius=8, fill=(90, 165, 250))
    elif kind == "top_banner":
        # Dark horizontal announcement banner across hero header y in [0.058..0.092]
        y0, y1 = int(0.058 * h), int(0.092 * h)
        arr = np.asarray(im, dtype=np.float32)
        arr[y0:y1, :, :] = arr[y0:y1, :, :] * 0.28 + np.array([28.0, 26.0, 22.0], dtype=np.float32) * 0.72
        # Simulated bright text line inside banner
        ty0, ty1 = y0 + max(2, (y1 - y0) // 3), y1 - max(2, (y1 - y0) // 3)
        arr[ty0:ty1, int(0.15 * w) : int(0.85 * w) : 3, :] = np.array([225, 205, 145], dtype=np.float32)
        return np.clip(arr, 0, 255).astype(np.uint8)
    return np.asarray(im, dtype=np.uint8)


def build_datasets(repo: Path, model_zip: Path, work_dir: Path, record_sink=None):
    """Original labels; optional sink receives unresized records before augmentation.

    The multiscale trainer uses this to avoid enlarging already-downsampled 96px
    tensors. With no sink the historical training/evaluation path is unchanged.
    """
    rng = np.random.default_rng(20261206)
    train_records = []
    eval_records = []

    def add_rec(target_list, rgb: np.ndarray, scene: str, flags: dict, boxes: list, tag: str, n_jitter: int = 0):
        if record_sink is not None:
            record_sink(target_list is train_records, rgb, scene, flags, boxes, tag)
            return
        inp = prepare_input(rgb)
        sid, fv, fm, bt, bm = encode_targets(scene, flags, boxes)
        target_list.append((inp, sid, fv, fm, bt, bm, tag))
        for _ in range(n_jitter):
            gain = np.float32(rng.uniform(0.88, 1.12))
            bias = np.float32(rng.uniform(-0.04, 0.04))
            aug_inp = inp.copy()
            aug_inp[:, :, :3] = np.clip(aug_inp[:, :, :3] * gain + bias, 0.0, 1.0)
            target_list.append((aug_inp, sid, fv, fm, bt, bm, tag + "_aug"))

    # --- A. 01.12 Индекс_96_снимков.json (1080x2340, TRAIN) ---
    idx96 = json.loads((repo / "helper_data/scans/Индекс_96_снимков.json").read_text())
    banner_96 = {52, 55, 58}  # Visually verified top announcement banner!
    excl_heroes = {"Марлена", "Даскал", "Синтия", "Анни"}
    for entry in idx96:
        n_num = entry["n"]
        with zipfile.ZipFile(repo / entry["archive"]) as zf:
            rgb = np.asarray(Image.open(io.BytesIO(zf.read(entry["file"]))).convert("RGB"), dtype=np.uint8)
        top_ban = 1.0 if n_num in banner_96 else 0.0
        if n_num == 1:
            add_rec(train_records, rgb, "WORLD_MAP", {}, [("nav_hero_button", [0.0, 0.899, 0.242, 0.999])], f"idx96_{n_num}", n_jitter=5)
        elif n_num in (2, 10, 12):
            add_rec(train_records, rgb, "UNKNOWN", {}, [], f"idx96_{n_num}", n_jitter=3)
        elif n_num in (3, 4, 5, 6, 7):
            # Hero list screens on 1080x2340
            all_act = 1.0 if n_num == 3 else 0.0
            add_rec(
                train_records,
                rgb,
                "HERO_LIST",
                {"list_all_tab_active": all_act},
                [("list_all_tab", [0.033, 0.129, 0.253, 0.179]), ("danger_bottom_spend_btn", [0.33, 0.91, 0.67, 0.97])],
                f"idx96_{n_num}",
                n_jitter=4,
            )
        elif "hero_observation" in entry:
            hname = entry["hero_observation"]["name_on_screen"]
            bxs = hero_card_boxes(is_16_9=False, has_excl=(hname in excl_heroes), is_locked=False)
            add_rec(train_records, rgb, "HERO_CARD_STATS", {"overlay_top_banner": top_ban}, bxs, f"idx96_{n_num}", n_jitter=1)
            # Synthesize overlay safety examples on personal cards
            if rng.random() < 0.35:
                ov_rgb = synthesize_overlays(rgb, rng, "helper_pill" if rng.random() < 0.5 else "system_volume")
                add_rec(train_records, ov_rgb, "HERO_CARD_STATS", {"overlay_system_or_helper": 1.0, "overlay_top_banner": top_ban}, bxs, f"idx96_ov_{n_num}")
            if top_ban < 0.5 and rng.random() < 0.25:
                tb_rgb = synthesize_overlays(rgb, rng, "top_banner")
                add_rec(train_records, tb_rgb, "HERO_CARD_STATS", {"overlay_top_banner": 1.0}, bxs, f"idx96_tb_{n_num}")
        elif n_num in (91, 92, 93, 94, 95, 96):
            bxs = hero_card_boxes(is_16_9=False, has_excl=False, is_locked=True)
            add_rec(train_records, rgb, "HERO_CARD_LOCKED", {}, bxs, f"idx96_lock_{n_num}", n_jitter=4)

    # --- B. model_zip train screens (TRAIN) & test screens (HOLDOUT) ---
    with zipfile.ZipFile(model_zip) as mz:
        city_rgb = np.asarray(Image.open(io.BytesIO(mz.read("hero_detector/train.jpg"))).convert("RGB"), dtype=np.uint8)
        add_rec(train_records, city_rgb, "CITY", {}, [("nav_hero_button", [0.0, 0.899, 0.242, 0.999])], "mz_city", n_jitter=8)
        add_rec(
            train_records,
            synthesize_overlays(city_rgb, rng, "helper_pill"),
            "CITY",
            {"overlay_system_or_helper": 1.0},
            [("nav_hero_button", [0.0, 0.899, 0.242, 0.999])],
            "mz_city_ov",
            n_jitter=3,
        )

        for fn, active in [
            ("heroes_tabs/train_all.jpg", 1.0),
            ("heroes_tabs/train_bow.jpg", 0.0),
            ("heroes_tabs/train_shield.jpg", 0.0),
            ("heroes_tabs/train_magic.jpg", 0.0),
        ]:
            rgb = np.asarray(Image.open(io.BytesIO(mz.read(fn))).convert("RGB"), dtype=np.uint8)
            add_rec(
                train_records,
                rgb,
                "HERO_LIST",
                {"list_all_tab_active": active},
                [("list_all_tab", [0.033, 0.129, 0.253, 0.179]), ("danger_bottom_spend_btn", [0.33, 0.91, 0.67, 0.97])],
                f"mz_{Path(fn).stem}",
                n_jitter=5,
            )

        # Holdout from model_zip
        map_test = np.asarray(Image.open(io.BytesIO(mz.read("hero_detector/test_map.jpg"))).convert("RGB"), dtype=np.uint8)
        add_rec(eval_records, map_test, "WORLD_MAP", {}, [("nav_hero_button", [0.0, 0.899, 0.242, 0.999])], "holdout_test_map")
        for fn in ("heroes_tabs/test_bow.jpg", "heroes_tabs/test_scrolled.jpg"):
            rgb = np.asarray(Image.open(io.BytesIO(mz.read(fn))).convert("RGB"), dtype=np.uint8)
            add_rec(
                eval_records,
                rgb,
                "HERO_LIST",
                {"list_all_tab_active": 0.0},
                [("list_all_tab", [0.033, 0.129, 0.253, 0.179]), ("danger_bottom_spend_btn", [0.33, 0.91, 0.67, 0.97])],
                f"holdout_{Path(fn).stem}",
            )

    # --- C. 01.12 Equipment Dialogs (screens_20261201_233723_f8a1fca1.zip, 1080x2340, TRAIN) ---
    # Visually verified in route_frames_overview.jpg: EQ/00..08 = outer UR gear (even=Улучшить, odd=Повысить), EQ/09..12 = inner stats!
    with zipfile.ZipFile(repo / "helper_data/scans/screens_20261201_233723_f8a1fca1.zip") as zf:
        eq_imgs = sorted(n for n in zf.namelist() if n.endswith((".png", ".jpg")))
        # Exact visual mapping from route_frames_overview.jpg:
        # 0: upgrade, 1: promote(with top banner), 2: upgrade, 3: promote, 4: upgrade, 5: promote, 6: upgrade, 7: promote, 8: upgrade, 9..12: inner stats
        for i, n in enumerate(eq_imgs):
            rgb = np.asarray(Image.open(io.BytesIO(zf.read(n))).convert("RGB"), dtype=np.uint8)
            if i >= 9:
                add_rec(
                    train_records,
                    rgb,
                    "EQUIPMENT_DIALOG",
                    {"equip_inner_stats_open": 1.0},
                    equip_dialog_boxes(is_16_9=False, inner_open=True),
                    f"eq01_{i:02d}",
                    n_jitter=6,
                )
            else:
                prom = 1.0 if (i % 2 == 1) else 0.0
                add_rec(
                    train_records,
                    rgb,
                    "EQUIPMENT_DIALOG",
                    {"equip_inner_stats_open": 0.0, "equip_promote_tab_active": prom},
                    equip_dialog_boxes(is_16_9=False, inner_open=False, has_upper_tabs=True),
                    f"eq01_{i:02d}",
                    n_jitter=4,
                )

    # --- D. 02.12 Crow Drone Negatives + Marlena/Daskal 720x1560 (TRAIN) ---
    with zipfile.ZipFile(repo / "helper_data/scans/screens_20261202_200934_14d173af.zip") as zf:
        for i, n in enumerate(sorted(x for x in zf.namelist() if x.endswith(".jpg"))[::4]):
            rgb = np.asarray(Image.open(io.BytesIO(zf.read(n))).convert("RGB"), dtype=np.uint8)
            add_rec(train_records, rgb, "UNKNOWN", {}, [], f"crow_{i:02d}", n_jitter=1)

    with zipfile.ZipFile(repo / "helper_data/scans/screens_20261202_202431_f6475ca7.zip") as zf:
        aw_name = [x for x in zf.namelist() if "marlena_awaken" in x][0]
        aw_rgb = np.asarray(Image.open(io.BytesIO(zf.read(aw_name))).convert("RGB"), dtype=np.uint8)
        add_rec(
            train_records,
            aw_rgb,
            "HERO_CARD_AWAKEN",
            {},
            [("stats_chart_button", [0.898, 0.064, 0.974, 0.099]), ("danger_bottom_spend_btn", [0.18, 0.84, 0.82, 0.91])],
            "m02_awaken",
            n_jitter=5,
        )
        # Hero stats dialog screens from Claire 01.12 (screens_20261201_151821_9c473553.zip, 1080x2340)
    with zipfile.ZipFile(repo / "helper_data/scans/screens_20261201_151821_9c473553.zip") as zf:
        for i, n in enumerate(sorted(x for x in zf.namelist() if x.endswith(".png"))):
            rgb = np.asarray(Image.open(io.BytesIO(zf.read(n))).convert("RGB"), dtype=np.uint8)
            add_rec(
                train_records,
                rgb,
                "HERO_STATS_DIALOG",
                {},
                [("dialog_close_x", [0.890, 0.236, 0.954, 0.265])],
                f"claire_diag_{i:02d}",
                n_jitter=2,
            )

    # --- E. 03.12 Videos (720x1280 BlueStacks & 720x1552 Phone, TRAIN) ---
    v_dec03 = work_dir / "videos_dec03"
    # 1) 2643 (720x1280): 001=HERO_LIST(toast), 004..018=EQUIPMENT_DIALOG
    d2643 = v_dec03 / "lesson_heroes_1796302742643_34bd771d"
    if d2643.is_dir():
        rgb001 = np.asarray(Image.open(d2643 / "001.jpg").convert("RGB"), dtype=np.uint8)
        add_rec(
            train_records,
            rgb001,
            "HERO_LIST",
            {"list_all_tab_active": 1.0, "overlay_system_or_helper": 1.0},
            [("list_all_tab", [0.033, 0.068, 0.253, 0.125]), ("danger_bottom_spend_btn", [0.33, 0.89, 0.67, 0.96])],
            "v2643_001",
            n_jitter=5,
        )
        for fn, prom in [("005.jpg", 0.0), ("009.jpg", 1.0), ("013.jpg", 0.0), ("017.jpg", 1.0)]:
            rgb = np.asarray(Image.open(d2643 / fn).convert("RGB"), dtype=np.uint8)
            add_rec(
                train_records,
                rgb,
                "EQUIPMENT_DIALOG",
                {"equip_inner_stats_open": 0.0, "equip_promote_tab_active": prom},
                equip_dialog_boxes(is_16_9=True, inner_open=False, has_upper_tabs=True),
                f"v2643_{fn[:3]}",
                n_jitter=5,
            )

    # 2) 8520 (720x1280): 001=notification overlay on card, 003..007=clean 16:9 card, 009..021=HERO_STATS_DIALOG
    d8520 = v_dec03 / "lesson_heroes_1796302798520_8ebc709d"
    if d8520.is_dir():
        rgb_ov = np.asarray(Image.open(d8520 / "001.jpg").convert("RGB"), dtype=np.uint8)
        add_rec(train_records, rgb_ov, "HERO_CARD_STATS", {"overlay_system_or_helper": 1.0}, hero_card_boxes(True, True, False), "v8520_ov", n_jitter=4)
        for fn in ("003.jpg", "005.jpg", "007.jpg"):
            if (d8520 / fn).is_file():
                rgb_c = np.asarray(Image.open(d8520 / fn).convert("RGB"), dtype=np.uint8)
                add_rec(train_records, rgb_c, "HERO_CARD_STATS", {}, hero_card_boxes(True, True, False), f"v8520_card_{fn[:3]}", n_jitter=3)
                add_rec(
                    train_records,
                    synthesize_overlays(rgb_c, rng, "helper_pill"),
                    "HERO_CARD_STATS",
                    {"overlay_system_or_helper": 1.0},
                    hero_card_boxes(True, True, False),
                    f"v8520_pill_{fn[:3]}",
                    n_jitter=2,
                )
        for fn in ("009.jpg", "013.jpg", "017.jpg", "021.jpg"):
            rgb = np.asarray(Image.open(d8520 / fn).convert("RGB"), dtype=np.uint8)
            add_rec(train_records, rgb, "HERO_STATS_DIALOG", {}, [("dialog_close_x", [0.892, 0.145, 0.954, 0.182])], f"v8520_{fn[:3]}", n_jitter=4)

    # 3) 2597 (720x1280): clean cards (001,005,010,013) + STAT_POPUP + STARS
    d2597 = v_dec03 / "lesson_heroes_1796302842597_471a6df7"
    if d2597.is_dir():
        for fn, has_t in [("001.jpg", 1.0), ("005.jpg", 1.0), ("010.jpg", 0.0), ("013.jpg", 0.0)]:
            if (d2597 / fn).is_file():
                rgb_c = np.asarray(Image.open(d2597 / fn).convert("RGB"), dtype=np.uint8)
                add_rec(
                    train_records,
                    rgb_c,
                    "HERO_CARD_STATS",
                    {"overlay_system_or_helper": has_t},
                    hero_card_boxes(True, True, False),
                    f"v2597_card_{fn[:3]}",
                    n_jitter=2,
                )
        popup_specs = [
            ("002.jpg", [0.015, 0.275, 0.545, 0.640], 1.0),
            ("003.jpg", [0.015, 0.275, 0.545, 0.640], 1.0),
            ("006.jpg", [0.350, 0.320, 0.880, 0.640], 1.0),
            ("007.jpg", [0.350, 0.320, 0.880, 0.640], 0.0),
            ("008.jpg", [0.460, 0.435, 0.985, 0.640], 0.0),
            ("009.jpg", [0.120, 0.275, 0.650, 0.640], 0.0),
        ]
        for fn, pbox, has_toast in popup_specs:
            rgb = np.asarray(Image.open(d2597 / fn).convert("RGB"), dtype=np.uint8)
            add_rec(
                train_records,
                rgb,
                "STAT_POPUP",
                {"overlay_system_or_helper": has_toast},
                [("stat_popup_box", pbox), ("danger_bm_zone", [0.314, 0.536, 0.697, 0.580])],
                f"v2597_{fn[:3]}",
                n_jitter=4,
            )
            h1280, w720 = rgb.shape[:2]
            pad_top, pad_bot = 140, 140
            tall = np.zeros((h1280 + pad_top + pad_bot, w720, 3), dtype=np.uint8)
            tall[:pad_top] = rgb[0:1]
            tall[pad_top : pad_top + h1280] = rgb
            tall[pad_top + h1280 :] = rgb[-1:]
            H_new = float(tall.shape[0])
            pbox_tall = [pbox[0], (pad_top + pbox[1] * h1280) / H_new, pbox[2], (pad_top + pbox[3] * h1280) / H_new]
            add_rec(
                train_records,
                tall,
                "STAT_POPUP",
                {"overlay_system_or_helper": has_toast},
                [("stat_popup_box", pbox_tall)],
                f"v2597_tall_{fn[:3]}",
                n_jitter=3,
            )

        for fn in ("016.jpg", "018.jpg", "021.jpg"):
            rgb = np.asarray(Image.open(d2597 / fn).convert("RGB"), dtype=np.uint8)
            add_rec(
                train_records,
                rgb,
                "HERO_CARD_STARS",
                {},
                [("stats_chart_button", [0.900, 0.011, 0.975, 0.053]), ("danger_bottom_spend_btn", [0.31, 0.84, 0.69, 0.91])],
                f"v2597_stars_{fn[:3]}",
                n_jitter=5,
            )

    # 4) 9671 (720x1280): SKILL (002..014) & AWAKEN (017..029)
    d9671 = v_dec03 / "lesson_heroes_1796302949671_5b1e28d7"
    if d9671.is_dir():
        for fn in ("003.jpg", "006.jpg", "009.jpg", "013.jpg"):
            rgb = np.asarray(Image.open(d9671 / fn).convert("RGB"), dtype=np.uint8)
            add_rec(
                train_records,
                rgb,
                "HERO_CARD_SKILL",
                {},
                [("stats_chart_button", [0.900, 0.011, 0.975, 0.053]), ("danger_bottom_spend_btn", [0.31, 0.84, 0.69, 0.91])],
                f"v9671_skill_{fn[:3]}",
                n_jitter=5,
            )
        for fn in ("017.jpg", "021.jpg", "029.jpg"):
            rgb = np.asarray(Image.open(d9671 / fn).convert("RGB"), dtype=np.uint8)
            add_rec(
                train_records,
                rgb,
                "HERO_CARD_AWAKEN",
                {},
                [("stats_chart_button", [0.900, 0.011, 0.975, 0.053]), ("danger_bottom_spend_btn", [0.18, 0.83, 0.82, 0.91])],
                f"v9671_awk_{fn[:3]}",
                n_jitter=5,
            )

    # 5) 6169 & 3280 (720x1280): LOCKED cards, HERO_LIST, EXCLUSIVE_WEAPON_DIALOG
    d6169 = v_dec03 / "lesson_heroes_1796303036169_49da95b0"
    if d6169.is_dir():
        for fn in ("001.jpg", "005.jpg", "009.jpg", "013.jpg", "017.jpg"):
            rgb = np.asarray(Image.open(d6169 / fn).convert("RGB"), dtype=np.uint8)
            add_rec(train_records, rgb, "HERO_CARD_STATS", {}, hero_card_boxes(True, fn == "001.jpg", False), f"v6169_{fn[:3]}", n_jitter=3)
            add_rec(
                train_records,
                synthesize_overlays(rgb, rng, "helper_pill"),
                "HERO_CARD_STATS",
                {"overlay_system_or_helper": 1.0},
                hero_card_boxes(True, fn == "001.jpg", False),
                f"v6169_pill_{fn[:3]}",
                n_jitter=3,
            )
        for fn in ("021.jpg", "025.jpg", "029.jpg"):
            rgb = np.asarray(Image.open(d6169 / fn).convert("RGB"), dtype=np.uint8)
            add_rec(train_records, rgb, "HERO_CARD_LOCKED", {}, hero_card_boxes(True, False, True), f"v6169_lock_{fn[:3]}", n_jitter=5)

    d3280 = v_dec03 / "lesson_heroes_1796303113280_08e6318b"
    if d3280.is_dir():
        rgb_list = np.asarray(Image.open(d3280 / "006.jpg").convert("RGB"), dtype=np.uint8)
        add_rec(
            train_records,
            rgb_list,
            "HERO_LIST",
            {"list_all_tab_active": 1.0},
            [("list_all_tab", [0.033, 0.068, 0.253, 0.125]), ("danger_bottom_spend_btn", [0.33, 0.89, 0.67, 0.96])],
            "v3280_list",
            n_jitter=5,
        )
        if (d3280 / "009.jpg").is_file():
            rgb_dk = np.asarray(Image.open(d3280 / "009.jpg").convert("RGB"), dtype=np.uint8)
            add_rec(train_records, rgb_dk, "HERO_CARD_STATS", {}, hero_card_boxes(True, True, False), "v3280_daskal", n_jitter=4)
            add_rec(
                train_records,
                synthesize_overlays(rgb_dk, rng, "helper_pill"),
                "HERO_CARD_STATS",
                {"overlay_system_or_helper": 1.0},
                hero_card_boxes(True, True, False),
                "v3280_daskal_pill",
                n_jitter=4,
            )
        for fn in ("013.jpg", "015.jpg", "017.jpg", "019.jpg"):
            if (d3280 / fn).is_file():
                rgb = np.asarray(Image.open(d3280 / fn).convert("RGB"), dtype=np.uint8)
                add_rec(
                    train_records,
                    rgb,
                    "EXCLUSIVE_WEAPON_DIALOG",
                    {},
                    [("dialog_close_x", [0.890, 0.138, 0.955, 0.180]), ("danger_bottom_spend_btn", [0.12, 0.78, 0.88, 0.86])],
                    f"v3280_excl_{fn[:3]}",
                    n_jitter=7,
                )

    # 6) 8335 & 3710 (720x1552 Phone, 03.12, TRAIN): CITY, WORLD_MAP, LOADING(UNKNOWN), HERO_LIST active & inactive!
    d8335 = v_dec03 / "lesson_heroes_1796308118335_46097024"
    if d8335.is_dir():
        for fn in ("001.jpg", "009.jpg", "010.jpg"):
            rgb = np.asarray(Image.open(d8335 / fn).convert("RGB"), dtype=np.uint8)
            add_rec(train_records, rgb, "CITY", {}, [("nav_hero_button", [0.0, 0.899, 0.242, 0.999])], f"v8335_city_{fn[:3]}", n_jitter=5)
            c16 = np.asarray(Image.fromarray(rgb).resize((720, 1280), Image.Resampling.BILINEAR), dtype=np.uint8)
            add_rec(
                train_records,
                synthesize_overlays(c16, rng, "helper_pill"),
                "CITY",
                {"overlay_system_or_helper": 1.0},
                [("nav_hero_button", [0.0, 0.898, 0.242, 0.998])],
                f"v8335_city16_{fn[:3]}",
                n_jitter=4,
            )
        rgb_load = np.asarray(Image.open(d8335 / "013.jpg").convert("RGB"), dtype=np.uint8)
        add_rec(train_records, rgb_load, "UNKNOWN", {}, [], "v8335_loading", n_jitter=5)
        for fn in ("015.jpg", "016.jpg", "017.jpg", "018.jpg", "019.jpg"):
            if (d8335 / fn).is_file():
                rgb = np.asarray(Image.open(d8335 / fn).convert("RGB"), dtype=np.uint8)
                add_rec(train_records, rgb, "WORLD_MAP", {}, [("nav_hero_button", [0.0, 0.899, 0.242, 0.999])], f"v8335_map_{fn[:3]}", n_jitter=6)

    d3710 = v_dec03 / "lesson_heroes_1796310163710_e34f07ca"
    if d3710.is_dir():
        add_rec(
            train_records,
            np.asarray(Image.open(d3710 / "001.jpg").convert("RGB"), dtype=np.uint8),
            "CITY",
            {},
            [("nav_hero_button", [0.0, 0.899, 0.242, 0.999])],
            "v3710_city",
            n_jitter=4,
        )
        for fn, act in [("002.jpg", 1.0), ("003.jpg", 1.0), ("005.jpg", 0.0), ("008.jpg", 0.0), ("010.jpg", 0.0), ("017.jpg", 0.0), ("021.jpg", 0.0)]:
            rgb = np.asarray(Image.open(d3710 / fn).convert("RGB"), dtype=np.uint8)
            add_rec(
                train_records,
                rgb,
                "HERO_LIST",
                {"list_all_tab_active": act},
                [("list_all_tab", [0.033, 0.129, 0.253, 0.179]), ("danger_bottom_spend_btn", [0.33, 0.91, 0.67, 0.97])],
                f"v3710_list_{fn[:3]}",
                n_jitter=3,
            )

    # Error modal training synthesis (matching real ErrorPlate over city, map, list, and hero cards)
    err_bases = []
    if d8335.is_dir():
        err_bases.append(np.asarray(Image.open(d8335 / "001.jpg").convert("RGB"), dtype=np.uint8))
        err_bases.append(np.asarray(Image.open(d8335 / "017.jpg").convert("RGB"), dtype=np.uint8))
    for base_rec_idx in range(0, min(35, len(idx96)), 5):
        e = idx96[base_rec_idx]
        with zipfile.ZipFile(repo / e["archive"]) as zf:
            err_bases.append(np.asarray(Image.open(io.BytesIO(zf.read(e["file"]))).convert("RGB"), dtype=np.uint8))
    for k_idx, rgb in enumerate(err_bases):
        for target_sz in [(rgb.shape[1], rgb.shape[0]), (720, 1280)]:
            im_bg = Image.fromarray((rgb.astype(np.float32) * rng.uniform(0.35, 0.55)).astype(np.uint8)).resize(target_sz, Image.Resampling.BILINEAR)
            w_o, h_o = im_bg.size
            d = ImageDraw.Draw(im_bg)
            # Centered full-width white/grey game notification modal (x in 0.04..0.96, y in 0.34..0.63)
            x0, y0, x1, y1 = int(0.04 * w_o), int(0.34 * h_o), int(0.96 * w_o), int(0.63 * h_o)
            d.rounded_rectangle((x0, y0, x1, y1), radius=14, fill=(235, 238, 243))
            d.rectangle((x0, y0, x1, y0 + int(0.055 * h_o)), fill=(52, 70, 94))
            d.rounded_rectangle((int(0.32 * w_o), int(0.54 * h_o), int(0.68 * w_o), int(0.60 * h_o)), radius=10, fill=(242, 162, 56))
            if rng.random() < 0.5:
                # Optional bottom Android toast
                d.rounded_rectangle((int(0.18 * w_o), int(0.88 * h_o), int(0.82 * w_o), int(0.95 * h_o)), radius=16, fill=(240, 242, 245))
            add_rec(
                train_records,
                np.asarray(im_bg, dtype=np.uint8),
                "UNKNOWN",
                {"overlay_error_modal": 1.0},
                [],
                f"synth_err_{k_idx}_{target_sz[1]}",
                n_jitter=3,
            )

    # 04.12 00:04 (720x1560): Exclusive weapon dialog on Daskal (POP/06..08) -> split POP/06,07 train, POP/08 holdout?
    # Keep ALL 04.12 & 05.12 strictly in HOLDOUT! Add phone-aspect exclusive weapon to train by padding 3280!
    if d3280.is_dir() and (d3280 / "013.jpg").is_file():
        rgb_ex = np.asarray(Image.open(d3280 / "013.jpg").convert("RGB"), dtype=np.uint8)
        tall = np.zeros((1560, 720, 3), dtype=np.uint8)
        tall[:140] = rgb_ex[0:1]
        tall[140:1420] = rgb_ex
        tall[1420:] = rgb_ex[-1:]
        add_rec(
            train_records,
            tall,
            "EXCLUSIVE_WEAPON_DIALOG",
            {},
            [("dialog_close_x", [0.890, (140 + 0.138 * 1280) / 1560, 0.955, (140 + 0.180 * 1280) / 1560]), ("danger_bottom_spend_btn", [0.12, 0.77, 0.88, 0.85])],
            "v3280_excl_tall",
            n_jitter=8,
        )

    # Also add phone-aspect STARS & SKILL from 01.12 Индекс_96_снимков (e.g. #009=stars, #011=stars, #013=skill, #014=awaken, #016=stars, #017=skill)
    stars_96 = [9, 16, 19, 23, 26, 29, 33, 37, 40, 44, 50]
    skill_96 = [13, 17, 20, 24, 27, 30, 34, 38, 41, 45, 51]
    awaken_96 = [14, 21, 31, 35]
    for n_num in stars_96:
        e = idx96[n_num - 1]
        with zipfile.ZipFile(repo / e["archive"]) as zf:
            rgb = np.asarray(Image.open(io.BytesIO(zf.read(e["file"]))).convert("RGB"), dtype=np.uint8)
        add_rec(train_records, rgb, "HERO_CARD_STARS", {}, [("stats_chart_button", [0.898, 0.064, 0.974, 0.099]), ("danger_bottom_spend_btn", [0.31, 0.85, 0.69, 0.91])], f"idx96_stars_{n_num}", n_jitter=2)
    for n_num in skill_96:
        e = idx96[n_num - 1]
        with zipfile.ZipFile(repo / e["archive"]) as zf:
            rgb = np.asarray(Image.open(io.BytesIO(zf.read(e["file"]))).convert("RGB"), dtype=np.uint8)
        add_rec(train_records, rgb, "HERO_CARD_SKILL", {}, [("stats_chart_button", [0.898, 0.064, 0.974, 0.099]), ("danger_bottom_spend_btn", [0.31, 0.85, 0.69, 0.91])], f"idx96_skill_{n_num}", n_jitter=2)
    for n_num in awaken_96:
        e = idx96[n_num - 1]
        with zipfile.ZipFile(repo / e["archive"]) as zf:
            rgb = np.asarray(Image.open(io.BytesIO(zf.read(e["file"]))).convert("RGB"), dtype=np.uint8)
        add_rec(train_records, rgb, "HERO_CARD_AWAKEN", {}, [("stats_chart_button", [0.898, 0.064, 0.974, 0.099]), ("danger_bottom_spend_btn", [0.18, 0.84, 0.82, 0.91])], f"idx96_awk_{n_num}", n_jitter=4)

    # =========================================================================
    # STRICT INDEPENDENT HOLDOUT SET (04.12 & 05.12 ONLY + test_*.jpg above)
    # =========================================================================
    # 1. 05.12 Video 1 & Video 2 (720x1552 Phone)
    v1 = work_dir / "videos_raw/lesson_heroes_1796467326887_cb7cce24"
    v2 = work_dir / "videos_raw/lesson_heroes_1796467354920_7e419cfc"
    if v1.is_dir():
        add_rec(eval_records, np.asarray(Image.open(v1 / "001.jpg").convert("RGB"), dtype=np.uint8), "WORLD_MAP", {}, [("nav_hero_button", [0.0, 0.899, 0.242, 0.999])], "v1_map")
        add_rec(eval_records, np.asarray(Image.open(v1 / "003.jpg").convert("RGB"), dtype=np.uint8), "HERO_LIST", {"list_all_tab_active": 1.0}, [("list_all_tab", [0.033, 0.129, 0.253, 0.179])], "v1_list")
        add_rec(eval_records, np.asarray(Image.open(v1 / "007.jpg").convert("RGB"), dtype=np.uint8), "HERO_CARD_STATS", {}, hero_card_boxes(False, True, False), "v1_sintiya")
        add_rec(eval_records, np.asarray(Image.open(v1 / "009.jpg").convert("RGB"), dtype=np.uint8), "HERO_STATS_DIALOG", {}, [("dialog_close_x", [0.890, 0.236, 0.954, 0.265])], "v1_stats_dlg")
        add_rec(eval_records, np.asarray(Image.open(v1 / "025.jpg").convert("RGB"), dtype=np.uint8), "EQUIPMENT_DIALOG", {"equip_inner_stats_open": 0.0, "equip_promote_tab_active": 0.0}, equip_dialog_boxes(False, False, True), "v1_equip_upg")
    if v2.is_dir():
        add_rec(eval_records, np.asarray(Image.open(v2 / "003.jpg").convert("RGB"), dtype=np.uint8), "EQUIPMENT_DIALOG", {"equip_inner_stats_open": 1.0}, equip_dialog_boxes(False, True), "v2_equip_inner")
        add_rec(eval_records, np.asarray(Image.open(v2 / "007.jpg").convert("RGB"), dtype=np.uint8), "EQUIPMENT_DIALOG", {"equip_inner_stats_open": 0.0, "equip_promote_tab_active": 1.0}, equip_dialog_boxes(False, False, True), "v2_equip_prom")
        add_rec(eval_records, np.asarray(Image.open(v2 / "015.jpg").convert("RGB"), dtype=np.uint8), "HERO_CARD_STATS", {}, hero_card_boxes(False, True, False), "v2_marlena")
        add_rec(eval_records, np.asarray(Image.open(v2 / "023.jpg").convert("RGB"), dtype=np.uint8), "HERO_STATS_DIALOG", {}, [("dialog_close_x", [0.890, 0.236, 0.954, 0.265])], "v2_marlena_dlg")

    # 2. 04.12 BlueStacks 720x1280 & 360x640 (screens_20261204_171016_ac3d53a4.zip)
    with zipfile.ZipFile(repo / "helper_data/scans/screens_20261204_171016_ac3d53a4.zip") as zf:
        add_rec(
            eval_records,
            np.asarray(Image.open(io.BytesIO(zf.read("screens/step_1796378689327_1.jpg"))).convert("RGB"), dtype=np.uint8),
            "CITY",
            {"overlay_system_or_helper": 1.0},
            [("nav_hero_button", [0.0, 0.898, 0.242, 0.998])],
            "bs04_city_ov",
        )
        add_rec(
            eval_records,
            np.asarray(Image.open(io.BytesIO(zf.read("screens/step_1796378715472_3.jpg"))).convert("RGB"), dtype=np.uint8),
            "HERO_CARD_STATS",
            {"overlay_system_or_helper": 1.0},
            hero_card_boxes(True, True, False),
            "bs04_daskal_ov",
        )
        add_rec(
            eval_records,
            np.asarray(Image.open(io.BytesIO(zf.read("screens/step_1796378960398_32.jpg"))).convert("RGB"), dtype=np.uint8),
            "HERO_CARD_LOCKED",
            {"overlay_system_or_helper": 1.0},
            hero_card_boxes(True, False, True),
            "bs04_nikol_locked",
        )
        add_rec(
            eval_records,
            np.asarray(Image.open(io.BytesIO(zf.read("screens/heroes_sweep_tl_unknown_1796378717265_13745855.jpg"))).convert("RGB"), dtype=np.uint8),
            "EQUIPMENT_DIALOG",
            {"equip_inner_stats_open": 0.0, "equip_promote_tab_active": 0.0},
            equip_dialog_boxes(True, False, True),
            "bs04_equip_ur",
        )
        add_rec(
            eval_records,
            np.asarray(Image.open(io.BytesIO(zf.read("screens/heroes_sweep_br_unknown_1796378781752_325a8314.jpg"))).convert("RGB"), dtype=np.uint8),
            "EQUIPMENT_DIALOG",
            {"equip_inner_stats_open": 0.0},
            equip_dialog_boxes(True, False, False),
            "bs04_equip_ssr",
        )

    # 3. 04.12 Exclusive weapon dialog & Awaken (screens_20261204_000423_c51712bd.zip, 720x1560)
    with zipfile.ZipFile(repo / "helper_data/scans/screens_20261204_000423_c51712bd.zip") as zf:
        c5_imgs = sorted(x for x in zf.namelist() if x.endswith(".jpg"))
        # POP/00=Anni awaken, POP/06=Daskal excl weapon dialog
        add_rec(eval_records, np.asarray(Image.open(io.BytesIO(zf.read(c5_imgs[0]))).convert("RGB"), dtype=np.uint8), "HERO_CARD_AWAKEN", {}, [("stats_chart_button", [0.898, 0.064, 0.974, 0.099])], "ph04_awaken")
        add_rec(eval_records, np.asarray(Image.open(io.BytesIO(zf.read(c5_imgs[6]))).convert("RGB"), dtype=np.uint8), "EXCLUSIVE_WEAPON_DIALOG", {}, [("dialog_close_x", [0.890, 0.215, 0.955, 0.250])], "ph04_excl_dlg")

    # 4. 04.12 Real game error modal (screens_20261204_080230_b4d7e4ce.zip, 720x1280)
    with zipfile.ZipFile(repo / "helper_data/scans/screens_20261204_080230_b4d7e4ce.zip") as zf:
        err_rgb = np.asarray(Image.open(io.BytesIO(zf.read("screens/lesson_oshibki_118d_1796346144638_8913b48e.jpg"))).convert("RGB"), dtype=np.uint8)
        add_rec(eval_records, err_rgb, "UNKNOWN", {"overlay_error_modal": 1.0}, [], "bs04_error_modal")

    # 5. 05.12 phone sweep (screens_20261205_165457_2a2694c0.zip, 720x1560: stars, skill, awaken, equip)
    with zipfile.ZipFile(repo / "helper_data/scans/screens_20261205_165457_2a2694c0.zip") as zf:
        add_rec(eval_records, np.asarray(Image.open(io.BytesIO(zf.read("screens/heroes_sweep_stars_marlena_1796464478923_846ecf70.jpg"))).convert("RGB"), dtype=np.uint8), "HERO_CARD_STARS", {}, [("stats_chart_button", [0.898, 0.064, 0.974, 0.099])], "ph05_stars")
        add_rec(eval_records, np.asarray(Image.open(io.BytesIO(zf.read("screens/heroes_sweep_skill_marlena_1796464480661_1355367c.jpg"))).convert("RGB"), dtype=np.uint8), "HERO_CARD_SKILL", {}, [("stats_chart_button", [0.898, 0.064, 0.974, 0.099])], "ph05_skill")
        add_rec(eval_records, np.asarray(Image.open(io.BytesIO(zf.read("screens/heroes_sweep_awaken_marlena_1796464482399_1f155944.jpg"))).convert("RGB"), dtype=np.uint8), "HERO_CARD_AWAKEN", {}, [("stats_chart_button", [0.898, 0.064, 0.974, 0.099])], "ph05_awaken")

    return train_records, eval_records


def pack_records(records):
    X = np.stack([r[0] for r in records], axis=0).astype(np.float32)
    ys = np.array([r[1] for r in records], dtype=np.int32)
    yf = np.stack([r[2] for r in records], axis=0).astype(np.float32)
    yfm = np.stack([r[3] for r in records], axis=0).astype(np.float32)
    yb = np.stack([r[4] for r in records], axis=0).astype(np.float32)
    ybm = np.stack([r[5] for r in records], axis=0).astype(np.float32)
    tags = [r[6] for r in records]
    return X, ys, yf, yfm, yb, ybm, tags


def init_params(key):
    keys = jax.random.split(key, 7)
    def conv_init(k, kh, kw, ic, oc):
        scale = np.sqrt(2.0 / (kh * kw * ic))
        return {
            "w": jax.random.normal(k, (kh, kw, ic, oc), dtype=jnp.float32) * scale,
            "gamma": jnp.ones((oc,), dtype=jnp.float32),
            "beta": jnp.zeros((oc,), dtype=jnp.float32),
        }
    params = {
        "c1": conv_init(keys[0], 3, 3, 5, 24),
        "c2": conv_init(keys[1], 3, 3, 24, 36),
        "c3": conv_init(keys[2], 3, 3, 36, 48),
        "c4": conv_init(keys[3], 3, 3, 48, 64),
        "head_a1": {
            "w": jax.random.normal(keys[4], (256, 80), dtype=jnp.float32) * np.sqrt(2.0 / 256),
            "b": jnp.zeros((80,), dtype=jnp.float32),
        },
        "head_a2": {
            "w": jax.random.normal(keys[5], (80, NUM_SCENES + NUM_FLAGS), dtype=jnp.float32) * 0.08,
            "b": jnp.zeros((NUM_SCENES + NUM_FLAGS,), dtype=jnp.float32),
        },
        "head_b": {
            "w": jax.random.normal(keys[6], (1, 1, 64, NUM_BOXES * 5), dtype=jnp.float32) * 0.08,
            "b": jnp.array([-3.0, 0.0, 0.0, -1.5, -1.5] * NUM_BOXES, dtype=jnp.float32),
        },
    }
    bn_state = {
        f"c{i}": {
            "mean": jnp.zeros((ch,), dtype=jnp.float32),
            "var": jnp.ones((ch,), dtype=jnp.float32),
        }
        for i, ch in [(1, 24), (2, 36), (3, 48), (4, 64)]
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

    # h: [B, 16, 12, 64]
    p_all = jnp.mean(h, axis=(1, 2))
    p_top = jnp.mean(h[:, 0:4, :, :], axis=(1, 2))
    p_mid = jnp.mean(h[:, 4:12, :, :], axis=(1, 2))
    p_bot = jnp.mean(h[:, 12:16, :, :], axis=(1, 2))
    feat_a = jnp.concatenate([p_all, p_top, p_mid, p_bot], axis=-1)
    ha = jax.nn.relu(feat_a @ params["head_a1"]["w"] + params["head_a1"]["b"])
    out_a = ha @ params["head_a2"]["w"] + params["head_a2"]["b"]

    dn1 = jax.lax.conv_dimension_numbers(h.shape, params["head_b"]["w"].shape, ("NHWC", "HWIO", "NHWC"))
    out_b = jax.lax.conv_general_dilated(
        h, params["head_b"]["w"], window_strides=(1, 1), padding=((0, 0), (0, 0)), dimension_numbers=dn1
    ) + params["head_b"]["b"]
    out_b = out_b.reshape((h.shape[0], GRID_H, GRID_W, NUM_BOXES, 5))
    return out_a, out_b, new_bn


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
    for name in ("head_a1", "head_a2", "head_b"):
        tensors.append(round_fp16(np.asarray(params[name]["w"])))
        tensors.append(round_fp16(np.asarray(params[name]["b"])))
    return tensors


def infer_quantized_numpy(tensors: list[np.ndarray], rgb_uint8: np.ndarray, box_thresh: float = 0.50) -> dict:
    """Exact float32 inference matching SceneUiCnn.java."""
    if len(tensors) not in (14, 16):
        raise ValueError('Expected legacy14 or spatial-residual16 scene model')
    if len(tensors)==16 and (tensors[14].shape!=(256,) or tensors[15].shape!=(1,)):
        raise ValueError('Invalid system overlay residual head')
    w1, b1, w2, b2, w3, b3, w4, b4, wa1, ba1, wa2, ba2, wb, bb = tensors[:14]
    x = prepare_input(rgb_uint8)
    h = conv2d_nhwc(x, w1.reshape(3, 3, 5, 24), b1, 2, 2, 1, 1, True)
    h = conv2d_nhwc(h, w2.reshape(3, 3, 24, 36), b2, 2, 2, 1, 1, True)
    h = conv2d_nhwc(h, w3.reshape(3, 3, 36, 48), b3, 2, 2, 1, 1, True)
    h = conv2d_nhwc(h, w4.reshape(3, 3, 48, 64), b4, 1, 1, 1, 1, True)

    p_all = h.mean(axis=(0, 1))
    p_top = h[0:4, :, :].mean(axis=(0, 1))
    p_mid = h[4:12, :, :].mean(axis=(0, 1))
    p_bot = h[12:16, :, :].mean(axis=(0, 1))
    feat_a = np.concatenate([p_all, p_top, p_mid, p_bot], axis=0).astype(np.float32)
    ha = np.maximum(feat_a @ wa1.reshape(256, 80) + ba1, np.float32(0.0))
    out_a = (ha @ wa2.reshape(80, NUM_SCENES + NUM_FLAGS) + ba2).astype(np.float32)
    if len(tensors)==16:
        out_a[NUM_SCENES] += np.float32(feat_a @ tensors[14] + tensors[15][0])

    s_logits = out_a[:NUM_SCENES]
    ex = np.exp(s_logits - np.max(s_logits))
    s_probs = (ex / np.sum(ex)).astype(np.float32)
    f_probs = (1.0 / (1.0 + np.exp(-out_a[NUM_SCENES:]))).astype(np.float32)

    grid_raw = conv2d_nhwc(h, wb.reshape(1, 1, 64, NUM_BOXES * 5), bb, 1, 1, 0, 0, False)
    grid = grid_raw.reshape(GRID_H, GRID_W, NUM_BOXES, 5)

    boxes_out = {}
    for cid, cname in enumerate(BOX_NAMES):
        cands = []
        for gy in range(GRID_H):
            for gx in range(GRID_W):
                cell = grid[gy, gx, cid]
                score = float(1.0 / (1.0 + np.exp(-float(cell[0]))))
                if score >= box_thresh:
                    dx = float(1.0 / (1.0 + np.exp(-float(cell[1]))))
                    dy = float(1.0 / (1.0 + np.exp(-float(cell[2]))))
                    bw = float(1.0 / (1.0 + np.exp(-float(cell[3]))))
                    bh = float(1.0 / (1.0 + np.exp(-float(cell[4]))))
                    cx = (gx + dx) / GRID_W
                    cy = (gy + dy) / GRID_H
                    x0 = float(np.clip(cx - 0.5 * bw, 0.0, 1.0))
                    y0 = float(np.clip(cy - 0.5 * bh, 0.0, 1.0))
                    x1 = float(np.clip(cx + 0.5 * bw, 0.0, 1.0))
                    y1 = float(np.clip(cy + 0.5 * bh, 0.0, 1.0))
                    cands.append({"score": round(score, 4), "xyxy": [round(x0, 4), round(y0, 4), round(x1, 4), round(y1, 4)]})
        cands.sort(key=lambda d: -d["score"])
        kept = []
        for c in cands:
            ax0, ay0, ax1, ay1 = c["xyxy"]
            ov = False
            for p in kept:
                bx0, by0, bx1, by1 = p["xyxy"]
                ix = max(0.0, min(ax1, bx1) - max(ax0, bx0))
                iy = max(0.0, min(ay1, by1) - max(ay0, by0))
                inter = ix * iy
                union = (ax1 - ax0) * (ay1 - ay0) + (bx1 - bx0) * (by1 - by0) - inter + 1e-9
                if inter / union >= 0.30:
                    ov = True
                    break
            if not ov:
                kept.append(c)
        if kept:
            boxes_out[cname] = kept

    best_scene = int(np.argmax(s_probs))
    return {
        "scene": SCENE_NAMES[best_scene],
        "scene_index": best_scene,
        "scene_score": float(s_probs[best_scene]),
        "scene_probs": s_probs,
        "flags": {FLAG_NAMES[i]: float(f_probs[i]) for i in range(NUM_FLAGS)},
        "boxes": boxes_out,
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo", type=Path, default=Path("/home/user/-Last-Asylum"))
    ap.add_argument("--model-zip", type=Path, default=Path("/tmp/arena-coding-uploads/model_i_kod_polnyy.txt"))
    ap.add_argument("--work-dir", type=Path, default=Path("/tmp/vision_work"))
    ap.add_argument("--out-bin", type=Path, default=Path("/home/user/-Last-Asylum/asylum_helper_apk/assets/scene_ui_cnn.bin"))
    ap.add_argument("--out-report", type=Path, default=Path("/home/user/-Last-Asylum/scripts/vision_detector/research/scene_ui_cnn_report.json"))
    ap.add_argument("--epochs", type=int, default=42)
    args = ap.parse_args()

    print("Building SceneUiCnn datasets...")
    train_recs, eval_recs = build_datasets(args.repo, args.model_zip, args.work_dir)
    X_tr, ys_tr, yf_tr, yfm_tr, yb_tr, ybm_tr, _ = pack_records(train_recs)
    print(f"Train samples: {len(X_tr)}, Holdout samples: {len(eval_recs)}")

    key = jax.random.PRNGKey(20261207)
    params, bn_state = init_params(key)
    batch_size = 64
    steps_per_epoch = len(X_tr) // batch_size
    total_steps = steps_per_epoch * args.epochs
    sched = optax.cosine_decay_schedule(init_value=3.0e-3, decay_steps=total_steps, alpha=0.02)
    opt = optax.adamw(learning_rate=sched, weight_decay=1.5e-4)
    opt_state = opt.init(params)

    @jax.jit
    def train_step(params, bn_state, opt_state, bx, bys, byf, byfm, byb, bybm):
        def loss_fn(p):
            out_a, out_b, new_bn = forward_train(p, bn_state, bx, is_training=True)
            s_logits = out_a[:, :NUM_SCENES]
            f_logits = out_a[:, NUM_SCENES:]
            loss_scene = jnp.mean(optax.softmax_cross_entropy_with_integer_labels(s_logits, bys))

            bce_f = optax.sigmoid_binary_cross_entropy(f_logits, byf) * byfm
            loss_flags = jnp.sum(bce_f) / jnp.maximum(jnp.sum(byfm), 1.0)

            # FCN Box objectness (pos-weighted focal/BCE) + coordinate L1 on positive cells
            obj_logits = out_b[..., 0]
            obj_tgt = byb[..., 0]
            cls_msk = bybm[:, None, None, :]  # [B, 1, 1, NUM_BOXES]
            pos_weight = jnp.where(obj_tgt > 0.5, 14.0, 1.0)
            bce_obj = optax.sigmoid_binary_cross_entropy(obj_logits, obj_tgt) * pos_weight * cls_msk
            loss_obj = jnp.sum(bce_obj) / jnp.maximum(jnp.sum(cls_msk) * GRID_H * GRID_W, 1.0)

            pred_box = jax.nn.sigmoid(out_b[..., 1:5])
            tgt_box = byb[..., 1:5]
            pos_mask = (obj_tgt > 0.5).astype(jnp.float32)[..., None] * cls_msk[..., None]
            loss_reg = jnp.sum(jnp.abs(pred_box - tgt_box) * pos_mask) / jnp.maximum(jnp.sum(pos_mask), 1.0)

            total = loss_scene + 0.8 * loss_flags + 2.2 * loss_obj + 3.0 * loss_reg
            return total, (new_bn, s_logits)

        (loss, (new_bn, s_logits)), grads = jax.value_and_grad(loss_fn, has_aux=True)(params)
        updates, new_opt = opt.update(grads, opt_state, params)
        new_params = optax.apply_updates(params, updates)
        acc = jnp.mean((jnp.argmax(s_logits, axis=-1) == bys).astype(jnp.float32))
        return new_params, new_bn, new_opt, loss, acc

    rng = np.random.default_rng(77)
    for ep in range(1, args.epochs + 1):
        perm = rng.permutation(len(X_tr))
        losses, accs = [], []
        for s in range(steps_per_epoch):
            idx = perm[s * batch_size : (s + 1) * batch_size]
            params, bn_state, opt_state, lv, av = train_step(
                params, bn_state, opt_state,
                X_tr[idx], ys_tr[idx], yf_tr[idx], yfm_tr[idx], yb_tr[idx], ybm_tr[idx],
            )
            losses.append(float(lv))
            accs.append(float(av))
        if ep in (1, 8, 16, 24, 32, args.epochs):
            print(f"Epoch {ep:02d}/{args.epochs}: loss={np.mean(losses):.4f}, scene_acc={np.mean(accs)*100:.2f}%")

    tensors = export_folded_tensors(params, bn_state)
    raw_bytes, sha256 = pack_fp16_model(MAGIC, tensors)
    unpacked = unpack_fp16_model(raw_bytes, MAGIC)
    args.out_bin.parent.mkdir(parents=True, exist_ok=True)
    args.out_bin.write_bytes(raw_bytes)
    print(f"Saved {args.out_bin} ({len(raw_bytes)} bytes, sha256={sha256})")

    # Evaluate on held-out records using quantized fp16 weights!
    scene_ok = 0
    flag_checks, flag_ok = 0, 0
    box_gt_total, box_hit_total = 0, 0
    per_sample = []

    w1, b1, w2, b2, w3, b3, w4, b4, wa1, ba1, wa2, ba2, wb, bb = unpacked
    for inp, sid, fv, fm, bt, _, tag in eval_recs:
        h = conv2d_nhwc(inp, w1.reshape(3, 3, 5, 24), b1, 2, 2, 1, 1, True)
        h = conv2d_nhwc(h, w2.reshape(3, 3, 24, 36), b2, 2, 2, 1, 1, True)
        h = conv2d_nhwc(h, w3.reshape(3, 3, 36, 48), b3, 2, 2, 1, 1, True)
        h = conv2d_nhwc(h, w4.reshape(3, 3, 48, 64), b4, 1, 1, 1, 1, True)
        feat_a = np.concatenate(
            [h.mean((0, 1)), h[0:4].mean((0, 1)), h[4:12].mean((0, 1)), h[12:16].mean((0, 1))], axis=0
        ).astype(np.float32)
        ha = np.maximum(feat_a @ wa1.reshape(256, 80) + ba1, np.float32(0.0))
        out_a = (ha @ wa2.reshape(80, NUM_SCENES + NUM_FLAGS) + ba2).astype(np.float32)
        s_logits = out_a[:NUM_SCENES]
        ex = np.exp(s_logits - np.max(s_logits))
        s_probs = ex / np.sum(ex)
        pred_s = int(np.argmax(s_probs))
        ok_s = pred_s == sid
        if ok_s:
            scene_ok += 1

        f_probs = 1.0 / (1.0 + np.exp(-out_a[NUM_SCENES:]))
        for fi in range(NUM_FLAGS):
            if fm[fi] > 0.5:
                flag_checks += 1
                if (f_probs[fi] >= 0.5) == (fv[fi] >= 0.5):
                    flag_ok += 1

        grid = conv2d_nhwc(h, wb.reshape(1, 1, 64, NUM_BOXES * 5), bb, 1, 1, 0, 0, False).reshape(GRID_H, GRID_W, NUM_BOXES, 5)
        pos_cells = np.argwhere(bt[..., 0] > 0.5)
        sample_hits = 0
        for gy, gx, cid in pos_cells:
            box_gt_total += 1
            gt_dx, gt_dy, gt_w, gt_h = bt[gy, gx, cid, 1:5]
            gt_cx, gt_cy = (gx + gt_dx) / GRID_W, (gy + gt_dy) / GRID_H
            gx0, gy0, gx1, gy1 = gt_cx - 0.5 * gt_w, gt_cy - 0.5 * gt_h, gt_cx + 0.5 * gt_w, gt_cy + 0.5 * gt_h
            # Check predicted boxes of class cid
            best_iou = 0.0
            for py in range(GRID_H):
                for px in range(GRID_W):
                    c = grid[py, px, cid]
                    sc = 1.0 / (1.0 + np.exp(-float(c[0])))
                    if sc >= 0.45:
                        pdx = 1.0 / (1.0 + np.exp(-float(c[1])))
                        pdy = 1.0 / (1.0 + np.exp(-float(c[2])))
                        pw = 1.0 / (1.0 + np.exp(-float(c[3])))
                        ph = 1.0 / (1.0 + np.exp(-float(c[4])))
                        pcx, pcy = (px + pdx) / GRID_W, (py + pdy) / GRID_H
                        px0, py0, px1, py1 = pcx - 0.5 * pw, pcy - 0.5 * ph, pcx + 0.5 * pw, pcy + 0.5 * ph
                        ix = max(0.0, min(gx1, px1) - max(gx0, px0))
                        iy = max(0.0, min(gy1, py1) - max(gy0, py0))
                        inter = ix * iy
                        union = (gx1 - gx0) * (gy1 - gy0) + (px1 - px0) * (py1 - py0) - inter + 1e-9
                        best_iou = max(best_iou, inter / union)
            if best_iou >= 0.35:
                box_hit_total += 1
                sample_hits += 1

        per_sample.append({
            "tag": tag,
            "expected_scene": SCENE_NAMES[sid],
            "predicted_scene": SCENE_NAMES[pred_s],
            "score": round(float(s_probs[pred_s]), 4),
            "scene_ok": ok_s,
            "boxes_matched": f"{sample_hits}/{len(pos_cells)}",
        })

    eval_summary = {
        "holdout_count": len(eval_recs),
        "scene_accuracy": f"{scene_ok}/{len(eval_recs)} ({scene_ok/len(eval_recs)*100:.1f}%)",
        "flag_accuracy": f"{flag_ok}/{flag_checks} ({flag_ok/max(1,flag_checks)*100:.1f}%)",
        "box_recall_iou035": f"{box_hit_total}/{box_gt_total} ({box_hit_total/max(1,box_gt_total)*100:.1f}%)",
        "samples": per_sample,
    }
    print(json.dumps(eval_summary, ensure_ascii=False, indent=2))
    out_doc = {
        "model": "SceneUiCnn",
        "asset": args.out_bin.name,
        "bytes": len(raw_bytes),
        "sha256": sha256,
        "tensor_counts": [int(t.size) for t in unpacked],
        "scene_names": SCENE_NAMES,
        "flag_names": FLAG_NAMES,
        "box_names": BOX_NAMES,
        "holdout_evaluation": eval_summary,
    }
    args.out_report.parent.mkdir(parents=True, exist_ok=True)
    args.out_report.write_text(json.dumps(out_doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
