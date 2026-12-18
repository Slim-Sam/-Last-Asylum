package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * «Зал реликвий» (игрок 16.12: «прочитать весь профиль и вытащить необходимые параметры»).
 * «Обзор» — общая мощь, прогресс UR/SSR/SR и «Детали бонусов реликвий» (подпись → итог по всем реликвиям);
 * «Галерея» UR/SSR/SR — карточки: название и «Lv.N» (тёмная карточка — реликвии нет). Карточка, которую не удалось
 * прочитать, отдаётся в {@link Gallery#unread}: шаг visit открывает её, снимает и закрывает (игрок: «заходить в
 * каждую реликвию только если снимок ничего не дал»). Видео игрока 08.12 (телефон) и 16.12 (BlueStacks).
 */
final class RelicReader {
    private RelicReader() {}

    /** Реликвии по качеству — таблицы игры Building + DecorateUpgrade (scripts/audit_relics.py, клиент v1.0.124). */
    static final String[] UR = {"Брошь двойного дракона", "Золотое перо", "Амулет красного янтаря", "Звездные кубики", "Печать воина",
        "Печать рейнджера", "Печать колдуна", "Карта пророчества", "Утерянный свиток", "Сфинкс", "Карманные часы", "Глаз демона",
        "Кровь дракона", "Панацея", "Пасхальный воин", "Замедленные карманные часы", "Светоч эпохи", "Корабль в бутылке",
        "Молот строителя", "Фолиант исследований", "Тяжелый рыцарь", "Объятия Нефритового кролика", "Хэллоуинский котёнок", "Пара индеек"};
    static final String[] SSR = {"Эполет воина", "Эполет рейнджера", "Эполет колдуна", "Зуб зверя", "Синий Щелкунчик", "Красный Щелкунчик",
        "Желтый Щелкунчик", "Зеленый Щелкунчик", "Рыбный амулет", "Безумная шляпа", "Жемчужина глубин", "Лунный пряник единства",
        "Тыквенный призрак", "Желудёвый домик"};
    static final String[] SR = {"Священная чаша", "Камень воина", "Камень рейнджера", "Камень колдуна"};
    /** Бонусы реликвий (DefineBenefit по типам DecorateUpgrade) — подписи «Деталей бонусов». */
    static final String[] BONUS = {"Атака героя", "Защита героя", "Здоровье героя", "Лидерство", "Урон крита↑", "Урон по монстрам↑",
        "Наносимый героем урон↑", "Получаемый героем урон↓", "Скорость строительства↑", "Бесплатное ускорение строительства↑",
        "Время беспл. ускорения исследований↑", "Очередь отправки на Тайные операции", "Прирост наград за задания секретных операций"};

    static String[] names(String tab) {
        if ("ur".equals(tab)) return UR;
        if ("ssr".equals(tab)) return SSR;
        if ("sr".equals(tab)) return SR;
        return null;
    }

    // ---------- какая вкладка на экране ----------

    /**
     * Вкладка Зала реликвий по пикселям, а не по тому, куда помощник нажимал: «overview», «ur», «ssr», «sr» или null.
     * Выбранная верхняя вкладка светлая (196,206,215), невыбранная тёмная (65,82,100) — ряд стрелка + 110; выбранный
     * сегмент UR/SSR/SR синий (115,160,202), прочие серые (151,167,183) — ряд стрелка + 205 (видео 08.12 и 16.12).
     */
    static String screen(int[] px, int w, int h, float[] arrow) {
        if (arrow == null) return null;
        float k = w / 720f;
        int yt = Math.round(arrow[1] + 110 * k), yq = Math.round(arrow[1] + 205 * k);
        if (yq + 6 >= h) return null;
        int[] ov = med(px, w, Math.round(60 * k), Math.round(220 * k), yt), ga = med(px, w, Math.round(500 * k), Math.round(660 * k), yt);
        boolean ovSel = lightTab(ov), gaSel = lightTab(ga);
        if (ovSel == gaSel || (ovSel ? !darkTab(ga) : !darkTab(ov))) return null;
        if (ovSel) return "overview";
        String[] q = {"ur", "ssr", "sr"};
        float[][] xs = {{60, 220}, {280, 440}, {500, 660}};
        int sel = -1;
        for (int i = 0; i < 3; i++) {
            int[] c = med(px, w, Math.round(xs[i][0] * k), Math.round(xs[i][1] * k), yq);
            int d = c[2] - c[0];
            if (d >= 60 && c[2] >= 170) { if (sel >= 0) return null; sel = i; }
            else if (d > 45) return null;
        }
        return sel < 0 ? null : q[sel];
    }

    static boolean lightTab(int[] c) { return c[0] >= 175 && c[1] >= 185 && c[2] >= 195; }
    static boolean darkTab(int[] c) { return c[0] <= 110 && c[1] <= 125 && c[2] <= 145; }

