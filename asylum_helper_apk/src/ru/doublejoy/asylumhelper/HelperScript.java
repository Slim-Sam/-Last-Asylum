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
 * (scene / wait / tap / swipe / pinch / shot / back / sweep / probe / profile / visit), каждый с проверкой диапазонов.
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
    /**
     * 5 (16.12) — шаг visit: заход в здание по маршруту. Помощник по одному кадру находит камеру на карте города
     * ({@link CityLocator}), подводит здание в середину экрана, нажимает на корпус и читает окно (вкладки под
     * заголовком, «›» следующей страницы, прокрутка), закрывает крестиком/стрелкой/пустым снегом. APK 1.0.68 знает
     * схему 4 и такой скрипт отклонит.
     */
    /**
     * 6 (17.12) — шаг run: набор скриптов. Скрипт-набор не содержит жестов сам по себе: каждый шаг run называет id
     * другого скрипта из доступных (подскрипты обхода города, «Обход города», другие наборы), и Помощник выполняет
     * их по порядку — один за другим. Это данные, не код: APK выполняет только известные шаги. Глубина вложенности
     * ограничена ({@link ScriptRunner#MAX_RUN_DEPTH}), циклы отклоняются.
     */
    /**
     * 7 (19.12) — шаги gear_transfer / gear_restore: «Перенести экипировку» и «Вернуть экипировку
     * по базе» выполняются отдельным исполнителем ({@link GearRotationExecutor}) со сверкой каждого
     * кадра. APK 1.0.75 знает схему 6 и такой скрипт отклонит («обнови APK»), оставив встроенные
     * скрипты без изменений.
     */
    static final int SCHEMA = 7;
    static final int MAX_BYTES = 64 * 1024;
    static final int MAX_STEPS = 60;
    /** Верхняя оценка числа жестов/снимков за прогон: защита от бесконечного обхода. */
    // 15.12: единый «Обход города» = профиль (≤ 39) + разведка 3 видов (≤ 3 × 97) + обход змейкой (≤ 230). Верхняя оценка, не счётчик.
    static final int MAX_ACTIONS = 1800; // 16.12: + раскрытие строк «Усиления» (2 вкладки × 140 × 2); v13: + Зал реликвий, Гнездо ворона, Лаборатория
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
            if (schema < 5 && "visit".equals(st.optString("op"))) throw new IllegalArgumentException("шаг " + (i + 1) + ": visit — только в схеме 5");
            if (schema < 6 && "run".equals(st.optString("op"))) throw new IllegalArgumentException("шаг " + (i + 1) + ": run — только в схеме 6 (наборы скриптов)");
            if (schema < 7 && ("gear_transfer".equals(st.optString("op")) || "gear_restore".equals(st.optString("op")))) throw new IllegalArgumentException("шаг " + (i + 1) + ": переодевание — только в схеме 7 (обнови APK)");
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
            case "visit": return validateVisit(st);
            case "run": {
                String rid = st.optString("id", "");
                if (!rid.matches(ID_RE)) throw new IllegalArgumentException("run.id: [a-z0-9_], до 40 символов");
                JSONObject pr = st.optJSONObject("pairs");
                if (pr != null) {
                    JSONArray ps = pr.optJSONArray("sources"), pd = pr.optJSONArray("recipients");
                    if (ps == null || pd == null || ps.length() != pd.length()
                            || (ps.length() != 1 && ps.length() != 5)) {
                        throw new IllegalArgumentException("run.pairs: два списка по 1 или 5 героев");
                    }
                }
                return 1;
            }
            // 19.12: переодевание героев — исполняет GearRotationExecutor, не набор жестов;
            // верхняя оценка жестов (1200) укладывается в MAX_ACTIONS, схема — только 7.
            case "gear_transfer":
            case "gear_restore":
                return 1200;
            default:
                throw new IllegalArgumentException("неизвестный шаг «" + op + "»");
        }
    }

    /** Известные заголовки окон маршрута (шаблоны белых ячеек, см. {@link #titleTemplate}). */
    static final String[] TITLE_NAMES = {"temple", "hall", "survivors", "boost", "lord", "lord_tree", "relics", "lab", "crow"};
    static String[] titleSet(String name) {
        switch (name) {
            case "temple": return T_TEMPLE;
            case "hall": return new String[]{T_HALL};
            case "survivors": return new String[]{T_SURVIVORS};
            case "boost": return new String[]{T_BOOST};
            case "lord": return new String[]{T_LORD, T_LORD2};
            case "lord_tree": return new String[]{T_LORD_TREE};
            case "relics": return new String[]{T_RELICS};
            case "lab": return new String[]{T_LAB};
            case "crow": return new String[]{T_CROW};
            default: return null;
        }
    }
    /** Какой из известных заголовков у окна: по стрелке «←» (окно на весь экран) или по крестику; "" — ни один. */
    static String titleName(int[] argb, int w, int h, float[] arrow, float[] cross) {
        float[] an = arrow != null ? arrowTitleAnchor(arrow, w) : cross != null ? crossTitleAnchor(cross, w) : null;
        if (an == null) return "";
        String best = ""; double bs = TITLE_MIN;
        // Отчёт 1.0.72 (16.12, BlueStacks): верхняя золотая рамка бегущей строки проходит по низу заголовка (y≈47 при
        // стрелке y≈34), полоса под ней затемняет буквы — «Зал чести», «Навык специализации», «Зал реликвий» не
        // узнавались, окно считалось чужим (mentors=other, lord_lost). Под строкой сверяются только ряды выше рамки.
        // Сверка по части рядов различает заголовки хуже (кадр «Зал реликвий» под строкой: relics 0.95, hall 0.81) —
        // тогда порог выше.
        int clip = tickerRuleTop(argb, w, h);
        if (clip >= 0 && !tickerCutsTitle(clip, an[1], w, h)) clip = -1;
        if (clip >= 0) bs = TITLE_MIN_CLIPPED;
        for (String n : TITLE_NAMES) for (String t : titleSet(n)) {
            double sc = titleScore(argb, w, h, an[0], an[1], t, clip);
            if (sc >= bs) { bs = sc; best = n; }
        }
        return best;
    }

    /**
     * Шаг visit (схема 5). Поля: key (до 12), name (для статуса), x/y — точка корпуса здания на карте BlueStacks
     * ({@code buildings_bluestacks.json}), wait (800…15000) — пауза после нажатия, open — 1…4 захода в здание:
     * <ul>
     * <li>sub — суффикс снимков (до 12);</li>
     * <li>ring + ring_of — нажатием открывается кольцо, нажать кнопку ring (слева направо) из ровно ring_of кнопок;
     *     другое число кнопок — снимок, кольцо закрывается, кнопки не нажимаются;</li>
     * <li>title — ожидаемый заголовок окна ({@link #TITLE_NAMES}), другое окно — снимок и закрыть;</li>
     * <li>tabs — до 5 вкладок [dx, dy] в единицах ширины 720 от стрелки «←» или крестика окна; только полоса под
     *     заголовком (dy 40…160), чтобы скрипт не мог нажать «Купить», «Наем», «Улучшить» и подобное;</li>
     * <li>pages — до 8 нажатий на «›» (следующая статуя); scrolls — прокруток на вкладку (число или массив по вкладкам, до 40);</li>
     * <li>swipe — длина свайпа прокрутки в единицах 720 (число или массив по вкладкам, 120…420; 0 или нет — обычный свайп окна);</li>
     * <li>tab_keys — имена вкладок для профиля (Зал чести: warrior/warlock/ranger — уровни наставников по вкладкам);</li>
     * <li>expand — вкладки «Усиления» (battle/economy), где каждая строка раскрывается своей кнопкой, панель источников
     *     читается и строка сворачивается (BoostReader); вместо scrolls — прокрутка до конца списка.</li>
     * <li>btabs — до 5 вкладок нижней полосы [x, dy] (x от левого края, dy от нижнего края −70…−20; только окно crow);
     *     после нажатия заголовок может смениться — сверяется положение стрелки «←»;</li>
     * <li>button + then_title (+ read) — в окне title нажать одну кнопку, узнанную по шаблону ({@link #BUTTON_NAMES}),
     *     дождаться окна then_title; read lord — читать дерево лорда с прокрутками (LordReader). Сейчас только
     *     lord → lord_skill → lord_tree (Статуя лорда, игрок 16.12).</li>
     * </ul>
     */
    static int validateVisit(JSONObject st) {
        key(st, true);
        if (st.optString("key").length() > 12) throw new IllegalArgumentException("visit.key: до 12 символов");
        String name = st.optString("name", "");
        if (name.length() > 30) throw new IllegalArgumentException("visit.name: до 30 символов");
        if (!st.has("x") || !st.has("y")) throw new IllegalArgumentException("visit.x и visit.y обязательны");
        num(st, "x", 0, 3300, 0); num(st, "y", 0, 2500, 0);
        if (st.has("wait") && st.optDouble("wait") < 800) throw new IllegalArgumentException("wait вне 800…15000");
        num(st, "after", 0, 15000, 500);
        JSONArray open = st.optJSONArray("open");
        if (open == null || open.length() < 1 || open.length() > 4) throw new IllegalArgumentException("visit.open: 1…4 захода");
        int total = 0;
        for (int i = 0; i < open.length(); i++) {
            JSONObject e = open.optJSONObject(i);
            if (e == null) throw new IllegalArgumentException("visit.open[" + i + "] не объект");
            try { total += validateOpen(e); }
            catch (IllegalArgumentException x) { throw new IllegalArgumentException("visit.open[" + i + "]: " + x.getMessage()); }
        }
        return total;
    }
    private static int validateOpen(JSONObject e) {
        String sub = e.optString("sub", "w");
        if (!sub.matches("[a-z0-9_]{1,12}")) throw new IllegalArgumentException("sub: [a-z0-9_], до 12 символов");
        if (e.has("ring") != e.has("ring_of")) throw new IllegalArgumentException("ring и ring_of — только вместе");
        if (e.has("ring")) {
            int of = (int) num(e, "ring_of", 2, 6, 4);
            num(e, "ring", 0, of - 1, 0);
        }
        if (e.has("title") && titleSet(e.optString("title")) == null) throw new IllegalArgumentException("title: " + String.join(", ", TITLE_NAMES));
        int tabs = 0;
        if (e.has("tabs")) {
            JSONArray t = e.optJSONArray("tabs");
            if (t == null || t.length() < 1 || t.length() > 5) throw new IllegalArgumentException("tabs: 1…5 вкладок");
            for (int i = 0; i < t.length(); i++) {
                JSONArray xy = t.optJSONArray(i);
                if (xy == null || xy.length() != 2) throw new IllegalArgumentException("tabs[" + i + "]: [dx, dy]");
                double dx = xy.optDouble(0, Double.NaN), dy = xy.optDouble(1, Double.NaN);
                if (!(dx >= -700 && dx <= 700)) throw new IllegalArgumentException("tabs[" + i + "].dx вне -700…700");
                // Зал реликвий: под «Обзор/Галерея» вторая полоса UR/SSR/SR (dy 211) — только для этого окна до 220
                double dyMax = "relics".equals(e.optString("title")) ? 220 : 160;
                if (!(dy >= 40 && dy <= dyMax)) throw new IllegalArgumentException("tabs[" + i + "].dy вне 40…" + (int) dyMax + " (только полоса вкладок под заголовком)");
            }
            tabs = t.length();
        }
        if (e.has("tab_keys")) {
            JSONArray tk = e.optJSONArray("tab_keys");
            if (tk == null || tk.length() != tabs) throw new IllegalArgumentException("tab_keys: по одному ключу на вкладку");
            for (int i = 0; i < tk.length(); i++) if (!tk.optString(i, "").matches("[a-z0-9_]{1,12}")) throw new IllegalArgumentException("tab_keys[" + i + "]: [a-z0-9_], до 12 символов");
        }
        int expand = 0;
        if (e.has("expand")) {
            // раскрытие строк «Усиления»: только окно boost и вкладки battle/economy (нажимается лишь кнопка строки списка)
            JSONArray ex = e.optJSONArray("expand"), tk = e.optJSONArray("tab_keys");
            if (!"boost".equals(e.optString("title")) || ex == null || tk == null || ex.length() < 1 || ex.length() > 2)
                throw new IllegalArgumentException("expand: только title boost, с tab_keys, 1…2 вкладки");
            for (int i = 0; i < ex.length(); i++) {
                int t = ex.optInt(i, -1);
                if (t < 0 || t >= tabs || !tk.optString(t).matches("battle|economy")) throw new IllegalArgumentException("expand[" + i + "]: вкладка battle или economy");
            }
            expand = ex.length();
        }
        int lordWalk = 0;
        if (e.has("button") || e.has("then_title") || e.has("read")) {
            // 16.12, Статуя лорда: в открытом окне одна кнопка по шаблону (BUTTON_NAMES), затем окно then_title;
            // read lord — дерево «Навык специализации» читается с прокрутками (LordReader.Walk), ничего не нажимается
            String b = e.optString("button", ""), tt = e.optString("then_title", ""), rd = e.optString("read", "");
            if (java.util.Arrays.asList(BUTTON_NAMES).indexOf(b) < 0) throw new IllegalArgumentException("button: " + String.join(", ", BUTTON_NAMES));
            if (!e.has("title") || titleSet(tt) == null || tt.equals(e.optString("title"))) throw new IllegalArgumentException("button: нужны title окна и другой then_title");
            if (tabs > 0 || expand > 0 || e.has("pages") || e.has("scrolls") || e.has("swipe")) throw new IllegalArgumentException("button: без tabs/expand/pages/scrolls/swipe");
            if (!"lord_skill".equals(b) || !"lord".equals(e.optString("title")) || !"lord_tree".equals(tt)) throw new IllegalArgumentException("button lord_skill: только title lord → then_title lord_tree");
            if (e.has("read") && !"lord".equals(rd)) throw new IllegalArgumentException("read: lord");
            if ("lord".equals(rd)) lordWalk = 1;
        }
        int btabs = 0;
        if (e.has("btabs")) {
            // v13, Гнездо ворона: нижняя полоса вкладок («Характеристики», «Снаряжение», «Развитие», «Чертеж эпиграфа»).
            // [x, dy]: x — от левого края (единицы 720), dy — от НИЖНЕГО края (−70…−20): только сама полоса,
            // кнопка «Улучшить» (≈ 200 px от низа) недосягаема. Только окно crow.
            JSONArray t = e.optJSONArray("btabs");
            if (!"crow".equals(e.optString("title"))) throw new IllegalArgumentException("btabs: только title crow");
            if (t == null || t.length() < 1 || t.length() > 5) throw new IllegalArgumentException("btabs: 1…5 вкладок");
            for (int i = 0; i < t.length(); i++) {
                JSONArray xy = t.optJSONArray(i);
                if (xy == null || xy.length() != 2) throw new IllegalArgumentException("btabs[" + i + "]: [x, dy]");
                double x = xy.optDouble(0, Double.NaN), dy = xy.optDouble(1, Double.NaN);
                if (!(x >= 20 && x <= 700)) throw new IllegalArgumentException("btabs[" + i + "].x вне 20…700");
                if (!(dy >= -70 && dy <= -20)) throw new IllegalArgumentException("btabs[" + i + "].dy вне −70…−20 (только нижняя полоса вкладок)");
            }
            if (e.has("button") || e.has("expand") || e.has("pages")) throw new IllegalArgumentException("btabs: без button/expand/pages");
            btabs = t.length();
        }
        int pages = (int) num(e, "pages", 0, 8, 0);
        int scrollSum = 0;
        Object sc = e.opt("scrolls");
        if (sc instanceof JSONArray) {
            JSONArray a = (JSONArray) sc;
            if (a.length() != Math.max(1, tabs)) throw new IllegalArgumentException("scrolls: массив по числу вкладок");
            for (int i = 0; i < a.length(); i++) {
                double v = a.optDouble(i, Double.NaN);
                if (!(v >= 0 && v <= 40) || v != Math.rint(v)) throw new IllegalArgumentException("scrolls[" + i + "] вне 0…40");
                scrollSum += (int) v;
            }
        } else scrollSum = (int) num(e, "scrolls", 0, 40, 0) * Math.max(1, tabs);
        Object sw = e.opt("swipe");
        if (sw instanceof JSONArray) {
            JSONArray a = (JSONArray) sw;
            if (a.length() != Math.max(1, tabs)) throw new IllegalArgumentException("swipe: массив по числу вкладок");
            for (int i = 0; i < a.length(); i++) {
                double v = a.optDouble(i, Double.NaN);
                if (!(v == 0 || (v >= 120 && v <= 420))) throw new IllegalArgumentException("swipe[" + i + "] вне 120…420 (0 — обычный)");
            }
        } else if (e.has("swipe")) num(e, "swipe", 120, 420, 360);
        // Закрыть до города (≤ 6 × 2), отдаление (≤ 6 × 2 + 1), сдвиги к зданию (≤ 12 × 2), нажатие и до 3 кадров,
        // кнопка кольца и до 3 кадров, вкладки (жест + кадр), страницы и прокрутки (жест + кадр), закрытие (≤ 6 × 2).
        return 12 + 13 + 24 + 4 + 4 + 1 + 2 * tabs + 2 * btabs + 2 * pages + 2 * scrollSum + 12 + 2 * 140 * expand
            + (e.has("button") ? 4 : 0) + 2 * LORD_DRAGS * lordWalk; // кнопка (жест + до 3 кадров), прокрутки дерева // раскрытие: ≤ 140 действий (жест + кадр) на вкладку (BoostReader.Walk.MAX_ACTIONS)
    }

    /**
     * Проведение, которое подвинет точку (px, py) кадра к середине области города; null — точка уже в безопасной
     * зоне нажатия ({@link #tapZone}). Палец тащит карту за собой; длина за один раз ограничена 0,3 ширины и
     * 0,22 высоты, штрих — через середину экрана (там город, а не кнопки). {x0, y0, x1, y1} в пикселях кадра.
     */
    static float[] centerDrag(float px, float py, int w, int h, float uiTop) {
        if (tapZone(px, py, w, h, uiTop)) return null;
        float cx = w * 0.5f, cy = uiTop + (h - uiTop) * 0.5f;
        float dx = cx - px, dy = cy - py;
        float mx = w * 0.3f, my = h * 0.22f;
        dx = Math.max(-mx, Math.min(mx, dx)); dy = Math.max(-my, Math.min(my, dy));
        return new float[]{cx - dx / 2, cy - dy / 2, cx + dx / 2, cy + dy / 2};
    }
    /** Безопасная зона нажатия по зданию: середина экрана, далеко от кнопок интерфейса (единицы ширины 720). */
    static boolean tapZone(float px, float py, int w, int h, float uiTop) {
        float k = w / 720f, x = px / k, yt = (py - uiTop) / k, yb = (h - py) / k;
        return x >= 170 && x <= 550 && yt >= 330 && yb >= 420;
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
        // Бегущая строка (отчёт 1.0.69, BlueStacks 15.12): полупрозрачная лента y ≈ 45…105 затемняет нижнюю полосу
        // рамки до яркости ≈ 165 — абсолютный порог её не видит, хотя полоса по-прежнему светлее строк над и под ней
        // (≈ 40…90). Верхняя полоса (над лентой) — как обычно; нижняя — по контрасту с соседями.
        int[] mean = new int[yMax + 1];
        for (int y = 0; y <= yMax; y++) {
            long s = 0;
            for (int x = x0; x < x1; x++) { int c = argb[y * w + x]; s += ((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255); }
            mean[y] = (int) (s / (3L * (x1 - x0)));
        }
        int off = Math.max(4, Math.round(6 * k)), yTop = Math.round(0.08f * h); // верх рамки: BlueStacks 9, телефон 83 из 1560
        for (int y = 0; y + 2 <= yMax && y <= yTop; y++) {
            if (!bright[y] || !bright[y + 1] || !bright[y + 2]) continue;
            for (int d = lo; d <= hi && y + d + 1 + off <= yMax; d++) {
                int band = Math.max(mean[y + d], mean[y + d + 1]);
                int above = mean[y + d - off], below = Math.min(mean[y + d + 1 + off], mean[Math.min(yMax, y + d + 2 + off)]);
                if (band >= 140 && band - above >= 45 && band - below >= 45) return y;
            }
        }
        return -1;
    }

    /** Центр аватара (пиксели) по верху рамки. */
    static float[] avatarTap(int top, int w) { float k = w / 720f; return new float[]{57 * k, top + 47 * k}; }
    /** Число общей мощи под аватаром (на кадрах: BlueStacks «143,106,098» y 112, телефон «141,542,585» y 188). */
    /** Корона VIP под аватаром (лента «VIP N» ≈ top+212…262, x 15…105 при 720): середина короны над лентой. */
    static float[] vipTap(int top, int w) { float k = w / 720f; return new float[]{55 * k, top + 195 * k}; }
    /** Корона VIP на месте (не закрыта): вокруг точки нажатия больше половины тёплых (золото/красное) пикселей. */
    static boolean vipCrown(int[] argb, int w, int h, int top) {
        if (top < 0) return false;
        float[] p = vipTap(top, w); int rr = Math.max(3, Math.round(8 * w / 720f)), warm = 0, all = 0;
        for (int dy = -rr; dy <= rr; dy += 2) for (int dx = -rr; dx <= rr; dx += 2) {
            int x = Math.round(p[0] + dx), y = Math.round(p[1] + dy);
            if (x < 0 || y < 0 || x >= w || y >= h) continue;
            int c = argb[y * w + x], cr = (c >> 16) & 255, cb = c & 255;
            all++; if (cr >= 150 && cr - cb >= 60) warm++;
        }
        return all > 0 && warm * 2 >= all;
    }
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
            boolean cut = bh < 38 * k && goldLineBelow(argb, w, rw, rh, b[3], k); // низ стрелки под золотой полосой затемнён
            if (bw < 50 * k || bw > 95 * k || bh < (cut ? 30 : 38) * k || bh > 75 * k || bw < 1.05 * bh || bw > (cut ? 2.1 : 1.7) * bh) continue;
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
            // у срезанной стрелки середина — как у целой (верх + 26 px), чтобы заголовок искался на том же месте
            return new float[]{(b[0] + b[2]) / 2f, cut ? b[1] + 26 * k : (b[1] + b[3]) / 2f};
        }
        return null;
    }

    /**
     * «Зал специализации» Статуи лорда (скриншот игрока 16.12): поперёк шапки идёт золотая полоса (2 px), а всё под
     * ней затемнено (белое 220,250,255 → серое ~146,154,154) — от белой стрелки «←» остаётся верхняя часть 70×36
     * (на других окнах стрелка 70×50, середина на 26 px ниже верха). Если сразу под пятном (≤ 6 px при ширине 720)
     * есть строка такой полосы (≥ половины ширины зоны поиска тёплые: r &gt; 120, r−b &gt; 40, g−b &gt; 15 — с запасом на
     * JPEG), допускается высота от 30 px и ширина до 2,1 высоты. Остальные проверки формы те же.
     */
    private static boolean goldLineBelow(int[] argb, int w, int rw, int rh, int bottom, float k) {
        for (int y = bottom + 1; y <= Math.min(rh - 1, bottom + Math.round(6 * k)); y++) {
            int n = 0;
            for (int x = 0; x < rw; x++) if (gold(argb[y * w + x])) n++;
            if (n >= rw / 2) return true;
        }
        return false;
    }
    private static boolean gold(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r > 120 && r - b > 40 && g - b > 15;
    }

    /**
     * Кольцо круглых синих кнопок вокруг нажатого здания (Святилище: Подробнее · Щит · Облик · Выживший; Статуя лорда:
     * две кнопки с книгами). Признак: ≥ 2 синих круга диаметром 40–80 px (при ширине 720) почти одного размера, рядом
     * друг с другом по горизонтали (50–260 px) и почти на одной высоте (≤ 50 px). Подписи под кнопками срезают низ
     * круга, поэтому высота пятна может быть меньше ширины. Столбец кнопок окна (одинаковый x) кольцом не считается.
     */
    static boolean ringButtons(int[] argb, int w, int h) { return ringButtonCenters(argb, w, h).size() >= 2; }

    /**
     * Центры кнопок кольца (пиксели кадра) слева направо; пусто — кольца нет. Кнопка входит в кольцо, если у неё есть
     * соседка того же размера на 50–260 px по горизонтали и ≤ 50 px по вертикали (16.12: нужна вторая кнопка
     * кольца Святилища — «Щит»).
     */
    static java.util.List<float[]> ringButtonCenters(int[] argb, int w, int h) {
        java.util.List<float[]> out = new java.util.ArrayList<>();
        if (argb == null || w < 200 || h < w) return out;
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
        boolean[] inRing = new boolean[circles.size()];
        for (int i = 0; i < circles.size(); i++) for (int j = i + 1; j < circles.size(); j++) {
            int[] a = circles.get(i), b = circles.get(j);
            float aw = a[2] - a[0] + 1, bw = b[2] - b[0] + 1;
            float dx = Math.abs((a[0] + a[2]) - (b[0] + b[2])) / 2f, dy = Math.abs(a[1] - b[1]);
            if (Math.min(aw, bw) < 0.75f * Math.max(aw, bw)) continue;
            if (dx >= 50 * k && dx <= 260 * k && dy <= 50 * k) { inRing[i] = true; inRing[j] = true; }
        }
        for (int i = 0; i < circles.size(); i++) if (inRing[i]) {
            int[] b = circles.get(i); int bw = b[2] - b[0] + 1;
            out.add(new float[]{(b[0] + b[2]) / 2f, b[1] + bw / 2f}); // верх круга + радиус: подпись снизу срезает пятно
        }
        java.util.Collections.sort(out, (a, b) -> Float.compare(a[0], b[0]));
        return out;
    }

    /**
     * Белая стрелка «›» у правого края окна на весь экран (16.12: окно статуй Храма — следующая статуя). Центр в
     * пикселях или null. Признаки: светлое пятно 20–50 × 28–64 px (при ширине 720, стрелка ≈ 40×42 с голубой
     * тенью), не шире высоты, заполнено на 25–70 %; верх и низ пятна — слева, середина — справа (уголок вправо). Ищется на 85–99 % ширины, 35–80 % высоты.
     */
    static float[] nextChevron(int[] argb, int w, int h) {
        if (argb == null || w < 200 || h < w) return null;
        float k = w / 720f;
        int x0 = Math.round(0.85f * w), x1 = Math.round(0.99f * w), y0 = Math.round(0.35f * h), y1 = Math.round(0.8f * h);
        int rw = x1 - x0, rh = y1 - y0;
        boolean[] m = new boolean[rw * rh];
        for (int y = 0; y < rh; y++) for (int x = 0; x < rw; x++) {
            int c = argb[(y0 + y) * w + x0 + x];
            m[y * rw + x] = Math.min(Math.min((c >> 16) & 255, (c >> 8) & 255), c & 255) > 170;
        }
        float[] best = null;
        for (int[] b : blobs(m, rw, rh, 0, 0)) {
            int bw = b[2] - b[0] + 1, bh = b[3] - b[1] + 1;
            if (bw < 20 * k || bw > 50 * k || bh < 28 * k || bh > 64 * k || bh < 0.85 * bw) continue;
            double fill = b[4] / (double) (bw * bh);
            if (fill < 0.25 || fill > 0.7) continue;
            int top = rowRight(m, rw, b, b[1] + (int) (0.12 * bh)), mid = rowRight(m, rw, b, b[1] + bh / 2), bot = rowRight(m, rw, b, b[1] + (int) (0.88 * bh));
            if (top < 0 || mid < 0 || bot < 0) continue;
            if (mid - b[0] < 0.8 * bw || top - b[0] > 0.65 * bw || bot - b[0] > 0.65 * bw) continue;
            float[] c = {x0 + (b[0] + b[2]) / 2f, y0 + (b[1] + b[3]) / 2f};
            if (best != null) return null; // две подходящие — не уверен
            best = c;
        }
        return best;
    }
    private static int rowRight(boolean[] m, int rw, int[] b, int y) {
        for (int x = b[2]; x >= b[0]; x--) if (m[y * rw + x]) return x;
        return -1;
    }

    // ---------- заголовки окон (16.12) ----------
    // Белый текст заголовка в сетке ячеек 4×4 px (при ширине 720): доля белых пикселей ячейки. Окна с «←» —
    // заголовок правее стрелки на её высоте; «Усиление» — по центру шапки на высоте крестика. Шаблоны сняты с
    // видео игрока 14.12 (телефон 720x1552); интерфейс окон масштабируется по ширине, поэтому на BlueStacks тот же.
    static final int TITLE_ROWS = 12;
    /** Свой заголовок на кадрах видео 0,93–1,0, чужие ≤ 0,75 (две статуи между собой) и ≤ 0,60 (другие окна). */
    static final double TITLE_MIN = 0.82;
    /** «Статуя воина» */
    static final String T_STATUE_W = "78:000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000038990000000000000000000000000000000000000000000000000000000000000000000000000196000777502773077754501713677000177730377501703730720620277300000000000000000292000286201268028623914808549000291570841922908850920920126800000000000000000292000075016689007500836507669000297850920752936750999921668900000000000000000087220075058069007500589103859000291580841922981750921925815900000000000000000037980075027867007500196008329000277740388602970750920822786700000000000000000000000000000000000000592000000000000000000000000000000000000000000000000000000000000000000000000000730000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000";
    /** «Статуя рейнджера» (игра сжимает длинный заголовок) */
    static final String T_STATUE_R = "78:000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000026710000000000000000000000000000000000545000000000000000000000000000000000000194215551055215532303214530005451035402215213032035511405041155205352015510000290002851026615822808365670009366281725568527075073720729280653709356012840000290000720578702700838058870009037287615567529785080720699960777409027177850000186510720846702700595027570009365284505937527075385861819182664309466283850000014510310252301300292032230009351025302503213032575592305032135209351033220000000000000000000000950000000009000000000000000000220050000000000009000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000";
    /** «Статуя колдуна» */
    static final String T_STATUE_C = "78:000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000038990000000000000000000000000000000000000000000000000000000000000000000000000196000777502773077754501713677000170550577300677500777307304517007103772000000292000286201268028623914808549000292912923900946702927507608329119201267000000292000075016689007500836507669000299702901920915703807503829129999227587000000087220075058069007500589103859000292842923903805706727610886029119257067000000037980075027867007500197008329000290670588405303509877920693029009238765000000000000000000000000000592000000000000000000000000009200921770000000000000000000000000000000000000000730000000000000000000000000002000213610000000000000000000000000000000025575000000000000000000000000000000000000000000000000000000000";
    /** «Зал чести» */
    static final String T_HALL = "48:000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000036530000000000000000000000000000000000000000000032680015200122210002102101331013312222021022000012670025840297920008209518566077515887075399000037850145860370720008319529569092000570075769000000290672770570720006989529322093000570077659000057880685872840720000009518765058730570079259000022210022111200210000002101221002210120022012000000000000000000000000000000000000000000000000000";
    /** «Список выживших» */
    static final String T_SURVIVORS = "90:000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003662000000000000000000000000000000000000000000000000000000000000000000000000000000000000059552122220120121014300352002112000122200200002021020120210220122200201201202102202101200077000297792290795196506758309275000585832900009058092750753990575932905705707529904818400077000290092292685380008507509681000585922965329008797810757590575912905705707565900797000078000290092296275390008507509683000572842935929039696930777390562842905705707772900797000039873290092297075188705859209257000585842956829066092680793590585832978978707932904818400001221120021121021012200221002112000122101222112021021120220120122101222222202201202102200000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000";
    /** «Усиление» (окно «Щит» Святилища, по крестику) */
    static final String T_BOOST = "40:000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000081360000000000000000000000000000000000005472177050650577057715225252732772000000188055007267071708472766727665666500000017303600772718070831075572865566010000003400156054252303026505225171331651000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000";

    /** «Зал специализации» (Статуя лорда → «Специализация»; скриншот игрока 16.12, под шапкой — золотая полоса) */
    static final String T_LORD = "96:000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000057730000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000022680025310122210001451122220035410210210210220035300122211201211452003530021021021022011022000012660025850295820006741297790383740920720753970035830385922906951258003583092095073397055199000025860155870370720009200290090585850920720757470155850560922917750676025585092095073747055559000000120232530340520006200160050242200610410433130332420220511522320234033242051052042313032405000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000";
    /** «Зал специализации» после анимации (отчёт 1.0.71, BlueStacks): плашка заголовка непрозрачная; T_LORD снят на переходе (оранжевая черта по низу букв). */
    static final String T_LORD2 = "96:000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000057730000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000022680025400122210001451122221035400210210210220035300132210211211452003530021021021022012022100012760035840285920007751297792383740920750753990035840385920926951359003584092075075299057189200047860155850470720009200290292585860920750756590155850570921938750476015585092075075659057459200000390662750560720009300290292572210920750777290762750650920973650238176275093075077829058819200087870687952830720005973290292297750999992793290687852930920980552778168795099999279329059609200022200021111200210000221120020012200222492220120021111100210220211221002111022229222112012102100000000000000000000000000000000000000000151000000000000000000000000000000000000005100000000000000";
    /** «Навык специализации» (дерево узлов лорда; скриншоты игрока 16.12, низ и верх дерева) */
    /** «Зал реликвий» (видео игрока 16.12, BlueStacks; на телефоне 08.12 — 0,95; «Зал чести» — 0,69) */
    static final String T_RELICS = "56:000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000377500000000000000000000000000000000000000000000000000002259101551002221000233510135200222201202211202103321021012570015770095850005847706739207679057199229182096680750277711457701905500056039096592072590574392298700957507500019248267038055000570390852201915905871922959109458076067881397870850550005958605877067059059509229076097870790122100221202001100057221002210210120121021120120222002200000000000000000000570000000000000000000000000000000000";
    /** «Исследовательская лаборатория» (видео 14.12, телефон; BlueStacks 16.12 — 0,96; окна веток — ≤ 0,56) */
    static final String T_LAB = "80:000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000220351000000000000000000000000000000000000000000000000000000000000000000000000005618920121012200221002210022200022001220002200101002210022210100001210001101210055369219521863038790575800978207575076670068707983475800979229000196209182036820558292570029000552907759128072290280766602569009207759218082295525700097601458505870924800291006529076220360731903807548083490092066220370722926647000968157275059409218851786281280397709999806883078870776900820387708307229785188509065386850120000000000000000000000092029000000000000000000000000000000001100000010000000000000000000000000000000000200120000000000000000000000000000000000000000000000000";
    /** Имя ворона «Искры войны» в Гнезде ворона — оранжевое, шаблон тёплого текста (телефон 08.12; BlueStacks 16.12 — 0,98).
     *  На вкладке «Чертеж эпиграфа» заголовок другой («Чертеж эпиграфа Ворона») — поэтому нижние вкладки (btabs)
     *  сверяют только стрелку, см. ScriptRunner. */
    static final String T_CROW = "o48:000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000002730377300000000000000000000000000000000000000002950799500021000000000101200000000000000000000002951989302899407606805989960000000000000000000002955859206832109749405951791000000000000000000002959639309700009988005920592000000000000000000002989229509800009889505920592000000000000000000002997029506955209718805962891000000000000000000002993029402688308605925979950000000000000000000000000000000000000000005920000000000000000000000000000000000000000000005920000";
    static final String T_LORD_TREE = "110:000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000270035000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000002900570035200222101100012021120000353022221015510110120120221025410022210210220353001541012012012022102012100029558700359209468055000570926600048530987850855705505705708920257600958507539902382015770570570270892190695000295587025592096760587615709891000650009207529579055057057359204579019075075749037710457905705702736920917750002900570852920935805627557096850005600092075293210550570577192482690380750777290127448269057057029719209737500029005708779209777058584560923810039750920750787505878935960923877808507507932905783387890597893296092198075000120012012121022200122201102112100012102102100221012227512102102212020011022012022200221201222751210210210210000000000000000000000000000000000000000000000000000000032000000000000000000000000000000000000003200000000000000";

    /**
     * Кнопки окна, которые шаг visit может нажать (open.button): одна кнопка, узнанная по шаблону белых ячеек 4×4 px
     * (при ширине 720) в своей зоне кадра. Не узнана (корреляция ниже {@link #BUTTON_MIN}) — ничего не нажимается.
     * «lord_skill» — «Навык специализации» справа внизу «Зала специализации» (значок открытой книги и подпись в три
     * строки). Рядом «Улучшить» (тратит опыт) — его зона левее, шаблон книги с ним не совпадает.
     */
    static final String[] BUTTON_NAMES = {"lord_skill"};
    /** Прокруток дерева лорда за заход (LordReader.Walk): к верху (ряд 60) и, если начало не видно, — к низу (ряд 1). */
    static final int LORD_DRAGS = 12;
    static final double BUTTON_MIN = 0.80;
    /** «Навык специализации»: колонки x строки, ячейки 4 px; книга — верхние 9 строк. */
    static final String T_BTN_LORD_SKILL = "24x27:000000000000000000000000000000000000000000000000000001797410147961000000000002999980899992000000000024999990999992300000000024999990999992400000000024999990999992400000000024999990999992400000000013999991999992400000002033433620544961200000004262114141221212213000003040325143323312242000002040324052323412203000000000000000000000000000000000000000000000000000100000110000000000210000004242230302030420040224002043110202032222260302212031320223242223240402000000000000200000000000000000000000000000000000101012002101010101010100215002000402020316021400222003130302020212022200322023132303251302031200000000000000002000000000000000000000000000000000";
    /** Окно, где кнопка должна быть, и куда нажимать от левого верхнего угла шаблона (единицы 720): середина книги. */
    static String buttonTemplate(String name) { return "lord_skill".equals(name) ? T_BTN_LORD_SKILL : null; }
    static float[] buttonZone(String name) { return "lord_skill".equals(name) ? new float[]{0.60f, 0.55f, 1f, 0.97f} : null; }
    static float[] buttonTap(String name) { return "lord_skill".equals(name) ? new float[]{47, 23} : null; }

    /**
     * Поиск кнопки name в её зоне: {x, y, корреляция} — точка нажатия в пикселях кадра; null — кнопки нет.
     * Шаг поиска 2 px (720), доли белого по ячейкам считаются через интегральное изображение.
     */
    static float[] findButton(int[] argb, int w, int h, String name) {
        String tpl = buttonTemplate(name); float[] zone = buttonZone(name), tap = buttonTap(name);
        if (tpl == null || argb == null || w < 200 || h < w) return null;
        int colon = tpl.indexOf(':'), xi = tpl.indexOf('x');
        int cols = Integer.parseInt(tpl.substring(0, xi)), rows = Integer.parseInt(tpl.substring(xi + 1, colon));
        float[] t = new float[cols * rows];
        for (int i = 0; i < t.length; i++) t[i] = (tpl.charAt(colon + 1 + i) - '0') / 9f;
        float k = w / 720f, cell = 4 * k;
        int zx0 = Math.round(zone[0] * w), zy0 = Math.round(zone[1] * h), zx1 = Math.round(zone[2] * w), zy1 = Math.round(zone[3] * h);
        int zw = zx1 - zx0, zh = zy1 - zy0;
        if (zw < cols * cell || zh < rows * cell) return null;
        int[] ii = new int[(zw + 1) * (zh + 1)];
        for (int y = 0; y < zh; y++) {
            int run = 0;
            for (int x = 0; x < zw; x++) {
                int c = argb[(zy0 + y) * w + zx0 + x];
                if (Math.min(Math.min((c >> 16) & 255, (c >> 8) & 255), c & 255) > 200) run++;
                ii[(y + 1) * (zw + 1) + x + 1] = ii[y * (zw + 1) + x + 1] + run;
            }
        }
        float[] v = new float[cols * rows];
        double best = -1; float bx = 0, by = 0; float step = Math.max(1f, 2 * k);
        for (float oy = 0; oy + rows * cell <= zh; oy += step) for (float ox = 0; ox + cols * cell <= zw; ox += step) {
            for (int r = 0; r < rows; r++) for (int c = 0; c < cols; c++) {
                int xa = Math.round(ox + c * cell), xb = Math.round(ox + (c + 1) * cell), ya = Math.round(oy + r * cell), yb = Math.round(oy + (r + 1) * cell);
                int n = (xb - xa) * (yb - ya);
                int white = ii[yb * (zw + 1) + xb] - ii[ya * (zw + 1) + xb] - ii[yb * (zw + 1) + xa] + ii[ya * (zw + 1) + xa];
                v[r * cols + c] = n <= 0 ? 0 : white / (float) n;
            }
            double sc = pearson(v, t);
            if (sc > best) { best = sc; bx = ox; by = oy; }
        }
        if (best < BUTTON_MIN) return null;
        return new float[]{zx0 + bx + tap[0] * k, zy0 + by + tap[1] * k, (float) best};
    }

    /** Доли белого по ячейкам: cols×TITLE_ROWS, левый край left, середина по высоте cy (пиксели кадра). */
    static float[] titleCells(int[] argb, int w, int h, float left, float cy, int cols) { return titleCells(argb, w, h, left, cy, cols, false); }
    /** warm — светлый тёплый текст (оранжевое имя ворона, 16.12): r > 200 и g > 100; белый тоже считается. */
    static float[] titleCells(int[] argb, int w, int h, float left, float cy, int cols, boolean warm) {
        float k = w / 720f, cell = 4 * k;
        float[] out = new float[cols * TITLE_ROWS];
        float top = cy - TITLE_ROWS * cell / 2;
        for (int r = 0; r < TITLE_ROWS; r++) for (int c = 0; c < cols; c++) {
            int xa = Math.round(left + c * cell), ya = Math.round(top + r * cell), xb = Math.round(left + (c + 1) * cell), yb = Math.round(top + (r + 1) * cell);
            int n = 0, white = 0;
            for (int y = Math.max(0, ya); y < Math.min(h, yb); y++) for (int x = Math.max(0, xa); x < Math.min(w, xb); x++) {
                int p = argb[y * w + x]; n++;
                if (warm ? ((p >> 16) & 255) > 200 && ((p >> 8) & 255) > 100 : Math.min(Math.min((p >> 16) & 255, (p >> 8) & 255), p & 255) > 200) white++;
            }
            out[r * cols + c] = n == 0 ? 0 : white / (float) n;
        }
        return out;
    }

    /** Шаблон как строка: число колонок, ':' и по символу '0'…'9' на ячейку (доля белого × 9). */
    static String titleTemplate(int[] argb, int w, int h, float left, float cy, int cols) { return titleTemplate(argb, w, h, left, cy, cols, false); }
    /** warm — шаблон с приставкой «o» (тёплый текст, см. {@link #titleCells(int[], int, int, float, float, int, boolean)}). */
    static String titleTemplate(int[] argb, int w, int h, float left, float cy, int cols, boolean warm) {
        float[] v = titleCells(argb, w, h, left, cy, cols, warm);
        StringBuilder sb = new StringBuilder().append(warm ? "o" : "").append(cols).append(':');
        for (float f : v) sb.append((char) ('0' + Math.round(f * 9)));
        return sb.toString();
    }

    static final String[] T_TEMPLE = {T_STATUE_W, T_STATUE_R, T_STATUE_C};

    /** Заголовок совпал хотя бы с одним из шаблонов (порог {@link #TITLE_MIN}). */
    static boolean titleIs(int[] argb, int w, int h, float[] anchor, String... tpls) {
        if (anchor == null) return false;
        for (String t : tpls) if (titleScore(argb, w, h, anchor[0], anchor[1], t) >= TITLE_MIN) return true;
        return false;
    }

    /** Лучшая корреляция заголовка с шаблоном при сдвигах до ±8 px. */
    static double titleScore(int[] argb, int w, int h, float left, float cy, String tpl) { return titleScore(argb, w, h, left, cy, tpl, -1); }
    /**
     * clipY ≥ 0 — верхняя рамка бегущей строки (кадр, px): ряды шаблона, заходящие ниже clipY − 2, не сравниваются.
     * Меньше {@link #TITLE_MIN_ROWS} рядов выше рамки — заголовок не сверяется (0).
     */
    static double titleScore(int[] argb, int w, int h, float left, float cy, String tpl, int clipY) {
        boolean warm = tpl.startsWith("o");
        if (warm) tpl = tpl.substring(1);
        int colon = tpl.indexOf(':');
        int cols = Integer.parseInt(tpl.substring(0, colon));
        String cells = tpl.substring(colon + 1);
        if (cells.length() != cols * TITLE_ROWS) throw new IllegalArgumentException("bad title template");
        float[] t = new float[cells.length()];
        for (int i = 0; i < t.length; i++) t[i] = (cells.charAt(i) - '0') / 9f;
        float k = w / 720f; double best = -1;
        for (int dy = -8; dy <= 8; dy += 2) for (int dx = -8; dx <= 8; dx += 2) {
            float[] v = titleCells(argb, w, h, left + dx * k, cy + dy * k, cols, warm);
            int rows = TITLE_ROWS;
            if (clipY >= 0) { // ряды целиком выше рамки (с запасом 2 px): r-й ряд кончается на top + (r + 1) · cell
                float cell = 4 * k, top = cy + dy * k - TITLE_ROWS * cell / 2;
                rows = Math.max(0, Math.min(TITLE_ROWS, (int) Math.floor((clipY - 2 * k - top) / cell)));
                if (rows < TITLE_MIN_ROWS) continue;
            }
            best = Math.max(best, rows == TITLE_ROWS ? pearson(v, t)
                : pearson(java.util.Arrays.copyOf(v, rows * cols), java.util.Arrays.copyOf(t, rows * cols)));
        }
        return best;
    }
    /** Сколько рядов шаблона (из {@link #TITLE_ROWS}) нужно выше бегущей строки, чтобы сверять заголовок. */
    static final int TITLE_MIN_ROWS = 7;
    /** Порог заголовка, сверенного только по рядам выше бегущей строки. */
    static final double TITLE_MIN_CLIPPED = 0.90;
    /**
     * Полоса бегущей строки (от верхней рамки clipY вниз ≈ 0.05 h) задевает полосу заголовка с серединой cy (12 рядов
     * по 4 ед. 720 и сдвиг поиска ±8). Строка далеко выше («Усиление»: заголовок y≈231) или ниже — заголовок целиком.
     */
    static boolean tickerCutsTitle(int clipY, float cy, int w, int h) {
        float k = w / 720f, half = TITLE_ROWS * 2 * k + 8 * k;
        return clipY <= cy + half && clipY + 0.05f * h >= cy - half;
    }

    /**
     * Верхняя золотая рамка бегущей строки (кадр, px) или −1. Те же признаки, что {@link HeroScreen#hasTallTickerRules}:
     * две тонкие золотые полосы во всю ширину на высоте полосы друг от друга, между ними темно.
     */
    static int tickerRuleTop(int[] argb, int w, int h) {
        if (w < 64 || h < 64) return -1;
        boolean is169 = (w / (float) h) > 0.51f;
        int y0 = Math.round((is169 ? .02f : .06f) * h), y1 = Math.round((is169 ? .12f : .14f) * h);
        int x0 = Math.round(.02f * w), x1 = Math.round(.98f * w), n = x1 - x0;
        float[] frac = new float[y1 - y0];
        for (int y = y0; y < y1; y++) {
            int gold = 0;
            for (int x = x0; x < x1; x++) {
                int c = argb[y * w + x], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                if (r >= 150 && g >= 110 && b <= 120 && r - b >= 60) gold++;
            }
            frac[y - y0] = gold / (float) n;
        }
        int minGap = Math.round(.028f * h), maxGap = Math.round(.048f * h);
        for (int a = 0; a < frac.length; a++)
            for (int b = a + minGap; b <= Math.min(frac.length - 1, a + maxGap); b++)
                if (Math.max(frac[a], frac[b]) >= .45f && Math.min(frac[a], frac[b]) >= .20f && frac[(a + b) / 2] < .10f) return y0 + a;
        return -1;
    }
    private static double pearson(float[] a, float[] b) {
        double sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0; int n = a.length;
        for (int i = 0; i < n; i++) { sa += a[i]; sb += b[i]; saa += a[i] * a[i]; sbb += b[i] * b[i]; sab += a[i] * b[i]; }
        double va = saa - sa * sa / n, vb = sbb - sb * sb / n;
        return va <= 1e-9 || vb <= 1e-9 ? 0 : (sab - sa * sb / n) / Math.sqrt(va * vb);
    }
    /** Левый край заголовка окна со стрелкой «←» (центр стрелки arrow) и его середина по высоте. */
    static float[] arrowTitleAnchor(float[] arrow, int w) { float k = w / 720f; return new float[]{arrow[0] + 62 * k, arrow[1]}; }
    /** Левый край заголовка «Усиление» по крестику окна. */
    static float[] crossTitleAnchor(float[] cross, int w) { float k = w / 720f; return new float[]{cross[0] - 380 * k, cross[1]}; }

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
