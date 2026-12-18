package ru.doublejoy.asylumhelper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Чисто-Java (Java 8, без нативных .so и внешних библиотек) примитивы 2D-CNN:
 * загрузка компактных весов IEEE-754 float16 с проверкой SHA-256 и конечности,
 * детерминированное 2×2-билинейное масштабирование RGB и свёртки NHWC.
 */
final class CnnOps {
    private static final int MAX_MODEL_BYTES = 4 * 1024 * 1024;
    private static final int MAX_DIM = 4096;
    private static final long MAX_PIXELS = 12_000_000L;

    private CnnOps() {}

    static byte[] readStreamLimited(InputStream input, int maxBytes) throws IOException {
        if (input == null) throw new IOException("Поток весов модели пуст");
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) throw new IOException("Размер модели превышает лимит");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    static String sha256Hex(byte[] bytes) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder(64);
            for (byte b : digest) sb.append(String.format(Locale.ROOT, "%02x", b & 255));
            return sb.toString();
        } catch (Exception e) {
            throw new IOException("SHA-256 недоступен", e);
        }
    }

    /** Exact IEEE-754 binary16 -> binary32 conversion matching numpy.float16.astype(float32). */
    static float halfToFloat(short halfBits) throws IOException {
        int h = halfBits & 0xFFFF;
        int sign = (h & 0x8000) << 16;
        int exp = (h >>> 10) & 0x1F;
        int mant = h & 0x03FF;
        int bits;
        if (exp == 0) {
            if (mant == 0) {
                bits = sign;
            } else {
                exp = 1;
                while ((mant & 0x0400) == 0) {
                    mant <<= 1;
                    exp--;
                }
                mant &= 0x03FF;
                bits = sign | ((exp + 127 - 15) << 23) | (mant << 13);
            }
        } else if (exp == 31) {
            throw new IOException("Неконечный вес float16 в модели");
        } else {
            bits = sign | ((exp + 127 - 15) << 23) | (mant << 13);
        }
        float val = Float.intBitsToFloat(bits);
        if (Float.isNaN(val) || Float.isInfinite(val)) throw new IOException("Неконечный вес модели");
        return val;
    }

    static float[][] unpackFp16Model(InputStream input, String expectedMagic, String expectedSha256, int[] expectedCounts)
            throws IOException {
        byte[] raw = readStreamLimited(input, MAX_MODEL_BYTES);
        if (expectedSha256 != null && !expectedSha256.isEmpty() && !sha256Hex(raw).equals(expectedSha256)) {
            throw new IOException("Контрольная сумма модели не совпадает");
        }
        return unpackFp16Bytes(raw, expectedMagic, expectedCounts);
    }

    static float[][] unpackFp16Bytes(byte[] raw, String expectedMagic, int[] expectedCounts) throws IOException {
        if (raw == null || expectedMagic == null || expectedMagic.length() != 8 || raw.length < 16 || raw.length > MAX_MODEL_BYTES) {
            throw new IOException("Некорректный размер или заголовок модели");
        }
        for (int i = 0; i < 8; i++) {
            if (raw[i] != (byte) expectedMagic.charAt(i)) {
                throw new IOException("Неверная сигнатура модели");
            }
        }
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.position(8);
        int version = bb.getInt();
        int numTensors = bb.getInt();
        if (version != 1) throw new IOException("Неподдерживаемая версия формата модели: " + version);
        if (numTensors <= 0 || numTensors > 64 || 16L + numTensors * 4L > raw.length)
            throw new IOException("Некорректное число тензоров модели: " + numTensors);
        if (expectedCounts != null && numTensors != expectedCounts.length) {
            throw new IOException("Неожиданное число тензоров модели: " + numTensors);
        }
        if (raw.length < 16 + numTensors * 4) throw new IOException("Усечённая таблица тензоров");
        int[] counts = new int[numTensors];
        long totalElems = 0;
        for (int i = 0; i < numTensors; i++) {
            int c = bb.getInt();
            if (c <= 0 || c > 2_000_000) throw new IOException("Недопустимый размер тензора");
            if (expectedCounts != null && c != expectedCounts[i]) {
                throw new IOException("Несовпадение размера тензора #" + i + ": " + c + " != " + expectedCounts[i]);
            }
            counts[i] = c;
            totalElems += c;
        }
        long expectedBytes = 16L + numTensors * 4L + totalElems * 2L;
        if (raw.length != expectedBytes) {
            throw new IOException("Длина файла модели не совпадает: " + raw.length + " != " + expectedBytes);
        }
        float[][] tensors = new float[numTensors][];
        for (int i = 0; i < numTensors; i++) {
            float[] t = new float[counts[i]];
            for (int j = 0; j < t.length; j++) {
                t[j] = halfToFloat(bb.getShort());
            }
            tensors[i] = t;
        }
        return tensors;
    }

    static void validateFrame(int srcW, int srcH, int[] argb) throws IOException {
        if (srcW < 32 || srcH < 32 || srcW > MAX_DIM || srcH > MAX_DIM
                || (long) srcW * srcH > MAX_PIXELS
                || argb == null || argb.length != srcW * srcH) {
            throw new IOException("Неподдерживаемый размер кадра: " + srcW + "x" + srcH);
        }
    }

    /**
     * Детерминированная выборка области [x0..x1]×[y0..y1] (в долях 0..1) в NHWC [dstH, dstW, 3]
     * с 2×2-суперсэмплингом билинейной интерполяции (совпадает с cnn_ops.resize_crop_rgb).
     */
    static float[] resizeCropRgb(int[] argb, int srcW, int srcH, int dstH, int dstW,
                                 float x0, float y0, float x1, float y1) {
        float[] out = new float[dstH * dstW * 3];
        float px0 = x0 * srcW;
        float py0 = y0 * srcH;
        float pw = (x1 - x0) * srcW;
        float ph = (y1 - y0) * srcH;
        if (pw <= 1.0f || ph <= 1.0f) return out;

        final float[] offs = {0.25f, 0.75f};
        final float stepY = ph / dstH;
        final float stepX = pw / dstW;
        final float maxY = srcH - 1.0f;
        final float maxX = srcW - 1.0f;
        final float invScale = 1.0f / (4.0f * 255.0f);

        int[] iy0 = new int[dstH * 2];
        int[] iy1 = new int[dstH * 2];
        float[] fy1 = new float[dstH * 2];
        for (int oy = 0; oy < dstH; oy++) {
            for (int ky = 0; ky < 2; ky++) {
                float sy = py0 + (oy + offs[ky]) * stepY - 0.5f;
                if (sy < 0f) sy = 0f;
                else if (sy > maxY) sy = maxY;
                int yFloor = (int) Math.floor(sy);
                int idx = oy * 2 + ky;
                iy0[idx] = yFloor;
                iy1[idx] = Math.min(yFloor + 1, srcH - 1);
                fy1[idx] = sy - yFloor;
            }
        }

        int[] ix0 = new int[dstW * 2];
        int[] ix1 = new int[dstW * 2];
        float[] fx1 = new float[dstW * 2];
        for (int ox = 0; ox < dstW; ox++) {
            for (int kx = 0; kx < 2; kx++) {
                float sx = px0 + (ox + offs[kx]) * stepX - 0.5f;
                if (sx < 0f) sx = 0f;
                else if (sx > maxX) sx = maxX;
                int xFloor = (int) Math.floor(sx);
                int idx = ox * 2 + kx;
                ix0[idx] = xFloor;
                ix1[idx] = Math.min(xFloor + 1, srcW - 1);
                fx1[idx] = sx - xFloor;
            }
        }

        for (int oy = 0; oy < dstH; oy++) {
            for (int ox = 0; ox < dstW; ox++) {
                float accR = 0f, accG = 0f, accB = 0f;
                for (int ky = 0; ky < 2; ky++) {
                    int yIdx = oy * 2 + ky;
                    int rowA = iy0[yIdx] * srcW;
                    int rowB = iy1[yIdx] * srcW;
                    float wy1 = fy1[yIdx];
                    float wy0 = 1.0f - wy1;
                    for (int kx = 0; kx < 2; kx++) {
                        int xIdx = ox * 2 + kx;
                        int xa = ix0[xIdx];
                        int xb = ix1[xIdx];
                        float wx1 = fx1[xIdx];
                        float wx0 = 1.0f - wx1;

                        int p00 = argb[rowA + xa];
                        int p01 = argb[rowA + xb];
                        int p10 = argb[rowB + xa];
                        int p11 = argb[rowB + xb];

                        float rTop = ((p00 >>> 16) & 255) * wx0 + ((p01 >>> 16) & 255) * wx1;
                        float rBot = ((p10 >>> 16) & 255) * wx0 + ((p11 >>> 16) & 255) * wx1;
                        accR += rTop * wy0 + rBot * wy1;

                        float gTop = ((p00 >>> 8) & 255) * wx0 + ((p01 >>> 8) & 255) * wx1;
                        float gBot = ((p10 >>> 8) & 255) * wx0 + ((p11 >>> 8) & 255) * wx1;
                        accG += gTop * wy0 + gBot * wy1;

                        float bTop = (p00 & 255) * wx0 + (p01 & 255) * wx1;
                        float bBot = (p10 & 255) * wx0 + (p11 & 255) * wx1;
                        accB += bTop * wy0 + bBot * wy1;
                    }
                }
                int base = (oy * dstW + ox) * 3;
                out[base] = accR * invScale;
                out[base + 1] = accG * invScale;
                out[base + 2] = accB * invScale;
            }
        }
        return out;
    }

    /** NHWC 2D convolution: weights layout [kh, kw, inC, outC], bias [outC]. */
    static float[] conv2d(float[] input, int inH, int inW, int inC,
                          float[] weights, float[] bias,
                          int kh, int kw, int outC,
                          int strideH, int strideW, int padH, int padW,
                          boolean relu) {
        int outH = (inH + 2 * padH - kh) / strideH + 1;
        int outW = (inW + 2 * padW - kw) / strideW + 1;
        float[] out = new float[outH * outW * outC];
        for (int oy = 0; oy < outH; oy++) {
            int inYBase = oy * strideH - padH;
            for (int ox = 0; ox < outW; ox++) {
                int inXBase = ox * strideW - padW;
                int outBase = (oy * outW + ox) * outC;
                System.arraycopy(bias, 0, out, outBase, outC);
                for (int ky = 0; ky < kh; ky++) {
                    int iy = inYBase + ky;
                    if (iy < 0 || iy >= inH) continue;
                    for (int kx = 0; kx < kw; kx++) {
                        int ix = inXBase + kx;
                        if (ix < 0 || ix >= inW) continue;
                        int inBase = (iy * inW + ix) * inC;
                        int wKernelBase = ((ky * kw + kx) * inC) * outC;
                        for (int ic = 0; ic < inC; ic++) {
                            float v = input[inBase + ic];
                            if (v == 0f) continue;
                            int wOff = wKernelBase + ic * outC;
                            for (int oc = 0; oc < outC; oc++) {
                                out[outBase + oc] += v * weights[wOff + oc];
                            }
                        }
                    }
                }
                if (relu) {
                    for (int oc = 0; oc < outC; oc++) {
                        if (out[outBase + oc] < 0f) out[outBase + oc] = 0f;
                    }
                }
            }
        }
        return out;
    }

    /** Linear layer: x [inDim], weights [inDim, outDim], bias [outDim]. */
    static float[] dense(float[] x, float[] weights, float[] bias, int inDim, int outDim, boolean relu) {
        float[] out = bias.clone();
        for (int i = 0; i < inDim; i++) {
            float v = x[i];
            if (v == 0f) continue;
            int wOff = i * outDim;
            for (int j = 0; j < outDim; j++) {
                out[j] += v * weights[wOff + j];
            }
        }
        if (relu) {
            for (int j = 0; j < outDim; j++) {
                if (out[j] < 0f) out[j] = 0f;
            }
        }
        return out;
    }

    static float sigmoid(float z) {
        if (z >= 0f) {
            float ez = (float) Math.exp(-z);
            return 1.0f / (1.0f + ez);
        }
        float ez = (float) Math.exp(z);
        return ez / (1.0f + ez);
    }

    static float[] softmax(float[] logits) {
        float max = Float.NEGATIVE_INFINITY;
        for (float v : logits) if (v > max) max = v;
        float[] p = new float[logits.length];
        float sum = 0f;
        for (int i = 0; i < logits.length; i++) {
            p[i] = (float) Math.exp(logits[i] - max);
            sum += p[i];
        }
        if (sum > 0f) {
            for (int i = 0; i < p.length; i++) p[i] /= sum;
        }
        return p;
    }

    static void softmaxInPlace(float[] logits) {
        float[] p = softmax(logits);
        System.arraycopy(p, 0, logits, 0, logits.length);
    }

    static void globalAvgPool(float[] feat, int h, int w, int c, float[] out) {
        java.util.Arrays.fill(out, 0f);
        int spatial = h * w;
        if (spatial <= 0) return;
        for (int i = 0; i < spatial; i++) {
            int base = i * c;
            for (int ch = 0; ch < c; ch++) {
                out[ch] += feat[base + ch];
            }
        }
        float inv = 1.0f / spatial;
        for (int ch = 0; ch < c; ch++) out[ch] *= inv;
    }

    static void l2Normalize(float[] vec) {
        float sq = 0f;
        for (int i = 0; i < vec.length; i++) sq += vec[i] * vec[i];
        float inv = 1.0f / (float) Math.sqrt(Math.max(sq, 1e-12f));
        for (int i = 0; i < vec.length; i++) vec[i] *= inv;
    }

    static void linear(float[] x, int inDim, float[] weights, float[] bias, int outDim, float[] out) {
        System.arraycopy(bias, 0, out, 0, outDim);
        for (int i = 0; i < inDim; i++) {
            float v = x[i];
            if (v == 0f) continue;
            int wOff = i * outDim;
            for (int j = 0; j < outDim; j++) {
                out[j] += v * weights[wOff + j];
            }
        }
    }

    /** Runtime assets are pinned separately from fromBytes, which also accepts research models. */
    // ---------- обновлённые сети (14.12): проверенная копия в filesDir/models вместо встроенной ----------
    // Каталог задаёт App при старте; в тестах JVM он не задан — используются только встроенные веса.
    private static volatile java.io.File overrideDir;
    static void setModelOverrideDir(java.io.File dir) { overrideDir = dir; }
    static java.io.File modelOverrideDir() { return overrideDir; }

    /**
     * Веса, установленные ModelUpdates после проверки на эталонных кадрах, или null — тогда встроенные.
     * Файл принимается, только если его SHA-256 совпадает с записанным при установке (порча/подмена → встроенные).
     */
    static byte[] overrideModel(String assetName) {
        java.io.File dir = overrideDir;
        if (dir == null || assetName == null || assetName.indexOf('/') >= 0) return null;
        java.io.File f = new java.io.File(dir, assetName), sha = new java.io.File(dir, assetName + ".sha256");
        if (!f.isFile() || !sha.isFile()) return null;
        try {
            String want = new String(readStreamLimited(new java.io.FileInputStream(sha), 128), java.nio.charset.StandardCharsets.US_ASCII).trim();
            byte[] raw = readStreamLimited(new java.io.FileInputStream(f), MAX_MODEL_BYTES);
            return want.length() == 64 && sha256Hex(raw).equals(want) ? raw : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
    /** Установленная копия не разобралась — удалить, чтобы всегда работали встроенные веса. */
    static void rejectOverride(String assetName) {
        java.io.File dir = overrideDir;
        if (dir == null || assetName == null || assetName.indexOf('/') >= 0) return;
        new java.io.File(dir, assetName + ".sha256").delete();
        new java.io.File(dir, assetName).delete();
    }
    static int maxModelBytes() { return MAX_MODEL_BYTES; }

    static byte[] readPinnedModel(InputStream input, String sha256) throws IOException {
        byte[] raw = readStreamLimited(input, MAX_MODEL_BYTES);
        if (!sha256Hex(raw).equals(sha256)) throw new IOException("Контрольная сумма модели не совпадает");
        return raw;
    }

    static void validateTensorSizes(float[][] tensors, int[] counts) {
        if (tensors == null || tensors.length != counts.length)
            throw new IllegalArgumentException("Неожиданное число тензоров модели");
        for (int i = 0; i < counts.length; i++) {
            if (tensors[i] == null || tensors[i].length != counts[i])
                throw new IllegalArgumentException("Неверный размер тензора модели #" + i);
        }
    }

    static float[][] unpackModel(byte[] raw, String expectedMagic) {
        try {
            return unpackFp16Bytes(raw, expectedMagic, null);
        } catch (IOException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    /** Sub-rectangle Bitmap overload matching resizeCropRgb(int[], srcW, srcH, ...) without full-frame allocation. */
    static float[] resizeCropRgb(android.graphics.Bitmap bm, int dstH, int dstW,
                                 float x0, float y0, float x1, float y1, float[] reuseOut) {
        float[] out = (reuseOut != null && reuseOut.length == dstH * dstW * 3)
            ? reuseOut : new float[dstH * dstW * 3];
        if (bm == null) return out;
        int srcW = bm.getWidth();
        int srcH = bm.getHeight();
        float px0 = x0 * srcW;
        float py0 = y0 * srcH;
        float pw = (x1 - x0) * srcW;
        float ph = (y1 - y0) * srcH;
        if (pw <= 1.0f || ph <= 1.0f || srcW <= 1 || srcH <= 1) {
            java.util.Arrays.fill(out, 0f);
            return out;
        }
        int subX0 = Math.max(0, (int) Math.floor(px0) - 1);
        int subY0 = Math.max(0, (int) Math.floor(py0) - 1);
        int subX1 = Math.min(srcW, (int) Math.ceil(px0 + pw) + 2);
        int subY1 = Math.min(srcH, (int) Math.ceil(py0 + ph) + 2);
        int subW = subX1 - subX0;
        int subH = subY1 - subY0;
        if (subW <= 0 || subH <= 0) {
            // A crop entirely outside the frame must not return stale data from a reused buffer.
            java.util.Arrays.fill(out, 0f);
            return out;
        }
        int[] subArgb = new int[subW * subH];
        bm.getPixels(subArgb, 0, subW, subX0, subY0, subW, subH);

        float[] computed = resizeCropRgb(
            subArgb, subW, subH, dstH, dstW,
            (px0 - subX0) / subW, (py0 - subY0) / subH,
            (px0 + pw - subX0) / subW, (py0 + ph - subY0) / subH
        );
        System.arraycopy(computed, 0, out, 0, out.length);
        return out;
    }
}