    /** Медиана каналов {r, g, b} по ряду y (три ряда: y−3, y, y+3). */
    static int[] med(int[] px, int w, int x0, int x1, int y) {
        int n = 0; int[][] ch = new int[3][(x1 - x0 + 2) / 2 * 3 + 3];
        for (int yy = y - 3; yy <= y + 3; yy += 3)
            for (int x = x0; x < x1; x += 2) {
                int c = px[yy * w + x];
                ch[0][n] = (c >> 16) & 255; ch[1][n] = (c >> 8) & 255; ch[2][n] = c & 255; n++;
            }
        int[] out = new int[3];
        for (int i = 0; i < 3; i++) { int[] a = java.util.Arrays.copyOf(ch[i], n); java.util.Arrays.sort(a); out[i] = a[n / 2]; }
        return out;
    }

    // ---------- «Обзор» ----------

    static final float POWER_DY0 = 292, POWER_DY1 = 342, POWER_X0 = 40, POWER_X1 = 320;   // от стрелки «←»
    static final float COUNT_DY = 605;                                                    // дроби UR/SSR/SR
    static final float[][] COUNT_X = {{236, 316}, {426, 496}, {596, 656}};
    static final float LABEL_X0 = 80, LABEL_X1 = 545, VALUE_X0 = 548, VALUE_X1 = 692, MARGIN_X = 20; // 16.12 у строк значок «!» на x 43–72 — поле панели левее

    static final class Overview {
        long power = -1;
        final int[][] counts = new int[3][];
        final Map<String, String> bonus = new TreeMap<>();
        int unreadRows;
        final List<String> debug = new ArrayList<>();
    }

    /** Числа «Обзора» на кадре; null — не «Обзор» (нет стрелки). Сомнительное не возвращается. */
    static Overview overview(Bitmap bm, int[] px, float[] arrow, RuTextOcrCnn ocr) {
        if (arrow == null || ocr == null) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        Overview o = new Overview();
        // мощь: модель (обычная и «только цифры») и шаблоны тёмных цифр сошлись
        int X0 = Math.round(POWER_X0 * k), X1 = Math.round(POWER_X1 * k), Y0 = Math.round(arrow[1] + POWER_DY0 * k), Y1 = Math.round(arrow[1] + POWER_DY1 * k);
        if (Y1 < h && plate(px, w, X0, X1, Y0, Y1)) {
            RuTextOcrCnn.OcrLine full = ocr.readBoxInverted(bm, X0 / (float) w, Y0 / (float) h, X1 / (float) w, Y1 / (float) h);
            RuTextOcrCnn.OcrLine dg = ocr.readDigitsInverted(bm, X0 / (float) w, Y0 / (float) h, X1 / (float) w, Y1 / (float) h);
            String t = BoostReader.templateDigits(bm, X0, X1, Y0, Y1), d = RouteReader.digits(dg.rawText);
            if (full.confidence >= 0.85f && dg.confidence >= 0.85f && full.rawText.trim().matches("\\d{1,3}(,\\d{3})+")
                    && d.equals(RouteReader.digits(full.rawText)) && d.equals(t) && d.matches("\\d{4,10}")) o.power = Long.parseLong(d);
            // дроби прогресса коллекции (белые цифры на тёмной ленте)
            float cy = arrow[1] + COUNT_DY * k;
            if (cy + 16 * k < h) for (int i = 0; i < 3; i++) {
                int[] f = RouteReader.fraction(bm, COUNT_X[i][0] * k / w, (cy - 15 * k) / h, COUNT_X[i][1] * k / w, (cy + 15 * k) / h);
                if (f != null) o.counts[i] = f;
            }
        }
        // строки бонусов: тёмный текст на серой панели, слева поле панели (не плашка заголовка «Атака/Защита»)
        int top = Math.round(arrow[1] + 160 * k), bot = Math.round(h - 60 * k);
        int lx0 = Math.round(LABEL_X0 * k), lx1 = Math.round(LABEL_X1 * k), vx0 = Math.round(VALUE_X0 * k), vx1 = Math.round(VALUE_X1 * k);
        List<int[]> lines = darkLines(px, w, lx0, lx1, top, bot, k);
        for (int li = 0; li < lines.size(); li++) {
            int[] ln = lines.get(li);
            int cy = (ln[0] + ln[1]) / 2;
            if (!panel(px, w, Math.round(MARGIN_X * k), cy)) continue;
            // двухстрочная подпись («Прирост наград за задания / секретных операций»): вторая строка рядом, без числа
            int[] val = valueBox(px, w, vx0, vx1, ln[0] - Math.round(6 * k), ln[1] + Math.round(6 * k), k);
            int[] ln2 = null;
            if (li + 1 < lines.size() && lines.get(li + 1)[0] - ln[1] <= 8 * k) {
                ln2 = lines.get(li + 1);
                if (val == null) val = valueBox(px, w, vx0, vx1, ln[0] - Math.round(6 * k), ln2[1] + Math.round(6 * k), k);
                li++;
            }
            if (val == null) continue; // заголовок раздела «Детали бонусов реликвий» — без числа
            List<int[]> labLines = new ArrayList<>();
            labLines.add(ln); if (ln2 != null) labLines.add(ln2);
            StringBuilder dbg = new StringBuilder();
            int b = LabReader.readNameDark(bm, px, ocr, labLines, lx0, lx1, k, BONUS, dbg);
            String v = value(bm, ocr, vx0, vx1, val, k, dbg);
            o.debug.add(dbg.toString());
            if (b < 0 || v == null) { o.unreadRows++; continue; }
            o.bonus.put(BONUS[b], v);
        }
        return o;
    }

