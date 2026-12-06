#!/usr/bin/env python3
"""Shared deterministic CNN & tensor primitives matching pure-Java CnnOps bit-for-bit.

All weights are exported as little-endian IEEE-754 float16 tensors after BatchNorm
folding and evaluated in float32 AFTER float16 rounding so Python and Java
produce identical floating-point results without native Android dependencies.
"""
from __future__ import annotations

import hashlib
import math
import struct
from pathlib import Path
import numpy as np


def round_fp16(arr: np.ndarray) -> np.ndarray:
    """Quantize to IEEE-754 binary16 and back to float32 (exact match to Java halfToFloat)."""
    a16 = np.asarray(arr, dtype=np.float16)
    if not np.all(np.isfinite(a16)):
        raise ValueError("Non-finite weight after float16 conversion")
    return a16.astype(np.float32)


def pack_fp16_model(magic: bytes, tensors: list[np.ndarray]) -> tuple[bytes, str]:
    """Serialize list of float tensors into compact LACNN binary format.

    Layout:
      - 8 bytes ASCII magic (e.g. b'LASCEN01')
      - uint32 version = 1
      - uint32 num_tensors
      - num_tensors * uint32 element counts
      - concatenated little-endian float16 values
    Returns (raw_bytes, sha256_hex).
    """
    if len(magic) != 8:
        raise ValueError("Magic header must be 8 bytes")
    f16_list = []
    counts = []
    for t in tensors:
        a = np.asarray(t, dtype=np.float16).reshape(-1)
        if not np.all(np.isfinite(a)):
            raise ValueError("Non-finite tensor in model export")
        f16_list.append(a)
        counts.append(int(a.size))
    header = bytearray()
    header.extend(magic)
    header.extend(struct.pack("<II", 1, len(counts)))
    for c in counts:
        header.extend(struct.pack("<I", c))
    payload = b"".join(a.astype("<f2").tobytes() for a in f16_list)
    raw = bytes(header) + payload
    digest = hashlib.sha256(raw).hexdigest()
    return raw, digest


def unpack_fp16_model(raw: bytes, expected_magic: bytes) -> list[np.ndarray]:
    if len(raw) < 16 or raw[:8] != expected_magic:
        raise ValueError("Invalid model magic")
    ver, n_tensors = struct.unpack_from("<II", raw, 8)
    if ver != 1:
        raise ValueError(f"Unsupported version: {ver}")
    offset = 16
    counts = []
    for _ in range(n_tensors):
        (c,) = struct.unpack_from("<I", raw, offset)
        counts.append(c)
        offset += 4
    total_elems = sum(counts)
    if len(raw) != offset + total_elems * 2:
        raise ValueError("Model byte length mismatch")
    out = []
    for c in counts:
        arr = np.frombuffer(raw, dtype="<f2", count=c, offset=offset).astype(np.float32)
        out.append(arr)
        offset += c * 2
    return out


