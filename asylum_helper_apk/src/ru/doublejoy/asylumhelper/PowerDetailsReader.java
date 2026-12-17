package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Окно игры «Подробности мощи» (профиль командира → нажать на мощь).
 *
 * Читает видимые строки: заголовки пяти частей (Герой, Солдат, Здание, Технология, Ворон — у них синяя кнопка «▼»)
 * и строки источников под ними. Подписи сверяются со словарём источников игры (StrongerAbilitySource, 15 штук),
 * числа читаются распознавателем цифр. Часть мощи принимается, только если сумма её строк ТОЧНО равна заголовку,
 * поэтому неверно прочитанная цифра или чужое окно («Усиление», характеристики героя) в профиль не попадают.
 * Окно прокручивается: строки с двух снимков (верх и низ) объединяются в течение {@link #PENDING_TTL_MS}.
 */
final class PowerDetailsReader {
    static final long PENDING_TTL_MS = 15L * 60L * 1000L;

    /** Пять частей окна в порядке игры (StrongerAbilityItem). */
    static final String[] GROUPS = {"Герой", "Солдат", "Здание", "Технология", "Ворон"};
    /** Строки-источники: подпись как в игре и часть, к которой она относится (StrongerAbilityItem.sources). */
    static final String[][] ROWS = {
        {"Уровень героя", "Герой"}, {"Навык героя", "Герой"}, {"Диковинка", "Герой"},
        {"Звездный рейтинг героя", "Герой"}, {"Снаряжение", "Герой"}, {"Пробуждение героя", "Герой"}, {"Эра", "Герой"},
        {"Солдат", "Солдат"},
        {"Здание", "Здание"}, {"Выживший", "Здание"},
        {"Технология", "Технология"},
        {"Уровень ворона", "Ворон"}, {"Снаряжение ворона", "Ворон"}, {"Набор Ворона", "Ворон"}, {"Навык эпиграфа Ворона", "Ворон"},
    };

    /** Где в игре открыть окно (показывается под разбивкой). */
    static final String WHERE = "Окно игры «Подробности мощи»: нажми на свою мощь в профиле командира.";

    /** Пояснения к частям и строкам — описание правил игры, без чисел аккаунта. */
    static String about(String group) {
        switch (group) {
            case "Герой": return "Мощь, которую дают сами герои. Игра складывает её из нескольких источников.";
            case "Солдат": return "Мощь всех солдат аккаунта: в городе и в отрядах.";
            case "Здание": return "Мощь города: здания и выжившие. Выживших игра относит к зданиям.";
            case "Технология": return "Мощь исследований в лаборатории.";
            case "Ворон": return "Мощь Ворона: уровень, снаряжение, набор и эпиграфы чертежей.";
            default: return "";
        }
    }

    static String why(String row) {
        switch (row) {
            case "Уровень героя": return "Уровни всех героев. С уровнем растут базовые атака, здоровье и защита, а в мощь они идут по весам: 12,5 за единицу атаки, 7 за защиту и 0,15 за здоровье.";
            case "Навык героя": return "Уровни навыков всех героев. Мощь навыка задана в игре: у UR за 3★ — 28 000 + 1 500 за уровень, у SSR — 25 200 + 1 350, у SR — 22 400 + 1 200; меньше звёзд — меньше основа. Навык поддержки — 10 000 / 9 000 / 8 000.";
            case "Диковинка": return "Реликвии из Зала реликвий (в английской версии игры — Curio). Каждая собранная и улучшенная реликвия добавляет мощь.";
            case "Звездный рейтинг героя": return "Звёзды героев. Каждая звезда поднимает базовые характеристики героя, прибавка идёт в мощь по тем же весам, что и уровень.";
            case "Снаряжение": return "Надетые вещи героев. Мощь вещи = атака × 12,5 + защита × 7 + здоровье × 0,15 + проценты по весам игры.";
            case "Пробуждение героя": return "Пробуждение героев.";
            case "Эра": return "Бонусы эры.";
            case "Солдат": return "Солдаты всех уровней: в городе и в отрядах. Солдаты гибнут — мощь падает, обучение новых — растёт. Солдат T10 даёт в мощь 3 756.";
            case "Здание": return "Построенные и улучшенные здания города. Каждый уровень здания добавляет мощь.";
            case "Выживший": return "Выжившие в городе: их уровни и звёзды.";
            case "Технология": return "Каждая изученная ступень технологии добавляет фиксированную мощь: это записано у каждой технологии в игре.";
            case "Уровень ворона": return "Уровень Ворона.";
            case "Снаряжение ворона": return "Компоненты снаряжения Ворона. Мощь каждого видна на его карточке.";
            case "Набор Ворона": return "Бонусы наборов снаряжения Ворона.";
            case "Навык эпиграфа Ворона": return "Эпиграфы чертежей. Эти же числа входят в мощь отрядов, в которых стоят чертежи.";
            default: return "";
        }
    }

    /** Разбивка строки по героям: страница считает её сама из профиля героев. */
    static String split(String row) {
        switch (row) {
            case "Уровень героя": return "hero_level";
            case "Навык героя": return "hero_skill";
            case "Звездный рейтинг героя": return "hero_stars";
            case "Снаряжение": return "hero_gear";
            default: return "";
        }
    }

    static String splitNote(String row) {
        if ("Уровень героя".equals(row)) return "Здесь только «Бонус уровня» из окна каждого героя. Игра относит к этому пункту и часть других прибавок к характеристикам, поэтому её число больше.";
        return split(row).isEmpty() ? "" : "Сумма по героям отличается от окна мощи, если герои прокачаны после того, как окно было снято.";
    }

    static final class Item {
        final boolean header;
        final String label;
        final long value;
        final String rawLabel;
        /** Второе прочтение числа другим способом (−1 — совпало с первым); выбор делает проверка суммы. */
        final long alt;
        Item(boolean header, String label, long value, String rawLabel) { this(header, label, value, rawLabel, -1L); }
        Item(boolean header, String label, long value, String rawLabel, long alt) {
            this.header = header; this.label = label; this.value = value; this.rawLabel = rawLabel;
            this.alt = alt == value ? -1L : alt;
        }
        @Override public String toString() {
            return (header ? "# " : "  ") + label + " = " + value + (alt >= 0 ? " | " + alt : "") + " [" + rawLabel + "]";
        }
    }

    /** Для тестов: причины отказа по каждой полосе текста. */
    static StringBuilder debug;

    private PowerDetailsReader() {}

    private static Item no(String why, int y0, int y1) {
        if (debug != null) debug.append("  - ").append(y0).append('-').append(y1).append(' ').append(why).append('\n');
        return null;
    }

    // ---------------------------------------------------------------- чтение кадра

    /**
     * Снимок экрана → профиль: части окна «Подробности мощи», у которых сумма строк совпала с заголовком.
     * Любой другой экран ничего не меняет; сбой чтения не мешает сохранению снимка.
     * @return профиль пополнен (страницу нужно обновить).
     */
    static boolean readAndStore(android.content.Context ctx, Bitmap bitmap) {
        try {
            List<Item> items = readPage(bitmap, RuTextOcrCnn.get(ctx));
            if (items.isEmpty()) return false;
            return store(ProfileDb.get(ctx), items, System.currentTimeMillis()) != null;
        } catch (Throwable e) {
            return false;
        }
    }

    /** Все уверенно прочитанные строки окна на кадре; пустой список — это не окно «Подробности мощи». */
    static List<Item> readPage(Bitmap bm, RuTextOcrCnn ocr) {
        List<Item> out = new ArrayList<Item>();
        if (bm == null || ocr == null) return out;
        int w = bm.getWidth(), h = bm.getHeight();
        if (w < 200 || h < 300 || h < w) return out;
        int x0 = Math.round(0.06f * w), x1 = Math.round(0.95f * w);
        int y0 = Math.round(0.10f * h), y1 = Math.round(0.92f * h);
        int rw = x1 - x0, rh = y1 - y0;
        int[] px = new int[rw * rh];
        bm.getPixels(px, 0, rw, x0, y0, rw, rh);

        int minInk = Math.max(5, rw / 72);
        int minH = Math.max(6, Math.round(0.0090f * h)), maxH = Math.max(14, Math.round(0.030f * h));
        int start = -1, last = -1;
        List<int[]> bands = new ArrayList<int[]>();
        for (int r = 0; r <= rh; r++) {
            boolean on = false;
            if (r < rh) {
                int n = 0;
                for (int c = 0; c < rw; c++) if (isInk(px[r * rw + c])) n++;
                on = n >= minInk;
            }
            if (on) { if (start < 0) start = r; last = r; continue; }
            if (start < 0 || (r < rh && r - last <= 1)) continue;
            int bh = last + 1 - start;
            int by0 = y0 + start, by1 = y0 + last + 1;
            start = -1;
            if (bh < minH || bh > maxH) { no("высота " + bh, by0, by1); continue; }
            bands.add(new int[]{by0, by1});
        }
        // Дешёвая проверка до распознавания: без синей кнопки «▼» у строк это не окно «Подробности мощи».
        boolean anyButton = false;
        for (int[] b : bands) if (buttonStart(bm, (b[0] + b[1]) / 2) >= 0) { anyButton = true; break; }
        if (!anyButton) return out;
        for (int[] b : bands) {
            Item it = readBand(bm, ocr, b[0], b[1]);
            if (it != null) out.add(it);
        }
        return label(out);
    }

    /**
     * Подписи окна распознаются неточно (заглавные «З», «В» читаются как «3», «8»), поэтому подпись выбирается не
     * по одному слову, а по устройству окна: части всегда идут в порядке игры (Герой, Солдат, Здание, Технология,
     * Ворон), строки внутри части — тоже. Заголовки (синяя «▼») сопоставляются с подряд идущими частями, строки —
     * с источниками своей части с сохранением порядка. Пустой список — это не окно «Подробности мощи».
     */
    static List<Item> label(List<Item> raw) {
        List<Item> out = new ArrayList<Item>();
        List<Integer> hdr = new ArrayList<Integer>();
        for (int i = 0; i < raw.size(); i++) if (raw.get(i).header) hdr.add(i);
        if (hdr.isEmpty() || hdr.size() > GROUPS.length) return out;
        int bestK = -1; double bestS = -1, secondS = -1;
        for (int k = 0; k + hdr.size() <= GROUPS.length; k++) {
            double sc = 0, min = 1;
            for (int j = 0; j < hdr.size(); j++) {
                double sm = similarity(raw.get(hdr.get(j)).rawLabel, GROUPS[k + j]);
                sc += sm; min = Math.min(min, sm);
            }
            if (min < MIN_HEADER_SIM) continue;
            if (sc > bestS) { secondS = bestS; bestS = sc; bestK = k; } else if (sc > secondS) secondS = sc;
        }
        if (bestK < 0) { no("заголовки не похожи на части окна мощи", 0, 0); return out; }
        if (secondS >= 0 && bestS - secondS < 0.25 * hdr.size()) { no("заголовки неоднозначны", 0, 0); return out; }
        // Строки до первого заголовка относятся к предыдущей части (окно прокручено).
        int gi = bestK - 1;
        List<Item> rows = new ArrayList<Item>();
        for (int i = 0; i <= raw.size(); i++) {
            Item it = i < raw.size() ? raw.get(i) : null;
            if (it == null || it.header) {
                if (gi >= 0 && !rows.isEmpty()) out.addAll(alignRows(GROUPS[gi], rows));
                rows.clear();
                if (it == null) break;
                gi++;
                out.add(new Item(true, GROUPS[gi], it.value, it.rawLabel, it.alt));
            } else rows.add(it);
        }
        return out;
    }

    static final double MIN_HEADER_SIM = 0.45;
    static final double MIN_ROW_SIM = 0.3;

    /** Строки части → источники этой части по порядку (выравнивание с наибольшей суммарной похожестью). */
    private static List<Item> alignRows(String group, List<Item> rows) {
        List<String> cand = new ArrayList<String>();
        for (String[] r : ROWS) if (r[1].equals(group)) cand.add(r[0]);
        int n = rows.size(), m = cand.size();
        List<Item> out = new ArrayList<Item>();
        if (n > m) { no("строк больше, чем источников части " + group, 0, 0); return out; }
        double[][] sim = new double[n][m];
        for (int i = 0; i < n; i++) for (int j = 0; j < m; j++) sim[i][j] = similarity(rows.get(i).rawLabel, cand.get(j));
        // dp[i][j] — лучшая сумма для первых i строк, использующих первые j источников.
        double NEG = -1e9;
        double[][] dp = new double[n + 1][m + 1];
        for (int i = 1; i <= n; i++) java.util.Arrays.fill(dp[i], NEG);
        for (int i = 1; i <= n; i++) for (int j = i; j <= m; j++) {
            dp[i][j] = Math.max(dp[i][j - 1], dp[i - 1][j - 1] + sim[i - 1][j - 1]);
        }
        int[] pick = new int[n];
        int j = m;
        for (int i = n; i >= 1; i--) {
            while (j > i && dp[i][j] == dp[i][j - 1]) j--;
            pick[i - 1] = j - 1; j--;
        }
        for (int i = 0; i < n; i++) {
            Item r = rows.get(i);
            if (sim[i][pick[i]] < MIN_ROW_SIM) { no("подпись '" + r.rawLabel + "' не похожа на " + cand.get(pick[i]), 0, 0); continue; }
            out.add(new Item(false, cand.get(pick[i]), r.value, r.rawLabel, r.alt));
        }
        return out;
    }

    /** Похожесть подписи на эталон: 1 − расстояние правки / длина (после замены похожих цифр на буквы). */
    static double similarity(String raw, String canon) {
        String a = normalize(raw), b = normalize(canon);
        if (a.isEmpty() || b.isEmpty()) return 0;
        return 1.0 - levenshtein(a, b) / (double) Math.max(a.length(), b.length());
    }

    /** Тёмные буквы окна (тёмно-синие/чёрные), но не синяя кнопка «▼». */
    private static boolean isInk(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        int luma = (299 * r + 587 * g + 114 * b) / 1000;
        return luma < 130 && b - r < 45;
    }

    /** Левый край синей кнопки «▼» в строке y или −1. */
    private static int buttonStart(Bitmap bm, int y) {
        int w = bm.getWidth();
        int[] line = new int[w];
        bm.getPixels(line, 0, w, 0, y, w, 1);
        int btn0 = -1, blue = 0;
        for (int x = Math.round(0.80f * w); x < Math.round(0.96f * w); x++) {
            int c = line[x]; int r = (c >> 16) & 255, b = c & 255;
            if (b - r > 100 && b > 150) { blue++; if (btn0 < 0) btn0 = x; }
        }
        return blue >= Math.max(4, Math.round(0.012f * w)) ? btn0 : -1;
    }

    private static Item readBand(Bitmap bm, RuTextOcrCnn ocr, int by0, int by1) {
        int w = bm.getWidth(), h = bm.getHeight();
        int bh = by1 - by0;
        // Фон строки — светлая голубовато-серая плашка окна (не тёмный фон игры и не оранжевая кнопка «Усиление!»).
        int[] line = new int[w];
        int above = Math.max(0, by0 - Math.max(2, bh / 5));
        bm.getPixels(line, 0, w, 0, above, w, 1);
        int light = 0, tot = 0;
        for (int x = Math.round(0.10f * w); x < Math.round(0.80f * w); x += 2) {
            int c = line[x]; int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            tot++;
            if ((299 * r + 587 * g + 114 * b) / 1000 >= 150 && b >= r) light++;
        }
        if (tot == 0 || light * 10 < tot * 7) return no("фон", by0, by1);

        // Синяя кнопка «▼» справа — признак заголовка части (фон заголовка тоже голубой, B−R≈50; у кнопки B−R≈135).
        int btn0 = buttonStart(bm, (by0 + by1) / 2);
        boolean header = btn0 >= 0;
        int right = header ? btn0 - Math.round(0.006f * w) : Math.round(0.95f * w);
        int left = Math.round(0.06f * w);
        if (right - left < w / 4) return no("узко", by0, by1);

        // Столбцы с буквами: подпись — левый кластер, число — правый.
        int bw = right - left;
        int[] px = new int[bw * bh];
        bm.getPixels(px, 0, bw, left, by0, bw, bh);
        boolean[] col = new boolean[bw];
        for (int x = 0; x < bw; x++) for (int y = 0; y < bh; y++) if (isInk(px[y * bw + x])) { col[x] = true; break; }
        int valGap = Math.max(4, Math.round(0.022f * w)), lblGap = Math.max(6, Math.round(0.035f * w));
        int vEnd = -1;
        for (int x = bw - 1; x >= 0; x--) if (col[x]) { vEnd = x; break; }
        if (vEnd < 0) return no("пусто", by0, by1);
        int vStart = vEnd, gap = 0;
        for (int x = vEnd; x >= 0; x--) {
            if (col[x]) { vStart = x; gap = 0; } else if (++gap > valGap) break;
        }
        int lStart = -1;
        for (int x = 0; x < vStart; x++) if (col[x]) { lStart = x; break; }
        if (lStart < 0) return no("нет подписи", by0, by1);
        int lEnd = lStart; gap = 0;
        for (int x = lStart; x < vStart; x++) {
            if (col[x]) { lEnd = x; gap = 0; } else if (++gap > lblGap) break;
        }
        if (vStart - lEnd < Math.round(0.05f * w)) return no("слитно", by0, by1); // подпись и число должны быть разнесены

        int pad = Math.max(3, Math.round(0.008f * w)), padY = Math.max(2, Math.round(0.25f * bh));
        float fy0 = Math.max(0, by0 - padY) / (float) h, fy1 = Math.min(h, by1 + padY) / (float) h;
        int lpad = Math.max(6, Math.round(0.02f * w));
        RuTextOcrCnn.OcrLine lbl = ocr.readBoxInverted(bm, Math.max(0, left + lStart - lpad) / (float) w, fy0,
            Math.min(w, left + lEnd + lpad) / (float) w, fy1);
        RuTextOcrCnn.OcrLine val = ocr.readDigitsInverted(bm, Math.max(0, left + vStart - pad) / (float) w, fy0,
            Math.min(w, left + vEnd + pad) / (float) w, fy1);
        String digits = val.rawText;
        if (digits.isEmpty() || digits.length() > 12 || (digits.length() > 1 && digits.charAt(0) == '0')) return no("число '" + digits + "'", by0, by1);
        // Проценты и дроби («10.0%») — это окно характеристик героя, а не мощь.
        RuTextOcrCnn.OcrLine stat = ocr.readStatValueInverted(bm, Math.max(0, left + vStart - pad) / (float) w, fy0,
            Math.min(w, left + vEnd + pad) / (float) w, fy1);
        if (stat.rawText.indexOf('%') >= 0 || stat.rawText.indexOf('.') >= 0) return no("процент '" + stat.rawText + "'", by0, by1);
        long v;
        try { v = Long.parseLong(digits); } catch (NumberFormatException e) { return null; }
        long alt = -1L;
        String d2 = stat.digitsOnly();
        if (!d2.isEmpty() && d2.length() <= 12 && d2.charAt(0) != '0') {
            try { alt = Long.parseLong(d2); } catch (NumberFormatException ignored) {}
        }
        return new Item(header, null, v, lbl.rawText, alt);
    }

    static String groupOfRow(String label) {
        for (String[] r : ROWS) if (r[0].equals(label)) return r[1];
        return null;
    }

    static String normalize(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (char c : s.toLowerCase(Locale.ROOT).replace('ё', 'е').toCharArray()) {
            // Распознаватель обучен на строчных буквах: заглавные «З», «В», «О», «Б» часто выходят цифрами.
            if (c == '3') c = 'з'; else if (c == '8') c = 'в'; else if (c == '0') c = 'о'; else if (c == '6') c = 'б';
            if (c >= 'а' && c <= 'я') b.append(c);
        }
        return b.toString();
    }

    static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length()];
    }

    // ---------------------------------------------------------------- объединение снимков и проверка сумм

    /**
     * Добавляет строки кадра к ожидающим (pending) и переносит в account.header.kpis каждую часть,
     * у которой нашлась единственная комбинация строк с суммой, равной заголовку.
     * @return названия частей, подтверждённых этим кадром.
     */
    static List<String> apply(JSONObject root, List<Item> items, long now) throws org.json.JSONException {
        List<String> done = new ArrayList<String>();
        if (items == null || items.isEmpty()) return done;
        JSONObject pending = root.optJSONObject("account_power_pending");
        if (pending == null || now - pending.optLong("t", 0L) > PENDING_TTL_MS || now < pending.optLong("t", 0L)) {
            pending = new JSONObject();
        }
        pending.put("t", now);
        JSONObject groups = pending.optJSONObject("groups");
        if (groups == null) { groups = new JSONObject(); pending.put("groups", groups); }
        for (Item it : items) {
            String g = it.header ? it.label : groupOfRow(it.label);
            if (g == null) continue;
            JSONObject gr = groups.optJSONObject(g);
            if (gr == null) { gr = new JSONObject().put("header", new JSONArray()).put("rows", new JSONObject()); groups.put(g, gr); }
            JSONArray vals;
            if (it.header) vals = gr.getJSONArray("header");
            else {
                JSONObject rows = gr.getJSONObject("rows");
                vals = rows.optJSONArray(it.label);
                if (vals == null) { vals = new JSONArray(); rows.put(it.label, vals); }
            }
            addUnique(vals, it.value);
            if (it.alt >= 0) addUnique(vals, it.alt);
        }
        JSONObject account = root.optJSONObject("account");
        if (account == null) account = new JSONObject();
        for (String g : GROUPS) {
            JSONObject gr = groups.optJSONObject(g);
            if (gr == null) continue;
            long[] picked = verify(g, gr);
            if (picked == null) continue;
            putKpi(account, g, picked, now);
            groups.remove(g);
            done.add(g);
        }
        // Строки уже подтверждённой части с другого снимка (например, «Снаряжение» над «Солдатом» после прокрутки)
        // больше ничего не ждут, если совпадают с принятыми значениями.
        JSONObject header0 = account.optJSONObject("header");
        JSONArray kpis0 = header0 == null ? null : header0.optJSONArray("kpis");
        for (String g : GROUPS) {
            JSONObject gr = groups.optJSONObject(g);
            if (gr == null || gr.optJSONArray("header").length() > 0 || kpis0 == null) continue;
            JSONObject kpi = null;
            for (int i = 0; i < kpis0.length(); i++) { JSONObject o = kpis0.optJSONObject(i); if (o != null && g.equals(o.optString("k"))) kpi = o; }
            if (kpi == null || now - kpi.optLong("t", Long.MIN_VALUE / 2) > PENDING_TTL_MS) continue;
            JSONArray accepted = kpi.optJSONArray("rows");
            JSONObject rows = gr.getJSONObject("rows");
            boolean all = accepted != null;
            for (Iterator<String> ks = rows.keys(); all && ks.hasNext(); ) {
                String rk = ks.next(); boolean hit = false;
                JSONArray vals = rows.getJSONArray(rk);
                for (int i = 0; i < accepted.length() && !hit; i++) {
                    JSONObject ar = accepted.optJSONObject(i);
                    if (ar == null || !rk.equals(ar.optString("k"))) continue;
                    for (int q = 0; q < vals.length(); q++) if (fmt(vals.optLong(q)).equals(ar.optString("v"))) hit = true;
                }
                all = hit;
            }
            if (all) groups.remove(g);
        }
        if (!done.isEmpty()) root.put("account", account);
        if (groups.length() == 0) root.remove("account_power_pending"); else root.put("account_power_pending", pending);
        return done;
    }

    private static void addUnique(JSONArray a, long v) {
        for (int i = 0; i < a.length(); i++) if (a.optLong(i, -1L) == v) return;
        if (a.length() < 4) a.put(v);
    }

    /** [заголовок, значения строк в порядке ROWS (или -1 — строки нет)] либо null, если сумма не сходится однозначно. */
    private static long[] verify(String group, JSONObject gr) {
        JSONArray hdr = gr.optJSONArray("header");
        JSONObject rows = gr.optJSONObject("rows");
        if (hdr == null || hdr.length() == 0 || rows == null || rows.length() == 0) return null;
        List<Integer> idx = new ArrayList<Integer>();
        List<JSONArray> cand = new ArrayList<JSONArray>();
        for (int i = 0; i < ROWS.length; i++) {
            if (!ROWS[i][1].equals(group)) continue;
            JSONArray v = rows.optJSONArray(ROWS[i][0]);
            if (v != null && v.length() > 0) { idx.add(i); cand.add(v); }
        }
        if (cand.isEmpty()) return null;
        long[] found = null; int matches = 0;
        List<long[]> all = new ArrayList<long[]>();
        int[] pos = new int[cand.size()];
        while (true) {
            long sum = 0;
            for (int k = 0; k < pos.length; k++) sum += cand.get(k).optLong(pos[k]);
            for (int hI = 0; hI < hdr.length(); hI++) {
                if (hdr.optLong(hI) == sum && sum > 0) {
                    matches++;
                    found = new long[1 + ROWS.length];
                    java.util.Arrays.fill(found, -1L);
                    found[0] = sum;
                    for (int k = 0; k < pos.length; k++) found[1 + idx.get(k)] = cand.get(k).optLong(pos[k]);
                    all.add(found);
                }
            }
            int k = 0;
            while (k < pos.length && ++pos[k] >= cand.get(k).length()) { pos[k] = 0; k++; }
            if (k == pos.length) break;
        }
        if (matches == 1) return found;
        // Отчёт 1.0.73 (17.12): «Солдат 47,599,050» — на одном кадре запятая прочиталась как «0» в заголовке
        // (475990560), на другом — в строке. Обе суммы сходятся, и часть не принималась. Лишняя цифра от
        // запятой — единственное объяснение такой пары: берём решение, из которого любое другое получается
        // вставкой одной цифры в каждое отличающееся число (и только если такое решение ровно одно).
        long[] best = null;
        for (long[] c : all) {
            boolean base = true;
            for (long[] o : all) if (o != c) for (int i = 0; i < c.length && base; i++) if (c[i] != o[i] && !oneExtraDigit(c[i], o[i])) base = false;
            if (base) { if (best != null) return null; best = c; }
        }
        return best;
    }
    /** longer = shorter с одной вставленной цифрой (лишняя «цифра» на месте запятой разделителя разрядов). */
    static boolean oneExtraDigit(long shorter, long longer) {
        if (shorter < 0 || longer < 0) return false;
        String a = Long.toString(shorter), b = Long.toString(longer);
        if (b.length() != a.length() + 1) return false;
        for (int i = 0; i < b.length(); i++) if ((b.substring(0, i) + b.substring(i + 1)).equals(a)) return true;
        return false;
    }

    private static void putKpi(JSONObject account, String group, long[] picked, long now) throws org.json.JSONException {
        account.put("schema", 1);
        if (account.optJSONArray("sections") == null) account.put("sections", new JSONArray());
        JSONObject header = account.optJSONObject("header");
        if (header == null) { header = new JSONObject(); account.put("header", header); }
        JSONArray kpis = header.optJSONArray("kpis");
        JSONArray fresh = new JSONArray();
        for (String g : GROUPS) {
            JSONObject k = null;
            if (kpis != null) for (int i = 0; i < kpis.length(); i++) {
                JSONObject o = kpis.optJSONObject(i);
                if (o != null && g.equals(o.optString("k"))) { k = o; break; }
            }
            if (g.equals(group)) {
                k = new JSONObject().put("k", g).put("v", fmt(picked[0])).put("t", now).put("about", about(g));
                JSONArray rows = new JSONArray();
                for (int i = 0; i < ROWS.length; i++) {
                    if (picked[1 + i] < 0) continue;
                    JSONObject r = new JSONObject().put("k", ROWS[i][0]).put("v", fmt(picked[1 + i])).put("why", why(ROWS[i][0]));
                    if (!split(ROWS[i][0]).isEmpty()) r.put("split", split(ROWS[i][0])).put("split_note", splitNote(ROWS[i][0]));
                    rows.put(r);
                }
                k.put("rows", rows);
            }
            if (k == null) k = new JSONObject().put("k", g).put("v", "");
            fresh.put(k);
        }
        header.put("kpis", fresh);
        header.put("kpis_where", WHERE);
        account.put("updated", now);
    }

    static String fmt(long v) {
        String s = Long.toString(v);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && (s.length() - i) % 3 == 0) b.append(' ');
            b.append(s.charAt(i));
        }
        return b.toString();
    }

    /** Строки кадра → профиль. @return запись журнала («Подробности мощи: …») или null, если ничего не подтверждено. */
    static String store(ProfileDb db, final List<Item> items, final long now) {
        if (items == null || items.isEmpty()) return null;
        return db.editRoot(root -> {
            java.util.Map<String, String> was = kpiSigs(root);
            List<String> done = apply(root, items, now);
            // отчёт 1.0.73 (17.12): окно читается на каждом кадре (до прокрутки, после неё, перед закрытием) — в журнал
            // только части, у которых значения изменились, а не одни и те же «Солдат, Здание, Технология, Ворон» 3 раза
            java.util.Map<String, String> now2 = kpiSigs(root);
            List<String> changed = new ArrayList<String>();
            for (String g : done) if (!java.util.Objects.equals(was.get(g), now2.get(g))) changed.add(g);
            if (changed.isEmpty()) return null;
            StringBuilder b = new StringBuilder("Подробности мощи: ");
            for (int i = 0; i < changed.size(); i++) { if (i > 0) b.append(", "); b.append(changed.get(i)); }
            return b.toString();
        });
    }

    /** Часть → «значение|строки» принятых KPI (без времени) — для сравнения до и после записи. */
    private static java.util.Map<String, String> kpiSigs(JSONObject root) {
        java.util.Map<String, String> m = new java.util.HashMap<String, String>();
        JSONObject account = root.optJSONObject("account"), header = account == null ? null : account.optJSONObject("header");
        JSONArray kpis = header == null ? null : header.optJSONArray("kpis");
        if (kpis != null) for (int i = 0; i < kpis.length(); i++) {
            JSONObject k = kpis.optJSONObject(i);
            if (k == null) continue;
            JSONArray rows = k.optJSONArray("rows");
            StringBuilder b = new StringBuilder(k.optString("v"));
            if (rows != null) for (int j = 0; j < rows.length(); j++) {
                JSONObject r = rows.optJSONObject(j);
                if (r != null) b.append('|').append(r.optString("k")).append('=').append(r.optString("v"));
            }
            m.put(k.optString("k"), b.toString());
        }
        return m;
    }

    /** Ответ моста getAccountObservations() (то же правило, что ProfileDb.accountObservationsJson). */
    static String observationsJson(JSONObject root) {
        JSONObject account = root == null ? null : root.optJSONObject("account");
        if (account == null || account.optInt("schema", 0) != 1) return "null";
        JSONObject header = account.optJSONObject("header");
        JSONArray kpis = header == null ? null : header.optJSONArray("kpis");
        if (kpis == null || kpis.length() == 0) return "null";
        return account.toString();
    }

    /** Для журнала: что прочитано на кадре. */
    static String describe(List<Item> items) {
        StringBuilder b = new StringBuilder();
        Iterator<Item> it = items.iterator();
        while (it.hasNext()) { b.append(it.next()); if (it.hasNext()) b.append('\n'); }
        return b.toString();
    }
}