    /** Под числом мощи — светлая голубая плашка (не скролленный «Обзор»). */
    static boolean plate(int[] px, int w, int x0, int x1, int y0, int y1) {
        int n = 0, ok = 0;
        for (int y = y0; y < y1; y += 4) for (int x = x0; x < x1; x += 4) {
            int c = px[y * w + x], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; n++;
            if (b >= 180 && b >= r + 10) ok++;
        }
        return n > 0 && ok * 2 >= n;
    }

    static boolean panel(int[] px, int w, int x, int y) {
        int c = px[y * w + x], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r >= 180 && g >= 192 && b >= 200 && b - r <= 32 && b >= r;
    }

    static boolean darkInk(int c) { return lum(c) < 150; }
    static int lum(int c) { return (299 * ((c >> 16) & 255) + 587 * ((c >> 8) & 255) + 114 * (c & 255)) / 1000; }
    /** Подпись тёмной карточки (реликвии нет): тёмный текст на серо-коричневой плашке (~120). */
    static final int DIM_INK = 85;

    /** Строки тёмного текста {y0, y1, x0, x1}: ряды с ≥ 3 тёмных пикселей, разрыв ≥ 3 ряда — новая строка. */
    static List<int[]> darkLines(int[] px, int w, int x0, int x1, int ya, int yb, float k) { return darkLines(px, w, x0, x1, ya, yb, k, 150); }
    static List<int[]> darkLines(int[] px, int w, int x0, int x1, int ya, int yb, float k, int thr) {
        List<int[]> raw = new ArrayList<>();
        int s = -1, last = -1;
        int[] cnt = new int[Math.max(0, yb - Math.max(0, ya))];
        for (int y = Math.max(0, ya); y < yb; y++) {
            int n = 0;
            for (int x = x0; x < x1; x++) if (lum(px[y * w + x]) < thr) n++;
            cnt[y - Math.max(0, ya)] = n;
            if (n >= 3) { if (s < 0) s = y; last = y; }
            else if (s >= 0 && y - last >= 3) { raw.add(new int[]{s, last + 1}); s = -1; }
        }
        if (s >= 0) raw.add(new int[]{s, last + 1});
        List<int[]> out = new ArrayList<>();
        for (int[] r : raw) {
            // две строки подписи вплотную («Прирост наград за задания / секретных операций»): режем по самому бедному ряду
            if (r[1] - r[0] > 27 * k) {
                int lo = r[0] + Math.round(10 * k), hi = r[1] - Math.round(10 * k), cut = -1;
                for (int y = lo; y < hi; y++) if (cut < 0 || cnt[y - Math.max(0, ya)] < cnt[cut - Math.max(0, ya)]) cut = y;
                if (cut > 0) { addLine(out, px, w, x0, x1, r[0], cut, k, thr); addLine(out, px, w, x0, x1, cut + 1, r[1], k, thr); continue; }
            }
            addLine(out, px, w, x0, x1, r[0], r[1], k, thr);
        }
        return out;
    }

