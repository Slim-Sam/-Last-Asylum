package ru.doublejoy.asylumhelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Декларативный скрипт автопрохода (запрос 14.12: обход города; скрипты из GitHub без нового APK).
 *
 * Скрипт — ТОЛЬКО данные (JSON), не код: Помощник выполняет фиксированный набор безопасных шагов
 * (scene / wait / tap / swipe / pinch / shot / back / sweep / probe / profile), каждый с проверкой диапазонов.
 * Неизвестный шаг, поле вне диапазона, лишняя версия схемы или превышение бюджета жестов — отказ
 * целиком, а не «выполню, что понял». Класс чистый (только org.json), проверяется на JVM.
 */
final class HelperScript {
    /** Схема 2 (14.12) добавила шаг probe (разведка зданий); схема 1 по-прежнему читается. */
    /**
     * 3 (15.12) — новая разведка: тип здания по подписи и картинке, кольцо закрывается нажатием на пустое место.
     * Шаг probe — только в схеме 3: APK 1.0.66 знает схему 2, и его разведка собрала противоядия на телефоне; скрипт
     * схемы 3 он отклонит («обнови APK») и оставит встроенный обход без нажатий.
     */
    /**
     * 4 (15.12) — шаг profile: профиль командира в начале «Обхода города» (аватар → ник/альянс/сервер, общая мощь →
     * «Подробности мощи»). APK 1.0.67 знает схему 3 и такой скрипт отклонит, оставив встроенный v4.
     */
    static final int SCHEMA = 4;
    static final int MAX_BYTES = 64 * 1024;
    static final int MAX_STEPS = 60;
    /** Верхняя оценка числа жестов/снимков за прогон: защита от бесконечного обхода. */
    // 15.12: единый «Обход города» = профиль (≤ 39) + разведка 3 видов (≤ 3 × 97) + обход змейкой (≤ 230). Верхняя оценка, не счётчик.
    static final int MAX_ACTIONS = 700;
    static final String KEY_RE = "[a-z0-9_]{1,40}";
    static final String ID_RE = "[a-z0-9_]{1,40}";

    final String id, title, source;
    final int version;
    final JSONArray steps;
    final String json;

    private HelperScript(String id, String title, int version, JSONArray steps, String source, String json) {
        this.id = id; this.title = title; this.version = version; this.steps = steps; this.source = source; this.json = json;
    }

