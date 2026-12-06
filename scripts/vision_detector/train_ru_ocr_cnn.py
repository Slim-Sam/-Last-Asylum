#!/usr/bin/env python3
"""Train & export Module 3: RuTextOcrCnn (Compact 2D-Conv + 1D-Seq CTC OCR for Russian UI & Stats).

Reads:
  - All 31 Russian hero names on personal cards (gold UR / purple SSR / blue SR) + top-banner occlusion check
  - Hero levels (Lv.1..Lv.150), personal BM, 4 summary stats (Attack, Health, Defense, Leadership)
  - Stat popup / chart dialog / equipment dialog Russian labels, integers, diffs (+48), and percentages (+11.70%)

Architecture (input [24, 128, 3] aspect-preserved RGB strip, padded right with 0):
  - Conv1: 3 -> 24, 3x3, stride (2, 2), pad (1, 1) + BN + ReLU -> 12x64x24
  - Conv2: 24 -> 40, 3x3, stride (2, 2), pad (1, 1) + BN + ReLU -> 6x32x40
  - Conv3: 40 -> 64, 3x3, stride (2, 1), pad (1, 1) + BN + ReLU -> 3x32x64
  - Conv4: 64 -> 80, 3x3, stride (3, 1), pad (0, 1) + BN + ReLU -> 1x32x80
  - Conv5: 80 -> 80, 1x3, stride (1, 1), pad (0, 1) + BN + ReLU -> 1x32x80
  - Head : 80 -> K,  1x1 -> 32xK per-step CTC logits

Exports compact IEEE-754 float16 weights to asylum_helper_apk/assets/ru_ocr_cnn.bin.
"""
from __future__ import annotations

import argparse
import io
import json
import re
import zipfile
from pathlib import Path
import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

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
from train_hero_id_cnn import HERO_CATALOG

MAGIC = b"LAOCR_01"
STRIP_H, STRIP_W = 24, 128
TIME_STEPS = 32  # 128 / 4
MAX_LABEL_LEN = 26

# Index 0 is CTC blank. Case-normalized lowercase Cyrillic ('ё' folded to 'е') + digits + punctuation + Latin UI chars.
CHARS = (
    " "
    "0123456789"
    ".,%+-/:↑↓()"
    "lvkmbusr"
    "абвгдежзийклмнопрстуфхцчшщъыьэюя"
)
ALPHABET = ["<blank>"] + list(CHARS)
CHAR_TO_ID = {ch: i + 1 for i, ch in enumerate(CHARS)}
NUM_CLASSES = len(ALPHABET)

HERO_NAMES = [nm for idx, _, nm, _ in HERO_CATALOG if idx > 0]


def normalize_text(text: str) -> str:
    s = text.strip().lower().replace("ё", "е")
    out = []
    for ch in s:
        if ch in CHAR_TO_ID:
            out.append(ch)
    return "".join(out)


def encode_label(text: str) -> tuple[np.ndarray, np.ndarray]:
    norm = normalize_text(text)[:MAX_LABEL_LEN]
    ids = np.zeros((MAX_LABEL_LEN,), dtype=np.int32)
    pads = np.ones((MAX_LABEL_LEN,), dtype=np.float32)
    for i, ch in enumerate(norm):
        ids[i] = CHAR_TO_ID[ch]
        pads[i] = 0.0
    return ids, pads


