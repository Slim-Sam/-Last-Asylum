package ru.doublejoy.asylumhelper;

/**
 * Уровень VIP со значка «VIP 11» на экране города (16.12: «его же видно в городе»). Корона с красной лентой лежит
 * под аватаром: лента ≈ top+215…top+255 (top — верх рамки аватара, {@link HelperScript#avatarTop}), x ≈ 15…105 при
 * ширине 720. Буквы и цифры белые на красном.
 *
 * Чтение: красные пиксели дают строки ленты и столбцы, где лента не закрыта (справа её бывает заслоняет портрет);
 * белые пиксели внутри ленты — текст. Цифры — всё правее самого широкого промежутка после «VIP»; они читаются
 * общей CNN строк ({@link RuTextOcrCnn}) по синтетической чистой полосе «белое на чёрном», без фона ленты: по живому
 * кропу CNN даёт мусор («/4,», «мм»). Сомнение — -1 (уровень в базе тогда не меняется).
 */
final class VipBadge {
    private VipBadge() {}

    static final int MAX_LEVEL = 20;
    /** Согласие шаблонов обязательно; ниже порога — отказ. 0.9 отвергало верные «11» на телефоне (0.74). */
    static final float MIN_CONF = 0.5f, TMPL_REJECT = 30f;
    /** Поля синтетической полосы вокруг цифр (доли высоты цифр): при 0,25…0,6 CNN читала «13» и «1» вместо «11». */
    static final float PAD_Y = 0.15f, PAD_X = 0.2f;

    private static boolean red(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r >= 150 && r - g >= 70 && r - b >= 50;
    }

    /** Белый текст ленты: тёплый оттенок допустим (JPEG телефона: ffe0c1), жёлтая корона (b ≈ 0x60) — нет. */
    private static boolean white(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r >= 200 && g >= 175 && b >= 150;
    }

    /** Итог для журнала: уровень (или -1) и почему. */
    static final class Read {
        final int level; final String why; final String raw; final float conf;
        Read(int level, String why, String raw, float conf) { this.level = level; this.why = why; this.raw = raw; this.conf = conf; }
        @Override public String toString() { return level >= 0 ? "VIP " + level + " (" + String.format(java.util.Locale.US, "%.2f", conf) + ")" : "VIP ? " + why + (raw == null ? "" : " «" + raw + "»"); }
    }

    static int read(int[] argb, int w, int h, int avatarTop, RuTextOcrCnn ocr) {
        return readFull(argb, w, h, avatarTop, ocr).level;
    }

