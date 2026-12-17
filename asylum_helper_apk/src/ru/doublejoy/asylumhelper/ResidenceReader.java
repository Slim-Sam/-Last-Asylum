package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * «Список выживших» Резиденции (игрок 16.12: «ты должен хранить и понимать каждое число в базе — почему и сколько
 * добывается ресов, про стройку, как быстро войска обучаются»; «в “Отправить” можно понять уровень всех построек»).
 * <ul>
 * <li>«Обзор» → «Характеристики выжившего»: заголовки зданий (полоса) и строки «подпись — значение» под ними. У зданий
 *     с несколькими копиями (4 лазарета, 5 лесопилок) строки идут подряд по копиям: «Вместимость лазарета↑ 8»,
 *     «Скорость лечения↑ +44%», снова «Вместимость…» — следующая копия.</li>
 * <li>«Отправить»: группы по типу здания (полоса с именем и «Выживших отправлено: x/y»), под ней плитка на каждую копию
 *     с «Lv.N». Имена выживших не читаются — для расчётов не нужны (игрок разрешил).</li>
 * </ul>
 * Подписи русские и длинные, а модель {@link RuTextOcrCnn} читает полосу не шире ~5 высот: текст режется на куски по
 * пробелам, куски читаются по отдельности, склейка сверяется со словарём (имена бонусов DefineBenefit и зданий клиента
 * v1.0.124) — принимается только уверенно лучшее. Значение принимается, если две расшифровки модели (общая и только
 * цифры) дали одни и те же цифры и формат известен (проценты, целое, время «1д 2ч», «25м 45с», «2 ч 23 мин»).
 * Список прокручивается: кадры склеиваются по сдвигу (одинаковые строки на одинаковом расстоянии); если общих строк
 * нет — между кадрами помечается разрыв, ничего не досочиняется.
 * Координаты — от стрелки «←» окна, единицы ширины 720 (окно масштабируется по ширине). Проверено на снимках 1.0.70
 * (BlueStacks 720×1280) и видео 14.12 (телефон 720×1552): HelperScriptTest.
 */
final class ResidenceReader {
    private ResidenceReader() {}

    static final int U_PCT = 0, U_INT = 1, U_TIME = 2;

    /** Бонусы выживших (DefineBenefit 200xx, RU v1.0.124) и формат значения на экране. */
    static final Object[][] LABELS = {
        {"Продукция зерна↑", U_PCT}, {"Продукция древесины↑", U_PCT}, {"Продукция травы↑", U_PCT},
        {"Скорость строительства↑", U_PCT}, {"Бесплатное ускорение строительства↑", U_TIME},
        {"Затраты ресурсов на строительство↓", U_PCT}, {"Скорость исследований↑", U_PCT},
        {"Затраты ресурсов на исследования↓", U_PCT}, {"Время беспл. ускорения исследований↑", U_TIME},
        {"Счетчик попыток помощи↑", U_INT}, {"Длительность помощи↑", U_TIME},
        {"Скорость сбора зерна↑", U_PCT}, {"Скорость сбора древесины↑", U_PCT}, {"Скорость сбора травы↑", U_PCT},
        {"Вместимость обучения↑", U_PCT}, {"Вместимость обучения", U_INT}, {"Скорость обучения↑", U_PCT},
        {"Затраты на обучение↓", U_PCT}, {"Вместимость солдат в казармах↑", U_PCT}, {"Вместимость казарм", U_INT},
        {"Вместимость лазарета↑", U_INT}, {"Вместимость лазарета↑", U_PCT}, {"Скорость лечения↑", U_PCT},
        {"Затраты ресурсов на лечение↓", U_PCT},
        {"Лимит защиты зерна", U_INT}, {"Лимит защиты древесины", U_INT}, {"Лимит защиты травы", U_INT},
        {"Лимит защиты зерна↑", U_PCT}, {"Лимит защиты древесины↑", U_PCT}, {"Лимит защиты травы↑", U_PCT},
        {"Скорость создания снаряжения героя↑", U_PCT}, {"Затраты трав на создание снаряжения героя↓", U_PCT},
        {"Продукция добычи", U_PCT}, {"Время хранения добычи", U_INT},
        {"Бесплатный наём героев: перезарядка↓", U_TIME}, {"Таймер бесплатного найма Выживших↓", U_TIME},
        {"Базовая продукция Зерна", U_INT}, {"Базовая продукция Древесины", U_INT}, {"Базовая продукция Травы", U_INT},
        {"Базовая продукция Противоядия", U_INT}, {"Скорость ремонта Стен↑", U_PCT},
    };

    /** Здания (Building RU v1.0.124, ЗНАНИЯ/01) — заголовки групп. */
    static final String[] BUILDINGS = {
        "Святилище", "Стены", "Лазарет", "Соколиная башня", "Исследовательская лаборатория", "Мастерская снаряжения",
        "Зал альянса", "Ферма", "Лесопилка", "Цветник", "Полигон", "Мастерская противоядий", "Лагерь исследователя",
        "Казарма", "Таверна", "Арена", "Резиденция", "Зерновой склад", "Древесный склад", "Травяной склад",
        "Центр тайных операций", "Хижина строителя", "Отряд разведки", "Мастерская ворона", "Плавильный цех",
        "Ткацкая мастерская", "2-й верстак", "Сторожевая башня", "Солдатский приют", "Мастерская эпиграфов",
        "Гнездо ворона", "Зал реликвий", "Храм", "Зал чести"};

    /**
     * Что выжившие дают в каждом здании («Обзор» 1.0.70, 15.12, и видео 14.12): подпись и формат. Строки здания
     * сверяются сначала с этим списком (с тем же форматом), потом — со всем {@link #LABELS}.
     */
    static final Object[][] BUILDING_LABELS = {
        {"Лазарет", "Вместимость лазарета↑", U_INT, "Скорость лечения↑", U_PCT},
        {"Исследовательская лаборатория", "Скорость исследований↑", U_PCT},
        {"Мастерская снаряжения", "Скорость создания снаряжения героя↑", U_PCT},
        {"Зал альянса", "Длительность помощи↑", U_TIME, "Счетчик попыток помощи↑", U_INT},
        {"Ферма", "Продукция зерна↑", U_PCT}, {"Лесопилка", "Продукция древесины↑", U_PCT},
        {"Цветник", "Продукция травы↑", U_PCT},
        {"Полигон", "Вместимость обучения", U_INT, "Вместимость обучения↑", U_PCT},
        {"Лагерь исследователя", "Время хранения добычи", U_INT, "Продукция добычи", U_PCT},
        {"Казарма", "Вместимость казарм", U_INT, "Вместимость солдат в казармах↑", U_PCT},
        {"Таверна", "Таймер бесплатного найма Выживших↓", U_TIME, "Бесплатный наём героев: перезарядка↓", U_TIME},
        {"Зерновой склад", "Лимит защиты зерна↑", U_PCT, "Лимит защиты зерна", U_INT},
        {"Древесный склад", "Лимит защиты древесины↑", U_PCT, "Лимит защиты древесины", U_INT},
        {"Травяной склад", "Лимит защиты травы↑", U_PCT, "Лимит защиты травы", U_INT},
        {"Хижина строителя", "Бесплатное ускорение строительства↑", U_TIME},
    };
    static List<String> labelsFor(String building, int unit) {
        List<String> out = new ArrayList<>();
        if (building != null) for (Object[] b : BUILDING_LABELS) if (b[0].equals(building))
            for (int i = 1; i + 1 < b.length; i += 2) if ((int) b[i + 1] == unit) out.add((String) b[i]);
        return out;
    }

