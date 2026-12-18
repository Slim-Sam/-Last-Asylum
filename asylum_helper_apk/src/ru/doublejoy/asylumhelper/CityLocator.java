package ru.doublejoy.asylumhelper;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.zip.GZIPInputStream;

/**
 * «Где я в городе?» по одному кадру (16.12, игрок: скрипт должен по одному снимку понимать, где он, и куда двигаться).
 *
 * Эталон — склейка трёх обходов 14.12 (BlueStacks 720x1280, отдаление до упора) в координатах карты
 * {@code helper_scripts/city_map/buildings_bluestacks.json}: серый, клетка 4 px ({@code city_ref_bs.bin}, собирает
 * {@code scripts/vision_detector/building_id/city_ref.py}). Кадр переводится в единицы карты (телефон: город
 * масштабирован по высоте, {@link BuildingId#worldScale}), интерфейс по краям вырезается, и камера ищется
 * нормированной корреляцией: грубо по клеткам 16 px по всей карте, затем точно по клеткам 4 px рядом.
 * Ответ — положение камеры (точка карты в левом верхнем углу кадра): точка кадра (x, y) = камера + (x, y) / масштаб.
 * Класс чистый (без Android, кроме загрузки из assets), проверяется на JVM.
 */
final class CityLocator {
    static final String ASSET_NAME = "city_ref_bs.bin";
    /** Ниже — не узнано (пустой снег, туман, окно поверх города). На обходах 14–15.12 верные ответы ≥ 0,74. */
    static final float MIN_SCORE = 0.6f;
    private static final int POOL = 4;

    final int step, x0, y0, w, h;
    private final float[] ref; private final boolean[] has;
    private final float[] refC; private final boolean[] hasC; private final int wc, hc;

    static final class Fix {
        final float camX, camY, score;
        Fix(float camX, float camY, float score) { this.camX = camX; this.camY = camY; this.score = score; }
        boolean ok() { return score >= MIN_SCORE; }
    }

    private static volatile CityLocator cached;