    static void addLine(List<int[]> out, int[] px, int w, int x0, int x1, int y0, int y1, float k, int thr) {
        if (y1 - y0 < 7 * k || y1 - y0 > 40 * k) return;
        int l = Integer.MAX_VALUE, r = -1;
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) if (lum(px[y * w + x]) < thr) { l = Math.min(l, x); r = Math.max(r, x); }
        if (r - l >= 8 * k) out.add(new int[]{y0, y1, l, r + 1});
    }

    /** Рамка числа справа {y0, y1, x0, x1} по тёмным пикселям; null — числа нет. */
    static int[] valueBox(int[] px, int w, int x0, int x1, int ya, int yb, float k) {
        int t = -1, b = -1, l = Integer.MAX_VALUE, r = -1;
        for (int y = Math.max(0, ya); y < yb; y++) {
            int n = 0;
            for (int x = x0; x < x1; x++) if (darkInk(px[y * w + x])) { n++; l = Math.min(l, x); r = Math.max(r, x); }
            if (n >= 2) { if (t < 0) t = y; b = y + 1; }
        }
        if (t < 0 || b - t < 8 * k || r - l < 6 * k) return null;
        return new int[]{t, b, l, r + 1};
    }

    /**
     * Число строки: рамка 28 (ед. 720) по высоте вокруг середины текста числа — так модель читает «+1.55%» верно, а в
     * рамке выше на 8 px все три режима дружно теряют вторую «5» (видео 08.12). Поэтому: обычный режим, «только цифры»
     * и режим статов в этой рамке и в сдвинутой на ±2 — все уверенные чтения должны дать одни и те же цифры.
     */
    static String value(Bitmap bm, RuTextOcrCnn ocr, int x0, int x1, int[] vb, float k, StringBuilder dbg) {
        int w = bm.getWidth(), h = bm.getHeight();
        float cy = (vb[0] + vb[1]) / 2f;
        float a = Math.max(x0, vb[2] - 10 * k) / w, b = Math.min(x1, vb[3] + 8 * k) / w;
        Map<String, Integer> votes = new TreeMap<>();
        for (int dy : new int[]{0, -1, 1}) {
            float y0 = Math.max(0, cy + (dy - 14) * k) / h, y1 = Math.min(h, cy + (dy + 14) * k) / h;
            RuTextOcrCnn.OcrLine st = ocr.readStatValueInverted(bm, a, y0, b, y1), inv = ocr.readBoxInverted(bm, a, y0, b, y1), dg = ocr.readDigitsInverted(bm, a, y0, b, y1);
            String s = st.rawText.replace(" ", "").replace(",", ""), i = inv.rawText.replace(" ", "").replace(",", "").replace("+", "");
            if (dbg != null) dbg.append(" [").append(s).append('/').append(i).append('/').append(dg.rawText).append(']');
            String ds = s.replaceAll("[^0-9]", "");
            boolean agree = st.confidence >= 0.85f && inv.confidence >= 0.85f && dg.confidence >= 0.85f && s.matches("\\d{1,9}(\\.\\d{1,2})?%?")
                && ds.equals(i.replaceAll("[^0-9]", "")) && ds.equals(dg.rawText.trim()) && s.endsWith("%") == i.endsWith("%");
            if (agree) votes.merge(s, 1, Integer::sum);
        }
        // большинство из трёх рамок («+» слева рамки иногда читается как «4», обрезанная — теряет цифру)
        for (Map.Entry<String, Integer> e : votes.entrySet()) if (e.getValue() >= 2) return e.getKey();
        return null;
    }

    // ---------- «Галерея» ----------

    static final float[] CARD_X0 = {35, 258, 480};
    static final float CARD_W = 205, CARD_MIN_H = 262, CARD_MAX_H = 292;
    static final float TOP_BELOW_ARROW = 245;     // ниже полосы UR/SSR/SR
    static final float LV_UP0 = 44, LV_UP1 = 9;   // «Lv.N» — ряды 15…37 над низом карточки (кромка ниже не берётся)
    static final float NAME_DY0 = 2, NAME_DY1 = 56;

    static final class Card {
        int idx = -1;        // номер в списке качества
        int level = -1;      // 0 — реликвии нет (тёмная карточка)
        float cx, cy;
        int top, bottom, col;
        String nameRead = "", lvRead = "";
        StringBuilder raw;          // сырое чтение подписи (для контекста порядка)
        boolean byContext;
        int ctxLo = -9, ctxHi = -9; // номера соседей по каталогу (контекст); −9 — порядок не проверен
        boolean ok() { return idx >= 0 && level >= 0; }
    }
    static final class Gallery {
        final List<Card> cards = new ArrayList<>();
        final List<Card> unread = new ArrayList<>();
    }

    /** Целиком видимые карточки вкладки tab (ur/ssr/sr); null — не галерея. */
    static Gallery gallery(Bitmap bm, int[] px, float[] arrow, RuTextOcrCnn ocr, String tab) {
        String[] dict = names(tab);
        if (arrow == null || dict == null) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        int top = Math.round(arrow[1] + TOP_BELOW_ARROW * k), bot = Math.round(h - 40 * k);
        Gallery g = new Gallery();
        for (int c = 0; c < 3; c++) {
            int x0 = Math.round((CARD_X0[c] + 20) * k), x1 = Math.round((CARD_X0[c] + CARD_W - 20) * k);
            int s = -1; boolean prevGap = false;
            for (int y = top; y <= bot; y++) {
                boolean gap = y == bot || gapRow(px, w, x0, x1, y);
                if (!gap && s < 0) { if (prevGap) s = y; }
                if (gap && s >= 0) {
                    int t0 = s, t1 = y; s = -1;
                    if (t1 - t0 >= CARD_MIN_H * k && t1 - t0 <= CARD_MAX_H * k && y < bot) {
                        Card cd = card(bm, px, w, k, c, t0, t1, ocr, dict);
                        g.cards.add(cd);
                    }
                }
                prevGap = gap;
            }
        }
        if (g.cards.isEmpty()) return null;
        context(g.cards, dict);
        g.unread.clear();
        // тёмную карточку открывать незачем: уровень 0, а число имеющихся сверяется с дробью «Обзора»
        for (Card cd : g.cards) if (!cd.ok() && cd.level != 0) g.unread.add(cd);
        return g;
    }

    /** Серо-голубое поле галереи между карточками (196,206,215). */
    static boolean gapRow(int[] px, int w, int x0, int x1, int y) {
        int n = 0, ok = 0;
        for (int x = x0; x < x1; x += 3) {
            int c = px[y * w + x], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; n++;
            if (Math.abs(r - 195) <= 12 && Math.abs(g - 205) <= 10 && Math.abs(b - 215) <= 10) ok++;
        }
        return ok * 10 >= n * 7;
    }

    static Card card(Bitmap bm, int[] px, int w, float k, int c, int t0, int t1, RuTextOcrCnn ocr, String[] dict) {
        Card cd = new Card();
        float X0 = CARD_X0[c] * k, X1 = (CARD_X0[c] + CARD_W) * k;
        cd.cx = (X0 + X1) / 2; cd.cy = (t0 + t1) / 2f; cd.top = t0; cd.bottom = t1; cd.col = c;
        // тёмная карточка — реликвии нет («Lv» не рисуется)
        int n = 0, dark = 0;
        for (int y = Math.round(t0 + 80 * k); y < Math.round(t1 - 60 * k); y += 4)
            for (int x = Math.round(X0 + 15 * k); x < Math.round(X1 - 15 * k); x += 4) {
                int cc = px[y * w + x], r = (cc >> 16) & 255, gg = (cc >> 8) & 255, b = cc & 255; n++;
                if (Math.max(r, Math.max(gg, b)) < 190) dark++;
            }
        boolean dim = n > 0 && dark * 10 >= n * 8;
        if (ocr != null) {
            List<int[]> lines = darkLines(px, w, Math.round(X0 + 6 * k), Math.round(X1 - 6 * k), Math.round(t0 + NAME_DY0 * k), Math.round(t0 + NAME_DY1 * k), k, dim ? DIM_INK : 150);
            StringBuilder dbg = new StringBuilder();
            cd.raw = dbg;
            cd.idx = LabReader.readNameDark(bm, px, ocr, lines, X0, X1, k, dict, dbg);
            cd.nameRead = dbg.toString();
        }
        if (dim) { cd.level = 0; return cd; }
        int[] db = lvDigits(px, w, lvBox(c, t1, k), k);
        String s = db == null ? null : OutlineDigits.readLv(bm, db);
        cd.lvRead = s == null ? (db == null ? "noLv" : "") : s;
        if (s != null && s.matches("\\d{1,2}")) {
            int v = Integer.parseInt(s);
            if (v >= 1 && v <= 10) cd.level = v;
        }
        return cd;
    }

    /**
     * Порядок галереи — сначала имеющиеся реликвии, потом тёмные, в каждой группе по каталогу (видео 08.12: UR, SSR,
     * SR). Карточку, имя которой не выбралось, сверяем только с подписями между соседями своей группы по порядку
     * (ослабленный порог {@link TextMatch#MAX_RATIO_CONTEXT}). Порядок нарушен — контекст не используется.
     */
    static void context(List<Card> cards, String[] dict) {
        List<Card> sorted = new ArrayList<>(cards);
        java.util.Collections.sort(sorted, (a, b) -> a.top != b.top && Math.abs(a.top - b.top) > 40 ? Integer.compare(a.top, b.top) : Integer.compare(a.col, b.col));
        for (int grp = 0; grp < 2; grp++) {
            List<Card> g = new ArrayList<>();
            for (Card c : sorted) if ((c.level == 0) == (grp == 1) && (grp == 1 || c.level != 0)) g.add(c);
            int prev = -1;
            boolean ok = true;
            for (Card c : g) if (c.idx >= 0) { if (c.idx <= prev) ok = false; prev = c.idx; }
            if (!ok) continue;
            for (boolean changed = true; changed; ) {
            changed = false;
            for (int i = 0; i < g.size(); i++) {
                Card c = g.get(i);
                if (c.idx >= 0) continue;
                int lo = -1, hi = dict.length;
                for (int j = i - 1; j >= 0; j--) if (g.get(j).idx >= 0) { lo = g.get(j).idx; break; }
                for (int j = i + 1; j < g.size(); j++) if (g.get(j).idx >= 0) { hi = g.get(j).idx; break; }
                c.ctxLo = lo; c.ctxHi = hi;
                if (hi - lo - 1 <= 0 || c.raw == null) continue;
                String[] sub = java.util.Arrays.copyOfRange(dict, lo + 1, hi);
                int m = TextMatch.best(c.raw.toString(), sub, TextMatch.MAX_RATIO_CONTEXT);
                if (m >= 0) { c.idx = lo + 1 + m; c.byContext = true; changed = true; }
            }
            }
        }
    }

    /**
     * Окно реликвии (нажатие на карточку; BlueStacks 16.12, «Панацея»): крупное белое имя на уровне крестика ✕,
     * ниже на ≈ 80 строка «Уровень: 4 → 5» (на максимуме — без стрелки). Кандидаты — номера каталога строго между lo
     * и hi ({@link Card#ctxLo}); lo = −9 — все. {номер в dict или −1, уровень или −1}.
     */
    static int[] window(Bitmap bm, int[] px, float[] cross, RuTextOcrCnn ocr, String[] dict, int lo, int hi, StringBuilder dbg) {
        int[] out = {-1, -1};
        if (cross == null || ocr == null) return out;
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        int x0 = Math.round(250 * k), x1 = Math.round(cross[0] - 40 * k);
        List<int[]> nl = LabReader.textLines(px, w, x0, x1, Math.max(0, Math.round(cross[1] - 36 * k)), Math.min(h, Math.round(cross[1] + 40 * k)), k);
        List<int[]> ll = LabReader.textLines(px, w, x0, x1, Math.min(h, Math.round(cross[1] + 50 * k)), Math.min(h, Math.round(cross[1] + 115 * k)), k);
        if (nl.size() == 1) {
            String raw = LabReader.readBig(bm, px, ocr, nl.get(0), k);
            if (dbg != null) dbg.append(raw);
            java.util.List<Integer> cand = new java.util.ArrayList<>();
            for (int i = 0; i < dict.length; i++) if (lo == -9 || (i > lo && i < hi)) cand.add(i);
            out[0] = TextMatch.bestOf(raw, dict, cand);
        }
        if (ll.size() == 1) {
            List<int[]> ch = LabReader.chunks(px, w, ll.get(0), k, false);
            int[] ln = ll.get(0);
            float ya = Math.max(0, ln[0] - 8 * k) / h, yb = Math.min(h, ln[1] + 8 * k) / h;
            boolean word = false; // слева от «Уровень:» — значок «!»; число — первый кусок после слова
            for (int[] d : ch) {
                String v = ocr.readBox(bm, Math.max(0, d[0] - 8 * k) / w, ya, Math.min(w, d[1] + 8 * k) / w, yb).rawText.trim();
                if (dbg != null) dbg.append(" | '").append(v).append('\'');
                if (!word) { word = v.replaceAll("[^а-яё]", "").length() >= 4; continue; }
                // «4 → 5» склеивается в один кусок («4н5»): уровень — число в начале, не больше 10 (максимум UR)
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d{1,2})(?:\\D.*)?$").matcher(v);
                if (m.matches() && Integer.parseInt(m.group(1)) >= 1 && Integer.parseInt(m.group(1)) <= 10) out[1] = Integer.parseInt(m.group(1));
                break;
            }
        }
        return out;
    }

    // ---------- окно реликвии: фрагменты уровня и бонусы ----------

    /** От крестика ✕ окна: дробь фрагментов «16/54» (x 40…200, dy +309), строки бонусов (dy +395…+660, через 64; до 4 строк). */
    static final float FRAG_DY = 309, FRAG_X0 = 40, FRAG_X1 = 200, CARD_ROWS_DY0 = 395, CARD_ROWS_DY1 = 660;
    static final float CARD_LABEL_X0 = 48, CARD_LABEL_X1 = 470, CARD_VALUE_X0 = 470, CARD_VALUE_X1 = 692;

    /**
     * Фрагменты внутри уровня «N/M» над полосой звёзд (игрок 17.12: «реликвия с какого-то уровня начинает
     * исследоваться частями и потихоньку прибавляет бонус»). Тёмные цифры на светлой панели. Модель не знает «/» и
     * читает её как «7» (02.12: «457162» = 45/162, «8754» = 8/54), поэтому разбор такой: знаков в строке (столбцы с
     * тёмным) ровно N + 1 + M; цифры режима «только цифры» и полной модели совпали; хвост — M из таблицы игры (tc);
     * перед ним один знак косой черты; N — остальное. В двух рамках из трёх одно и то же. {N, M}; null — сомнительно
     * или полосы нет (уровень без звёзд).
     */
    static int[] fragments(Bitmap bm, int[] px, float[] cross, RuTextOcrCnn ocr, int tc, StringBuilder dbg) {
        if (cross == null || ocr == null || tc <= 0) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        int x0 = Math.round(FRAG_X0 * k), x1 = Math.round(FRAG_X1 * k);
        int cy = Math.round(cross[1] + FRAG_DY * k);
        if (cy + 30 * k >= h) return null;
        List<int[]> ls = darkLines(px, w, x0, x1, Math.round(cy - 24 * k), Math.round(cy + 24 * k), k, 110);
        if (ls.size() != 1) { if (dbg != null) dbg.append(" frag lines ").append(ls.size()); return null; }
        int[] ln = ls.get(0);
        int glyphs = 0; boolean on = false;
        for (int x = ln[2]; x <= ln[3]; x++) {
            boolean ink = false;
            if (x < ln[3]) for (int y = ln[0]; y < ln[1] && !ink; y++) ink = lum(px[y * w + x]) < 110;
            if (ink && !on) glyphs++;
            on = ink;
        }
        String m = String.valueOf(tc);
        if (dbg != null) dbg.append(" glyphs ").append(glyphs);
        Map<Integer, Integer> votes = new TreeMap<>();
        float c = (ln[0] + ln[1]) / 2f;
        for (int dy : new int[]{0, -2, 2}) {
            float a = Math.max(0, ln[2] - 8 * k) / w, b = Math.min(w, ln[3] + 8 * k) / w, y0 = Math.max(0, c + (dy - 15) * k) / h, y1 = Math.min(h, c + (dy + 15) * k) / h;
            RuTextOcrCnn.OcrLine full = ocr.readBoxInverted(bm, a, y0, b, y1), dg = ocr.readDigitsInverted(bm, a, y0, b, y1);
            String f = full.rawText.replaceAll("[^0-9]", ""), d = dg.rawText.trim();
            if (dbg != null) dbg.append(String.format(java.util.Locale.ROOT, " [%s %.2f / %s %.2f]", full.rawText, full.confidence, d, dg.confidence));
            if (full.confidence < 0.85f || dg.confidence < 0.85f || !f.equals(d) || !d.endsWith(m) || d.length() < m.length() + 2) continue;
            char sl = d.charAt(d.length() - m.length() - 1);
            String n = d.substring(0, d.length() - m.length() - 1);
            if ((sl != '7' && sl != '1') || n.length() > 3 || glyphs != n.length() + 1 + m.length()) continue;
            int v = Integer.parseInt(n);
            if (v <= tc) votes.merge(v, 1, Integer::sum);
        }
        for (Map.Entry<Integer, Integer> e : votes.entrySet()) if (e.getValue() >= 2) return new int[]{e.getKey(), tc};
        return null;
    }

    /** Строки бонусов окна реликвии: подпись (BONUS) → значение как на экране («2266», «1.57%»). Сомнительные — мимо. */
    static Map<String, String> cardBonus(Bitmap bm, int[] px, float[] cross, RuTextOcrCnn ocr, StringBuilder dbg) {
        Map<String, String> out = new TreeMap<>();
        if (cross == null || ocr == null) return out;
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        int lx0 = Math.round(CARD_LABEL_X0 * k), lx1 = Math.round(CARD_LABEL_X1 * k), vx0 = Math.round(CARD_VALUE_X0 * k), vx1 = Math.round(CARD_VALUE_X1 * k);
        int top = Math.round(cross[1] + CARD_ROWS_DY0 * k), bot = Math.min(h, Math.round(cross[1] + CARD_ROWS_DY1 * k));
        for (int[] ln : darkLines(px, w, lx0, lx1, top, bot, k)) {
            int[] val = valueBox(px, w, vx0, vx1, ln[0] - Math.round(6 * k), ln[1] + Math.round(6 * k), k);
            if (val == null) continue;
            List<int[]> one = new ArrayList<>(); one.add(ln);
            StringBuilder d = new StringBuilder();
            int b = LabReader.readNameDark(bm, px, ocr, one, lx0, lx1, k, BONUS, d);
            String v = value(bm, ocr, vx0, vx1, val, k, d);
            if (dbg != null) dbg.append(" {").append(d).append('}');
            if (b >= 0 && v != null) out.put(BONUS[b], v);
        }
        return out;
    }

    static boolean white(int c) { return ((c >> 16) & 255) > 200 && ((c >> 8) & 255) > 200 && (c & 255) > 200; }

    static int[] lvBox(int c, int bottom, float k) {
        float cx = (CARD_X0[c] + CARD_W / 2) * k;
        return new int[]{Math.round(cx - 58 * k), Math.round(cx + 58 * k), Math.round(bottom - LV_UP0 * k), Math.round(bottom - LV_UP1 * k)};
    }

    /**
     * Рамка цифр после «Lv.». Сначала полоса текста — самый длинный блок рядов с ≥ 4 белыми пикселями (крапинки фона
     * карточки отсекаются), в ней столбцы с ≥ 2 белыми дают куски «L», «v», точку и цифры. Точка — первый узкий кусок
     * с белым ≤ 30% самого тяжёлого после двух тяжёлых (≥ 40%); цифры — куски правее неё с белым ≥ 30%. Нет — null.
     */
    static int[] lvDigits(int[] px, int w, int[] box, float k) {
        int x0 = Math.max(0, box[0]), x1 = Math.min(w, box[1]), y0 = Math.max(0, box[2]), y1 = box[3];
        if (y1 * w > px.length || x1 - x0 < 10) return null;
        int ty0 = -1, ty1 = -1, s = -1;
        for (int y = y0; y <= y1; y++) {
            int n = 0;
            if (y < y1) for (int x = x0; x < x1; x++) if (white(px[y * w + x])) n++;
            if (n >= 4) { if (s < 0) s = y; }
            else if (s >= 0) { if (y - s > ty1 - ty0) { ty0 = s; ty1 = y; } s = -1; }
        }
        if (ty0 < 0 || ty1 - ty0 < 12 * k) return null;
        List<int[]> runs = new ArrayList<>(); // {x0, x1, ink}
        s = -1; int ink = 0, maxInk = 0;
        for (int x = x0; x <= x1; x++) {
            int n = 0;
            if (x < x1) for (int y = ty0; y < ty1; y++) if (white(px[y * w + x])) n++;
            if (n >= 2) { if (s < 0) { s = x; ink = 0; } ink += n; }
            else if (s >= 0) { if (x - s >= 2 && ink >= 6) { runs.add(new int[]{s, x, ink}); maxInk = Math.max(maxInk, ink); } s = -1; }
        }
        // по количеству белого, а не по высоте: крапинки фона над точкой не делают её «высокой» (BlueStacks 16.12, SR)
        int hb = ty1 - ty0, dot = -1, heavy = 0;
        for (int i = 0; i < runs.size(); i++) {
            int[] r = runs.get(i);
            if (heavy >= 2 && r[2] <= maxInk * 0.3f && r[1] - r[0] <= hb * 0.5f) { dot = i; break; }
            if (r[2] >= maxInk * 0.4f) heavy++;
        }
        if (dot < 0) return null;
        int first = -1, last = -1;
        for (int i = dot + 1; i < runs.size(); i++) if (runs.get(i)[2] >= maxInk * 0.3f) { if (first < 0) first = i; last = i; }
        if (first < 0) return null;
        return new int[]{runs.get(first)[0] - Math.round(2 * k), runs.get(last)[1] + Math.round(3 * k), y0, y1};
    }

    // ---------- накопители ----------

    static final class OverviewAcc {
        long power = -1; final int[][] counts = new int[3][];
        final Map<String, String> bonus = new TreeMap<>();
        final java.util.Set<String> conflict = new java.util.TreeSet<>();
        int unread;
        void add(Overview o) {
            if (o == null) return;
            if (o.power > 0) power = o.power;
            for (int i = 0; i < 3; i++) if (o.counts[i] != null) counts[i] = o.counts[i];
            for (Map.Entry<String, String> e : o.bonus.entrySet()) {
                String v = bonus.get(e.getKey());
                if (v != null && !v.equals(e.getValue())) conflict.add(e.getKey());
                else bonus.put(e.getKey(), e.getValue());
            }
            unread += o.unreadRows;
        }
        JSONObject json() throws JSONException {
            JSONObject o = new JSONObject();
            if (power > 0) o.put("power", power);
            String[] q = {"ur", "ssr", "sr"};
            for (int i = 0; i < 3; i++) if (counts[i] != null) o.put(q[i], new JSONArray().put(counts[i][0]).put(counts[i][1]));
            JSONObject b = new JSONObject();
            for (Map.Entry<String, String> e : bonus.entrySet()) if (!conflict.contains(e.getKey())) b.put(e.getKey(), e.getValue());
            o.put("bonus", b);
            if (unread > 0) o.put("unread_rows", unread);
            return o;
        }
        int size() { return (power > 0 ? 1 : 0) + bonus.size(); }
    }

    static final class GalleryAcc {
        final String tab; final String[] dict;
        final Map<Integer, Integer> levels = new TreeMap<>();
        final java.util.Set<Integer> conflict = new java.util.TreeSet<>();
        int opened; // сколько карточек открыто, потому что общий снимок их не дал
        GalleryAcc(String tab) { this.tab = tab; dict = names(tab); }
        /** Карточку стоит открыть: её реликвия (или хоть одна из возможных по порядку) ещё не прочитана. */
        boolean wanted(Card c) {
            if (c.idx >= 0) return !levels.containsKey(c.idx);
            if (c.ctxLo == -9) return true;
            for (int i = c.ctxLo + 1; i < c.ctxHi; i++) if (i >= 0 && i < dict.length && !levels.containsKey(i)) return true;
            return false;
        }
        static String openKey(Card c) { return c.idx >= 0 ? "i" + c.idx : c.ctxLo == -9 ? "any" : "r" + c.ctxLo + ":" + c.ctxHi; }
        /** Уровень из окна реликвии (карточка без подписи или без «Lv»). */
        void put(int idx, int level) {
            Integer v = levels.get(idx);
            if (v != null && v != level) conflict.add(idx); else levels.put(idx, level);
        }
        void add(Gallery g) {
            if (g == null) return;
            for (Card c : g.cards) {
                // Отчёт 1.0.71: подпись тёмной карточки читается плохо («паа» → «Панацея» по соседям) — тёмные не
                // записываются вовсе; их 0 выводит inferZeros, когда все полученные найдены (дробь «Обзора»).
                if (!c.ok() || c.level == 0) continue;
                Integer v = levels.get(c.idx);
                if (v != null && v != c.level) conflict.add(c.idx);
                else levels.put(c.idx, c.level);
            }
        }
        int inferred;
        /**
         * Дробь «Обзора» {получено, всего}: если всего = каталог и полученных (уровень ≥ 1) найдено ровно столько,
         * остальные реликвии каталога не получены — уровень 0 («inferred»). Иначе ничего не выводится.
         */
        void inferZeros(int[] count) {
            inferred = 0;
            if (count == null || count[1] != dict.length) return;
            int lit = 0;
            for (Map.Entry<Integer, Integer> e : levels.entrySet()) if (!conflict.contains(e.getKey()) && e.getValue() > 0) lit++;
            if (lit != count[0] || !conflict.isEmpty()) return;
            for (int i = 0; i < dict.length; i++) if (!levels.containsKey(i)) { levels.put(i, 0); inferred++; }
        }
        JSONObject json() throws JSONException {
            JSONObject o = new JSONObject(), lv = new JSONObject();
            int owned = 0;
            for (Map.Entry<Integer, Integer> e : levels.entrySet()) {
                if (conflict.contains(e.getKey())) continue;
                lv.put(dict[e.getKey()], e.getValue());
                if (e.getValue() > 0) owned++;
            }
            o.put("levels", lv);
            o.put("read", lv.length());
            o.put("of", dict.length);
            o.put("owned", owned);
            if (opened > 0) o.put("opened", opened);
            if (inferred > 0) o.put("inferred", inferred);
            if (!conflict.isEmpty()) o.put("conflicts", conflict.size());
            return o;
        }
    }
}