    static final float MIN_SIM = 0.6f, MIN_GAP = 0.08f;
    /** Порог для подписи, когда здание известно и подпись с таким форматом у него одна: чтение лишь подтверждает. */
    static final float MIN_SIM_KNOWN = 0.3f, MIN_SIM_HEADER = 0.5f;

    // ---------- пиксели ----------

    static int lum(int c) { return (((c >> 16) & 255) * 3 + ((c >> 8) & 255) * 6 + (c & 255)) / 10; }
    /** Тёмный текст на светлом окне. */
    static boolean darkInk(int c) { return lum(c) < 120; }
    /** Полоса заголовка (голубовато-серая, темнее фона окна). */
    static boolean bandPx(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r >= 140 && r < 186 && b - r >= 25 && g > r && b > g;
    }
    /** Ряд полосы заголовка: цвет полосы у краёв в большинстве точек (буквы «Л», «П» у левого края не рвут полосу). */
    static boolean band(int[] px, int w, int y, float k) {
        int n = 0;
        for (int x : BAND_X) if (bandPx(px[y * w + Math.min(w - 1, Math.round(x * k))])) n++;
        return n >= 4;
    }
    static final int[] BAND_X = {30, 34, 38, 668, 676, 684};

    /** Полосы строк с тёмными чернилами в x0..x1 (начало, конец по y). */
    static List<int[]> inkLines(int[] px, int w, int x0, int x1, int ya, int yb) {
        List<int[]> out = new ArrayList<>();
        int s = -1;
        for (int y = ya; y <= yb; y++) {
            int ink = 0;
            if (y < yb) for (int x = x0; x < x1; x++) if (darkInk(px[y * w + x])) ink++;
            if (ink >= 3) { if (s < 0) s = y; }
            else if (s >= 0) { out.add(new int[]{s, y - 1}); s = -1; }
        }
        return out;
    }

    /** Слова строки: столбцы с чернилами, разрыв больше gap — новое слово. [x0, x1] включительно. */
    static List<int[]> words(int[] px, int w, int x0, int x1, int y0, int y1, int gap, boolean dark) {
        List<int[]> out = new ArrayList<>();
        int s = -1, last = -1;
        for (int x = x0; x <= x1; x++) {
            boolean ink = false;
            if (x < x1) for (int y = y0; y <= y1 && !ink; y++) { int c = px[y * w + x]; ink = dark ? darkInk(c) : white(c); }
            if (ink) { if (s < 0) s = x; last = x; }
            else if (s >= 0 && x - last >= gap) { out.add(new int[]{s, last}); s = -1; } // gap пустых столбцов
        }
        if (s >= 0) out.add(new int[]{s, last});
        return out;
    }
    /**
     * Слово шире полосы модели («Исследовательская» крупным шрифтом) режется на куски по просветам между буквами,
     * ближайшим к равным долям, — иначе модель сжимает его до каши.
     */
    static List<int[]> splitLong(int[] px, int w, int[] q, int y0, int y1, float maxW) {
        List<int[]> out = new ArrayList<>();
        int n = (int) Math.ceil((q[1] - q[0] + 1) / Math.max(8f, maxW));
        if (n <= 1) { out.add(q); return out; }
        List<int[]> gl = words(px, w, q[0], q[1] + 1, y0, y1, 1, true);
        int start = q[0], gi = 0;
        for (int p = 1; p < n; p++) {
            int target = q[0] + (q[1] - q[0]) * p / n, best = -1;
            for (int i = Math.max(1, gi); i < gl.size(); i++) {
                int cut = gl.get(i)[0];
                if (cut <= start) continue;
                if (best < 0 || Math.abs(cut - target) < Math.abs(gl.get(best)[0] - target)) best = i;
            }
            if (best < 0) break;
            out.add(new int[]{start, gl.get(best - 1)[1]});
            start = gl.get(best)[0]; gi = best + 1;
        }
        out.add(new int[]{start, q[1]});
        return out;
    }
    static boolean white(int c) { int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; return r >= 232 && g >= 232 && b >= 232; }

    /**
     * Тёмный текст по словам: модель учена на коротких полосах, длинная подпись целиком сжимается до каши, а каждое
     * слово отдельно читается почти верно (без заглавных — их нет в алфавите модели, словарь это прощает). Узкое
     * последнее «слово» — стрелка «↑/↓» — не читается. Каждое слово читается дважды — инверсией и растяжкой яркости
     * (полоса заголовка темнее фона окна, инверсия даёт на ней бледный текст): итог «инверсия{@link #ALT}растяжка»,
     * {@link #sim} берёт лучшее из двух. conf[0] — наименьшая уверенность слова.
     */
    static String readDark(Bitmap bm, int[] px, List<int[]> ws, int y0, int y1, RuTextOcrCnn ocr, float[] conf) {
        int w = bm.getWidth(), h = bm.getHeight();
        int hh = y1 - y0 + 1, pad = Math.max(2, Math.round(hh / 5f));
        float ya = Math.max(0, y0 - pad) / (float) h, yb = Math.min(h - 1, y1 + pad) / (float) h;
        StringBuilder sb = new StringBuilder();
        float minConf = 1f;
        StringBuilder alt2 = new StringBuilder();
        float maxW = (y1 - y0 + 1 + 2 * pad) * (RuTextOcrCnn.STRIP_W / (float) RuTextOcrCnn.STRIP_H) * 1.3f - 2 * pad; // лёгкое сжатие модель терпит
        for (int i = 0; i < ws.size(); i++) {
            int[] q = ws.get(i);
            if (i == ws.size() - 1 && i > 0 && q[1] - q[0] < hh * 0.75f) break; // стрелка
            StringBuilder word = new StringBuilder(), alt = new StringBuilder();
            for (int[] piece : splitLong(px, w, q, y0, y1, maxW)) {
                RuTextOcrCnn.OcrLine l = ocr.readBoxInverted(bm, Math.max(0, piece[0] - pad) / (float) w, ya, Math.min(w - 1, piece[1] + pad) / (float) w, yb);
                RuTextOcrCnn.OcrLine m = readMasked(ocr, px, w, h, piece[0] - pad, y0 - pad, piece[1] + pad, y1 + pad, MASK_STRETCH);
                word.append(l.rawText);
                alt.append(m.rawText);
                minConf = Math.min(minConf, l.confidence);
            }
            if (sb.length() > 0) { sb.append(' '); alt2.append(' '); }
            sb.append(word); alt2.append(alt);
        }
        if (conf != null) conf[0] = minConf;
        return sb + ALT + alt2;
    }

