package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Числа из окон маршрута «Обхода города» прямо в APK (16.12, игрок: «в чём проблема уже сейчас обучать модель разбирать
 * данные, снимки есть у тебя»). Раньше их читал только ассистент по снимкам; теперь Помощник сам пишет в профиль:
 * <ul>
 * <li>профиль командира («Данные доктора», светлое окно с крестиком): мощь, убийства, лайки, сервер;</li>
 * <li>статуи Храма: уровень, мощь, лидерство, здоровье, атака, защита героев класса;</li>
 * <li>Зал чести: уровни наставников на вкладке (9 мест, пустое место — null);</li>
 * <li>«Список выживших» → «Обзор»: общая мощь выживших, «Всего», UR, SSR (дроби вида 362/383).</li>
 * </ul>
 * Два распознавателя, что уже есть в APK: шаблонные цифры {@link DigitOcr} (белые цифры) и CTC-модель {@link RuTextOcrCnn}.
 * Где читают оба (статуи), значение принимается только при совпадении; где один — строгий порог уверенности и
 * правдоподобный формат. Сомнительное значение не пишется вовсе (снимок остаётся, его разберёт ассистент).
 * Координаты — в единицах ширины 720 от стрелки «←» или крестика окна (окна масштабируются по ширине).
 * Проверено на кадрах видео игрока 14.12 (scripts/fixtures/route_phone14, profile_phone14): HelperScriptTest.
 */
final class RouteReader {
    private RouteReader() {}

    static final float WHITE_MAX_REJECT = 22f;   // DigitOcr: на видео 14.12 свои цифры ≤ 15,3, пустые места 39,7
    static final float CNN_MIN_CONF = 0.95f;     // RuTextOcrCnn: верные числа профиля/выживших 0,97–1,0

    // ---------- статуи Храма ----------

    static final String[] STATUE_KEYS = {"warrior", "ranger", "warlock"};
    static final String[] STATUE_ROWS = {"power", "lead", "hp", "atk", "def"};

    /** Какая статуя (по заголовку): warrior/ranger/warlock или null. */
    static String statueKind(int[] px, int w, int h, float[] arrow) {
        if (arrow == null) return null;
        float[] an = HelperScript.arrowTitleAnchor(arrow, w);
        String[] t = {HelperScript.T_STATUE_W, HelperScript.T_STATUE_R, HelperScript.T_STATUE_C};
        int best = -1; double bs = HelperScript.TITLE_MIN;
        for (int i = 0; i < 3; i++) {
            double s = HelperScript.titleScore(px, w, h, an[0], an[1], t[i]);
            if (s >= bs) { bs = s; best = i; }
        }
        return best < 0 ? null : STATUE_KEYS[best];
    }

    /**
     * Окно статуи: строки белых чисел в правой колонке блока «Данные здания» (Мощь, Лидерство, Здоровье, Атака, Защита)
     * и уровень «ур.N» в заголовке блока над ними. null — не прочитано уверенно.
     */
    static JSONObject statue(Bitmap bm, int[] px, float[] arrow, RuTextOcrCnn ocr) throws JSONException {
        int w = bm.getWidth(), h = bm.getHeight();
        String kind = statueKind(px, w, h, arrow);
        if (kind == null) return null;
        float k = w / 720f;
        int cx0 = Math.round(540 * k), cx1 = Math.round(700 * k);
        List<int[]> rows = whiteRows(px, w, h, cx0, cx1, Math.round(h * 0.5f), Math.round(h * 0.97f), k);
        // выше блока бывают белые не-цифры: шеврон «›» следующей статуи (BlueStacks 720×1280, y ≈ 640, отчёт 1.0.69) —
        // ведущие полосы, которые шаблоны цифр не узнают, пропускаются; дальше пять строк подряд, как раньше
        while (!rows.isEmpty()) {
            int[] r = rows.get(0); float[] rej = new float[1];
            String d = DigitOcr.read(bm, cx0 / (float) w, (r[0] - 5 * k) / h, cx1 / (float) w, (r[1] + 5 * k) / h, 1, rej);
            if (!d.isEmpty() && rej[0] <= WHITE_MAX_REJECT) break;
            rows.remove(0);
        }
        if (rows.size() < 5) return null;
        JSONObject o = new JSONObject().put("statue", kind);
        for (int i = 0; i < 5; i++) {
            int[] r = rows.get(i);
            float y0 = (r[0] - 5 * k) / h, y1 = (r[1] + 5 * k) / h;
            float[] rej = new float[1];
            String d = DigitOcr.read(bm, cx0 / (float) w, y0, cx1 / (float) w, y1, 1, rej);
            if (d.isEmpty() || rej[0] > WHITE_MAX_REJECT) return null;
            if (ocr != null) { // второе мнение: CTC-модель на той же строке (запятые разрядов отбрасываются)
                RuTextOcrCnn.OcrLine l = ocr.readBox(bm, cx0 / (float) w, y0, cx1 / (float) w, y1);
                if (!d.equals(l.rawText.replace(",", "").replace(" ", ""))) return null;
            }
            o.put(STATUE_ROWS[i], Long.parseLong(d));
        }
        // уровень: «ур.30» оранжевым в заголовке блока, ≈ 64 px выше строки «Мощь»
        if (ocr != null) {
            int rc = (rows.get(0)[0] + rows.get(0)[1]) / 2;
            float y0 = (rc - 82 * k) / h, y1 = (rc - 46 * k) / h;
            RuTextOcrCnn.OcrLine l = ocr.readBox(bm, 420 * k / w, y0, 540 * k / w, y1);
            Matcher m = Pattern.compile("р\\.?\\s*(\\d{1,2})$").matcher(l.rawText.trim());
            if (l.confidence >= 0.9f && m.find()) o.put("level", Integer.parseInt(m.group(1)));
        }
        // Отчёт 1.0.70 (BlueStacks): «ур.30» на телефоне игрока не прошёл порог модели (на снимках 0,94–0,95) — уровень
        // не записался. Числа блока читаются двумя распознавателями; если они в точности как у последнего уровня
        // (таблица игры), уровень — максимальный.
        if (!o.has("level") && statueStatsMax(o)) o.put("level", STATUE_MAX_LEVEL);
        return o;
    }