def prepare_strip(
    rgb_uint8: np.ndarray,
    x0: float = 0.0,
    y0: float = 0.0,
    x1: float = 1.0,
    y1: float = 1.0,
) -> tuple[np.ndarray, int]:
    """Aspect-preserving height-24 RGB resize into [24, 128, 3], matching RuTextOcrCnn.java."""
    src_h, src_w = rgb_uint8.shape[:2]
    pw = max(1.0, (x1 - x0) * src_w)
    ph = max(1.0, (y1 - y0) * src_h)
    w_scaled = int(round(pw * STRIP_H / ph))
    w_scaled = max(12, min(STRIP_W, w_scaled))
    sub = resize_crop_rgb(rgb_uint8, STRIP_H, w_scaled, x0, y0, x1, y1)
    canvas = np.zeros((STRIP_H, STRIP_W, 3), dtype=np.float32)
    canvas[:, :w_scaled, :] = sub
    t_valid = min(TIME_STEPS, max(3, (w_scaled + 5) // 4))
    return canvas, t_valid


def has_top_banner_occlusion(rgb_uint8: np.ndarray, is_16_9: bool) -> bool:
    """Detect translucent dark world-announcement marquee crossing top hero name band."""
    h, w = rgb_uint8.shape[:2]
    y0 = int(0.015 * h)
    y1 = int(0.125 * h)
    if y1 <= y0 + 4:
        return False
    band = rgb_uint8[y0:y1, :, :].astype(np.float32)
    # Clean hero card sky wings x in [0.15..0.25] & [0.75..0.85] have row mean ~92..125;
    # world broadcast banner creates >= 25% rows with mean < 84 across BOTH wings simultaneously.
    left_wing = band[:, int(0.15 * w) : int(0.25 * w), :].mean(axis=(1, 2))
    right_wing = band[:, int(0.75 * w) : int(0.85 * w), :].mean(axis=(1, 2))
    both_dark = (left_wing < 84.0) & (right_wing < 84.0)
    return int(both_dark.sum()) >= max(8, int(0.22 * (y1 - y0)))


def locate_hero_name_box(rgb_uint8: np.ndarray) -> tuple[float, float, float, float, str] | None:
    """Locate tight normalized [x0, y0, x1, y1, color] of the hero name on a personal card."""
    h, w = rgb_uint8.shape[:2]
    is_16_9 = (w / float(h)) > 0.51
    if has_top_banner_occlusion(rgb_uint8, is_16_9):
        return None
    x0, x1 = int(0.22 * w), int(0.78 * w)
    y0, y1 = int(0.008 * h), int(0.115 * h)
    sub = rgb_uint8[y0:y1, x0:x1].astype(np.int32)
    r, g, b = sub[:, :, 0], sub[:, :, 1], sub[:, :, 2]

    best = None
    min_row_px = max(5, int(0.013 * w))
    min_band_h = max(3, int(0.0065 * h))
    for cname, mask in [
        ("gold", (r >= 160) & (g >= 90) & (r > g) & (b * 10 < g * 9) & (r > b + 55)),
        ("purple", (r >= 130) & (b >= 125) & (r * 10 > g * 13) & (b * 10 > g * 13)),
        ("blue", (b >= 160) & (g >= 135) & (b > r + 35) & (g > r + 20)),
    ]:
        row_counts = mask.sum(axis=1)
        start = None
        for y in range(len(row_counts) + 1):
            on = y < len(row_counts) and row_counts[y] >= min_row_px
            if on and start is None:
                start = y
            elif not on and start is not None:
                if y - start >= min_band_h:
                    band_mask = mask[start:y, :]
                    xs = np.where(band_mask.any(axis=0))[0]
                    if len(xs) >= 4:
                        cand = (start, y, int(xs.min()), int(xs.max()) + 1, cname)
                        if best is None or cand[0] < best[0]:
                            best = cand
                    break
                start = None
    if best is None:
        return None
    sy0, sy1, sx0, sx1, cname = best
    bh = sy1 - sy0
    pad_y = max(2, int(0.32 * bh))
    pad_x = max(3, int(0.48 * bh))
    fx0 = max(0.0, (x0 + sx0 - pad_x) / float(w))
    fy0 = max(0.0, (y0 + sy0 - pad_y) / float(h))
    fx1 = min(1.0, (x0 + sx1 + pad_x) / float(w))
    fy1 = min(1.0, (y0 + sy1 + pad_y) / float(h))
    if (fx1 - fx0) > 0.44:
        return None
    return (fx0, fy0, fx1, fy1, cname)


def _row_bands(mask: np.ndarray, min_ink: int, min_h: int = 4) -> list[tuple[int, int]]:
    counts = mask[:, ::2].sum(axis=1)
    out = []
    s = -1
    for y in range(len(counts) + 1):
        on = y < len(counts) and counts[y] >= min_ink
        if on and s < 0:
            s = y
        elif not on and s >= 0:
            if y - s >= min_h:
                out.append((s, y))
            s = -1
    return out


def _col_clusters(mask: np.ndarray, min_col: int = 2, min_w: int = 4) -> list[tuple[int, int]]:
    counts = mask.sum(axis=0)
    out = []
    s = -1
    for x in range(len(counts) + 1):
        on = x < len(counts) and counts[x] >= min_col
        if on and s < 0:
            s = x
        elif not on and s >= 0:
            if x - s >= min_w:
                out.append((s, x))
            s = -1
    return out


def locate_card_stat_boxes(rgb_uint8: np.ndarray) -> dict[str, tuple[float, float, float, float]]:
    """Adaptive ink-cluster text boxes for BM, Level, Attack, Health, Defense, Leadership (matches Java)."""
    h, w = rgb_uint8.shape[:2]
    arr = rgb_uint8.astype(np.int32)
    r, g, b = arr[:, :, 0], arr[:, :, 1], arr[:, :, 2]
    gold = (r >= 200) & (g >= 145) & (b <= g - 55) & (r >= g)
    white = (r >= 185) & (g >= 185) & (b >= 185) & (
        np.maximum(r, np.maximum(g, b)) - np.minimum(r, np.minimum(g, b)) <= 45
    )

    out: dict[str, tuple[float, float, float, float]] = {}

    # 1. BM box in y in [0.50..0.72]
    y_bm0, y_bm1 = int(0.50 * h), int(0.72 * h)
    bm_bottom = int(0.63 * h)
    for by0, by1 in _row_bands(gold[y_bm0:y_bm1], 10, min_h=8):
        ry0, ry1 = y_bm0 + by0, y_bm0 + by1
        cs = _col_clusters(gold[max(0, ry0 - 4) : min(h, ry1 + 4)], min_col=2, min_w=4)
        if not cs:
            continue
        med_w = int(np.median([c[1] - c[0] for c in cs]))
        valid = [c for c in cs if (c[1] - c[0]) <= med_w * 2 and c[1] > int(0.40 * w)]
        if not valid:
            continue
        left = max(int(0.405 * w), valid[0][0] - 5)
        right = min(w, valid[-1][1] + 5)
        if right > left + 6:
            out["bm"] = (left / float(w), max(0, ry0 - 5) / float(h), right / float(w), min(h, ry1 + 5) / float(h))
            bm_bottom = ry1
            break

    # 2. Level box ("Lv.150" in orange-gold ink!) right below BM in x in [0.35..0.65]
    lv_gold = (r >= 185) & (g >= 115) & (b <= 95) & (r > g)
    lv_y0, lv_y1 = bm_bottom + int(0.012 * h), min(h, bm_bottom + int(0.078 * h))
    lv_x0, lv_x1 = int(0.35 * w), int(0.65 * w)
    for by0, by1 in _row_bands(lv_gold[lv_y0:lv_y1, lv_x0:lv_x1], 4, min_h=7):
        ry0, ry1 = lv_y0 + by0, lv_y0 + by1
        cs = _col_clusters(lv_gold[ry0:ry1, lv_x0:lv_x1], min_col=2, min_w=3)
        if cs:
            lx0 = max(0, lv_x0 + cs[0][0] - 5)
            lx1 = min(w, lv_x0 + cs[-1][1] + 5)
            out["level"] = (lx0 / float(w), max(0, ry0 - 5) / float(h), lx1 / float(w), min(h, ry1 + 5) / float(h))
            break

    # 3. 4 Summary Stats row (Attack, Health, Defense, Leadership): white numbers separated from icons!
    st_from = bm_bottom + int(0.015 * h)
    st_to = min(int(0.86 * h), st_from + int(0.38 * h))
    bands = _row_bands(white[st_from:st_to], 8, min_h=max(6, int(0.011 * h)))
    for by0, by1 in reversed(bands):
        ry0, ry1 = st_from + by0, st_from + by1
        if ry1 > int(0.86 * h):
            continue
        cs = _col_clusters(white[ry0:ry1], min_col=2, min_w=4)
        groups: list[list[int]] = []
        for cx0, cx1 in cs:
            if not groups or cx0 - groups[-1][1] > int(0.035 * w):
                groups.append([cx0, cx1])
            else:
                groups[-1][1] = cx1
        if len(groups) == 4:
            keys = ("attack", "health", "defense", "leadership")
            for fk, (gx0, gx1) in zip(keys, groups):
                # Strip small stat icon on left of number if attached in same group!
                sub_cs = _col_clusters(white[ry0:ry1, gx0:gx1], min_col=2, min_w=2)
                if len(sub_cs) >= 2 and (sub_cs[1][0] - sub_cs[0][1]) >= int(0.008 * w):
                    # Check if first cluster is the icon (wider or separated by icon-to-text gap)
                    gx0_num = gx0 + sub_cs[1][0] if sub_cs[0][1] - sub_cs[0][0] >= int(0.018 * w) else gx0
                else:
                    gx0_num = gx0
                out[fk] = (
                    max(0, gx0_num - 4) / float(w),
                    max(0, ry0 - 4) / float(h),
                    min(w, gx1 + 4) / float(w),
                    min(h, ry1 + 4) / float(h),
                )
            break
    return out


def render_synthetic_strip(
    text: str,
    rng: np.random.Generator,
    font_bold_cache: dict[int, ImageFont.FreeTypeFont],
    font_reg_cache: dict[int, ImageFont.FreeTypeFont],
    style: str = "auto",
) -> tuple[np.ndarray, int]:
    """Render game-authentic text strip with outline/shadow, panel backdrop, and JPEG/blur jitter."""
    fsize = int(rng.integers(17, 26))
    use_bold = rng.random() < 0.82
    font = (font_bold_cache if use_bold else font_reg_cache)[fsize]

    palettes = {
        "gold_hdr": ((245, 198, 78), (22, 24, 30), (92, 126, 152)),
        "purp_hdr": ((224, 128, 248), (22, 24, 30), (90, 122, 148)),
        "blue_hdr": ((104, 198, 252), (20, 24, 32), (88, 120, 146)),
        "bm_gold": ((236, 198, 96), (18, 18, 22), (34, 42, 54)),
        "white_dark": ((242, 245, 249), (16, 20, 26), (34, 44, 58)),
        "dark_light": ((46, 58, 74), None, (206, 214, 224)),
        "green_light": ((46, 156, 74), None, (204, 212, 222)),
    }
    if style == "auto":
        style = rng.choice(list(palettes.keys()))
    fg_base, stroke_col, bg_base = palettes[style]

    fg = tuple(int(np.clip(c + rng.integers(-14, 15), 0, 255)) for c in fg_base)
    bg = tuple(int(np.clip(c + rng.integers(-18, 19), 0, 255)) for c in bg_base)

    dummy = Image.new("RGB", (4, 4))
    dd = ImageDraw.Draw(dummy)
    sw = 2 if stroke_col is not None and fsize >= 20 else (1 if stroke_col is not None else 0)
    bbox = dd.textbbox((0, 0), text, font=font, stroke_width=sw)
    tw = max(8, bbox[2] - bbox[0])
    th = max(8, bbox[3] - bbox[1])

    pad_x = int(rng.integers(3, 10))
    pad_y = int(rng.integers(2, 7))
    W = tw + 2 * pad_x
    H = th + 2 * pad_y
    im = Image.new("RGB", (W, H), bg)
    # Add subtle vertical gradient & noise like game panels
    arr = np.asarray(im, dtype=np.float32)
    grad = np.linspace(-10.0, 10.0, H, dtype=np.float32)[:, None, None]
    noise = rng.normal(0.0, 4.0, size=arr.shape).astype(np.float32)
    im = Image.fromarray(np.clip(arr + grad + noise, 0, 255).astype(np.uint8))
    d = ImageDraw.Draw(im)
    tx = pad_x - bbox[0]
    ty = pad_y - bbox[1]
    if stroke_col is not None:
        d.text((tx, ty), text, font=font, fill=fg, stroke_width=sw, stroke_fill=stroke_col)
    else:
        d.text((tx, ty), text, font=font, fill=fg)

    if rng.random() < 0.35:
        # Simulate lower-res capture (e.g. 720p / JPEG)
        down_h = int(rng.integers(13, 21))
        down_w = max(8, int(round(W * down_h / H)))
        im = im.resize((down_w, down_h), Image.Resampling.BILINEAR)
    rgb = np.asarray(im, dtype=np.uint8)
    return prepare_strip(rgb, 0.0, 0.0, 1.0, 1.0)


def format_commas(n: int) -> str:
    return f"{n:,}"


def build_datasets(repo: Path, work_dir: Path):
    rng = np.random.default_rng(20261208)
    font_bold = {
        sz: ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", sz)
        for sz in range(16, 27)
    }
    font_reg = {
        sz: ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", sz)
        for sz in range(16, 27)
    }

    X_list, t_valids, y_ids, y_pads = [], [], [], []

    def add_item(strip: np.ndarray, tv: int, text: str):
        norm = normalize_text(text)
        if not norm or len(norm) > MAX_LABEL_LEN:
            return
        # Ensure CTC feasibility (time steps >= label length + repeats)
        repeats = sum(1 for i in range(1, len(norm)) if norm[i] == norm[i - 1])
        if tv < len(norm) + repeats:
            return
        ids, pads = encode_label(norm)
        X_list.append(strip)
        t_valids.append(tv)
        y_ids.append(ids)
        y_pads.append(pads)

    # 1. Real cropped hero names & stats from 01.12 Индекс_96_снимков.json (1080x2340, TRAIN)
    idx96 = json.loads((repo / "helper_data/scans/Индекс_96_снимков.json").read_text())
    locked_91_96 = {91: "Зоя", 92: "Луи", 93: "Белл", 94: "Билли", 95: "Ульфрид", 96: "Николь"}
    banner_96 = {52, 55, 58}
    real_name_count = 0
    real_stat_count = 0

    for entry in idx96:
        n_num = entry["n"]
        hname = None
        if "hero_observation" in entry:
            hname = entry["hero_observation"]["name_on_screen"]
        elif n_num in locked_91_96:
            hname = locked_91_96[n_num]
        if not hname:
            continue
        with zipfile.ZipFile(repo / entry["archive"]) as zf:
            rgb = np.asarray(Image.open(io.BytesIO(zf.read(entry["file"]))).convert("RGB"), dtype=np.uint8)
        h_o, w_o = rgb.shape[:2]

        # Real hero name crop (skip the 3 banner-occluded frames #052, #055, #058)
        if n_num not in banner_96:
            loc = locate_hero_name_box(rgb)
            if loc is not None:
                fx0, fy0, fx1, fy1, _ = loc
                real_name_count += 1
                for _ in range(18):
                    dx0 = rng.uniform(-0.008, 0.006)
                    dy0 = rng.uniform(-0.003, 0.003)
                    dx1 = rng.uniform(-0.006, 0.008)
                    dy1 = rng.uniform(-0.003, 0.003)
                    # Also simulate 720p downsampling half the time
                    if rng.random() < 0.55:
                        im_small = Image.fromarray(rgb).resize((720, round(720 * h_o / w_o)), Image.Resampling.BILINEAR)
                        src_rgb = np.asarray(im_small, dtype=np.uint8)
                    else:
                        src_rgb = rgb
                    st, tv = prepare_strip(
                        src_rgb,
                        max(0.0, fx0 + dx0),
                        max(0.0, fy0 + dy0),
                        min(1.0, fx1 + dx1),
                        min(1.0, fy1 + dy1),
                    )
                    gain = np.float32(rng.uniform(0.88, 1.12))
                    bias = np.float32(rng.uniform(-0.04, 0.04))
                    add_item(np.clip(st * gain + bias, 0.0, 1.0), tv, hname)

        # Real BM, Level, and 4 summary stats from owned hero screens!
        if "hero_observation" in entry:
            obs = entry["hero_observation"]
            boxes = locate_card_stat_boxes(rgb)
            fields = [
                ("bm", format_commas(obs["personal_power"])),
                ("level", f"lv.{obs['level']}"),
                ("attack", format_commas(obs["attack"])),
                ("health", format_commas(obs["health"])),
                ("defense", format_commas(obs["defense"])),
                ("leadership", str(obs["leadership"])),
            ]
            for fkey, ftxt in fields:
                if fkey not in boxes:
                    continue
                bx0, by0, bx1, by1 = boxes[fkey]
                real_stat_count += 1
                for _ in range(10):
                    dx0, dx1 = rng.uniform(-0.004, 0.004), rng.uniform(-0.004, 0.004)
                    dy0, dy1 = rng.uniform(-0.0025, 0.0025), rng.uniform(-0.0025, 0.0025)
                    src_rgb = (
                        np.asarray(
                            Image.fromarray(rgb).resize((720, round(720 * h_o / w_o)), Image.Resampling.BILINEAR),
                            dtype=np.uint8,
                        )
                        if rng.random() < 0.55
                        else rgb
                    )
                    st, tv = prepare_strip(src_rgb, bx0 + dx0, by0 + dy0, bx1 + dx1, by1 + dy1)
                    gain = np.float32(rng.uniform(0.90, 1.10))
                    add_item(np.clip(st * gain, 0.0, 1.0), tv, ftxt)

    # Also add real clean headers for Гриффит (6169/009) & Хастар (3710/022) from 03.12 videos!
    extra_real = [
        (work_dir / "videos_dec03/lesson_heroes_1796303036169_49da95b0/009.jpg", "Гриффит"),
        (work_dir / "videos_dec03/lesson_heroes_1796310163710_e34f07ca/022.jpg", "Хастар"),
    ]
    for fp, hname in extra_real:
        if fp.is_file():
            rgb = np.asarray(Image.open(fp).convert("RGB"), dtype=np.uint8)
            loc = locate_hero_name_box(rgb)
            if loc is not None:
                fx0, fy0, fx1, fy1, _ = loc
                for _ in range(24):
                    st, tv = prepare_strip(
                        rgb,
                        fx0 + rng.uniform(-0.007, 0.007),
                        fy0 + rng.uniform(-0.003, 0.003),
                        fx1 + rng.uniform(-0.007, 0.007),
                        fy1 + rng.uniform(-0.003, 0.003),
                    )
                    add_item(st, tv, hname)

    # 2. Game-Styled Synthetic Corpus (all 31 hero names, UI phrases, equipment titles, stats, percentages)
    for idx_h, _, nm, rar in HERO_CATALOG[1:]:
        st_col = "gold_hdr" if rar == "UR" else ("purp_hdr" if rar == "SSR" else "blue_hdr")
        for _ in range(38):
            st, tv = render_synthetic_strip(nm, rng, font_bold, font_reg, style=st_col)
            add_item(st, tv, nm)

    ui_phrases = [
        "улучшить", "повысить", "максимум", "удалить", "заменить", "получить",
        "меч (ur)", "броня (ur)", "наручи (ur)", "сапоги (ur)",
        "меч (ssr)", "броня (ssr)", "наручи (ssr)", "сапоги (ssr)",
        "базовые характеристики", "бонусные характеристики", "общие параметры",
        "параметры снаряжения", "характеристики героя", "эксклюзивное оружие",
        "атака героя", "здоровье героя", "защита героя", "лидерство",
        "шанс крита ↑", "урон крита ↑", "сопротивление урону", "урон контратаки ↑",
        "бонус уровня", "бонус снаряжения", "бонус ворона", "бонус зданий",
        "пробуждение героя", "звездная система", "выживший",
    ]
    for phrase in ui_phrases:
        for _ in range(22):
            st, tv = render_synthetic_strip(phrase, rng, font_bold, font_reg, style="auto")
            add_item(st, tv, phrase)

    # Numeric, level, diff, and percentage expressions
    for _ in range(2600):
        kind = int(rng.integers(0, 6))
        if kind == 0:
            val = int(rng.integers(1, 151))
            txt = f"lv.{val}"
            style = rng.choice(["white_dark", "bm_gold"])
        elif kind == 1:
            val = int(10 ** rng.uniform(2.0, 7.2))
            txt = format_commas(val) if rng.random() < 0.8 else str(val)
            style = rng.choice(["white_dark", "bm_gold", "dark_light"])
        elif kind == 2:
            v1 = int(rng.integers(100, 950000))
            v2 = int(rng.integers(1, 50000))
            txt = f"{format_commas(v1)} +{format_commas(v2)}"
            style = rng.choice(["dark_light", "green_light"])
        elif kind == 3:
            p = rng.uniform(0.0, 120.0)
            decimals = int(rng.choice([1, 2]))
            sign = "+" if rng.random() < 0.45 else ""
            txt = f"{sign}{p:.{decimals}f}%"
            style = rng.choice(["dark_light", "white_dark", "green_light"])
        elif kind == 4:
            p1 = rng.uniform(1.0, 45.0)
            p2 = rng.uniform(0.05, 5.0)
            txt = f"{p1:.2f}% +{p2:.2f}%"
            style = "dark_light"
        else:
            l1 = int(rng.integers(1, 61))
            l2 = int(rng.choice([40, 52, 60]))
            txt = f"уровень: {l1}/{l2}"
            style = "white_dark"
        st, tv = render_synthetic_strip(txt, rng, font_bold, font_reg, style=style)
        add_item(st, tv, txt)

    print(f"Built OCR train set: total={len(X_list)} (real_names_src={real_name_count}, real_stats_src={real_stat_count})")
    return (
        np.stack(X_list, axis=0).astype(np.float32),
        np.array(t_valids, dtype=np.int32),
        np.stack(y_ids, axis=0).astype(np.int32),
        np.stack(y_pads, axis=0).astype(np.float32),
    )


def init_params(key):
    keys = jax.random.split(key, 6)
    def conv_init(k, kh, kw, ic, oc):
        scale = np.sqrt(2.0 / (kh * kw * ic))
        return {
            "w": jax.random.normal(k, (kh, kw, ic, oc), dtype=jnp.float32) * scale,
            "gamma": jnp.ones((oc,), dtype=jnp.float32),
            "beta": jnp.zeros((oc,), dtype=jnp.float32),
        }
    params = {
        "c1": conv_init(keys[0], 3, 3, 3, 24),
        "c2": conv_init(keys[1], 3, 3, 24, 40),
        "c3": conv_init(keys[2], 3, 3, 40, 64),
        "c4": conv_init(keys[3], 3, 3, 64, 80),
        "c5": conv_init(keys[4], 1, 3, 80, 80),
        "head": {
            "w": jax.random.normal(keys[5], (1, 1, 80, NUM_CLASSES), dtype=jnp.float32) * 0.08,
            "b": jnp.zeros((NUM_CLASSES,), dtype=jnp.float32),
        },
    }
    bn_state = {
        name: {
            "mean": jnp.zeros((ch,), dtype=jnp.float32),
            "var": jnp.ones((ch,), dtype=jnp.float32),
        }
        for name, ch in [("c1", 24), ("c2", 40), ("c3", 64), ("c4", 80), ("c5", 80)]
    }
    return params, bn_state


CONV_SPECS = [
    ("c1", (2, 2), ((1, 1), (1, 1))),
    ("c2", (2, 2), ((1, 1), (1, 1))),
    ("c3", (2, 1), ((1, 1), (1, 1))),
    ("c4", (3, 1), ((0, 0), (1, 1))),
    ("c5", (1, 1), ((0, 0), (1, 1))),
]


def forward_train(params, bn_state, x, is_training: bool):
    new_bn = {}
    h = x
    for name, strides, pad in CONV_SPECS:
        layer = params[name]
        st = bn_state[name]
        dn = jax.lax.conv_dimension_numbers(h.shape, layer["w"].shape, ("NHWC", "HWIO", "NHWC"))
        h = jax.lax.conv_general_dilated(h, layer["w"], window_strides=strides, padding=pad, dimension_numbers=dn)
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

    # h: [B, 1, 32, 80]
    dn_h = jax.lax.conv_dimension_numbers(h.shape, params["head"]["w"].shape, ("NHWC", "HWIO", "NHWC"))
    logits = jax.lax.conv_general_dilated(
        h, params["head"]["w"], window_strides=(1, 1), padding=((0, 0), (0, 0)), dimension_numbers=dn_h
    ) + params["head"]["b"]
    return logits[:, 0, :, :], new_bn  # [B, 32, NUM_CLASSES]


def export_folded_tensors(params, bn_state) -> list[np.ndarray]:
    tensors = []
    for name, _, _ in CONV_SPECS:
        wf, bf = fold_batchnorm(
            np.asarray(params[name]["w"]),
            None,
            np.asarray(params[name]["gamma"]),
            np.asarray(params[name]["beta"]),
            np.asarray(bn_state[name]["mean"]),
            np.asarray(bn_state[name]["var"]),
        )
        tensors.extend([wf, bf])
    tensors.append(round_fp16(np.asarray(params["head"]["w"])))
    tensors.append(round_fp16(np.asarray(params["head"]["b"])))
    return tensors


def infer_ctc_numpy(tensors: list[np.ndarray], strip: np.ndarray, t_valid: int) -> tuple[str, float, np.ndarray]:
    """Exact float32 CTC greedy decode matching RuTextOcrCnn.java."""
    w1, b1, w2, b2, w3, b3, w4, b4, w5, b5, wh, bh = tensors
    h = conv2d_nhwc(strip, w1.reshape(3, 3, 3, 24), b1, 2, 2, 1, 1, True)
    h = conv2d_nhwc(h, w2.reshape(3, 3, 24, 40), b2, 2, 2, 1, 1, True)
    h = conv2d_nhwc(h, w3.reshape(3, 3, 40, 64), b3, 2, 1, 1, 1, True)
    h = conv2d_nhwc(h, w4.reshape(3, 3, 64, 80), b4, 3, 1, 0, 1, True)
    h = conv2d_nhwc(h, w5.reshape(1, 3, 80, 80), b5, 1, 1, 0, 1, True)
    logits = conv2d_nhwc(h, wh.reshape(1, 1, 80, NUM_CLASSES), bh, 1, 1, 0, 0, False)[0]  # [32, K]

    chars = []
    confs = []
    prev_id = 0
    for t in range(min(TIME_STEPS, t_valid)):
        row = logits[t]
        ex = np.exp(row - np.max(row))
        probs = ex / np.sum(ex)
        cid = int(np.argmax(probs))
        if cid != 0 and cid != prev_id:
            chars.append(ALPHABET[cid])
            confs.append(float(probs[cid]))
        prev_id = cid
    text = "".join(chars).strip()
    conf = float(np.mean(confs)) if confs else 0.0
    return text, conf, logits


def edit_distance(a: str, b: str) -> int:
    dp = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        new_dp = [i]
        for j, cb in enumerate(b, 1):
            cost = 0 if ca == cb else 1
            new_dp.append(min(dp[j] + 1, new_dp[-1] + 1, dp[j - 1] + cost))
        dp = new_dp
    return dp[-1]


def match_hero_lexicon(decoded: str, conf: float) -> tuple[str | None, float]:
    """Conservative lexicon match against canonical 31 Russian hero names (rejects if ambiguous)."""
    if not decoded or conf < 0.55:
        return None, 0.0
    d_norm = normalize_text(decoded)
    scored = []
    for nm in HERO_NAMES:
        n_norm = normalize_text(nm)
        dist = edit_distance(d_norm, n_norm)
        max_len = max(len(d_norm), len(n_norm), 1)
        sim = 1.0 - dist / float(max_len)
        scored.append((sim, dist, nm))
    scored.sort(key=lambda x: (-x[0], x[1]))
    best_sim, best_dist, best_nm = scored[0]
    second_sim = scored[1][0] if len(scored) > 1 else 0.0
    # Allow exact match, or 1-char edit on names >= 4 chars with wide margin over runner-up
    if best_dist == 0 or (len(normalize_text(best_nm)) >= 4 and best_dist <= 1 and best_sim - second_sim >= 0.22):
        return best_nm, round(best_sim * conf, 4)
    return None, 0.0


def evaluate_holdouts(tensors: list[np.ndarray], repo: Path, work_dir: Path) -> dict:
    report = {}

    # 1. Held-out 04.12 BlueStacks 720x1280 22 stars hero headers (20 clean + 2 banner-occluded Kafa & Uilyam)
    expected_stars_04 = [
        ("Марлена", False), ("Даскал", False), ("Артур", False), ("Синтия", False),
        ("Клэр", False), ("Красная Леди", False), ("Белла", False), ("Люциус", False),
        ("Селия", False), ("Эш", False), ("Стеллар", False), ("Кессо", False),
        ("Сивир", False), ("Бестар", False), ("Дюран", False), ("Кафа", True),
        ("Уильям", True), ("Робин", False), ("Луи", False), ("Белл", False),
        ("Билли", False), ("Николь", False),
    ]
    exact_raw = 0
    lex_ok = 0
    clean_total = 0
    occluded_caught = 0
    details_04 = []

    with zipfile.ZipFile(repo / "helper_data/scans/screens_20261204_171016_ac3d53a4.zip") as zf:
        stars_files = sorted(n for n in zf.namelist() if "heroes_sweep_stars_unknown_" in n)
        for fname, (exp_nm, exp_occ) in zip(stars_files, expected_stars_04):
            rgb = np.asarray(Image.open(io.BytesIO(zf.read(fname))).convert("RGB"), dtype=np.uint8)
            loc = locate_hero_name_box(rgb)
            if exp_occ:
                if loc is None:
                    occluded_caught += 1
                continue
            clean_total += 1
            if loc is None:
                details_04.append({"expected": exp_nm, "raw": None, "matched": None})
                continue
            st, tv = prepare_strip(rgb, loc[0], loc[1], loc[2], loc[3])
            raw_txt, conf, _ = infer_ctc_numpy(tensors, st, tv)
            if raw_txt == normalize_text(exp_nm):
                exact_raw += 1
            matched_nm, mscore = match_hero_lexicon(raw_txt, conf)
            if matched_nm == exp_nm:
                lex_ok += 1
            details_04.append({"expected": exp_nm, "raw": raw_txt, "matched": matched_nm, "conf": round(conf, 4)})

    report["holdout_04dec_bluestacks_720x1280_names"] = {
        "exact_ctc_character_match": f"{exact_raw}/{clean_total}",
        "verified_lexicon_match": f"{lex_ok}/{clean_total}",
        "banner_occlusion_rejected": f"{occluded_caught}/2",
        "samples": details_04,
    }

    # 2. Held-out 01.12 banner-occluded headers (#052, #055, #058) -> must be rejected as occluded!
    idx96 = json.loads((repo / "helper_data/scans/Индекс_96_снимков.json").read_text())
    occ_96 = 0
    for n_num in (52, 55, 58):
        e = idx96[n_num - 1]
        with zipfile.ZipFile(repo / e["archive"]) as zf:
            rgb = np.asarray(Image.open(io.BytesIO(zf.read(e["file"]))).convert("RGB"), dtype=np.uint8)
        if locate_hero_name_box(rgb) is None:
            occ_96 += 1
    report["banner_occlusion_01dec_rejected"] = f"{occ_96}/3"

    # 3. Held-out 05.12 Video 720x1552 Sintiya (V1/007) & Marlena (V2/015) header + BM + Level + 4 stats!
    v_cards = [
        (
            "v1_007_sintiya",
            work_dir / "videos_raw/lesson_heroes_1796467326887_cb7cce24/007.jpg",
            "Синтия",
            {"bm": "2823891", "level": "150", "attack": "67672", "health": "7173492", "defense": "58137", "leadership": "444"},
        ),
        (
            "v2_015_marlena",
            work_dir / "videos_raw/lesson_heroes_1796467354920_7e419cfc/015.jpg",
            "Марлена",
            {"bm": "4454638", "level": "150", "attack": "98693", "health": "8488243", "defense": "74732", "leadership": "454"},
        ),
    ]
    stat_fields_ok = 0
    stat_fields_tot = 0
    card_results = {}
    for tag, fp, exp_nm, exp_stats in v_cards:
        if not fp.is_file():
            continue
        rgb = np.asarray(Image.open(fp).convert("RGB"), dtype=np.uint8)
        loc = locate_hero_name_box(rgb)
        nm_raw, nm_match = None, None
        if loc is not None:
            st, tv = prepare_strip(rgb, loc[0], loc[1], loc[2], loc[3])
            nm_raw, nm_conf, _ = infer_ctc_numpy(tensors, st, tv)
            nm_match, _ = match_hero_lexicon(nm_raw, nm_conf)
        boxes = locate_card_stat_boxes(rgb)
        f_out = {}
        for fk, exp_digits in exp_stats.items():
            stat_fields_tot += 1
            if fk not in boxes:
                f_out[fk] = {"raw": None, "digits": "", "expected": exp_digits, "ok": False}
                continue
            bx = boxes[fk]
            st, tv = prepare_strip(rgb, *bx)
            rtxt, rconf, _ = infer_ctc_numpy(tensors, st, tv)
            digits_only = "".join(ch for ch in rtxt if ch.isdigit())
            ok = digits_only == exp_digits
            if ok:
                stat_fields_ok += 1
            f_out[fk] = {"raw": rtxt, "digits": digits_only, "expected": exp_digits, "ok": ok, "conf": round(rconf, 4)}
        card_results[tag] = {"expected_name": exp_nm, "raw_name": nm_raw, "matched_name": nm_match, "fields": f_out}

    report["holdout_05dec_video_cards_720x1552"] = {
        "numeric_fields_exact": f"{stat_fields_ok}/{stat_fields_tot}",
        "cards": card_results,
    }
    return report


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo", type=Path, default=Path("/home/user/-Last-Asylum"))
    ap.add_argument("--work-dir", type=Path, default=Path("/tmp/vision_work"))
    ap.add_argument("--out-bin", type=Path, default=Path("/home/user/-Last-Asylum/asylum_helper_apk/assets/ru_ocr_cnn.bin"))
    ap.add_argument("--out-report", type=Path, default=Path("/home/user/-Last-Asylum/scripts/vision_detector/research/ru_ocr_cnn_report.json"))
    ap.add_argument("--epochs", type=int, default=36)
    args = ap.parse_args()

    X, t_valids, y_ids, y_pads = build_datasets(args.repo, args.work_dir)
    t_range = np.arange(TIME_STEPS)[None, :]
    logit_pads = (t_range >= t_valids[:, None]).astype(np.float32)

    key = jax.random.PRNGKey(20261209)
    params, bn_state = init_params(key)
    batch_size = 128
    steps_per_epoch = len(X) // batch_size
    total_steps = steps_per_epoch * args.epochs
    sched = optax.cosine_decay_schedule(init_value=3.2e-3, decay_steps=total_steps, alpha=0.02)
    opt = optax.adamw(learning_rate=sched, weight_decay=1e-4)
    opt_state = opt.init(params)

    @jax.jit
    def train_step(params, bn_state, opt_state, bx, blp, by, byp):
        def loss_fn(p):
            logits, new_bn = forward_train(p, bn_state, bx, is_training=True)
            ctc = optax.ctc_loss(logits, blp, by, byp, blank_id=0)
            return jnp.mean(ctc), new_bn

        (loss, new_bn), grads = jax.value_and_grad(loss_fn, has_aux=True)(params)
        updates, new_opt = opt.update(grads, opt_state, params)
        new_params = optax.apply_updates(params, updates)
        return new_params, new_bn, new_opt, loss

    rng = np.random.default_rng(99)
    for ep in range(1, args.epochs + 1):
        perm = rng.permutation(len(X))
        losses = []
        for s in range(steps_per_epoch):
            idx = perm[s * batch_size : (s + 1) * batch_size]
            params, bn_state, opt_state, lv = train_step(
                params, bn_state, opt_state, X[idx], logit_pads[idx], y_ids[idx], y_pads[idx]
            )
            losses.append(float(lv))
        if ep in (1, 6, 12, 18, 24, 30, args.epochs):
            print(f"Epoch {ep:02d}/{args.epochs}: ctc_loss={np.mean(losses):.4f}")

    tensors = export_folded_tensors(params, bn_state)
    raw_bytes, sha256 = pack_fp16_model(MAGIC, tensors)
    unpacked = unpack_fp16_model(raw_bytes, MAGIC)
    args.out_bin.parent.mkdir(parents=True, exist_ok=True)
    args.out_bin.write_bytes(raw_bytes)
    print(f"Saved {args.out_bin} ({len(raw_bytes)} bytes, sha256={sha256})")

    holdout_report = evaluate_holdouts(unpacked, args.repo, args.work_dir)
    print(json.dumps(holdout_report, ensure_ascii=False, indent=2))

    doc = {
        "model": "RuTextOcrCnn",
        "asset": args.out_bin.name,
        "bytes": len(raw_bytes),
        "sha256": sha256,
        "tensor_counts": [int(t.size) for t in unpacked],
        "alphabet": ALPHABET,
        "holdout_evaluation": holdout_report,
    }
    args.out_report.parent.mkdir(parents=True, exist_ok=True)
    args.out_report.write_text(json.dumps(doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