    static Read readFull(int[] argb, int w, int h, int avatarTop, RuTextOcrCnn ocr) {
        if (argb == null || ocr == null || avatarTop < 0 || w < 200) return new Read(-1, "нет кадра", null, 0);
        float k = w / 720f;
        int X0 = Math.round(10 * k), X1 = Math.min(w, Math.round(118 * k));
        int Y0 = avatarTop + Math.round(212 * k), Y1 = Math.min(h, avatarTop + Math.round(262 * k));
        int bw = X1 - X0, bh = Y1 - Y0;
        if (bw <= 0 || bh <= 0) return new Read(-1, "нет кадра", null, 0);
        boolean[] rd = new boolean[bw * bh], wt = new boolean[bw * bh];
        for (int y = 0; y < bh; y++) for (int x = 0; x < bw; x++) {
            int c = argb[(Y0 + y) * w + X0 + x];
            rd[y * bw + x] = red(c); wt[y * bw + x] = white(c);
        }
        // строки текста: самый длинный отрезок строк, где белых пикселей ≥ 4·k, с допуском в 1 пустую строку
        int minW = Math.max(3, Math.round(4 * k));
        int ty0 = -1, ty1 = -1, a = -1, lastOk = -1;
        for (int y = 0; y <= bh; y++) {
            int n = 0;
            if (y < bh) for (int x = 0; x < bw; x++) if (wt[y * bw + x]) n++;
            if (y < bh && n >= minW) { if (a < 0) a = y; lastOk = y; continue; }
            if (a >= 0 && (y >= bh || y - lastOk > 1)) {
                if (lastOk - a > ty1 - ty0) { ty0 = a; ty1 = lastOk; }
                a = -1;
            }
        }
        if (ty0 < 0) return new Read(-1, "нет текста", null, 0);
        int th = ty1 - ty0 + 1;
        if (th < Math.round(8 * k) || th > Math.round(18 * k)) return new Read(-1, "высота " + th, null, 0);
        // столбцы ленты: красное прямо над или под строкой текста (справа ленту бывает заслоняет портрет)
        int m = Math.max(2, Math.round(6 * k));
        boolean[] onRibbon = new boolean[bw];
        for (int x = 0; x < bw; x++) {
            boolean up = false, dn = false;
            for (int y = Math.max(0, ty0 - m); y < ty0; y++) if (rd[y * bw + x]) { up = true; break; }
            for (int y = ty1 + 1; y <= Math.min(bh - 1, ty1 + m); y++) if (rd[y * bw + x]) { dn = true; break; }
            onRibbon[x] = up || dn;
        }
        int[] ink = new int[bw];
        for (int x = 0; x < bw; x++) for (int y = ty0; y <= ty1; y++) if (wt[y * bw + x]) ink[x]++;
        // текст — непрерывный (с промежутками до 12·k) участок с краем на ленте; первый столбец текста — на ленте
        int first = -1, last = -1, gap0 = 0;
        for (int x = 0; x < bw; x++) {
            if (ink[x] == 0) { gap0++; continue; }
            if (first < 0) { if (!onRibbon[x]) continue; first = x; }
            else if (gap0 > Math.round(12 * k) || !onRibbon[x] && ink[x] > 0 && x - last > 1) break;
            last = x; gap0 = 0;
        }
        if (first < 0) return new Read(-1, "нет текста", null, 0);
        int from = first + Math.round(20 * k), gapBest = 0, ds = -1, gap = 0;
        for (int x = from; x <= last; x++) {
            if (ink[x] == 0) { gap++; continue; }
            if (gap > gapBest) { gapBest = gap; ds = x; }
            gap = 0;
        }
        if (ds < 0 || gapBest < Math.max(3, Math.round(4 * k))) return new Read(-1, "нет промежутка", null, 0);
        if (last - ds > Math.round(30 * k)) return new Read(-1, "цифры шире ленты", null, 0);
        // строки цифр — по белому только в их столбцах (блики короны выше «VIP» не растягивают полосу)
        int dy0 = -1, dy1 = -1;
        for (int y = ty0; y <= ty1; y++) for (int x = ds; x <= last; x++) if (wt[y * bw + x]) { if (dy0 < 0) dy0 = y; dy1 = y; break; }
        if (dy0 < 0) return new Read(-1, "нет цифр", null, 0);
        int dh = dy1 - dy0 + 1;
        int padY = Math.max(2, Math.round(dh * PAD_Y)), padX = Math.max(2, Math.round(dh * PAD_X));
        int x0 = ds - padX, x1 = last + 1 + padX, y0 = dy0 - padY, y1 = dy1 + 1 + padY;
        int sw = x1 - x0, sh = y1 - y0;
        int[] syn = new int[sw * sh];
        for (int y = 0; y < sh; y++) for (int x = 0; x < sw; x++) {
            int mx = x0 + x, my = y0 + y, v = 0;
            if (mx >= ds && mx <= last && my >= dy0 && my <= dy1) {
                v = wt[my * bw + mx] ? 255 : 0;
            }
            syn[y * sw + x] = 0xff000000 | (v << 16) | (v << 8) | v;
        }
        int ws = Math.max(12, Math.min(RuTextOcrCnn.STRIP_W, Math.round(sw * (float) RuTextOcrCnn.STRIP_H / sh)));
        float[] sub = CnnOps.resizeCropRgb(syn, sw, sh, RuTextOcrCnn.STRIP_H, ws, 0f, 0f, 1f, 1f);
        float[] canvas = new float[RuTextOcrCnn.STRIP_H * RuTextOcrCnn.STRIP_W * 3];
        for (int y = 0; y < RuTextOcrCnn.STRIP_H; y++) System.arraycopy(sub, y * ws * 3, canvas, y * RuTextOcrCnn.STRIP_W * 3, ws * 3);
        RuTextOcrCnn.OcrLine l = ocr.forwardStrip(canvas, Math.min(RuTextOcrCnn.TIME_STEPS, Math.max(3, (ws + 5) / 4)));
        String raw = l.rawText == null ? "" : l.rawText.trim();
        // BlueStacks: «1.1» вместо «11» — разделитель между двумя цифрами; остальное («мм», «/4,») не считается
        String num = raw.matches("\\d{1,2}[\\.,]\\d{1,2}") ? raw.replaceAll("[\\.,]", "") : raw;
        if (!num.matches("\\d{1,2}")) return new Read(-1, "не число", raw, l.confidence);
        // второе мнение — шаблоны белых цифр DigitOcr по той же маске; ответ только при согласии
        DigitOcr.Mask dm = new DigitOcr.Mask(sw, sh);
        for (int x = 0; x < sw; x++) for (int y = 0; y < sh; y++) {
            int mx = x0 + x, my = y0 + y;
            dm.p[x * sh + y] = mx >= ds && mx <= last && my >= dy0 && my <= dy1 && wt[my * bw + mx];
        }
        StringBuilder tsb = new StringBuilder(); float worst = 0;
        for (DigitOcr.Glyph g : DigitOcr.digitGlyphs(dm)) {
            float[] f = DigitOcr.feat(dm, g); float best = Float.MAX_VALUE; int bd = 0;
            for (int d = 0; d < 10; d++) { float dv = DigitOcr.dist(f, DigitOcr.Tmpl.WHITE[d]); if (dv < best) { best = dv; bd = d; } }
            tsb.append((char) ('0' + bd)); worst = Math.max(worst, best);
        }
        if (!num.equals(tsb.toString())) return new Read(-1, "шаблоны «" + tsb + "»", raw, l.confidence);
        // на кадрах игрока согласные «11» — отказ шаблона 22…25, несогласные — 35
        if (worst > TMPL_REJECT) return new Read(-1, "шаблоны далеко " + Math.round(worst), raw, l.confidence);
        int v = Integer.parseInt(num);
        if (v > MAX_LEVEL) return new Read(-1, "больше " + MAX_LEVEL, raw, l.confidence);
        if (l.confidence < MIN_CONF) return new Read(-1, "сомнение", raw, l.confidence);
        return new Read(v, "ok", raw, l.confidence);
    }

