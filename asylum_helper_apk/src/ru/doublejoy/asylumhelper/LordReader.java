package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

/**
 * Дерево «Навык специализации» лорда (игрок 16.12: «когда эра идёт» заходить в Статую лорда → «Специализация» →
 * «Навык специализации»; описания навыков зашить в помощник и показывать то, что он увидел при обходе).
 * <p>
 * Экран (скриншоты игрока 16.12, BlueStacks 720×1280): ряды 1, 5, 10 … 60 снизу вверх, у каждого слева плашка с
 * номером ряда, в ряду два обычных узла (колонки x 147 и 379) и справа узел эпохи (x 605). Под узлом подпись «N/M»
 * белыми цифрами с тёмной обводкой — уровень и максимум. Подпись ровно на 133 px ниже верха плашки ряда, ряды через
 * 207 px. Внизу полоса «Умелец:Lv.N · Доступно очков специализации: 1 · Сброс» — «Сброс» не нажимается никогда, в
 * этом окне вообще ничего не нажимается, только прокрутка в пустом промежутке между колонками.
 * <p>
 * Чтение: номера рядов на плашках и подписи узлов — шаблонные цифры {@link DigitOcr} (белый шрифт игры). Подпись
 * принимается, только если в ней ровно три знака «цифра / цифра», обе цифры узнаны уверенно (отказ ≤ 25, отрыв от
 * второй цифры ≥ 5) и максимум M совпал с таблицей клиента. По максимумам же узнаётся профессия: у Умельца и
 * Командира легиона разные M в рядах 1, 5, 20, 30, 40. Номер ряда принимается, если плашки на кадре согласны друг с
 * другом по шагу 207 px. Уровень лорда — цифры после «Lv.» в нижней полосе. Свободные очки — уровень минус вложенное
 * (одно очко за уровень лорда, каждый уровень узла стоит очко, ЗНАНИЯ/18), только когда прочитаны все узлы.
 * <p>
 * Номера узлов и максимумы — LordJobSkill/LordJobSkillLevelEffect клиента v1.0.124 (build_lord_skills.py →
 * helper_data.json lord_skills; HelperScriptTest сверяет таблицы ниже с этим разделом).
 */
final class LordReader {
    private LordReader() {}

    static final int[] ROWS = {1, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 60};
    static final String[] JOB_NAMES = {"Умелец", "Командир легиона"};
    /** [профессия][ряд][колонка]: номер узла, 0 — узла нет (колонка эпохи в рядах 5, 15, 20, 50). */
    static final int[][][] IDS = {
        {{1001, 1002, 3201}, {1003, 1004, 0}, {1005, 1006, 3202}, {1007, 1008, 0}, {1009, 1010, 0}, {1011, 1012, 3203}, {1013, 1014, 3204},
         {1015, 1016, 3205}, {1017, 1018, 3206}, {1019, 1020, 3207}, {1021, 1022, 0}, {1023, 1024, 3208}, {1025, 1026, 3209}},
        {{2001, 2002, 3201}, {2003, 2004, 0}, {2005, 2006, 3202}, {2007, 2008, 0}, {2009, 2010, 0}, {2011, 2012, 3203}, {2013, 2014, 3204},
         {2015, 2016, 3205}, {2017, 2018, 3206}, {2019, 2020, 3207}, {2021, 2022, 0}, {2023, 2024, 3208}, {2025, 2026, 3209}}};
    /** [профессия][ряд][колонка]: максимальный уровень узла. */
    static final int[][][] MAX = {
        {{5, 1, 3}, {1, 5, 0}, {5, 5, 3}, {5, 5, 0}, {5, 1, 0}, {3, 5, 3}, {2, 2, 3}, {5, 5, 5}, {5, 3, 3}, {5, 5, 1}, {5, 5, 0}, {5, 5, 3}, {5, 5, 3}},
        {{5, 5, 3}, {5, 5, 0}, {5, 5, 3}, {5, 5, 0}, {2, 5, 0}, {5, 5, 3}, {5, 1, 3}, {5, 5, 5}, {1, 1, 3}, {5, 5, 1}, {5, 5, 0}, {5, 5, 3}, {5, 5, 3}}};