def resize_crop_rgb(
    rgb_uint8: np.ndarray,
    dst_h: int,
    dst_w: int,
    x0: float = 0.0,
    y0: float = 0.0,
    x1: float = 1.0,
    y1: float = 1.0,
) -> np.ndarray:
    """Deterministic 2x2 supersampled bilinear RGB crop/resize matching CnnOps.java.

    Args:
      rgb_uint8: [H, W, 3] uint8 RGB image.
      dst_h, dst_w: output height and width.
      x0, y0, x1, y1: normalized [0..1] crop coordinates.
    Returns:
      float32 array [dst_h, dst_w, 3] in [0, 1].
    """
    src_h, src_w, _ = rgb_uint8.shape
    src = rgb_uint8.astype(np.float32)
    px0 = float(np.float32(x0 * src_w))
    py0 = float(np.float32(y0 * src_h))
    pw = float(np.float32((x1 - x0) * src_w))
    ph = float(np.float32((y1 - y0) * src_h))
    if pw <= 1.0 or ph <= 1.0:
        return np.zeros((dst_h, dst_w, 3), dtype=np.float32)

    offsets = np.array([0.25, 0.75], dtype=np.float32)
    oy = np.arange(dst_h, dtype=np.float32)[:, None]
    ox = np.arange(dst_w, dtype=np.float32)[:, None]

    # [dst_h, 2] and [dst_w, 2] sample coordinates in source pixel space
    sy = py0 + (oy + offsets[None, :]) * np.float32(ph / dst_h) - np.float32(0.5)
    sx = px0 + (ox + offsets[None, :]) * np.float32(pw / dst_w) - np.float32(0.5)
    sy = np.clip(sy, np.float32(0.0), np.float32(src_h - 1.0))
    sx = np.clip(sx, np.float32(0.0), np.float32(src_w - 1.0))

    iy0 = np.floor(sy).astype(np.int32)
    ix0 = np.floor(sx).astype(np.int32)
    iy1 = np.minimum(iy0 + 1, src_h - 1)
    ix1 = np.minimum(ix0 + 1, src_w - 1)
    fy = (sy - iy0.astype(np.float32)).astype(np.float32)
    fx = (sx - ix0.astype(np.float32)).astype(np.float32)

    acc = np.zeros((dst_h, dst_w, 3), dtype=np.float32)
    for ky in range(2):
        y_a = iy0[:, ky][:, None]
        y_b = iy1[:, ky][:, None]
        wy1 = fy[:, ky][:, None, None]
        wy0 = np.float32(1.0) - wy1
        for kx in range(2):
            x_a = ix0[:, kx][None, :]
            x_b = ix1[:, kx][None, :]
            wx1 = fx[:, kx][None, :, None]
            wx0 = np.float32(1.0) - wx1
            c00 = src[y_a, x_a]
            c01 = src[y_a, x_b]
            c10 = src[y_b, x_a]
            c11 = src[y_b, x_b]
            top = c00 * wx0 + c01 * wx1
            bot = c10 * wx0 + c11 * wx1
            acc = acc + (top * wy0 + bot * wy1)
    return (acc * np.float32(1.0 / (4.0 * 255.0))).astype(np.float32)


def conv2d_nhwc(
    x: np.ndarray,
    w: np.ndarray,
    b: np.ndarray,
    stride_h: int = 1,
    stride_w: int = 1,
    pad_h: int = 1,
    pad_w: int = 1,
    relu: bool = True,
) -> np.ndarray:
    """Reference float32 NHWC Conv2D matching CnnOps.java loop order."""
    in_h, in_w, in_c = x.shape
    kh, kw, w_ic, out_c = w.shape
    assert in_c == w_ic
    out_h = (in_h + 2 * pad_h - kh) // stride_h + 1
    out_w = (in_w + 2 * pad_w - kw) // stride_w + 1
    if pad_h > 0 or pad_w > 0:
        xp = np.pad(x, ((pad_h, pad_h), (pad_w, pad_w), (0, 0)), mode="constant")
    else:
        xp = x
    out = np.broadcast_to(b.astype(np.float32), (out_h, out_w, out_c)).copy()
    for ky in range(kh):
        for kx in range(kw):
            patch = xp[ky : ky + out_h * stride_h : stride_h, kx : kx + out_w * stride_w : stride_w, :]
            out += patch @ w[ky, kx]
    if relu:
        out = np.maximum(out, np.float32(0.0))
    return out.astype(np.float32)


def fold_batchnorm(
    w: np.ndarray,
    b: np.ndarray | None,
    gamma: np.ndarray,
    beta: np.ndarray,
    mean: np.ndarray,
    var: np.ndarray,
    eps: float = 1e-5,
) -> tuple[np.ndarray, np.ndarray]:
    """Fold BatchNorm parameters into preceding Conv/Linear weights & bias."""
    scale = gamma / np.sqrt(var + eps)
    if b is None:
        b = np.zeros_like(mean)
    w_fold = w * scale.reshape((1,) * (w.ndim - 1) + (-1,))
    b_fold = (b - mean) * scale + beta
    return round_fp16(w_fold), round_fp16(b_fold)
