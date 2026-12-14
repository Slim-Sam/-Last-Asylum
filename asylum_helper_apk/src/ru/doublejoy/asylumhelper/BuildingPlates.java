package ru.doublejoy.asylumhelper;

import java.util.ArrayList;
import java.util.List;

/**
 * Подписи зданий в городе (запрос 14.12: «заходить в здания»). У каждого здания под ним — тёмная
 * полупрозрачная полоса с белым текстом («Мастерская ворона», «Лазарет»). По подписи находим точку
 * касания — на корпусе здания чуть выше подписи.
 *
 * Только чтение пикселей, без Android: кадр приводится к ширине 720 (как сканы города), пороги в этих
 * пикселях. Зоны интерфейса (ресурсы, события справа, кнопки слева/справа, задание и чат внизу) исключены.
 * Если над подписью есть яркий жёлто-оранжевый или зелёный значок (готовый сбор, бой, помощь, «готово»),
 * здание пропускается целиком: нажатие могло бы попасть в значок и что-то получить/запустить.
 *
 * Эталон — /tmp/plates/ref.py (numpy/scipy) на снимках обхода 14.12; тест — scripts/test_building_plates.py.
 */
final class BuildingPlates {
    private BuildingPlates() { }

    static final int W = 720;
    /** Касание — на столько пикселей (при ширине 720) выше верхнего края подписи. */
    static final int TAP_ABOVE = 45;

    static final class Target {
        final int x0, y0, x1, y1;   // подпись, пиксели кадра ширины 720
        final int tapX, tapY;       // точка касания там же
        final boolean skip;         // над подписью яркий значок — не нажимать
        final float fx, fy;         // точка касания в долях кадра
        Target(int x0, int y0, int x1, int y1, int tapX, int tapY, boolean skip, int h) {
            this.x0 = x0; this.y0 = y0; this.x1 = x1; this.y1 = y1; this.tapX = tapX; this.tapY = tapY; this.skip = skip;
            this.fx = tapX / (float) W; this.fy = tapY / (float) h;
        }
    }

    /** Зона интерфейса в пикселях кадра ширины 720 и высоты h. */
    static boolean hud(int cx, int cy, int h) {
        return cy < 175 || cy >= h - 230 || cx < 110 || cx >= 600 || (cx >= 500 && cy < 390);
    }

    /** Приведение кадра к ширине 720 (ближайший пиксель), RGB. */
    static int[] scaled(int[] argb, int w, int h, int[] outH) {
        int nh = Math.max(1, Math.round(h * (W / (float) w)));
        outH[0] = nh;
        if (w == W && h == nh) return argb;
        int[] out = new int[W * nh];
        for (int y = 0; y < nh; y++) {
            int sy = Math.min(h - 1, (int) ((y + 0.5f) * h / nh));
            for (int x = 0; x < W; x++) out[y * W + x] = argb[sy * w + Math.min(w - 1, (int) ((x + 0.5f) * w / W))];
        }
        return out;
    }