    // геометрия, единицы ширины 720
    static final float[] COL_X = {147, 379, 605};
    static final float LABEL_DY = 133, ROW_DY = 207, LABEL_HALF_W = 34, LABEL_H = 21;
    static final float BADGE_X0 = 16, BADGE_X1 = 64, TOP = 92, BOTTOM = 118;
    static final float DIGIT_REJECT = DigitOcr.WHITE_REJECT, DIGIT_MARGIN = 5;

    static int rowIndex(int row) { for (int i = 0; i < ROWS.length; i++) if (ROWS[i] == row) return i; return -1; }

    /** Подпись узла на кадре: ряд (номер), колонка, уровень n, максимум m; n = -1 — подпись есть, но не прочитана. */
    static final class Node {
        final int row, col, n, m;
        Node(int row, int col, int n, int m) { this.row = row; this.col = col; this.n = n; this.m = m; }
        @Override public String toString() { return row + "." + col + "=" + (n < 0 ? "?" : n + "/" + m); }
    }

    /** Один кадр дерева: видимые ряды (номер → верх плашки в пикселях), подписи узлов, уровень лорда (-1 — не прочитан). */
    static final class Page {
        final TreeMap<Integer, Float> rows = new TreeMap<>();
        final List<Node> nodes = new ArrayList<>();
        int level = -1, free = -1; // free — «Доступно очков специализации: N» внизу (-1 — не прочитано)
        @Override public String toString() { return "rows" + rows.keySet() + " " + nodes + " lv" + level + (free >= 0 ? " free" + free : ""); }
    }

    // ---------- чтение кадра ----------

    static Page page(Bitmap bm, int[] px, int w, int h) {
        Page p = new Page();
        if (bm == null || px == null || w < 200 || h < w) return p;
        float k = w / 720f;
        // 1) плашки рядов: белые цифры в полосе слева
        List<float[]> badges = new ArrayList<>(); // {номер ряда, верх, низ}
        int x0 = Math.round(BADGE_X0 * k), x1 = Math.round(BADGE_X1 * k), yTop = Math.round(TOP * k), yBot = h - Math.round(BOTTOM * k);
        int run = -1;
        for (int y = yTop; y <= yBot; y++) {
            int ink = 0;
            if (y < yBot) for (int x = x0; x < x1; x++) if (white(px[y * w + x])) ink++;
            if (ink >= 2 && run < 0) run = y;
            if ((ink < 2 || y == yBot) && run >= 0) {
                int hh = y - run;
                if (hh >= 14 * k && hh <= 24 * k) {
                    float[] rej = new float[1];
                    String d = DigitOcr.read(bm, x0 / (float) w, (run - 1) / (float) h, x1 / (float) w, (y + 1) / (float) h, 1, rej);
                    int v = d.matches("\\d{1,2}") && rej[0] <= DIGIT_REJECT ? Integer.parseInt(d) : -1;
                    if (rowIndex(v) >= 0) badges.add(new float[]{v, run, y});
                }
                run = -1;
            }
        }
        // 2) согласие по шагу: верх плашки + индекс ряда × 207 одинаков у всех верных плашек
        if (badges.isEmpty()) return p;
        float[] base = new float[badges.size()];
        for (int i = 0; i < base.length; i++) base[i] = badges.get(i)[1] + rowIndex((int) badges.get(i)[0]) * ROW_DY * k;
        float best = 0; int bestN = 0;
        for (float b : base) { int n = 0; for (float c : base) if (Math.abs(c - b) <= 12 * k) n++; if (n > bestN) { bestN = n; best = b; } }
        if (bestN < Math.min(2, badges.size())) return p;
        for (int i = 0; i < base.length; i++) if (Math.abs(base[i] - best) <= 12 * k) p.rows.put((int) badges.get(i)[0], badges.get(i)[1]);
        // 3) подписи узлов под каждой принятой плашкой
        for (java.util.Map.Entry<Integer, Float> e : p.rows.entrySet()) {
            float ly = e.getValue() + LABEL_DY * k;
            if (ly + LABEL_H * k > yBot || ly < yTop) continue;
            for (int c = 0; c < 3; c++) {
                int[] nm = label(bm, w, h, COL_X[c] * k, ly, k);
                if (nm != null) p.nodes.add(new Node(e.getKey(), c, nm[0], nm[1]));
            }
        }
        // 4) ряд над верхней плашкой: его плашка уже под шапкой, а подписи узлов видны (отчёт 1.0.73, 17.12: ряд 60 у
        // самого верха — 1026 «Эксперт первой помощи» не прочитан, 33 из 35). Место — по шагу 207 от принятой плашки;
        // подпись берётся, только если её максимум совпал с таблицей (как и все подписи).
        if (!p.rows.isEmpty()) {
            int topRow = p.rows.lastKey(), ri = rowIndex(topRow) + 1;
            if (ri < ROWS.length) {
                float ly = p.rows.get(topRow) - ROW_DY * k + LABEL_DY * k;
                if (ly >= yTop && ly + LABEL_H * k <= yBot)
                    for (int c = 0; c < 3; c++) {
                        int[] nm = label(bm, w, h, COL_X[c] * k, ly, k);
                        if (nm != null) p.nodes.add(new Node(ROWS[ri], c, nm[0], nm[1]));
                    }
            }
        }
        p.level = level(bm, px, w, h, k);
        p.free = free(px, w, h, k);
        return p;
    }

