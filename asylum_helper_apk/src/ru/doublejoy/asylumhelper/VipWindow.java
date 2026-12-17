package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Окно VIP (корона под аватаром → «VIP»; видео игрока 17.12, телефон 720×1552). Сверху вниз, от стрелки «←» (ay):
 * корона с лентой «VIP11» (белое на красном, ay+178…231), строка серии входов, полоса очков «547,750/550,000»
 * (белое с обводкой на жёлтом, ay+330…349), заголовок «Бонусы VIP 11» (жёлтый, ay+429…457), строки бонусов
 * (подпись — тёмная, значение — зелёное «45%», шаг 53,5), «Ежедневный бесплатный набор» с кнопкой «Забрать» или
 * таймером, «Акция VIP» с ценой и внизу синяя кнопка — «Осталось VIP-времени» («44d 13:04:53») или «Активировать».
 *
 * Помощник в окне ничего не нажимает, кроме «←»: «Забрать», сундук очков, «+», корзина, цена «Акции»,
 * «Активировать» и стрелки ‹ › бонусов не трогаются.
 *
 * Окно грузится не сразу (видео: ≈1 с строки бонусов появляются по одной, а нижняя кнопка показывает
 * «Активировать», пока не придёт время VIP) — читать после паузы и принимать, только когда два кадра подряд
 * согласны ({@link #agree}).
 *
 * Уровень принимается при согласии двух независимых источников из трёх: цифры ленты, цифры заголовка и значения
 * бонусов по таблице игры (VipBadge.SHARE: значения 45% и 15% вместе бывают только у VIP 11).
 */
final class VipWindow {
    private VipWindow() {}

    static final float ROW_PITCH = 53.5f;

    static final class Read {
        /** Кадр — окно VIP (лента короны и полоса очков на месте). */
        boolean window;
        int level = -1, ribbon = -1, title = -1, rowsLevel = -1;
        long points = -1, next = -1;
        /** Осталось VIP-времени, с; -1 — не прочитано. */
        long leftS = -1;
        /** «Активировать» на нижней кнопке (VIP не активен — или окно ещё грузится). */
        boolean activate;
        /** Кнопка ежедневного набора оранжевая («Забрать») — набор не забран. */
        boolean packReady;
        /** Видимые значения бонусов сверху вниз («45%», …) — без подписей. */
        final List<String> vals = new ArrayList<>();
        final StringBuilder why = new StringBuilder();
        boolean ok() { return level >= 0; }
        JSONObject json() throws JSONException {
            JSONObject o = new JSONObject().put("level", level);
            if (points >= 0 && next > 0) o.put("points", points).put("next", next);
            if (leftS >= 0) o.put("left_s", leftS).put("active", true);
            else if (activate) o.put("active", false);
            o.put("pack_ready", packReady);
            if (!vals.isEmpty()) o.put("bonus_vals", new org.json.JSONArray(vals));
            return o;
        }
        @Override public String toString() {
            return String.format(Locale.ROOT, "VIP %d (лента %d, заголовок %d, бонусы %d) очки %d/%d осталось %s%s набор %s %s | %s",
                level, ribbon, title, rowsLevel, points, next, leftS >= 0 ? left(leftS) : "?", activate ? " «Активировать»" : "",
                packReady ? "не забран" : "-", vals, why);
        }
    }

    /** Все значения (сотые) есть в столбце уровня L таблицы VipBadge.SHARE. */
    static boolean hasAll(int L, List<Integer> vals) {
        for (int v : vals) {
            boolean f = false;
            for (int[] row : VipBadge.SHARE) f |= row[L] == v;
            if (!f) return false;
        }
        return true;
    }

    static String left(long s) { return String.format(Locale.ROOT, "%dd %02d:%02d:%02d", s / 86400, s / 3600 % 24, s / 60 % 60, s % 60); }

    private static boolean red(int c) { int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; return r >= 150 && r - g >= 70 && r - b >= 50; }
    private static boolean white(int c) { int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; return r >= 205 && g >= 205 && b >= 205; }
    private static boolean gold(int c) { int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; return r >= 200 && g >= 145 && b <= g - 55 && r >= g; }
    private static boolean yellowBar(int c) { int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; return r >= 215 && g >= 150 && b <= 120 && r - b >= 110; }
    private static boolean btnBlue(int c) { int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; return b >= 200 && b - r >= 110 && g >= 110 && g <= 180; }
    private static boolean orange(int c) { int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; return r >= 220 && g >= 140 && g <= 205 && b <= 90; }

    interface Ink { boolean on(int c); }

    static DigitOcr.Mask mask(int[] px, int w, int h, int x0, int y0, int x1, int y1, Ink ink) {
        x0 = Math.max(0, x0); y0 = Math.max(0, y0); x1 = Math.min(w, x1); y1 = Math.min(h, y1);
        DigitOcr.Mask m = new DigitOcr.Mask(Math.max(0, x1 - x0), Math.max(0, y1 - y0));
        for (int x = 0; x < m.w; x++) for (int y = 0; y < m.h; y++) m.p[x * m.h + y] = ink.on(px[(y0 + y) * w + x0 + x]);
        return m;
    }

    /** Глифы ≥ 0,75 самого высокого; слишком широкие (склейка двух цифр) режутся по самому тонкому столбцу. */
    static List<DigitOcr.Glyph> glyphs(DigitOcr.Mask m) {
        List<DigitOcr.Glyph> out = new ArrayList<>();
        for (DigitOcr.Glyph g : LordReader.columns(m)) {
            if (g.w() > g.h() * 1.15f) {
                int best = -1, bi = Integer.MAX_VALUE;
                for (int x = g.x0 + g.w() / 3; x <= g.x1 - g.w() / 3; x++) {
                    int n = 0; for (int y = g.y0; y < g.y1; y++) if (m.get(x, y)) n++;
                    if (n < bi) { bi = n; best = x; }
                }
                if (best > 0) { out.add(new DigitOcr.Glyph(g.x0, best, g.y0, g.y1)); out.add(new DigitOcr.Glyph(best + 1, g.x1, g.y0, g.y1)); continue; }
            }
            out.add(g);
        }
        return out;
    }

    /** Число справа: цифры с правого края до первого глифа-не-цифры (лента «VIP11», заголовок «Бонусы VIP 11»). */
    static int tailNumber(DigitOcr.Mask m, StringBuilder d) {
        List<DigitOcr.Glyph> gs = glyphs(m);
        StringBuilder sb = new StringBuilder();
        for (int i = gs.size() - 1; i >= 0; i--) {
            float[] v = LordReader.digit(m, gs.get(i));
            if (v == null) break;
            sb.insert(0, (char) ('0' + (int) v[0]));
        }
        if (d != null) d.append(sb.length() == 0 ? "-" : sb.toString()).append('/').append(gs.size());
        if (sb.length() == 0 || sb.length() > 2 || sb.length() == gs.size()) return -1; // одни цифры — это не «VIP N»
        int v = Integer.parseInt(sb.toString());
        return v <= VipBadge.MAX_LEVEL ? v : -1;
    }

    /** Признаки окна VIP: красная лента короны и жёлтая полоса очков под ней. */
    static boolean looks(int[] px, int w, int h, float[] arrow) {
        if (arrow == null) return false;
        float k = w / 720f; int ay = Math.round(arrow[1]);
        int rd = 0, rn = 0, yb = 0, yn = 0;
        for (int y = ay + Math.round(185 * k); y < Math.min(h, ay + Math.round(228 * k)); y += 2)
            for (int x = Math.round(300 * k); x < Math.round(420 * k); x += 2) { rn++; if (red(px[y * w + x])) rd++; }
        for (int y = ay + Math.round(326 * k); y < Math.min(h, ay + Math.round(353 * k)); y += 2)
            for (int x = Math.round(45 * k); x < Math.round(160 * k); x += 2) { yn++; if (yellowBar(px[y * w + x])) yb++; }
        return rn > 0 && yn > 0 && rd * 10 >= rn * 3 && yb * 10 >= yn * 4;
    }

    static Read read(Bitmap bm, int[] px, float[] arrow, RuTextOcrCnn ocr) {
        Read r = new Read();
        int w = bm.getWidth(), h = bm.getHeight();
        if (!looks(px, w, h, arrow)) { r.why.append("не окно VIP"); return r; }
        r.window = true;
        float k = w / 720f; int ay = Math.round(arrow[1]);
        // лента «VIP11»
        StringBuilder d = new StringBuilder();
        r.ribbon = tailNumber(mask(px, w, h, Math.round(280 * k), ay + Math.round(188 * k), Math.round(440 * k), ay + Math.round(226 * k), VipWindow::white), d);
        r.why.append("лента ").append(d);
        // заголовок «Бонусы VIP 11»: жёлтые строки в полосе ay+400…500
        int tTop = -1, tBot = -1;
        for (int y = ay + Math.round(400 * k); y < Math.min(h, ay + Math.round(500 * k)); y++) {
            int n = 0; for (int x = Math.round(230 * k); x < Math.round(490 * k); x++) if (gold(px[y * w + x])) n++;
            if (n >= 5 * k) { if (tTop < 0) tTop = y; tBot = y; }
        }
        if (tTop >= 0) {
            d.setLength(0);
            r.title = tailNumber(mask(px, w, h, Math.round(230 * k), tTop - 2, Math.round(495 * k), tBot + 3, VipWindow::gold), d);
            r.why.append(" заголовок ").append(d);
        }
        // строки бонусов: значение — зелёное «N%», подпись — по закрытому списку
        int base = tBot >= 0 ? tBot + Math.round(55 * k) : ay + Math.round(512 * k);
        List<Integer> vals = new ArrayList<>(); // сотые процента
        for (int i = 0; i < 8; i++) {
            int cy = base + Math.round(i * ROW_PITCH * k);
            if (cy + 15 * k >= h) break;
            int gn = 0;
            for (int y = cy - Math.round(10 * k); y <= cy + Math.round(10 * k); y++) for (int x = Math.round(585 * k); x < Math.round(675 * k); x++) {
                int c = px[y * w + x], rr = (c >> 16) & 255, gg = (c >> 8) & 255, bb = c & 255;
                if (gg >= 110 && gg - rr >= 50 && gg - bb >= 40) gn++;
            }
            if (gn < 25 * k) break;
            RuTextOcrCnn.OcrLine v = ocr.readBoxInverted(bm, 585 * k / w, (cy - 15 * k) / h, 672 * k / w, (cy + 15 * k) / h);
            String vs = v.rawText == null ? "" : v.rawText.trim().replace(',', '.');
            if (!vs.matches("\\d{1,3}(\\.\\d{1,2})?%?") || v.confidence < 0.85f) { r.why.append(" ряд").append(i).append(" «").append(vs).append('»'); continue; }
            if (!vs.endsWith("%")) vs += "%"; // знак «%» модель иногда теряет, значение — проценты всегда
            r.vals.add(vs);
            vals.add(Math.round(Float.parseFloat(vs.substring(0, vs.length() - 1)) * 100));
        }
        // уровень по бонусам: подписи модель в этом шрифте не читает, поэтому — единственный уровень, у которого в
        // таблице игры есть все видимые значения (VIP 10: стройка 40%, исследования 13% — 45% и 15% там нет)
        if (vals.size() >= 3) {
            int found = -1, cnt = 0;
            for (int L = 1; L <= VipBadge.MAX_LEVEL; L++) if (hasAll(L, vals)) { found = L; cnt++; }
            if (cnt == 1) r.rowsLevel = found;
            else r.why.append(" бонусы: уровней ").append(cnt);
        }
        int[] src = {r.ribbon, r.title, r.rowsLevel};
        for (int i = 0; i < 3 && r.level < 0; i++) for (int j = i + 1; j < 3; j++) if (src[i] >= 0 && src[i] == src[j]) { r.level = src[i]; break; }
        boolean contra = r.level >= 0 && !vals.isEmpty() && !hasAll(r.level, vals);
        for (int s : src) contra |= s >= 0 && r.level >= 0 && s != r.level;
        if (contra) { r.why.append(" источники спорят"); r.level = -1; }
        // очки «547,750/550,000»
        points(r, px, w, h, Math.round(120 * k), ay + Math.round(324 * k), Math.round(430 * k), ay + Math.round(356 * k));
        // ежедневный набор: оранжевая «Забрать» справа от предметов
        if (tBot >= 0) {
            int on = 0, all = 0;
            for (int y = tBot + Math.round(495 * k); y < Math.min(h, tBot + Math.round(540 * k)); y += 2)
                for (int x = Math.round(490 * k); x < Math.round(650 * k); x += 3) { all++; if (orange(px[y * w + x])) on++; }
            r.packReady = all > 0 && on * 10 >= all * 4;
        }
        timer(r, bm, px, w, h, k, ocr);
        return r;
    }

    private static void points(Read r, int[] px, int w, int h, int x0, int y0, int x1, int y1) {
        DigitOcr.Mask m = mask(px, w, h, x0, y0, x1, y1, VipWindow::white);
        List<DigitOcr.Glyph> gs = glyphs(m);
        StringBuilder a = new StringBuilder(), b = new StringBuilder(); boolean sl = false;
        for (DigitOcr.Glyph g : gs) {
            float[] v = LordReader.digit(m, g);
            if (v != null) (sl ? b : a).append((char) ('0' + (int) v[0]));
            else if (!sl && LordReader.slash(m, g)) sl = true;
            else { r.why.append(" очки: глиф не цифра"); return; }
        }
        r.why.append(" очки ").append(a).append('/').append(b);
        if (!sl || a.length() == 0 || b.length() < 3 || a.length() > 9 || b.length() > 9) return;
        long p = Long.parseLong(a.toString()), n = Long.parseLong(b.toString());
        if (p <= n && n % 10 == 0) { r.points = p; r.next = n; }
    }

    /** Нижняя синяя кнопка: «44d 13:04:53» (осталось VIP-времени) или «Активировать». */
    private static void timer(Read r, Bitmap bm, int[] px, int w, int h, float k, RuTextOcrCnn ocr) {
        int bot = -1, top = -1, gapRows = 0;
        for (int y = h - 1; y >= h * 3 / 4; y--) {
            int n = 0; for (int x = Math.round(250 * k); x < Math.round(470 * k); x += 2) if (btnBlue(px[y * w + x])) n++;
            if (n >= 40 * k) { if (bot < 0) bot = y; top = y; gapRows = 0; }
            else if (bot >= 0 && ++gapRows > 40 * k) break;
        }
        if (bot < 0 || bot - top < 40 * k) { r.why.append(" кнопки времени нет"); return; }
        int x0 = Math.round(200 * k), x1 = Math.round(520 * k);
        DigitOcr.Mask m = mask(px, w, h, x0, top + Math.round(8 * k), x1, bot - Math.round(6 * k), VipWindow::white);
        List<DigitOcr.Glyph> gs = glyphs(m);
        StringBuilder days = new StringBuilder(), hms = new StringBuilder(); boolean dSeen = false; int bad = 0;
        for (DigitOcr.Glyph g : gs) {
            float[] v = LordReader.digit(m, g);
            if (v != null) (dSeen ? hms : days).append((char) ('0' + (int) v[0]));
            else if (!dSeen && days.length() > 0) dSeen = true; // «d»
            else bad++;
        }
        if (!dSeen && bad == 0 && days.length() == 6) { hms.append(days); days.setLength(0); dSeen = true; }
        if (bad == 0 && dSeen && hms.length() == 6 && days.length() <= 3) {
            int hh = Integer.parseInt(hms.substring(0, 2)), mm = Integer.parseInt(hms.substring(2, 4)), ss = Integer.parseInt(hms.substring(4));
            if (hh < 24 && mm < 60 && ss < 60) { r.leftS = (days.length() == 0 ? 0 : Long.parseLong(days.toString())) * 86400 + hh * 3600 + mm * 60 + ss; return; }
        }
        RuTextOcrCnn.OcrLine l = ocr.readBox(bm, x0 / (float) w, (top + 8 * k) / h, x1 / (float) w, (bot - 6 * k) / h);
        String t = l.rawText == null ? "" : l.rawText;
        if (TextMatch.plausible(t, "Активировать")) r.activate = true;
        r.why.append(" кнопка ").append(days).append('d').append(hms).append(" плохих ").append(bad).append(" «").append(t).append('»');
    }

    static final long DAY_MS = 86_400_000L;

    /**
     * Зачем открывать окно VIP, когда значок города прочитан (level): в базе нет чтения окна, уровень другой или
     * время VIP по базе кончается (меньше суток) / кончилось; null — незачем (значок и база согласны).
     */
    static String whyOpen(JSONObject prev, int level, long now) {
        if (prev == null || !prev.has("window_ms")) return "окна в базе ещё нет";
        if (prev.optInt("level", -1) != level) return "уровень сменился";
        if (!prev.optBoolean("active", true)) return "VIP был не активен";
        long until = prev.optLong("until_ms", -1);
        if (until < 0) return "времени VIP в базе нет";
        if (until - now < DAY_MS) return "время VIP по базе кончается";
        return null;
    }

    /** Действует ли VIP по базе (account_route.vip): окно показало «Активировать» или время по базе вышло — нет. */
    static boolean active(JSONObject v, long now) {
        if (v == null) return false;
        if (!v.optBoolean("active", true)) return false;
        long until = v.optLong("until_ms", -1);
        return until < 0 || until > now;
    }

    /** Два кадра подряд: один уровень и очки, время VIP убывает (разница ≤ 10 с) или «Активировать» на обоих. */
    static boolean agree(Read a, Read b) {
        if (a == null || b == null || !a.ok() || a.level != b.level || a.points != b.points || a.next != b.next) return false;
        if (a.leftS >= 0 && b.leftS >= 0) return a.leftS >= b.leftS && a.leftS - b.leftS <= 10;
        return a.activate && b.activate;
    }
}