    static final int MASK_WHITE = 0, MASK_DARK = 1, MASK_STRETCH = 2;
    /**
     * Чтение по маске: пиксели текста становятся белыми на чёрном, всё прочее — чёрным. Модель учена на белом игровом
     * тексте по тёмному фону; тёмная обводка «Lv.30» и голубая плитка сбивают её, а чистая маска белого читается
     * уверенно (на снимках 1.0.70 — все уровни). Для тёмных подписей маска хуже простой инверсии (теряется сглаживание).
     * Рамка — в пикселях кадра, включительно.
     */
    static RuTextOcrCnn.OcrLine readMasked(RuTextOcrCnn ocr, int[] px, int w, int h, int x0, int y0, int x1, int y1, int mask) {
        x0 = Math.max(0, x0); y0 = Math.max(0, y0); x1 = Math.min(w - 1, x1); y1 = Math.min(h - 1, y1);
        int sw = x1 - x0 + 1, sh = y1 - y0 + 1;
        int[] sub = new int[sw * sh];
        int lo = 255, hi = 0;
        if (mask == MASK_STRETCH) { // тёмный текст на любом светлом фоне: фон (самое светлое) → чёрный, чернила → белый
            for (int y = 0; y < sh; y++) for (int x = 0; x < sw; x++) { int l = lum(px[(y0 + y) * w + x0 + x]); lo = Math.min(lo, l); hi = Math.max(hi, l); }
            hi = Math.max(lo + 1, hi - 8);
        }
        for (int y = 0; y < sh; y++) for (int x = 0; x < sw; x++) {
            int c = px[(y0 + y) * w + x0 + x];
            if (mask == MASK_STRETCH) {
                int v = Math.max(0, Math.min(255, (hi - lum(c)) * 255 / (hi - lo)));
                sub[y * sw + x] = 0xFF000000 | v << 16 | v << 8 | v;
                continue;
            }
            boolean on = mask == MASK_WHITE ? white(c) : darkInk(c);
            sub[y * sw + x] = on ? 0xFFFFFFFF : 0xFF000000;
        }
        int ws = Math.max(12, Math.min(RuTextOcrCnn.STRIP_W, Math.round(sw * RuTextOcrCnn.STRIP_H / (float) sh)));
        float[] r = CnnOps.resizeCropRgb(sub, sw, sh, RuTextOcrCnn.STRIP_H, ws, 0f, 0f, 1f, 1f);
        float[] canvas = new float[RuTextOcrCnn.STRIP_H * RuTextOcrCnn.STRIP_W * 3];
        for (int y = 0; y < RuTextOcrCnn.STRIP_H; y++) System.arraycopy(r, y * ws * 3, canvas, y * RuTextOcrCnn.STRIP_W * 3, ws * 3);
        return ocr.forwardStrip(canvas, Math.min(RuTextOcrCnn.TIME_STEPS, Math.max(3, (ws + 5) / 4)));
    }

    // ---------- словарь ----------