    /** Все найденные подписи вне интерфейса, сверху вниз; skip=true — нажимать нельзя. */
    static List<Target> plan(int[] argb, int w, int h) {
        int[] hh = new int[1];
        int[] px = scaled(argb, w, h, hh);
        int H = hh[0];
        int n = W * H;
        int[] L = new int[n];
        boolean[] M = new boolean[n], T = new boolean[n], V = new boolean[n];
        for (int i = 0; i < n; i++) {
            int c = px[i], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b)), sat = mx - mn;
            int l = (r * 299 + g * 587 + b * 114) / 1000;
            L[i] = l;
            T[i] = l >= 195 && sat < 45;
            M[i] = l >= 60 && l <= 145 && sat < 34;
            V[i] = sat >= 110 && mx >= 180 && ((r >= g && g > b) || (g > r && g > b));
        }
        // Гладкость по горизонтали: max |L[x+1]-L[x]| в окне ±2 < 10 (полоса подписи — плавный градиент).
        for (int y = 0; y < H; y++) {
            int row = y * W;
            int[] dx = new int[W];
            for (int x = 0; x < W; x++) dx[x] = Math.abs(L[row + Math.min(W - 1, x + 1)] - L[row + x]);
            for (int x = 0; x < W; x++) {
                if (!M[row + x]) continue;
                int m = 0;
                for (int k = x - 2; k <= x + 2; k++) m = Math.max(m, dx[Math.max(0, Math.min(W - 1, k))]);
                if (m >= 10) M[row + x] = false;
            }
        }
        boolean[] C = new boolean[n];
        for (int i = 0; i < n; i++) C[i] = M[i] || T[i];
        C = erode(dilate(C, H, 3, 7), H, 3, 7);    // закрытие 3×7: текст + полоса → одно пятно
        C = dilate(erode(C, H, 5, 25), H, 5, 25);  // открытие 5×25: остаются только широкие полосы
        List<Target> out = new ArrayList<>();
        int[] lab = new int[n];
        int[] queue = new int[n];
        int next = 0;
        for (int s = 0; s < n; s++) {
            if (!C[s] || lab[s] != 0) continue;
            next++;
            int qh = 0, qt = 0;
            queue[qt++] = s; lab[s] = next;
            int x0 = W, y0 = H, x1 = -1, y1 = -1, area = 0, tCnt = 0, mCnt = 0;
            while (qh < qt) {
                int p = queue[qh++], x = p % W, y = p / W;
                area++; if (T[p]) tCnt++; if (M[p]) mCnt++;
                if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y;
                if (x > 0 && C[p - 1] && lab[p - 1] == 0) { lab[p - 1] = next; queue[qt++] = p - 1; }
                if (x < W - 1 && C[p + 1] && lab[p + 1] == 0) { lab[p + 1] = next; queue[qt++] = p + 1; }
                if (y > 0 && C[p - W] && lab[p - W] == 0) { lab[p - W] = next; queue[qt++] = p - W; }
                if (y < H - 1 && C[p + W] && lab[p + W] == 0) { lab[p + W] = next; queue[qt++] = p + W; }
            }
            int bw = x1 - x0 + 1, bh = y1 - y0 + 1;
            if (bh < 12 || bh > 44 || bw < 50 || bw > 260) continue;
            double tf = tCnt / (double) area, mf = mCnt / (double) area;
            if (tf < 0.04 || tf > 0.45 || mf < 0.45) continue;
            int cx = (x0 + x1 + 1) / 2, tx = cx, ty = y0 - TAP_ABOVE;
            if (hud(cx, (y0 + y1 + 1) / 2, H) || hud(tx, ty, H)) continue;
            boolean skip = vividBlob(V, H, Math.max(0, cx - 60), Math.min(W, cx + 60), Math.max(0, y0 - 130), y0, 60);
            out.add(new Target(x0, y0, x1 + 1, y1 + 1, tx, ty, skip, H));
        }
        out.sort((a, b) -> a.y0 != b.y0 ? Integer.compare(a.y0, b.y0) : Integer.compare(a.x0, b.x0));
        return out;
    }

    /** Есть ли в прямоугольнике связное яркое пятно не меньше minArea (значок над зданием). */
    static boolean vividBlob(boolean[] V, int H, int x0, int x1, int y0, int y1, int minArea) {
        int bw = x1 - x0, bh = y1 - y0;
        if (bw <= 0 || bh <= 0) return false;
        boolean[] seen = new boolean[bw * bh];
        int[] q = new int[bw * bh];
        for (int y = 0; y < bh; y++) for (int x = 0; x < bw; x++) {
            int li = y * bw + x;
            if (seen[li] || !V[(y0 + y) * W + x0 + x]) continue;
            int qh = 0, qt = 0, area = 0;
            q[qt++] = li; seen[li] = true;
            while (qh < qt) {
                int p = q[qh++], px = p % bw, py = p / bw;
                area++;
                if (area >= minArea) return true;
                int[][] nb = {{px - 1, py}, {px + 1, py}, {px, py - 1}, {px, py + 1}};
                for (int[] c : nb) {
                    if (c[0] < 0 || c[0] >= bw || c[1] < 0 || c[1] >= bh) continue;
                    int k = c[1] * bw + c[0];
                    if (!seen[k] && V[(y0 + c[1]) * W + x0 + c[0]]) { seen[k] = true; q[qt++] = k; }
                }
            }
        }
        return false;
    }

    // Морфология прямоугольником kh×kw (центр — как в scipy.ndimage: смещение size//2). За краем — пусто.
    static boolean[] dilate(boolean[] a, int H, int kh, int kw) {
        return separable(a, H, kh, kw, true);
    }
    static boolean[] erode(boolean[] a, int H, int kh, int kw) {
        return separable(a, H, kh, kw, false);
    }
    private static boolean[] separable(boolean[] a, int H, int kh, int kw, boolean dilate) {
        boolean[] t = new boolean[a.length], o = new boolean[a.length];
        // scipy: for size k the window covers offsets [-(k/2), k-1-k/2]; dilation mirrors the structure.
        int lx = kw / 2, rx = kw - 1 - kw / 2, ly = kh / 2, ry = kh - 1 - kh / 2;
        if (dilate) { int s = lx; lx = rx; rx = s; s = ly; ly = ry; ry = s; }
        for (int y = 0; y < H; y++) {
            int row = y * W, cnt = 0;
            int[] pre = new int[W + 1];
            for (int x = 0; x < W; x++) pre[x + 1] = pre[x] + (a[row + x] ? 1 : 0);
            for (int x = 0; x < W; x++) {
                int s = x - lx, e = x + rx;
                int cs = Math.max(0, s), ce = Math.min(W - 1, e);
                cnt = pre[ce + 1] - pre[cs];
                t[row + x] = dilate ? cnt > 0 : (s >= 0 && e < W && cnt == e - s + 1);
            }
        }
        int[] pre = new int[H + 1];
        for (int x = 0; x < W; x++) {
            for (int y = 0; y < H; y++) pre[y + 1] = pre[y] + (t[y * W + x] ? 1 : 0);
            for (int y = 0; y < H; y++) {
                int s = y - ly, e = y + ry;
                int cs = Math.max(0, s), ce = Math.min(H - 1, e);
                int cnt = pre[ce + 1] - pre[cs];
                o[y * W + x] = dilate ? cnt > 0 : (s >= 0 && e < H && cnt == e - s + 1);
            }
        }
        return o;
    }
}