    // ---------- привилегии VIP (таблица игры VipPrivilege, сотые доли процента) ----------

    /**
     * Доля VIP по уровням 0…20 для привилегий 1…13 (VipPrivilege.lua; уровни без значения — 0). Сверено с «Усилением»
     * игрока (VIP 11): «VIP 2.50%» в здоровье колдуна, «VIP 30%» в скорости создания снаряжения героя.
     */
    static final int[][] SHARE = {
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 250, 250, 400, 400, 550, 550, 800, 900, 1000, 1100, 1300},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 250, 250, 400, 400, 550, 550, 800, 900, 1000, 1100, 1300},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 250, 250, 400, 400, 550, 550, 800, 900, 1000, 1100, 1300},
        {0, 0, 0, 0, 500, 500, 500, 500, 800, 800, 1000, 1000, 1300, 1300, 1500, 1500, 1500, 1800, 1800, 2000, 2000},
        {0, 300, 500, 800, 1000, 1300, 1500, 1800, 2000, 2300, 2500, 2500, 2500, 2500, 2500, 2500, 2500, 2500, 2500, 2500, 2500},
        {0, 0, 500, 800, 1000, 1300, 1500, 1800, 2000, 2300, 2500, 2500, 2500, 2500, 2500, 2500, 2500, 2500, 2500, 2500, 2500},
        {0, 0, 500, 800, 1000, 1300, 1500, 1800, 2000, 2300, 2500, 2500, 2500, 2500, 2500, 2500, 2500, 2500, 2500, 2500, 2500},
        {0, 0, 0, 1000, 1000, 1500, 2000, 2500, 3000, 3500, 4000, 4500, 5000, 5000, 5000, 5000, 5000, 5000, 5000, 5000, 5000},
        {0, 0, 0, 0, 0, 0, 0, 500, 800, 1000, 1300, 1500, 1800, 2000, 2300, 2500, 2500, 2500, 2500, 2500, 2500},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1000, 1000, 1300, 1300, 1500, 1500},
        {0, 0, 0, 0, 0, 0, 500, 500, 500, 500, 500, 500, 500, 500, 500, 500, 500, 750, 750, 1000, 1000},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1000, 1000, 1000, 1000, 1500, 1500, 1500, 2000, 2000, 2500, 3000},
        {0, 0, 0, 0, 0, 2500, 2500, 2500, 2500, 3000, 3000, 3000, 3000, 4000, 4000, 4000, 4000, 5000, 5000, 5000, 5000}
    };
    /** Строка «Усиления» → привилегия VIP (1-based id); id 15–19 — не проценты, в «Усилении» их нет. */
    static int privilege(String row) {
        if (row == null) return 0;
        if (row.startsWith("Здоровье героя-")) return 1;
        if (row.startsWith("Атака героя-")) return 2;
        if (row.startsWith("Защита героя-")) return 3;
        switch (row) {
            case "Общая скорость похода↑": return 4;
            case "Продукция зерна↑": return 5;
            case "Продукция древесины↑": return 6;
            case "Продукция травы↑": return 7;
            case "Скорость строительства↑": return 8;
            case "Скорость исследований↑": return 9;
            case "Скорость обучения↑": return 10;
            case "Вместимость солдат в казармах↑": return 11;
            case "Скорость лечения↑": return 12;
            case "Скорость создания снаряжения героя↑": return 13;
            default: return 0;
        }
    }
    /** Доля VIP в строке «Усиления» при уровне (сотые процента); -1 — строка от VIP не зависит или уровень неизвестен. */
    static long share(String row, int level) {
        int id = privilege(row);
        if (id <= 0 || level < 0 || level > MAX_LEVEL) return -1;
        return SHARE[id - 1][level];
    }
}