    static CityLocator get(Context ctx) throws IOException {
        CityLocator c = cached;
        if (c != null) return c;
        synchronized (CityLocator.class) {
            if (cached == null) {
                try (InputStream in = ctx.getAssets().open(ASSET_NAME)) { cached = fromGzip(readAll(in)); }
            }
            return cached;
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(); byte[] buf = new byte[16384]; int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    static CityLocator fromGzip(byte[] gz) throws IOException {
        try (InputStream in = new GZIPInputStream(new java.io.ByteArrayInputStream(gz))) { return fromRaw(readAll(in)); }
    }

    static CityLocator fromRaw(byte[] raw) {
        ByteBuffer b = ByteBuffer.wrap(raw);
        if (raw.length < 28 || raw[0] != 'C' || raw[1] != 'R' || raw[2] != 'E' || raw[3] != 'F') throw new IllegalArgumentException("not CREF");
        b.position(4);
        int ver = b.getInt(), step = b.getInt(), x0 = b.getInt(), y0 = b.getInt(), w = b.getInt(), h = b.getInt();
        if (ver != 1 || step < 1 || w <= 0 || h <= 0 || raw.length != 28 + w * h) throw new IllegalArgumentException("bad CREF header");
        return new CityLocator(raw, step, x0, y0, w, h);
    }

    private CityLocator(byte[] raw, int step, int x0, int y0, int w, int h) {
        this.step = step; this.x0 = x0; this.y0 = y0; this.w = w; this.h = h;
        ref = new float[w * h]; has = new boolean[w * h];
        for (int i = 0; i < w * h; i++) { int v = raw[28 + i] & 255; ref[i] = v; has[i] = v > 0; }
        wc = w / POOL; hc = h / POOL;
        refC = new float[wc * hc]; hasC = new boolean[wc * hc];
        pool(ref, has, w, h, refC, hasC, wc, hc);
    }

    private static void pool(float[] a, boolean[] m, int aw, int ah, float[] out, boolean[] outM, int ow, int oh) {
        for (int y = 0; y < oh; y++) for (int x = 0; x < ow; x++) {
            float s = 0; int n = 0;
            for (int dy = 0; dy < POOL; dy++) for (int dx = 0; dx < POOL; dx++) {
                int i = (y * POOL + dy) * aw + x * POOL + dx;
                if (m[i]) { s += a[i]; n++; }
            }
            out[y * ow + x] = n > 0 ? s / n : 0; outM[y * ow + x] = n >= POOL * POOL * 3 / 4;
        }
    }

    /**
     * Середина кадра без интерфейса города (в пикселях кадра; интерфейс масштабируется по ширине): слева кнопки,
     * сверху ресурсы и события, справа значки событий и «Альянс/Почта/Сумка», снизу задание и чат.
     * uiTop — сдвиг верхнего интерфейса (вырез телефона): верх рамки аватара минус 9 px BlueStacks.
     */
    static boolean cityArea(float sx, float sy, int w, int h, float uiTop) {
        float s = w / 720f, x = sx / s, yt = (sy - uiTop) / s, yb = (h - sy) / s;
        if (x < 100 || x >= 600 || yt < 190 || yb < 235) return false;
        if (x >= 500 && yt < 490) return false;
        return !(x >= 520 && yb < 420);
    }

    /** uiTop из верха рамки аватара ({@link HelperScript#avatarTop}); -1 — не известен (берётся 0). */
    static float uiTop(int avatarTop, int w) { return avatarTop < 0 ? 0 : Math.max(0, avatarTop - 9 * (w / 720f)); }

    /** Камера по кадру argb (w×h). null — кадр не город (слишком мало города в кадре). */
    Fix locate(int[] argb, int fw, int fh, float uiTop) {
        if (argb == null || fw < 200 || fh < fw) return null;
        float k = BuildingId.worldScale(fw, fh);
        int nu = (int) (fw / k / step), nv = (int) (fh / k / step);
        float[] p = new float[nu * nv]; boolean[] pm = new boolean[nu * nv];
        int half = Math.max(1, Math.round(step * k / 2)), sub = Math.max(1, Math.round(k));
        int valid = 0;
        for (int v = 0; v < nv; v++) for (int u = 0; u < nu; u++) {
            float sx = u * step * k, sy = v * step * k;
            if (!cityArea(sx, sy, fw, fh, uiTop)) continue;
            int cx = Math.round(sx), cy = Math.round(sy);
            if (cx - half < 0 || cy - half < 0 || cx + half > fw || cy + half > fh) continue;
            long s = 0; int n = 0;
            for (int y = cy - half; y < cy + half; y += sub) for (int x = cx - half; x < cx + half; x += sub) {
                int c = argb[y * fw + x];
                s += (((c >> 16) & 255) * 299 + ((c >> 8) & 255) * 587 + (c & 255) * 114) / 1000; n++;
            }
            p[v * nu + u] = s / (float) n; pm[v * nu + u] = true; valid++;
        }
        if (valid < 200) return null;
        int nuc = nu / POOL, nvc = nv / POOL;
        float[] pc = new float[nuc * nvc]; boolean[] pmc = new boolean[nuc * nvc];
        pool(p, pm, nu, nv, pc, pmc, nuc, nvc);
        int minC = 0; for (boolean b : pmc) if (b) minC++;
        float best = -2; int bx = 0, by = 0;
        for (int oy = -nvc / 2; oy <= hc - nvc / 2; oy++) for (int ox = -nuc / 2; ox <= wc - nuc / 2; ox++) {
            float s = ncc(pc, pmc, nuc, nvc, refC, hasC, wc, hc, ox, oy, minC * 0.35f);
            if (s > best) { best = s; bx = ox; by = oy; }
        }
        float fine = -2; int fx = bx * POOL, fy = by * POOL;
        for (int oy = by * POOL - 6; oy <= by * POOL + 6; oy++) for (int ox = bx * POOL - 6; ox <= bx * POOL + 6; ox++) {
            float s = ncc(p, pm, nu, nv, ref, has, w, h, ox, oy, valid * 0.35f);
            if (s > fine) { fine = s; fx = ox; fy = oy; }
        }
        return new Fix(x0 + fx * step, y0 + fy * step, fine);
    }

    private static float ncc(float[] a, boolean[] am, int aw, int ah, float[] r, boolean[] rm, int rw, int rh, int ox, int oy, float minN) {
        double sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0; int n = 0;
        for (int v = 0; v < ah; v++) {
            int ry = oy + v; if (ry < 0 || ry >= rh) continue;
            for (int u = 0; u < aw; u++) {
                int rx = ox + u; if (rx < 0 || rx >= rw) continue;
                int i = v * aw + u, j = ry * rw + rx;
                if (!am[i] || !rm[j]) continue;
                double x = a[i], y = r[j];
                sa += x; sb += y; saa += x * x; sbb += y * y; sab += x * y; n++;
            }
        }
        if (n < minN || n < 20) return -2;
        double va = saa - sa * sa / n, vb = sbb - sb * sb / n;
        if (va <= 1e-6 || vb <= 1e-6) return -2;
        return (float) ((sab - sa * sb / n) / Math.sqrt(va * vb));
    }

    /** Точка карты → пиксель кадра при камере fix. */
    static float[] toScreen(float mapX, float mapY, Fix fix, int fw, int fh) {
        float k = BuildingId.worldScale(fw, fh);
        return new float[]{(mapX - fix.camX) * k, (mapY - fix.camY) * k};
    }
}
