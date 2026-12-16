package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Гнездо ворона («Искры войны», игрок 16.12: «прочитать весь профиль»). Окно привязано к низу экрана: на BlueStacks
 * 720×1280 и телефоне 720×1552 панели стоят на одном расстоянии от нижнего края, поэтому все места — dy от низа
 * (единицы 720). Светлый текст на тёмной панели — модель RuTextOcrCnn без инверсии; число берётся, только если
 * разные режимы чтения в нескольких рамках дали одно и то же. Сомнительное не возвращается.
 *
 * <ul>
 * <li>вкладка 0 «Характеристики»: Lv ворона, мощь, параметры ворона (атака, здоровье, защита) и их перевод героям;
 * <li>вкладка 1 «Снаряжение ворона»: мощь и строки «Бонусных характеристик» (сумма вклада снаряжения героям).
 * </ul>
 * Уровни и прогресс предметов («Lv.8», жёлтые «67%» на красных плитках) не читаются: мелкие цифры с обводкой ни
 * модель, ни шаблоны уверенно не берут (стенд 16.12) — догадка в профиль не пишется.
 */
final class CrowReader {
    private CrowReader() {}

    /**
     * Пробы фона нижних вкладок: у левого края каждой (x) у самого низа (dy −7), ниже подписей — выбранная вкладка
     * светлая (~197,207,216), прочие тёмные (≤ 100,115,130).
     */
    static final float[] TAB_X = {22, 202, 384, 565};
    static final float TAB_DY = -7;

    /** Выбранная нижняя вкладка 0…3; −1 — ни одной светлой или несколько (не окно ворона). */
    static int tab(int[] px, int w, int h) {
        float k = w / 720f;
        int y = Math.round(h + TAB_DY * k), found = -1;
        if (y < 0 || y >= h) return -1;
        for (int i = 0; i < TAB_X.length; i++) {
            int x = Math.round(TAB_X[i] * k), r = 0, g = 0, b = 0, n = 0;
            for (int dx = -6; dx <= 6; dx += 3) for (int dy = -2; dy <= 2; dy += 2) {
                int c = px[Math.min(h - 1, y + dy) * w + Math.max(0, Math.min(w - 1, x + dx))];
                r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; n++;
            }
            r /= n; g /= n; b /= n;
            if (r >= 175 && g >= 185 && b >= 195) { if (found >= 0) return -1; found = i; }
            else if (r > 130 || g > 140 || b > 155) return -1; // ни светлая, ни тёмная — не полоса вкладок
        }
        return found;
    }

    static final class Page {
        int tab = -1;
        int level = -1;
        long power = -1;
        /** «Параметры ворона»: atk/hp/def — ворона, hero_atk/hero_hp/hero_def — перевод героям (правая колонка). */
        final Map<String, Long> stats = new TreeMap<>();
        /** «Бонусные характеристики»: ключ BONUS_KEYS (+ «_pct» для «↑»), значение как на экране («5.275%», «2046615»). */
        final Map<String, String> bonus = new TreeMap<>();
        int unread;
        final List<String> debug = new ArrayList<>();
    }

    // ---------- общее ----------

    /** Мощь: золотые цифры над панелью; ищется полоса золота в x 280…500, dy −700…−600. */
    static final float POWER_X0 = 280, POWER_X1 = 500, POWER_DY0 = -700, POWER_DY1 = -600;

    static boolean gold(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r >= 215 && g >= 160 && b <= 120 && r - b >= 120;
    }

    static long power(Bitmap bm, int[] px, RuTextOcrCnn ocr, StringBuilder dbg) {
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        int x0 = Math.round(POWER_X0 * k), x1 = Math.round(POWER_X1 * k);
        int[] band = band(px, w, h, x0, x1, Math.round(h + POWER_DY0 * k), Math.round(h + POWER_DY1 * k), CrowReader::gold, 18 * k, 48 * k);
        if (band == null) return -1;
        int[] ext = extent(px, w, x0, x1, band[0], band[1], CrowReader::gold);
        if (ext == null) return -1;
        String v = agreed(bm, ocr, ext[0] - 6 * k, ext[1] + 6 * k, (band[0] + band[1]) / 2f, (band[1] - band[0]) / 2f + 6 * k, k, "\\d{1,3}(,\\d{3})+", false, dbg);
        return v == null ? -1 : Long.parseLong(v.replace(",", ""));
    }

