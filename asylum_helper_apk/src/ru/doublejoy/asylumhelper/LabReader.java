package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * «Исследовательская лаборатория» (игрок 16.12: «прочитать весь профиль»): плитки веток 3 в ряд — процент
 * изученного, «Макс. уровень» или замок, подпись ветки внизу плитки; под списком — текущее исследование.
 * Видео игрока 14.12 (телефон 720×1552) и 16.12 (BlueStacks 720×1280): от стрелки «←» до низа баннера 212,
 * панель очереди начинается в 227 от низа кадра; плитка 184 × 288, шаг 302 (единицы 720).
 * Ветка, которую не удалось прочитать с плитки, отдаётся в {@link Page#unread} — шаг visit открывает её,
 * снимает и возвращается (игрок: «заходить в ветку только если снимок ничего не дал»).
 */
final class LabReader {
    private LabReader() {}

    /** Ветки — таблица игры CollegeTechType (id 1…18), подписи как в игре. */
    static final String[] BRANCHES = {"Развитие", "Экономика", "Герой", "Солдат", "Отряд 1", "Отряд 2", "Отряд 3", "Отряд 4",
        "Дуэль альянсов", "Перевозка каравана", "Элитное войско", "Атакующая тактика", "Защитная тактика", "Полное развитие",
        "Процветающая экономика", "Мастерство воина", "Мастерство рейнджера", "Мастерство колдуна"};

    static final float[] COL_X0 = {41, 268, 495};            // левый край плиток (ширина 184)
    static final float TILE_W = 184, TILE_MIN_H = 260, TILE_MAX_H = 316;
    /** Высота плитки (BlueStacks 16.12: 272→563, 575→867, 441→733) — для последнего ряда, под которым нет тёмного промежутка. */
    static final float TILE_NOM_H = 291;
    static final float TOP_BELOW_ARROW = 212, FOOT_FROM_BOTTOM = 227;
    static final float PCT_Y0 = 168, PCT_Y1 = 220;            // процент — от верха плитки
    static final float NAME_Y0 = 226, NAME_Y1 = 286;          // подпись (одна или две строки)
    static final float MAX_Y0 = 160, MAX_Y1 = 225;            // красная плашка «Макс. уровень»

    /**
     * Порядок плиток в сетке (по рядам): ветки в работе — 2, 3, 4, 14, 15, 6, 8, 10, 11, 12, 13, 16, 17, 18 (id
     * CollegeTechType, видео 14.12 телефон и 16.12 BlueStacks), за ними MAX и закрытые. Номер в этом списке — ранг.
     */
    static final int[] ORDER = {2, 3, 4, 14, 15, 6, 8, 10, 11, 12, 13, 16, 17, 18, 1, 5, 9, 7};
    static int rank(int branch) { for (int i = 0; i < ORDER.length; i++) if (ORDER[i] == branch + 1) return i; return -1; }

    /**
     * Неузнанная подпись сверяется только с ветками, ранг которых между узнанными соседями той же группы (в работе /
     * MAX и закрытые), с порогом {@link TextMatch#MAX_RATIO_CONTEXT}. Если узнанные соседи идут не по рангу (игра
     * поменяла порядок) — контекст не используется.
     */
    static void context(List<Tile> tiles) {
        List<Tile> sorted = new ArrayList<>(tiles);
        java.util.Collections.sort(sorted, (a, b) -> Math.abs(a.top - b.top) > 40 ? Integer.compare(a.top, b.top) : Integer.compare(a.col, b.col));
        for (int grp = 0; grp < 2; grp++) {
            List<Tile> g = new ArrayList<>();
            for (Tile t : sorted) if (t.state != null && ("pct".equals(t.state)) == (grp == 0)) g.add(t);
            int prev = -1; boolean ok = true;
            for (Tile t : g) if (t.branch >= 0) { int r = rank(t.branch); if (r <= prev) ok = false; prev = r; }
            if (!ok) continue;
            // до неподвижной точки: узнанная плитка сужает выбор для соседей (с обеих сторон)
            for (boolean changed = true; changed; ) {
            changed = false;
            for (int i = 0; i < g.size(); i++) {
                Tile t = g.get(i);
                if (t.branch >= 0) continue;
                int lo = grp == 0 ? -1 : 13, hi = grp == 0 ? 14 : ORDER.length;
                for (int j = i - 1; j >= 0; j--) if (g.get(j).branch >= 0) { lo = rank(g.get(j).branch); break; }
                for (int j = i + 1; j < g.size(); j++) if (g.get(j).branch >= 0) { hi = rank(g.get(j).branch); break; }
                t.ctxLo = lo; t.ctxHi = hi;
                if (hi - lo - 1 <= 0 || t.nameRead.isEmpty()) continue;
                String[] sub = new String[hi - lo - 1];
                for (int r = lo + 1; r < hi; r++) sub[r - lo - 1] = BRANCHES[ORDER[r] - 1];
                int m = TextMatch.best(t.nameRead, sub, TextMatch.MAX_RATIO_CONTEXT);
                if (m >= 0) { t.branch = ORDER[lo + 1 + m] - 1; t.byContext = true; changed = true; continue; }
                // между узнанными соседями (оба есть) столько же неузнанных плиток, сколько рангов, — по месту
                int a = i, b = i;
                while (a - 1 >= 0 && g.get(a - 1).branch < 0) a--;
                while (b + 1 < g.size() && g.get(b + 1).branch < 0) b++;
                // Граница группы тоже сосед: за последней плиткой «в работе» в кадре сразу идёт MAX/замок — ранги до
                // конца группы (14) все здесь; перед первой MAX/замком сразу плитка «в работе» — с начала группы (13).
                // Отчёт 1.0.72: «Мастерство рейнджера» и «колдуна» (0 %, подписи не прочитаны) между «Мастерством
                // воина» и «Развитием» (MAX) — открывалась одна и та же ветка дважды, «колдун» не читался.
                int si = sorted.indexOf(g.get(b)), sa = sorted.indexOf(g.get(a));
                boolean endSeen = grp == 0 && b + 1 == g.size() && si + 1 < sorted.size()
                    && sorted.get(si + 1).state != null && !"pct".equals(sorted.get(si + 1).state);
                boolean startSeen = grp == 1 && a == 0 && sa > 0 && "pct".equals(sorted.get(sa - 1).state);
                boolean bounded = (a > 0 || startSeen) && (b + 1 < g.size() || endSeen);
                if (bounded && b - a + 1 == hi - lo - 1) {
                    int br = ORDER[lo + 1 + (i - a)] - 1;
                    if (TextMatch.plausible(t.nameRead, BRANCHES[br])) { t.branch = br; t.byContext = true; changed = true; }
                }
            }
            }
        }
    }

    /**
     * Окно ветки (нажатие на плитку): заголовок — название ветки, крупным белым справа от стрелки «←» (BlueStacks
     * 16.12, «Процветающая экономика»). Нужен, когда процент плитки прочитан, а подпись нет. Кандидаты — ветки с
     * рангом строго между lo и hi (соседи по порядку, {@link Tile#ctxLo}); lo = −9 — все. Номер ветки или −1.
     */
    static int branchTitle(Bitmap bm, int[] px, float[] arrow, RuTextOcrCnn ocr, int lo, int hi, StringBuilder dbg) {
        if (arrow == null || ocr == null) return -1;
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        int ya = Math.max(0, Math.round(arrow[1] - 34 * k)), yb = Math.min(h, Math.round(arrow[1] + 34 * k));
        List<int[]> lines = textLines(px, w, Math.round(110 * k), Math.round(700 * k), ya, yb, k);
        if (lines.size() != 1) return -1;
        String raw = readBig(bm, px, ocr, lines.get(0), k);
        if (dbg != null) dbg.append(raw);
        java.util.List<Integer> cand = new ArrayList<>();
        for (int r = 0; r < ORDER.length; r++) if (lo == -9 || (r > lo && r < hi)) cand.add(ORDER[r] - 1);
        return TextMatch.bestOf(raw, BRANCHES, cand);
    }

    /** Крупная белая строка (заголовок окна, ≈ 30 px): куски не шире 140, рамка — строка ± 8 (ед. 720). */
    static String readBig(Bitmap bm, int[] px, RuTextOcrCnn ocr, int[] ln, float k) {
        int w = bm.getWidth(), h = bm.getHeight();
        float ya = Math.max(0, ln[0] - 8 * k) / h, yb = Math.min(h, ln[1] + 8 * k) / h;
        StringBuilder sb = new StringBuilder();
        for (int[] ch : chunks(px, w, ln, k, false)) {
            float a = Math.max(0, ch[0] - 8 * k), b = Math.min(w, ch[1] + 8 * k);
            sb.append(ocr.readBox(bm, a / w, ya, b / w, yb).rawText).append(' ');
        }
        return sb.toString().trim();
    }

    static final class Tile {
        int branch = -1;          // номер в BRANCHES; −1 — подпись не узнана
        String state;             // "pct", "max", "locked"; null — не прочитано
        int pct = -1;
        float cx, cy;             // середина плитки, пиксели кадра (куда нажать, чтобы открыть ветку)
        int top, col;
        String nameRead = "", pctRead = "";
        boolean byContext;
        int ctxLo = -9, ctxHi = -9;   // ранги соседей по порядку (контекст); −9 — порядок не проверен
        boolean ok() { return branch >= 0 && state != null && (!"pct".equals(state) || pct >= 0); }
    }
    static final class Page {
        final List<Tile> tiles = new ArrayList<>();
        final List<Tile> unread = new ArrayList<>();
        String research;          // текущее исследование (как прочитала модель), null — не видно
    }

    /** Плитки, целиком видимые между баннером и панелью очереди; null — не окно лаборатории. */
    static Page page(Bitmap bm, int[] px, float[] arrow, RuTextOcrCnn ocr) {
        if (arrow == null) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        int top = Math.round(arrow[1] + TOP_BELOW_ARROW * k), foot = Math.round(h - FOOT_FROM_BOTTOM * k);
        if (foot - top < TILE_MIN_H * k) return null;
        Page p = new Page();
        boolean[][] gaps = new boolean[3][];
        for (int c = 0; c < 3; c++) {
            int x0 = Math.round((COL_X0[c] + 14) * k), x1 = Math.round((COL_X0[c] + TILE_W - 14) * k);
            // строки-промежутки между плитками — тёмно-синие по всей ширине колонки
            boolean[] gap = new boolean[foot - top];
            for (int y = top; y < foot; y++) gap[y - top] = gapRow(px, w, x0, x1, y);
            // слишком высокая полоса — две плитки слились (светлый промежуток): внутри неё — мягкий порог
            for (int y = 0, s0 = -1; y <= gap.length; y++) {
                boolean in = y < gap.length && !gap[y];
                if (in && s0 < 0) s0 = y;
                if (!in && s0 >= 0) {
                    if (y - s0 > TILE_MAX_H * k) for (int yy = s0; yy < y; yy++) gap[yy] = gapRow(px, w, x0, x1, top + yy, true);
                    s0 = -1;
                }
            }
            gaps[c] = gap;
            int s = -1;
            for (int y = 0; y <= gap.length; y++) {
                boolean in = y < gap.length && !gap[y];
                if (in && s < 0) s = y;
                if (!in && s >= 0) {
                    int t0 = top + s, t1 = top + y; s = -1;
                    // Отчёт 1.0.72 (16.12): под последним рядом («Отряд 1», «Дуэль альянсов» MAX) до панели очереди
                    // светлее промежутка — полоса упиралась в панель и ряд не читался никогда. Плитка целиком выше
                    // панели (от верха до панели не меньше высоты плитки) — берётся по номинальной высоте.
                    if (t1 >= foot - 2 && t0 > top + 2 && foot - t0 >= Math.round((TILE_NOM_H + 6) * k)) t1 = t0 + Math.round(TILE_NOM_H * k);
                    if (t0 <= top + 2 || t1 >= foot - 2) continue; // обрезана баннером или панелью
                    if (t1 - t0 < TILE_MIN_H * k || t1 - t0 > TILE_MAX_H * k) continue;
                    Tile t = tile(bm, px, w, k, c, t0, t1, ocr);
                    p.tiles.add(t);
                }
            }
        }
        // Закрытая ветка («Отряд 3», замок) тёмная, как промежуток: её полоса рвётся на куски и плитка не находилась.
        // Ряд известен по соседней колонке (верх в пределах 8 ед.) — плитка этой колонки в том же ряду берётся по
        // номинальной высоте, если внутри не меньше 40 % строк — не промежуток (пустая клетка конца сетки — сплошь фон).
        List<Integer> rowTops = new ArrayList<>();
        for (Tile t : p.tiles) { boolean seen = false; for (int r : rowTops) if (Math.abs(r - t.top) <= 8 * k) seen = true; if (!seen) rowTops.add(t.top); }
        int nom = Math.round(TILE_NOM_H * k);
        for (int c = 0; c < 3; c++) for (int rt : rowTops) {
            boolean have = false;
            for (Tile t : p.tiles) if (t.col == c && Math.abs(t.top - rt) <= 8 * k) have = true;
            if (have || rt <= top + 2 || rt + nom >= foot - 2) continue;
            int solid = 0;
            for (int y = rt; y < rt + nom; y++) if (!gaps[c][y - top]) solid++;
            if (solid * 10 < nom * 4) continue;
            p.tiles.add(tile(bm, px, w, k, c, rt, rt + nom, ocr));
        }
        if (p.tiles.isEmpty()) return null;
        context(p.tiles);
        for (Tile t : p.tiles) if (!t.ok()) p.unread.add(t);
        return p;
    }

    /**
     * Строки светлого текста (подписи) в полосе: {y0, y1} по рядам, где ≥ 3 светлых пикселей; разрыв ≥ 4 ряда — новая строка.
     * Модель RuTextOcrCnn читает подпись только в тесной рамке: на 5 px выше — уже мусор (видео 14.12).
     */
    static List<int[]> textLines(int[] px, int w, int x0, int x1, int ya, int yb, float k) {
        List<int[]> out = new ArrayList<>();
        int s = -1, last = -1, gapMax = Math.max(3, Math.round(4 * k)), l = Integer.MAX_VALUE, r = -1;
        for (int y = ya; y < yb; y++) {
            int n = 0, rl = Integer.MAX_VALUE, rr = -1;
            for (int x = x0; x < x1; x++) {
                int c = px[y * w + x];
                if (((c >> 16) & 255) > 165 && ((c >> 8) & 255) > 165 && (c & 255) > 165) { n++; rl = Math.min(rl, x); rr = x; }
            }
            if (n >= 3) { if (s < 0) { s = y; l = Integer.MAX_VALUE; r = -1; } last = y; l = Math.min(l, rl); r = Math.max(r, rr); }
            else if (s >= 0 && y - last > gapMax) { if (last - s >= 8 * k) out.add(new int[]{s, last + 1, l, r + 1}); s = -1; }
        }
        if (s >= 0 && last - s >= 8 * k) out.add(new int[]{s, last + 1, l, r + 1});
        return out;
    }

    /**
     * Подпись из списка: каждая строка текста читается в тесной рамке (по краям светлого текста + 8, по высоте 36
     * вокруг середины строки), чтение сверяется со списком ({@link TextMatch#best}). −1 — не уверенно.
     */
    static int readName(Bitmap bm, int[] px, RuTextOcrCnn ocr, List<int[]> lines, float X0, float X1, float k, String[] dict, StringBuilder dbg) {
        return readName(bm, px, ocr, lines, X0, X1, k, dict, dbg, false);
    }
    /** То же для тёмного текста на светлом (карточки и строки Зала реликвий). */
    static int readNameDark(Bitmap bm, int[] px, RuTextOcrCnn ocr, List<int[]> lines, float X0, float X1, float k, String[] dict, StringBuilder dbg) {
        return readName(bm, px, ocr, lines, X0, X1, k, dict, dbg, true);
    }
    /**
     * Строка длиннее ~140 px (ед. 720) сжимается моделью по ширине, а больше 32 букв она не выдаёт вовсе («Очередь
     * отправки на Тайные операции» — 35): строка режется по пробелам на куски не шире 140, каждый читается отдельно.
     */
    static int readName(Bitmap bm, int[] px, RuTextOcrCnn ocr, List<int[]> lines, float X0, float X1, float k, String[] dict, StringBuilder dbg, boolean dark) {
        if (lines.isEmpty() || lines.size() > 2) return -1;
        int w = bm.getWidth(), h = bm.getHeight();
        StringBuilder sb = new StringBuilder();
        for (int[] ln : lines) {
            float cy = (ln[0] + ln[1]) / 2f;
            float ya = Math.max(0, cy - 18 * k) / h, yb = Math.min(h, cy + 18 * k) / h;
            for (int[] ch : chunks(px, w, ln, k, dark)) {
                float a = Math.max(X0, ch[0] - 8 * k), b = Math.min(X1, ch[1] + 8 * k);
                RuTextOcrCnn.OcrLine l = dark ? ocr.readBoxInverted(bm, a / w, ya, b / w, yb) : ocr.readBox(bm, a / w, ya, b / w, yb);
                sb.append(l.rawText).append(' ');
            }
        }
        if (dbg != null) dbg.append(sb.toString().trim());
        return TextMatch.best(sb.toString(), dict);
    }

    /** Куски строки {x0, x1}: слова (разрыв без чернил ≥ 6 px) склеиваются, пока кусок не шире 140 (ед. 720). */
    static List<int[]> chunks(int[] px, int w, int[] ln, float k, boolean dark) {
        List<int[]> words = new ArrayList<>();
        int s = -1, last = -1, gap = Math.max(4, Math.round(6 * k));
        for (int x = ln[2]; x <= ln[3]; x++) {
            boolean ink = false;
            if (x < ln[3]) for (int y = ln[0]; y < ln[1] && !ink; y++) {
                int c = px[y * w + x];
                ink = dark ? RelicReader.darkInk(c) : (((c >> 16) & 255) > 165 && ((c >> 8) & 255) > 165 && (c & 255) > 165);
            }
            if (ink) { if (s < 0) s = x; last = x; }
            else if (s >= 0 && (x - last > gap || x == ln[3])) { words.add(new int[]{s, last + 1}); s = -1; }
        }
        List<int[]> out = new ArrayList<>();
        float max = 140 * k;
        for (int[] wd : words) {
            if (!out.isEmpty() && wd[1] - out.get(out.size() - 1)[0] <= max) out.get(out.size() - 1)[1] = wd[1];
            else out.add(new int[]{wd[0], wd[1]});
        }
        if (out.isEmpty()) out.add(new int[]{ln[2], ln[3]});
        return out;
    }

    static boolean gapRow(int[] px, int w, int x0, int x1, int y) { return gapRow(px, w, x0, x1, y, false); }
    /**
     * Ряд промежутка между плитками: тёмно-синий почти по всей ширине колонки. {@code loose} — для полосы, которая
     * оказалась выше одной плитки: слева промежуток бывает светлее (BlueStacks 16.12: 66,92,130 под «Полным развитием»
     * — две плитки сливались в одну и пропадали), тогда промежуток — ряд без голубого плитки (r<100 g<125 b<160 на 95%).
     * Только внутри слишком высокой полосы: везде он режет плитки с тёмной картинкой и плашками («Солдат», MAX).
     */
    static boolean gapRow(int[] px, int w, int x0, int x1, int y, boolean loose) {
        int dark = 0, n = 0;
        for (int x = x0; x < x1; x += 3) {
            int cc = px[y * w + x], r = (cc >> 16) & 255, g = (cc >> 8) & 255, b = cc & 255;
            n++;
            if (loose ? r < 100 && g < 125 && b < 160 : r < 70 && g < 80 && b < 115) dark++;
        }
        return loose ? dark * 20 >= n * 19 : dark * 10 >= n * 8;
    }

    static Tile tile(Bitmap bm, int[] px, int w, float k, int c, int t0, int t1, RuTextOcrCnn ocr) {
        Tile t = new Tile();
        float X0 = COL_X0[c] * k, X1 = (COL_X0[c] + TILE_W) * k;
        t.cx = (X0 + X1) / 2; t.cy = (t0 + t1) / 2f; t.top = t0; t.col = c;
        int h = bm.getHeight();
        // замок: плитка тёмная (сине-серая), без голубого
        int light = 0, red = 0, n = 0, rn = 0;
        for (int y = Math.round(t0 + 20 * k); y < Math.round(t0 + 150 * k); y += 4)
            for (int x = Math.round(X0 + 10 * k); x < Math.round(X1 - 10 * k); x += 4) {
                int cc = px[y * w + x], b = cc & 255, g = (cc >> 8) & 255; n++;
                if (b >= 190 && g >= 140) light++;
            }
        for (int y = Math.round(t0 + MAX_Y0 * k); y < Math.round(t0 + MAX_Y1 * k); y += 3)
            for (int x = Math.round(X0); x < Math.round(X1); x += 3) {
                int cc = px[y * w + x], r = (cc >> 16) & 255, g = (cc >> 8) & 255, b = cc & 255; rn++;
                if (r >= 190 && g <= 110 && b <= 110) red++;
            }
        if (ocr != null) {
            List<int[]> lines = textLines(px, w, Math.round(X0 + 4 * k), Math.round(X1 - 4 * k), Math.round(t0 + NAME_Y0 * k), Math.round(t0 + NAME_Y1 * k), k);
            StringBuilder dbg = new StringBuilder();
            t.branch = readName(bm, px, ocr, lines, X0, X1, k, BRANCHES, dbg);
            t.nameRead = dbg.toString();
        }
        if (light * 10 < n * 2) { t.state = "locked"; return t; }
        if (red * 100 >= rn * 12) { t.state = "max"; return t; }
        String s = OutlineDigits.read(bm, pctBox(c, t0, k));
        t.pctRead = s == null ? "" : s;
        if (s != null && s.matches("\\d{1,3}%")) {
            int v = Integer.parseInt(s.substring(0, s.length() - 1));
            if (v <= 100) { t.state = "pct"; t.pct = v; }
        }
        return t;
    }

    /** Рамка процента плитки {x0, x1, y0, y1}, пиксели. */
    static int[] pctBox(int c, int t0, float k) {
        return new int[]{Math.round((COL_X0[c] + 30) * k), Math.round((COL_X0[c] + TILE_W - 30) * k), Math.round(t0 + PCT_Y0 * k), Math.round(t0 + PCT_Y1 * k)};
    }

    /** Накопитель вкладки: ветка → состояние; одна ветка на разных кадрах с разными значениями — сомнительно, не пишется. */
    static final class Acc {
        final java.util.Map<Integer, String> vals = new java.util.TreeMap<>();
        final java.util.Set<Integer> conflict = new java.util.TreeSet<>();
        int unread; // сколько плиток открыто, потому что общий снимок их не дал
        /** Плитку стоит открыть: её ветка (или хоть одна из возможных по порядку) ещё не прочитана. */
        boolean wanted(Tile t) {
            // окно ветки даёт только название: открывать есть смысл, когда прочитан процент (или MAX), а подпись — нет
            if (t.state == null || "locked".equals(t.state) || ("pct".equals(t.state) && t.pct < 0)) return false;
            if (t.branch >= 0) return false;
            if (t.ctxLo == -9) return true;
            for (int r = t.ctxLo + 1; r < t.ctxHi; r++) if (r >= 0 && r < ORDER.length && !vals.containsKey(ORDER[r] - 1)) return true;
            return false;
        }
        /** Ключ «той же» неузнанной плитки в соседних кадрах прокрутки — чтобы не открывать её дважды. */
        static String openKey(Tile t) { return t.branch >= 0 ? "b" + t.branch : t.ctxLo == -9 ? "any" : "r" + t.ctxLo + ":" + t.ctxHi; }
        /** Плитка t, название которой дал заголовок открытого окна ветки. */
        void put(int branch, Tile t) {
            Tile c = new Tile(); c.branch = branch; c.state = t.state; c.pct = t.pct;
            Page p = new Page(); p.tiles.add(c); add(p);
        }
        void add(Page p) {
            if (p == null) return;
            for (Tile t : p.tiles) {
                if (!t.ok()) continue;
                String v = "pct".equals(t.state) ? t.pct + "%" : t.state;
                String o = vals.get(t.branch);
                if (o != null && !o.equals(v)) conflict.add(t.branch);
                else vals.put(t.branch, v);
            }
        }
        JSONObject json() throws JSONException {
            JSONObject o = new JSONObject(), b = new JSONObject();
            for (java.util.Map.Entry<Integer, String> e : vals.entrySet()) {
                if (conflict.contains(e.getKey())) continue;
                String v = e.getValue();
                if (v.endsWith("%")) b.put(BRANCHES[e.getKey()], Integer.parseInt(v.substring(0, v.length() - 1)));
                else b.put(BRANCHES[e.getKey()], v);
            }
            o.put("branches", b);
            o.put("read", b.length());
            o.put("of", BRANCHES.length);
            if (!conflict.isEmpty()) o.put("conflicts", conflict.size());
            if (unread > 0) o.put("opened", unread);
            return o;
        }
    }
}