    static String norm(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toLowerCase(Locale.ROOT).replace('ё', 'е').toCharArray()) {
            int d = "03684".indexOf(c);
            if (d >= 0) c = "озбвч".charAt(d);           // «3ерна», «0лдат» — цифры вместо похожих букв
            if (Character.isLetter(c)) b.append(c);
        }
        return b.toString();
    }
    static int lev(String a, String b) {
        int[] p = new int[b.length() + 1], q = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) p[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            q[0] = i;
            for (int j = 1; j <= b.length(); j++)
                q[j] = Math.min(Math.min(q[j - 1] + 1, p[j] + 1), p[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            int[] t = p; p = q; q = t;
        }
        return p[b.length()];
    }
    static final String ALT = "\u0001";
    static float sim(String raw, String cand) {
        int i = raw.indexOf(ALT);
        if (i >= 0) return Math.max(sim(raw.substring(0, i), cand), sim(raw.substring(i + 1), cand));
        String a = norm(raw), b = norm(cand);
        if (a.isEmpty() || b.isEmpty()) return 0f;
        return 1f - lev(a, b) / (float) Math.max(a.length(), b.length());
    }
    /** Лучший кандидат или null, если не уверенно (порог и отрыв от второго, одинаковые имена не соперничают). */
    static String best(String raw, List<String> cands, float[] simOut) { return best(raw, cands, simOut, MIN_SIM); }
    static String best(String raw, List<String> cands, float[] simOut, float minSim) {
        String best = null; float bs = -1, second = -1;
        for (String c : cands) {
            float s = sim(raw, c);
            if (s > bs) { if (best != null && !norm(best).equals(norm(c))) second = bs; bs = s; best = c; }
            else if (s > second && !norm(c).equals(norm(best))) second = s;
        }
        if (simOut != null) simOut[0] = bs;
        return best != null && bs >= minSim && bs - Math.max(0, second) >= MIN_GAP ? best : null;
    }
    static List<String> labelsFor(int unit) {
        List<String> out = new ArrayList<>();
        for (Object[] l : LABELS) if ((int) l[1] == unit && !out.contains((String) l[0])) out.add((String) l[0]);
        return out;
    }
    static List<String> buildings() { List<String> out = new ArrayList<>(); for (String b : BUILDINGS) out.add(b); return out; }

    // ---------- значения ----------

    static final Pattern PCT = Pattern.compile("^\\+?(\\d{1,4}(?:[.,]\\d{1,2})?)%$");
    static final Pattern INT = Pattern.compile("^\\d{1,9}$");
    static final Pattern TIME_PART = Pattern.compile("(\\d{1,3})\\s*(мин|д|ч|м|с)");

    /** Текст значения → {unit, число}; число: проценты (как есть), целое, время в секундах. null — формат не узнан. */
    static double[] parseValue(String raw) {
        String t = raw.trim().replace(" ", "");
        Matcher m = PCT.matcher(t);
        if (m.matches()) return new double[]{U_PCT, Double.parseDouble(m.group(1).replace(',', '.'))};
        if (INT.matcher(t).matches()) return new double[]{U_INT, Double.parseDouble(t)};
        String s = raw.trim();
        Matcher tm = TIME_PART.matcher(s);
        long sec = 0; int end = 0, parts = 0;
        StringBuilder rest = new StringBuilder();
        while (tm.find()) {
            rest.append(s, end, tm.start()); end = tm.end(); parts++;
            long v = Long.parseLong(tm.group(1));
            switch (tm.group(2)) { case "д": sec += v * 86400; break; case "ч": sec += v * 3600; break;
                case "м": case "мин": sec += v * 60; break; default: sec += v; }
        }
        rest.append(s.substring(end));
        if (parts > 0 && rest.toString().trim().isEmpty()) return new double[]{U_TIME, sec};
        return null;
    }
    static String digits(String s) { StringBuilder b = new StringBuilder(); for (char c : s.toCharArray()) if (c >= '0' && c <= '9') b.append(c); return b.toString(); }

    /**
     * Значение справа: {unit, число} или null. Формат решают пиксели: «+» в начале (крест ниже верха и выше низа
     * цифр) — проценты; буквы в чтении — время; иначе целое. Цифры — из чтения модели с алфавитом «цифры . , %»
     * (общий алфавит путает «0» с «о»); десятичный знак — по глифу внизу строки (модель его иногда теряет),
     * число цифр сверяется с числом глифов.
     */
    static double[] readValue(Bitmap bm, int[] px, List<int[]> vw, int y0, int y1, RuTextOcrCnn ocr, String[] rawOut) {
        int w = bm.getWidth(), h = bm.getHeight(), hh = y1 - y0 + 1;
        int pad = Math.max(2, Math.round(hh / 6f));
        int a = vw.get(0)[0], b = vw.get(vw.size() - 1)[1];
        float fx0 = Math.max(0, a - pad) / (float) w, fx1 = Math.min(w - 1, b + pad) / (float) w;
        float fy0 = Math.max(0, y0 - pad) / (float) h, fy1 = Math.min(h - 1, y1 + pad) / (float) h;
        RuTextOcrCnn.OcrLine any = ocr.readBoxInverted(bm, fx0, fy0, fx1, fy1);
        if (rawOut != null) rawOut[0] = any.rawText;
        boolean letters = false;
        for (char c : any.rawText.toCharArray()) if (c >= 'а' && c <= 'я') letters = true;
        List<int[]> gl = words(px, w, a, b + 1, y0, y1, 0, true);
        if (gl.isEmpty()) return null;
        // высота цифр — по всему значению (строка выше из-за хвостов «р», «у» подписи)
        int vt = y1, vb = y0;
        List<int[]> ext = new ArrayList<>();
        for (int[] g : gl) { int[] e = inkRows(px, w, g, y0, y1); ext.add(e); vt = Math.min(vt, e[0]); vb = Math.max(vb, e[1]); }
        float vh = Math.max(1, vb - vt);
        int[] ext0 = ext.get(0);
        boolean plus = gl.size() >= 2 && ext0[0] >= vt + vh * 0.15f && ext0[1] - ext0[0] < vh * 0.85f
            && ext0[1] - ext0[0] > vh * 0.4f;
        // строчные буквы единиц времени («ч», «м», «с», «мин») ниже цифр: модель «ч» читает как «4»
        for (int i = 1; i < gl.size() && !plus; i++) {
            int[] e = ext.get(i); int gw = gl.get(i)[1] - gl.get(i)[0] + 1;
            if (e[0] >= vt + vh * 0.22f && e[1] >= vb - vh * 0.2f && gw >= vh * 0.35f) letters = true;
        }
        if (!plus && letters && vw.size() <= 4) {
            double t = readTime(bm, px, vw, y0, y1, ocr);
            return t >= 0 ? new double[]{U_TIME, t} : null;
        }
        if (any.confidence < 0.6f) return null;
        // глифы: «+» (первый), десятичный знак (низ строки, узкий), «%» (последний, если плюс), остальное — цифры
        int digitsN = 0, sepAt = -1;
        int from = plus ? 1 : 0, to = gl.size();
        if (plus) to--; // «%»
        for (int i = from; i < to; i++) {
            int[] e = ext.get(i);
            int gw = gl.get(i)[1] - gl.get(i)[0] + 1;
            if (e[0] >= vt + vh * 0.6f && gw < vh * 0.4f) { if (sepAt >= 0) return null; sepAt = digitsN; }
            else digitsN++;
        }
        RuTextOcrCnn.OcrLine dig = ocr.readStatValueInverted(bm, fx0, fy0, fx1, fy1);
        String d = digits(dig.rawText);
        if (d.isEmpty() || d.length() > 10) return null;
        if (d.length() != digitsN) {
            // слипшиеся цифры дают меньше глифов: верим двум чтениям, если цифры у них совпали
            if (!digits(any.rawText).equals(d) || digitsN > d.length()) return null;
            int sep = Math.max(any.rawText.indexOf(','), any.rawText.indexOf('.'));
            sepAt = sep < 0 ? -1 : digits(any.rawText.substring(0, sep)).length();
        }
        double v = Double.parseDouble(d);
        if (sepAt > 0 && sepAt < d.length()) v = v / Math.pow(10, d.length() - sepAt);
        if (!plus && sepAt > 0) return null; // целые без дробей
        return new double[]{plus ? U_PCT : U_INT, Math.round(v * 100) / 100.0};
    }
    /** Верх и низ чернил в столбцах глифа. */
    static int[] inkRows(int[] px, int w, int[] g, int y0, int y1) {
        int top = y1, bot = y0;
        for (int y = y0; y <= y1; y++) for (int x = g[0]; x <= g[1]; x++)
            if (darkInk(px[y * w + x])) { top = Math.min(top, y); bot = Math.max(bot, y); break; }
        return new int[]{top, bot};
    }

    /**
     * Время «25м 45с», «1д 2ч», «2 ч 23 мин», «1 ч». Модель путает буквы единиц с цифрами («ч» → «4», «д» → «1»),
     * поэтому единицы различаются по глифам: цифры — во всю высоту, буквы — строчные (ниже верха цифр); «д» — с хвостом
     * ниже строки, «м» — широкая, «с» — узкая, «ч» — средняя, три буквы подряд — «мин». Цифры числа читаются моделью
     * с алфавитом цифр по рамке только этих глифов. Секунды или -1.
     */
    static double readTime(Bitmap bm, int[] px, List<int[]> vw, int y0, int y1, RuTextOcrCnn ocr) {
        int w = bm.getWidth(), h = bm.getHeight();
        List<int[]> gl = words(px, w, vw.get(0)[0], vw.get(vw.size() - 1)[1] + 1, y0, y1, 0, true);
        int vt = y1, vb = y0;
        List<int[]> ext = new ArrayList<>();
        for (int[] g : gl) { int[] e = inkRows(px, w, g, y0, y1); ext.add(e); vt = Math.min(vt, e[0]); }
        for (int i = 0; i < gl.size(); i++) if (ext.get(i)[0] <= vt + 2) vb = Math.max(vb, ext.get(i)[1]); // низ цифр
        float vh = Math.max(1, vb - vt);
        final long[] MUL = {86400, 3600, 60, 1};
        long sec = 0, last = -1;
        int i = 0, pad = Math.max(2, Math.round((y1 - y0 + 1) / 5f));
        while (i < gl.size()) {
            int j = i;
            while (j < gl.size() && ext.get(j)[0] <= vt + vh * 0.15f) j++;
            if (j == i) return -1; // единица без числа
            int digitsN = j - i;
            float x0 = Math.max(0, gl.get(i)[0] - pad) / (float) w, x1 = Math.min(w - 1, gl.get(j - 1)[1] + pad) / (float) w;
            float fy0 = Math.max(0, y0 - pad) / (float) h, fy1 = Math.min(h - 1, y1 + pad) / (float) h;
            String d = digits(ocr.readStatValueInverted(bm, x0, fy0, x1, fy1).rawText);
            if (d.isEmpty() || d.length() > 3 || d.length() < digitsN) return -1;
            int k = j;
            while (k < gl.size() && ext.get(k)[0] > vt + vh * 0.15f) k++;
            int letters = k - j;
            long step;
            if (letters == 3) step = 2; // «мин»
            else if (letters == 1) {
                int[] e = ext.get(j); float gw = gl.get(j)[1] - gl.get(j)[0] + 1;
                if (e[1] > vb + vh * 0.12f) step = 0;          // «д»
                else if (gw >= vh * 0.88f) step = 2;           // «м»
                else if (gw <= vh * 0.7f) step = 3;            // «с»
                else step = 1;                                 // «ч»
            } else return -1;
            if (step <= last) return -1;
            last = step;
            sec += Long.parseLong(d) * MUL[(int) step];
            i = k;
        }
        return last < 0 ? -1 : sec;
    }

    // ---------- «Обзор» ----------

    static final float OV_LIST_TOP = 660;   // ниже подписи «Характеристики выжившего» (≈ 636…651 от стрелки)
    static final float LABEL_X0 = 36, LABEL_X1 = 690, MIN_LINE_H = 15, MAX_LINE_H = 34, VALUE_GAP = 30;

    static final class Item {
        int y;                  // центр строки, px кадра
        boolean header;
        String name;            // заголовок: здание; строка: подпись из словаря (null — не узнана)
        String raw = "", valueRaw = "";
        int unit = -1; double value = Double.NaN; // значение принято, если !isNaN
        float sim;
        String sig() { return header ? "H:" + name : "R:" + unit + "=" + value; }
        /** Для склейки: заголовок узнан или значение прочитано (подпись уточняется в {@link #overviewJson}). */
        boolean ok() { return header ? name != null : !Double.isNaN(value); }
    }

    /** Видимая часть списка «Обзора» (без строк, обрезанных краем). null — окна/списка нет. */
    static int[] overviewList(int[] px, int w, int h, float[] arrow) {
        if (arrow == null) return null;
        float k = w / 720f;
        int top = Math.round(arrow[1] + OV_LIST_TOP * k), x = Math.round(40 * k);
        if (top >= h - 100 * k) return null;
        int bottom = -1;
        for (int y = top + Math.round(40 * k); y < h; y++) if (lum(px[y * w + x]) < 100) { bottom = y - 2; break; }
        if (bottom < 0 || bottom - top < 200 * k) return null;
        return new int[]{top, bottom};
    }

    /** Подпись строки по чтению: сперва среди подписей здания с тем же форматом, потом среди всех. */
    static void nameRow(Item it, String building) {
        it.name = null; it.sim = 0;
        if (it.unit < 0) return;
        List<String> own = labelsFor(building, it.unit);
        if (own.size() == 1) { float sv = sim(it.raw, own.get(0)); if (sv >= MIN_SIM_KNOWN) { it.name = own.get(0); it.sim = sv; return; } }
        float[] sm = new float[1];
        it.name = own.size() > 1 ? best(it.raw, own, sm, MIN_SIM_KNOWN) : best(it.raw, labelsFor(it.unit), sm); it.sim = sm[0];
    }

    static List<Item> overview(Bitmap bm, int[] px, float[] arrow, RuTextOcrCnn ocr) {
        int w = bm.getWidth(), h = bm.getHeight();
        int[] lst = overviewList(px, w, h, arrow);
        if (lst == null || ocr == null) return null;
        float k = w / 720f;
        int x0 = Math.round(LABEL_X0 * k), x1 = Math.round(LABEL_X1 * k);
        List<Item> out = new ArrayList<>();
        String building = null; // последний заголовок на кадре (выше первого — неизвестно)
        for (int[] ln : inkLines(px, w, x0, x1, lst[0], lst[1])) {
            int hh = ln[1] - ln[0] + 1;
            if (hh < MIN_LINE_H * k || hh > MAX_LINE_H * k || ln[0] <= lst[0] + 1 || ln[1] >= lst[1] - 1) continue;
            Item it = new Item();
            it.y = (ln[0] + ln[1]) / 2;
            it.header = band(px, w, it.y, k);
            List<int[]> ws = words(px, w, x0, x1, ln[0], ln[1], Math.round(7 * k), true);
            if (ws.isEmpty()) continue;
            float[] sm = new float[1], cf = new float[1];
            if (it.header) {
                it.raw = readDark(bm, px, ws, ln[0], ln[1], ocr, cf);
                it.name = best(it.raw, buildings(), sm, MIN_SIM_HEADER); it.sim = sm[0];
                building = it.name;
                out.add(it);
                continue;
            }
            // значение — последняя группа слов справа после большого разрыва
            int split = ws.size();
            for (int i = ws.size() - 1; i > 0; i--) if (ws.get(i)[0] - ws.get(i - 1)[1] > VALUE_GAP * k) { split = i; break; }
            if (split >= ws.size() || ws.get(ws.size() - 1)[1] < 560 * k) { it.raw = readDark(bm, px, ws, ln[0], ln[1], ocr, cf); out.add(it); continue; }
            List<int[]> lw = ws.subList(0, split), vw = ws.subList(split, ws.size());
            it.raw = readDark(bm, px, new ArrayList<>(lw), ln[0], ln[1], ocr, cf);
            String[] vr = new String[1];
            double[] pv = readValue(bm, px, new ArrayList<>(vw), ln[0], ln[1], ocr, vr);
            it.valueRaw = vr[0] == null ? "" : vr[0];
            if (pv != null) { it.unit = (int) pv[0]; it.value = pv[1]; }
            nameRow(it, building);
            out.add(it);
        }
        return out;
    }

    // ---------- «Отправить» ----------

    static final float SEND_LIST_TOP = 110;  // ниже вкладок (≈ 64…95 от стрелки)
    static final float LV_X0 = 60, LV_X1 = 200;

    static final class Slot {
        int y; boolean header; String name, raw = ""; int level = -1;
        String sig() { return header ? "H:" + name : "L:" + level; }
        boolean ok() { return header ? name != null : level > 0; }
    }

    static int[] sendList(int[] px, int w, int h, float[] arrow) {
        if (arrow == null) return null;
        float k = w / 720f;
        int top = Math.round(arrow[1] + SEND_LIST_TOP * k), x = Math.round(40 * k);
        int bottom = -1;
        for (int y = top + Math.round(80 * k); y < h; y++) if (lum(px[y * w + x]) < 100 && lum(px[Math.min(h - 1, y + 4) * w + x]) < 100) { bottom = y - 2; break; }
        if (bottom < 0 || bottom - top < 300 * k) return null;
        return new int[]{top, bottom};
    }

    static final Pattern LV = Pattern.compile("v\\.(\\d{1,2})$");

    /**
     * «Lv.N» под значком здания: белая маска, три отступа (треть высоты, четверть, половина) — принимается первое чтение
     * «…v.N», где цифр столько же, сколько глифов после точки (точка — самое узкое «слово» с низа строки).
     */
    static int readLevel(RuTextOcrCnn ocr, int[] px, int w, int h, List<int[]> ws, int s0, int e) {
        int hh = e - s0 + 1, dot = -1;
        for (int i = 1; i < ws.size() - 1; i++) if (ws.get(i)[1] - ws.get(i)[0] + 1 <= hh * 0.4f) { dot = i; break; }
        if (dot < 0) return -1;
        int digitsN = ws.size() - dot - 1;
        if (digitsN < 1 || digitsN > 2) return -1;
        int a = ws.get(0)[0], b = ws.get(ws.size() - 1)[1];
        for (float pf : new float[]{1 / 3f, 1 / 4f, 1 / 2f}) {
            int pad = Math.max(2, Math.round(hh * pf));
            RuTextOcrCnn.OcrLine l = readMasked(ocr, px, w, h, a - pad, s0 - pad, b + pad, e + pad, MASK_WHITE);
            Matcher m = LV.matcher(l.rawText.replace(" ", ""));
            if (l.confidence >= 0.85f && m.find() && m.group(1).length() == digitsN) {
                int v = Integer.parseInt(m.group(1));
                if (v >= 1 && v <= 40) return v;
            }
        }
        return -1;
    }

    static List<Slot> send(Bitmap bm, int[] px, float[] arrow, RuTextOcrCnn ocr) {
        int w = bm.getWidth(), h = bm.getHeight();
        int[] lst = sendList(px, w, h, arrow);
        if (lst == null || ocr == null) return null;
        float k = w / 720f;
        List<Slot> out = new ArrayList<>();
        // 1) полосы групп: ряды, где по краям цвет полосы
        int y = lst[0];
        while (y <= lst[1]) {
            if (!band(px, w, y, k)) { y++; continue; }
            int s = y; while (y <= lst[1] && band(px, w, y, k)) y++;
            int e = y - 1;
            if (e - s < 30 * k || s <= lst[0] + 1 || e >= lst[1] - 1) continue; // обрезана краем — пропуск
            Slot g = new Slot(); g.header = true; g.y = (s + e) / 2;
            List<int[]> lines = inkLines(px, w, Math.round(30 * k), Math.round(690 * k), s + 2, e - 2);
            int[] ln = null; for (int[] l : lines) if (ln == null || l[1] - l[0] > ln[1] - ln[0]) ln = l;
            if (ln == null) { out.add(g); continue; }
            List<int[]> ws = words(px, w, Math.round(30 * k), Math.round(690 * k), ln[0], ln[1], Math.round(7 * k), true);
            // имя — слова до самого большого просвета; справа мелкое «Выживших отправлено: x/y» (не нужно для расчётов)
            int split = ws.size();
            int bestGap = Math.round(20 * k);
            for (int i = 1; i < ws.size(); i++) { int gp = ws.get(i)[0] - ws.get(i - 1)[1]; if (gp > bestGap) { bestGap = gp; split = i; } }
            float[] cf = new float[1], sm = new float[1];
            g.raw = readDark(bm, px, new ArrayList<>(ws.subList(0, split)), ln[0], ln[1], ocr, cf);
            g.name = best(g.raw, buildings(), sm, MIN_SIM_HEADER);
            out.add(g);
        }
        // 2) «Lv.N» под значком здания: белые буквы с тёмной обводкой
        int lx0 = Math.round(LV_X0 * k), lx1 = Math.round(LV_X1 * k);
        int s = -1;
        for (y = lst[0]; y <= lst[1] + 1; y++) {
            int n = 0;
            if (y <= lst[1]) for (int x = lx0; x < lx1; x++) if (white(px[y * w + x])) n++;
            if (n >= 3) { if (s < 0) s = y; continue; }
            if (s < 0) continue;
            int e = y - 1, hh = e - s + 1;
            int s0 = s; s = -1;
            if (hh < 12 * k || hh > 34 * k || s0 <= lst[0] + 1 || e >= lst[1] - 1) continue;
            List<int[]> ws = words(px, w, lx0, lx1, s0, e, Math.max(2, Math.round(3 * k)), false);
            if (ws.size() < 3) continue;
            Slot sl = new Slot(); sl.y = (s0 + e) / 2;
            sl.level = readLevel(ocr, px, w, h, ws, s0, e);
            out.add(sl);
        }
        out.sort((p, q) -> Integer.compare(p.y, q.y));
        // Отчёт 17.12 13:59: две строки всплывшего «Получен сундук с припасами от участника альянса» легли в колонку «Lv.»
        // (y 444 и 473, рядом с настоящим Lv.25 на 510) — у Лесопилки стало 7 мест вместо 5. Настоящие места стоят не
        // ближе 100 px (720): заголовок → Lv 154, Lv → Lv 165, Lv → заголовок 101. Непрочитанный «Lv» ближе 55 px к
        // соседу — не место здания.
        int near = Math.round(55 * k);
        List<Slot> keep = new ArrayList<>();
        for (int i = 0; i < out.size(); i++) {
            Slot c = out.get(i);
            boolean junk = !c.header && c.level < 0
                && ((i > 0 && c.y - out.get(i - 1).y < near) || (i + 1 < out.size() && out.get(i + 1).y - c.y < near));
            if (!junk) keep.add(c);
        }
        return keep;
    }

    // ---------- склейка кадров ----------

    /**
     * Накопитель списка по кадрам прокрутки. Координата содержимого = y на кадре + смещение кадра; смещение нового кадра —
     * то, при котором больше всего одинаковых строк легли на свои места (±6 px), не меньше двух (или одна полоса).
     */
    static final class Acc<T> {
        final List<Object[]> items = new ArrayList<>(); // {contentY, sig, item, ok}
        int offset, frames, gaps, lastDelta;
        interface Sig<T> { String of(T t); int y(T t); boolean ok(T t); }
        final Sig<T> sig;
        Acc(Sig<T> sig) { this.sig = sig; }

        void add(List<T> frame) {
            if (frame == null) return;
            if (frames++ == 0) { for (T t : frame) put(sig.y(t), t); return; }
            // кандидаты сдвига — из каждой пары одинаковых строк; оценка = совпадения − 2·противоречия (на месте строки
            // кадра уже лежит другая); при равенстве — ближе к сдвигу прошлой прокрутки (уровни «24, 24, 24, 24» иначе
            // склеиваются на строку раньше)
            int predicted = offset + lastDelta;
            int bestOff = Integer.MIN_VALUE, bestScore = Integer.MIN_VALUE, bestMatch = 0; boolean bestHeader = false;
            java.util.Set<Integer> tried = new java.util.HashSet<>();
            for (T t : frame) {
                if (!sig.ok(t)) continue;
                for (Object[] a : items) {
                    if (!Boolean.TRUE.equals(a[3]) || !a[1].equals(sig.of(t))) continue;
                    int off = (int) a[0] - sig.y(t);
                    if (off < offset - 8 || !tried.add(off)) continue; // список крутится только вниз
                    int match = 0, conflict = 0; boolean header = false;
                    for (T u : frame) {
                        if (!sig.ok(u)) { // непрочитанная строка всё же заголовок или нет: на месте заголовка — противоречие
                            int cy = sig.y(u) + off;
                            for (Object[] c : items) if (c[2] != null && Math.abs((int) c[0] - cy) <= 12
                                && sig.of(u).startsWith("H:") != ((String) c[1]).startsWith("H:")) { conflict++; break; }
                            continue;
                        }
                        int cy = sig.y(u) + off; Object[] same = null, other = null;
                        for (Object[] c : items) {
                            if (!Boolean.TRUE.equals(c[3])) continue;
                            int d = Math.abs((int) c[0] - cy);
                            if (d <= 6 && c[1].equals(sig.of(u))) same = c;
                            else if (d <= 12) other = c;
                        }
                        if (same != null) { match++; if (sig.of(u).startsWith("H:")) header = true; }
                        else if (other != null) conflict++;
                    }
                    // Телефон 16.12: у пяти Ферм (и Цветников) одинаковые «Lv.24» — сдвиг на строку меньше прокрутки давал
                    // на одно совпадение больше, и пятое здание терялось. Прокрутка почти постоянна (≈590 px из 720), поэтому
                    // сдвиг дальше 40 px от прошлого стоит одно совпадение (при равенстве выигрывает ближний к прошлому).
                    int score = match - 2 * conflict - (lastDelta > 0 && Math.abs(off - predicted) > 40 ? 1 : 0);
                    if (score > bestScore || (score == bestScore && Math.abs(off - predicted) < Math.abs(bestOff - predicted))) {
                        bestScore = score; bestOff = off; bestMatch = match; bestHeader = header;
                    }
                }
            }
            if (bestScore >= 1 && (bestMatch >= 2 || bestHeader)) { lastDelta = bestOff - offset; offset = bestOff; }
            else { // общих строк нет: разрыв, новый кадр — ниже всего, что было
                gaps++;
                int maxY = items.isEmpty() ? 0 : (int) items.get(items.size() - 1)[0];
                int minY = Integer.MAX_VALUE; for (T t : frame) minY = Math.min(minY, sig.y(t));
                offset = maxY + 100000 - (minY == Integer.MAX_VALUE ? 0 : minY);
                items.add(new Object[]{maxY + 50000, "GAP", null, Boolean.FALSE});
            }
            for (T t : frame) {
                int cy = sig.y(t) + offset;
                Object[] near = null;
                for (Object[] a : items) if (Math.abs((int) a[0] - cy) <= 10) { near = a; break; }
                // Отчёт 17.12: заголовок «Таверны», срезанный верхом списка, не прочитался и встал на 12 px ниже уже
                // прочитанного — получилось «Таверна []» и «? [14]». Непрочитанная строка того же вида (заголовок/строка)
                // в пределах 24 px от уже лежащей — та же строка.
                if (near == null && !sig.ok(t)) {
                    String kind = sig.of(t).substring(0, 2);
                    for (Object[] a : items) if (a[2] != null && Math.abs((int) a[0] - cy) <= 24 && ((String) a[1]).startsWith(kind)) { near = a; break; }
                }
                if (near == null) put(cy, t);
                else if (!Boolean.TRUE.equals(near[3]) && sig.ok(t)) { near[1] = sig.of(t); near[2] = t; near[3] = Boolean.TRUE; } // на этом кадре прочиталось
            }
        }
        private void put(int cy, T t) {
            int i = items.size();
            while (i > 0 && (int) items.get(i - 1)[0] > cy) i--;
            items.add(i, new Object[]{cy, sig.of(t), t, sig.ok(t)});
        }
        @SuppressWarnings("unchecked")
        List<T> list() { List<T> out = new ArrayList<>(); for (Object[] a : items) if (a[2] != null) out.add((T) a[2]); return out; }
    }

    static Acc<Item> overviewAcc() {
        return new Acc<>(new Acc.Sig<Item>() {
            public String of(Item t) { return t.sig(); }
            public int y(Item t) { return t.y; }
            public boolean ok(Item t) { return t.ok(); }
        });
    }
    static Acc<Slot> sendAcc() {
        return new Acc<>(new Acc.Sig<Slot>() {
            public String of(Slot t) { return t.sig(); }
            public int y(Slot t) { return t.y; }
            public boolean ok(Slot t) { return t.ok(); }
        });
    }

    // ---------- в профиль ----------

    /** Здание, у которого есть такая подпись (подписи у зданий не повторяются); null — нет в списке. */
    static String buildingOf(String label) {
        for (Object[] b : BUILDING_LABELS) for (int i = 1; i + 1 < b.length; i += 2) if (b[i].equals(label)) return (String) b[0];
        return null;
    }

    /**
     * «Обзор» → {"buildings":[{"name":"Лазарет","rows":[{"label":…,"unit":"%"|"int"|"sec","value":…},…]},…],
     * "rows":N,"unread":N,"gaps":G}. Здание без прочитанного заголовка (выше первого кадра, после разрыва склейки или
     * заголовок не прочитан) определяется по подписям его строк; кусок после разрыва того же здания приклеивается к
     * предыдущему с пометкой "gap":true — значит, строки между кадрами могли пропасть.
     */
    static JSONObject overviewJson(Acc<Item> acc) throws JSONException {
        // группы: {имя|null, строки, разрыв перед}
        List<Object[]> groups = new ArrayList<>();
        Object[] cur = null; boolean gap = false;
        for (Object[] a : acc.items) {
            if ("GAP".equals(a[1])) { cur = null; gap = true; continue; }
            Item it = (Item) a[2];
            if (it.header || cur == null) {
                cur = new Object[]{it.header ? it.name : null, new ArrayList<Item>(), gap, it.header};
                groups.add(cur); gap = false;
                if (it.header) continue;
            }
            @SuppressWarnings("unchecked") List<Item> rows = (List<Item>) cur[1];
            rows.add(it);
        }
        JSONArray bs = new JSONArray();
        int unread = 0, n = 0;
        JSONObject prev = null; String prevName = null;
        for (Object[] g : groups) {
            @SuppressWarnings("unchecked") List<Item> rows = (List<Item>) g[1];
            String name = (String) g[0];
            if (name == null) { // по подписям строк
                java.util.Map<String, Integer> votes = new java.util.HashMap<>();
                for (Item it : rows) { nameRow(it, null); String b = it.name == null ? null : buildingOf(it.name); if (b != null) votes.merge(b, 1, Integer::sum); }
                int top = 0; for (java.util.Map.Entry<String, Integer> e : votes.entrySet()) if (e.getValue() > top) { top = e.getValue(); name = e.getKey(); }
                if (votes.size() > 1) name = null; // строки разных зданий без заголовка — не гадаем
            }
            boolean headerSeen = Boolean.TRUE.equals(g[3]);
            JSONObject b;
            if (!headerSeen && name != null && name.equals(prevName) && prev != null) { b = prev; if (Boolean.TRUE.equals(g[2])) b.put("gap", true); }
            else {
                b = new JSONObject().put("name", name == null ? "?" : name).put("rows", new JSONArray());
                if (!headerSeen) b.put("header", false);
                if (Boolean.TRUE.equals(g[2])) b.put("gap", true);
                bs.put(b);
                if (headerSeen && name == null) unread++;
            }
            for (Item it : rows) {
                nameRow(it, name);
                JSONObject r = new JSONObject();
                if (it.ok() && it.name != null) {
                    r.put("label", it.name).put("unit", it.unit == U_PCT ? "%" : it.unit == U_TIME ? "sec" : "int").put("value", it.value);
                    n++;
                } else { r.put("label", "?").put("raw", it.raw + " | " + it.valueRaw); unread++; }
                b.getJSONArray("rows").put(r);
            }
            prev = b; prevName = name;
        }
        return new JSONObject().put("buildings", bs).put("rows", n).put("unread", unread).put("gaps", acc.gaps);
    }

    /** «Отправить» → {"buildings":[{"name":"Полигон","levels":[27,27,27,30]},…],"unread":N,"gaps":G}. */
    static JSONObject sendJson(Acc<Slot> acc) throws JSONException {
        JSONArray bs = new JSONArray();
        JSONObject cur = null; int unread = 0, n = 0;
        for (Object[] a : acc.items) {
            if ("GAP".equals(a[1])) { cur = null; continue; }
            Slot s = (Slot) a[2];
            if (s.header) {
                cur = new JSONObject().put("name", s.name == null ? "?" : s.name).put("levels", new JSONArray());
                bs.put(cur); if (s.name == null) unread++;
                continue;
            }
            if (cur == null) { cur = new JSONObject().put("name", "?").put("levels", new JSONArray()); bs.put(cur); }
            if (s.level > 0) { cur.getJSONArray("levels").put(s.level); n++; } else { cur.getJSONArray("levels").put(JSONObject.NULL); unread++; }
        }
        return new JSONObject().put("buildings", bs).put("levels", n).put("unread", unread).put("gaps", acc.gaps);
    }

    /**
     * Дозапись (отчёт 1.0.72: второй обход открыл вкладки у конца списка, 6 чисел затёрли 53): здания прошлого чтения
     * prev, которых в v нет или они в v пустые, остаются на своём месте с "old": 1; новые здания v — после них.
     * Здания без имени ("?") прошлого чтения не переносятся. Сколько взято — "kept". prev null — v как есть.
     */
    static void mergeKept(JSONObject prev, JSONObject v) throws JSONException {
        JSONArray pb = prev == null ? null : prev.optJSONArray("buildings"), nb = v.optJSONArray("buildings");
        if (pb == null || nb == null) return;
        java.util.Map<String, JSONObject> fresh = new java.util.LinkedHashMap<>();
        List<JSONObject> unnamed = new ArrayList<>();
        for (int i = 0; i < nb.length(); i++) {
            JSONObject b = nb.optJSONObject(i); if (b == null) continue;
            String name = b.optString("name", "?");
            if ("?".equals(name) || name.isEmpty() || fresh.containsKey(name)) unnamed.add(b); else fresh.put(name, b);
        }
        JSONArray out = new JSONArray(); int kept = 0;
        java.util.Set<String> used = new java.util.HashSet<>();
        for (int i = 0; i < pb.length(); i++) {
            JSONObject b = pb.optJSONObject(i); if (b == null) continue;
            String name = b.optString("name", "?");
            if ("?".equals(name) || name.isEmpty() || !used.add(name)) continue;
            JSONObject f = fresh.get(name);
            if (f != null && hasData(f)) out.put(f);
            else if (hasData(b)) { JSONObject o = new JSONObject(b.toString()); o.put("old", 1); out.put(o); kept++; }
            else if (f != null) out.put(f);
        }
        for (java.util.Map.Entry<String, JSONObject> e : fresh.entrySet()) if (!used.contains(e.getKey())) out.put(e.getValue());
        for (JSONObject b : unnamed) out.put(b);
        v.put("buildings", out);
        if (kept > 0) v.put("kept", kept);
    }
    private static boolean hasData(JSONObject b) {
        JSONArray r = b.optJSONArray("rows"), l = b.optJSONArray("levels");
        return (r != null && r.length() > 0) || (l != null && l.length() > 0);
    }
}