    /**
     * Число в рамке x0…x1 вокруг cy (полувысота hh) в трёх рамках по y (0, −2, +2): полная модель и словарь «только
     * цифры» (stat — «цифры, точка, %») уверенно (≥ 0,85) дали одни и те же цифры. Значение — чтение полной модели без
     * «+» и пробелов, если так совпало хотя бы в двух рамках.
     */
    static String agreed(Bitmap bm, RuTextOcrCnn ocr, float x0, float x1, float cy, float hh, float k, String format, boolean stat, StringBuilder dbg) {
        int w = bm.getWidth(), h = bm.getHeight();
        Map<String, Integer> votes = new TreeMap<>();
        float a = Math.max(0, x0) / w, b = Math.min(w, x1) / w;
        for (int dy : new int[]{0, -2, 2}) {
            float y0 = Math.max(0, cy - hh + dy * k) / h, y1 = Math.min(h, cy + hh + dy * k) / h;
            RuTextOcrCnn.OcrLine full = ocr.readBox(bm, a, y0, b, y1);
            RuTextOcrCnn.OcrLine dg = stat ? ocr.readStatValue(bm, a, y0, b, y1) : ocr.readDigits(bm, a, y0, b, y1);
            String f = full.rawText.replace(" ", "").replace("+", "").trim();
            if (dbg != null) dbg.append(" [").append(f).append('/').append(dg.rawText).append(']');
            if (full.confidence < 0.85f || dg.confidence < 0.85f || !f.matches(format)) continue;
            String fd = stat ? f.replace(",", "") : f.replaceAll("[^0-9]", "");
            String dd = stat ? dg.rawText.trim() : dg.rawText.trim();
            if (!fd.equals(dd)) continue;
            votes.merge(f, 1, Integer::sum);
        }
        for (Map.Entry<String, Integer> e : votes.entrySet()) if (e.getValue() >= 2) return e.getKey();
        return null;
    }

    interface Ink { boolean is(int c); }

