"""Эталон numpy прямого прохода BuildingId (картинка 40x40, надпись 24x96) на весах float16 — так же считает BuildingId.java."""
import sys
from pathlib import Path
import numpy as np
sys.path.insert(0, str(Path(__file__).resolve().parent)); sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from instances import TYPES
from cnn_ops import unpack_fp16_model, conv2d_nhwc, resize_crop_rgb
NT = len(TYPES); WIN = 150
SH = [(3, 3, 3, 24), (24,), (3, 3, 24, 40), (40,), (3, 3, 40, 64), (64,), (3, 3, 64, 96), (96,), (288, 96), (96,), (96, NT), (NT,)]

def load(raw):
    T = unpack_fp16_model(raw, b'LABLDG01')
    T = [np.asarray(t, np.float32).reshape(s) for t, s in zip(T, SH + SH)]
    return T[:12], T[12:]

def forward(W, x, plate):
    h = conv2d_nhwc(x, W[0], W[1], 2, 2); h = conv2d_nhwc(h, W[2], W[3], 2, 2); h = conv2d_nhwc(h, W[4], W[5], 2, 2); h = conv2d_nhwc(h, W[6], W[7], 1, 1)
    cen = h[1:2].mean((0, 1)) if plate else h[1:4, 1:4].mean((0, 1))
    f = np.concatenate([h.mean((0, 1)), h.max((0, 1)), cen]).astype(np.float32)
    d = np.maximum(f @ W[8] + W[9], 0); z = d @ W[10] + W[11]
    e = np.exp(z - z.max()); return e / e.sum()

def image_input(rgb, cx, cy):
    H, W, _ = rgb.shape; side = WIN * max(H, W) / 1280.0  # город масштабируется по высоте (телефон 720x1560 — 1,219)
    return resize_crop_rgb(rgb, 40, 40, (cx - side / 2) / W, (cy - side / 2) / H, (cx + side / 2) / W, (cy + side / 2) / H)

def plate_input(rgb, x0, y0, x1, y1):
    H, W, _ = rgb.shape; k = W / 720.0
    return resize_crop_rgb(rgb, 24, 96, (x0 - 4 * k) / W, (y0 - 3 * k) / H, (x1 + 4 * k) / W, (y1 + 3 * k) / H)