    /** Разбор и полная проверка; IllegalArgumentException с понятной причиной по-русски. */
    static HelperScript parse(String text, String source) {
        if (text == null) throw new IllegalArgumentException("пустой скрипт");
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) throw new IllegalArgumentException("скрипт больше 64 КБ");
        final JSONObject o;
        try { o = new JSONObject(text); } catch (Exception e) { throw new IllegalArgumentException("не JSON: " + e.getMessage()); }
        int schema = o.optInt("schema", -1);
        if (schema < 1 || schema > SCHEMA) throw new IllegalArgumentException("версия схемы " + o.opt("schema") + ", нужна 1…" + SCHEMA + " — обнови APK");
        String id = o.optString("id", "");
        if (!id.matches(ID_RE)) throw new IllegalArgumentException("id должен быть [a-z0-9_]");
        String title = o.optString("title", "").trim();
        if (title.isEmpty() || title.length() > 60) throw new IllegalArgumentException("нет названия (до 60 символов)");
        int version = o.optInt("version", 0);
        if (version < 1 || version > 100000) throw new IllegalArgumentException("version должен быть 1..100000");
        JSONArray steps = o.optJSONArray("steps");
        if (steps == null || steps.length() == 0) throw new IllegalArgumentException("нет шагов");
        if (steps.length() > MAX_STEPS) throw new IllegalArgumentException("шагов больше " + MAX_STEPS);
        int actions = 0;
        for (int i = 0; i < steps.length(); i++) {
            JSONObject st = steps.optJSONObject(i);
            if (st == null) throw new IllegalArgumentException("шаг " + (i + 1) + " не объект");
            if (schema < 3 && "probe".equals(st.optString("op"))) throw new IllegalArgumentException("шаг " + (i + 1) + ": probe — только в схеме 3 (старая разведка собирала ресурсы)");
            if (schema < 4 && "profile".equals(st.optString("op"))) throw new IllegalArgumentException("шаг " + (i + 1) + ": profile — только в схеме 4");
            try { actions += validateStep(st); }
            catch (IllegalArgumentException e) { throw new IllegalArgumentException("шаг " + (i + 1) + ": " + e.getMessage()); }
        }
        if (actions > MAX_ACTIONS) throw new IllegalArgumentException("слишком много действий (" + actions + " > " + MAX_ACTIONS + ")");
        return new HelperScript(id, title, version, steps, source == null ? "" : source, text);
    }

    /** Возвращает верхнюю оценку числа жестов/снимков шага. */
    static int validateStep(JSONObject st) {
        String op = st.optString("op", "");
        num(st, "wait", 0, 15000, 0);
        switch (op) {
            case "scene": {
                String want = st.optString("want", "");
                if (!"CITY".equals(want) && !"WORLD_MAP".equals(want)) throw new IllegalArgumentException("scene.want: CITY или WORLD_MAP");
                return 2 * (int) num(st, "tries", 1, 8, 5);
            }
            case "wait":
                if (!st.has("ms")) throw new IllegalArgumentException("wait.ms обязателен");
                num(st, "ms", 0, 15000, 0);
                return 0;
            case "tap":
                frac(st, "x", true); frac(st, "y", true);
                return 1;
            case "swipe":
                frac(st, "x0", true); frac(st, "y0", true); frac(st, "x1", true); frac(st, "y1", true);
                num(st, "ms", 100, 3000, 600); num(st, "hold", 0, 1000, 0);
                return 1;
            case "pinch": {
                String zoom = st.optString("zoom", "");
                if (!"out".equals(zoom) && !"in".equals(zoom)) throw new IllegalArgumentException("pinch.zoom: out (отдалить) или in (приблизить)");
                int times = (int) num(st, "times", 1, 20, 4);
                num(st, "ms", 200, 2500, 700);
                double from = num(st, "span_from", 0.05, 0.45, "out".equals(zoom) ? 0.34 : 0.06);
                double to = num(st, "span_to", 0.05, 0.45, "out".equals(zoom) ? 0.06 : 0.34);
                if ("out".equals(zoom) ? !(from > to + 0.05) : !(to > from + 0.05)) throw new IllegalArgumentException("pinch: пальцы должны сходиться (out) или расходиться (in)");
                bool(st, "until_static"); num(st, "static_diff", 0.5, 60, 4);
                return times * 2 + 1;
            }
            case "shot":
                key(st, true);
                return 1;
            case "back":
                return 1;
            case "probe": {
                // Разведка зданий: на каждое здание касание + кадр, до 2 нажатий на пустое место (+ кадр), до backs×(«Назад»
                // + кадр), «Назад» окна выхода (+ кадр), до 4 щипков отдаления (+ кадр), сдвиг камеры и кадр нового плана.
                key(st, true);
                if (st.optString("key").length() > 12) throw new IllegalArgumentException("probe.key: до 12 символов");
                int max = (int) num(st, "max", 1, 12, 6), backs = (int) num(st, "backs", 1, 4, 3);
                num(st, "close_diff", 0.5, 30, 4); num(st, "after", 0, 15000, 500);
                return 1 + max * (18 + 2 * backs);
            }
            case "profile": {
                // Профиль: аватар + кадр, мощь + кадр (+ повтор кадра), scrolls прокруток (жест + кадр),
                // до 6 закрытий (крестик/«Назад» + кадр) дважды.
                key(st, true);
                if (st.optString("key").length() > 12) throw new IllegalArgumentException("profile.key: до 12 символов");
                int scrolls = (int) num(st, "scrolls", 0, 8, 4);
                num(st, "after", 0, 15000, 500);
                if (st.has("wait") && st.optDouble("wait") < 800) throw new IllegalArgumentException("wait вне 800…15000");
                return 7 + 2 * scrolls + 2 * 2 * 6;
            }
            case "sweep": {
                key(st, true);
                int cols = (int) num(st, "cols", 1, 12, 4), rows = (int) num(st, "rows", 1, 15, 4);
                int corner = (int) num(st, "corner_swipes", 0, 15, 6);
                num(st, "step_x", 0.15, 0.6, 0.5); num(st, "step_y", 0.1, 0.5, 0.35);
                num(st, "ms", 200, 3000, 900); num(st, "hold", 0, 1000, 120);
                num(st, "edge_diff", 0.5, 60, 7); num(st, "edge_median", 0, 30, 2.5);
                bool(st, "until_edge"); bool(st, "save_edges"); bool(st, "cols_aspect");
                // Each cell: one move + one frame (+ an edge frame); the corner phase likewise.
                int c = st.optBoolean("cols_aspect", false) ? sweepCols(cols, 1, 1000) : cols;
                return (corner + 1) * 2 + c * rows * 3;
            }
            default:
                throw new IllegalArgumentException("неизвестный шаг «" + op + "»");
        }
    }

    private static double num(JSONObject st, String k, double lo, double hi, double def) {
        if (!st.has(k)) return def;
        Object v = st.opt(k);
        if (!(v instanceof Number)) throw new IllegalArgumentException(k + " должно быть числом");
        double d = ((Number) v).doubleValue();
        if (Double.isNaN(d) || d < lo || d > hi) throw new IllegalArgumentException(k + " вне " + fmt(lo) + "…" + fmt(hi));
        return d;
    }
    private static void frac(JSONObject st, String k, boolean required) {
        if (!st.has(k)) { if (required) throw new IllegalArgumentException(k + " обязателен"); return; }
        num(st, k, 0.02, 0.98, 0);
    }
    private static void bool(JSONObject st, String k) {
        if (st.has(k) && !(st.opt(k) instanceof Boolean)) throw new IllegalArgumentException(k + " должно быть true/false");
    }
    private static void key(JSONObject st, boolean required) {
        String k = st.optString("key", "");
        if (!k.matches(KEY_RE)) throw new IllegalArgumentException("key: [a-z0-9_], до 40 символов");
    }
    private static String fmt(double d) { return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d); }

    // ---------- геометрия (доли экрана → пиксели), чистые функции ----------

    /**
     * Два штриха щипка {x0,y0,x1,y1} в пикселях: пальцы по диагонали через центр экрана.
     * span — расстояние пальца от центра в долях ширины. zoom=out: пальцы сходятся (отдалить карту).
     */
    static float[][] pinchStrokes(float w, float h, double spanFrom, double spanTo) {
        float cx = w / 2f, cy = h / 2f;
        float d0 = (float) (spanFrom * w * 0.7071), d1 = (float) (spanTo * w * 0.7071);
        return new float[][]{
            {cx - d0, cy - d0, cx - d1, cy - d1},
            {cx + d0, cy + d0, cx + d1, cy + d1},
        };
    }

    /**
     * Проведение пальцем, чтобы ВИД сдвинулся в сторону dir (right/left/down/up/up_left):
     * чтобы увидеть то, что правее, палец ведём справа налево. Отрезок центрирован по экрану
     * и не доходит до боковых кнопок интерфейса (x 0,2–0,8, y 0,25–0,75 при допустимых шагах).
     */
    static float[] viewDrag(String dir, float w, float h, double stepX, double stepY) {
        float cx = w / 2f, cy = h / 2f, hx = (float) (stepX * w / 2), hy = (float) (stepY * h / 2);
        switch (dir) {
            case "right": return new float[]{cx + hx, cy, cx - hx, cy};
            case "left": return new float[]{cx - hx, cy, cx + hx, cy};
            case "down": return new float[]{cx, cy + hy, cx, cy - hy};
            case "up": return new float[]{cx, cy - hy, cx, cy + hy};
            case "up_left": return new float[]{cx - hx, cy - hy, cx + hx, cy + hy};
            default: throw new IllegalArgumentException(dir);
        }
    }

    /**
     * Колонки змейки с поправкой на форму экрана (15.12, телефон 720x1560). Отдалённый город игра масштабирует по
     * высоте экрана: на телефоне в кадр входит 591 px карты BlueStacks в ширину вместо 720, и проведение на ту же
     * долю ширины сдвигает камеру на ~400 px вместо ~510. Колонки рассчитаны на 16:9 (1280/720) — на более
     * вытянутом экране их больше: 6 → 8 при 720x1560. Множитель ограничен 1…1,6.
     */
    static int sweepCols(int cols, int w, int h) {
        if (cols <= 1 || w <= 0 || h <= 0) return Math.max(1, cols);
        double f = Math.max(1.0, Math.min(1.6, ((double) Math.max(w, h) / Math.min(w, h)) / (1280.0 / 720.0)));
        return Math.min(12, 1 + (int) Math.ceil((cols - 1) * f - 1e-6));
    }

    /** Порядок обхода без проверки краёв: змейка cols×rows, ходы между снимками. */
    static String[] snakeMoves(int cols, int rows) {
        String[] out = new String[Math.max(0, cols * rows - 1)];
        int n = 0;
        for (int r = 0; r < rows; r++) {
            for (int c = 1; c < cols; c++) out[n++] = (r % 2 == 0) ? "right" : "left";
            if (r + 1 < rows) out[n++] = "down";
        }
        return out;
    }

    /** Сетка средней яркости центральной области (без HUD по краям): GRID_W×GRID_H, 0..255. */
    static final int GRID_W = 24, GRID_H = 32;
    static int[] lumaGrid(int[] argb, int w, int h) {
        int x0 = Math.round(w * 0.18f), x1 = Math.round(w * 0.82f), y0 = Math.round(h * 0.22f), y1 = Math.round(h * 0.78f);
        long[] sum = new long[GRID_W * GRID_H]; int[] cnt = new int[GRID_W * GRID_H];
        for (int y = y0; y < y1; y += 2) {
            int gy = Math.min(GRID_H - 1, (y - y0) * GRID_H / Math.max(1, y1 - y0));
            for (int x = x0; x < x1; x += 2) {
                int gx = Math.min(GRID_W - 1, (x - x0) * GRID_W / Math.max(1, x1 - x0));
                int c = argb[y * w + x];
                sum[gy * GRID_W + gx] += (((c >> 16) & 255) * 299 + ((c >> 8) & 255) * 587 + (c & 255) * 114) / 1000;
                cnt[gy * GRID_W + gx]++;
            }
        }
        int[] g = new int[GRID_W * GRID_H];
        for (int i = 0; i < g.length; i++) g[i] = cnt[i] == 0 ? 0 : (int) (sum[i] / cnt[i]);
        return g;
    }
    /** Средняя разница сеток: камера сдвинулась — десятки; не сдвинулась (край/предел масштаба) — единицы. */
    static double gridDiff(int[] a, int[] b) {
        if (a == null || b == null || a.length != b.length || a.length == 0) return 255;
        long s = 0;
        for (int i = 0; i < a.length; i++) s += Math.abs(a[i] - b[i]);
        return s / (double) a.length;
    }

    /** Сколько клеток сетки изменились сильно (≥ thr): кольцо кнопок меняет несколько клеток резко, шум — нет. */
    static int gridStrongCells(int[] a, int[] b, int thr) {
        if (a == null || b == null || a.length != b.length) return Integer.MAX_VALUE;
        int n = 0;
        for (int i = 0; i < a.length; i++) if (Math.abs(a[i] - b[i]) >= thr) n++;
        return n;
    }

    /**
     * Медиана разницы сеток (15.12, телефон): анимации и значки меняют немного клеток сильно — среднее растёт
     * (телефон: упор внизу дал среднее 4,2 при пороге 4), а медиана остаётся 1–2. Сдвиг камеры даже над снегом
     * даёт медиану ≥ 5 (BlueStacks и телефон).
     */
    static double gridMedianDiff(int[] a, int[] b) {
        if (a == null || b == null || a.length != b.length || a.length == 0) return 255;
        int[] d = new int[a.length];
        for (int i = 0; i < a.length; i++) d[i] = Math.abs(a[i] - b[i]);
        java.util.Arrays.sort(d);
        int n = d.length;
        return (n & 1) == 1 ? d[n / 2] : (d[n / 2 - 1] + d[n / 2]) / 2.0;
    }

    /** Камера сдвинулась: и среднее ≥ edge, и медиана > edgeMedian (упор/предел масштаба — нет). */
    static boolean cameraMoved(int[] a, int[] b, double edge, double edgeMedian) {
        return gridDiff(a, b) >= edge && gridMedianDiff(a, b) > edgeMedian;
    }

    /**
     * Окно игры «Выйти из игры?» (15.12, телефон): «Назад» на чистом городе не закрывает кольцо здания, а
     * спрашивает выход. Узнаём по паре кнопок в одном ряду: синяя «Отмена» слева и оранжевая «Подтвердить»
     * справа (кадр приводится к ширине 720). «Подтвердить» Помощник не нажимает никогда; окно закрывает «Назад».
     */
    static boolean exitDialog(int[] argb, int w, int h) {
        if (argb == null || w <= 0 || h <= 0) return false;
        float k = w / 720f;
        int y0 = Math.round(h * 0.30f), y1 = Math.round(h * 0.75f), run = 0, best = 0;
        int bx0 = Math.round(70 * k), bx1 = Math.round(320 * k), ox0 = Math.round(400 * k), ox1 = Math.round(650 * k);
        int step = Math.max(1, Math.round(2 * k));
        for (int y = y0; y < y1; y++) {
            int blue = 0, orange = 0, nb = 0, no = 0, row = y * w;
            for (int x = bx0; x < bx1; x += step) {
                int c = argb[row + x], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                nb++; if (b >= 180 && b - r >= 80 && g >= 100) blue++;
            }
            for (int x = ox0; x < ox1; x += step) {
                int c = argb[row + x], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                no++; if (r >= 200 && g >= 120 && g <= 200 && b <= 90) orange++;
            }
            boolean both = blue >= nb * 0.6 && orange >= no * 0.6;
            run = both ? run + 1 : 0;
            best = Math.max(best, run);
        }
        return best >= Math.round(24 * k);
    }

    /**
     * Пустое место для закрытия кольца здания (15.12, правило игрока: «нажать на пустое место»). Кадр приводится
     * к ширине 720. Кандидаты — сетка 24 px внутри x 170–550, y 260…(H−300), вне интерфейса и не ближе 260 px к
     * центру (здание с кольцом камера ставит в центр). Окно 72×72 px должно быть ровным снегом: яркость 120–245,
     * почти без цветных пикселей (насыщенность > 45 — не больше 2 %), голубоватое (b ≥ r), слабая фактура
     * (средний перепад ≤ 6, разброс ≤ 10). Светлый снег (≥ 160) всегда зернистый — перепад ≥ 1; светлое и гладкое
     * (перепад < 1) — панель окна (характеристики героя, «Забрать награды»), не снег. Тёмный дальний снег гладкий (≥ 0,2).
     * Возвращает самую ровную точку {x, y} в пикселях кадра или null — тогда нажимать некуда.
     */
    static float[] emptySpot(int[] argb, int w, int h) {
        if (argb == null || w <= 0 || h <= 0) return null;
        float k = w / 720f;
        float hh = h / k;
        int half = Math.max(2, Math.round(36 * k)), step = Math.max(1, Math.round(2 * k));
        double bestTex = 1e9; float[] best = null;
        for (int yy = 260; yy <= hh - 300; yy += 24) {
            for (int xx = 170; xx <= 550; xx += 24) {
                if (Math.hypot(xx - 360, yy - hh / 2) < 260) continue;
                if (xx >= 500 && yy < 390) continue;
                int cx = Math.round(xx * k), cy = Math.round(yy * k);
                if (cx - half < 0 || cy - half < 0 || cx + half >= w || cy + half >= h) continue;
                int nx = 0;
                for (int x = cx - half; x < cx + half; x += step) nx++;
                int ny = 0;
                for (int y = cy - half; y < cy + half; y += step) ny++;
                int[] lum = new int[nx * ny];
                int colored = 0, warm = 0, i = 0;
                long sum = 0, sum2 = 0;
                for (int y = cy - half, iy = 0; iy < ny; y += step, iy++) {
                    for (int x = cx - half, ix = 0; ix < nx; x += step, ix++) {
                        int c = argb[y * w + x], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                        int l = (r * 299 + g * 587 + b * 114) / 1000;
                        lum[i++] = l; sum += l; sum2 += (long) l * l;
                        if (Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) > 45) colored++;
                        if (b < r) warm++;
                    }
                }
                int n = nx * ny;
                double mean = sum / (double) n, sd = Math.sqrt(Math.max(0, sum2 / (double) n - mean * mean));
                if (mean < 120 || mean > 245 || sd > 10 || colored > n * 0.02 || warm > n * 0.1) continue;
                long gx = 0, gy = 0;
                for (int iy = 0; iy < ny; iy++) for (int ix = 0; ix + 1 < nx; ix++) gx += Math.abs(lum[iy * nx + ix + 1] - lum[iy * nx + ix]);
                for (int iy = 0; iy + 1 < ny; iy++) for (int ix = 0; ix < nx; ix++) gy += Math.abs(lum[(iy + 1) * nx + ix] - lum[iy * nx + ix]);
                double tex = gx / (double) (ny * (nx - 1)) + gy / (double) ((ny - 1) * nx);
                if (tex > 6 || tex < (mean >= 160 ? 1.0 : 0.2)) continue; // светлая и гладкая — панель окна, не снег
                if (tex < bestTex) { bestTex = tex; best = new float[]{cx, cy}; }
            }
        }
        return best;
    }

    /** Имя снимка клетки: city_r02_c03_d18 (d — разница с предыдущим кадром, для настройки порога). */
    // ---------- профиль командира (15.12, видео игрока 14.12): аватар и крестик окна ----------

    /**
     * Верх рамки аватара в левом верхнем углу города (y в пикселях) или -1. Рамка — две светлые полосы на всю ширину
     * аватара с шагом ≈ 90 px (при ширине 720): BlueStacks 720×1280 — y 9/99, телефон 720×1560 — y 83/173 (вырез сверху).
     * Поэтому точки нажатия считаются от найденной рамки, а не долей высоты экрана.
     */
    static int avatarTop(int[] argb, int w, int h) {
        if (argb == null || w < 200 || h < w) return -1;
        float k = w / 720f;
        // x до 80: справа у рамки бывает красная точка уведомления (город 12.08)
        int x0 = Math.round(15 * k), x1 = Math.round(80 * k), yMax = Math.min(h - 1, Math.round(0.22f * h));
        boolean[] bright = new boolean[yMax + 1];
        for (int y = 0; y <= yMax; y++) {
            int b = 0;
            for (int x = x0; x < x1; x++) {
                int c = argb[y * w + x];
                if ((((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255)) > 3 * 190) b++;
            }
            bright[y] = b >= 0.93f * (x1 - x0);
        }
        int lo = Math.round(84 * k), hi = Math.round(97 * k);
        for (int y = 0; y + 2 <= yMax; y++) {
            if (!bright[y] || !bright[y + 1] || !bright[y + 2]) continue;
            for (int d = lo; d <= hi && y + d + 2 <= yMax; d++)
                if (bright[y + d] && bright[y + d + 1] && bright[y + d + 2]) return y;
        }
        return -1;
    }

    /** Центр аватара (пиксели) по верху рамки. */
    static float[] avatarTap(int top, int w) { float k = w / 720f; return new float[]{57 * k, top + 47 * k}; }
    /** Число общей мощи под аватаром (на кадрах: BlueStacks «143,106,098» y 112, телефон «141,542,585» y 188). */
    static float[] powerTap(int top, int w) { float k = w / 720f; return new float[]{205 * k, top + 102 * k}; }

    /**
     * Белый крестик «закрыть» в правом верхнем углу окна игры (профиль, «Подробности мощи», «Усиление») — центр в
     * пикселях или null. Признаки: белое пятно 30–46 px (при ширине 720), почти квадратное, заполнено на 35–62 %, обе
     * диагонали белые, середины сторон — нет (это «X», а не кружок или кнопка), вокруг тёмная шапка окна.
     */
    static float[] closeCross(int[] argb, int w, int h) {
        if (argb == null || w < 200 || h < w) return null;
        float k = w / 720f;
        int x0 = Math.round(0.78f * w), x1 = Math.round(0.995f * w), y0 = Math.round(0.04f * h), y1 = Math.round(0.6f * h);
        int rw = x1 - x0, rh = y1 - y0;
        boolean[] m = new boolean[rw * rh];
        for (int y = 0; y < rh; y++) for (int x = 0; x < rw; x++) {
            int c = argb[(y0 + y) * w + x0 + x];
            m[y * rw + x] = Math.min(Math.min((c >> 16) & 255, (c >> 8) & 255), c & 255) > 205;
        }
        int[] lab = new int[rw * rh]; int[] stack = new int[rw * rh]; int next = 0;
        float[] best = null;
        for (int start = 0; start < m.length; start++) {
            if (!m[start] || lab[start] != 0) continue;
            int id = ++next, sp = 0, area = 0, bx0 = rw, by0 = rh, bx1 = -1, by1 = -1;
            stack[sp++] = start; lab[start] = id;
            while (sp > 0) {
                int i = stack[--sp], x = i % rw, y = i / rw; area++;
                if (x < bx0) bx0 = x; if (x > bx1) bx1 = x; if (y < by0) by0 = y; if (y > by1) by1 = y;
                if (x > 0 && m[i - 1] && lab[i - 1] == 0) { lab[i - 1] = id; stack[sp++] = i - 1; }
                if (x + 1 < rw && m[i + 1] && lab[i + 1] == 0) { lab[i + 1] = id; stack[sp++] = i + 1; }
                if (y > 0 && m[i - rw] && lab[i - rw] == 0) { lab[i - rw] = id; stack[sp++] = i - rw; }
                if (y + 1 < rh && m[i + rw] && lab[i + rw] == 0) { lab[i + rw] = id; stack[sp++] = i + rw; }
            }
            int bw = bx1 - bx0 + 1, bh = by1 - by0 + 1;
            if (bw < 30 * k || bw > 46 * k || bh < 30 * k || bh > 46 * k) continue;
            double fill = area / (double) (bw * bh);
            if (fill < 0.35 || fill > 0.62) continue;
            int d1 = 0, d2 = 0;
            for (int t = 0; t < 17; t++) {
                double f = 0.1 + 0.05 * t;
                int yy = by0 + (int) (f * (bh - 1)), xa = bx0 + (int) (f * (bw - 1)), xb = bx0 + (int) ((1 - f) * (bw - 1));
                if (lab[yy * rw + xa] == id) d1++;
                if (lab[yy * rw + xb] == id) d2++;
            }
            if (d1 < 14 || d2 < 14) continue; // ≥ 0,8 of both diagonals
            int cx = bx0 + bw / 2, cy = by0 + bh / 2;
            if (lab[by0 * rw + cx] == id || lab[by1 * rw + cx] == id || lab[cy * rw + bx0] == id || lab[cy * rw + bx1] == id) continue;
            // тёмная шапка вокруг пятна
            long sum = 0; int cnt = 0, pad = Math.max(3, Math.round(8 * k));
            for (int y = Math.max(0, by0 - pad); y <= Math.min(rh - 1, by1 + pad); y++)
                for (int x = Math.max(0, bx0 - pad); x <= Math.min(rw - 1, bx1 + pad); x++) {
                    if (x >= bx0 && x <= bx1 && y >= by0 && y <= by1) continue;
                    int c = argb[(y0 + y) * w + x0 + x];
                    sum += ((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255); cnt++;
                }
            if (cnt == 0 || sum / (3.0 * cnt) > 125) continue;
            float[] c = {x0 + cx, y0 + cy};
            if (best == null || c[1] < best[1]) best = c; // верхний — крестик самого верхнего окна
        }
        return best;
    }

    /** Связные области маски в прямоугольнике: {x0, y0, x1, y1, area} в координатах кадра. Только для мелких детекторов. */
    private static java.util.List<int[]> blobs(boolean[] m, int rw, int rh, int ox, int oy) {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        boolean[] seen = new boolean[m.length]; int[] stack = new int[m.length];
        for (int start = 0; start < m.length; start++) {
            if (!m[start] || seen[start]) continue;
            int sp = 0, area = 0, bx0 = rw, by0 = rh, bx1 = -1, by1 = -1;
            stack[sp++] = start; seen[start] = true;
            while (sp > 0) {
                int i = stack[--sp], x = i % rw, y = i / rw; area++;
                if (x < bx0) bx0 = x; if (x > bx1) bx1 = x; if (y < by0) by0 = y; if (y > by1) by1 = y;
                if (x > 0 && m[i - 1] && !seen[i - 1]) { seen[i - 1] = true; stack[sp++] = i - 1; }
                if (x + 1 < rw && m[i + 1] && !seen[i + 1]) { seen[i + 1] = true; stack[sp++] = i + 1; }
                if (y > 0 && m[i - rw] && !seen[i - rw]) { seen[i - rw] = true; stack[sp++] = i - rw; }
                if (y + 1 < rh && m[i + rw] && !seen[i + rw]) { seen[i + rw] = true; stack[sp++] = i + rw; }
            }
            out.add(new int[]{ox + bx0, oy + by0, ox + bx1, oy + by1, area});
        }
        return out;
    }

    /**
     * Стрелка «←» окна на весь экран (лагерь исследователя, статуи, Зал чести, «Список выживших», лаборатория) — центр в
     * пикселях или null. Белая толстая стрелка ≈ 73×60 px (при ширине 720) в левом верхнем углу: голова (колонки на
     * 15–45 % ширины) почти во всю высоту, хвост — половина высоты, кончик слева узкий. Такое окно закрывается стрелкой;
     * «Назад» на нём не нужен.
     */
    static float[] backArrow(int[] argb, int w, int h) {
        if (argb == null || w < 200 || h < w) return null;
        float k = w / 720f;
        int rw = Math.round(0.16f * w), rh = Math.round(0.25f * h);
        boolean[] m = new boolean[rw * rh];
        for (int y = 0; y < rh; y++) for (int x = 0; x < rw; x++) {
            int c = argb[y * w + x];
            m[y * rw + x] = Math.min(Math.min((c >> 16) & 255, (c >> 8) & 255), c & 255) > 195;
        }
        for (int[] b : blobs(m, rw, rh, 0, 0)) {
            int bw = b[2] - b[0] + 1, bh = b[3] - b[1] + 1;
            if (bw < 50 * k || bw > 95 * k || bh < 38 * k || bh > 75 * k || bw < 1.05 * bh || bw > 1.7 * bh) continue;
            double fill = b[4] / (double) (bw * bh);
            if (fill < 0.45 || fill > 0.8) continue;
            int[] col = new int[bw];
            for (int y = b[1]; y <= b[3]; y++) for (int x = b[0]; x <= b[2]; x++) if (m[y * rw + x]) col[x - b[0]]++;
            int head = 0; for (int x = (int) (0.15 * bw); x < (int) (0.45 * bw); x++) head = Math.max(head, col[x]);
            int[] tail = java.util.Arrays.copyOfRange(col, (int) (0.6 * bw), (int) (0.95 * bw)); java.util.Arrays.sort(tail);
            double shaft = tail.length == 0 ? 0 : tail[tail.length / 2] / (double) bh;
            double tip = 0; int tn = Math.max(1, (int) (0.08 * bw)); for (int x = 0; x < tn; x++) tip += col[x]; tip /= tn * (double) bh;
            if (head < 0.85 * bh || shaft < 0.3 || shaft > 0.7 || tip > 0.45) continue;
            // вокруг стрелки — тёмная шапка/фон окна, не снег
            long sum = 0; int cnt = 0, pad = Math.max(3, Math.round(8 * k));
            for (int y = Math.max(0, b[1] - pad); y <= Math.min(rh - 1, b[3] + pad); y++)
                for (int x = Math.max(0, b[0] - pad); x <= Math.min(rw - 1, b[2] + pad); x++) {
                    if (m[y * rw + x]) continue;
                    int c = argb[y * w + x]; sum += ((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255); cnt++;
                }
            if (cnt == 0 || sum / (3.0 * cnt) > 140) continue;
            return new float[]{(b[0] + b[2]) / 2f, (b[1] + b[3]) / 2f};
        }
        return null;
    }

    /**
     * Кольцо круглых синих кнопок вокруг нажатого здания (Святилище: Подробнее · Щит · Облик · Выживший; Статуя лорда:
     * две кнопки с книгами). Признак: ≥ 2 синих круга диаметром 40–80 px (при ширине 720) почти одного размера, рядом
     * друг с другом по горизонтали (50–260 px) и почти на одной высоте (≤ 50 px). Подписи под кнопками срезают низ
     * круга, поэтому высота пятна может быть меньше ширины. Столбец кнопок окна (одинаковый x) кольцом не считается.
     */
    static boolean ringButtons(int[] argb, int w, int h) {
        if (argb == null || w < 200 || h < w) return false;
        float k = w / 720f;
        int y0 = Math.round(0.12f * h), y1 = Math.round(0.92f * h), rh = y1 - y0;
        boolean[] m = new boolean[w * rh];
        for (int y = 0; y < rh; y++) for (int x = 0; x < w; x++) {
            int c = argb[(y0 + y) * w + x], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            m[y * w + x] = b > 170 && r < 120 && g > 90 && g < 200 && b - r > 90;
        }
        java.util.List<int[]> circles = new java.util.ArrayList<>();
        for (int[] b : blobs(m, w, rh, 0, y0)) {
            int bw = b[2] - b[0] + 1, bh = b[3] - b[1] + 1;
            if (bw < 40 * k || bw > 80 * k || bh < 0.55 * bw || bh > 1.25 * bw) continue;
            if (b[4] < 0.3 * bw * bh) continue;
            circles.add(b);
        }
        for (int i = 0; i < circles.size(); i++) for (int j = i + 1; j < circles.size(); j++) {
            int[] a = circles.get(i), b = circles.get(j);
            float aw = a[2] - a[0] + 1, bw = b[2] - b[0] + 1;
            float dx = Math.abs((a[0] + a[2]) - (b[0] + b[2])) / 2f, dy = Math.abs(a[1] - b[1]);
            if (Math.min(aw, bw) < 0.75f * Math.max(aw, bw)) continue;
            if (dx >= 50 * k && dx <= 260 * k && dy <= 50 * k) return true;
        }
        return false;
    }

    static String cellKey(String key, int row, int col, double diff, String suffix) {
        String k = String.format(Locale.ROOT, "%s_r%02d_c%02d_d%d%s", key, row + 1, col + 1, (int) Math.round(Math.min(diff, 255)), suffix == null ? "" : suffix);
        return k.length() > 60 ? k.substring(0, 60) : k;
    }

    /** Git blob SHA-1 (как поле sha в GitHub contents API): защита от подмены/порчи при загрузке. */
    static String gitBlobSha(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(("blob " + data.length + "\0").getBytes(StandardCharsets.US_ASCII));
            md.update(data);
            StringBuilder b = new StringBuilder();
            for (byte x : md.digest()) b.append(String.format(Locale.ROOT, "%02x", x & 255));
            return b.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** Имя файла скрипта в репозитории: только [a-z0-9_].json. */
    static boolean validFileName(String name) { return name != null && name.matches("[a-z0-9_]{1,40}\\.json"); }
}