    static boolean white(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r >= 185 && g >= 185 && b >= 185 && Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) <= 45;
    }
    /** Подписи бонусов — серо-голубые (~130,145,160) на тёмной панели (~20,35,50). */
    static boolean label(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r >= 95 && g >= 105 && b >= 115 && Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) <= 60;
    }
    static boolean green(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return g >= 150 && g - r >= 60 && g - b >= 60;
    }

    /** Первая полоса рядов с чернилами (≥ 2 px) в ya…yb высотой minH…maxH: {y0, y1}; null — нет. */
    static int[] band(int[] px, int w, int h, int x0, int x1, int ya, int yb, Ink ink, float minH, float maxH) {
        for (int[] b : bands(px, w, h, x0, x1, ya, yb, ink, minH, maxH)) return b;
        return null;
    }

    static List<int[]> bands(int[] px, int w, int h, int x0, int x1, int ya, int yb, Ink ink, float minH, float maxH) {
        List<int[]> out = new ArrayList<>();
        int s = -1, last = -1;
        ya = Math.max(0, ya); yb = Math.min(h, yb); x0 = Math.max(0, x0); x1 = Math.min(w, x1);
        for (int y = ya; y <= yb; y++) {
            int n = 0;
            if (y < yb) for (int x = x0; x < x1; x++) if (ink.is(px[y * w + x])) n++;
            if (n >= 2) { if (s < 0) s = y; last = y; }
            else if (s >= 0 && (y - last >= 3 || y == yb)) {
                int hh = last + 1 - s;
                if (hh >= minH && hh <= maxH) out.add(new int[]{s, last + 1});
                s = -1;
            }
        }
        return out;
    }

    /** Левый и правый край чернил в рамке: {x0, x1}; null — пусто. */
    static int[] extent(int[] px, int w, int x0, int x1, int y0, int y1, Ink ink) {
        int l = Integer.MAX_VALUE, r = -1;
        for (int y = y0; y < y1; y++) for (int x = Math.max(0, x0); x < Math.min(w, x1); x++) if (ink.is(px[y * w + x])) { l = Math.min(l, x); r = Math.max(r, x); }
        return r < 0 ? null : new int[]{l, r + 1};
    }

    /** Вертикальные куски чернил {x0, x1} (разрыв ≥ gap колонок). */
    static List<int[]> glyphs(int[] px, int w, int x0, int x1, int y0, int y1, Ink ink, int gap) {
        List<int[]> out = new ArrayList<>();
        int s = -1, last = -1;
        for (int x = Math.max(0, x0); x <= Math.min(w, x1); x++) {
            boolean on = false;
            if (x < Math.min(w, x1)) for (int y = y0; y < y1 && !on; y++) on = ink.is(px[y * w + x]);
            if (on) { if (s < 0) s = x; last = x; }
            else if (s >= 0 && x - last >= gap) { out.add(new int[]{s, last + 1}); s = -1; }
        }
        if (s >= 0) out.add(new int[]{s, last + 1});
        return out;
    }

    /** Ряды чернил куска: {верх, низ}. */
    static int[] rows(int[] px, int w, int x0, int x1, int y0, int y1, Ink ink) {
        int t = -1, b = -1;
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) if (ink.is(px[y * w + x])) { if (t < 0) t = y; b = y + 1; break; }
        return new int[]{t, b};
    }

    // ---------- «Характеристики» ----------

    /**
     * Ряды параметров (dy центра). Левая колонка x 70…330 (белое, затем зелёный прирост), правая 411…548: значки
     * кончаются на x 67 и 407, а между «1» и соседней цифрой разрыв до 7 px — значок отрезается местом, не разрывом.
     */
    static final float[] STAT_DY = {-537, -490, -442};
    static final String[] STAT_KEYS = {"atk", "hp", "def"};
    static final float LEFT_X0 = 70, LEFT_X1 = 330, RIGHT_X0 = 411, RIGHT_X1 = 548;
    /** «Lv.135» на синем флажке слева: x 40…150, dy −368. */
    static final float LV_X0 = 40, LV_X1 = 150, LV_DY = -368;

    static Page page(Bitmap bm, int[] px, RuTextOcrCnn ocr) {
        if (ocr == null) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        int t = tab(px, w, h);
        if (t != 0 && t != 1) return null;
        Page p = new Page();
        p.tab = t;
        StringBuilder d = new StringBuilder();
        p.power = power(bm, px, ocr, d);
        p.debug.add("power" + d);
        if (t == 0) stats(bm, px, ocr, p); else gearTab(bm, px, ocr, p);
        return p;
    }

    static void stats(Bitmap bm, int[] px, RuTextOcrCnn ocr, Page p) {
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        // Lv: «Lv.» и цифры — полная модель в трёх рамках; цифры шаблонов белых цифр кончаются тем же числом
        {
            StringBuilder d = new StringBuilder("lv");
            float cy = h + LV_DY * k;
            int x0 = Math.round(LV_X0 * k), x1 = Math.round(LV_X1 * k);
            int[] band = band(px, w, h, x0, x1, Math.round(cy - 22 * k), Math.round(cy + 22 * k), CrowReader::white, 12 * k, 34 * k);
            int[] ext = band == null ? null : extent(px, w, x0, x1, band[0], band[1], CrowReader::white);
            if (ext != null) {
                float c = (band[0] + band[1]) / 2f, hh = (band[1] - band[0]) / 2f + 6 * k;
                Map<Integer, Integer> votes = new TreeMap<>();
                for (int dy : new int[]{0, -2, 2}) {
                    RuTextOcrCnn.OcrLine l = ocr.readBox(bm, (ext[0] - 6 * k) / w, (c - hh + dy * k) / h, (ext[1] + 6 * k) / w, (c + hh + dy * k) / h);
                    String s = l.rawText.replace(" ", "").toLowerCase(java.util.Locale.ROOT);
                    d.append(" [").append(s).append(']');
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("^[l1i]?[vу]\\.?(\\d{1,3})$").matcher(s);
                    if (l.confidence >= 0.85f && m.find()) votes.merge(Integer.parseInt(m.group(1)), 1, Integer::sum);
                }
                float[] rej = new float[1];
                String dg = DigitOcr.read(bm, (ext[0] - 6 * k) / w, (c - hh) / h, (ext[1] + 6 * k) / w, (c + hh) / h, 1, rej);
                d.append(" dg ").append(dg);
                for (Map.Entry<Integer, Integer> e : votes.entrySet())
                    if (e.getValue() >= 2 && e.getKey() >= 1 && dg.endsWith(String.valueOf(e.getKey()))) p.level = e.getKey();
            }
            if (p.level < 0) p.unread++;
            p.debug.add(d.toString());
        }
        for (int i = 0; i < 3; i++) {
            float cy = h + STAT_DY[i] * k;
            int ya = Math.round(cy - 20 * k), yb = Math.round(cy + 20 * k);
            // левая колонка: белая часть до зелёного прироста
            StringBuilder d = new StringBuilder(STAT_KEYS[i]);
            int lx0 = Math.round(LEFT_X0 * k), lx1 = Math.round(LEFT_X1 * k);
            int[] gr = extent(px, w, lx0, lx1, ya, yb, CrowReader::green);
            int wx1 = gr == null ? lx1 : gr[0] - Math.round(2 * k);
            String v = number(bm, px, ocr, lx0, wx1, ya, yb, k, false, d);
            if (v != null && v.matches("\\d+")) p.stats.put(STAT_KEYS[i], Long.parseLong(v)); else p.unread++;
            p.debug.add(d.toString());
            d = new StringBuilder("hero_" + STAT_KEYS[i]);
            v = number(bm, px, ocr, Math.round(RIGHT_X0 * k), Math.round(RIGHT_X1 * k), ya, yb, k, false, d);
            if (v != null && v.matches("\\d+")) p.stats.put("hero_" + STAT_KEYS[i], Long.parseLong(v)); else p.unread++;
            p.debug.add(d.toString());
        }
    }

    /**
     * Белое число в колонке x0…x1, ряды ya…yb: самая правая группа знаков (разрыв внутри < 14 px). Знаки размечаются по форме: «+» (ниже ⅔ строки, не касается её краёв) снимается,
     * точка/запятая — низкий знак у основания, «%» — самый широкий (≥ 0,8 высоты), прочее — цифры. Цифры читаются
     * двумя независимыми способами: шаблоны белых цифр DigitOcr и модель «только цифры» (в двух рамках из пяти);
     * число цифр должно совпасть с разметкой. Возврат — цифры (dots: с точкой по разметке) и «%»; null — сомнительно.
     */
    static String number(Bitmap bm, int[] px, RuTextOcrCnn ocr, int x0, int x1, int ya, int yb, float k, boolean dots, StringBuilder d) {
        int w = bm.getWidth(), h = bm.getHeight();
        int[] band = null;
        for (int[] b : bands(px, w, h, x0, x1, ya, yb, CrowReader::white, 9 * k, 34 * k)) if (band == null || b[1] - b[0] > band[1] - band[0]) band = b;
        if (band == null) { d.append(" no band"); return null; }
        int y0 = band[0], y1 = band[1], H = y1 - y0;
        List<int[]> gs = glyphs(px, w, x0, x1, y0, y1, CrowReader::white, 1);
        if (gs.isEmpty()) return null;
        int r = gs.size() - 1, l = r;
        while (l > 0 && gs.get(l)[0] - gs.get(l - 1)[1] < 14 * k) l--;
        StringBuilder shape = new StringBuilder();
        int dx0 = -1, dx1 = -1, digits = 0;
        boolean pct = false;
        for (int i = l; i <= r; i++) {
            int[] g = gs.get(i), rr = rows(px, w, g[0], g[1], y0, y1, CrowReader::white);
            int gh = rr[1] - rr[0], gw = g[1] - g[0];
            char c;
            if (i == l && gh * 5 < H * 4 && rr[0] >= y0 + 2 && gw * 2 >= gh && gw * 4 <= gh * 5) c = '+';
            else if (gh * 5 <= H * 2 && rr[0] >= y0 + H / 2) c = '.';
            else if (i == r && gw * 5 >= H * 4) c = '%';
            else { c = 'd'; digits++; if (dx0 < 0) dx0 = g[0]; dx1 = g[1]; }
            if (c == '+' && i != l) return null;
            if (c == '%') pct = true;
            shape.append(c);
        }
        d.append(" {").append(shape).append('}').append(" H").append(H);
        if (digits == 0 || shape.indexOf("d") < 0 || shape.indexOf("%") >= 0 && shape.indexOf("%") != shape.length() - 1) return null;
        float a = Math.max(0, dx0 - 4 * k) / w, b = Math.min(w, dx1 + 4 * k) / w, cy = (y0 + y1) / 2f, hh = Math.max(12 * k, H / 2f + 5 * k);
        float[] rej = new float[1];
        String t = DigitOcr.read(bm, a, Math.max(0, cy - hh) / h, b, Math.min(h, cy + hh) / h, 1, rej);
        d.append(" dg ").append(t);
        if (t == null || t.length() != digits) return null;
        int ok = 0;
        for (int dy : new int[]{0, -1, 1, -2, 2}) {
            RuTextOcrCnn.OcrLine m = ocr.readDigits(bm, a, Math.max(0, cy - hh + dy * k) / h, b, Math.min(h, cy + hh + dy * k) / h);
            d.append(String.format(java.util.Locale.ROOT, " [%s %.2f]", m.rawText, m.confidence));
            if (m.confidence >= 0.85f && t.equals(m.rawText.trim())) ok++;
        }
        if (ok < 2) return null;
        StringBuilder out = new StringBuilder();
        int di = 0;
        for (int i = 0; i < shape.length(); i++) {
            char c = shape.charAt(i);
            if (c == 'd') out.append(t.charAt(di++));
            else if (c == '.' && dots) out.append('.');
            else if (c == '%') out.append('%');
        }
        String v = out.toString();
        return v.matches("\\d+(\\.\\d+)?%?") ? v : null;
    }

    // ---------- «Снаряжение ворона» ----------

    /** Подписи «Бонусных характеристик» без «↑»: стрелка (процентная строка) различается по «%» значения. */
    static final String[] BONUS = {"Урон крита", "Шанс крита", "Наносимый героем урон", "Здоровье героя", "Атака героя", "Защита героя",
        "Здоровье ворона", "Атака ворона", "Защита ворона"};
    static final String[] BONUS_KEYS = {"crit_dmg", "crit_rate", "hero_dmg", "hero_hp", "hero_atk", "hero_def", "crow_hp", "crow_atk", "crow_def"};
    /** Строки: подпись x 40…470, значение — правее 470 до 690; ряды в dy −560…−285 (под заголовком панели). */
    static final float BONUS_DY0 = -560, BONUS_DY1 = -285, LABEL_X0 = 40, LABEL_X1 = 470, VAL_X1 = 690;

    /**
     * Подпись → индекс BONUS. Модель теряет «г» в «героя» («атака е0о», телефон 16.12), и «героя» с «ворона» почти
     * равноудалены — сверка идёт только с подписями героя (первое слово различает их надёжно), а строка ворона —
     * если в прочитанном есть «вор»/«орон».
     */
    static int bonusIndex(String read) {
        String r = read.replace("↑", "");
        int b = TextMatch.best(r, java.util.Arrays.copyOf(BONUS, 6));
        if (b >= 3 && b <= 5) {
            String n = r.toLowerCase(java.util.Locale.ROOT);
            if (n.contains("вор") || n.contains("орон")) b += 3;
        }
        return b;
    }

    static void gearTab(Bitmap bm, int[] px, RuTextOcrCnn ocr, Page p) {
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        int lx0 = Math.round(LABEL_X0 * k), lx1 = Math.round(LABEL_X1 * k), vx1 = Math.round(VAL_X1 * k);
        for (int[] ln : bands(px, w, h, lx0, lx1, Math.round(h + BONUS_DY0 * k), Math.round(h + BONUS_DY1 * k), CrowReader::label, 12 * k, 34 * k)) {
            StringBuilder d = new StringBuilder();
            int[] ve = extent(px, w, lx1, vx1, ln[0], ln[1], CrowReader::white);
            int[] le = extent(px, w, lx0, lx1, ln[0], ln[1], CrowReader::label);
            if (ve == null || le == null) { p.unread++; p.debug.add("bonus row " + ln[0] + " без значения"); continue; }
            // подпись — куски по словам не шире 140 (модель сжимает длинную строку)
            StringBuilder read = new StringBuilder();
            float cy = (ln[0] + ln[1]) / 2f;
            for (int[] ch : chunks(px, w, le[0], le[1], ln[0], ln[1], k)) {
                RuTextOcrCnn.OcrLine l = ocr.readBox(bm, Math.max(0, ch[0] - 6 * k) / w, Math.max(0, cy - 16 * k) / h, Math.min(w, ch[1] + 6 * k) / w, Math.min(h, cy + 16 * k) / h);
                read.append(l.rawText).append(' ');
            }
            int b = bonusIndex(read.toString());
            String v = number(bm, px, ocr, lx1, vx1, ln[0] - Math.round(6 * k), ln[1] + Math.round(6 * k), k, true, d);
            p.debug.add("bonus '" + read.toString().trim() + "' → " + (b < 0 ? "?" : BONUS[b]) + " =" + v + d);
            if (b < 0 || v == null) { p.unread++; continue; }
            p.bonus.put(BONUS_KEYS[b] + (v.endsWith("%") && !BONUS_KEYS[b].startsWith("crit") && !"hero_dmg".equals(BONUS_KEYS[b]) ? "_pct" : ""), v);
        }
    }

    /** Куски строки {x0, x1}: слова (разрыв ≥ 6 px) склеиваются, пока кусок не шире 140 (ед. 720). */
    static List<int[]> chunks(int[] px, int w, int x0, int x1, int y0, int y1, float k) {
        List<int[]> out = new ArrayList<>();
        for (int[] g : glyphs(px, w, x0, x1, y0, y1, CrowReader::label, Math.max(4, Math.round(6 * k)))) {
            if (!out.isEmpty() && g[1] - out.get(out.size() - 1)[0] <= 140 * k) out.get(out.size() - 1)[1] = g[1];
            else out.add(new int[]{g[0], g[1]});
        }
        return out;
    }

    // ---------- склейка кадров ----------

    /** Кадры обхода → одно чтение: значение принимается, если ни один кадр не дал другого. */
    static final class Acc {
        int level = -1; long power = -1;
        final Map<String, Long> stats = new TreeMap<>();
        final Map<String, String> bonus = new TreeMap<>();
        final java.util.Set<String> conflict = new java.util.TreeSet<>();
        int frames;

        void add(Page p) {
            if (p == null) return;
            frames++;
            if (p.level > 0) { if (level > 0 && level != p.level) conflict.add("level"); else level = p.level; }
            if (p.power > 0) { if (power > 0 && power != p.power) conflict.add("power"); else power = p.power; }
            for (Map.Entry<String, Long> e : p.stats.entrySet()) { Long o = stats.put(e.getKey(), e.getValue()); if (o != null && !o.equals(e.getValue())) conflict.add(e.getKey()); }
            for (Map.Entry<String, String> e : p.bonus.entrySet()) { String o = bonus.put(e.getKey(), e.getValue()); if (o != null && !o.equals(e.getValue())) conflict.add("b." + e.getKey()); }
        }

        /** account_route.crow; null — ничего не прочитано. Спорные поля (кадры разошлись) не пишутся. */
        JSONObject json() throws JSONException {
            JSONObject o = new JSONObject();
            if (level > 0 && !conflict.contains("level")) o.put("level", level);
            if (power > 0 && !conflict.contains("power")) o.put("power", power);
            JSONObject s = new JSONObject();
            for (Map.Entry<String, Long> e : stats.entrySet()) if (!conflict.contains(e.getKey())) s.put(e.getKey(), e.getValue());
            if (s.length() > 0) o.put("stats", s);
            JSONObject b = new JSONObject();
            for (Map.Entry<String, String> e : bonus.entrySet()) if (!conflict.contains("b." + e.getKey())) b.put(e.getKey(), e.getValue());
            if (b.length() > 0) o.put("bonus", b);
            return o.length() == 0 ? null : o;
        }
    }

    /**
     * Дозапись прошлого чтения: Lv, мощь и строки stats/bonus, которых в этом чтении нет (вкладка не открылась или
     * число сомнительно), берутся из prev; сколько взято — v."kept" (как у Резиденции).
     */
    static int mergePrev(JSONObject prev, JSONObject v) throws JSONException {
        v.remove("kept");
        if (prev == null) return 0;
        int kept = 0;
        for (String f : new String[]{"level", "power"}) if (!v.has(f) && prev.has(f)) { v.put(f, prev.get(f)); kept++; }
        for (String f : new String[]{"stats", "bonus"}) {
            JSONObject pf = prev.optJSONObject(f);
            if (pf == null) continue;
            JSONObject nf = v.optJSONObject(f);
            if (nf == null) { nf = new JSONObject(); v.put(f, nf); }
            for (java.util.Iterator<String> it = pf.keys(); it.hasNext(); ) {
                String k = it.next();
                if (!nf.has(k)) { nf.put(k, pf.get(k)); kept++; }
            }
        }
        if (kept > 0) v.put("kept", kept);
        return kept;
    }
}