    /**
     * Последний уровень статуй: таблицы клиента v1.0.124 (здания 5044/5045/5046) кончаются на 504430/504530/504630; числа
     * ур. 30 — ЗНАНИЯ/06 «Бонус зданий»: лидерство 100, здоровье 151 500, атака 723, защита 723 (одинаково у трёх статуй).
     */
    static final int STATUE_MAX_LEVEL = 30;
    static final long[] STATUE_MAX_STATS = {100, 151500, 723, 723}; // lead, hp, atk, def
    /** Храм на максимуме не перепроверяется чаще раза в неделю (вдруг обновление игры добавит уровни). */
    static final long TEMPLE_RECHECK_MS = 7L * 24 * 3600 * 1000;

    /** Лидерство, здоровье, атака и защита в точности как у статуи последнего уровня. */
    static boolean statueStatsMax(JSONObject s) {
        String[] k = {"lead", "hp", "atk", "def"};
        for (int i = 0; i < k.length; i++) if (s == null || s.optLong(k[i], -1) != STATUE_MAX_STATS[i]) return false;
        return true;
    }

    /**
     * Игрок 16.12: «Заходить нужно, если помощник при обходе города у себя в базе это отразил, и при следующем проходе
     * проверял: если храмы все максимум — не заходить». true — в профиле (account_route) все три статуи на последнем
     * уровне и прочитаны не раньше недели назад; тогда Храм пропускается. Нет записи, уровень ниже, сомнение — заходить.
     */
    static boolean templeAllMax(JSONObject route, long now) {
        JSONObject st = route == null ? null : route.optJSONObject("statues");
        if (st == null) return false;
        for (String key : STATUE_KEYS) {
            JSONObject s = st.optJSONObject(key);
            if (s == null) return false;
            boolean max = s.has("level") ? s.optInt("level", 0) >= STATUE_MAX_LEVEL : statueStatsMax(s);
            long t = s.optLong("t", 0);
            if (!max || t <= 0 || t > now || now - t > TEMPLE_RECHECK_MS) return false;
        }
        return true;
    }

