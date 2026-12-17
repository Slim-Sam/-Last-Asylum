package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Дерево ветки Лаборатории (игрок 17.12: «он должен заходить в каждую ветку и смотреть уровень каждого исследования,
 * если проценты в общем значке не совпадают с базой»). Только чтение: «Исследовать» не нажимается.
 *
 * <p>Экран ветки: заголовок со стрелкой «←», узлы-шестиугольники в трёх колонках (x 143 / 360 / 576 из 720; пары —
 * крайние колонки), ряды через 307 px (телефон 720×1560 и BlueStacks 720×1280 одинаково), внизу плашка очереди
 * исследований. Под каждым узлом подпись: белая «N/M» с тёмной обводкой (серые закрытые узлы — тоже «0/M») или жёлтая
 * «MAX». Цифры — шаблоны {@link DigitOcr} белых цифр (как подписи дерева лорда, {@link LordReader#label}).
 *
 * <p>Какой узел где — из таблицы игры CollegeTech (helper_data.json lab_branches[].techs = [id, имя, макс, ряд,
 * колонка]; поле pos «1_ряд_колонка»). Кадры склеиваются по сдвигу подписей между ними; потом склеенные ряды
 * прикладываются к рядам таблицы: подходит ровно одно смещение — колонки и максимумы совпали у всех подписей, а в
 * каждом целиком видимом ряду нет лишних узлов таблицы. Не подошло или подошло несколько — ветка не прочитана
 * (ничего не выдумывается). Сумма уровней / уровней ветки, вниз до целого (как в игре: 62 из 80 = 77 %), сверяется
 * с процентом обзора.
 */
final class LabTreeReader {
    private LabTreeReader() {}

    static final float[] COL_X = {143, 360, 576};
    static final float ROW_DY = 307, HALF_W = 50, LABEL_MIN_H = 13, LABEL_MAX_H = 27, TOP_DY = 44;
    static final float DIGIT_REJECT = DigitOcr.WHITE_REJECT;

    // ---------- таблица игры ----------

    /** Ветка: тип CollegeTech, имя (как в LabReader.BRANCHES), уровней всего, узлы [ряд][колонка 0..2] → id/макс. */
    static final class Branch {
        final int type, levels; final String name, key;
        final int rows;
        final int[][] id, max; // [ряд 1..rows][колонка 0..2]; 0 — узла нет
        final Map<Integer, String> names = new TreeMap<>();
        Branch(JSONObject b) throws JSONException {
            type = b.getInt("type"); levels = b.getInt("levels"); name = b.getString("name"); key = b.optString("key", "");
            JSONArray t = b.getJSONArray("techs");
            int r = 0;
            for (int i = 0; i < t.length(); i++) r = Math.max(r, t.getJSONArray(i).getInt(3));
            rows = r; id = new int[r + 1][3]; max = new int[r + 1][3];
            for (int i = 0; i < t.length(); i++) {
                JSONArray x = t.getJSONArray(i);
                int row = x.getInt(3), col = x.getInt(4) - 1;
                if (id[row][col] != 0) throw new JSONException("pos повторяется: " + x);
                id[row][col] = x.getInt(0); max[row][col] = x.getInt(2); names.put(x.getInt(0), x.getString(1));
            }
        }
        int nodes() { int n = 0; for (int r = 1; r <= rows; r++) for (int c = 0; c < 3; c++) if (id[r][c] != 0) n++; return n; }
    }

    static final class Table {
        final List<Branch> branches = new ArrayList<>();
        Table(JSONObject helperData) throws JSONException {
            JSONArray a = helperData.getJSONArray("lab_branches");
            for (int i = 0; i < a.length(); i++) branches.add(new Branch(a.getJSONObject(i)));
        }
        Branch byName(String name) { for (Branch b : branches) if (b.name.equals(name)) return b; return null; }
    }

    private static Table table;
    /** Таблица из assets/helper_data.json (один раз); null — не загрузилась. */
    static synchronized Table table(android.content.Context ctx) {
        if (table != null) return table;
        try (java.io.InputStream in = ctx.getAssets().open("helper_data.json")) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            table = new Table(new JSONObject(new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) { return null; }
        return table;
    }

    // ---------- кадр ----------

    /** Подпись узла: колонка 0..2, середина по y (пиксели кадра), n/m; max — жёлтая «MAX»; n = -1 — не прочитана. */
    static final class Label {
        final int col; final float y; final int n, m; final boolean max;
        Label(int col, float y, int n, int m, boolean max) { this.col = col; this.y = y; this.n = n; this.m = m; this.max = max; }
        String text() { return max ? "MAX" : n < 0 ? "?" : n + "/" + m; }
        boolean sameText(Label o) { return max == o.max && n == o.n && m == o.m; }
        @Override public String toString() { return col + "@" + Math.round(y) + "=" + text(); }
    }

    static final class Page {
        final List<Label> labels = new ArrayList<>();
        float top, bottom, k;
        @Override public String toString() { return labels.toString(); }
    }

    /** Подписи узлов кадра ветки. arrow — стрелка «←» заголовка (верх поля узлов под ним). */
    static Page page(Bitmap bm, int[] px, float[] arrow) {
        int w = bm.getWidth(), h = bm.getHeight();
        Page p = new Page();
        float k = w / 720f; p.k = k;
        p.top = arrow != null ? arrow[1] + TOP_DY * k : 150 * k;
        p.bottom = panelTop(px, w, h, k);
        int y0 = Math.round(p.top), y1 = Math.round(p.bottom);
        for (int c = 0; c < 3; c++) {
            int x0 = Math.round((COL_X[c] - HALF_W) * k), x1 = Math.round((COL_X[c] + HALF_W) * k);
            int run = -1;
            for (int y = y0; y <= y1; y++) {
                int wh = 0, ye = 0;
                if (y < y1) for (int x = x0; x < x1; x++) { int cc = px[y * w + x]; if (white(cc)) wh++; else if (yellow(cc)) ye++; }
                boolean ink = wh >= 2 || ye >= 2;
                if (ink && run < 0) run = y;
                if ((!ink || y == y1) && run >= 0) {
                    int hh = y - run;
                    // подпись целиком в поле: не касается заголовка и плашки очереди
                    if (run > y0 && y < y1 && hh >= LABEL_MIN_H * k && hh <= LABEL_MAX_H * k) {
                        Label l = label(bm, px, w, h, c, x0, x1, run, y, k);
                        if (l != null) p.labels.add(l);
                    }
                    run = -1;
                }
            }
        }
        grid(bm, px, w, h, p, k);
        return p;
    }

    /**
     * Сетка рядов кадра: середины подписей идут через 307 px. Фаза — по уверенным подписям (больше всего совпало);
     * подписи вне сетки (блик значка с «косой», жёлтый плюс на значке) отбрасываются. В пустых по сетке местах —
     * повторная попытка: жёлтая «MAX» на золотой рамке (рамка доходит до краёв подписи, общий проход её не отделял)
     * — узкая рамка ±30 px и ±9 px вокруг середины ряда; белая «N/M» — рамка ±13 px.
     */
    static void grid(Bitmap bm, int[] px, int w, int h, Page p, float k) {
        float dy = ROW_DY * k, tol = 14 * k;
        float phase = Float.NaN; int best = 0;
        for (Label a : p.labels) {
            if (a.n < 0 && !a.max) continue;
            int n = 0;
            for (Label b : p.labels) if ((b.n >= 0 || b.max) && offGrid(b.y, a.y, dy) <= tol) n++;
            if (n > best) { best = n; phase = a.y; }
        }
        if (Float.isNaN(phase)) { p.labels.clear(); return; }
        List<Label> keep = new ArrayList<>();
        for (Label l : p.labels) if (offGrid(l.y, phase, dy) <= tol) keep.add(l);
        p.labels.clear(); p.labels.addAll(keep);
        float y = phase;
        while (y - dy > p.top) y -= dy;
        for (; y < p.bottom; y += dy) {
            if (y - 13 * k <= p.top || y + 13 * k >= p.bottom) continue;
            for (int c = 0; c < 3; c++) {
                boolean has = false;
                for (Label l : p.labels) if (l.col == c && Math.abs(l.y - y) <= tol) has = true;
                if (has) continue;
                Label l = slot(bm, px, w, h, c, y, k);
                if (l != null) p.labels.add(l);
            }
        }
        java.util.Collections.sort(p.labels, (a, b) -> a.col != b.col ? a.col - b.col : Float.compare(a.y, b.y));
    }

    static float offGrid(float y, float phase, float dy) {
        float r = ((y - phase) % dy + dy) % dy;
        return Math.min(r, dy - r);
    }

    /** Место подписи по сетке (середина y), общий проход её не нашёл. */
    static Label slot(Bitmap bm, int[] px, int w, int h, int c, float y, float k) {
        float cx = COL_X[c] * k;
        int x0 = Math.round(cx - 30 * k), x1 = Math.round(cx + 30 * k), y0 = Math.round(y - 9 * k), y1 = Math.round(y + 9 * k);
        int ye = 0, n = 0, cols = 0;
        for (int x = x0; x < x1; x++) {
            int cy = 0;
            for (int yy = y0; yy < y1; yy++) { n++; if (yellow(px[yy * w + x])) { ye++; cy++; } }
            if (cy >= 2) cols++;
        }
        if (n > 0 && ye * 100 >= n * 30 && ye * 100 <= n * 80 && cols * 10 >= (x1 - x0) * 8) return new Label(c, y, -1, -1, true);
        int bx0 = Math.round(cx - HALF_W * k), bx1 = Math.round(cx + HALF_W * k);
        int[] nm = fraction(bm, w, h, bx0, bx1, Math.round(y - 11 * k), Math.round(y + 11 * k), cx, k);
        if (nm == null || nm[0] < 0) return null;
        return new Label(c, y, nm[0], nm[1], false);
    }

    /** Верх плашки очереди исследований (светлее неба): 12 рядов подряд светлее 92 у левого края; иначе h − 230. */
    static float panelTop(int[] px, int w, int h, float k) {
        int x0 = Math.round(8 * k), x1 = Math.round(40 * k), seen = 0;
        for (int y = h / 2; y < h - 40 * k; y++) {
            int s = 0;
            for (int x = x0; x < x1; x++) s += RelicReader.lum(px[y * w + x]);
            if (s / Math.max(1, x1 - x0) >= 92) { if (++seen >= 12) return y - 12; } else seen = 0;
        }
        return h - 230 * k;
    }

    static boolean white(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r >= 200 && g >= 200 && b >= 200 && Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) <= 40;
    }
    /** Жёлтая «MAX»: сверху светлее (почти белая), снизу насыщеннее — порог по разнице красного и синего. */
    static boolean yellow(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r >= 210 && g >= 165 && r - b >= 70;
    }

    /** Подпись в ряду [ya, yb): «N/M» (белые цифры с косой) или «MAX» (жёлтые три знака); null — не подпись. */
    static Label label(Bitmap bm, int[] px, int w, int h, int c, int x0, int x1, int ya, int yb, float k) {
        float cy = (ya + yb) / 2f;
        // жёлтое: «MAX» — 3…5 кусков по столбцам (у «M» середина тонкая), вместе 45…82 px (ед. 720), середина у оси колонки
        int yl = Integer.MAX_VALUE, yr = -1, yn = 0, wn = 0;
        for (int y = ya; y < yb; y++) for (int x = x0; x < x1; x++) {
            int cc = px[y * w + x];
            if (yellow(cc)) { yn++; yl = Math.min(yl, x); yr = Math.max(yr, x); } else if (white(cc)) wn++;
        }
        if (yn > wn * 2) {
            int[] g = yellowGlyphs(px, w, x0, x1, ya, yb);
            float mid = (yl + yr) / 2f, cx = COL_X[c] * k;
            if (g[0] >= 3 && g[0] <= 5 && yr - yl >= 45 * k && yr - yl <= 82 * k && Math.abs(mid - cx) <= 12 * k) return new Label(c, cy, -1, -1, true);
            return null;
        }
        int[] nm = fraction(bm, w, h, x0, x1, ya, yb, COL_X[c] * k, k);
        if (nm == null) return null;
        return new Label(c, cy, nm[0], nm[1], false);
    }

    /** Глифы жёлтой маски: {число глифов}. Столбец — глиф, если в нём ≥ 2 жёлтых. */
    static int[] yellowGlyphs(int[] px, int w, int x0, int x1, int ya, int yb) {
        int n = 0; boolean on = false;
        for (int x = x0; x <= x1; x++) {
            int ink = 0;
            if (x < x1) for (int y = ya; y < yb; y++) if (yellow(px[y * w + x])) ink++;
            boolean in = ink >= 2;
            if (in && !on) n++;
            on = in;
        }
        return new int[]{n};
    }

    /**
     * «N/M»: {n, m}; {-1, -1} — косая есть, цифры не прочитаны; null — косой нет (блик значка, не подпись). Глифы —
     * столбцы с чернилами ({@link LordReader#columns}); косая ближе всех к оси колонки; цифры слева и справа от неё —
     * цепочки глифов вплотную (≤ 8 px), каждая цифра уверенно по шаблонам.
     */
    static int[] fraction(Bitmap bm, int w, int h, int x0, int x1, int ya, int yb, float cx, float k) {
        DigitOcr.Mask m = DigitOcr.band(bm, x0 / (float) w, (ya - 1) / (float) h, x1 / (float) w, (yb + 1) / (float) h, 1);
        List<DigitOcr.Glyph> gs = LordReader.columns(m);
        if (gs.size() < 3) return null;
        int sl = -1; float bestD = Float.MAX_VALUE, mid = cx - x0;
        for (int i = 1; i + 1 < gs.size(); i++) {
            DigitOcr.Glyph g = gs.get(i);
            float d = Math.abs((g.x0 + g.x1) / 2f - mid);
            if (LordReader.slash(m, g) && d < bestD) { bestD = d; sl = i; }
        }
        if (sl < 0 || bestD > 22 * k) return null;
        int a = sl - 1;
        while (a > 0 && gs.get(a).x0 - gs.get(a - 1).x1 <= 8 * k) a--;
        int b = sl + 1;
        while (b + 1 < gs.size() && gs.get(b + 1).x0 - gs.get(b).x1 <= 8 * k) b++;
        if (gs.get(sl).x0 - gs.get(sl - 1).x1 > 8 * k || gs.get(sl + 1).x0 - gs.get(sl).x1 > 8 * k) return new int[]{-1, -1};
        int n = number(m, gs, a, sl - 1), mm = number(m, gs, sl + 1, b);
        if (n < 0 || mm <= 0 || n > mm) return new int[]{-1, -1};
        return new int[]{n, mm};
    }

    private static int number(DigitOcr.Mask m, List<DigitOcr.Glyph> gs, int from, int to) {
        if (to - from > 1) return -1;
        int v = 0;
        for (int i = from; i <= to; i++) {
            float[] d = LordReader.digit(m, gs.get(i));
            if (d == null) return -1;
            v = v * 10 + (int) d[0];
        }
        return v;
    }

    // ---------- склейка кадров и прикладывание к таблице ----------

    /** Заход в одну ветку: кадры по порядку, их сдвиги, итог по таблице. */
    static final class Acc {
        final Branch br;
        final List<Page> pages = new ArrayList<>();
        final List<Float> offs = new ArrayList<>(); // абсолютный y = y кадра + off
        String why = ""; // почему не приложилось (журнал)
        int breaks; // кадры, которые не склеились с предыдущим — склейка начата заново, прошлое отброшено
        Acc(Branch br) { this.br = br; }

        /**
         * Кадр после жеста. expected — ожидаемый сдвиг содержимого (px кадра, + вверх по экрану = к концу ветки,
         * 0 — неизвестно). Возвращает сдвиг или NaN — не склеилось.
         */
        float add(Page p, float expected) {
            if (pages.isEmpty()) { pages.add(p); offs.add(0f); return 0; }
            Page q = pages.get(pages.size() - 1);
            float d = shift(q, p, expected);
            if (Float.isNaN(d)) {
                // не склеилось: начинаем заново с этого кадра (склейка по одному куску надёжнее, чем по двум)
                breaks++; pages.clear(); offs.clear(); pages.add(p); offs.add(0f); return Float.NaN;
            }
            pages.add(p); offs.add(offs.get(offs.size() - 1) + d);
            return d;
        }

        /** Кадр не сдвинулся: все подписи на тех же местах. */
        static boolean still(Page a, Page b) {
            if (a.labels.size() != b.labels.size() || a.labels.isEmpty()) return false;
            return score(a, b, 0) == a.labels.size();
        }

        /**
         * Сдвиг d: подпись a на y попадает в b на y − d (та же колонка и текст). Кандидаты — пары одинаковых подписей
         * без противоречий в общей полосе, совпавших не меньше 2 (или 1, если общая одна). Узор ветки повторяется
         * (пара, пара, пара…), и такие сдвиги не отличить по картинке — поэтому, если ожидаемый сдвиг известен
         * (медленный свайп без инерции сдвигает почти на свою длину), берётся кандидат в пределах ±150 px от него
         * с наибольшим числом совпадений, а не просто самый «совпадающий».
         */
        static float shift(Page a, Page b, float expected) {
            float tol = 10 * a.k, win = 150 * a.k;
            float best = Float.NaN; int bestS = 0; float bestE = Float.MAX_VALUE;
            boolean bestIn = false;
            for (Label la : a.labels) for (Label lb : b.labels) {
                if (la.col != lb.col || !la.sameText(lb) || la.n < 0 && !la.max) continue;
                float d = la.y - lb.y;
                // отчёт 1.0.73 (17.12, «Экономика»): направление свайпа известно — кадр не может уехать в другую сторону
                // или дальше длины свайпа (там «склеилось» на −536 вместо +385, и всё прочитанное пропало)
                if (expected != 0 && (d * expected < 0 && Math.abs(d) > tol || Math.abs(d) > Math.abs(expected) + win)) continue;
                int s = score(a, b, d);
                if (s <= 0) continue;
                int overlap = 0;
                float edge = 2 * tol + LABEL_MAX_H * a.k;
                for (Label l : a.labels) { float y = l.y - d; if (y >= b.top + edge && y <= b.bottom - edge) overlap++; }
                if (s < Math.min(2, overlap)) continue;
                float e = expected == 0 ? 0 : Math.abs(d - expected);
                boolean in = expected != 0 && e <= win;
                boolean better = in != bestIn ? in : s > bestS || s == bestS && e < bestE - tol;
                if (better) { bestS = s; best = d; bestE = e; bestIn = in; }
            }
            return best;
        }

        /** Число совпавших подписей при сдвиге d; −1 — противоречие (в общей полосе подпись в одном кадре есть, в другом другая или нет). */
        static int score(Page a, Page b, float d) {
            float tol = 10 * a.k, edge = 2 * tol + LABEL_MAX_H * a.k; int ok = 0;
            for (Label la : a.labels) {
                float y = la.y - d;
                // у края поля подпись может быть под шапкой или плашкой и не прочитаться (17.12: «MAX» на y 103 под
                // заголовком) — там её отсутствие не противоречие
                if (y < b.top + edge || y > b.bottom - edge) continue;
                Label m = null;
                for (Label lb : b.labels) if (lb.col == la.col && Math.abs(lb.y - y) <= tol) m = lb;
                if (m == null) return -1;
                boolean ca = la.n >= 0 || la.max, cb = m.n >= 0 || m.max;
                if (ca && cb && !la.sameText(m)) return -1;
                ok++;
            }
            return ok;
        }

        /** Склейка → ряды. Итог: узел id → уровень (только прочитанные) и признак «вся ветка». null — к таблице не приложилось. */
        Result result() {
            if (pages.isEmpty()) return null;
            float k = pages.get(0).k, dy = ROW_DY * k, tol = 24 * k;
            // все подписи в абсолютных y
            List<float[]> all = new ArrayList<>(); // {absY, col, n, m, max}
            float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE; // видимая полоса (абс.)
            for (int i = 0; i < pages.size(); i++) {
                Page p = pages.get(i); float off = offs.get(i);
                lo = Math.min(lo, p.top + off); hi = Math.max(hi, p.bottom + off);
                for (Label l : p.labels) all.add(new float[]{l.y + off, l.col, l.n, l.m, l.max ? 1 : 0});
            }
            if (all.isEmpty()) return null;
            float base = Float.MAX_VALUE;
            for (float[] l : all) base = Math.min(base, l[0]);
            // ряд подписи по шагу 307; подписи одного узла с разных кадров должны совпасть
            Map<Integer, float[]> cell = new TreeMap<>(); // ряд*3+колонка → {n, m, max}
            int maxRow = 0;
            for (float[] l : all) {
                float r = (l[0] - base) / dy;
                int ri = Math.round(r);
                if (Math.abs(r - ri) * dy > tol) { why = "вне сетки y" + Math.round(l[0]); return null; }
                maxRow = Math.max(maxRow, ri);
                int key = ri * 3 + (int) l[1];
                float[] v = cell.get(key), nv = {l[2], l[3], l[4]};
                if (v == null || v[0] < 0 && v[2] == 0) cell.put(key, nv);
                else if (nv[0] >= 0 || nv[2] == 1) { if (v[0] != nv[0] || v[1] != nv[1] || v[2] != nv[2]) { why = "разные подписи ряд" + ri + " кол" + (int) l[1]; return null; } }
            }
            // ряды, целиком видимые хотя бы на одном кадре (подпись ряда внутри полосы кадра)
            boolean[] full = new boolean[maxRow + 1];
            for (int ri = 0; ri <= maxRow; ri++) {
                float y = base + ri * dy;
                for (int i = 0; i < pages.size(); i++) {
                    Page p = pages.get(i); float off = offs.get(i);
                    if (y - off > p.top + 2 * tol && y - off < p.bottom - 2 * tol) full[ri] = true;
                }
            }
            // ряды выше первой подписи и ниже последней тоже видны? (пустых рядов в таблице нет — ряд без подписей = за краем)
            int found = -1, count = 0;
            for (int o = 1; o + maxRow <= br.rows; o++) {
                if (fits(cell, full, maxRow, o)) { found = o; count++; }
            }
            if (count != 1) { why = (count == 0 ? "не легло на таблицу" : "легло " + count + " способами") + ", рядов " + (maxRow + 1); return null; }
            why = "";
            Result res = new Result(br);
            for (Map.Entry<Integer, float[]> e : cell.entrySet()) {
                int row = found + e.getKey() / 3, col = e.getKey() % 3;
                float[] v = e.getValue();
                int id = br.id[row][col], mx = br.max[row][col];
                if (v[2] == 1) res.levels.put(id, mx);
                else if (v[0] >= 0) res.levels.put(id, (int) v[0]);
            }
            res.firstRow = found; res.lastRow = found + maxRow;
            return res;
        }

        private boolean fits(Map<Integer, float[]> cell, boolean[] full, int maxRow, int o) {
            for (Map.Entry<Integer, float[]> e : cell.entrySet()) {
                int row = o + e.getKey() / 3, col = e.getKey() % 3;
                if (br.id[row][col] == 0) return false;
                float[] v = e.getValue();
                if (v[2] == 0 && v[0] >= 0 && v[1] != br.max[row][col]) return false;
                if (v[2] == 1 && br.max[row][col] <= 0) return false;
            }
            for (int ri = 0; ri <= maxRow; ri++) {
                if (!full[ri]) continue;
                for (int c = 0; c < 3; c++) if (br.id[o + ri][c] != 0 && !cell.containsKey(ri * 3 + c)) return false;
            }
            return true;
        }
    }

    static final class Result {
        final Branch br;
        final Map<Integer, Integer> levels = new TreeMap<>();
        int firstRow, lastRow;
        Result(Branch br) { this.br = br; }
        boolean complete() { return levels.size() == br.nodes(); }
        int sum() { int s = 0; for (int v : levels.values()) s += v; return s; }
        /** Процент, как в игре: вниз до целого. */
        int pct() { return (int) Math.floor(100.0 * sum() / br.levels + 1e-9); }
        JSONObject json() throws JSONException {
            JSONObject o = new JSONObject(), lv = new JSONObject();
            for (Map.Entry<Integer, Integer> e : levels.entrySet()) lv.put(String.valueOf(e.getKey()), e.getValue());
            o.put("levels", lv).put("read", levels.size()).put("of", br.nodes());
            if (complete()) o.put("sum", sum()).put("pct", pct());
            return o;
        }
        @Override public String toString() {
            return String.format(Locale.ROOT, "%s ряды %d–%d из %d, узлов %d/%d%s", br.name, firstRow, lastRow, br.rows, levels.size(), br.nodes(),
                complete() ? ", сумма " + sum() + " = " + pct() + "%" : "");
        }
    }

    /** Ветка без захода: MAX — все узлы на максимуме, закрытая — нули (from: max|locked). */
    static JSONObject all(Branch br, boolean max) throws JSONException {
        Result r = new Result(br);
        for (int row = 1; row <= br.rows; row++) for (int c = 0; c < 3; c++) if (br.id[row][c] != 0) r.levels.put(br.id[row][c], max ? br.max[row][c] : 0);
        return r.json().put("from", max ? "max" : "locked");
    }

    /** Процент ветки по прошлому чтению (account_route.lab_tree.techs[имя].levels); −1 — нет полного прошлого. */
    static int basePct(Branch br, JSONObject levels) {
        if (levels == null) return -1;
        int s = 0, n = 0;
        for (int r = 1; r <= br.rows; r++) for (int c = 0; c < 3; c++) {
            int id = br.id[r][c];
            if (id == 0) continue;
            if (!levels.has(String.valueOf(id))) return -1;
            s += levels.optInt(String.valueOf(id)); n++;
        }
        return (int) Math.floor(100.0 * s / br.levels + 1e-9);
    }

    // ---------- обход ----------

    /**
     * Что делать после кадра ветки: сначала к началу (палец вниз), пока кадр двигается и первый ряд таблицы не виден;
     * потом к концу (палец вверх), пока не прочитаны все узлы или кадр не встал. Свайп в промежутке между колонками
     * (x 252 из 720), медленно, 420 px — кадры перекрываются на два ряда.
     */
    static final class Walk {
        static final int DRAG = 1, FINISH = 0;
        static final int MAX_DRAGS = 30;
        static final float DRAG_PX = 420;
        final Acc acc;
        boolean down; int drags; float lastExpected;
        /** Итог захода: узлы всех кусков склейки (после разрыва прочитанное раньше не теряется), спорные — выброшены. */
        Result res;
        final Map<Integer, Integer> got = new TreeMap<>();
        final java.util.Set<Integer> disputed = new java.util.TreeSet<>();
        int firstRow = Integer.MAX_VALUE, lastRow;
        Walk(Branch br) { acc = new Acc(br); }
        /** Кусок, приложенный к таблице, — в общий итог. Узел с разными уровнями в разных кусках — не записывается. */
        private void merge(Result r) {
            if (r == null) return;
            for (Map.Entry<Integer, Integer> e : r.levels.entrySet()) {
                Integer was = got.get(e.getKey());
                if (was != null && !was.equals(e.getValue())) disputed.add(e.getKey());
                got.put(e.getKey(), e.getValue());
            }
            firstRow = Math.min(firstRow, r.firstRow); lastRow = Math.max(lastRow, r.lastRow);
            Result m = new Result(acc.br);
            for (Map.Entry<Integer, Integer> e : got.entrySet()) if (!disputed.contains(e.getKey())) m.levels.put(e.getKey(), e.getValue());
            m.firstRow = firstRow; m.lastRow = lastRow;
            res = m;
        }
        static final class Act {
            final int kind; final float x, y, y1; final String why;
            Act(int kind, float x, float y, float y1, String why) { this.kind = kind; this.x = x; this.y = y; this.y1 = y1; this.why = why; }
        }
        Act next(Page p, int w, int h) {
            float k = w / 720f;
            Page last = acc.pages.isEmpty() ? null : acc.pages.get(acc.pages.size() - 1);
            boolean moved = last == null || !Acc.still(last, p);
            if (moved) acc.add(p, lastExpected);
            Result cur = acc.result();
            merge(cur);
            boolean atTop = cur != null && cur.firstRow == 1;
            if (res != null && res.complete()) return new Act(FINISH, 0, 0, 0, "ветка прочитана");
            if (!down && (atTop || !moved && last != null)) down = true;
            else if (down && !moved) return new Act(FINISH, 0, 0, 0, "конец ветки");
            if (drags >= MAX_DRAGS) return new Act(FINISH, 0, 0, 0, "прокрутки кончились");
            drags++;
            float x = 252 * k, ya = p.top + 120 * k, yb = ya + DRAG_PX * k;
            if (yb > p.bottom - 20 * k) { yb = p.bottom - 20 * k; ya = yb - DRAG_PX * k; }
            lastExpected = down ? (yb - ya) : -(yb - ya);
            return down ? new Act(DRAG, x, yb, ya, "к концу ветки") : new Act(DRAG, x, ya, yb, "к началу ветки");
        }
    }
}
