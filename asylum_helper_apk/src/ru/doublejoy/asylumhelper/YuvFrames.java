package ru.doublejoy.asylumhelper;

import java.nio.ByteBuffer;

/**
 * RGBA → YUV 4:2:0 для записи «через буфер» (14.12). На BlueStacks единственный кодер OMX.google.h264.encoder
 * со входной поверхностью отдаёт формат и ни одного кадра (журналы 08.12 и 14.12: «Нет выходных видеокадров
 * 6 секунд», 0 частей). Поэтому кадры берутся из того же ImageReader, что и снимки, переводятся здесь в YUV
 * и подаются кодеру обычными входными буферами. Чистая логика без Android — тестируется на JVM.
 */
final class YuvFrames {
    final int w, h;
    final byte[] y, u, v;

    YuvFrames(int w, int h) {
        if (w <= 0 || h <= 0 || (w & 1) != 0 || (h & 1) != 0) throw new IllegalArgumentException("size " + w + "x" + h);
        this.w = w; this.h = h;
        y = new byte[w * h]; u = new byte[w * h / 4]; v = new byte[w * h / 4];
    }

    private byte[] row0 = new byte[0], row1 = new byte[0];

    /** BT.601 limited range (как у H.264 по умолчанию). src — плоскость RGBA_8888, берётся левый верхний w×h.
     * Строки копируются в массив целиком: ≈1 млн пикселей 720×1280 за десятки мс даже на эмуляторе. */
    void fromRgba(ByteBuffer src, int rowStride, int pixelStride) {
        ByteBuffer b = src.duplicate();
        int base = b.position(), need = (w - 1) * pixelStride + 4, cw = w / 2;
        if (row0.length < need) { row0 = new byte[need]; row1 = new byte[need]; }
        for (int pair = 0; pair < h / 2; pair++) {
            b.position(base + (pair * 2) * rowStride); b.get(row0, 0, need);
            b.position(base + (pair * 2 + 1) * rowStride); b.get(row1, 0, need);
            int yo0 = pair * 2 * w, yo1 = yo0 + w, co = pair * cw;
            for (int col = 0; col < cw; col++) {
                int p0 = col * 2 * pixelStride, p1 = p0 + pixelStride;
                int r00 = row0[p0] & 255, g00 = row0[p0 + 1] & 255, b00 = row0[p0 + 2] & 255;
                int r01 = row0[p1] & 255, g01 = row0[p1 + 1] & 255, b01 = row0[p1 + 2] & 255;
                int r10 = row1[p0] & 255, g10 = row1[p0 + 1] & 255, b10 = row1[p0 + 2] & 255;
                int r11 = row1[p1] & 255, g11 = row1[p1 + 1] & 255, b11 = row1[p1 + 2] & 255;
                y[yo0 + 2 * col] = luma(r00, g00, b00);
                y[yo0 + 2 * col + 1] = luma(r01, g01, b01);
                y[yo1 + 2 * col] = luma(r10, g10, b10);
                y[yo1 + 2 * col + 1] = luma(r11, g11, b11);
                int r = (r00 + r01 + r10 + r11) >> 2, g = (g00 + g01 + g10 + g11) >> 2, bl = (b00 + b01 + b10 + b11) >> 2;
                u[co + col] = (byte) (((-38 * r - 74 * g + 112 * bl + 128) >> 8) + 128);
                v[co + col] = (byte) (((112 * r - 94 * g - 18 * bl + 128) >> 8) + 128);
            }
        }
    }
    private static byte luma(int r, int g, int b) { return (byte) (((66 * r + 129 * g + 25 * b + 128) >> 8) + 16); }

    /** Записать плоскость в буфер кодера с его шагами строки/пикселя (Image.Plane входного буфера). */
    static void writePlane(byte[] src, int sw, int sh, ByteBuffer dst, int rowStride, int pixelStride) {
        int base = dst.position();
        for (int row = 0; row < sh; row++) {
            int d = base + row * rowStride, s = row * sw;
            if (pixelStride == 1) {
                ByteBuffer line = dst.duplicate(); line.position(d); line.put(src, s, sw);
            } else {
                for (int col = 0; col < sw; col++) dst.put(d + col * pixelStride, src[s + col]);
            }
        }
    }

    /** Цветовые форматы ByteBuffer-входа (MediaCodecInfo.CodecCapabilities), когда у кодера нет getInputImage. */
    static final int I420 = 19, NV12 = 21, FLEXIBLE = 0x7F420888;

    /** Сплошной буфер: I420 — Y,U,V; NV12 — Y, затем UV через один. Возвращает размер. */
    int writeContiguous(ByteBuffer dst, int colorFormat) {
        int base = dst.position(), ys = w * h, cs = ys / 4;
        ByteBuffer d = dst.duplicate(); d.position(base); d.put(y);
        if (colorFormat == NV12) {
            for (int i = 0; i < cs; i++) { dst.put(base + ys + 2 * i, u[i]); dst.put(base + ys + 2 * i + 1, v[i]); }
        } else {
            d.put(u); d.put(v);
        }
        return ys + 2 * cs;
    }

    /** Предпочтение формата входа: гибкий, затем I420, затем NV12; 0 — ничего подходящего. */
    static int pickColorFormat(int[] supported) {
        int best = 0;
        if (supported == null) return 0;
        for (int f : supported) {
            if (f == FLEXIBLE) return FLEXIBLE;
            if (f == I420) best = I420;
            else if (f == NV12 && best == 0) best = NV12;
        }
        return best;
    }
}