    /** Полосы строк белого текста в колонке x0..x1 (начало и конец по y), сверху вниз. */
    static List<int[]> whiteRows(int[] px, int w, int h, int x0, int x1, int ya, int yb, float k) {
        List<int[]> out = new ArrayList<>();
        int start = -1, gap = 0, minH = Math.round(12 * k), maxH = Math.round(40 * k);
        for (int y = Math.max(0, ya); y <= Math.min(h, yb); y++) {
            int ink = 0;
            if (y < Math.min(h, yb)) for (int x = Math.max(0, x0); x < Math.min(w, x1); x++) {
                int c = px[y * w + x], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                if (r >= 185 && g >= 185 && b >= 185 && Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) <= 45) ink++;
            }
            if (ink >= 2) { if (start < 0) start = y; gap = 0; }
            else if (start >= 0 && ++gap > 2) {
                int end = y - gap + 1, hh = end - start;
                if (hh >= minH && hh <= maxH) out.add(new int[]{start, end});
                start = -1; gap = 0;
            }
        }
        return out;
    }

    // ---------- Зал чести ----------

    /** 3 × 3 места наставников: центры чисел от стрелки «←» (единицы 720). */
    static final float[] MENTOR_X = {140, 360, 580}, MENTOR_DY = {406, 788, 1168};

    /** Уровни наставников вкладки, по строкам слева направо; null — место пустое или не прочитано. null целиком — окна нет. */
    static Integer[] mentors(Bitmap bm, float[] arrow) {
        if (arrow == null) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        Integer[] out = new Integer[9];
        int seen = 0;
        for (int r = 0; r < 3; r++) for (int c = 0; c < 3; c++) {
            float cy = arrow[1] + MENTOR_DY[r] * k, cx = MENTOR_X[c] * k;
            if (cy + 18 * k >= h) continue;
            float[] rej = new float[1];
            String d = DigitOcr.read(bm, (cx - 40 * k) / w, (cy - 16 * k) / h, (cx + 40 * k) / w, (cy + 16 * k) / h, 1, rej);
            if (d.isEmpty() || d.length() > 3 || rej[0] > WHITE_MAX_REJECT) continue;
            int v = Integer.parseInt(d);
            if (v < 1 || v > 300) continue;
            out[r * 3 + c] = v; seen++;
        }
        return seen == 0 ? null : out;
    }

    // ---------- «Список выживших» → «Обзор» ----------

    /** Общая мощь выживших и дроби «Всего», UR, SSR. null — не прочитано (другая вкладка). */
    static JSONObject survivors(Bitmap bm, float[] arrow, RuTextOcrCnn ocr) throws JSONException {
        if (arrow == null) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        JSONObject o = new JSONObject();
        if (ocr != null) { // тёмные цифры на золотой ленте
            float cy = arrow[1] + 414 * k;
            float x0 = 455 * k / w, y0 = (cy - 18 * k) / h, x1 = 652 * k / w, y1 = (cy + 18 * k) / h;
            RuTextOcrCnn.OcrLine dg = ocr.readDigitsInverted(bm, x0, y0, x1, y1), full = ocr.readBoxInverted(bm, x0, y0, x1, y1);
            String d = digits(dg.rawText);
            // 1) цифровая и полная расшифровка (с запятыми разрядов) совпали — как в 1.0.69
            if (dg.confidence >= 0.88f && full.confidence >= 0.85f && d.matches("\\d{4,9}")
                    && full.rawText.trim().matches("\\d{1,3}(,\\d{3})+") && d.equals(digits(full.rawText))) o.put("power", Long.parseLong(d));
            else { // 2) BlueStacks (отчёт 1.0.69): модель неуверенна (0,84) — шаблоны тёмных цифр и модель в сдвинутой рамке
                String t = darkAgreed(bm, ocr, Math.round(455 * k), Math.round(652 * k), Math.round(cy - 18 * k), Math.round(cy + 18 * k), "\\d{4,9}", k);
                if (t != null) o.put("power", Long.parseLong(t));
            }
        }
        String[] keys = {"total", "ur", "ssr"};
        float[][] xs = {{70, 200}, {295, 425}, {530, 645}};
        float cy = arrow[1] + 554 * k;
        for (int i = 0; i < 3; i++) {
            int[] f = fraction(bm, xs[i][0] * k / w, (cy - 14 * k) / h, xs[i][1] * k / w, (cy + 14 * k) / h);
            if (f != null) o.put(keys[i], new JSONArray().put(f[0]).put(f[1]));
        }
        return o.length() == 0 ? null : o;
    }

    /**
     * Дробь «a/b» белыми цифрами: «/» — единственный глиф, не похожий ни на одну цифру (отказ выше порога), все
     * остальные уверенные. null — не дробь или сомнительно; a ≤ b.
     */
    static int[] fraction(Bitmap bm, float x0, float y0, float x1, float y1) {
        DigitOcr.Mask m = DigitOcr.band(bm, x0, y0, x1, y1, 1);
        List<DigitOcr.Glyph> gs = DigitOcr.digitGlyphs(m);
        if (gs.size() < 3 || gs.size() > 9) return null;
        StringBuilder sb = new StringBuilder();
        int slash = -1;
        for (int i = 0; i < gs.size(); i++) {
            float[] f = DigitOcr.feat(m, gs.get(i));
            float best = Float.MAX_VALUE; int bd = 0;
            for (int d = 0; d < 10; d++) { float v = DigitOcr.dist(f, DigitOcr.Tmpl.WHITE[d]); if (v < best) { best = v; bd = d; } }
            if (best > WHITE_MAX_REJECT) { if (slash >= 0) return null; slash = i; sb.append('/'); }
            else sb.append((char) ('0' + bd));
        }
        if (slash <= 0 || slash == gs.size() - 1) return null;
        String[] p = sb.toString().split("/");
        int a = Integer.parseInt(p[0]), b = Integer.parseInt(p[1]);
        return a <= b ? new int[]{a, b} : null;
    }

    // ---------- профиль командира ----------

    /**
     * «Данные доктора»: тёмные цифры на светлой панели. Мощь и убийства справа от значков, лайки под портретом,
     * сервер «#38». Признак окна — светлая панель под числами. null — не это окно или ничего уверенного.
     */
    static JSONObject profile(Bitmap bm, int[] px, float[] cross, RuTextOcrCnn ocr) throws JSONException {
        if (cross == null || ocr == null) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        float k = w / 720f;
        // сервер: рамка правее «#» (его модель читает как «8»: «838»)
        float[][] boxes = {{440, 81, 656, 115}, {470, 149, 656, 183}, {120, 341, 215, 379}, {560, 603, 604, 636}};
        String[] keys = {"power", "kills", "likes", "server"};
        String[] re = {"\\d{6,10}", "\\d{1,10}", "\\d{1,7}", "\\d{1,4}"};
        JSONObject o = new JSONObject();
        for (int i = 0; i < 4; i++) {
            float[] b = boxes[i];
            int X0 = Math.round(b[0] * k), Y0 = Math.round(cross[1] + b[1] * k), X1 = Math.round(b[2] * k), Y1 = Math.round(cross[1] + b[3] * k);
            if (X0 < 0 || Y0 < 0 || X1 > w || Y1 > h) return null;
            if (!lightPanel(px, w, X0, Y0, X1, Y1)) return null; // не профиль (тёмное окно, город)
            float fx0 = X0 / (float) w, fy0 = Y0 / (float) h, fx1 = X1 / (float) w, fy1 = Y1 / (float) h;
            String t = BoostReader.templateDigits(bm, X0, X1, Y0, Y1);
            String d;
            if (t != null && t.matches(re[i])) d = darkAgreed(bm, ocr, X0, X1, Y0, Y1, re[i], k); // шаблоны прочитали — нужна модель с тем же
            else d = agreed(re[i], ocr.readDigitsInverted(bm, fx0, fy0, fx1, fy1), ocr.readBox(bm, fx0, fy0, fx1, fy1)); // «#38»: шаблоны «#» не знают
            if (d != null) o.put(keys[i], Long.parseLong(d));
        }
        return o.length() == 0 ? null : o;
    }

    static String digits(String s) { return s.replace(",", "").replace(" ", "").trim(); }

    /** Сдвиги рамки для модели (единицы 720): число на BlueStacks сидит на 3–6 px ниже, чем на телефоне (отчёт 1.0.69). */
    static final int[] DARK_DY = {0, 3, 6, -3};
    static final float DARK_MIN_CONF = 0.9f;

    /**
     * Тёмное число на светлой панели двумя независимыми способами, как значения «Усиления» ({@link BoostReader#agreedValue}):
     * шаблоны тёмных цифр {@link BoostReader#templateDigits} в рамке и модель «только цифры» в той же рамке или сдвинутой
     * по y на {@link #DARK_DY}. Значение — цифры шаблонов, если модель хотя бы в одной рамке уверенно (≥ 0,9) дала те же.
     * Модель одна ошибается уверенно (на BlueStacks лайки «369» вместо 3008), шаблоны одни — тоже не проверка. null — нет согласия.
     */
    static String darkAgreed(Bitmap bm, RuTextOcrCnn ocr, int x0, int x1, int y0, int y1, String format, float k) {
        String t = BoostReader.templateDigits(bm, x0, x1, y0, y1);
        if (t == null || !t.matches(format)) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        for (int dy : DARK_DY) {
            int a = Math.round(y0 + dy * k), b = Math.round(y1 + dy * k);
            if (a < 0 || b > h) continue;
            RuTextOcrCnn.OcrLine l = ocr.readDigitsInverted(bm, Math.max(0, x0) / (float) w, a / (float) h, Math.min(w, x1) / (float) w, b / (float) h);
            if (l.confidence >= DARK_MIN_CONF && t.equals(digits(l.rawText))) return t;
        }
        return null;
    }

    /**
     * Ответы разных режимов чтения: в расчёт идут уверенные (≥ {@link #CNN_MIN_CONF}) и подходящие по формату; значение
     * принимается, если такой ответ есть и все такие ответы одинаковы. Иначе null (сомнительно — не пишем).
     */
    static String agreed(String format, RuTextOcrCnn.OcrLine... lines) {
        String v = null;
        for (RuTextOcrCnn.OcrLine l : lines) {
            String d = digits(l.rawText);
            if (l.confidence < CNN_MIN_CONF || !d.matches(format)) continue;
            if (v != null && !v.equals(d)) return null;
            v = d;
        }
        return v;
    }

    /** Больше половины пикселей рамки — светлые серые (панель профиля), не тёмное окно и не город. */
    static boolean lightPanel(int[] px, int w, int x0, int y0, int x1, int y1) {
        int light = 0, n = 0;
        for (int y = y0; y < y1; y += 2) for (int x = x0; x < x1; x += 2) {
            int c = px[y * w + x], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; n++;
            if (Math.min(r, Math.min(g, b)) >= 170 && Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) <= 40) light++;
        }
        return n > 0 && light * 2 > n;
    }

    // ---------- в профиль ----------

    /**
     * Запись в корень базы (ScriptRunner вызывает под ProfileDb.editRoot): root.account_route.{section}[.sub] = значения
     * + время. Возвращает строку журнала «Маршрут: …» или null, если значения те же. Последнее чтение — актуальное.
     */
    static String apply(JSONObject root, String section, String sub, JSONObject vals, long now) throws JSONException {
        JSONObject route = root.optJSONObject("account_route");
        if (route == null) { route = new JSONObject(); root.put("account_route", route); }
        JSONObject v = new JSONObject(vals.toString()).put("t", now);
        JSONObject prev;
        if (sub == null) { prev = route.optJSONObject(section); route.put(section, v); }
        else {
            JSONObject s = route.optJSONObject(section);
            if (s == null) { s = new JSONObject(); route.put(section, s); }
            prev = s.optJSONObject(sub); s.put(sub, v);
        }
        if (prev != null && sameValues(prev, vals)) return null; // то же, что было: журнал не засоряется
        String txt = vals.toString();
        if (txt.length() > 240 || vals.has("rows")) txt = "прочитано " + vals.optInt("read", vals.length()) + (vals.has("of") ? " из " + vals.optInt("of") : "")
            + (vals.has("parts") ? ", раскрыто " + vals.optInt("parts") : "");
        return "Маршрут: " + section + (sub == null ? "" : "/" + sub) + " " + txt;
    }

    /**
     * Дозапись: ключи поля field прошлого чтения prev, которых нет в новом v (плитка не попала в кадр), переносятся в
     * v — проценты веток и уровни реликвий только растут, прошлое значение — нижняя граница. Число перенесённых — и в
     * v."kept" (0 — ключа нет).
     */
    static int mergeKept(JSONObject prev, JSONObject v, String field) throws JSONException {
        JSONObject pf = prev == null ? null : prev.optJSONObject(field), nf = v.optJSONObject(field);
        int kept = 0;
        if (pf != null && nf != null) for (java.util.Iterator<String> it = pf.keys(); it.hasNext(); ) {
            String k = it.next();
            if (!nf.has(k)) { nf.put(k, pf.get(k)); kept++; }
        }
        v.remove("kept");
        if (kept > 0) v.put("kept", kept);
        return kept;
    }

    /** Те же ключи (кроме "t") и те же значения (org.json Android без JSONObject.similar). */
    static boolean sameValues(JSONObject a, JSONObject b) {
        int na = 0;
        for (java.util.Iterator<String> it = a.keys(); it.hasNext(); ) {
            String key = it.next();
            if ("t".equals(key)) continue;
            na++;
            if (!b.has(key) || !String.valueOf(a.opt(key)).equals(String.valueOf(b.opt(key)))) return false;
        }
        int nb = 0;
        for (java.util.Iterator<String> it = b.keys(); it.hasNext(); ) if (!"t".equals(it.next())) nb++;
        return na == nb;
    }

    static JSONObject mentorsJson(Integer[] m) throws JSONException {
        if (m == null) return null;
        JSONArray a = new JSONArray();
        for (Integer v : m) a.put(v == null ? JSONObject.NULL : v);
        return new JSONObject().put("levels", a);
    }
}