    private static boolean green(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return g >= 140 && g - r >= 50 && g - b >= 60;
    }
    /**
     * Игрок 17.12: очки специализации дают не только уровни лорда, но и книги — «свободно = уровень − вложено» неверно.
     * Число берётся с экрана: зелёная надпись «Доступно очков специализации: N» внизу дерева, вторая строка; N —
     * правая группа глифов (за двоеточием и пробелом). -1 — не прочитано.
     */
    static int free(int[] px, int w, int h, float k) {
        int x0 = Math.round(300 * k), x1 = Math.min(w, Math.round(600 * k)), yA = h - Math.round(200 * k), yB = h - Math.round(12 * k);
        if (x1 - x0 < 50 || yA < 0) return -1;
        int lineB = -1, lineT = -1;
        for (int y = yB - 1; y >= yA; y--) {
            int ink = 0;
            for (int x = x0; x < x1; x++) if (green(px[y * w + x])) ink++;
            if (ink >= 3 && lineB < 0) lineB = y + 1;
            if (ink < 3 && lineB >= 0) {
                if (lineB - (y + 1) >= 12 * k && lineB - (y + 1) <= 34 * k) { lineT = y + 1; break; }
                lineB = -1;
            }
        }
        if (lineT < 0) return -1;
        int pad = Math.max(1, Math.round(2 * k)), t0 = Math.max(0, lineT - pad), t1 = Math.min(h, lineB + pad);
        DigitOcr.Mask m = new DigitOcr.Mask(x1 - x0, t1 - t0);
        for (int x = 0; x < m.w; x++) for (int y = 0; y < m.h; y++) m.p[x * m.h + y] = green(px[(t0 + y) * w + x0 + x]);
        List<int[]> gl = new ArrayList<>();
        int s = -1;
        for (int x = 0; x <= m.w; x++) {
            boolean on = false;
            if (x < m.w) for (int y = 0; y < m.h; y++) if (m.get(x, y)) { on = true; break; }
            if (on && s < 0) s = x;
            if (!on && s >= 0) {
                int t = m.h, b = 0;
                for (int xx = s; xx < x; xx++) for (int y = 0; y < m.h; y++) if (m.get(xx, y)) { t = Math.min(t, y); b = Math.max(b, y + 1); }
                gl.add(new int[]{s, x, t, b});
                s = -1;
            }
        }
        if (gl.size() < 3) return -1;
        // правая группа: глифы, разделённые промежутком меньше 6 px (k), — это число; перед ней — двоеточие
        int i = gl.size() - 1;
        while (i > 0 && gl.get(i)[0] - gl.get(i - 1)[1] < 6 * k) i--;
        if (gl.size() - i > 2) return -1;
        int v = 0;
        for (int j = i; j < gl.size(); j++) {
            int[] g = gl.get(j);
            float[] d = digit(m, new DigitOcr.Glyph(g[0], g[1], g[2], g[3]));
            if (d == null) return -1;
            v = v * 10 + (int) d[0];
        }
        return v;
    }

