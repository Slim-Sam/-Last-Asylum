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
 * <li>вкладка 1 «Снаряжение ворона»: мощь и строки «Бонусных характеристик» (сумма вклада снаряжения героям);
 * <li>вкладка 2 «Развитие Ворона» (игрок 17.12: «почему не сделать?»): здоровье, атака, защита ворона от развития,
 * «Бонус эпиграфа» и «Уровень продвижения» Lv. Панель закрыта (BlueStacks 16.12: на месте панели синяя кнопка
 * «Развитие Ворона») — {@link Page#growButton}: обход нажимает эту кнопку один раз; «Развить» и «Быстрое добавление»
 * не нажимаются никогда;
 * <li>вкладка 3 «Чертёж эпиграфа»: выбранный этап (I…IV; номер чертежа), сколько этапов открыто, мощь чертежа
 * («30.6M» — как на экране) и звёзды (золотые ромбы из 5) четырёх эпиграфов. Этапы не нажимаются: выбор этапа —
 * настройка игрока, читается только показанный чертёж.
 * </ul>
 * Уровни и прогресс предметов «Снаряжения» («Lv.8», жёлтые «67%» на красных плитках) не читаются: мелкие цифры с обводкой ни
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
        /** «Развитие Ворона»: lv, hp, atk, def, epigraph. */
        final Map<String, Long> grow = new TreeMap<>();
        /** Панель развития закрыта — середина синей кнопки «Развитие Ворона» (px), иначе null. */
        float[] growButton;
        /** «Чертёж эпиграфа»: выбранный этап 1…4, открытых этапов, мощь «30.6M», звёзды EP_KEYS (−1 — не прочитано). */
        int epStage = -1, epOpen = -1;
        String epPower;
        final int[] epStars = {-1, -1, -1, -1};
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
        if (t < 0) return null;
        if (t == 3) return epigraphTab(bm, px, ocr);
        Page p = new Page();
        p.tab = t;
        StringBuilder d = new StringBuilder();
        p.power = power(bm, px, ocr, d);
        p.debug.add("power" + d);
        if (t == 0) stats(bm, px, ocr, p); else if (t == 1) gearTab(bm, px, ocr, p); else growTab(bm, px, ocr, p);
        return p;
    }

    /** Lv на светлом/синем фоне: «Lv.N» полной моделью в трёх рамках (≥ 2 совпали) и шаблоны белых цифр — то же число. */
    static int level(Bitmap bm, int[] px, RuTextOcrCnn ocr, float lx0, float lx1, float lvDy, StringBuilder d) {
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        float cy = h + lvDy * k;
        int x0 = Math.round(lx0 * k), x1 = Math.round(lx1 * k);
        int[] band = band(px, w, h, x0, x1, Math.round(cy - 22 * k), Math.round(cy + 22 * k), CrowReader::white, 12 * k, 34 * k);
        int[] ext = band == null ? null : extent(px, w, x0, x1, band[0], band[1], CrowReader::white);
        if (ext == null) return -1;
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
            if (e.getValue() >= 2 && e.getKey() >= 1 && dg != null && dg.endsWith(String.valueOf(e.getKey()))) return e.getKey();
        return -1;
    }

    // ---------- «Чертёж эпиграфа» ----------

    /**
     * Окно вкладки стоит по середине экрана: y = h/2 + (yBS − 640)·k, где yBS — место на BlueStacks 720×1280 (телефон
     * 720×1560 — те же места на 140 ниже). Эпиграфы: верхний, левый, центральный, правый — ряд ромбов и x-полоса.
     */
    static final String[] EP_KEYS = {"top", "left", "center", "right"};
    static final float[][] EP_ROWS = {{190, 295, 425}, {520, 100, 235}, {412, 280, 440}, {520, 490, 625}};
    static final float[] STAGE_X = {180, 303, 425, 547};
    static final float STAGE_Y = 1138, EP_POWER_Y = 728, EP_POWER_X0 = 330, EP_POWER_X1 = 470;

    static float midY(int h, float k, float yBs) { return h / 2f + (yBs - 640) * k; }

    static boolean slate(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r >= 40 && r <= 80 && g >= 45 && g <= 85 && b >= 55 && b <= 100 && b - r >= 5;
    }
    static boolean starGold(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r >= 215 && g >= 165 && b <= 125 && r - b >= 100 && g - b >= 60;
    }

    static Page epigraphTab(Bitmap bm, int[] px, RuTextOcrCnn ocr) {
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        Page p = new Page();
        p.tab = 3;
        // этапы: оранжевый — выбран, голубой — открыт, серый — под замком; иначе вкладка не узнана
        int sel = -1, open = 0;
        StringBuilder sd = new StringBuilder("ep_stages");
        int sy = Math.round(midY(h, k, STAGE_Y));
        for (int i = 0; i < STAGE_X.length; i++) {
            int x = Math.round((STAGE_X[i] - 25) * k), r = 0, g = 0, b = 0, n = 0;
            if (sy < 3 || sy >= h - 3) return null;
            for (int dy = -2; dy <= 2; dy++) for (int dx = -3; dx <= 3; dx++) { int c = px[(sy + dy) * w + x + dx]; r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; n++; }
            r /= n; g /= n; b /= n;
            char st;
            if (r >= 225 && g >= 140 && g <= 215 && b <= 110) { st = 's'; if (sel >= 0) return null; sel = i; open++; }
            else if (b >= 195 && g >= 160 && r <= 140) { st = 'o'; open++; }
            else if (Math.abs(r - g) <= 14 && Math.abs(g - b) <= 14 && r >= 135 && r <= 195) st = 'x';
            else st = '?';
            sd.append(' ').append(st);
            if (st == '?') { p.debug.add(sd.toString()); p.unread = 1; return p; }
        }
        p.debug.add(sd.toString());
        if (sel < 0) { p.unread = 1; return p; }
        p.epStage = sel + 1; p.epOpen = open;
        // мощь чертежа: золотые «30.6M» — полная модель в пяти рамках, два одинаковых чтения
        {
            StringBuilder d = new StringBuilder("ep_power");
            int x0 = Math.round(EP_POWER_X0 * k), x1 = Math.round(EP_POWER_X1 * k);
            float cy = midY(h, k, EP_POWER_Y);
            int[] band = band(px, w, h, x0, x1, Math.round(cy - 30 * k), Math.round(cy + 30 * k), CrowReader::gold, 16 * k, 48 * k);
            int[] ext = band == null ? null : extent(px, w, x0, x1, band[0], band[1], CrowReader::gold);
            if (ext != null) {
                Map<String, Integer> votes = new TreeMap<>();
                float c = (band[0] + band[1]) / 2f, hh = (band[1] - band[0]) / 2f + 6 * k;
                for (int dy : new int[]{0, -2, 2, -1, 1}) {
                    RuTextOcrCnn.OcrLine l = ocr.readBox(bm, Math.max(0, ext[0] - 6 * k) / w, (c - hh + dy * k) / h, Math.min(w, ext[1] + 6 * k) / w, (c + hh + dy * k) / h);
                    String v = l.rawText.replace(" ", "").replace(',', '.').replace('М', 'M').replace('м', 'M').replace('К', 'K').replace('к', 'K').replace('m', 'M').replace('k', 'K');
                    d.append(" [").append(v).append(String.format(java.util.Locale.ROOT, " %.2f]", l.confidence));
                    if (l.confidence >= 0.85f && v.matches("\\d{1,3}(\\.\\d{1,2})?[MKB]")) votes.merge(v, 1, Integer::sum);
                }
                for (Map.Entry<String, Integer> e : votes.entrySet()) if (e.getValue() >= 2) p.epPower = e.getKey();
            }
            p.debug.add(d.toString());
            if (p.epPower == null) p.unread++;
        }
        for (int i = 0; i < EP_KEYS.length; i++) {
            StringBuilder d = new StringBuilder("ep_" + EP_KEYS[i]);
            p.epStars[i] = stars(px, w, h, k, EP_ROWS[i], d);
            p.debug.add(d.toString());
            if (p.epStars[i] < 0) p.unread++;
        }
        return p;
    }

    /**
     * Звёзды эпиграфа: ряд из ровно пяти ромбов (золотые слева, тёмно-синие справа), шаг ровный. Ряд ищется в ±12
     * (720) вокруг места; каждый ряд с ровно пятью ромбами — голос; разные счёты в разных рядах — −1.
     */
    static int stars(int[] px, int w, int h, float k, float[] row, StringBuilder d) {
        int x0 = Math.max(0, Math.round(row[1] * k)), x1 = Math.min(w, Math.round(row[2] * k));
        int yc = Math.round(midY(h, k, row[0])), found = -1;
        int minW = Math.round(6 * k), maxW = Math.round(22 * k);
        for (int y = yc - Math.round(12 * k); y <= yc + Math.round(12 * k); y++) {
            if (y < 2 || y >= h - 2) continue;
            List<int[]> runs = new ArrayList<>(); // {x0, x1, gold?1:0}
            int s = -1, kind = -1;
            for (int x = x0; x <= x1; x++) {
                int ks = -1;
                if (x < x1) {
                    int ns = 0, ng = 0;
                    for (int dy = -2; dy <= 2; dy++) { int c = px[(y + dy) * w + x]; if (slate(c)) ns++; else if (starGold(c)) ng++; }
                    ks = ns >= 3 ? 0 : ng >= 3 ? 1 : -1;
                }
                if (ks != kind) {
                    if (kind >= 0 && s >= 0) runs.add(new int[]{s, x, kind});
                    s = x; kind = ks;
                }
            }
            List<int[]> rh = new ArrayList<>();
            boolean bad = false;
            for (int[] r : runs) { int rw = r[1] - r[0]; if (rw >= minW && rw <= maxW) rh.add(r); else if (rw > maxW) bad = true; }
            if (bad || rh.size() != 5) continue;
            int gold = 0; boolean order = true; float p0 = -1, pMin = 1e9f, pMax = 0;
            for (int i = 0; i < 5; i++) {
                int[] r = rh.get(i);
                if (r[2] == 1) { if (gold != i) order = false; gold++; }
                if (i > 0) { float pt = (r[0] + r[1]) / 2f - (rh.get(i - 1)[0] + rh.get(i - 1)[1]) / 2f; pMin = Math.min(pMin, pt); pMax = Math.max(pMax, pt); }
            }
            if (!order || pMin < 15 * k || pMax > 34 * k || pMax - pMin > 6 * k) continue;
            if (found >= 0 && found != gold) { d.append(" спор ").append(found).append('/').append(gold); return -1; }
            found = gold;
        }
        d.append(' ').append(found);
        return found;
    }

    // ---------- «Развитие Ворона» ----------

    /** Строки панели (телефон 720×1560, 17.12): здоровье, атака, защита, «Бонус эпиграфа» — значения x 240…420. */
    static final float[] GROW_DY = {-801, -752, -704, -655};
    static final String[] GROW_KEYS = {"hp", "atk", "def", "epigraph"};
    static final float GROW_X0 = 240, GROW_X1 = 420, GROW_LV_X0 = 100, GROW_LV_X1 = 260, GROW_LV_DY = -534;
    /** Закрытая панель (BlueStacks 16.12): синяя кнопка «Развитие Ворона» x 230…495, dy −430…−350. */
    static final float GROW_BTN_X0 = 230, GROW_BTN_X1 = 495, GROW_BTN_DY0 = -430, GROW_BTN_DY1 = -350;

    static boolean blue(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return b >= 200 && b - r >= 90 && g >= 110 && g <= 200;
    }

    static void growTab(Bitmap bm, int[] px, RuTextOcrCnn ocr, Page p) {
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        for (int i = 0; i < GROW_DY.length; i++) {
            float cy = h + GROW_DY[i] * k;
            StringBuilder d = new StringBuilder("grow_" + GROW_KEYS[i]);
            String v = number(bm, px, ocr, Math.round(GROW_X0 * k), Math.round(GROW_X1 * k), Math.round(cy - 20 * k), Math.round(cy + 20 * k), k, false, false, d);
            if (v != null && v.matches("\\d+")) p.grow.put(GROW_KEYS[i], Long.parseLong(v));
            p.debug.add(d.toString());
        }
        StringBuilder d = new StringBuilder("grow_lv");
        int lv = p.grow.isEmpty() ? -1 : level(bm, px, ocr, GROW_LV_X0, GROW_LV_X1, GROW_LV_DY, d);
        if (lv > 0) p.grow.put("lv", (long) lv);
        p.debug.add(d.toString());
        if (!p.grow.isEmpty()) { p.unread = 5 - p.grow.size(); return; }
        // панели нет: синяя кнопка «Развитие Ворона» посередине (больше половины рамки — синее)
        int x0 = Math.round(GROW_BTN_X0 * k), x1 = Math.round(GROW_BTN_X1 * k);
        int y0 = Math.max(0, Math.round(h + GROW_BTN_DY0 * k)), y1 = Math.min(h, Math.round(h + GROW_BTN_DY1 * k));
        int n = 0, all = 0;
        for (int y = y0; y < y1; y += 2) for (int x = x0; x < x1; x += 2) { all++; if (blue(px[y * w + x])) n++; }
        p.debug.add("grow_button " + n + "/" + all);
        if (all > 0 && n * 2 > all) p.growButton = new float[]{(x0 + x1) / 2f, (y0 + y1) / 2f};
        p.unread = 5;
    }

    static void stats(Bitmap bm, int[] px, RuTextOcrCnn ocr, Page p) {
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        // Lv: «Lv.» и цифры — полная модель в трёх рамках; цифры шаблонов белых цифр кончаются тем же числом
        {
            StringBuilder d = new StringBuilder("lv");
            p.level = level(bm, px, ocr, LV_X0, LV_X1, LV_DY, d);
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
        return number(bm, px, ocr, x0, x1, ya, yb, k, dots, true, d);
    }

    /** То же; pct=false — «%» в строке не бывает («Развитие Ворона»: широкая «4» в конце — цифра, не «%»). */
    static String number(Bitmap bm, int[] px, RuTextOcrCnn ocr, int x0, int x1, int ya, int yb, float k, boolean dots, boolean pct0, StringBuilder d) {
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
            if (i == l && (gh * 5 < H * 4 && rr[0] >= y0 + 2 && gw * 2 >= gh && gw * 4 <= gh * 5 || cross(px, w, g[0], g[1], rr[0], rr[1]))) c = '+';
            else if (gh * 5 <= H * 2 && rr[0] >= y0 + H / 2) c = '.';
            else if (pct0 && i == r && gw * 5 >= H * 4) c = '%';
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

    /**
     * «+» во всю высоту строки (телефон 17.12, «Бонус эпиграфа +1»): самый широкий ряд — почти вся ширина знака и лежит
     * в средней части (35…65 % высоты), верхний и нижний ряды — узкая палочка (≤ ⅓ ширины). У «4» широкий ряд ниже, у
     * «7» — сверху, у «1» — снизу.
     */
    static boolean cross(int[] px, int w, int x0, int x1, int y0, int y1) {
        int gw = x1 - x0, gh = y1 - y0;
        if (gw < 5 || gh < 6) return false;
        int best = -1, bw = 0, top = 0, bot = 0;
        for (int y = y0; y < y1; y++) {
            int n = 0;
            for (int x = x0; x < x1; x++) if (white(px[y * w + x])) n++;
            if (y == y0) top = n;
            if (y == y1 - 1) bot = n;
            if (n > bw) { bw = n; best = y; }
        }
        float at = (best - y0) / (float) gh;
        return bw * 5 >= gw * 4 && at >= 0.35f && at <= 0.65f && top * 3 <= gw && bot * 3 <= gw;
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
        final Map<String, Long> grow = new TreeMap<>();
        /** «Чертёж эпиграфа»: открытых этапов и по номеру чертежа — {power, stars{top,left,center,right}}. */
        int epOpen = -1;
        final Map<Integer, JSONObject> blueprints = new TreeMap<>();
        final java.util.Set<String> conflict = new java.util.TreeSet<>();
        int frames;

        void add(Page p) {
            if (p == null) return;
            frames++;
            if (p.level > 0) { if (level > 0 && level != p.level) conflict.add("level"); else level = p.level; }
            if (p.power > 0) { if (power > 0 && power != p.power) conflict.add("power"); else power = p.power; }
            for (Map.Entry<String, Long> e : p.stats.entrySet()) { Long o = stats.put(e.getKey(), e.getValue()); if (o != null && !o.equals(e.getValue())) conflict.add(e.getKey()); }
            for (Map.Entry<String, String> e : p.bonus.entrySet()) { String o = bonus.put(e.getKey(), e.getValue()); if (o != null && !o.equals(e.getValue())) conflict.add("b." + e.getKey()); }
            for (Map.Entry<String, Long> e : p.grow.entrySet()) { Long o = grow.put(e.getKey(), e.getValue()); if (o != null && !o.equals(e.getValue())) conflict.add("g." + e.getKey()); }
            if (p.epOpen > 0) { if (epOpen > 0 && epOpen != p.epOpen) conflict.add("ep_open"); else epOpen = p.epOpen; }
            if (p.epStage > 0) {
                try {
                    JSONObject bp = blueprints.get(p.epStage);
                    if (bp == null) { bp = new JSONObject(); blueprints.put(p.epStage, bp); }
                    if (p.epPower != null) { String o = bp.optString("power", null); if (o != null && !o.equals(p.epPower)) conflict.add("ep" + p.epStage + ".power"); else bp.put("power", p.epPower); }
                    JSONObject st = bp.optJSONObject("stars");
                    if (st == null) { st = new JSONObject(); bp.put("stars", st); }
                    for (int i = 0; i < EP_KEYS.length; i++) if (p.epStars[i] >= 0) {
                        int o = st.optInt(EP_KEYS[i], -1);
                        if (o >= 0 && o != p.epStars[i]) conflict.add("ep" + p.epStage + "." + EP_KEYS[i]); else st.put(EP_KEYS[i], p.epStars[i]);
                    }
                } catch (JSONException ignored) { }
            }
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
            JSONObject g = new JSONObject();
            for (Map.Entry<String, Long> e : grow.entrySet()) if (!conflict.contains("g." + e.getKey())) g.put(e.getKey(), e.getValue());
            if (g.length() > 0) o.put("grow", g);
            JSONObject ep = new JSONObject();
            if (epOpen > 0 && !conflict.contains("ep_open")) ep.put("stages_open", epOpen);
            for (Map.Entry<Integer, JSONObject> e : blueprints.entrySet()) {
                JSONObject src = e.getValue(), bp = new JSONObject();
                String pre = "ep" + e.getKey() + ".";
                if (src.has("power") && !conflict.contains(pre + "power")) bp.put("power", src.getString("power"));
                JSONObject st = src.optJSONObject("stars"), so = new JSONObject();
                if (st != null) for (String kk : EP_KEYS) if (st.has(kk) && !conflict.contains(pre + kk)) so.put(kk, st.getInt(kk));
                if (so.length() > 0) bp.put("stars", so);
                if (bp.length() > 0) ep.put(String.valueOf(e.getKey()), bp);
            }
            if (ep.length() > 0) o.put("epigraph", ep);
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
        for (String f : new String[]{"stats", "bonus", "grow"}) {
            JSONObject pf = prev.optJSONObject(f);
            if (pf == null) continue;
            JSONObject nf = v.optJSONObject(f);
            if (nf == null) { nf = new JSONObject(); v.put(f, nf); }
            for (java.util.Iterator<String> it = pf.keys(); it.hasNext(); ) {
                String k = it.next();
                if (!nf.has(k)) { nf.put(k, pf.get(k)); kept++; }
            }
        }
        // «Чертёж эпиграфа»: чертежи, которых в этом чтении нет (показан другой этап), — из прошлого чтения целиком
        JSONObject pe = prev.optJSONObject("epigraph");
        if (pe != null) {
            JSONObject ne = v.optJSONObject("epigraph");
            if (ne == null) { ne = new JSONObject(); v.put("epigraph", ne); }
            for (java.util.Iterator<String> it = pe.keys(); it.hasNext(); ) {
                String k = it.next();
                if (!ne.has(k)) { ne.put(k, pe.get(k)); kept++; }
            }
        }
        if (kept > 0) v.put("kept", kept);
        return kept;
    }
}