    private static boolean white(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r >= 185 && g >= 185 && b >= 185 && Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) <= 45;
    }

    /**
     * «N/M» под узлом: {n, m}; {-1, -1} — знаки есть, но не прочитаны; null — подписи нет (пустая клетка).
     * Глифы — столбцы с чернилами без разрезания (у DigitOcr.digitGlyphs медиана ширины по «0/1» мала, и «0» резался
     * надвое); косая черта ближе всех к середине, цифры — её соседи вплотную (≤ 8 px), блик значка рядом не мешает.
     */
    static int[] label(Bitmap bm, int w, int h, float cx, float ly, float k) {
        float fx0 = (cx - LABEL_HALF_W * k) / w, fx1 = (cx + LABEL_HALF_W * k) / w, fy0 = (ly - 1 * k) / h, fy1 = (ly + (LABEL_H - 1) * k) / h;
        DigitOcr.Mask m = DigitOcr.band(bm, fx0, fy0, fx1, fy1, 1);
        int[] r = label(m, k);
        // отчёт 1.0.73 (17.12): у верхних серых узлов (ряды 55–60) над «0/5» белый край значка или снег — по столбцам он
        // сливается с цифрой или косой. Цифры и косая доходят до низа рамки, а украшение — только верх: без пятен, не
        // доходящих до нижней части рамки, подпись читается
        if (r != null && r[0] < 0) { int[] t = label(dropTop(m), k); if (t != null && t[0] >= 0) return t; }
        return r;
    }
    /** Маска без связных (8-соседство) пятен, целиком лежащих в верхних 60 % рамки. */
    static DigitOcr.Mask dropTop(DigitOcr.Mask m) {
        DigitOcr.Mask o = new DigitOcr.Mask(m.w, m.h);
        boolean[] seen = new boolean[m.w * m.h];
        int[] stack = new int[m.w * m.h], comp = new int[m.w * m.h];
        for (int i = 0; i < m.p.length; i++) {
            if (!m.p[i] || seen[i]) continue;
            int sp = 0, n = 0, bottom = 0; stack[sp++] = i; seen[i] = true;
            while (sp > 0) {
                int j = stack[--sp]; comp[n++] = j;
                int x = j / m.h, y = j % m.h; bottom = Math.max(bottom, y);
                for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) {
                    int xx = x + dx, yy = y + dy;
                    if (xx < 0 || yy < 0 || xx >= m.w || yy >= m.h) continue;
                    int q = xx * m.h + yy;
                    if (m.p[q] && !seen[q]) { seen[q] = true; stack[sp++] = q; }
                }
            }
            if (bottom >= 0.6f * m.h) for (int t = 0; t < n; t++) o.p[comp[t]] = true;
        }
        return o;
    }
    private static int[] label(DigitOcr.Mask m, float k) {
        List<DigitOcr.Glyph> gs = columns(m);
        if (gs.isEmpty()) return null;
        int sl = -1; float bestD = Float.MAX_VALUE;
        for (int i = 1; i + 1 < gs.size(); i++) {
            DigitOcr.Glyph g = gs.get(i);
            float d = Math.abs((g.x0 + g.x1) / 2f - m.w / 2f);
            if (slash(m, g) && d < bestD) { bestD = d; sl = i; }
        }
        if (sl < 0 || bestD > 10 * k) return new int[]{-1, -1};
        DigitOcr.Glyph l = gs.get(sl - 1), s = gs.get(sl), r = gs.get(sl + 1);
        if (s.x0 - l.x1 > 8 * k || r.x0 - s.x1 > 8 * k) return new int[]{-1, -1};
        float[] a = digit(m, l), b = digit(m, r);
        if (a == null || b == null) return new int[]{-1, -1};
        return new int[]{(int) a[0], (int) b[0]};
    }

    /** Столбцы с ≥ 2 чернильными пикселями → глифы; низкие (&lt; 0,75 самого высокого) отброшены. */
    static List<DigitOcr.Glyph> columns(DigitOcr.Mask m) {
        List<DigitOcr.Glyph> out = new ArrayList<>();
        int s = -1, top = 0;
        for (int x = 0; x <= m.w; x++) {
            int ink = 0;
            if (x < m.w) for (int y = 0; y < m.h; y++) if (m.get(x, y)) ink++;
            if (ink >= 2 && s < 0) s = x;
            if (ink < 2 && s >= 0) {
                int t = m.h, b = 0, n = 0;
                for (int xx = s; xx < x; xx++) for (int y = 0; y < m.h; y++) if (m.get(xx, y)) { n++; t = Math.min(t, y); b = Math.max(b, y + 1); }
                if (n >= 6 && b > t) { out.add(new DigitOcr.Glyph(s, x, t, b)); top = Math.max(top, b - t); }
                s = -1;
            }
        }
        List<DigitOcr.Glyph> fin = new ArrayList<>();
        for (DigitOcr.Glyph g : out) if (g.h() >= 0.75f * top) fin.add(g);
        return fin;
    }

    /** Цифра глифа {цифра, отказ}, если уверенно (отказ ≤ 25 и отрыв от второй ≥ 5); иначе null. */
    static float[] digit(DigitOcr.Mask m, DigitOcr.Glyph g) {
        if (g.w() > g.h() * 0.95f || g.h() < 8) return null;
        float[] f = DigitOcr.feat(m, g);
        float best = Float.MAX_VALUE, second = Float.MAX_VALUE; int bd = -1;
        for (int d = 0; d < 10; d++) {
            float v = DigitOcr.dist(f, DigitOcr.Tmpl.WHITE[d]);
            if (v < best) { second = best; best = v; bd = d; } else if (v < second) second = v;
        }
        return best <= DIGIT_REJECT && second - best >= DIGIT_MARGIN ? new float[]{bd, best} : null;
    }

    /** Косая черта: узкая, чернила вверху справа и внизу слева, а не наоборот. */
    static boolean slash(DigitOcr.Mask m, DigitOcr.Glyph g) {
        if (g.w() > g.h() * 0.75f || g.h() < 8) return false;
        int tl = 0, tr = 0, bl = 0, br = 0, mx = (g.x0 + g.x1) / 2, my = (g.y0 + g.y1) / 2;
        for (int x = g.x0; x < g.x1; x++) for (int y = g.y0; y < g.y1; y++) if (m.get(x, y)) {
            if (y < my) { if (x < mx) tl++; else tr++; } else { if (x < mx) bl++; else br++; }
        }
        return tr > tl && bl > br;
    }

    /**
     * Уровень лорда из нижней полосы «Умелец:Lv.N»: нижняя строка белого текста в левой половине; с правого края —
     * высокие глифы (цифры) до низкого «.». Склеенные «52» режутся по самому тонкому столбцу. -1 — не прочитан.
     */
    static int level(Bitmap bm, int[] px, int w, int h, float k) {
        int x0 = Math.round(30 * k), x1 = Math.min(w, Math.round(340 * k)), yA = h - Math.round(200 * k), yB = h - Math.round(12 * k);
        int lineB = -1, lineT = -1;
        for (int y = yB - 1; y >= yA; y--) {
            int ink = 0;
            for (int x = x0; x < x1; x++) if (white(px[y * w + x])) ink++;
            if (ink >= 3 && lineB < 0) lineB = y + 1;
            if (ink < 3 && lineB >= 0) {
                if (lineB - (y + 1) >= 14 * k && lineB - (y + 1) <= 34 * k) { lineT = y + 1; break; }
                lineB = -1;
            }
        }
        if (lineT < 0) return -1;
        DigitOcr.Mask m = DigitOcr.band(bm, x0 / (float) w, lineT / (float) h, x1 / (float) w, lineB / (float) h, 1);
        // глифы по столбцам
        List<int[]> gl = new ArrayList<>(); // x0, x1, y0, y1
        int s = -1;
        for (int x = 0; x <= m.w; x++) {
            boolean on = false;
            if (x < m.w) for (int y = 0; y < m.h; y++) if (m.get(x, y)) { on = true; break; }
            if (on && s < 0) s = x;
            if (!on && s >= 0) {
                int t = m.h, b = 0;
                for (int xx = s; xx < x; xx++) for (int y = 0; y < m.h; y++) if (m.get(xx, y)) { t = Math.min(t, y); b = Math.max(b, y + 1); }
                gl.add(new int[]{s, x, t, b});
                s = -1;
            }
        }
        if (gl.size() < 3) return -1;
        int cap = 0;
        for (int[] g : gl) cap = Math.max(cap, g[3] - g[2]);
        List<int[]> digits = new ArrayList<>();
        int i = gl.size() - 1;
        for (; i >= 0; i--) {
            int[] g = gl.get(i);
            if (g[3] - g[2] < 0.75f * cap) break;
            int gw = g[1] - g[0], gh = g[3] - g[2];
            if (gw > 0.85f * gh) { // склейка двух цифр
                int best = -1, bestInk = Integer.MAX_VALUE;
                for (int x = g[0] + gw / 3; x <= g[0] + 2 * gw / 3; x++) {
                    int ink = 0; for (int y = g[2]; y < g[3]; y++) if (m.get(x, y)) ink++;
                    if (ink < bestInk) { bestInk = ink; best = x; }
                }
                digits.add(0, new int[]{best, g[1], g[2], g[3]});
                digits.add(0, new int[]{g[0], best, g[2], g[3]});
            } else digits.add(0, g);
            if (digits.size() > 2) return -1;
        }
        if (digits.isEmpty() || i < 0) return -1;
        int[] dot = gl.get(i);
        if (dot[3] - dot[2] > 0.4f * cap) return -1; // перед цифрами должна стоять точка «Lv.»
        int v = 0;
        for (int[] g : digits) {
            float[] d = digit(m, new DigitOcr.Glyph(g[0], g[1], g[2], g[3]));
            if (d == null) return -1;
            v = v * 10 + (int) d[0];
        }
        return v >= 1 && v <= 99 ? v : -1;
    }

    // ---------- склейка кадров ----------

    /** Всё, что прочитано за заход: ряд → [колонка] уровень (-1 — не прочитан), максимум с подписи, уровень лорда. */
    static final class Acc {
        final TreeMap<Integer, int[]> n = new TreeMap<>(), m = new TreeMap<>();
        final java.util.Set<Integer> seen = new java.util.TreeSet<>();
        int level = -1, free = -1;
        void add(Page p) {
            if (p == null) return;
            seen.addAll(p.rows.keySet());
            if (p.level > 0) level = p.level;
            if (p.free >= 0) free = p.free;
            for (Node d : p.nodes) {
                int[] nn = n.get(d.row), mm = m.get(d.row);
                if (nn == null) { nn = new int[]{-1, -1, -1}; mm = new int[]{-1, -1, -1}; n.put(d.row, nn); m.put(d.row, mm); }
                if (d.n >= 0 && d.n <= d.m) { nn[d.col] = d.n; mm[d.col] = d.m; }
            }
        }
        /** Профессия по максимумам подписей: 0 Умелец, 1 Командир легиона, -1 — не ясно (нет различий или противоречие). */
        int job() {
            int[] fit = new int[2], miss = new int[2];
            for (java.util.Map.Entry<Integer, int[]> e : m.entrySet()) {
                int ri = rowIndex(e.getKey());
                for (int c = 0; c < 3; c++) {
                    int mm = e.getValue()[c];
                    if (mm < 0) continue;
                    for (int j = 0; j < 2; j++) { if (MAX[j][ri][c] == mm) fit[j]++; else miss[j]++; }
                }
            }
            if (miss[0] == 0 && miss[1] > 0) return 0;
            if (miss[1] == 0 && miss[0] > 0) return 1;
            return -1;
        }
        /** Профиль: job, level, nodes {id: уровень}, read/of, spent и free (только если прочитаны все узлы). null — пусто. */
        JSONObject json() throws JSONException {
            int job = job();
            if (job < 0) return null;
            JSONObject nodes = new JSONObject();
            int read = 0, of = 0, spent = 0;
            for (int ri = 0; ri < ROWS.length; ri++) for (int c = 0; c < 3; c++) {
                int id = IDS[job][ri][c];
                if (id == 0) continue;
                of++;
                int[] nn = n.get(ROWS[ri]), mm = m.get(ROWS[ri]);
                if (nn == null || nn[c] < 0 || mm[c] != MAX[job][ri][c]) continue;
                nodes.put(String.valueOf(id), nn[c]); read++; spent += nn[c];
            }
            if (read == 0) return null;
            JSONObject v = new JSONObject().put("job", JOB_NAMES[job]).put("read", read).put("of", of).put("nodes", nodes);
            if (level > 0) v.put("level", level);
            // свободные очки — только с экрана: кроме уровней очки дают книги (игрок 17.12); книги = вложено + свободно − уровень
            if (free >= 0) v.put("free", free);
            if (read == of) {
                v.put("spent", spent);
                if (free >= 0 && level > 0 && spent + free >= level) v.put("books", spent + free - level);
            }
            return v;
        }
        String summary() {
            StringBuilder sb = new StringBuilder("ряды ").append(seen).append(" lv").append(level).append(" job").append(job());
            return sb.toString();
        }
    }

    // ---------- прокрутка ----------

    /**
     * Что делать по кадру дерева: сначала к верху (ряд 60), потом, если ряд 1 ещё не виден, — к низу. Кадр не сдвинулся
     * после жеста — край. Свайп в пустом промежутке между колонками (x 263 из 720), медленно, ~420 px.
     */
    static final class Walk {
        static final int DRAG = 1, FINISH = 0;
        final Acc acc = new Acc();
        boolean down; int drags; Page last;
        static final class Act {
            final int kind; final float x, y, y1; final String why;
            Act(int kind, float x, float y, float y1, String why) { this.kind = kind; this.x = x; this.y = y; this.y1 = y1; this.why = why; }
        }
        Act next(Page p, int w, int h) {
            float k = w / 720f;
            boolean moved = last == null || moved(last, p, k);
            acc.add(p);
            last = p;
            if (!down) {
                if (acc.seen.contains(60) || !moved || p.rows.isEmpty()) {
                    down = true;
                    if (acc.seen.contains(1)) return new Act(FINISH, 0, 0, 0, "дерево прочитано");
                    last = null; // перед сменой направления — без сравнения
                }
            } else if (acc.seen.contains(1) || !moved) return new Act(FINISH, 0, 0, 0, "дерево прочитано");
            if (drags >= HelperScript.LORD_DRAGS) return new Act(FINISH, 0, 0, 0, "прокрутки кончились");
            drags++;
            float x = 263 * k, ya = 0.30f * h, yb = ya + 420 * k;
            return down ? new Act(DRAG, x, yb, ya, "к началу дерева") : new Act(DRAG, x, ya, yb, "к верху дерева");
        }
        private static boolean moved(Page a, Page b, float k) {
            if (a.rows.isEmpty() || b.rows.isEmpty()) return !a.rows.keySet().equals(b.rows.keySet());
            for (java.util.Map.Entry<Integer, Float> e : b.rows.entrySet()) {
                Float y = a.rows.get(e.getKey());
                if (y == null || Math.abs(y - e.getValue()) > 6 * k) return true;
            }
            return !a.rows.keySet().equals(b.rows.keySet());
        }
    }

    // ---------- показ ----------

    /**
     * Текст для оверлея: что помощник увидел (account_route.lord) и что даёт каждый узел сейчас и на следующем уровне
     * (helper_data.json lord_skills). Только чтение.
     */
    static String text(JSONObject lord, JSONObject skills) {
        if (lord == null) return "Дерево лорда ещё не читалось: обход города заходит в Статую лорда → «Специализация» → «Навык специализации».";
        if (skills == null) return "Нет раздела lord_skills в helper_data.json.";
        StringBuilder sb = new StringBuilder();
        sb.append(lord.optString("job", "?")).append(lord.has("level") ? " Lv." + lord.optInt("level") : "");
        if (lord.has("free")) sb.append(" · свободных очков ").append(lord.optInt("free"));
        if (lord.has("books")) sb.append(" · очков от книг ").append(lord.optInt("books"));
        sb.append(" · прочитано узлов ").append(lord.optInt("read")).append(" из ").append(lord.optInt("of"));
        long t = lord.optLong("t", 0);
        if (t > 0) sb.append(" · ").append(new java.text.SimpleDateFormat("dd.MM HH:mm", Locale.ROOT).format(new java.util.Date(t)));
        sb.append('\n');
        JSONObject nodes = lord.optJSONObject("nodes"), all = skills.optJSONObject("nodes"), trees = skills.optJSONObject("trees");
        JSONArray layout = trees == null ? null : trees.optJSONArray(lord.optString("job"));
        if (nodes == null || all == null || layout == null) return sb.toString();
        for (int i = 0; i < layout.length(); i++) {
            JSONObject row = layout.optJSONObject(i);
            JSONArray cols = row == null ? null : row.optJSONArray("cols");
            if (cols == null) continue;
            for (int c = 0; c < cols.length(); c++) {
                if (cols.isNull(c)) continue;
                String id = String.valueOf(cols.optInt(c));
                JSONObject d = all.optJSONObject(id);
                if (d == null) continue;
                int max = d.optInt("max");
                sb.append("\nряд ").append(row.optInt("row")).append(c == 2 ? " (эпоха)" : "").append(" · ").append(d.optString("name"))
                  .append(d.optBoolean("active") ? " [активный]" : "").append(": ");
                if (!nodes.has(id)) { sb.append("не прочитан"); continue; }
                int lv = nodes.optInt(id);
                sb.append(lv).append('/').append(max);
                JSONArray lvs = d.optJSONArray("levels");
                if (lvs != null && lv > 0 && lv <= lvs.length()) sb.append("\n   сейчас: ").append(lvs.optJSONObject(lv - 1).optString("text"));
                if (lvs != null && lv < max && lv < lvs.length()) sb.append("\n   след. ур.: ").append(lvs.optJSONObject(lv).optString("text"));
            }
        }
        return sb.toString();
    }

    /** Для журнала: какие ключи у узлов (проверка таблиц). */
    static List<String> ids(int job) {
        List<String> out = new ArrayList<>();
        for (int[] r : IDS[job]) for (int id : r) if (id != 0) out.add(String.valueOf(id));
        return out;
    }
}
