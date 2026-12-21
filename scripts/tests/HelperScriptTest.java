package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * Скрипты Помощника (14.12): разбор/проверка JSON, геометрия щипка и проведений, змейка, разница кадров,
 * git-sha загрузки и точка кнопки «Мир/Территория» на настоящих кадрах (20:9 и 16:9). JVM, без телефона.
 * args: assetsDir rawDir repoScriptsDir assetScriptsDir
 */
public class HelperScriptTest {
    static int n;
    static void ok(boolean b, String why) { if (!b) throw new AssertionError(why); n++; System.out.println("OK  " + why); }
    static Bitmap load(File f) throws Exception {
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
            int w = in.readInt(), h = in.readInt(); int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++) p[i] = 0xff000000 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            return new Bitmap(w, h, p);
        }
    }
    static int[] pixels(Bitmap b) { int[] p = new int[b.getWidth() * b.getHeight()]; b.getPixels(p, 0, b.getWidth(), 0, 0, b.getWidth(), b.getHeight()); return p; }
    static String read(File f) throws IOException { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }
    static boolean rejects(String json, String expectPart) {
        try { HelperScript.parse(json, "test"); return false; }
        catch (IllegalArgumentException e) { System.out.println("    отказ: " + e.getMessage()); return expectPart == null || e.getMessage().contains(expectPart); }
    }
    static String wrap(String steps) { return "{\"schema\":1,\"id\":\"t\",\"title\":\"Тест\",\"version\":1,\"steps\":[" + steps + "]}"; }

    public static void main(String[] a) throws Exception {
        File raw = new File(a[1]), repoDir = new File(a[2]), assetDir = new File(a[3]);

        // --- скрипты в репозитории и встроенные ---
        File[] repo = repoDir.listFiles((d, name) -> name.endsWith(".json"));
        File[] assets = assetDir.listFiles((d, name) -> name.endsWith(".json"));
        ok(repo != null && repo.length > 0 && assets != null && assets.length > 0, "есть скрипты в helper_scripts/ и assets/scripts/");
        java.util.Map<String, Integer> repoVersions = new java.util.HashMap<>();
        for (File f : repo) {
            ok(HelperScript.validFileName(f.getName()), "имя файла допустимо: " + f.getName());
            HelperScript s = HelperScript.parse(read(f), "repo");
            ok(f.getName().equals(s.id + ".json"), "имя файла = id: " + f.getName());
            repoVersions.put(s.id, s.version);
        }
        for (File f : assets) {
            HelperScript s = HelperScript.parse(read(f), "asset");
            ok(repoVersions.containsKey(s.id) && repoVersions.get(s.id) >= s.version, "встроенный " + s.id + " v" + s.version + " не новее GitHub-версии");
        }
        HelperScript city = HelperScript.parse(read(new File(repoDir, "city_sweep.json")), "repo");
        ok("scene".equals(city.steps.getJSONObject(0).getString("op")) && "CITY".equals(city.steps.getJSONObject(0).getString("want")), "обход города начинается с определения сцены → город");
        // 16.12 (игрок после 1.0.68): маршрут по зданиям — Храм → Зал чести → Резиденция → Святилище; змейки и разведки нет.
        StringBuilder route = new StringBuilder();
        for (int i = 0; i < city.steps.length(); i++) {
            JSONObject st = city.steps.getJSONObject(i);
            ok(!"sweep".equals(st.getString("op")) && !"probe".equals(st.getString("op")), "обход города: шаг " + (i + 1) + " — не змейка и не разведка");
            if ("visit".equals(st.getString("op"))) route.append(route.length() == 0 ? "" : ",").append(st.getString("key"));
        }
        ok("temple,hall,res,sanct,lord,relics,crow,lab".equals(route.toString()), "маршрут: Храм → Зал чести → Резиденция → Святилище → Статуя лорда → Зал реликвий → Гнездо ворона → Лаборатория (" + route + ")");
        // 15.12: «Обход города» — один большой скрипт (разведка зданий слита в него), отдельной разведки нет.
        ok(!new File(repoDir, "city_buildings_recon.json").exists(), "отдельного скрипта разведки нет — всё в «Обходе города»");
        // 17.12: «Обход города» разбит на подскрипты (profile + 8 зданий) + сам city_sweep для «Авто».
        ok(new File(repoDir, "city_profile.json").exists(), "подскрипт «Профиль» есть");
        String[] subIds = {"city_profile","city_temple","city_hall","city_res","city_sanct","city_lord","city_relics","city_crow","city_lab"};
        for (String sid : subIds) {
            HelperScript sub = HelperScript.parse(read(new File(repoDir, sid + ".json")), "repo");
            ok(sid.equals(sub.id) && sub.steps.length() == 2, "подскрипт " + sid + ": 2 шага (город → заход)");
            ok("scene".equals(sub.steps.getJSONObject(0).getString("op")) && "CITY".equals(sub.steps.getJSONObject(0).getString("want")), "подскрипт " + sid + " начинается с города");
            ok("visit".equals(sub.steps.getJSONObject(1).getString("op")) || "profile".equals(sub.steps.getJSONObject(1).getString("op")), "подскрипт " + sid + ": второй шаг — visit/profile");
        }
        int scriptFiles = 0;
        for (File f : repoDir.listFiles()) if (f.getName().endsWith(".json")) scriptFiles++;
        // 19.12: к публикуемым добавлены два скрипта переодевания героев (схема 7).
        ok(scriptFiles == subIds.length + 3, "в helper_scripts: «Обход города» + " + subIds.length
            + " подскриптов + 2 скрипта переодевания (обход героев встроен в APK)");
        ok(new JSONObject(read(new File(repoDir, "city_sweep.json"))).getInt("schema") == 5, "обход города — схема 5 (шаг visit; APK 1.0.68 его отклонит и оставит встроенный)");
        // 17.12: схема 6 — шаг run (наборы скриптов).
        ok(rejects(wrap("{\"op\":\"run\",\"id\":\"city_temple\"}"), "схеме 6"), "run в схеме 1 — отказ (нужен APK с наборами)");
        ok(HelperScript.parse(wrap("{\"op\":\"run\",\"id\":\"city_temple\"}").replace("\"schema\":1", "\"schema\":6"), "test").steps.length() == 1, "run в схеме 6 — принят");
        ok(rejects(wrap("{\"op\":\"run\"}").replace("\"schema\":1", "\"schema\":6"), "run.id"), "run без id — отказ");
        ok(rejects(wrap("{\"op\":\"run\",\"id\":\"bad id!\"}").replace("\"schema\":1", "\"schema\":6"), "run.id"), "run с недопустимым id — отказ");
        ok("profile".equals(city.steps.getJSONObject(1).getString("op")), "обход города: сразу после «город» — профиль (аватар → мощь → «Подробности мощи»), до отдаления");

        // --- отказы ---
        ok(rejects("{\"schema\":8,\"id\":\"t\",\"title\":\"x\",\"version\":1,\"steps\":[{\"op\":\"wait\",\"ms\":1}]}", "схемы"), "чужая версия схемы — отказ (нужно обновить APK)");
        // 19.12: схема 7 — шаги переодевания gear_transfer/gear_restore.
        ok(HelperScript.parse("{\"schema\":7,\"id\":\"t\",\"title\":\"x\",\"version\":1,\"steps\":[{\"op\":\"gear_transfer\"}]}", "test").steps.length() == 1, "gear_transfer в схеме 7 — принят");
        ok(rejects("{\"schema\":6,\"id\":\"t\",\"title\":\"x\",\"version\":1,\"steps\":[{\"op\":\"gear_transfer\"}]}", "схеме 7"), "gear_transfer в схеме 6 — отказ (нужен обновлённый APK)");
        // --- разведка зданий (схема 2, шаг probe) ---
        String probeOk = "{\"op\":\"probe\",\"key\":\"bld\",\"max\":6}";
        ok(rejects(wrap(probeOk), "схеме 3"), "probe в схеме 1 — отказ (старый APK такой скрипт не знает)");
        ok(rejects(wrap(probeOk).replace("\"schema\":1", "\"schema\":2"), "схеме 3"), "probe в схеме 2 — отказ (разведка 1.0.66 собирала ресурсы)");
        ok(HelperScript.parse(wrap(probeOk).replace("\"schema\":1", "\"schema\":3"), "test").steps.length() == 1, "probe в схеме 3 — принят");
        ok(HelperScript.parse(wrap("{\"op\":\"wait\",\"ms\":1}").replace("\"schema\":1", "\"schema\":2"), "test") != null, "схема 2 читает и старые шаги");
        ok(rejects(wrap("{\"op\":\"probe\",\"key\":\"bld\",\"max\":13}").replace("\"schema\":1", "\"schema\":3"), "max вне"), "probe: больше 12 зданий за шаг — отказ");
        ok(rejects(wrap("{\"op\":\"probe\",\"key\":\"bld\",\"backs\":9}").replace("\"schema\":1", "\"schema\":3"), "backs вне"), "probe: больше 4 «Назад» — отказ");
        ok(rejects(wrap("{\"op\":\"probe\",\"key\":\"buildings_recon_x\"}").replace("\"schema\":1", "\"schema\":3"), "до 12"), "probe: длинный ключ снимка — отказ");
        ok(rejects(wrap("{\"op\":\"probe\"}").replace("\"schema\":1", "\"schema\":3"), "key"), "probe без ключа — отказ");
        // --- профиль командира (схема 4, шаг profile) ---
        String profOk = "{\"op\":\"profile\",\"key\":\"prof\",\"scrolls\":4}";
        ok(rejects(wrap(profOk).replace("\"schema\":1", "\"schema\":3"), "схеме 4"), "profile в схеме 3 — отказ (APK 1.0.67 его не знает)");
        ok(HelperScript.parse(wrap(profOk).replace("\"schema\":1", "\"schema\":4"), "test").steps.length() == 1, "profile в схеме 4 — принят");
        ok(rejects(wrap("{\"op\":\"profile\",\"key\":\"prof\",\"scrolls\":9}").replace("\"schema\":1", "\"schema\":4"), "scrolls вне"), "profile: больше 8 прокруток — отказ");
        ok(rejects(wrap("{\"op\":\"profile\",\"key\":\"prof\",\"wait\":300}").replace("\"schema\":1", "\"schema\":4"), "wait вне"), "profile: ожидание меньше 0,8 с — отказ");
        ok(rejects(wrap("{\"op\":\"profile\"}").replace("\"schema\":1", "\"schema\":4"), "key"), "profile без ключа — отказ");
        // Кадры видео игрока 14.12 и BlueStacks 1.0.67: рамка аватара и крестик окна.
        {
            Bitmap c14 = load(new File(raw, "prof14_city.raw")), b67 = load(new File(raw, "bs67_probe_base.raw"));
            int t14 = HelperScript.avatarTop(pixels(c14), c14.getWidth(), c14.getHeight()), t67 = HelperScript.avatarTop(pixels(b67), b67.getWidth(), b67.getHeight());
            ok(Math.abs(t14 - 83) <= 2, "телефон: верх рамки аватара y=" + t14 + " (вырез сверху)");
            ok(Math.abs(t67 - 9) <= 2, "BlueStacks: верх рамки аватара y=" + t67);
            float[] pw = HelperScript.powerTap(t14, 720), av = HelperScript.avatarTap(t14, 720);
            ok(Math.abs(pw[1] - 188) <= 8 && pw[0] > 150 && pw[0] < 290, "телефон: точка мощи на числе «141,542,585» (y≈188)");
            ok(Math.abs(av[0] - 57) <= 10 && Math.abs(av[1] - 130) <= 10, "телефон: точка аватара в центре портрета");
            float[] pb = HelperScript.powerTap(t67, 720);
            ok(Math.abs(pb[1] - 112) <= 8, "BlueStacks: точка мощи на числе «143,106,098» (y≈112)");
            for (String nm : new String[]{"bs67_ring_statue", "phone66_ring_statue_zoomed", "phone66_exit_dialog_city", "prof14_profile", "prof14_power_top", "prof14_boost_top", "prof14_popular_popup"}) {
                Bitmap f = load(new File(raw, nm + ".raw"));
                ok(HelperScript.avatarTop(pixels(f), f.getWidth(), f.getHeight()) < 0, nm + ": интерфейс города скрыт/затемнён — аватар не найден (нажатий нет)");
            }
            String[][] crosses = {{"prof14_profile", "662", "338"}, {"prof14_power_top", "666", "379"}, {"prof14_power_scrolled", "666", "379"}, {"prof14_boost_top", "665", "378"}, {"prof14_boost_scrolled", "665", "378"}};
            for (String[] q : crosses) {
                Bitmap f = load(new File(raw, q[0] + ".raw"));
                float[] c = HelperScript.closeCross(pixels(f), f.getWidth(), f.getHeight());
                ok(c != null && Math.abs(c[0] - Integer.parseInt(q[1])) <= 6 && Math.abs(c[1] - Integer.parseInt(q[2])) <= 6, q[0] + ": крестик окна найден");
            }
            for (String nm : new String[]{"prof14_city", "prof14_popular_popup", "bs67_probe_base", "bs67_ring_closed", "bs67_ring_statue", "phone66_r03_c06", "phone66_ring_statue_zoomed", "phone66_win_camp", "phone66_win_rewards", "sweep65_run1_r03_c01", "city_clean_1208", "world_clean_1211", "territory", "world", "roster"}) {
                Bitmap f = load(new File(raw, nm + ".raw"));
                ok(HelperScript.closeCross(pixels(f), f.getWidth(), f.getHeight()) == null, nm + ": крестика нет — нажимать нечего");
            }
        }
        // 15.12 (игрок): «Выйти из игры?» не вызывать — что открылось после здания, узнаётся по кадру:
        // окно с крестиком / окно на весь экран со стрелкой «←» / кольцо синих кнопок (интерфейс скрыт).
        {
            for (String nm : new String[]{"prof14_arrow_statue", "prof14_arrow_hall", "prof14_arrow_survivors", "prof14_arrow_squad", "prof14_arrow_raven", "prof14_arrow_lab", "phone66_win_camp", "roster"}) {
                Bitmap f = load(new File(raw, nm + ".raw")); int[] px = pixels(f);
                float[] ar = HelperScript.backArrow(px, f.getWidth(), f.getHeight());
                float k = f.getWidth() / 720f;
                ok(ar != null && ar[0] / k > 30 && ar[0] / k < 90 && ar[1] < 0.12f * f.getHeight(), nm + ": стрелка «←» окна найдена");
                ok(HelperScript.closeCross(px, f.getWidth(), f.getHeight()) == null && !HelperScript.ringButtons(px, f.getWidth(), f.getHeight()), nm + ":   ни крестика, ни кольца");
            }
            Bitmap pb = load(new File(raw, "prof14_popup_barracks.raw"));
            ok(HelperScript.closeCross(pixels(pb), pb.getWidth(), pb.getHeight()) != null, "окно «Казарма» (поверх города) — крестик найден");
            for (String nm : new String[]{"prof14_ring_sanctuary", "bs67_ring_statue", "phone66_ring_statue_zoomed"}) {
                Bitmap f = load(new File(raw, nm + ".raw")); int[] px = pixels(f);
                ok(HelperScript.ringButtons(px, f.getWidth(), f.getHeight()) && HelperScript.avatarTop(px, f.getWidth(), f.getHeight()) < 0
                    && HelperScript.closeCross(px, f.getWidth(), f.getHeight()) == null && HelperScript.backArrow(px, f.getWidth(), f.getHeight()) == null
                    && !HelperScript.exitDialog(px, f.getWidth(), f.getHeight()) && HelperScript.emptySpot(px, f.getWidth(), f.getHeight()) != null,
                    nm + ": кольцо здания узнано (интерфейс скрыт, окна нет) — закрыть пустым местом, без «Назад»");
            }
            for (String nm : new String[]{"prof14_city", "prof14_profile", "prof14_power_top", "prof14_boost_top", "prof14_popular_popup", "prof14_popup_barracks",
                    "bs67_probe_base", "bs67_ring_closed", "bs67_exit_dialog_ring", "phone66_exit_dialog_city", "phone66_win_rewards", "phone66_probe_base_statue",
                    "phone66_r03_c06", "phone66_antidote_collected", "sweep65_run1_r03_c01", "city_clean_1208", "world_clean_1211", "territory", "world"}) {
                Bitmap f = load(new File(raw, nm + ".raw")); int[] px = pixels(f);
                ok(!HelperScript.ringButtons(px, f.getWidth(), f.getHeight()) && HelperScript.backArrow(px, f.getWidth(), f.getHeight()) == null, nm + ": не кольцо и не окно со стрелкой");
            }
            Bitmap wr = load(new File(raw, "phone66_win_rewards.raw"));
            ok(HelperScript.closeCross(pixels(wr), wr.getWidth(), wr.getHeight()) == null,
                "«Забрать награды» (сиреневый крестик) не узнаётся — разведка остановится со снимком, «Собрать припасы» не нажмёт");
            Bitmap cc = load(new File(raw, "city_clean_1208.raw"));
            ok(Math.abs(HelperScript.avatarTop(pixels(cc), cc.getWidth(), cc.getHeight()) - 9) <= 2, "BlueStacks 12.08: красная точка у аватара не мешает найти рамку");
        }
        ok("scene".equals(city.steps.getJSONObject(city.steps.length() - 1).getString("op")), "обход заканчивается проверкой «город»");
        ok(rejects(wrap("{\"op\":\"exec\",\"cmd\":\"rm\"}"), "неизвестный шаг"), "неизвестный шаг — отказ целиком");
        ok(rejects(wrap("{\"op\":\"tap\",\"x\":1.5,\"y\":0.5}"), "x вне"), "координата вне экрана — отказ");
        ok(rejects(wrap("{\"op\":\"tap\",\"x\":0.01,\"y\":0.5}"), "x вне"), "касание у самого края (стрелка «назад») — отказ");
        ok(rejects(wrap("{\"op\":\"tap\",\"x\":\"0.5\",\"y\":0.5}"), "числом"), "строка вместо числа — отказ");
        ok(rejects(wrap("{\"op\":\"shot\",\"key\":\"../x\"}"), "key"), "опасное имя снимка — отказ");
        ok(rejects(wrap("{\"op\":\"pinch\",\"zoom\":\"out\",\"span_from\":0.1,\"span_to\":0.3}"), "сходиться"), "щипок out с расходящимися пальцами — отказ");
        ok(rejects(wrap("{\"op\":\"scene\",\"want\":\"HEROES\"}"), "CITY"), "неизвестная сцена — отказ");
        ok(rejects(wrap("{\"op\":\"sweep\",\"key\":\"c\",\"step_x\":0.9}"), "step_x"), "шаг обхода, уводящий палец к кнопкам, — отказ");
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 61; i++) many.append(i == 0 ? "" : ",").append("{\"op\":\"wait\",\"ms\":1}");
        ok(rejects(wrap(many.toString()), "шагов больше"), "больше 60 шагов — отказ");
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 4; i++) big.append(i == 0 ? "" : ",").append("{\"op\":\"sweep\",\"key\":\"c\",\"cols\":12,\"rows\":15}");
        ok(rejects(wrap(big.toString()), "слишком много действий"), "бюджет действий ограничивает бесконечный обход");
        ok(rejects("[1,2]", "не JSON"), "не объект — отказ");
        ok(rejects(wrap("{\"op\":\"wait\"}"), "ms"), "wait без ms — отказ");

        // --- git sha загрузки ---
        byte[] hello = "hello\n".getBytes(StandardCharsets.UTF_8);
        ok("ce013625030ba8dba906f756967f9e9ca394464a".equals(HelperScript.gitBlobSha(hello)), "git blob sha как у GitHub (hello)");
        ok(a.length > 4 && a[4].equals(HelperScript.gitBlobSha(Files.readAllBytes(new File(repoDir, "city_sweep.json").toPath()))), "sha city_sweep.json = git hash-object");

        // --- геометрия ---
        float w = 720, h = 1280;
        float[][] p = HelperScript.pinchStrokes(w, h, 0.34, 0.06);
        double startGap = Math.hypot(p[0][0] - p[1][0], p[0][1] - p[1][1]), endGap = Math.hypot(p[0][2] - p[1][2], p[0][3] - p[1][3]);
        ok(endGap < startGap / 3, "щипок out: пальцы сходятся (" + Math.round(startGap) + " → " + Math.round(endGap) + " px)");
        for (float[] s : p) for (int i = 0; i < 4; i += 2) ok(s[i] > 0.1f * w && s[i] < 0.9f * w && s[i + 1] > 0.25f * h && s[i + 1] < 0.75f * h, "палец щипка в центре экрана, не на кнопках: " + s[i] + "," + s[i + 1]);
        ok(Math.abs((p[0][0] + p[1][0]) / 2 - w / 2) < 1 && Math.abs((p[0][3] + p[1][3]) / 2 - h / 2) < 1, "щипок симметричен относительно центра");
        for (String d : new String[]{"right", "left", "down", "up", "up_left"}) {
            float[] g = HelperScript.viewDrag(d, w, h, 0.6, 0.5);
            ok(g[0] >= 0.2f * w - 0.5f && g[2] <= 0.8f * w + 0.5f && g[0] <= 0.8f * w + 0.5f && g[2] >= 0.2f * w - 0.5f
                && Math.min(g[1], g[3]) >= 0.25f * h - 0.5f && Math.max(g[1], g[3]) <= 0.75f * h + 0.5f, "проведение " + d + " при максимальном шаге — в безопасной зоне");
        }
        float[] r = HelperScript.viewDrag("right", w, h, 0.5, 0.35);
        ok(r[2] < r[0], "чтобы увидеть правее, палец идёт справа налево");
        float[] dn = HelperScript.viewDrag("down", w, h, 0.5, 0.35);
        ok(dn[3] < dn[1], "чтобы увидеть ниже, палец идёт снизу вверх");
        float[] ul = HelperScript.viewDrag("up_left", w, h, 0.5, 0.35);
        ok(ul[2] > ul[0] && ul[3] > ul[1], "в левый верхний угол — палец вниз-вправо");
        ok(String.join(",", HelperScript.snakeMoves(3, 2)).equals("right,right,down,left,left"), "змейка 3×2");
        ok(HelperScript.snakeMoves(1, 1).length == 0, "одна клетка — без ходов");
        String key = HelperScript.cellKey("city", 1, 2, 23.4, "_edge");
        ok(key.equals("city_r02_c03_d23_edge") && key.matches("[a-z0-9_]{1,60}"), "имя снимка клетки: " + key);

        // --- настоящие кадры: сцена, кнопка назначения, разница кадров ---
        String[][] frames = {{"territory", "CITY"}, {"world", "WORLD_MAP"}, {"city_clean_1208", "CITY"}, {"world_clean_1211", "WORLD_MAP"}};
        for (String[] f : frames) {
            Bitmap b = load(new File(raw, f[0] + ".raw"));
            int bw = b.getWidth(), bh = b.getHeight();
            ok(f[1].equals(SceneUiCnn.confirmedMainHudScene(b)), f[0] + ": сцена " + f[1]);
            float[] t = SceneUiCnn.destinationTapPoint(b);
            ok(t != null, f[0] + ": кнопка «Мир/Территория» найдена");
            boolean tall = bh / (float) bw > 2.0f;
            float expectY = bh - (tall ? 0.15f : 0.116f) * bw;
            ok(Math.abs(t[1] - expectY) < 0.01f * bw && t[0] > 0.85f * bw && t[0] < 0.94f * bw,
                f[0] + ": касание по иконке кнопки (" + Math.round(t[0]) + "," + Math.round(t[1]) + "), раскладка " + (tall ? "20:9" : "16:9"));
            ok(t[1] < bh - 0.02f * bw, f[0] + ": касание не уходит за низ экрана");
        }
        Bitmap roster = load(new File(raw, "roster.raw"));
        ok(SceneUiCnn.destinationTapPoint(roster) == null && "UNKNOWN".equals(SceneUiCnn.confirmedMainHudScene(roster)), "список героев: не город и не карта → «Назад»");

        Bitmap city0 = load(new File(raw, "territory.raw"));
        Bitmap moved = load(new File(raw, "territory_moved.raw"));
        Bitmap noise = load(new File(raw, "territory_noise.raw"));
        int[] g0 = HelperScript.lumaGrid(pixels(city0), city0.getWidth(), city0.getHeight());
        double dMoved = HelperScript.gridDiff(g0, HelperScript.lumaGrid(pixels(moved), moved.getWidth(), moved.getHeight()));
        double dNoise = HelperScript.gridDiff(g0, HelperScript.lumaGrid(pixels(noise), noise.getWidth(), noise.getHeight()));
        System.out.println("    diff moved=" + dMoved + " noise=" + dNoise);
        ok(dMoved > 7, "сдвиг города на полэкрана — разница " + Math.round(dMoved) + " > порога 7");
        int sMoved = HelperScript.gridStrongCells(g0, HelperScript.lumaGrid(pixels(moved), moved.getWidth(), moved.getHeight()), 35);
        int sNoise = HelperScript.gridStrongCells(g0, HelperScript.lumaGrid(pixels(noise), noise.getWidth(), noise.getHeight()), 35);
        // Синтетическое «облачко» 50×40 px размером с кнопку кольца — для разведки это «вид не вернулся» (осторожно).
        ok(sNoise > 3 && sMoved > 3, "резкие клетки: облачко размером с кнопку " + sNoise + " > 3, сдвиг " + sMoved + " > 3 — следующее здание не нажимается");
        ok(dNoise < 4, "тот же вид с шумом/анимацией — разница " + Math.round(dNoise * 10) / 10.0 + " < 4 (край/упор)");
        // Настоящие кадры 1.0.65 (14.12): над пустым снегом камера сдвинулась на ~370 px, а разница 6.9 < 7 —
        // v1 записал ложный край ряда. Порог скрипта с GitHub должен разделять сдвиг над снегом и настоящий упор.
        // 16.12: змейки в «Обходе города» больше нет; шаг sweep остался в APK — пороги последнего обхода v5.
        double edgeDiff = 4, staticMax = 0, movedMin = 1e9;
        for (String line : new String(Files.readAllBytes(new File(raw, "sweep65_pairs.txt").toPath()), StandardCharsets.UTF_8).split("\n")) {
            if (line.trim().isEmpty()) continue;
            String[] q = line.trim().split(" ");
            Bitmap fa = load(new File(raw, "sweep65_" + q[0] + ".raw")), fb = load(new File(raw, "sweep65_" + q[1] + ".raw"));
            double d = HelperScript.gridDiff(HelperScript.lumaGrid(pixels(fa), fa.getWidth(), fa.getHeight()), HelperScript.lumaGrid(pixels(fb), fb.getWidth(), fb.getHeight()));
            boolean shifted = "1".equals(q[2]);
            int strong = HelperScript.gridStrongCells(HelperScript.lumaGrid(pixels(fa), fa.getWidth(), fa.getHeight()), HelperScript.lumaGrid(pixels(fb), fb.getWidth(), fb.getHeight()), 35);
            ok(shifted ? strong > 3 : strong <= 3, q[0] + " → " + q[1] + ": резких клеток " + strong + (shifted ? " > 3" : " ≤ 3 (вид тот же — для разведки «вернулся»)"));
            if (shifted) movedMin = Math.min(movedMin, d); else staticMax = Math.max(staticMax, d);
            ok(shifted ? d >= edgeDiff : d < edgeDiff, q[0] + " → " + q[1] + ": разница " + Math.round(d * 10) / 10.0 + (shifted ? " ≥ " : " < ") + "порога " + edgeDiff + (shifted ? " (камера сдвинулась)" : " (упор)"));
        }
        ok(staticMax + 1 < edgeDiff && edgeDiff + 2 < movedMin, "запас порога: упор ≤ " + Math.round(staticMax * 10) / 10.0 + ", сдвиг над снегом ≥ " + Math.round(movedMin * 10) / 10.0);
        // 15.12, телефон 720x1560 (1.0.66): упор внизу дал среднее 4.2 ≥ 4 — лишний ряд. Решение «камера сдвинулась»
        // теперь требует и среднее ≥ edge_diff, и медиану > edge_median (анимации меняют немного клеток).
        double edgeMed = 2.5;
        double medStaticMax = 0, medMovedMin = 1e9;
        for (String set : new String[]{"sweep65", "phone66"}) {
            for (String line : new String(Files.readAllBytes(new File(raw, set + "_pairs.txt").toPath()), StandardCharsets.UTF_8).split("\n")) {
                if (line.trim().isEmpty()) continue;
                String[] q = line.trim().split(" ");
                Bitmap fa = load(new File(raw, set + "_" + q[0] + ".raw")), fb = load(new File(raw, set + "_" + q[1] + ".raw"));
                int[] ga = HelperScript.lumaGrid(pixels(fa), fa.getWidth(), fa.getHeight()), gb = HelperScript.lumaGrid(pixels(fb), fb.getWidth(), fb.getHeight());
                boolean shifted = "1".equals(q[2]);
                double med = HelperScript.gridMedianDiff(ga, gb);
                if (shifted) medMovedMin = Math.min(medMovedMin, med); else medStaticMax = Math.max(medStaticMax, med);
                ok(HelperScript.cameraMoved(ga, gb, edgeDiff, edgeMed) == shifted, set + " " + q[0] + " → " + q[1] + ": среднее " + Math.round(HelperScript.gridDiff(ga, gb) * 10) / 10.0
                    + ", медиана " + med + (shifted ? " — камера сдвинулась" : " — упор"));
            }
        }
        ok(medStaticMax + 0.5 <= edgeMed && edgeMed + 2 <= medMovedMin, "запас медианы: упор ≤ " + medStaticMax + ", порог " + edgeMed + ", сдвиг ≥ " + medMovedMin);
        // Колонки змейки: город масштабируется по высоте — на вытянутом экране больше колонок.
        ok(HelperScript.sweepCols(6, 720, 1280) == 6 && HelperScript.sweepCols(6, 1280, 720) == 6, "16:9 — 6 колонок, как раньше");
        ok(HelperScript.sweepCols(6, 720, 1560) == 8 && HelperScript.sweepCols(6, 720, 1600) == 8 && HelperScript.sweepCols(6, 1560, 720) == 8, "720x1560/1600 — 8 колонок (6 не доставали до Лаборатории и Конюшни альянса)");
        ok(HelperScript.sweepCols(1, 720, 1560) == 1 && HelperScript.sweepCols(6, 600, 3000) == 9 && HelperScript.sweepCols(12, 720, 1560) == 12, "множитель ≤ 1,6, не больше 12 колонок");
        // «Выйти из игры?» — синяя «Отмена» и оранжевая «Подтвердить» в одном ряду.
        for (String line : new String(Files.readAllBytes(new File(raw, "phone66_dialog.txt").toPath()), StandardCharsets.UTF_8).split("\n")) {
            if (line.trim().isEmpty()) continue;
            String[] q = line.trim().split(" ");
            Bitmap f = load(new File(raw, "phone66_" + q[0] + ".raw"));
            boolean want = "1".equals(q[1]);
            ok(HelperScript.exitDialog(pixels(f), f.getWidth(), f.getHeight()) == want, q[0] + (want ? ": окно «Выйти из игры?» узнано" : ": окна выхода нет"));
        }
        // 1.0.67 BlueStacks: окно выхода при кольце узнаётся; закрытое кольцо — город, камера сдвинута относительно плана.
        {
            Bitmap ex = load(new File(raw, "bs67_exit_dialog_ring.raw"));
            ok(HelperScript.exitDialog(pixels(ex), ex.getWidth(), ex.getHeight()), "bs67: «Выйти из игры?» при кольце узнано");
            Bitmap rb = load(new File(raw, "bs67_probe_base.raw")), rc = load(new File(raw, "bs67_ring_closed.raw"));
            ok(!HelperScript.exitDialog(pixels(rc), rc.getWidth(), rc.getHeight()), "bs67: закрытое кольцо — не окно выхода");
            ok(HelperScript.cameraMoved(HelperScript.lumaGrid(pixels(rb), rb.getWidth(), rb.getHeight()), HelperScript.lumaGrid(pixels(rc), rc.getWidth(), rc.getHeight()), 4, 2.5),
                "bs67: после кольца камера стоит у здания (сдвиг виден) — нужен новый план, а не продолжение старого");
        }
        // Пустое место для закрытия кольца (игрок 15.12: «нажать на пустое место»): ровный снег, вдали от центра,
        // вне интерфейса. Проверка окна вокруг найденной точки — независимо от детектора: светло и почти без цвета.
        for (String name : new String[]{"phone66_ring_statue_zoomed", "phone66_probe_base_statue", "phone66_r03_c06", "sweep65_run1_r03_c01", "bs67_ring_statue"}) {
            Bitmap f = load(new File(raw, name + ".raw"));
            int[] px = pixels(f); int ew = f.getWidth(), eh = f.getHeight();
            float[] sp = HelperScript.emptySpot(px, ew, eh);
            ok(sp != null, name + ": пустое место найдено");
            float k = ew / 720f;
            ok(Math.hypot(sp[0] / k - 360, sp[1] / k - eh / k / 2) >= 260 && sp[0] / k >= 170 && sp[0] / k <= 550 && sp[1] / k >= 260 && sp[1] / k <= eh / k - 300,
                "  точка " + (int) sp[0] + "," + (int) sp[1] + " — вдали от центра (кольцо) и от интерфейса");
            int colored = 0, cnt = 0;
            for (int y = (int) sp[1] - 30; y <= sp[1] + 30; y += 3) for (int x = (int) sp[0] - 30; x <= sp[0] + 30; x += 3) {
                int c = px[y * ew + x], cr = (c >> 16) & 255, cg = (c >> 8) & 255, cb = c & 255; cnt++;
                if (Math.max(cr, Math.max(cg, cb)) - Math.min(cr, Math.min(cg, cb)) > 45 || cb < cr) colored++;
            }
            ok(colored <= cnt * 0.05, "  вокруг точки снег (цветных " + colored + " из " + cnt + ")");
        }
        for (String name : new String[]{"phone66_exit_dialog_city", "phone66_exit_dialog_ring", "phone66_win_camp", "phone66_win_rewards", "bs67_exit_dialog_ring"}) {
            Bitmap f = load(new File(raw, name + ".raw"));
            ok(HelperScript.emptySpot(pixels(f), f.getWidth(), f.getHeight()) == null, name + ": окно — пустого снега нет (по окну не нажимаем)");
        }
        for (String name : new String[]{"sweep65_run1_r03_c01", "sweep65_run3_r04_c01_bottom", "city_clean_1208", "world_clean_1211", "territory", "world", "roster"}) {
            Bitmap f = load(new File(raw, name + ".raw"));
            ok(!HelperScript.exitDialog(pixels(f), f.getWidth(), f.getHeight()), name + ": окна выхода нет (BlueStacks/16:9)");
        }
        // ===== 16.12: маршрут по зданиям (шаг visit, схема 5) =====
        {
            String v5 = "{\"schema\":5,\"id\":\"t\",\"title\":\"Тест\",\"version\":1,\"steps\":[%s]}";
            String vOk = "{\"op\":\"visit\",\"key\":\"sanct\",\"x\":845,\"y\":672,\"open\":[{\"sub\":\"boost\",\"ring\":1,\"ring_of\":4,\"title\":\"boost\",\"tabs\":[[-510,95],[-95,95]],\"scrolls\":[3,2]}]}";
            ok(HelperScript.parse(String.format(v5, vOk), "test").steps.length() == 1, "visit в схеме 5 — принят");
            ok(rejects(wrap(vOk).replace("\"schema\":1", "\"schema\":4"), "схеме 5"), "visit в схеме 4 — отказ (APK 1.0.68 его не знает)");
            ok(rejects(String.format(v5, vOk.replace("[-95,95]", "[-95,700]")), "dy вне"), "вкладка ниже полосы под заголовком («Купить», «Наем») — отказ");
            ok(rejects(String.format(v5, vOk.replace("\"ring\":1,", "\"ring\":4,")), "ring вне"), "кнопка кольца вне числа кнопок — отказ");
            ok(rejects(String.format(v5, vOk.replace("\"ring_of\":4,", "")), "только вместе"), "ring без ring_of — отказ (число кнопок обязательно сверять)");
            ok(rejects(String.format(v5, vOk.replace("\"boost\",\"tabs\"", "\"shop\",\"tabs\"")), "title:"), "неизвестный заголовок — отказ");
            ok(rejects(String.format(v5, vOk.replace("[3,2]", "[3]")), "массив по числу вкладок"), "scrolls-массив не по числу вкладок — отказ");
            ok(rejects(String.format(v5, vOk.replace("\"x\":845,", "")), "обязательны"), "visit без точки здания — отказ");
            ok(rejects(String.format(v5, vOk.replace("\"y\":672", "\"y\":9000")), "y вне"), "точка вне карты — отказ");
            ok(rejects(String.format(v5, vOk.replace("\"scrolls\":[3,2]", "\"scrolls\":[3,41]")), "вне 0…40"), "больше 40 прокруток — отказ");
            // Свайп по вкладкам: «Обзор» Резиденции — короткий (200), 0 — обычный; вне 120…420 и не по числу вкладок — отказ
            ok(HelperScript.parse(String.format(v5, vOk.replace("\"scrolls\":[3,2]", "\"scrolls\":[3,2],\"swipe\":[200,0]")), "test").steps.length() == 1, "swipe [200, 0] — принят");
            ok(rejects(String.format(v5, vOk.replace("\"scrolls\":[3,2]", "\"scrolls\":[3,2],\"swipe\":[500,0]")), "вне 120…420"), "свайп длиннее 420 — отказ");
            ok(rejects(String.format(v5, vOk.replace("\"scrolls\":[3,2]", "\"scrolls\":[3,2],\"swipe\":[200]")), "массив по числу вкладок"), "swipe-массив не по числу вкладок — отказ");

            // Шаблоны заголовков: свой ≥ TITLE_MIN, чужие окна — "" (по ним шаг visit не читает и закрывает).
            JSONObject rm = new JSONObject(read(new File(repoDir.getAbsoluteFile().getParentFile(), "scripts/fixtures/route_phone14/manifest.json")));
            JSONObject titles = rm.getJSONObject("titles");
            for (String nm : JSONObject.getNames(titles)) {
                String stem = nm.substring(0, nm.length() - 4);
                Bitmap f = load(new File(raw, "route14_" + stem + ".raw")); int[] px = pixels(f);
                String got = HelperScript.titleName(px, f.getWidth(), f.getHeight(), HelperScript.backArrow(px, f.getWidth(), f.getHeight()), HelperScript.closeCross(px, f.getWidth(), f.getHeight()));
                ok(titles.getString(nm).equals(got), nm + ": заголовок «" + titles.getString(nm) + "» (узнан: «" + got + "»)");
            }
            String[][] wins = {{"prof14_arrow_statue", "temple"}, {"prof14_arrow_hall", "hall"}, {"prof14_arrow_survivors", "survivors"},
                {"prof14_arrow_lab", "lab"}, {"prof14_arrow_squad", ""}, {"prof14_arrow_raven", "crow"}, {"phone66_win_camp", ""},
                {"prof14_boost_top", ""}, {"prof14_profile", ""}, {"prof14_power_top", ""}, {"prof14_popup_barracks", ""}, {"bs67_exit_dialog_ring", ""}, {"phone66_exit_dialog_city", ""}};
            for (String[] q : wins) {
                Bitmap f = load(new File(raw, q[0] + ".raw")); int[] px = pixels(f);
                float[] ar = HelperScript.backArrow(px, f.getWidth(), f.getHeight()), cr = HelperScript.closeCross(px, f.getWidth(), f.getHeight());
                String got = HelperScript.titleName(px, f.getWidth(), f.getHeight(), ar, cr);
                ok(q[1].equals(got), q[0] + ": заголовок «" + q[1] + "» (узнан: «" + got + "»)" + (q[1].isEmpty() ? " — чужое окно не читается" : ""));
            }
            // «Усиление!» (рейтинг SSS, игрок 15.12: не открывать) не путается с «Усилением» Святилища.
            Bitmap bt = load(new File(raw, "prof14_boost_top.raw")); int[] btp = pixels(bt);
            float[] bc = HelperScript.closeCross(btp, bt.getWidth(), bt.getHeight());
            ok(HelperScript.titleScore(btp, bt.getWidth(), bt.getHeight(), HelperScript.crossTitleAnchor(bc, 720)[0], bc[1], HelperScript.T_BOOST) < HelperScript.TITLE_MIN, "«Усиление!» (рейтинг) — не окно «Щит» Святилища");
            // Две статуи между собой похожи (0,75), но набор temple узнаёт любую.
            for (String nm : new String[]{"prof14_arrow_statue", "route14_statue_ranger", "route14_statue_warlock"}) {
                Bitmap f = load(new File(raw, nm + ".raw")); int[] px = pixels(f);
                float[] c = HelperScript.nextChevron(px, f.getWidth(), f.getHeight());
                ok(c != null && Math.abs(c[0] - 665) <= 10 && Math.abs(c[1] - 915) <= 12, nm + ": «›» следующей статуи (665,915)");
            }
            for (String nm : new String[]{"prof14_arrow_hall", "prof14_arrow_survivors", "prof14_arrow_lab", "prof14_arrow_squad", "route14_survivors_all", "route14_hall_warlock", "prof14_city", "bs67_probe_base", "phone66_win_camp"}) {
                Bitmap f = load(new File(raw, nm + ".raw"));
                ok(HelperScript.nextChevron(pixels(f), f.getWidth(), f.getHeight()) == null, nm + ": «›» нет — листать нечего");
            }
            // Кольцо Святилища: 4 кнопки слева направо (Подробнее, Щит, Облик, Выживший); Статуя лорда — 2.
            Bitmap rs = load(new File(raw, "prof14_ring_sanctuary.raw"));
            List<float[]> rcs = HelperScript.ringButtonCenters(pixels(rs), rs.getWidth(), rs.getHeight());
            float[][] want = {{244, 754}, {324, 786}, {410, 786}, {490, 754}};
            boolean rsOk = rcs.size() == 4;
            for (int i = 0; rsOk && i < 4; i++) rsOk = Math.abs(rcs.get(i)[0] - want[i][0]) <= 10 && Math.abs(rcs.get(i)[1] - want[i][1]) <= 10;
            ok(rsOk, "кольцо Святилища: 4 кнопки, «Щит» вторая слева (" + rcs.size() + ")");
            for (String nm : new String[]{"bs67_ring_statue", "phone66_ring_statue_zoomed"}) {
                Bitmap f = load(new File(raw, nm + ".raw"));
                ok(HelperScript.ringButtonCenters(pixels(f), f.getWidth(), f.getHeight()).size() == 2, nm + ": кольцо Статуи лорда — 2 кнопки (ring_of 4 не совпадёт — ничего не нажмём)");
            }

            // Локатор камеры: настоящие кадры BlueStacks и телефона (камеры из склейки обходов и из видео игрока).
            CityLocator loc = CityLocator.fromGzip(Files.readAllBytes(new File(a[0], CityLocator.ASSET_NAME).toPath()));
            JSONObject cam = new JSONObject(read(new File(repoDir, "city_map/camera_phone_720x1560.json"))).getJSONObject("camera_by_cell_bs_units");
            for (String cell : new String[]{"r02_c01", "r03_c06"}) {
                Bitmap f = load(new File(raw, "phone66_" + cell + ".raw")); int[] px = pixels(f);
                CityLocator.Fix fx = loc.locate(px, f.getWidth(), f.getHeight(), CityLocator.uiTop(HelperScript.avatarTop(px, f.getWidth(), f.getHeight()), f.getWidth()));
                JSONArray c = cam.getJSONArray(cell);
                ok(fx != null && fx.ok() && Math.abs(fx.camX - c.getDouble(0)) <= 8 && Math.abs(fx.camY - c.getDouble(1)) <= 8,
                    "телефон " + cell + ": камера " + (fx == null ? "null" : Math.round(fx.camX) + "," + Math.round(fx.camY) + " s" + Math.round(fx.score * 100) / 100.0) + " ≈ " + c);
            }
            // Пустой снег у левого края — локатор честно не уверен (шаг visit сдвинет камеру, а не нажмёт наугад).
            for (String nm : new String[]{"phone66_r03_c01", "phone66_r04_c01", "phone66_r05_c01_bottom"}) {
                Bitmap f = load(new File(raw, nm + ".raw")); int[] px = pixels(f);
                CityLocator.Fix fx = loc.locate(px, f.getWidth(), f.getHeight(), CityLocator.uiTop(HelperScript.avatarTop(px, f.getWidth(), f.getHeight()), f.getWidth()));
                ok(fx == null || !fx.ok(), nm + ": снег у края — камера не узнана (s" + (fx == null ? "-" : String.valueOf(Math.round(fx.score * 100) / 100.0)) + ")");
            }
            Bitmap bp = load(new File(raw, "bs67_probe_base.raw")); int[] bpp = pixels(bp);
            CityLocator.Fix bf = loc.locate(bpp, bp.getWidth(), bp.getHeight(), CityLocator.uiTop(HelperScript.avatarTop(bpp, bp.getWidth(), bp.getHeight()), bp.getWidth()));
            ok(bf != null && bf.ok() && Math.abs(bf.camX - 1004) <= 8 && Math.abs(bf.camY - 56) <= 8, "BlueStacks 1.0.67: камера ≈ 1004,56");
            if (bf != null) { // 1.0.67: разведка нажала «Статую лорда» в x0.261 y0.729 — и открылось её кольцо (ring_statue)
                float[] ls = CityLocator.toScreen(1166, 955, bf, bp.getWidth(), bp.getHeight());
                ok(Math.hypot(ls[0] - 0.261 * bp.getWidth(), ls[1] - 0.729 * bp.getHeight()) <= 45, "точка «Статуи лорда» 1166,955 → " + (int) ls[0] + "," + (int) ls[1] + " ≈ место нажатия 1.0.67, открывшего её кольцо");
            }
            // Точки зданий маршрута (city_sweep.json) на кадрах видео игрока: на корпусе, не на значке над крышей, в зоне нажатия.
            JSONObject rc = rm.getJSONObject("city");
            java.util.Map<String, float[]> pts = new java.util.HashMap<>();
            for (int i = 0; i < city.steps.length(); i++) { JSONObject st = city.steps.getJSONObject(i); if ("visit".equals(st.getString("op"))) pts.put(st.getString("key"), new float[]{(float) st.getDouble("x"), (float) st.getDouble("y")}); }
            for (String nm : JSONObject.getNames(rc)) {
                JSONObject e = rc.getJSONObject(nm);
                Bitmap f = load(new File(raw, "route14_" + nm.substring(0, nm.length() - 4) + ".raw")); int[] px = pixels(f);
                CityLocator.Fix fx = loc.locate(px, f.getWidth(), f.getHeight(), CityLocator.uiTop(HelperScript.avatarTop(px, f.getWidth(), f.getHeight()), f.getWidth()));
                JSONArray c = e.getJSONArray("camera");
                ok(fx != null && fx.ok() && Math.abs(fx.camX - c.getDouble(0)) <= 8 && Math.abs(fx.camY - c.getDouble(1)) <= 8, nm + ": камера ≈ " + c);
                if (fx == null) continue;
                JSONObject b = e.getJSONObject("buildings");
                for (String k : JSONObject.getNames(b)) {
                    float[] sp = CityLocator.toScreen(pts.get(k)[0], pts.get(k)[1], fx, f.getWidth(), f.getHeight());
                    JSONArray wb = b.getJSONArray(k);
                    ok(Math.hypot(sp[0] - wb.getDouble(0), sp[1] - wb.getDouble(1)) <= 30, nm + ": точка «" + k + "» → " + (int) sp[0] + "," + (int) sp[1] + " на корпусе ≈ " + wb);
                    JSONArray ic = e.getJSONArray("icons");
                    double near = 1e9;
                    for (int i = 0; i < ic.length(); i++) near = Math.min(near, Math.hypot(sp[0] - ic.getJSONArray(i).getDouble(0), sp[1] - ic.getJSONArray(i).getDouble(1)));
                    ok(near >= 60, nm + ":   «" + k + "» в " + Math.round(near) + " px от значков над крышами (≥ 60)");
                }
            }
            // Подвод здания к середине: точка в безопасной зоне — без проведения; у края — штрих через середину, не длиннее предела.
            ok(HelperScript.centerDrag(360, 640, 720, 1280, 0) == null, "здание в середине — нажимается сразу");
            float[] g = HelperScript.centerDrag(650, 200, 720, 1280, 0);
            ok(g != null && g[2] < g[0] && g[3] > g[1] && Math.abs(g[2] - g[0]) <= 0.3f * 720 + 1 && Math.abs(g[3] - g[1]) <= 0.22f * 1280 + 1
                && HelperScript.tapZone((g[0] + g[2]) / 2, (g[1] + g[3]) / 2, 720, 1280, 0), "здание справа вверху — карта тащится влево-вниз через середину");
            ok(!HelperScript.tapZone(57, 130, 720, 1552, 75) && !HelperScript.tapZone(640, 1490, 720, 1552, 75) && !HelperScript.tapZone(660, 1180, 720, 1552, 75), "аватар, «Мир», «Альянс» — вне зоны нажатия по зданию");
        }
        // ===== 16.12: числа окон маршрута — Помощник сам пишет в профиль (RouteReader) =====
        {
            RuTextOcrCnn ocr = RuTextOcrCnn.fromBytes(Files.readAllBytes(new File(a[0], "ru_ocr_cnn.bin").toPath()));
            // Значения сверены глазами с кадрами видео игрока 14.12.
            String[][] statues = {
                {"prof14_arrow_statue", "{\"statue\":\"warrior\",\"level\":30,\"power\":272400,\"lead\":100,\"hp\":151500,\"atk\":723,\"def\":723}"},
                {"route14_statue_ranger", "{\"statue\":\"ranger\",\"level\":29,\"power\":230000,\"lead\":96,\"hp\":143000,\"atk\":695,\"def\":695}"},
                {"route14_statue_warlock", "{\"statue\":\"warlock\",\"level\":29,\"power\":229900,\"lead\":96,\"hp\":143000,\"atk\":695,\"def\":695}"}};
            for (String[] q : statues) {
                Bitmap f = load(new File(raw, q[0] + ".raw")); int[] px = pixels(f);
                JSONObject got = RouteReader.statue(f, px, HelperScript.backArrow(px, f.getWidth(), f.getHeight()), ocr);
                ok(got != null && RouteReader.sameValues(got, new JSONObject(q[1])), q[0] + ": статуя прочитана " + got);
            }
            String[][] halls = {{"route14_hall_ranger", "[4, 12, 14, null, null, null, null, null, null]"}, {"prof14_arrow_hall", "[4, 12, 14, null, null, null, null, null, null]"},
                {"route14_hall_warlock", "[5, 12, 10, null, null, null, null, null, null]"}};
            for (String[] q : halls) {
                Bitmap f = load(new File(raw, q[0] + ".raw")); int[] px = pixels(f);
                String got = java.util.Arrays.toString(RouteReader.mentors(f, HelperScript.backArrow(px, f.getWidth(), f.getHeight())));
                ok(q[1].equals(got), q[0] + ": наставники " + got + " (пустые места — null)");
            }
            for (String nm : new String[]{"route14_survivors_overview", "prof14_arrow_survivors"}) {
                Bitmap f = load(new File(raw, nm + ".raw")); int[] px = pixels(f);
                JSONObject got = RouteReader.survivors(f, HelperScript.backArrow(px, f.getWidth(), f.getHeight()), ocr);
                ok(got != null && RouteReader.sameValues(got, new JSONObject("{\"power\":4619600,\"total\":[362,383],\"ur\":[130,151],\"ssr\":[60,60]}")), nm + ": «Обзор» выживших " + got);
            }
            Bitmap pf = load(new File(raw, "prof14_profile.raw")); int[] pfp = pixels(pf);
            JSONObject prof = RouteReader.profile(pf, pfp, HelperScript.closeCross(pfp, pf.getWidth(), pf.getHeight()), ocr);
            ok(prof != null && RouteReader.sameValues(prof, new JSONObject("{\"power\":141542585,\"kills\":4758362,\"likes\":2989,\"server\":38}")), "профиль: мощь, убийства, лайки, сервер #38 " + prof);
            // Отчёт 1.0.69 (BlueStacks 720×1280): статуи не читались (шеврон «›» над блоком), мощь выживших и лайки — модель
            // неуверенна; теперь шаблоны тёмных цифр + модель в сдвинутой рамке. Значения сверены глазами со снимками.
            {
                String[][] zs = {
                    {"bs69_statue_warrior", "{\"statue\":\"warrior\",\"level\":30,\"power\":272400,\"lead\":100,\"hp\":151500,\"atk\":723,\"def\":723}"},
                    {"bs69_statue_ranger", "{\"statue\":\"ranger\",\"level\":30,\"power\":272500,\"lead\":100,\"hp\":151500,\"atk\":723,\"def\":723}"},
                    {"bs69_statue_warlock", "{\"statue\":\"warlock\",\"level\":30,\"power\":272600,\"lead\":100,\"hp\":151500,\"atk\":723,\"def\":723}"}};
                for (String[] q : zs) {
                    Bitmap f = load(new File(raw, q[0] + ".raw")); int[] px = pixels(f);
                    JSONObject got = RouteReader.statue(f, px, HelperScript.backArrow(px, f.getWidth(), f.getHeight()), ocr);
                    ok(got != null && RouteReader.sameValues(got, new JSONObject(q[1])), q[0] + ": статуя BlueStacks прочитана " + got);
                }
                Bitmap zf = load(new File(raw, "bs69_survivors_overview.raw")); int[] zp = pixels(zf);
                JSONObject zg = RouteReader.survivors(zf, HelperScript.backArrow(zp, zf.getWidth(), zf.getHeight()), ocr);
                ok(zg != null && RouteReader.sameValues(zg, new JSONObject("{\"power\":4654400,\"total\":[362,383],\"ur\":[130,151],\"ssr\":[60,60]}")), "BlueStacks: «Обзор» выживших с мощью " + zg);
                zf = load(new File(raw, "bs69_hall_warrior.raw")); zp = pixels(zf);
                String zm = java.util.Arrays.toString(RouteReader.mentors(zf, HelperScript.backArrow(zp, zf.getWidth(), zf.getHeight())));
                ok("[27, 4, 115, 19, 25, 34, 21, 3, 120]".equals(zm), "BlueStacks: наставники воина " + zm);
                zf = load(new File(raw, "bs69_profile.raw")); zp = pixels(zf);
                zg = RouteReader.profile(zf, zp, HelperScript.closeCross(zp, zf.getWidth(), zf.getHeight()), ocr);
                ok(zg != null && RouteReader.sameValues(zg, new JSONObject("{\"power\":148052410,\"kills\":4758362,\"likes\":3008,\"server\":38}")), "BlueStacks: профиль с лайками " + zg);
                for (String nm : new String[]{"bs69_city_banner_profile", "bs69_city_banner_sanct"}) {
                    zf = load(new File(raw, nm + ".raw")); zp = pixels(zf);
                    int zt = HelperScript.avatarTop(zp, zf.getWidth(), zf.getHeight());
                    ok(zt == 9, nm + ": рамка аватара найдена под бегущей строкой (y " + zt + ", нужно 9)");
                }
            }
            // Отчёт 1.0.70: бегущая строка на 16:9 (рамки y 46/104, текст только въезжает) — город остаётся городом, строка
            // узнаётся (ждать её, а не «Назад»); на чистом городе строки нет.
            for (String[] c : new String[][]{{"bs70_city_ticker_temple", "1"}, {"bs70_city_ticker_scene", "1"}, {"bs70_city_ticker_clock", "1"}, {"bs70_city_clean_far", "0"}}) {
                Bitmap zf = load(new File(raw, c[0] + ".raw"));
                boolean tick = HeroScreen.hasScrollingTopBanner(zf);
                ok(tick == "1".equals(c[1]) && "CITY".equals(SceneUiCnn.confirmedMainHudScene(zf)), c[0] + ": строка " + tick + ", сцена " + SceneUiCnn.confirmedMainHudScene(zf));
            }
            {   // «Экономика» после «Битвы» открылась у конца списка: первое действие — к началу (вниз пальцем), не раскрытие
                Bitmap zf = load(new File(raw, "bs70_boost_economy_open_end.raw")); int[] zp = pixels(zf);
                float[] cr = HelperScript.closeCross(zp, zf.getWidth(), zf.getHeight());
                BoostReader.Page pg = BoostReader.page(zf, zp, cr, ocr, "economy");
                BoostReader.Walk zw = new BoostReader.Walk("economy");
                BoostReader.Walk.Act act = pg == null ? null : zw.next(pg, zf.getWidth() / 720f);
                ok(pg != null && pg.aligned && pg.rows.get(0).idx == 14 && act != null && act.kind == BoostReader.Walk.DRAG && act.y1 > act.y,
                    "«Экономика» у конца: первая строка " + (pg == null || pg.rows.isEmpty() ? "?" : pg.rows.get(0).idx) + ", действие " + (act == null ? "-" : act.why));
            }
            {   // «Усиление» 1.0.70 (игрок 16.12: «это все помогатор тоже должен считывать и хранить в базе»)
                // «Битва» на BlueStacks: модель читала верно, но неуверенно (0,59…0,84), «%» распадался на два куска —
                // на кадр значение было у 18 строк из 32; теперь каждая строка кадра принята (модель + шаблоны)
                String[][] bat = {{"bs70_boost_battle_t2", "0:1350 1:2200 2:1750 3:1350 4:1800 5:1350 6:2100 7:2550 8:2100"},
                    {"bs70_boost_battle_t2_s3", "11:1125 12:3000 13:157 14:0 15:100 16:160 17:300 18:0"},
                    {"bs70_boost_battle_t2_s4", "16:160 17:300 18:0 19:5850 20:6000 21:5850 22:2500 23:1900"}};
                for (String[] c : bat) {
                    Bitmap zf = load(new File(raw, c[0] + ".raw")); int[] zp = pixels(zf);
                    BoostReader.Page pg = BoostReader.page(zf, zp, HelperScript.closeCross(zp, zf.getWidth(), zf.getHeight()), ocr, "battle");
                    StringBuilder got = new StringBuilder();
                    if (pg != null) for (BoostReader.Row br : pg.rows) got.append(got.length() == 0 ? "" : " ").append(br.idx).append(':').append(br.value);
                    ok(c[1].equals(got.toString()), c[0] + ": " + got);
                }
                // «Экономика»: «199.05%» модель уверенно читает «190», «76.70%» — «77»; шаблоны верны → кандидат,
                // принимается со второго кадра или по сумме источников (одним кадром — нет)
                Bitmap ef = load(new File(raw, "bs70_boost_economy_open_end.raw")); int[] epx = pixels(ef);
                BoostReader.Page e1 = BoostReader.page(ef, epx, HelperScript.closeCross(epx, ef.getWidth(), ef.getHeight()), ocr, "economy");
                BoostReader.Row heal = e1 == null ? null : e1.byIdx(19);
                ok(heal != null && heal.value < 0 && heal.tmplValue == 19905, "«Скорость лечения» 199.05%: только шаблоны " + (heal == null ? "-" : heal.digits + "/" + heal.tmpl));
                BoostReader.Walk ew = new BoostReader.Walk("economy"); ew.topped = true;
                ew.next(e1, 1f);
                boolean one = ew.values.containsKey(19);
                Bitmap sf = load(new File(raw, "bs70_boost_economy_s1.raw")); int[] spx = pixels(sf);
                ew.next(BoostReader.page(sf, spx, HelperScript.closeCross(spx, sf.getWidth(), sf.getHeight()), ocr, "economy"), 1f);
                Bitmap xf = load(new File(raw, "bs70_boost_economy_x22.raw")); int[] xpx = pixels(xf);
                BoostReader.Page xp = BoostReader.page(xf, xpx, HelperScript.closeCross(xpx, xf.getWidth(), xf.getHeight()), ocr, "economy");
                ew.next(xp, 1f);
                JSONObject er = ew.result(); JSONObject rows = er == null ? null : er.getJSONObject("rows");
                ok(!one && rows != null && "199.05%".equals(rows.getJSONObject("Скорость лечения↑").getString("v"))
                        && "76.70%".equals(rows.getJSONObject("Скорость создания снаряжения героя↑").getString("v")) && er.getInt("tmpl") >= 1,
                    "«Экономика»: 199.05% со второго кадра (по шаблонам), 76.70% — " + (er == null ? "-" : ew.summary()));
                JSONObject gear = rows == null ? null : rows.getJSONObject("Скорость создания снаряжения героя↑").optJSONObject("parts");
                ok(gear != null && RouteReader.sameValues(gear, new JSONObject("{\"Выживший\":\"42.70%\",\"VIP\":\"30.00%\",\"Технологии альянса\":\"4.00%\"}")),
                    "источники «Снаряжения героя»: Выживший 42.70 + VIP 30.00 + альянс 4.00 " + gear);
                Bitmap gf = load(new File(raw, "bs70_boost_economy_x16.raw")); int[] gpx = pixels(gf);
                BoostReader.Page gp = BoostReader.page(gf, gpx, HelperScript.closeCross(gpx, gf.getWidth(), gf.getHeight()), ocr, "economy");
                BoostReader.Row gx = gp == null ? null : gp.expanded();
                ok(gx != null && gx.idx == 15 && gx.parts != null && RouteReader.sameValues(gx.parts, new JSONObject("{\"Бонус технологий\":\"36.00%\",\"VIP\":\"0.00%\",\"Технологии альянса\":\"3.00%\",\"Город\":\"0.00%\",\"Официальный\":\"0.00%\"}")),
                    "«Скорость обучения» 39.00: технологии 36 («36,.00%»), VIP, альянс 3, Город, Официальный " + (gx == null ? "-" : gx.parts + " / " + gx.partsRaw));
                Bitmap vf = load(new File(raw, "bs70_boost_battle_x6.raw")); int[] vpx = pixels(vf);
                BoostReader.Page vp = BoostReader.page(vf, vpx, HelperScript.closeCross(vpx, vf.getWidth(), vf.getHeight()), ocr, "battle");
                BoostReader.Row vx = vp == null ? null : vp.expanded();
                ok(vx != null && vx.idx == 5 && vx.parts != null && vx.partsSum == 1350 && "3.00%".equals(vx.parts.optString("Бонус технологий")),
                    "«Здоровье героя-колдуна» 13.50: «300%» в панели — 3.00 " + (vx == null ? "-" : vx.parts + " / " + vx.partsRaw));
                // строки с 0 не раскрываются (источников нет), TAP2 проходит через них к следующей
                Bitmap zf = load(new File(raw, "bs70_boost_battle_t2_s3.raw")); int[] zpx = pixels(zf);
                BoostReader.Walk bw = new BoostReader.Walk("battle"); bw.topped = true;
                BoostReader.Page zpg = BoostReader.page(zf, zpx, HelperScript.closeCross(zpx, zf.getWidth(), zf.getHeight()), ocr, "battle");
                for (int i = 0; i < 11; i++) bw.done.add(i);
                BoostReader.Walk.Act za = bw.next(zpg, 1f);
                ok(bw.done.contains(14) && bw.done.contains(18) && bw.parts.containsKey(14) && bw.parts.get(14).length() == 0 && za.kind == BoostReader.Walk.TAP && za.why.contains(BoostReader.BATTLE[11]),
                    "нули (строки 15, 19) не раскрываются, первое действие — «" + BoostReader.BATTLE[11] + "»: " + za.why + ", " + bw.summary());
                { // отчёт 1.0.73 (17.12 13:54, 720×1280): первая прокрутка не сдвинула список — не конец (было: 9 из 32 и 9 из 23)
                    for (String bk : new String[]{"battle", "economy"}) {
                        Bitmap f = load(new File(raw, "vip17_boost_" + bk + "_1280.raw")); int[] px = pixels(f);
                        BoostReader.Page pg = BoostReader.page(f, px, HelperScript.closeCross(px, f.getWidth(), f.getHeight()), ocr, bk);
                        BoostReader.Walk sw = new BoostReader.Walk(bk); sw.topped = true;
                        for (int i = 0; i < 9; i++) sw.done.add(i);
                        StringBuilder seq = new StringBuilder();
                        for (int i = 0; i < 8 && pg != null; i++) { BoostReader.Walk.Act sa = sw.next(pg, f.getWidth() / 720f); seq.append(sa.kind); if (sa.kind == BoostReader.Walk.FINISH) break; }
                        ok(pg != null && pg.aligned && pg.rows.get(0).idx == 0 && sw.values.size() >= 9 && "202023".equals(seq.toString()) && "end".equals(sw.end),
                                "«Усиление» 720×1280 «" + bk + "»: список не сдвинулся — ещё " + BoostReader.Walk.LIST_STUCK + " прокрутки, потом конец: " + seq + ", " + sw.summary());
                    }
                }
                // тяга к началу не сдвинула список — ещё 2 попытки с другой точки (со снимком), потом читать что есть
                BoostReader.Walk uw = new BoostReader.Walk("economy"); StringBuilder ua = new StringBuilder();
                for (int i = 0; i < 4; i++) { BoostReader.Walk.Act ua1 = uw.next(e1, 1f); ua.append(ua1.kind).append(ua1.shot == null ? "" : ua1.shot).append(' '); }
                ok("2 2up1 2up2 1 ".equals(ua.toString()) && uw.topped, "к началу: список стоит — ещё 2 тяги, затем раскрытие: " + ua);
            }
            {   // Резиденция 1.0.70 (игрок 16.12): «Обзор» — каждое число, «Отправить» — уровни всех зданий; расчёт города
                ResidenceReader.Acc<ResidenceReader.Item> rov = ResidenceReader.overviewAcc();
                ResidenceReader.Acc<ResidenceReader.Slot> rsd = ResidenceReader.sendAcc();
                for (int i = 0; i <= 14; i++) {
                    for (String tb : i <= 6 ? new String[]{"t1", "t2"} : new String[]{"t2"}) {
                        Bitmap zf = load(new File(raw, "bs70_res_surv_" + tb + (i == 0 ? "" : "_s" + i) + ".raw")); int[] zp = pixels(zf);
                        float[] ar = HelperScript.backArrow(zp, zf.getWidth(), zf.getHeight());
                        if ("t1".equals(tb)) rov.add(ResidenceReader.overview(zf, zp, ar, ocr)); else rsd.add(ResidenceReader.send(zf, zp, ar, ocr));
                    }
                }
                JSONObject sj = ResidenceReader.sendJson(rsd), oj = ResidenceReader.overviewJson(rov);
                StringBuilder sb = new StringBuilder();
                JSONArray sbs = sj.getJSONArray("buildings");
                for (int i = 0; i < sbs.length(); i++) sb.append(sbs.getJSONObject(i).getString("name")).append(sbs.getJSONObject(i).getJSONArray("levels")).append(';');
                // отчёт 1.0.72 (телефон): Цветников пять (как и бонусов в «Обзоре») — четыре было ошибкой склейки
                String wantSend = "Исследовательская лаборатория[30];Зал альянса[28];Святилище[30];Хижина строителя[20];Полигон[27,27,27,30];"
                    + "Лазарет[22,21,21,21];Казарма[25,26,26,27];Ферма[24,24,24,24,24];Лесопилка[25,25,25,25,24];Цветник[30,30,30,30,30];"
                    + "Таверна[14];Мастерская снаряжения[20];Лагерь исследователя[1];Зерновой склад[16];Древесный склад[16];Травяной склад[17];";
                ok(wantSend.equals(sb.toString()) && sj.getInt("unread") == 0 && sj.getInt("gaps") == 0, "Резиденция «Отправить»: уровни всех зданий " + sb + " " + sj.optInt("unread") + "/" + sj.optInt("gaps"));
                java.util.Map<String, String> ovs = new java.util.HashMap<>();
                JSONArray obs = oj.getJSONArray("buildings");
                for (int i = 0; i < obs.length(); i++) {
                    JSONObject b = obs.getJSONObject(i); StringBuilder vb = new StringBuilder();
                    JSONArray rr = b.getJSONArray("rows");
                    for (int j = 0; j < rr.length(); j++) vb.append(rr.getJSONObject(j).has("value") ? String.valueOf(rr.getJSONObject(j).getDouble("value")) : "?").append(',');
                    ovs.merge(b.getString("name"), vb.toString(), String::concat);
                }
                ok("266.5,262.0,266.0,263.5,262.0,".equals(ovs.get("Лесопилка")) && "8.0,44.0,14.0,44.0,15.0,36.05,8.0,44.0,".equals(ovs.get("Лазарет"))
                    && "3600.0,93600.0,".equals(ovs.get("Таверна")) && "8580.0,".equals(ovs.get("Хижина строителя"))
                    && "1545.0,12.0,".equals(ovs.get("Зал альянса")) && "52.6,220000.0,".equals(ovs.get("Травяной склад"))
                    && oj.getInt("rows") >= 45 && oj.getInt("unread") == 0, "Резиденция «Обзор»: числа выживших " + ovs + " rows " + oj.optInt("rows") + " unread " + oj.optInt("unread"));
                // Расчёт (формулы клиента): «Экономика» Святилища — как прочитана 15.12
                JSONObject eco = new JSONObject("{\"rows\":{\"Продукция зерна↑\":{\"v\":\"95.00%\"},\"Продукция древесины↑\":{\"v\":\"87.50%\"},"
                    + "\"Продукция травы↑\":{\"v\":\"100.00%\"},\"Вместимость обучения↑\":{\"v\":\"15.50%\"},\"Скорость обучения↑\":{\"v\":\"39.00%\"},"
                    + "\"Вместимость солдат в казармах↑\":{\"v\":\"24.00%\"},\"Вместимость лазарета↑\":{\"v\":\"20.00%\"},\"Скорость лечения↑\":{\"v\":\"198.30%\"}}}");
                JSONObject rroute = new JSONObject().put("residence", new JSONObject().put("overview", oj).put("send", sj)).put("boost", new JSONObject().put("economy", eco));
                JSONObject cs = CityStats.compute(rroute);
                JSONObject c0 = cs.getJSONObject("train").getJSONArray("per_camp").getJSONObject(0);
                ok(cs.getJSONObject("production").getLong("wood") == 636625 && cs.getJSONObject("heal").getInt("capacity") == 8056
                    && c0.getInt("count") == 803 && c0.getInt("tier") == 9 && c0.getLong("sec") == 115540
                    && Math.abs(cs.getJSONObject("heal").getDouble("sec_one") - 66 / 2.983) < 1e-6,
                    "Расчёт города: дерево/ч " + cs.getJSONObject("production").opt("wood") + ", лазареты " + cs.getJSONObject("heal").opt("capacity") + ", полигон 1 " + c0);
                ok(CityStats.text(cs).contains("дерево 636 625") && CityStats.text(null).startsWith("Расчёта нет"), "Расчёт города: текст для игрока");
                // Святилище (игрок 16.12, окно «Подробнее»): ур. 22–30 таблицы совпали с окном; уровень — из «Отправить»
                int[][] win = {{22, 110, 36900, 528, 98300}, {23, 115, 38600, 554, 116700}, {24, 120, 40400, 579, 137300}, {25, 125, 42000, 603, 164400},
                    {26, 130, 43700, 624, 195900}, {27, 135, 45400, 647, 232300}, {28, 140, 47000, 674, 275200}, {29, 145, 48700, 695, 325300}, {30, 150, 50500, 723, 384300}};
                boolean tab = true;
                for (int[] wr : win) tab &= CityStats.at(CityStats.CASTLE_HERO_CAP, wr[0]) == wr[1] && CityStats.at(CityStats.CASTLE_HERO_LIFE, wr[0]) == wr[2]
                    && CityStats.at(CityStats.CASTLE_HERO_ATK, wr[0]) == wr[3] && CityStats.at(CityStats.CASTLE_POWER, wr[0]) == wr[4];
                ok(tab && CityStats.CASTLE_HERO_CAP.length == 30 && CityStats.CASTLE_POWER.length == 30 && CityStats.CASTLE_HERO_LIFE.length == 30 && CityStats.CASTLE_HERO_ATK.length == 30,
                    "Святилище: таблица ур. 22–30 = окну «Подробнее»");
                JSONArray hz = new JSONArray("[{\"name\":\"Марлена\",\"level\":\"150\"},{\"name\":\"Кафа\",\"level\":\"111\"},{\"name\":\"Робин\",\"level\":\"83\"},"
                    + "{\"name\":\"Уильям\",\"level\":\"50\"},{\"name\":\"Зоя\",\"level\":\"150\"},{\"name\":\"?\",\"level\":\"150\"},{\"name\":\"Луи\",\"level\":\"1500\"}]");
                JSONObject cz = CityStats.compute(rroute, hz).optJSONObject("castle");
                String tz = CityStats.text(CityStats.compute(rroute, hz));
                ok(cz != null && cz.optInt("level") == 30 && cz.optInt("hero_cap") == 150 && cz.optInt("power") == 384300 && !cz.has("next_cap")
                        && cz.optInt("heroes_total") == 5 && cz.optInt("heroes_at_cap") == 2 && cz.optJSONArray("below_cap").length() == 3
                        && tz.contains("Святилище ур. 30: потолок уровня героя 150; героям +50 500 здоровья, +723 атаки и защиты; мощь здания 384 300")
                        && tz.contains("на потолке 2 из 5 героев; ещё можно качать: Кафа 111, Робин 83, Уильям 50") && tz.contains("на максимуме"),
                    "Святилище ур. 30 и герои у потолка: " + cz + " / " + tz.substring(Math.max(0, tz.indexOf("Святилище"))));
                ok(CityStats.compute(rroute).optJSONObject("castle").optInt("hero_cap") == 150 && !CityStats.compute(rroute).optJSONObject("castle").has("heroes_total"),
                    "Святилище без героев: только таблица");
            }
            // Чужие окна: ничего не пишется (сомнительное — не в профиль).
            for (String nm : new String[]{"prof14_power_top", "prof14_boost_top", "prof14_popup_barracks", "route14_boost_shield", "route14_survivors_all", "prof14_arrow_lab", "prof14_arrow_squad", "phone66_win_camp", "bs67_probe_base", "prof14_city"}) {
                Bitmap f = load(new File(raw, nm + ".raw")); int[] px = pixels(f);
                float[] ar = HelperScript.backArrow(px, f.getWidth(), f.getHeight()), cr = HelperScript.closeCross(px, f.getWidth(), f.getHeight());
                boolean none = RouteReader.statue(f, px, ar, ocr) == null && RouteReader.profile(f, px, cr, ocr) == null
                    && RouteReader.mentors(f, ar) == null
                    && (RouteReader.survivors(f, ar, ocr) == null || (!nm.contains("survivors") && !"survivors".equals(HelperScript.titleName(px, f.getWidth(), f.getHeight(), ar, cr))));
                ok(none, nm + ": чужое окно — в профиль ничего");
            }
            JSONObject root = new JSONObject();
            JSONObject v = new JSONObject("{\"level\":30,\"power\":272400}");
            ok(RouteReader.apply(root, "statues", "warrior", v, 1) != null && RouteReader.apply(root, "statues", "warrior", v, 2) == null
                && root.getJSONObject("account_route").getJSONObject("statues").getJSONObject("warrior").getLong("t") == 2, "запись в профиль: повтор того же — без строки журнала, время обновлено");
            // Игрок 16.12: все статуи в базе на максимуме — Храм пропускается; уровень ниже, нет записи, неделя прошла — заходить.
            {
                long day = 24L * 3600 * 1000, now = 1797335629532L;
                String max = "{\"power\":272400,\"lead\":100,\"hp\":151500,\"atk\":723,\"def\":723,\"t\":" + (now - day) + "}";
                // как в журнале 1.0.70 (15.12 18:46): уровень не прочитан, числа — последнего уровня
                JSONObject live = new JSONObject("{\"statues\":{\"warrior\":" + max + ",\"ranger\":" + max + ",\"warlock\":" + max + "}}");
                ok(RouteReader.templeAllMax(live, now), "Храм: три статуи с числами ур. 30 (журнал 1.0.70) — не заходить");
                JSONObject lv = new JSONObject(live.toString());
                lv.getJSONObject("statues").getJSONObject("ranger").put("level", 30);
                ok(RouteReader.templeAllMax(lv, now), "Храм: уровень 30 прочитан — не заходить");
                lv.getJSONObject("statues").put("warlock", new JSONObject("{\"level\":29,\"power\":229900,\"lead\":96,\"hp\":143000,\"atk\":695,\"def\":695,\"t\":" + (now - day) + "}"));
                ok(!RouteReader.templeAllMax(lv, now), "Храм: статуя колдуна ур. 29 (видео 14.12) — заходить");
                JSONObject two = new JSONObject(live.toString()); two.getJSONObject("statues").remove("warlock");
                ok(!RouteReader.templeAllMax(two, now) && !RouteReader.templeAllMax(null, now) && !RouteReader.templeAllMax(new JSONObject(), now),
                    "Храм: в базе не все статуи или их нет — заходить");
                ok(!RouteReader.templeAllMax(live, now + 7 * day), "Храм: с прошлого чтения больше недели — перепроверить");
                JSONObject odd = new JSONObject(live.toString()); odd.getJSONObject("statues").getJSONObject("warrior").put("atk", 722);
                ok(!RouteReader.templeAllMax(odd, now), "Храм: одно число не как у ур. 30 — заходить");
                JSONObject s = new JSONObject(max);
                ok(RouteReader.statueStatsMax(s) && !RouteReader.statueStatsMax(new JSONObject("{\"lead\":96,\"hp\":143000,\"atk\":695,\"def\":695}")),
                    "статуя: числа ур. 30 узнаются, ур. 29 — нет");
            }
        }
        // ===== 16.12: «Усиление» — списки «Битвы» и «Экономики», раскрытие строк (BoostReader) =====
        {
            RuTextOcrCnn ocr = RuTextOcrCnn.fromBytes(Files.readAllBytes(new File(a[0], "ru_ocr_cnn.bin").toPath()));
            // кадр, вкладка, первая строка, значения принятых строк (сотые; -1 — не принято на этом кадре — допустимо)
            Object[][] cases = {
                {"boost14_battle_top_open", "battle", 0, new long[]{-1, 2200, -1, -1, 1800, -1}},
                {"boost14_battle_mid", "battle", 11, new long[]{-1, 3000, 157, 0, 100, 160, -1, 0}},
                {"boost14_battle_end", "battle", 23, new long[]{1900, 400, 300, 2000, 6300, 0, 500, 0, 0}},
                {"boost14_economy_top", "economy", 0, new long[]{9500, 8750, 10000, 8250, 948100, 750, 8500, 500, 195100}},
                {"boost14_economy_open", "economy", 13, new long[]{4000, -1, 3900, -1, 2400, 2000, -1, 1250}},
                {"boost14_economy_end", "economy", 14, new long[]{-1, 3900, 150, 2400, 2000, -1, 1250, -1, 200}}};
            long[][] truth = {
                {1350, 2200, 1750, 1350, 1800, 1350, 2100, 2550, 2100, 825, 825, 1125, 3000, 157, 0, 100, 160, 300, 0, 5850, 6000, 5850, 2500, 1900, 400, 300, 2000, 6300, 0, 500, 0, 0},
                {9500, 8750, 10000, 8250, 948100, 750, 8500, 500, 195100, 3000, 178200, 3100, 3100, 4000, 1550, 3900, 150, 2400, 2000, 19830, 1250, 7670, 200}};
            int accepted = 0, wrong = 0;
            for (Object[] q : cases) {
                String nm = (String) q[0], tab = (String) q[1]; int first = (Integer) q[2]; long[] want = (long[]) q[3];
                Bitmap f = load(new File(raw, nm + ".raw")); int[] px = pixels(f);
                float[] cr = HelperScript.closeCross(px, f.getWidth(), f.getHeight());
                ok("boost".equals(HelperScript.titleName(px, f.getWidth(), f.getHeight(), null, cr)), nm + ": заголовок «Усиление»");
                BoostReader.Page zp = BoostReader.page(f, px, cr, ocr, tab);
                ok(zp != null && zp.aligned && zp.rows.size() == want.length && zp.rows.get(0).idx == first,
                    nm + ": строки узнаны по очертаниям подписей — с " + first + ", " + want.length + " шт. (сходство " + (zp == null ? "-" : String.format(java.util.Locale.ROOT, "%.2f/%.2f", zp.alignSim, zp.alignGap)) + ")");
                if (zp == null) continue;
                long[] tr = truth["battle".equals(tab) ? 0 : 1];
                StringBuilder got = new StringBuilder();
                for (int i = 0; i < zp.rows.size(); i++) {
                    BoostReader.Row zr = zp.rows.get(i);
                    got.append(zr.value).append(' ');
                    if (zr.value >= 0) { accepted++; if (zr.idx < 0 || zr.value != tr[zr.idx]) wrong++; }
                    if (i < want.length && want[i] >= 0 && zr.value != want[i]) wrong++;
                }
                ok(true, nm + ": значения " + got.toString().trim());
                // чужой список на этом кадре не узнаётся — ничего не нажмётся
                BoostReader.Page other = BoostReader.page(f, px, cr, ocr, "battle".equals(tab) ? "economy" : "battle");
                ok(other == null || !other.aligned, nm + ": список другой вкладки не узнан (" + (other == null ? "-" : String.format(java.util.Locale.ROOT, "%.2f", other.alignSim)) + ")");
            }
            ok(wrong == 0 && accepted >= 35, "«Усиление»: принято " + accepted + " значений, ошибок " + wrong + " (модель и шаблоны цифр согласны)");
            // раскрытые строки: панель источников, сумма = значению строки
            Bitmap ob = load(new File(raw, "boost14_battle_top_open.raw")); int[] obp = pixels(ob);
            BoostReader.Page op = BoostReader.page(ob, obp, HelperScript.closeCross(obp, ob.getWidth(), ob.getHeight()), ocr, "battle");
            BoostReader.Row ex = op == null ? null : op.expanded();
            ok(ex != null && ex.idx == 0 && ex.panelBottom > 0 && ex.partsSum == 1350 && ex.partsAll != null
                && RouteReader.sameValues(ex.partsAll, new JSONObject("{\"Бонус технологий\":\"3.00%\",\"Снаряжение Ворона\":\"8.00%\",\"VIP\":\"2.50%\",\"Оформление\":\"0.00%\",\"Официальный\":\"0.00%\"}")),
                "«Здоровье героя-рейнджера» раскрыта: 3.00 + 8.00 + 2.50 + 0 + 0 = 13.50 " + (ex == null ? "-" : ex.partsAll + " / " + ex.partsRaw));
            Bitmap eb = load(new File(raw, "boost14_economy_open.raw")); int[] ebp = pixels(eb);
            BoostReader.Page ep = BoostReader.page(eb, ebp, HelperScript.closeCross(ebp, eb.getWidth(), eb.getHeight()), ocr, "economy");
            BoostReader.Row ee = ep == null ? null : ep.expanded();
            ok(ee != null && ee.idx == 16 && ee.partsSum == 150 && ee.partsAll != null && "1.50%".equals(ee.partsAll.optString("Технологии альянса")),
                "«Затраты на обучение» раскрыта: Технологии альянса 1.50 " + (ee == null ? "-" : ee.partsAll));
            int exps = 0; for (Object[] q : cases) { Bitmap f = load(new File(raw, q[0] + ".raw")); int[] px = pixels(f); BoostReader.Page zp = BoostReader.page(f, px, HelperScript.closeCross(px, f.getWidth(), f.getHeight()), ocr, (String) q[1]); if (zp != null) for (BoostReader.Row zr : zp.rows) if (zr.expanded) exps++; }
            ok(exps == 2, "раскрыто ровно 2 строки на 6 кадрах (вспышка нажатия не путает): " + exps);
            // вкладка «Щит» (кнопки «Купить и использовать») и чужие окна — не список, нажимать нечего
            for (String nm : new String[]{"boost14_shield", "route14_boost_shield", "prof14_power_top", "prof14_boost_top", "prof14_profile", "route14_hall_ranger"}) {
                Bitmap f = load(new File(raw, nm + ".raw")); int[] px = pixels(f);
                float[] cr = HelperScript.closeCross(px, f.getWidth(), f.getHeight());
                BoostReader.Page p1 = BoostReader.page(f, px, cr, ocr, "battle"), p2 = BoostReader.page(f, px, cr, ocr, "economy");
                ok((p1 == null || !p1.aligned) && (p2 == null || !p2.aligned), nm + ": не список «Усиления»");
            }
            // Обход вкладки (BoostReader.Walk) на модели списка: строки по 76, панель 38 на источник; 10 % нажатий
            // не срабатывают, каждый 15-й снимок не читается, четверть значений на кадре не принимается.
            // Отчёт 1.0.70: список может открыться у конца (bottom) — обход сначала докручивает к началу; TAP2 (свернуть и
            // раскрыть следующую) — второе нажатие по новой раскладке; если сворачивание не сработало, оно приходится
            // в панель (безвредно, считается отдельно). Действий на строку — меньше, чем снимков «свернуть, раскрыть».
            for (String zkey : new String[]{"battle", "economy"}) for (float zk : new float[]{1f, 1.5f}) for (int seed = 0; seed < 8; seed++) {
                boolean bottom = seed >= 4; BoostReader.Walk zw = new BoostReader.Walk(zkey);
                int[] sr = simWalk(zw, zkey, zk, seed, -1); boolean fin = sr[0] == 1; int badTaps = sr[1], panelTaps = sr[2], looks = sr[3], n = sr[5];
                java.util.List<Integer> open = new java.util.ArrayList<>(); for (int q = 0; q < sr[4]; q++) open.add(q);
                ok(fin && badTaps == 0 && open.isEmpty() && zw.values.size() == n && zw.parts.size() == n && zw.actions <= BoostReader.Walk.MAX_ACTIONS && "end".equals(zw.end)
                        && looks <= 2 * n + 12, // до 16.12: 82–92 снимка на «Битве» (по два на строку)
                    "обход «" + zkey + "» k=" + zk + " #" + seed + (bottom ? " (открыт у конца)" : "") + ": " + zw.summary() + ", снимков " + looks
                        + ", мимо кнопок " + badTaps + ", впустую " + panelTaps + ", раскрытых в конце " + open.size());
            }
            // Игрок 16.12: «прежде чем раскрывать группу, сравнить со своей базой — если значения равны, не раскрывать».
            // Второй обход с базой первого: ни одна строка не раскрывается, источники — из базы; одна строка изменилась —
            // раскрывается только она; строки, не прочитанные во втором обходе, остаются из базы с пометкой old.
            for (String zkey : new String[]{"battle", "economy"}) for (int seed : new int[]{0, 5}) {
                BoostReader.Walk w1 = new BoostReader.Walk(zkey); simWalk(w1, zkey, 1f, seed, -1);
                JSONObject base = w1.result();
                BoostReader.Walk w2 = new BoostReader.Walk(zkey).prior(base); int[] s2 = simWalk(w2, zkey, 1f, seed, -1);
                JSONObject r2 = w2.result(); int n = w2.lst.length;
                ok(s2[0] == 1 && w2.reused == n && w2.parts.size() == n && r2.getInt("parts") == n && w2.actions * 2 < w1.actions
                        && RouteReader.sameValues(r2.getJSONObject("rows"), base.getJSONObject("rows")),
                    "«" + zkey + "» #" + seed + " с базой: как в базе " + w2.reused + " из " + n + ", действий " + w2.actions + " (без базы " + w1.actions + ")");
                BoostReader.Walk w3 = new BoostReader.Walk(zkey).prior(base); int[] s3 = simWalk(w3, zkey, 1f, seed, 3);
                JSONObject r3 = w3.result(); String l3 = w3.lst[3];
                ok(s3[0] == 1 && w3.reused == n - 1 && w3.parts.size() == n && !RouteReader.sameValues(r3.getJSONObject("rows").getJSONObject(l3), base.getJSONObject("rows").getJSONObject(l3)),
                    "«" + zkey + "» #" + seed + ": изменилась строка 4 — раскрыта только она: как в базе " + w3.reused + ", " + r3.getJSONObject("rows").getJSONObject(l3));
            }
            {   // не прочитанное во втором обходе не теряется
                BoostReader.Walk w1 = new BoostReader.Walk("economy"); simWalk(w1, "economy", 1f, 1, -1);
                BoostReader.Walk w4 = new BoostReader.Walk("economy").prior(w1.result());
                BoostReader.Page zp = new BoostReader.Page(); zp.aligned = true; zp.listTop = 548; zp.listBottom = 1240;
                BoostReader.Row r0 = new BoostReader.Row(); r0.idx = 0; r0.y = 600; r0.value = 123400; zp.rows.add(r0);
                BoostReader.Row r1 = new BoostReader.Row(); r1.idx = 1; r1.y = 676; r1.value = w1.values.get(1); zp.rows.add(r1);
                w4.topped = true; w4.next(zp, 1f);
                JSONObject r4 = w4.result(); JSONObject rows4 = r4.getJSONObject("rows");
                ok(r4.getInt("read") == 2 && rows4.length() == 23 && rows4.getJSONObject(BoostReader.ECONOMY[5]).optInt("old") == 1 && !rows4.getJSONObject(BoostReader.ECONOMY[0]).has("old")
                        && "1234.00%".equals(rows4.getJSONObject(BoostReader.ECONOMY[0]).getString("v")) && w4.done.contains(1) && !w4.done.contains(0),
                    "второй обход прочитал 2 строки: остальные 21 — из базы (old), изменённая — к раскрытию " + w4.summary());
                ok(BoostReader.parseValue("199.05%", false) == 19905 && BoostReader.parseValue("9,481", true) == 948100 && BoostReader.parseValue("0", true) == 0
                        && BoostReader.parseValue("0.00%", false) == 0 && BoostReader.parseValue("13.5%", false) == -1, "значения из базы → сотые доли");
            }
            // запись в профиль
            BoostReader.Walk zw = new BoostReader.Walk("economy");
            BoostReader.Page zp = new BoostReader.Page(); zp.aligned = true; zp.listTop = 548; zp.listBottom = 1240;
            BoostReader.Row r0 = new BoostReader.Row(); r0.idx = 4; r0.y = 600; r0.value = 948100; zp.rows.add(r0);
            BoostReader.Row r1 = new BoostReader.Row(); r1.idx = 5; r1.y = 676; r1.value = 750; zp.rows.add(r1);
            zw.next(zp, 1f);
            JSONObject res = zw.result();
            ok(res != null && "9,481".equals(res.getJSONObject("rows").getJSONObject("Бесплатное ускорение строительства↑").getString("v"))
                && "7.50%".equals(res.getJSONObject("rows").getJSONObject("Затраты ресурсов на строительство↓").getString("v")) && res.getInt("of") == 23,
                "в профиль: подпись → значение как в игре " + res);
            JSONObject root = new JSONObject();
            String line = RouteReader.apply(root, "boost", "economy", res, 1);
            ok(line != null && line.length() < 120 && root.getJSONObject("account_route").getJSONObject("boost").has("economy"), "журнал: коротко — " + line);
        }
        // ===== 16.12: уровень VIP со значка города (VipBadge) и доля VIP в «Усилении» без раскрытия =====
        {
            RuTextOcrCnn vocr = RuTextOcrCnn.fromBytes(Files.readAllBytes(new File(a[0], "ru_ocr_cnn.bin").toPath()));
            File[] vfs = raw.listFiles(); java.util.Arrays.sort(vfs);
            int vRead = 0, vSeen = 0, vTap = 0; StringBuilder vBad = new StringBuilder(), vTapBad = new StringBuilder();
            for (File vf : vfs) {
                String vn = vf.getName();
                if (!vn.endsWith(".raw") || !(vn.startsWith("sweep65_") || vn.startsWith("phone66_") || vn.startsWith("bs67_")
                        || vn.startsWith("route14_city") || vn.startsWith("bs69_city") || vn.startsWith("bs70_city")
                        || vn.startsWith("bld16_city"))) continue;
                Bitmap vb = load(vf); int[] vpx = pixels(vb);
                int vtop = HelperScript.avatarTop(vpx, vb.getWidth(), vb.getHeight());
                if (vtop < 0) continue;
                vSeen++;
                VipBadge.Read vr = VipBadge.readFull(vpx, vb.getWidth(), vb.getHeight(), vtop, vocr);
                if (vr.level == 11) vRead++; else if (vr.level >= 0) vBad.append(vn).append(' ').append(vr).append("; ");
                if (vr.level == 11) { // нажатие короны (игрок 17.12): в окрестности точки — тёплые пиксели короны, а не снег
                    float[] vt = HelperScript.vipTap(vtop, vb.getWidth()); int warm = 0, all = 0, rr = Math.max(3, Math.round(8 * vb.getWidth() / 720f));
                    for (int dy = -rr; dy <= rr; dy += 2) for (int dx = -rr; dx <= rr; dx += 2) {
                        int c = vpx[Math.round(vt[1] + dy) * vb.getWidth() + Math.round(vt[0] + dx)], cr = (c >> 16) & 255, cg = (c >> 8) & 255, cb = c & 255;
                        all++; if (cr >= 150 && cr - cb >= 60) warm++;
                    }
                    if (warm * 2 < all) vTapBad.append(vn).append(' ').append(warm).append('/').append(all).append("; ");
                    vTap++;
                }
            }
            ok(vTap >= 20 && vTapBad.length() == 0, "корона VIP: точка нажатия на короне на " + vTap + " кадрах " + vTapBad);
            // игрок — VIP 11 на всех кадрах; значок под баннером/портретом — «не прочитан», но не другое число
            ok(vBad.length() == 0 && vRead >= 20 && vRead * 10 >= vSeen * 7, "значок VIP: 11 на " + vRead + " из " + vSeen + " кадров города, ошибок нет " + vBad);
            ok(VipBadge.share("Здоровье героя-колдуна↑", 11) == 250 && VipBadge.share("Скорость создания снаряжения героя↑", 11) == 3000
                    && VipBadge.share("Скорость строительства↑", 10) == 4000 && VipBadge.share("Скорость строительства↑", 11) == 4500
                    && VipBadge.share("Скорость обучения↑", 11) == 0 && VipBadge.share("Скорость обучения↑", 15) == 1000
                    && VipBadge.share("Урон героя-колдуна↑", 11) == -1 && VipBadge.share("Продукция зерна↑", 1) == 300,
                "таблица VIP игры: здоровье 2.5%, снаряжение 30%, стройка 40→45%, обучение 0 до VIP 15");
            JSONObject vbase = new JSONObject("{\"vip\":11,\"rows\":{"
                + "\"Здоровье героя-колдуна↑\":{\"v\":\"13.50%\",\"parts\":{\"Бонус технологий\":\"3.00%\",\"Снаряжение Ворона\":\"8.00%\",\"источник 3\":\"2.50%\",\"Оформление\":\"0.00%\"}},"
                + "\"Атака героя-рейнджера↑\":{\"v\":\"22.00%\",\"parts\":{\"Бонус технологий\":\"9.00%\",\"Снаряжение Ворона\":\"10.50%\",\"VIP\":\"2.50%\"}},"
                + "\"Атака героя-колдуна↑\":{\"v\":\"18.00%\",\"parts\":{\"Бонус технологий\":\"5.00%\",\"Снаряжение Ворона\":\"10.50%\",\"VIP\":\"2.50%\"}},"
                + "\"Урон героя-колдуна↑\":{\"v\":\"8.25%\",\"parts\":{\"Бонус технологий\":\"3.00%\",\"Снаряжение Ворона\":\"5.25%\"}}}}");
            long[][] vrows = {{3, 1500}, {1, 2350}, {4, 1900}, {10, 825}}; // VIP 11→12: +1.50 у здоровья и атаки; атака колдуна +1.00 — не VIP
            for (int vlv : new int[]{12, 11, -1}) {
                BoostReader.Walk vw = new BoostReader.Walk("battle").prior(vbase).vip(vlv);
                BoostReader.Page vp = new BoostReader.Page(); vp.aligned = true; vp.listTop = 548; vp.listBottom = 1240;
                for (int q = 0; q < vrows.length; q++) { BoostReader.Row vr = new BoostReader.Row(); vr.idx = (int) vrows[q][0]; vr.y = 600 + 76 * q; vr.value = vrows[q][1]; vp.rows.add(vr); }
                vw.topped = true; vw.next(vp, 1f);
                JSONObject vres = vw.result(), vr3 = vres.getJSONObject("rows").getJSONObject(BoostReader.BATTLE[3]);
                if (vlv == 12) ok(vw.done.contains(3) && vw.done.contains(1) && !vw.done.contains(4) && vw.done.contains(10) && vw.vipAdjusted == 2
                        && "4.00%".equals(vr3.getJSONObject("parts").optString("VIP")) && !vr3.getJSONObject("parts").has("источник 3")
                        && "4.00%".equals(vres.getJSONObject("rows").getJSONObject(BoostReader.BATTLE[1]).getJSONObject("parts").optString("VIP"))
                        && vres.getInt("vip") == 12 && vw.summary().contains("VIP 11→12"),
                    "VIP 11→12: здоровье и атака рейнджера пересчитаны без раскрытия, атака колдуна (+1.00) — к раскрытию: " + vw.summary() + " " + vr3);
                else ok(!vw.done.contains(3) && !vw.done.contains(1) && vw.done.contains(10) && vw.vipAdjusted == 0 && vres.getInt("vip") == 11,
                    "VIP " + vlv + " (не вырос/не прочитан): изменённые строки раскрываются, в базе VIP 11 — " + vw.summary());
            }
            JSONObject vroot = new JSONObject();
            ok(RouteReader.apply(vroot, "vip", null, new JSONObject().put("level", 11), 1) != null && vroot.getJSONObject("account_route").getJSONObject("vip").getInt("level") == 11
                    && RouteReader.apply(vroot, "vip", null, new JSONObject().put("level", 11), 2) == null, "VIP в базе: account_route.vip.level, повтор не пишется в журнал");
            String vtxt = CityStats.text(new JSONObject().put("vip", CityStats.vip(vroot.getJSONObject("account_route"))));
            ok(vtxt.startsWith("VIP 11 (значок в городе) даёт: стройка +45%, исследования +15%, лечение +10%, зерно +25%") && vtxt.contains("герои (здоровье, атака, защита) +2.5%")
                    && !vtxt.contains("обучение") && CityStats.vip(new JSONObject()) == null, "расчёт: что даёт VIP 11 — " + vtxt);
            {   // --- видео игрока 17.12: окно VIP (корона под аватаром) ---
                Bitmap cc = load(new File(raw, "vip17_city_crown_phone.raw")); int[] ccp = pixels(cc);
                int cct = HelperScript.avatarTop(ccp, cc.getWidth(), cc.getHeight());
                ok(cct >= 0 && HelperScript.vipCrown(ccp, cc.getWidth(), cc.getHeight(), cct) && VipBadge.read(ccp, cc.getWidth(), cc.getHeight(), cct, vocr) == 11,
                        "город 17.12: корона VIP 11 на месте — её и нажимал игрок");
                Bitmap wp = load(new File(raw, "vip17_world_panel_phone.raw")); int[] wpp = pixels(wp);
                int wpt = HelperScript.avatarTop(wpp, wp.getWidth(), wp.getHeight());
                ok(wpt < 0 || !HelperScript.vipCrown(wpp, wp.getWidth(), wp.getHeight(), wpt), "карта мира: на месте короны панель отрядов («Прибыл») — не нажимается");
                String[][] vw = {{"vip_phone", "11", "547750", "550000", "3848693", "1"}, {"vip_after_pack_phone", "11", "547750", "550000", "3848691", "0"},
                        {"vip_after_chest_phone", "11", "547950", "550000", "3848688", "0"}};
                VipWindow.Read vprev = null;
                for (String[] e : vw) {
                    Bitmap f = load(new File(raw, "vip17_" + e[0] + ".raw")); int[] px = pixels(f);
                    VipWindow.Read vr = VipWindow.read(f, px, HelperScript.backArrow(px, f.getWidth(), f.getHeight()), vocr);
                    ok(vr.window && vr.level == Integer.parseInt(e[1]) && vr.ribbon == 11 && vr.title == 11 && vr.points == Long.parseLong(e[2]) && vr.next == Long.parseLong(e[3])
                            && vr.leftS == Long.parseLong(e[4]) && vr.packReady == "1".equals(e[5]) && !vr.activate,
                            "окно VIP " + e[0] + ": лента и заголовок 11, очки, «44d 13:04:5x», набор — " + vr);
                    if (vprev != null && vprev.points == vr.points) ok(VipWindow.agree(vprev, vr), "два кадра окна VIP согласны: время убывает");
                    vprev = vr;
                }
                Bitmap vl = load(new File(raw, "vip17_vip_loading_phone.raw")); int[] vlp = pixels(vl);
                VipWindow.Read lr = VipWindow.read(vl, vlp, HelperScript.backArrow(vlp, vl.getWidth(), vl.getHeight()), vocr);
                ok(lr.window && lr.level == 11 && lr.activate && lr.leftS < 0 && !VipWindow.agree(lr, vprev),
                        "окно ещё грузится: внизу «Активировать» вместо времени — с кадром со временем не согласуется (не «VIP не активен») — " + lr);
                Bitmap vo = load(new File(raw, "vip17_vip_got_overlay_phone.raw")); int[] vop = pixels(vo);
                ok(!VipWindow.read(vo, vop, HelperScript.backArrow(vop, vo.getWidth(), vo.getHeight()), vocr).window, "«Получено» поверх окна (затемнение) — не окно VIP, не читается");
                // скрины игрока 17.12 (список «Бонусов VIP 11» прокручен до конца): все 15 строк = таблица игры
                int[] v11 = {250, 250, 250, 1000, 2500, 2500, 2500, 4500, 1500, 0, 500, 1000, 3000}; boolean v11ok = true;
                for (int i = 0; i < v11.length; i++) v11ok &= VipBadge.SHARE[i][11] == v11[i];
                ok(v11ok, "таблица VIP 11 = окно игры: герои 2.5%×3, поход 10%, еда/дерево/трава 25%, стройка 45%, исследования 15%, обучение — нет, казармы 5%, лечение 10%, снаряжение 30%");
                // скрины 17.12: шапку режут золотые линии бегущей строки (стрелка «←» не находится), список прокручен
                String[] sh = {"vip_scroll0_phone", "vip_scroll1_phone", "vip_scroll2_phone", "vip_scroll3_phone"}; long[] shl = {3842404, 3842401, 3842396, 3842393};
                for (int i = 0; i < sh.length; i++) {
                    Bitmap f = load(new File(raw, "vip17_" + sh[i] + ".raw")); int[] px = pixels(f);
                    float[] ar = HelperScript.backArrow(px, f.getWidth(), f.getHeight());
                    VipWindow.Read sr = VipWindow.read(f, px, ar, vocr);
                    ok(sr.window && sr.level == 11 && sr.points == 547980 && sr.next == 550000 && sr.leftS == shl[i] && !sr.packReady,
                            sh[i] + (ar == null ? " (без стрелки — по полосе очков)" : "") + ": VIP 11, 547 980 / 550 000, " + VipWindow.left(shl[i]) + " — " + sr);
                    VipWindow.Read nr = VipWindow.read(f, px, null, vocr); // стрелка не найдена: опора — жёлтая полоса очков
                    ok(Math.abs(VipWindow.anchor(px, f.getWidth(), f.getHeight(), null) - (ar == null ? 118 : ar[1])) <= 4 && nr.level == 11 && nr.points == 547980 && nr.leftS == shl[i],
                            sh[i] + " без стрелки «←»: опора по полосе очков ±4 px от стрелки, VIP 11 читается — " + nr);
                }
                { // отчёт 1.0.73 (17.12): экран 720×1280 — шапка выше (стрелка y≈34), окно то же
                    Bitmap f = load(new File(raw, "vip17_vip_1280_phone.raw")); int[] px = pixels(f);
                    float[] ar = HelperScript.backArrow(px, f.getWidth(), f.getHeight());
                    VipWindow.Read r1 = VipWindow.read(f, px, ar, vocr), r0 = VipWindow.read(f, px, null, vocr);
                    ok(ar != null && r1.level == 11 && r1.points == 548310 && r1.next == 550000 && r1.leftS == 3835159 && !r1.packReady && !r1.activate
                            && r0.level == 11 && r0.leftS == 3835159 && Math.abs(VipWindow.anchor(px, f.getWidth(), f.getHeight(), null) - ar[1]) <= 4,
                            "окно VIP 720×1280: VIP 11, 548 310 / 550 000, 44d 09:19:19, набор забран (и без стрелки) — " + r1);
                }
                {
                    Bitmap f = load(new File(raw, "vip17_vip_phone.raw")); int[] px = pixels(f);
                    VipWindow.Read nr = VipWindow.read(f, px, null, vocr);
                    ok(nr.level == 11 && nr.points == 547750 && nr.leftS == 3848693 && nr.packReady, "кадр видео без стрелки: VIP 11 по полосе очков — " + nr);
                    Bitmap g = load(new File(raw, "vip17_vip_got_overlay_phone.raw")); int[] gp = pixels(g);
                    ok(!VipWindow.read(g, gp, null, vocr).window, "«Получено» поверх окна без стрелки — тоже не окно VIP");
                    Bitmap c = load(new File(raw, "vip17_city_crown_phone.raw")); int[] cp = pixels(c);
                    ok(!VipWindow.read(c, cp, null, vocr).window, "город (корона VIP) без стрелки — не окно VIP");
                }
                long now = 1797476780892L;
                JSONObject vj = vprev.json().put("window_ms", now).put("until_ms", now + vprev.leftS * 1000L);
                ok(VipWindow.whyOpen(null, 11, now) != null && VipWindow.whyOpen(vj, 11, now) == null && VipWindow.whyOpen(vj, 12, now) != null
                        && VipWindow.whyOpen(vj, 11, now + 44 * VipWindow.DAY_MS) != null && VipWindow.active(vj, now) && !VipWindow.active(vj, now + 45 * VipWindow.DAY_MS)
                        && !VipWindow.active(new JSONObject().put("level", 11).put("active", false), now),
                        "окно VIP открывается: впервые, при новом уровне и когда время VIP по базе кончается; иначе хватает значка");
                JSONObject vroute = new JSONObject().put("vip", new JSONObject(vj.toString()).put("until_ms", System.currentTimeMillis() + 44 * VipWindow.DAY_MS + 3_600_000L));
                String vt2 = CityStats.text(new JSONObject().put("vip", CityStats.vip(vroute)));
                ok(vt2.startsWith("VIP 11 (окно VIP) даёт: стройка +45%") && vt2.contains("VIP: осталось 44 д.; очки 547 950 / 550 000 — до VIP 12 ещё 2 050"), "расчёт: VIP из окна — " + vt2);
                String vt3 = CityStats.text(new JSONObject().put("vip", CityStats.vip(new JSONObject().put("vip", new JSONObject().put("level", 11).put("active", false).put("window_ms", now)))));
                ok(vt3.startsWith("VIP 11 (окно VIP) не активен — бонусы VIP сейчас не действуют"), "расчёт: VIP не активен — " + vt3);
            }
        }
        // --- Статуя лорда (игрок 16.12): «Зал специализации» → кнопка «Навык специализации» → дерево узлов ---
        {
            JSONObject lm = new JSONObject(read(new File(repoDir.getAbsoluteFile().getParentFile(), "scripts/fixtures/lord_bs16/manifest.json")));
            JSONObject lt = lm.getJSONObject("titles");
            for (String nm : JSONObject.getNames(lt)) {
                Bitmap f = load(new File(raw, "lord16_" + nm.replace(".jpg", "") + ".raw")); int[] px = pixels(f);
                float[] ar = HelperScript.backArrow(px, f.getWidth(), f.getHeight()), cr = HelperScript.closeCross(px, f.getWidth(), f.getHeight());
                ok(ar != null && cr == null && Math.abs(ar[0] - 59) <= 4 && Math.abs(ar[1] - 34) <= 4, nm + ": стрелка «←» (59,34)" + ("hall.jpg".equals(nm) ? " — и под золотой полосой шапки" : ""));
                String got = HelperScript.titleName(px, f.getWidth(), f.getHeight(), ar, cr);
                ok(lt.getString(nm).equals(got), nm + ": заголовок «" + lt.getString(nm) + "» (узнан: «" + got + "»)");
                float[] b = HelperScript.findButton(px, f.getWidth(), f.getHeight(), "lord_skill");
                if ("hall.jpg".equals(nm)) ok(b != null && Math.abs(b[0] - 631) <= 6 && Math.abs(b[1] - 1091) <= 6 && b[2] >= 0.9, "hall: кнопка «Навык специализации» — середина книги (631,1091)");
                else ok(b == null, nm + ": в дереве кнопки «Навык специализации» нет — нажимать нечего");
            }
            // кнопка не находится на других окнах и в городе; окна маршрута не принимаются за окна лорда
            for (String nm : new String[]{"route14_hall_ranger", "route14_survivors_all", "route14_statue_ranger", "route14_boost_battle", "bs69_hall_warrior", "bs69_survivors_overview",
                    "bs69_statue_warrior", "bs69_profile", "prof14_profile", "prof14_power_top", "prof14_arrow_lab", "prof14_arrow_squad", "prof14_city", "bs67_ring_statue", "bs67_probe_base"}) {
                Bitmap f = load(new File(raw, nm + ".raw")); int[] px = pixels(f);
                float[] ar = HelperScript.backArrow(px, f.getWidth(), f.getHeight()), cr = HelperScript.closeCross(px, f.getWidth(), f.getHeight());
                String got = HelperScript.titleName(px, f.getWidth(), f.getHeight(), ar, cr);
                ok(HelperScript.findButton(px, f.getWidth(), f.getHeight(), "lord_skill") == null && !got.startsWith("lord"), nm + ": не окно лорда и нет кнопки «Навык специализации»");
            }
            // дерево: номера рядов, «N/M» каждого узла, уровень лорда
            Bitmap tb = load(new File(raw, "lord16_tree_bottom.raw")), tt = load(new File(raw, "lord16_tree_top.raw"));
            LordReader.Page pb = LordReader.page(tb, pixels(tb), tb.getWidth(), tb.getHeight()), pt = LordReader.page(tt, pixels(tt), tt.getWidth(), tt.getHeight());
            JSONObject ln = lm.getJSONObject("nodes");
            ok(pb.nodes.toString().equals("[" + ln.getString("tree_bottom.jpg").replace(" ", ", ") + "]") && pb.rows.keySet().toString().equals("[1, 5, 10, 15, 20]") && pb.level == 52 && pb.free == 1,
                "дерево, низ: ряды 1–20, все 12 подписей, Lv.52 и «Доступно очков специализации: 1» — " + pb);
            ok(pt.nodes.toString().equals("[" + ln.getString("tree_top.jpg").replace(" ", ", ") + "]") && pt.rows.keySet().toString().equals("[40, 45, 50, 55, 60]") && pt.level == 52 && pt.free == 1,
                "дерево, верх: ряды 40–60 (55 и 60 серые), 14 подписей и Lv.52 — " + pt);
            // прокрутка: снизу — к верху, верх виден и низ уже был — конец; только свайпы в промежутке между колонками
            LordReader.Walk lw = new LordReader.Walk();
            LordReader.Walk.Act a1 = lw.next(pb, 720, 1280), a2 = lw.next(pt, 720, 1280);
            ok(a1.kind == LordReader.Walk.DRAG && a1.y1 > a1.y && Math.abs(a1.x - 263) < 1 && a1.y >= 300 && a1.y1 <= 1000 && a2.kind == LordReader.Walk.FINISH,
                "дерево: от низа свайп вниз (к верху дерева) в промежутке x 263, затем конец");
            JSONObject lj = lw.acc.json();
            ok(lj.getString("job").equals("Умелец") && lj.getInt("level") == 52 && lj.getInt("read") == 26 && lj.getInt("of") == 35 && lj.getInt("free") == 1 && !lj.has("spent") && !lj.has("books")
                && lj.getJSONObject("nodes").getInt("1001") == 5 && lj.getJSONObject("nodes").getInt("1019") == 5 && lj.getJSONObject("nodes").getInt("3206") == 1
                && lj.getJSONObject("nodes").getInt("1024") == 0 && !lj.getJSONObject("nodes").has("1011"), "дерево в базу: Умелец Lv.52, 26 из 35 узлов (ряды 25–35 не видны — вложенные не считаются, свободные 1 — с экрана)");
            LordReader.Walk lw2 = new LordReader.Walk();
            LordReader.Walk.Act b1 = lw2.next(pt, 720, 1280), b2 = lw2.next(pb, 720, 1280);
            ok(b1.kind == LordReader.Walk.DRAG && b1.y1 < b1.y && b2.kind == LordReader.Walk.FINISH, "дерево открылось сверху: свайп вверх (к ряду 1), затем конец");
            LordReader.Walk lw3 = new LordReader.Walk();
            lw3.next(pb, 720, 1280); LordReader.Walk.Act c2 = lw3.next(pb, 720, 1280);
            ok(c2.kind == LordReader.Walk.FINISH, "кадр после свайпа не сдвинулся, ряд 1 виден — конец (без бесконечных свайпов)");
            LordReader.Walk lw4 = new LordReader.Walk(); int drags = 0;
            for (int i = 0; i < 40; i++) { LordReader.Walk.Act x = lw4.next(new LordReader.Page(), 720, 1280); if (x.kind != LordReader.Walk.DRAG) break; drags++; }
            ok(drags <= HelperScript.LORD_DRAGS, "пустые кадры: не больше " + HelperScript.LORD_DRAGS + " свайпов (" + drags + ")");
            // полное дерево: свободные — с экрана, книги = вложено + свободно − уровень (игрок 17.12: очки дают и книги)
            LordReader.Acc full = new LordReader.Acc(); full.level = 52; full.free = 14;
            for (int ri = 0; ri < LordReader.ROWS.length; ri++) {
                LordReader.Page fp = new LordReader.Page();
                for (int c = 0; c < 3; c++) if (LordReader.IDS[0][ri][c] != 0) fp.nodes.add(new LordReader.Node(LordReader.ROWS[ri], c, ri == 0 && c == 0 ? 5 : 1, LordReader.MAX[0][ri][c]));
                full.add(fp);
            }
            JSONObject fj = full.json();
            ok(fj.getInt("read") == 35 && fj.getInt("spent") == 39 && fj.getInt("free") == 14 && fj.getInt("books") == 1, "все 35 узлов: вложено 39, на экране свободно 14 → от книг 39 + 14 − 52 = 1");
            LordReader.Acc nofree = new LordReader.Acc(); nofree.level = 52;
            for (int ri = 0; ri < LordReader.ROWS.length; ri++) {
                LordReader.Page fp = new LordReader.Page();
                for (int c = 0; c < 3; c++) if (LordReader.IDS[0][ri][c] != 0) fp.nodes.add(new LordReader.Node(LordReader.ROWS[ri], c, 1, LordReader.MAX[0][ri][c]));
                nofree.add(fp);
            }
            JSONObject nj = nofree.json();
            ok(!nj.has("free") && !nj.has("books"), "свободные очки не прочитаны с экрана — не выдумываем «уровень − вложено»");
            // таблицы LordReader = helper_data.json lord_skills (build_lord_skills.py)
            JSONObject hd = new JSONObject(read(new File(a[0], "helper_data.json"))).getJSONObject("lord_skills");
            for (int j = 0; j < 2; j++) {
                org.json.JSONArray tr = hd.getJSONObject("trees").getJSONArray(LordReader.JOB_NAMES[j]);
                boolean same = tr.length() == LordReader.ROWS.length;
                for (int ri = 0; same && ri < tr.length(); ri++) {
                    JSONObject row = tr.getJSONObject(ri); same = row.getInt("row") == LordReader.ROWS[ri];
                    for (int c = 0; same && c < 3; c++) {
                        int id = row.getJSONArray("cols").isNull(c) ? 0 : row.getJSONArray("cols").getInt(c);
                        same = id == LordReader.IDS[j][ri][c] && (id == 0 ? LordReader.MAX[j][ri][c] == 0 : hd.getJSONObject("nodes").getJSONObject(String.valueOf(id)).getInt("max") == LordReader.MAX[j][ri][c]);
                    }
                }
                ok(same, "узлы и максимумы " + LordReader.JOB_NAMES[j] + " = helper_data.json lord_skills");
            }
            String ltxt = LordReader.text(lj.put("t", 0), hd);
            ok(ltxt.startsWith("Умелец Lv.52 · свободных очков 1 · прочитано узлов 26 из 35") && ltxt.contains("ряд 55 · Усиление поддержки: 0/5\n   след. ур.: Время за помощь +20 сек.")
                && ltxt.contains("ряд 15 · Мгновенное строительство [активный]: 5/5\n   сейчас: Мгновенно сокращает общее время строительства в очереди на ")
                && ltxt.contains("ряд 25 · Боевой опыт: не прочитан"), "оверлей: узел, уровень, эффект сейчас и на следующем уровне");
            // схема: кнопка только lord → lord_skill → lord_tree, без вкладок и прокруток
            String okLord = "{\"op\":\"visit\",\"key\":\"lord\",\"x\":1166,\"y\":955,\"open\":[{\"ring\":0,\"ring_of\":2,\"title\":\"lord\",\"button\":\"lord_skill\",\"then_title\":\"lord_tree\",\"read\":\"lord\"}]}";
            String v5 = "{\"schema\":5,\"id\":\"t\",\"title\":\"Тест\",\"version\":1,\"steps\":[%s]}";
            ok(HelperScript.parse(String.format(v5, okLord), "test").steps.length() == 1, "visit Статуя лорда (кнопка по шаблону, чтение дерева) — принят");
            ok(rejects(String.format(v5, okLord.replace(",\"then_title\":\"lord_tree\"", "")), "then_title"), "кнопка без then_title — отказ");
            ok(rejects(String.format(v5, okLord.replace("\"button\":\"lord_skill\"", "\"button\":\"upgrade\"")), "button:"), "неизвестная кнопка («Улучшить») — отказ");
            ok(rejects(String.format(v5, okLord.replace("\"title\":\"lord\"", "\"title\":\"hall\"")), "lord_skill"), "кнопка лорда в чужом окне — отказ");
            ok(rejects(String.format(v5, okLord.replace("\"read\":\"lord\"", "\"read\":\"lord\",\"scrolls\":3")), "без tabs"), "кнопка вместе с прокрутками окна — отказ");
            ok(rejects(String.format(v5, okLord.replace("\"read\":\"lord\"", "\"read\":\"boost\"")), "read"), "read не lord — отказ");
        }
        // --- v13 (игрок 16.12: «добавляй в скрипт эти новые здания»): Зал реликвий, Гнездо ворона, Лаборатория ---
        {
            JSONObject bm = new JSONObject(read(new File(repoDir.getAbsoluteFile().getParentFile(), "scripts/fixtures/buildings_v16/manifest.json")));
            JSONObject bt = bm.getJSONObject("titles");
            for (String nm : JSONObject.getNames(bt)) {
                Bitmap f = load(new File(raw, "bld16_" + nm.replace(".jpg", "") + ".raw")); int[] px = pixels(f);
                float[] ar = HelperScript.backArrow(px, f.getWidth(), f.getHeight()), cr = HelperScript.closeCross(px, f.getWidth(), f.getHeight());
                String got = HelperScript.titleName(px, f.getWidth(), f.getHeight(), ar, cr);
                ok(ar != null && cr == null && bt.getString(nm).equals(got), nm + ": стрелка «←» и заголовок «" + bt.getString(nm) + "» (узнан: «" + got + "»)"
                    + (bt.getString(nm).isEmpty() ? " — другое окно здания не читается" : ""));
            }
            // новые шаблоны не перехватывают окна прежнего маршрута
            for (String nm : new String[]{"route14_hall_ranger", "route14_hall_warlock", "bs69_hall_warrior", "bs69_survivors_overview", "bs69_statue_warrior", "route14_statue_ranger",
                    "route14_survivors_all", "lord16_hall", "lord16_tree_top", "prof14_arrow_squad", "prof14_arrow_statue"}) {
                Bitmap f = load(new File(raw, nm + ".raw")); int[] px = pixels(f);
                String got = HelperScript.titleName(px, f.getWidth(), f.getHeight(), HelperScript.backArrow(px, f.getWidth(), f.getHeight()), HelperScript.closeCross(px, f.getWidth(), f.getHeight()));
                ok(!got.equals("relics") && !got.equals("lab") && !got.equals("crow"), nm + ": не Зал реликвий / Лаборатория / ворон (" + got + ")");
            }
            // Лаборатория: кольцо «Подробнее · Исследовать · Выживший» — сценарий нажимает вторую (ring 1 из 3)
            JSONObject rg = bm.getJSONObject("ring").getJSONObject("lab_ring_phone.jpg");
            Bitmap lr = load(new File(raw, "bld16_lab_ring_phone.raw")); int[] lrp = pixels(lr);
            List<float[]> rc3 = HelperScript.ringButtonCenters(lrp, lr.getWidth(), lr.getHeight());
            JSONObject labSt = null, crowSt = null, relSt = null;
            for (int i = 0; i < city.steps.length(); i++) { JSONObject st = city.steps.getJSONObject(i); String k = st.optString("key");
                if ("lab".equals(k)) labSt = st; if ("crow".equals(k)) crowSt = st; if ("relics".equals(k)) relSt = st; }
            JSONObject lo = labSt.getJSONArray("open").getJSONObject(0);
            ok(rc3.size() == rg.getInt("count") && lo.getInt("ring_of") == rc3.size() && lo.getInt("ring") == rg.getInt("pick")
                && Math.hypot(rc3.get(lo.getInt("ring"))[0] - rg.getJSONArray("at").getDouble(0), rc3.get(lo.getInt("ring"))[1] - rg.getJSONArray("at").getDouble(1)) <= 12
                && HelperScript.avatarTop(lrp, lr.getWidth(), lr.getHeight()) < 0, "Лаборатория: кольцо из 3 кнопок, нажимается «Исследовать» (середина)");
            // Зал реликвий и Гнездо открываются сразу окном (без кольца); вкладки реликвий — две полосы под заголовком
            JSONObject ro = relSt.getJSONArray("open").getJSONObject(0), co = crowSt.getJSONArray("open").getJSONObject(0);
            ok(!ro.has("ring") && co.getInt("ring") == 1 && co.getInt("ring_of") == 2 && "relics".equals(ro.getString("title")) && "crow".equals(co.getString("title")),
                    "Зал реликвий — окно сразу после нажатия; Гнездо ворона — кольцо «Подробнее · Ворон» (отчёт 1.0.71)");
            Bitmap rgx = load(new File(raw, "bld16_relics_gallery_bs.raw")); int[] rgp = pixels(rgx);
            float[] rar = HelperScript.backArrow(rgp, 720, 1280);
            org.json.JSONArray rtabs = ro.getJSONArray("tabs");
            float[][] want = {{192, 158}, {525, 158}, {137, 245}, {360, 245}, {582, 245}}; // «Обзор», «Галерея», UR, SSR, SR на кадре BlueStacks
            boolean tabsOk = rtabs.length() == 5;
            for (int i = 0; tabsOk && i < 5; i++) tabsOk = Math.hypot(rar[0] + rtabs.getJSONArray(i).getDouble(0) - want[i][0], rar[1] + rtabs.getJSONArray(i).getDouble(1) - want[i][1]) <= 14;
            ok(tabsOk, "Зал реликвий: вкладки «Обзор», «Галерея», UR, SSR, SR — по стрелке попадают в середины кнопок");
            // Гнездо: нижние вкладки — x от левого края, dy от нижнего края; на BlueStacks и телефоне в середины вкладок
            JSONObject bb = bm.getJSONObject("bottom_tabs");
            for (String nm : new String[]{"crow_gear_bs.jpg", "crow_phone.jpg"}) {
                Bitmap f = load(new File(raw, "bld16_" + nm.replace(".jpg", "") + ".raw"));
                org.json.JSONArray ctr = bb.getJSONArray(nm), bta = co.getJSONArray("btabs");
                float k = f.getWidth() / 720f; boolean hit = true;
                for (int i = 0; hit && i < bta.length(); i++) {
                    float x = (float) bta.getJSONArray(i).getDouble(0) * k, y = f.getHeight() + (float) bta.getJSONArray(i).getDouble(1) * k;
                    double best = 1e9; for (int j = 0; j < ctr.length(); j++) best = Math.min(best, Math.hypot(x - ctr.getJSONArray(j).getDouble(0), y - ctr.getJSONArray(j).getDouble(1)));
                    hit = best <= 16 && y >= f.getHeight() - 70 * k;
                }
                ok(hit, nm + ": нижние вкладки Гнезда — в середины кнопок полосы, не выше 70 px от низа (до «Улучшить» не достают)");
            }
            org.json.JSONArray last = co.getJSONArray("btabs").getJSONArray(co.getJSONArray("btabs").length() - 1);
            ok(last.getInt(0) == 88, "Гнездо: последней нажимается «Характеристики» — в следующий раз окно откроется на ней");
            // точки зданий на кадрах города (телефон): на корпусе, не на значке над крышей
            CityLocator loc2 = CityLocator.fromGzip(Files.readAllBytes(new File(a[0], "city_ref_bs.bin").toPath()));
            JSONObject bc = bm.getJSONObject("city");
            java.util.Map<String, float[]> pts2 = new java.util.HashMap<>();
            for (int i = 0; i < city.steps.length(); i++) { JSONObject st = city.steps.getJSONObject(i); if ("visit".equals(st.getString("op"))) pts2.put(st.getString("key"), new float[]{(float) st.getDouble("x"), (float) st.getDouble("y")}); }
            for (String nm : JSONObject.getNames(bc)) {
                JSONObject e = bc.getJSONObject(nm);
                Bitmap f = load(new File(raw, "bld16_" + nm.replace(".jpg", "") + ".raw")); int[] px = pixels(f);
                CityLocator.Fix fx = loc2.locate(px, f.getWidth(), f.getHeight(), CityLocator.uiTop(HelperScript.avatarTop(px, f.getWidth(), f.getHeight()), f.getWidth()));
                org.json.JSONArray c = e.getJSONArray("camera");
                ok(fx != null && fx.ok() && Math.abs(fx.camX - c.getDouble(0)) <= 12 && Math.abs(fx.camY - c.getDouble(1)) <= 12, nm + ": камера ≈ " + c);
                if (fx == null) continue;
                JSONObject b = e.getJSONObject("buildings");
                for (String k : JSONObject.getNames(b)) {
                    float[] sp = CityLocator.toScreen(pts2.get(k)[0], pts2.get(k)[1], fx, f.getWidth(), f.getHeight());
                    org.json.JSONArray wb = b.getJSONArray(k), ic = e.getJSONArray("icons");
                    double near = 1e9;
                    for (int i = 0; i < ic.length(); i++) near = Math.min(near, Math.hypot(sp[0] - ic.getJSONArray(i).getDouble(0), sp[1] - ic.getJSONArray(i).getDouble(1)));
                    ok(Math.hypot(sp[0] - wb.getDouble(0), sp[1] - wb.getDouble(1)) <= 30 && near >= 60, nm + ": точка «" + k + "» → " + (int) sp[0] + "," + (int) sp[1] + " на корпусе, от значков " + Math.round(near) + " px");
                }
            }
            // схема: btabs — только окно crow и только нижняя полоса; вкладки реликвий до dy 220 — только окно relics
            String v5 = "{\"schema\":5,\"id\":\"t\",\"title\":\"Тест\",\"version\":1,\"steps\":[%s]}";
            String okCrow = "{\"op\":\"visit\",\"key\":\"crow\",\"x\":2472,\"y\":1315,\"open\":[{\"title\":\"crow\",\"btabs\":[[270,-38],[88,-38]]}]}";
            ok(HelperScript.parse(String.format(v5, okCrow), "test").steps.length() == 1, "Гнездо ворона с нижними вкладками — принято");
            ok(rejects(String.format(v5, okCrow.replace("[88,-38]", "[360,-200]")), "−70…−20"), "нижняя вкладка выше полосы («Улучшить») — отказ");
            ok(rejects(String.format(v5, okCrow.replace("\"title\":\"crow\"", "\"title\":\"hall\"")), "только title crow"), "нижние вкладки в другом окне — отказ");
            String okRel = "{\"op\":\"visit\",\"key\":\"relics\",\"x\":2393,\"y\":961,\"open\":[{\"title\":\"relics\",\"tabs\":[[134,124],[302,211]]}]}";
            ok(HelperScript.parse(String.format(v5, okRel), "test").steps.length() == 1, "Зал реликвий: вторая полоса вкладок (dy 211) — принята");
            ok(rejects(String.format(v5, okRel.replace("\"title\":\"relics\"", "\"title\":\"hall\"")), "вне 40…160"), "dy 211 в другом окне — отказ");
            // --- читатели 16.12: Зал реликвий и Лаборатория (игрок: «прочитать весь профиль») ---
            RuTextOcrCnn rocr = RuTextOcrCnn.fromBytes(Files.readAllBytes(new File(a[0], "ru_ocr_cnn.bin").toPath()));
            String[][] scr = {{"relics_overview_phone", "overview"}, {"relics_gallery_bs", "ur"}, {"relics_sr_bs", "sr"},
                    {"lab_phone", null}, {"lab_bs", null}, {"lab_branch_bs", null}, {"relics_window_bs", null}, {"crow_phone", null}};
            java.util.Map<String, Bitmap> bf = new java.util.HashMap<>();
            for (String[] e : scr) {
                Bitmap f = load(new File(raw, "bld16_" + e[0] + ".raw")); bf.put(e[0], f); int[] px = pixels(f);
                String t = RelicReader.screen(px, f.getWidth(), f.getHeight(), HelperScript.backArrow(px, f.getWidth(), f.getHeight()));
                ok(java.util.Objects.equals(t, e[1]), e[0] + ": вкладка Зала реликвий по пикселям = " + t);
            }
            Bitmap ov = bf.get("relics_overview_phone"); int[] ovp = pixels(ov);
            RelicReader.OverviewAcc oa = new RelicReader.OverviewAcc();
            oa.add(RelicReader.overview(ov, ovp, HelperScript.backArrow(ovp, ov.getWidth(), ov.getHeight()), rocr));
            JSONObject oj = oa.json();
            ok(oj.optLong("power") == 3791812L && "[12,24]".equals(String.valueOf(oj.opt("ur"))) && "[8,14]".equals(String.valueOf(oj.opt("ssr"))) && "[4,4]".equals(String.valueOf(oj.opt("sr"))),
                    "Обзор реликвий: мощь 3 791 812, UR 12/24, SSR 8/14, SR 4/4 — " + oj);
            JSONObject ob = oj.getJSONObject("bonus");
            ok(ob.length() == 7 && "3139".equals(ob.optString("Атака героя")) && "4488".equals(ob.optString("Защита героя")) && "494181".equals(ob.optString("Здоровье героя"))
                    && "2".equals(ob.optString("Лидерство")) && "1.55%".equals(ob.optString("Урон по монстрам↑")), "Обзор реликвий: 7 бонусов, значения как на экране");
            String[][] gal = {{"relics_gallery_bs", "ur", "Панацея=4,Светоч эпохи=1,Тяжелый рыцарь=2"},
                    {"relics_sr_bs", "sr", "Священная чаша=4,Камень колдуна=4,Камень воина=4"}};
            for (String[] e : gal) {
                Bitmap f = bf.get(e[0]); int[] px = pixels(f);
                RelicReader.Gallery g = RelicReader.gallery(f, px, HelperScript.backArrow(px, f.getWidth(), f.getHeight()), rocr, e[1]);
                RelicReader.GalleryAcc ga = new RelicReader.GalleryAcc(e[1]); ga.add(g);
                JSONObject lv = ga.json().getJSONObject("levels");
                boolean all = true;
                for (String kv : e[2].split(",")) { String[] q = kv.split("="); all &= lv.has(q[0]) && lv.getInt(q[0]) == Integer.parseInt(q[1]); }
                ok(all && lv.length() == e[2].split(",").length, e[0] + ": уровни карточек " + lv + " — без чужих и ложных (тёмные не записываются)");
                if (e[1].equals("sr")) {
                    boolean wantR = false;
                    for (RelicReader.Card c : g.unread) wantR |= c.idx >= 0 && "Камень рейнджера".equals(ga.dict[c.idx]) && ga.wanted(c);
                    ok(wantR, "SR: «Камень рейнджера» без Lv — в нераспознанных, его карточку стоит открыть");
                }
            }
            Bitmap rw = bf.get("relics_window_bs"); int[] rwp = pixels(rw);
            String[] urd = RelicReader.names("ur");
            float[] rwc = HelperScript.closeCross(rwp, rw.getWidth(), rw.getHeight());
            ok(rwc != null && HelperScript.titleName(rwp, rw.getWidth(), rw.getHeight(), HelperScript.backArrow(rwp, rw.getWidth(), rw.getHeight()), rwc).isEmpty(),
                    "окно реликвии: крестик ✕ найден (им и закрывается), заголовка здания нет — общий снимок не читается");
            int[] win = RelicReader.window(rw, rwp, HelperScript.closeCross(rwp, rw.getWidth(), rw.getHeight()), rocr, urd, -9, 0, null);
            ok(win[0] >= 0 && "Панацея".equals(urd[win[0]]) && win[1] == 4, "окно реликвии: «Панацея», «Уровень: 4 → 5» → уровень 4");
            {
            // --- игрок 17.12: «заходить в каждую ветку и смотреть уровень каждого исследования» (LabTreeReader) ---
            JSONObject hdata = new JSONObject(read(new File(a[0], "helper_data.json")));
            LabTreeReader.Table ltab = new LabTreeReader.Table(hdata);
            int lnodes = 0, llev = 0;
            for (LabTreeReader.Branch b : ltab.branches) { lnodes += b.nodes(); for (int ri = 1; ri <= b.rows; ri++) for (int c = 0; c < 3; c++) llev += b.max[ri][c]; ok(llev > 0, "ветка " + b.name + ": рядов " + b.rows); }
            ok(ltab.branches.size() == 18 && lnodes == 348, "таблица CollegeTech: 18 веток, 348 узлов с рядом и колонкой (pos)");
            boolean lvOk = true;
            for (LabTreeReader.Branch b : ltab.branches) { int s2 = 0; for (int ri = 1; ri <= b.rows; ri++) for (int c = 0; c < 3; c++) s2 += b.max[ri][c]; lvOk &= s2 == b.levels; }
            ok(lvOk, "сумма максимумов узлов = уровней ветки (процент = сумма / уровни, вниз до целого)");
            // кадры 02.12 (свайпы старого Помощника ≈ 690 px): склейка, прикладывание к рядам таблицы, сумма = процент обзора
            String[][] trees = {{"Процветающая экономика", "econ02_", "5", "43", "56", "2016=3,2018=2,2019=2,2023=4,2027=4,2028=0,2030=0"},
                    {"Отряд 2", "squad2_02_", "5", "10", "10", "6001=2,6002=2,6003=1,6004=1,6005=2,6006=1,6007=1,6008=0,6020=0"},
                    {"Перевозка каравана", "caravan02_", "2", "40", "93", "10002=9,10003=9,10007=1,10008=0,10009=1"},
                    {"Атакующая тактика", "attack02_", "4", "43", "28", "12001=10,12004=10,12005=1,12006=1,12007=1,12008=0,12016=0"}};
            for (String[] e : trees) {
                LabTreeReader.Acc acc = new LabTreeReader.Acc(ltab.byName(e[0]));
                for (int i = 1; i <= Integer.parseInt(e[2]); i++) {
                    Bitmap f = load(new File(raw, "lt17_" + e[1] + i + ".raw")); int[] px = pixels(f);
                    acc.add(LabTreeReader.page(f, px, HelperScript.backArrow(px, f.getWidth(), f.getHeight())), 690);
                }
                LabTreeReader.Result tr = acc.result();
                boolean lv = tr != null;
                if (lv) for (String kv : e[5].split(",")) { String[] q = kv.split("="); lv &= Integer.valueOf(q[1]).equals(tr.levels.get(Integer.parseInt(q[0]))); }
                ok(tr != null && tr.complete() && tr.sum() == Integer.parseInt(e[3]) && tr.pct() == Integer.parseInt(e[4]) && lv && acc.breaks == 0,
                        "ветка «" + e[0] + "» 02.12: все узлы, сумма " + e[3] + " = " + e[4] + "% как на плитке обзора — " + tr);
            }
            { // отчёт 1.0.73 (17.12 13:58, 720×1280): «Экономика» — те же 12 кадров, что видел обход (было 6 из 23)
                LabTreeReader.Walk ew = new LabTreeReader.Walk(ltab.byName("Экономика"));
                StringBuilder ek = new StringBuilder(); LabTreeReader.Walk.Act ea = null;
                for (int i = 1; i <= 12; i++) {
                    Bitmap f = load(new File(raw, String.format("r17_lab_eco_%02d.raw", i))); int[] px = pixels(f);
                    ea = ew.next(LabTreeReader.page(f, px, HelperScript.backArrow(px, f.getWidth(), f.getHeight())), f.getWidth(), f.getHeight());
                    ek.append(ea.kind);
                    if (ea.kind != LabTreeReader.Walk.DRAG) break;
                }
                ok(ew.res != null && ew.res.complete() && ew.res.sum() == 91 && ew.res.pct() == 85 && ea != null && ea.kind == LabTreeReader.Walk.FINISH && ek.length() == 12
                        && Integer.valueOf(5).equals(ew.res.levels.get(2036)) && Integer.valueOf(2).equals(ew.res.levels.get(2039)),
                        "«Экономика» 17.12: 23 из 23 узлов, сумма 91 = 85% как на плитке (склейка не уезжает против свайпа, разрыв не теряет прочитанное) — " + ew.res + " " + ek);
                // склейка против направления свайпа не принимается: t6 → t7 при свайпе «к концу» — +385, не −536
                Bitmap f6 = load(new File(raw, "r17_lab_eco_06.raw")), f7 = load(new File(raw, "r17_lab_eco_07.raw")); int[] p6 = pixels(f6), p7 = pixels(f7);
                float d67 = LabTreeReader.Acc.shift(LabTreeReader.page(f6, p6, HelperScript.backArrow(p6, 720, 1280)), LabTreeReader.page(f7, p7, HelperScript.backArrow(p7, 720, 1280)), 420);
                ok(Math.abs(d67 - 385) < 12, "склейка t6→t7 «к концу»: сдвиг " + d67 + " (≈ +385)");
                // «Полное развитие»: заголовок не читается — ветка берётся по нажатой плитке (ScriptRunner.readOpened)
                RuTextOcrCnn tocr = RuTextOcrCnn.fromBytes(Files.readAllBytes(new File(a[0], "ru_ocr_cnn.bin").toPath()));
                Bitmap fu = load(new File(raw, "r17_lab_full_u2.raw")); int[] pu = pixels(fu);
                LabTreeReader.Walk.Act ua = new LabTreeReader.Walk(ltab.byName("Полное развитие")).next(LabTreeReader.page(fu, pu, HelperScript.backArrow(pu, 720, 1280)), 720, 1280);
                ok(LabReader.branchTitle(fu, pu, HelperScript.backArrow(pu, 720, 1280), tocr, -9, -9, null) < 0 && ua.kind == LabTreeReader.Walk.DRAG,
                        "«Полное развитие» 17.12: заголовок OCR не узнаёт, а кадр — дерево ветки (обход идёт по плитке)");
                // после закрытия ветки поверх плиток всплыла строка альянса: то же окно, кадр другой (обход бросал Лабораторию)
                Bitmap fo = load(new File(raw, "r17_lab_overview.raw")), fb = load(new File(raw, "r17_lab_back_toast.raw")); int[] po = pixels(fo), pb = pixels(fb);
                ok("lab".equals(HelperScript.titleName(pb, 720, 1280, HelperScript.backArrow(pb, 720, 1280), HelperScript.closeCross(pb, 720, 1280)))
                        && HelperScript.gridDiff(HelperScript.lumaGrid(po, 720, 1280), HelperScript.lumaGrid(pb, 720, 1280)) >= 2.5,
                        "Лаборатория 17.12: строка альянса поверх плиток — окно то же, кадр «не тот» (теперь читается заново, а не бросается)");
            }
            { // отчёт 1.0.73 (17.12 13:56): дерево лорда «Умелец» снизу вверх — было 33 из 35 (1026 и 3208)
                LordReader.Walk lw = new LordReader.Walk();
                for (int i = 1; i <= 5; i++) {
                    Bitmap f = load(new File(raw, "r17_lord_" + i + ".raw")); int[] px = pixels(f);
                    lw.next(LordReader.page(f, px, f.getWidth(), f.getHeight()), f.getWidth(), f.getHeight());
                }
                JSONObject lj = lw.acc.json();
                ok(lj != null && lj.getInt("read") == 35 && lj.getInt("of") == 35 && lj.getJSONObject("nodes").getInt("1026") == 0 && lj.getJSONObject("nodes").getInt("3208") == 0
                        && lj.getJSONObject("nodes").getInt("3206") == 1,
                        "дерево лорда 17.12: 35 из 35 (ряд 60 над плашкой 55, «0/5» со снегом/краем значка) — " + lj);
            }
            { // игрок 17.12: очки специализации дают и книги — «Доступно очков специализации: 2» с экрана, Lv.53, вложено 52 → книги 1
                LordReader.Walk lbw = new LordReader.Walk();
                for (int i = 1; i <= 5; i++) {
                    Bitmap f = load(new File(raw, "r17_lord_" + i + ".raw")); int[] px = pixels(f);
                    LordReader.Page lp = LordReader.page(f, px, f.getWidth(), f.getHeight());
                    ok(lp.free == 2, "дерево лорда 17.12, кадр " + i + ": «Доступно очков специализации: 2» — " + lp.free);
                    lbw.next(lp, f.getWidth(), f.getHeight());
                }
                JSONObject lbj = lbw.acc.json();
                ok(lbj.getInt("level") == 53 && lbj.getInt("spent") == 52 && lbj.getInt("free") == 2 && lbj.getInt("books") == 1
                        && LordReader.text(lbj, new JSONObject()).contains("свободных очков 2") && LordReader.text(lbj, new JSONObject()).contains("очков от книг 1"),
                        "лорд 17.12: Lv.53, вложено 52, свободно 2 (с экрана) → от книг 1 — " + lbj);
            }
            { // отчёт 1.0.73 (17.12 13:59): «Отправить» — строка альянса поверх Лесопилки, срезанный заголовок «Таверны»
                RuTextOcrCnn socr = RuTextOcrCnn.fromBytes(Files.readAllBytes(new File(a[0], "ru_ocr_cnn.bin").toPath()));
                ResidenceReader.Acc<ResidenceReader.Slot> sacc = ResidenceReader.sendAcc();
                int junkLv = 0;
                for (int i = 0; i <= 14; i++) {
                    Bitmap f = load(new File(raw, String.format("r17_res_send_%02d.raw", i))); int[] px = pixels(f);
                    List<ResidenceReader.Slot> sl = ResidenceReader.send(f, px, HelperScript.backArrow(px, f.getWidth(), f.getHeight()), socr);
                    if (i == 9) for (ResidenceReader.Slot x : sl) if (!x.header && x.y > 400 && x.y < 500) junkLv++;
                    sacc.add(sl);
                }
                JSONObject sjj = ResidenceReader.sendJson(sacc); JSONArray sjb = sjj.getJSONArray("buildings"); StringBuilder sjs = new StringBuilder();
                for (int i = 0; i < sjb.length(); i++) sjs.append(sjb.getJSONObject(i).getString("name")).append(sjb.getJSONObject(i).getJSONArray("levels")).append(';');
                ok(junkLv == 0, "«Отправить» 17.12, кадр 09: строки альянса не считаются местами «Lv» (" + junkLv + ")");
                ok(sjj.getInt("unread") == 0 && sjj.getInt("levels") == 37 && sjb.length() == 16
                        && sjs.toString().equals("Исследовательская лаборатория[30];Зал альянса[28];Святилище[30];Хижина строителя[20];Полигон[27,27,27,30];Лазарет[22,21,21,21];"
                            + "Казарма[25,26,26,27];Ферма[24,24,24,24,24];Лесопилка[25,25,25,25,24];Цветник[30,30,30,30,30];Таверна[14];Мастерская снаряжения[20];"
                            + "Лагерь исследователя[1];Зерновой склад[16];Древесный склад[16];Травяной склад[17];"),
                        "«Отправить» 17.12: 16 зданий, 37 уровней, ничего не потеряно (Лесопилка 5, Таверна 14) — " + sjs);
            }
            { // игрок 17.12 (скрин «Подробностей мощи»): строки под заголовками читаются, сумма строк = заголовок; «Солдат»
              // принимается, хотя запятая на одном кадре прочитана как «0» в заголовке, на другом — в строке
                RuTextOcrCnn pocr = RuTextOcrCnn.fromBytes(Files.readAllBytes(new File(a[0], "ru_ocr_cnn.bin").toPath()));
                JSONObject proot = new JSONObject();
                for (int i = 1; i <= 2; i++) PowerDetailsReader.apply(proot, PowerDetailsReader.readPage(load(new File(raw, "r17_power_" + i + ".raw")), pocr), 1000L * i);
                JSONArray pk = proot.getJSONObject("account").getJSONObject("header").getJSONArray("kpis");
                StringBuilder pg = new StringBuilder();
                for (int i = 0; i < pk.length(); i++) {
                    JSONObject pko = pk.getJSONObject(i); pg.append(pko.optString("k")).append('=').append(pko.optString("v"));
                    JSONArray pkr = pko.optJSONArray("rows"); if (pkr != null) for (int j = 0; j < pkr.length(); j++) pg.append(',').append(pkr.getJSONObject(j).optString("k")).append('=').append(pkr.getJSONObject(j).optString("v"));
                    pg.append(';');
                }
                ok(pg.toString().equals("Герой=67 168 468,Уровень героя=46 319 551,Навык героя=4 308 500,Диковинка=5 763 408,Звездный рейтинг героя=3 796 686,Снаряжение=6 980 323;"
                        + "Солдат=47 599 050,Солдат=47 599 050;Здание=10 168 200,Здание=6 840 400,Выживший=3 327 800;Технология=5 816 186,Технология=5 816 186;"
                        + "Ворон=8 874 947,Уровень ворона=4 106 857,Снаряжение ворона=2 260 790,Набор Ворона=97 300,Навык эпиграфа Ворона=2 410 000;") && !proot.has("account_power_pending"),
                        "«Подробности мощи» 17.12: все 5 частей и 13 строк под ними, «Солдат» с запятой-«0» принят — " + pg);
                ok(PowerDetailsReader.oneExtraDigit(47599050L, 475990560L) && !PowerDetailsReader.oneExtraDigit(47599050L, 47599051L) && !PowerDetailsReader.oneExtraDigit(4759905L, 475990560L),
                        "лишняя цифра на месте запятой: 47 599 050 ↔ 475990560, а не любые разные числа");
            }
            { // игрок 17.12: простой отчёт по шагам — каждый кадр проверки, жест с причиной, снимок под текстом, один HTML
                StepJournal sj = new StepJournal("Обход города", 1797490440000L);
                Object frA = new Object(), frB = new Object();
                sj.step(1797490441000L, "Лаборатория: нажимаю здание");
                sj.look(1797490442000L, StepJournal.seen("CITY", false, 120, false, false, false, 0, ""), frA);
                sj.tap(1797490443000L, 360, 640, 720, 1280);
                sj.step(1797490444000L, "Лаборатория: прокрутка · 1");
                sj.look(1797490445000L, StepJournal.seen("UNKNOWN", false, -1, false, false, true, 0, "lab"), frB);
                byte[] jpg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3, 4};
                StepJournal.Event se = sj.shot(1797490445100L, "lab_research_1", jpg, frB);
                StepJournal.saved(se, true);
                StepJournal.Event lost = sj.shot(1797490445200L, "lab_research_u9", null, null);
                StepJournal.saved(lost, false);
                sj.swipe(1797490446000L, 360, 1000, 360, 600, 600, 0, 720, 1280);
                sj.note(1797490447000L, "lab scroll end t1=3");
                sj.note(1797490447100L, "start city_sweep v15");
                sj.end(1797490448000L, "«Обход города» выполнен", true);
                String sh = sj.html("Итог: проверка", java.util.TimeZone.getTimeZone("Asia/Novosibirsk"));
                ok(sh.startsWith("<!DOCTYPE html>") && sh.contains("<meta charset=\"utf-8\">")
                        && sh.contains("Лаборатория: нажимаю здание") && sh.contains("Снимок экрана для проверки — вижу: город") && sh.contains("в архив не сохранялся")
                        && sh.contains("📷 Снимок экрана — вижу: окно «Лаборатория»") && sh.contains("data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(jpg))
                        && sh.contains("lab_research_1 — сохранён в архив") && sh.contains("снимок «lab_research_u9» — НЕ сохранился") && sh.contains("Нажатие: в середине по центру (360, 640)")
                        && sh.contains("зачем: Лаборатория: нажимаю здание") && sh.contains("Свайп снизу вверх") && sh.contains("зачем: Лаборатория: прокрутка · 1")
                        && sh.contains("Конец списка на вкладке 1: после прокрутки 3") && !sh.contains("start city_sweep") && sh.contains("✅ «Обход города» выполнен")
                        && sh.contains("13:54:01") && sh.contains("снимков сохранено 1 из 2"),
                        "отчёт по шагам: шаги, «что вижу» на каждом кадре (даже несохранённом), жест + зачем, снимок внутри файла");
                boolean b64ok = true; java.util.Random rnd = new java.util.Random(17);
                for (int len = 0; len < 40; len++) { byte[] d = new byte[len]; rnd.nextBytes(d); b64ok &= StepJournal.b64(d).equals(java.util.Base64.getEncoder().encodeToString(d)); }
                ok(b64ok, "base64 отчёта по шагам = java.util.Base64 (своя реализация: minSdk 24)");
                ok("окно игры «Выйти из игры?»".equals(StepJournal.seen("CITY", true, 1, false, false, false, 0, ""))
                        && "кольцо кнопок вокруг здания (3), сверху бегущая строка".equals(StepJournal.seen("CITY", false, -1, true, false, false, 3, ""))
                        && "окно «Дерево навыков лорда»".equals(StepJournal.seen("UNKNOWN", false, -1, false, false, true, 0, "lord_tree")),
                        "«что вижу» простыми словами: диалог выхода, кольцо, окно по заголовку");
                ok("Здание пройдено: статуи — не заходил: по прошлому чтению всё на максимуме (перепроверка раз в неделю)".equals(StepJournal.human("visit temple: statue=max"))
                        && "Здание пройдено: наставники — прочитано".equals(StepJournal.human("visit hall: mentors=ok")),
                        "заметка «visit …» простыми словами (Храм на максимуме — не заходил)");
            }
            // r75 (16.12): «Атакующая тактика» открылась не с начала — золотая «MAX» (Доп. казарма) на рамке читается по сетке рядов
            Bitmap atk = load(new File(raw, "lt17_attack_r75.raw")); int[] atkp = pixels(atk);
            LabTreeReader.Page ap = LabTreeReader.page(atk, atkp, HelperScript.backArrow(atkp, atk.getWidth(), atk.getHeight()));
            ok("[0@209=1/10, 0@823=0/10, 1@516=MAX, 1@823=0/10, 1@1130=0/10, 2@209=1/10, 2@823=0/10]".equals(ap.toString()), "r75: подписи кадра ветки, золотая MAX — " + ap);
            LabTreeReader.Acc aac = new LabTreeReader.Acc(ltab.byName("Атакующая тактика")); aac.add(ap, 0);
            LabTreeReader.Result ar = aac.result();
            ok(ar != null && ar.firstRow == 3 && ar.lastRow == 6 && Integer.valueOf(1).equals(ar.levels.get(12006)) && Integer.valueOf(1).equals(ar.levels.get(12007)) && Integer.valueOf(1).equals(ar.levels.get(12005))
                    && Integer.valueOf(0).equals(ar.levels.get(12011)) && !ar.levels.containsKey(12001) && !ar.complete(), "r75: кадр лёг на ряды 3–6 таблицы (пара 1/10, Доп. казарма MAX 1/1, тройка, центр) — " + ar);
            Bitmap rng = load(new File(raw, "lt17_ranger_r75.raw")); int[] rngp = pixels(rng);
            LabTreeReader.Acc rac = new LabTreeReader.Acc(ltab.byName("Мастерство рейнджера"));
            rac.add(LabTreeReader.page(rng, rngp, HelperScript.backArrow(rngp, rng.getWidth(), rng.getHeight())), 0);
            ok(rac.result() != null && rac.result().firstRow == 1 && rac.result().sum() == 0, "r75: «Мастерство рейнджера» с начала — ряды 1–3, всё 0");
            Bitmap lbt = load(new File(raw, "bld16_lab_branch_bs.raw")); int[] lbtp = pixels(lbt);
            LabTreeReader.Page bp = LabTreeReader.page(lbt, lbtp, HelperScript.backArrow(lbtp, lbt.getWidth(), lbt.getHeight()));
            ok("[0@285=MAX, 0@901=2/5, 1@593=MAX, 2@287=3/5, 2@901=2/5]".equals(bp.toString()), "BlueStacks 720x1280: те же колонки и шаг рядов 307 — " + bp);
            LabTreeReader.Acc bac = new LabTreeReader.Acc(ltab.byName("Процветающая экономика")); bac.add(bp, 0);
            ok(bac.result() == null && bac.why.contains("способами"), "один кадр с повторяющимся узором ложится несколько раз — не выдумываем: " + bac.why);
            // обход на модели: все 18 веток, начало в случайном месте, свайп сдвигает на свою длину без 10 px — дочитывает всё
            java.util.Random lrnd = new java.util.Random(17);
            int walksOk = 0, walksAll = 0, maxDrags = 0;
            for (LabTreeReader.Branch b : ltab.branches) for (int rep = 0; rep < 4; rep++) {
                walksAll++;
                java.util.Map<Integer, Integer> truth = new java.util.TreeMap<>();
                for (int ri = 1; ri <= b.rows; ri++) for (int c = 0; c < 3; c++) if (b.id[ri][c] != 0) truth.put(b.id[ri][c], lrnd.nextInt(b.max[ri][c] + 1));
                float top = 163, bottom = 1267, y0 = 356;
                float maxOff = Math.max(0, y0 + (b.rows - 1) * 307 - (bottom - 90));
                float off = lrnd.nextFloat() * maxOff;
                LabTreeReader.Walk wk = new LabTreeReader.Walk(b);
                for (int step = 0; step < 60; step++) {
                    LabTreeReader.Page pg = new LabTreeReader.Page(); pg.top = top; pg.bottom = bottom; pg.k = 1;
                    for (int ri = 1; ri <= b.rows; ri++) for (int c = 0; c < 3; c++) {
                        if (b.id[ri][c] == 0) continue;
                        float y = y0 + (ri - 1) * 307 - off;
                        if (y - 13 <= top || y + 13 >= bottom) continue;
                        int n = truth.get(b.id[ri][c]);
                        pg.labels.add(n == b.max[ri][c] ? new LabTreeReader.Label(c, y, -1, -1, true) : new LabTreeReader.Label(c, y, n, b.max[ri][c], false));
                    }
                    LabTreeReader.Walk.Act act = wk.next(pg, 720, 1560);
                    if (act.kind != LabTreeReader.Walk.DRAG) break;
                    float d = act.y - act.y1; d -= Math.signum(d) * 10;
                    off = Math.max(0, Math.min(maxOff, off + d));
                }
                maxDrags = Math.max(maxDrags, wk.drags);
                if (wk.res != null && wk.res.complete() && wk.res.levels.equals(truth)) walksOk++;
            }
            ok(walksOk == walksAll, "обход ветки на модели: " + walksOk + "/" + walksAll + " веток дочитаны до последнего узла и совпали, свайпов не больше " + maxDrags);
            ok(maxDrags <= LabTreeReader.Walk.MAX_DRAGS, "обход ветки укладывается в лимит свайпов");
            JSONObject prevTree = new JSONObject().put("6001", 2).put("6002", 2);
            LabTreeReader.Branch sq2 = ltab.byName("Отряд 2");
            JSONObject fullSq2 = new JSONObject(); for (int ri = 1; ri <= sq2.rows; ri++) for (int c = 0; c < 3; c++) if (sq2.id[ri][c] != 0) fullSq2.put(String.valueOf(sq2.id[ri][c]), sq2.id[ri][c] <= 6007 ? (sq2.id[ri][c] <= 6002 || sq2.id[ri][c] == 6005 ? 2 : 1) : 0);
            ok(LabTreeReader.basePct(sq2, prevTree) == -1 && LabTreeReader.basePct(sq2, fullSq2) == 10 && LabTreeReader.basePct(sq2, null) == -1,
                    "база ветки: процент по прошлому чтению всех узлов (неполное — базы нет, ветку открыть)");
            JSONObject maxAll = LabTreeReader.all(ltab.byName("Развитие"), true);
            ok(maxAll.getInt("pct") == 100 && "max".equals(maxAll.getString("from")) && LabTreeReader.all(ltab.byName("Отряд 3"), false).getInt("sum") == 0, "MAX — все узлы на максимуме, закрытая ветка — нули, без захода");
            // --- игрок 17.12: бонус реликвий по таблице игры, уровень «частями» (RelicBonus) ---
            RelicBonus rbon = new RelicBonus(hdata);
            RelicBonus.Relic pan = rbon.byName.get("Панацея");
            ok(rbon.byName.size() == 42 && pan.parts(3) == 0 && pan.parts(4) == 54 && pan.parts(5) == 162 && pan.parts(7) == 0, "таблица реликвий: 42 штуки; Панацея — ур. 4 из 54 частей, 5 — из 162, 3 и 7 — без частей");
            String[][] relw = {{"Эполет воина", "5", "45", "Здоровье героя=60066"}, {"Зуб зверя", "5", "43", "Здоровье героя=59814"},
                    {"Эполет колдуна", "5", "24", "Атака героя=409"}, {"Эполет рейнджера", "5", "19", "Защита героя=403"},
                    {"Панацея", "4", "8", "Защита героя=2153,Урон по монстрам↑=1.54%"}, {"Панацея", "4", "16", "Защита героя=2266,Урон по монстрам↑=1.57%"}};
            for (String[] e : relw) {
                java.util.Map<String, String> sh = new java.util.TreeMap<>();
                for (String kv : e[3].split(",")) { String[] q = kv.split("="); sh.put(q[0], q[1]); }
                RelicBonus.Relic rr = rbon.byName.get(e[0]); int L = Integer.parseInt(e[1]), f = Integer.parseInt(e[2]);
                ok(rbon.matchesWindow(rr, L, f, sh) && !rbon.matchesWindow(rr, L, f + 9, sh), "формула клиента: " + e[0] + " ур. " + L + " · " + f + "/" + rr.parts(L) + " → " + e[3] + " (как в окне)");
            }
            String[][] relf = {{"lt17_relic_epaulet_warrior02", "Эполет воина", "5", "45", "Здоровье героя=60066"}, {"lt17_relic_panacea02", "Панацея", "4", "8", "Защита героя=2153"},
                    {"lt17_relic_epaulet_warlock02", "Эполет колдуна", "5", "24", "Атака героя=409"}, {"bld16_relics_window_bs", "Панацея", "4", "16", "Защита героя=2266"}};
            for (String[] e : relf) {
                Bitmap f = load(new File(raw, e[0] + ".raw")); int[] px = pixels(f);
                float[] cr = HelperScript.closeCross(px, f.getWidth(), f.getHeight());
                RelicBonus.Relic rr = rbon.byName.get(e[1]); int L = Integer.parseInt(e[2]);
                int[] fr = RelicReader.fragments(f, px, cr, rocr, rr.parts(L), null);
                java.util.Map<String, String> sh = RelicReader.cardBonus(f, px, cr, rocr, null);
                String[] q = e[4].split("=");
                ok(fr != null && fr[0] == Integer.parseInt(e[3]) && fr[1] == rr.parts(L) && q[1].equals(sh.get(q[0])) && rbon.matchesWindow(rr, L, fr[0], sh),
                        e[0] + ": части «" + e[3] + "/" + rr.parts(L) + "» над полосой звёзд, " + sh + " — сходится с таблицей");
                ok(RelicReader.fragments(f, px, cr, rocr, rr.parts(L) == 54 ? 162 : 54, null) == null, e[0] + ": чужое M (не из таблицы для этого уровня) — отказ");
            }
            // r75 (16.12): «Детали бонусов» + уровни галереи; колдун один в «Атаке» — его части выводятся, остальные — окно
            java.util.Map<String, Integer> r75lv = new java.util.TreeMap<>();
            for (String kv : ("Священная чаша=4,Камень воина=4,Камень рейнджера=4,Камень колдуна=4,Эполет воина=5,Эполет рейнджера=5,Эполет колдуна=5,Зуб зверя=5,"
                    + "Рыбный амулет=2,Лунный пряник единства=1,Тыквенный призрак=2,Желудёвый домик=3,Золотое перо=3,Звездные кубики=3,Печать воина=3,Печать рейнджера=3,"
                    + "Печать колдуна=3,Карта пророчества=3,Утерянный свиток=3,Карманные часы=4,Кровь дракона=2,Панацея=4,Светоч эпохи=1,Тяжелый рыцарь=2,Сфинкс=0").split(",")) {
                String[] q = kv.split("="); r75lv.put(q[0], Integer.parseInt(q[1]));
            }
            java.util.Map<String, String> r75ov = new java.util.TreeMap<>();
            for (String kv : "Атака героя=3146,Защита героя=4563,Здоровье героя=495818,Лидерство=2,Очередь отправки на Тайные операции=3,Прирост наград за задания секретных операций=7,Урон по монстрам↑=1.57%".split(",")) {
                String[] q = kv.split("="); r75ov.put(q[0], q[1]);
            }
            RelicBonus.Sum rs75 = rbon.sum(r75lv, new java.util.TreeMap<>(), r75ov);
            ok(Integer.valueOf(36).equals(rs75.inferred.get("Эполет колдуна")) && rs75.unknown.size() == 4 && !rs75.match && rs75.mismatch.isEmpty()
                    && "3146".equals(rs75.calc.get("Атака героя")) && !rs75.calc.containsKey("Защита героя"), "r75: колдун 36/162 выведен из «Атаки 3146»; 4 неизвестных — их бонус не выдумывается — " + rs75.calc);
            ok(rbon.wantWindow("Зуб зверя", 5, r75lv, new java.util.TreeMap<>(), r75ov) && rbon.wantWindow("Панацея", 4, r75lv, new java.util.TreeMap<>(), r75ov)
                    && !rbon.wantWindow("Эполет колдуна", 5, r75lv, new java.util.TreeMap<>(), r75ov) && !rbon.wantWindow("Камень воина", 4, r75lv, new java.util.TreeMap<>(), r75ov),
                    "окно реликвии — только у уровней с частями, не объяснённых «Обзором» (колдун выведен, Камень воина без частей)");
            java.util.Map<String, int[]> kn = new java.util.TreeMap<>();
            kn.put("Панацея", new int[]{4, 16}); kn.put("Эполет рейнджера", new int[]{5, 25}); kn.put("Эполет воина", new int[]{5, 60}); kn.put("Зуб зверя", new int[]{4, 10});
            RelicBonus.Sum rk = rbon.sum(r75lv, kn, r75ov);
            ok(rk.unknown.contains("Зуб зверя") && !rk.unknown.contains("Эполет воина") && rk.calc.containsKey("Защита героя") && rk.calc.containsKey("Урон по монстрам↑"),
                    "части прошлого уровня (Зуб зверя 4 → теперь 5) не годятся; известные — в сумму — " + rk.calc);
            }
            String[][] labs = {{"lab_bs", "Экономика=85,Герой=42,Процветающая экономика=56,Солдат=93,Отряд 2=11,Полное развитие=77"},
                    {"lab_phone", "Атакующая тактика=28,Защитная тактика=2,Мастерство воина=12,Мастерство рейнджера=0,Мастерство колдуна=0,Развитие=max,Дуэль альянсов=max,Отряд 1=max"}}; // «Отряд 1» (MAX) — с 1.0.72 и без «1»
            LabReader.Page lp = null; LabReader.Acc la = null;
            for (String[] e : labs) {
                Bitmap f = bf.get(e[0]); int[] px = pixels(f);
                LabReader.Page pg = LabReader.page(f, px, HelperScript.backArrow(px, f.getWidth(), f.getHeight()), rocr);
                LabReader.Acc ac = new LabReader.Acc(); ac.add(pg);
                JSONObject br = ac.json().getJSONObject("branches");
                boolean all = true;
                for (String kv : e[1].split(",")) { String[] q = kv.split("="); all &= q[0].isEmpty() || String.valueOf(br.opt(q[0])).equals(q[1]); }
                ok(all && br.length() == e[1].split(",").length, e[0] + ": ветки Лаборатории " + br);
                lp = pg; la = ac;
            }
            int want0 = 0;
            for (LabReader.Tile t : lp.unread) if ("pct".equals(t.state) && t.pct == 0 && la.wanted(t)) want0++;
            ok(want0 == 0, "телефон: две плитки 0% без подписи между «Мастерством воина» и MAX — по месту (конец группы в кадре), открывать нечего (отчёт 1.0.72)");
            Bitmap lb = bf.get("lab_branch_bs"); int[] lbp = pixels(lb);
            int btl = LabReader.branchTitle(lb, lbp, HelperScript.backArrow(lbp, lb.getWidth(), lb.getHeight()), rocr, -9, 0, null);
            ok(btl >= 0 && "Процветающая экономика".equals(LabReader.BRANCHES[btl]), "окно ветки: заголовок «Процветающая экономика»");
            LabReader.Tile tz = new LabReader.Tile(); tz.state = "pct"; tz.pct = 0; la.put(17, tz);
            ok(Integer.valueOf(0).equals(la.json().getJSONObject("branches").opt(LabReader.BRANCHES[17])), "название из окна ветки + процент плитки — в накопитель");
            // телефон 16.12: у «Отряда 1» (MAX) тонкая «1» потерялась — «боряд» всё ещё «Отряд 1», а «отряд 2» — нет
            ok(TextMatch.plausible("боряд", "Отряд 1") && !TextMatch.plausible("отряд 2", "Отряд 1"), "лаборатория: чтение без цифры не противоречит «Отряду 1»");
            ok(TextMatch.bestOf("р1щввдшая 3кономиа", LabReader.BRANCHES, java.util.Arrays.asList(13, 14, 15)) == 14
                    && TextMatch.bestOf("р1щввдшая 3кономиа", LabReader.BRANCHES, java.util.Arrays.asList(0, 1)) == -1, "сверка с частью словаря: только кандидаты по порядку");
            JSONObject prevB = new JSONObject().put("branches", new JSONObject().put("Герой", 40).put("Отряд 4", 90)), curB = new JSONObject().put("branches", new JSONObject().put("Герой", 42));
            ok(RouteReader.mergeKept(prevB, curB, "branches") == 1 && curB.getJSONObject("branches").getInt("Герой") == 42 && curB.getJSONObject("branches").getInt("Отряд 4") == 90 && curB.getInt("kept") == 1,
                    "дозапись: новое значение остаётся, пропущенная в этот раз ветка — из прошлого чтения");
            // --- отчёт 1.0.71 (BlueStacks 16.12) ---
            {
                java.util.function.Function<String, Bitmap> L = nm -> { try { return load(new File(raw, "bs71_" + nm + ".raw")); } catch (Exception e) { throw new RuntimeException(e); } };
                RelicReader.OverviewAcc o71 = new RelicReader.OverviewAcc();
                for (String nm : new String[]{"relics_overview", "relics_overview_s1"}) {
                    Bitmap f = L.apply(nm); int[] px = pixels(f); float[] ar = HelperScript.backArrow(px, f.getWidth(), f.getHeight());
                    ok("overview".equals(RelicReader.screen(px, f.getWidth(), f.getHeight(), ar)), nm + ": вкладка «Обзор»");
                    o71.add(RelicReader.overview(f, px, ar, rocr));
                }
                JSONObject b71 = o71.json().getJSONObject("bonus");
                ok(o71.power == 3932250L && b71.length() == 7 && "3146".equals(b71.optString("Атака героя")) && "4562".equals(b71.optString("Защита героя"))
                        && "495818".equals(b71.optString("Здоровье героя")) && "1.57%".equals(b71.optString("Урон по монстрам↑")) && "2".equals(b71.optString("Лидерство"))
                        && "7".equals(b71.optString("Прирост наград за задания секретных операций")) && "3".equals(b71.optString("Очередь отправки на Тайные операции")),
                        "отчёт 1.0.71: «Обзор» на BlueStacks со значками «!» — все 7 бонусов за два кадра " + b71);
                RelicReader.GalleryAcc u71 = new RelicReader.GalleryAcc("ur");
                for (String nm : new String[]{"relics_ur", "relics_ur_s1", "relics_ur_s2", "relics_ur_s3"}) {
                    Bitmap f = L.apply(nm); int[] px = pixels(f); float[] ar = HelperScript.backArrow(px, f.getWidth(), f.getHeight());
                    ok("ur".equals(RelicReader.screen(px, f.getWidth(), f.getHeight(), ar)), nm + ": подвкладка UR");
                    u71.add(RelicReader.gallery(f, px, ar, rocr, "ur"));
                }
                ok(u71.conflict.isEmpty() && Integer.valueOf(4).equals(u71.levels.get(13)) && u71.levels.size() == 12,
                        "отчёт 1.0.71: UR — 12 полученных, «Панацея» 4 без конфликта с тёмной карточкой " + u71.levels);
                u71.inferZeros(new int[]{12, 23}); ok(u71.inferred == 0, "дробь «Обзора» не про этот каталог — нули не выводятся");
                u71.inferZeros(new int[]{13, 24}); ok(u71.inferred == 0, "полученных найдено меньше, чем в «Обзоре», — нули не выводятся");
                u71.inferZeros(new int[]{12, 24});
                JSONObject uj = u71.json();
                ok(u71.inferred == 12 && uj.getInt("read") == 24 && uj.getInt("owned") == 12 && uj.getJSONObject("levels").getInt("Сфинкс") == 0 && uj.getJSONObject("levels").getInt("Пасхальный воин") == 0,
                        "UR: найдены все 12 полученных (дробь 12/24) — остальные 12 не получены, прочитано 24/24");
                Bitmap lh = L.apply("lord_hall"); int[] lhp = pixels(lh);
                ok("lord".equals(HelperScript.titleName(lhp, lh.getWidth(), lh.getHeight(), HelperScript.backArrow(lhp, lh.getWidth(), lh.getHeight()), null)),
                        "отчёт 1.0.71: «Зал специализации» после анимации узнан (T_LORD2)");
                Bitmap cr = L.apply("crow_ring"); int[] crp = pixels(cr);
                java.util.List<float[]> rc = HelperScript.ringButtonCenters(crp, cr.getWidth(), cr.getHeight());
                ok(rc.size() == 2 && rc.get(1)[0] > rc.get(0)[0], "отчёт 1.0.71: Гнездо ворона — кольцо «Подробнее · Ворон», 2 кнопки");
                Bitmap lb2 = L.apply("lab_branch_ranger"); int[] lb2p = pixels(lb2);
                int br71 = LabReader.branchTitle(lb2, lb2p, HelperScript.backArrow(lb2p, lb2.getWidth(), lb2.getHeight()), rocr, -9, 0, null);
                ok(br71 >= 0 && "Мастерство рейнджера".equals(LabReader.BRANCHES[br71]), "отчёт 1.0.71: окно ветки «Мастерство рейнджера»");
                Bitmap la2 = L.apply("lab_after_back"); int[] la2p = pixels(la2);
                ok("lab".equals(HelperScript.titleName(la2p, la2.getWidth(), la2.getHeight(), HelperScript.backArrow(la2p, la2.getWidth(), la2.getHeight()), null)),
                        "отчёт 1.0.71: после «←» из ветки — то же окно Лаборатории (с начала списка): прокрутка повторяется, здание не бросается");
                LabReader.Page lp71 = LabReader.page(la2, la2p, HelperScript.backArrow(la2p, la2.getWidth(), la2.getHeight()), rocr);
                StringBuilder lv71 = new StringBuilder();
                if (lp71 != null) for (LabReader.Tile t : lp71.tiles) if (t.branch >= 0) lv71.append(LabReader.BRANCHES[t.branch]).append('=').append("max".equals(t.state) ? "max" : String.valueOf(t.pct)).append(';');
                ok(lp71 != null && lp71.tiles.size() == 6 && lv71.toString().contains("Полное развитие=77;") && lv71.toString().contains("Солдат=94;"),
                        "отчёт 1.0.71: Лаборатория — 6 плиток, «Полное развитие» 77% (светлый промежуток под ней не сливает плитки) " + lv71);
                Bitmap ls1 = L.apply("lab_s1"); int[] ls1p = pixels(ls1);
                LabReader.Page lq71 = LabReader.page(ls1, ls1p, HelperScript.backArrow(ls1p, ls1.getWidth(), ls1.getHeight()), rocr);
                StringBuilder lw71 = new StringBuilder();
                if (lq71 != null) for (LabReader.Tile t : lq71.tiles) if (t.branch >= 0) lw71.append(LabReader.BRANCHES[t.branch]).append('=').append(t.pct).append(';');
                ok(lq71 != null && lq71.tiles.size() == 6 && lw71.toString().contains("Отряд 4=90;") && lw71.toString().contains("Элитное войско=90;") && lw71.toString().contains("Защитная тактика=2;"),
                        "отчёт 1.0.71: второй ряд после прокрутки тоже читается (6 плиток) " + lw71);
                HelperScript cs14 = HelperScript.parse(read(new File(repoDir, "city_sweep.json")), "repo");
                JSONObject crowOpen = null;
                for (int i = 0; i < cs14.steps.length(); i++) if ("crow".equals(cs14.steps.getJSONObject(i).optString("key"))) crowOpen = cs14.steps.getJSONObject(i).getJSONArray("open").getJSONObject(0);
                ok(cs14.version >= 14 && crowOpen != null && crowOpen.getInt("ring") == 1 && crowOpen.getInt("ring_of") == 2, "обход v14: Гнездо ворона — кольцо, кнопка «Ворон» (2-я из 2)");
                JSONObject boostOpen = null;
                for (int i = 0; i < cs14.steps.length(); i++) if ("sanct".equals(cs14.steps.getJSONObject(i).optString("key")))
                    for (int j = 0; j < cs14.steps.getJSONObject(i).getJSONArray("open").length(); j++)
                        if ("boost".equals(cs14.steps.getJSONObject(i).getJSONArray("open").getJSONObject(j).optString("title"))) boostOpen = cs14.steps.getJSONObject(i).getJSONArray("open").getJSONObject(j);
                ok(cs14.version >= 15 && boostOpen != null && "[\"battle\",\"economy\"]".equals(boostOpen.getJSONArray("tab_keys").toString())
                        && boostOpen.getJSONArray("tabs").length() == 2 && "[0,1]".equals(boostOpen.getJSONArray("expand").toString()),
                        "обход v15: «Усиление» — только «Битва» и «Экономика», «Щит» не открывается (игрок 17.12: «там ничего нет») " + boostOpen);
            }
            // --- отчёт 1.0.72 (BlueStacks 16.12, два обхода подряд) ---
            {
                java.util.function.Function<String, Bitmap> L = nm -> { try { return load(new File(raw, "bs72_" + nm + ".raw")); } catch (Exception e) { throw new RuntimeException(e); } };
                String[][] tt = {{"hall_ticker", "hall"}, {"lord_tree_ticker", "lord_tree"}, {"relics_ticker", "relics"}, {"boost_ticker", "boost"}, {"lab_branch_ticker", ""}};
                for (String[] c : tt) {
                    Bitmap f = L.apply(c[0]); int[] px = pixels(f); int fw = f.getWidth(), fh = f.getHeight();
                    float[] cr = HelperScript.closeCross(px, fw, fh), ar = cr != null ? null : HelperScript.backArrow(px, fw, fh);
                    ok(HeroScreen.hasScrollingTopBanner(f) && (c[1].isEmpty() || HelperScript.tickerRuleTop(px, fw, fh) >= 0), c[0] + ": бегущая строка найдена");
                    String got = HelperScript.titleName(px, fw, fh, ar, cr);
                    ok(c[1].equals(got), "отчёт 1.0.72: " + c[0] + " под бегущей строкой → «" + c[1] + "» (" + got + ")");
                }
                Bitmap s2 = L.apply("lab_s2"); int[] s2p = pixels(s2);
                LabReader.Page p2 = LabReader.page(s2, s2p, HelperScript.backArrow(s2p, s2.getWidth(), s2.getHeight()), rocr);
                StringBuilder q2 = new StringBuilder(); int un2 = 0;
                if (p2 != null) { for (LabReader.Tile t : p2.tiles) if (t.branch >= 0) q2.append(LabReader.BRANCHES[t.branch]).append('=').append("pct".equals(t.state) ? String.valueOf(t.pct) : t.state).append(';'); un2 = p2.unread.size(); }
                ok(p2 != null && q2.toString().contains("Мастерство рейнджера=0;") && q2.toString().contains("Мастерство колдуна=0;") && un2 == 0,
                        "отчёт 1.0.72: «Мастерство рейнджера» и «колдуна» по месту между «Мастерством воина» и «Развитием» (MAX), открывать нечего " + q2);
                Bitmap s3 = L.apply("lab_s3"); int[] s3p = pixels(s3);
                LabReader.Page p3 = LabReader.page(s3, s3p, HelperScript.backArrow(s3p, s3.getWidth(), s3.getHeight()), rocr);
                StringBuilder q3 = new StringBuilder();
                if (p3 != null) for (LabReader.Tile t : p3.tiles) if (t.branch >= 0) q3.append(LabReader.BRANCHES[t.branch]).append('=').append(t.state).append(';');
                ok(p3 != null && p3.tiles.size() == 6 && q3.toString().contains("Отряд 1=max;") && q3.toString().contains("Дуэль альянсов=max;") && q3.toString().contains("Отряд 3=locked;"),
                        "отчёт 1.0.72: последний ряд Лаборатории (до панели без промежутка) и закрытая ветка читаются " + q3);
                LabReader.Acc acc = new LabReader.Acc();
                for (int ri = 0; ri < 9; ri++) { LabReader.Tile pt = new LabReader.Tile(); pt.state = "pct"; pt.pct = 50; acc.put(LabReader.ORDER[ri] - 1, pt); } // ряды выше — из кадров до s2
                acc.add(LabReader.page(L.apply("lab_s2"), s2p, HelperScript.backArrow(s2p, s2.getWidth(), s2.getHeight()), rocr));
                int wanted3 = 0;
                for (LabReader.Tile t : p3.unread) if (acc.wanted(t)) wanted3++;
                ok(wanted3 == 0, "после кадра s2 плитки 0 % в s3 (без соседа сверху) не открываются — их ветки уже прочитаны");
                // Резиденция: неполное чтение (вкладка открылась у конца списка) не затирает полное
                JSONObject prevR = new JSONObject().put("buildings", new JSONArray()
                        .put(new JSONObject().put("name", "Лазарет").put("rows", new JSONArray().put(1).put(2)))
                        .put(new JSONObject().put("name", "Ферма").put("rows", new JSONArray().put(3)))
                        .put(new JSONObject().put("name", "Хижина строителя").put("rows", new JSONArray().put(4))));
                JSONObject curR = new JSONObject().put("buildings", new JSONArray()
                        .put(new JSONObject().put("name", "Хижина строителя").put("rows", new JSONArray().put(5)))
                        .put(new JSONObject().put("name", "Ферма").put("rows", new JSONArray()))
                        .put(new JSONObject().put("name", "?").put("rows", new JSONArray().put(6))));
                ResidenceReader.mergeKept(prevR, curR);
                JSONArray mb = curR.getJSONArray("buildings");
                ok(mb.length() == 4 && "Лазарет".equals(mb.getJSONObject(0).getString("name")) && mb.getJSONObject(0).getInt("old") == 1
                        && "Ферма".equals(mb.getJSONObject(1).getString("name")) && mb.getJSONObject(1).getJSONArray("rows").length() == 1
                        && mb.getJSONObject(2).getJSONArray("rows").getInt(0) == 5 && !mb.getJSONObject(2).has("old")
                        && "?".equals(mb.getJSONObject(3).getString("name")) && curR.getInt("kept") == 2,
                        "отчёт 1.0.72: Резиденция с дозаписью — пропущенные и пустые здания из прошлого чтения, новые значения поверх " + mb);
                // Гнездо ворона (игрок 16.12: «ворона читать будет?»): Lv, мощь, параметры и бонусы снаряжения
                {
                    java.util.function.Function<String, Bitmap> B = nm -> { try { return load(new File(raw, nm + ".raw")); } catch (Exception e) { throw new RuntimeException(e); } };
                    String[][] cc = {
                        {"bs72_crow_stats", "0", "135", "8872777", "{atk=70463, def=65100, hero_atk=13388, hero_def=12369, hero_hp=1773296, hp=9851646}", "{}"},
                        {"bld16_crow_phone", "0", "135", "8793739", "{atk=69863, def=64412, hero_atk=13274, hero_def=12238, hero_hp=1747075, hp=9705976}", "{}"},
                        {"bld16_crow_gear_bs", "1", "-1", "8872777", "{}", "{crit_dmg=3%, hero_atk=10969, hero_atk_pct=5%, hero_def=14693, hero_dmg=5.275%, hero_hp=2046615, hero_hp_pct=8%}"},
                        // телефон 16.12: «Атака ворона» без «г» — сверка только с подписями героя, затем «вор» → строка ворона
                        {"ph72_crow_gear", "1", "-1", "8874947", "{}", "{crit_dmg=3%, hero_atk=11029, hero_atk_pct=5%, hero_def=14753, hero_dmg=5.3%, hero_hp=2046615, hero_hp_pct=8%}"}};
                    CrowReader.Acc ca = new CrowReader.Acc();
                    for (String[] c : cc) {
                        Bitmap f = B.apply(c[0]); int[] px = pixels(f);
                        CrowReader.Page cp = CrowReader.page(f, px, rocr);
                        String st = cp == null ? "null" : cp.stats.toString(), bo = cp == null ? "null" : cp.bonus.toString();
                        ok(cp != null && cp.tab == Integer.parseInt(c[1]) && cp.level == Integer.parseInt(c[2]) && cp.power == Long.parseLong(c[3])
                                && c[4].equals(st) && c[5].equals(bo) && cp.unread == 0,
                                "ворон " + c[0] + ": вкладка " + c[1] + ", Lv " + (cp == null ? "?" : cp.level) + ", мощь " + (cp == null ? "?" : cp.power) + " " + st + " " + bo);
                        if (c[0].startsWith("bs72") || c[0].contains("gear_bs")) ca.add(cp);
                    }
                    // отчёт 1.0.72 (телефон): «Подробности мощи» — 13 строк, запись в профиль подтверждает все четыре части
                    Bitmap pw = B.apply("ph72_power_details");
                    List<PowerDetailsReader.Item> pwr = PowerDetailsReader.readPage(pw, rocr);
                    JSONObject pwRoot = new JSONObject();
                    List<String> pwDone = PowerDetailsReader.apply(pwRoot, pwr, 1000L);
                    List<String> pwAgain = PowerDetailsReader.apply(pwRoot, pwr, 2000L);
                    ok(pwr.size() == 13 && pwDone.size() == 4 && pwAgain.size() == 4
                            && "67 149 834".equals(pwRoot.getJSONObject("account").getJSONObject("header").getJSONArray("kpis").getJSONObject(0).getString("v")),
                            "мощь (телефон): 13 строк, части подтверждены и повторно " + pwr.size() + " " + pwDone + " " + pwAgain);
                    // отчёт 1.0.72 (телефон): вместо кольца Святилища — «Странный базар»: окно со стрелкой, не «Усиление»
                    Bitmap bz = B.apply("ph72_sanct_bazaar"); int[] bzp = pixels(bz);
                    float[] bza = HelperScript.backArrow(bzp, bz.getWidth(), bz.getHeight());
                    ok(bza != null && HelperScript.closeCross(bzp, bz.getWidth(), bz.getHeight()) == null && !"boost".equals(HelperScript.titleName(bzp, bz.getWidth(), bz.getHeight(), bza, null)),
                            "Святилище: «Странный базар» — чужое окно (закрыть и нажать здание ещё раз)");
                    // отчёт 1.0.72 (телефон): пять Ферм и пять Цветников с одинаковыми уровнями — склейка не теряет пятое здание
                    ResidenceReader.Acc<ResidenceReader.Slot> ps = ResidenceReader.sendAcc();
                    for (int i = 4; i <= 10; i++) {
                        Bitmap rf = B.apply("ph72_res_send_s" + i); int[] rp = pixels(rf);
                        ps.add(ResidenceReader.send(rf, rp, HelperScript.backArrow(rp, rf.getWidth(), rf.getHeight()), rocr));
                    }
                    JSONArray psb = ResidenceReader.sendJson(ps).getJSONArray("buildings"); StringBuilder pss = new StringBuilder();
                    for (int i = 0; i < psb.length(); i++) pss.append(psb.getJSONObject(i).getString("name")).append(psb.getJSONObject(i).getJSONArray("levels")).append(';');
                    ok(pss.toString().contains("Ферма[24,24,24,24,24];Лесопилка[25,25,25,25,24];Цветник[30,30,30,30,30];Таверна[14];"),
                            "Резиденция (телефон): пять Ферм и пять Цветников " + pss);
                    Bitmap ep = B.apply("bld16_crow_epigraph_bs"); int[] epp = pixels(ep);
                    // игрок 17.12: «Чертёж эпиграфа» — этап, мощь чертежа и звёзды; верхний эпиграф BlueStacks закрыт плашкой записи
                    CrowReader.Page epg = CrowReader.page(ep, epp, rocr);
                    ok(CrowReader.tab(epp, ep.getWidth(), ep.getHeight()) == 3 && epg != null && epg.epStage == 2 && epg.epOpen == 2 && "23.3M".equals(epg.epPower)
                            && "[-1, 5, 1, 2]".equals(java.util.Arrays.toString(epg.epStars)),
                            "ворон: «Чертёж эпиграфа» (BlueStacks) — этап II из 2, 23.3M, звёзды [верх закрыт, 5, 1, 2] " + (epg == null ? "null" : epg.epStage + "/" + epg.epOpen + " " + epg.epPower + " " + java.util.Arrays.toString(epg.epStars) + " " + epg.debug));
                    Bitmap ep2 = B.apply("ph72_crow_epigraph"); int[] ep2p = pixels(ep2);
                    CrowReader.Page epq = CrowReader.page(ep2, ep2p, rocr);
                    ok(epq != null && epq.epStage == 1 && epq.epOpen == 2 && "30.6M".equals(epq.epPower) && "[2, 2, 2, 2]".equals(java.util.Arrays.toString(epq.epStars)) && epq.unread == 0,
                            "ворон: «Чертёж эпиграфа» (телефон) — этап I из 2, 30.6M, по 2 звезды " + (epq == null ? "null" : epq.epStage + "/" + epq.epOpen + " " + epq.epPower + " " + java.util.Arrays.toString(epq.epStars) + " " + epq.debug));
                    ca.add(epg); ca.add(epq);
                    // игрок 17.12: «Развитие Ворона» — числа открытой панели; закрытая панель — только синяя кнопка (нажать раз)
                    Bitmap gr = B.apply("ph72_crow_grow"); int[] grp = pixels(gr);
                    CrowReader.Page gp = CrowReader.page(gr, grp, rocr);
                    ok(gp != null && gp.tab == 2 && "{atk=8674, def=8675, epigraph=1, hp=1470586, lv=263}".equals(gp.grow.toString()) && gp.growButton == null && gp.unread == 0,
                            "ворон: «Развитие Ворона» (телефон) — здоровье, атака, защита, бонус эпиграфа, Lv " + (gp == null ? "null" : gp.grow + " " + gp.debug));
                    Bitmap gc = B.apply("bld16_crow_grow_closed_bs"); int[] gcp = pixels(gc);
                    CrowReader.Page gq = CrowReader.page(gc, gcp, rocr);
                    ok(gq != null && gq.tab == 2 && gq.grow.isEmpty() && gq.growButton != null && Math.abs(gq.growButton[0] - 362) < 30 && Math.abs(gq.growButton[1] - 890) < 30,
                            "ворон: «Развитие Ворона» закрыто (BlueStacks) — кнопка посередине " + (gq == null || gq.growButton == null ? "нет" : gq.growButton[0] + "," + gq.growButton[1]));
                    for (String nm : new String[]{"bs72_crow_stats", "ph72_crow_gear", "bld16_crow_epigraph_bs", "bs71_crow_ring"}) {
                        Bitmap f = B.apply(nm); int[] px = pixels(f);
                        CrowReader.Page q = CrowReader.page(f, px, rocr);
                        ok(q == null || q.growButton == null && q.grow.isEmpty(), "ворон " + nm + ": кнопки «Развитие Ворона» нет — нажимать нечего");
                    }
                    ca.add(gp);
                    Bitmap crg = B.apply("bs71_crow_ring"); int[] crgp = pixels(crg);
                    ok(CrowReader.tab(crgp, crg.getWidth(), crg.getHeight()) < 0, "ворон: город с кольцом — не окно ворона");
                    JSONObject cj = ca.json();
                    ok(cj != null && cj.getInt("level") == 135 && cj.getLong("power") == 8872777L && cj.getJSONObject("stats").length() == 6 && cj.getJSONObject("bonus").length() == 7 && cj.getJSONObject("grow").length() == 5 && ca.conflict.isEmpty()
                            && cj.getJSONObject("epigraph").getInt("stages_open") == 2 && "30.6M".equals(cj.getJSONObject("epigraph").getJSONObject("1").getString("power"))
                            && cj.getJSONObject("epigraph").getJSONObject("2").getJSONObject("stars").length() == 3,
                            "ворон: четыре вкладки склеены в account_route.crow " + cj);
                    JSONObject part = new JSONObject().put("power", 8900000L).put("bonus", new JSONObject().put("crit_dmg", "3%"));
                    int kept = CrowReader.mergePrev(cj, part);
                    ok(part.getLong("power") == 8900000L && part.getInt("level") == 135 && part.getJSONObject("stats").length() == 6 && part.getJSONObject("bonus").length() == 7 && part.getJSONObject("grow").length() == 5 && part.getJSONObject("epigraph").length() == 3 && kept == 21 && part.getInt("kept") == 21,
                            "ворон: вкладка не прочиталась — её числа из прошлого чтения, новое поверх " + part);
                }
            }
            ok(HelperScript.parse(read(new File(repoDir, "city_sweep.json")), "repo").version >= 13, "обход города v13");
        }
        // --- шаг набора с замороженными парами переодевания (21.12) ---
        String setGear = "{\"schema\":7,\"id\":\"sg\",\"title\":\"Набор\",\"version\":1,\"steps\":["
            + "{\"op\":\"run\",\"id\":\"gear_transfer\",\"pairs\":{\"sources\":[\"H01\"],\"recipients\":[\"H07\"]}},"
            + "{\"op\":\"run\",\"id\":\"gear_restore\"}]}";
        HelperScript sg = HelperScript.parse(setGear, "test");
        ok(sg.steps.length() == 2, "набор с переодеванием разобран");
        ok(sg.steps.optJSONObject(0).optJSONObject("pairs") != null
                && sg.steps.optJSONObject(0).optJSONObject("pairs").optJSONArray("sources").length() == 1,
            "пары первого шага сохранены в steps");
        ok(sg.steps.optJSONObject(1).optJSONObject("pairs") == null, "шаг возврата — без пар");
        ok(rejects("{\"schema\":7,\"id\":\"sg2\",\"title\":\"Н\",\"version\":1,\"steps\":["
                + "{\"op\":\"run\",\"id\":\"gear_transfer\",\"pairs\":{\"sources\":[\"H01\",\"H02\"],\"recipients\":[\"H07\"]}}]}",
            "run.pairs"), "две пары в шаге отклоняются");
        ok(rejects("{\"schema\":6,\"id\":\"sg3\",\"title\":\"Н\",\"version\":1,\"steps\":["
                + "{\"op\":\"gear_transfer\"}]}",
            "переодевание"), "прямой шаг переодевания — только в схеме 7");
        HelperScript sg4 = HelperScript.parse("{\"schema\":6,\"id\":\"sg4\",\"title\":\"Н\",\"version\":1,\"steps\":["
            + "{\"op\":\"run\",\"id\":\"gear_transfer\",\"pairs\":{\"sources\":[\"H01\"],\"recipients\":[\"H07\"]}}]}", "test");
        ok(sg4.steps.optJSONObject(0).optJSONObject("pairs") != null,
            "набор схемы 6 со вложенным переодеванием разрешён (схему держит сам скрипт)");

        System.out.println("HelperScriptTest PASS (" + n + ")");
    }
    /** Обход вкладки на модели списка (см. тест «обход»); changeIdx ≥ 0 — у этой строки значение на 1.00 больше.
     *  {fin, мимо кнопок, впустую, снимков, раскрытых в конце, строк}. */
    static int[] simWalk(BoostReader.Walk zw, String zkey, float zk, int seed, int changeIdx) throws Exception {
                boolean bottom = seed >= 4; int panelTaps = 0, looks = 0;
                String[] lst = BoostReader.list(zkey); int n = lst.length; java.util.Random rnd = new java.util.Random(seed);
                int[] lines = new int[n]; long[] val = new long[n];
                for (int i = 0; i < n; i++) { lines[i] = 1 + rnd.nextInt(6); val[i] = 100 * (1 + rnd.nextInt(50)); }
                int listTop = Math.round(410 * zk + BoostReader.LIST_TOP * zk), listBottom = Math.round(410 * zk + BoostReader.LIST_BOTTOM * zk);
                int offset = bottom ? 1 << 20 : 0, badTaps = 0; java.util.Set<Integer> open = new java.util.HashSet<>();
                boolean fin = false; if (changeIdx >= 0) val[changeIdx] += 100;
                for (int step = 0; step < 400 && !fin; step++) {
                    int[] ys = layout(n, lines, open, listTop, zk, 0);
                    int contentEnd = ys[n], maxOff0 = Math.max(0, contentEnd - listBottom + Math.round(10 * zk));
                    offset = Math.min(offset, maxOff0);
                    for (int i = 0; i <= n; i++) ys[i] -= offset;
                    looks++;
                    BoostReader.Page zp = new BoostReader.Page(); zp.k = zk; zp.listTop = listTop; zp.listBottom = listBottom; zp.aligned = true;
                    for (int i = 0; i < n; i++) {
                        if (ys[i] - 24 * zk <= listTop || ys[i] + 24 * zk >= listBottom) continue;
                        BoostReader.Row zr = new BoostReader.Row(); zr.y = ys[i]; zr.idx = i; zr.value = rnd.nextInt(4) == 0 ? -1 : val[i]; zr.expanded = open.contains(i);
                        if (zr.expanded) {
                            int pb = Math.round(ys[i] + 24 * zk + (38 * lines[i] + 4) * zk);
                            if (pb < listBottom) { zr.panelBottom = pb; JSONObject parts = new JSONObject(); for (int j = 0; j < lines[i]; j++) parts.put("s" + j, BoostReader.format(j == 0 ? val[i] : 0, false)); zr.partsAll = parts; zr.partsSum = val[i]; if (zr.value >= 0) zr.parts = parts; }
                        }
                        zp.rows.add(zr);
                    }
                    BoostReader.Walk.Act act = zw.next(zp.rows.size() < 2 || rnd.nextInt(15) == 0 ? null : zp, zk);
                    if (act.kind == BoostReader.Walk.FINISH) { fin = true; break; }
                    if (act.kind == BoostReader.Walk.TAP || act.kind == BoostReader.Walk.TAP2) {
                        int hit = -1; for (BoostReader.Row zr : zp.rows) if (Math.abs(zr.y - act.y) < 15 * zk) hit = zr.idx;
                        if (hit < 0) { badTaps++; continue; }
                        if (rnd.nextInt(10) != 0 && !open.remove(hit)) open.add(hit);
                    }
                    if (act.kind == BoostReader.Walk.TAP2) { // второе нажатие — по раскладке после первого
                        int[] y2 = layout(n, lines, open, listTop, zk, 0);
                        int off2 = Math.min(offset, Math.max(0, y2[n] - listBottom + Math.round(10 * zk))); // упор в конец
                        for (int i = 0; i < n; i++) y2[i] -= off2;
                        int hit = -1;
                        for (int i = 0; i < n; i++) if (Math.abs(y2[i] - act.y1) < 15 * zk && y2[i] - 24 * zk > listTop && y2[i] + 24 * zk < listBottom) hit = i;
                        if (hit < 0) { panelTaps++; continue; } // мимо кнопок: в панель или в промежуток — ничего не нажато
                        if (rnd.nextInt(10) != 0 && !open.remove(hit)) open.add(hit);
                    }
                    if (act.kind == BoostReader.Walk.DRAG) { int maxOff = Math.max(0, contentEnd - listBottom + Math.round(10 * zk)); offset = Math.max(0, Math.min(maxOff, offset + act.y - act.y1)); }
                }
                return new int[]{fin ? 1 : 0, badTaps, panelTaps, looks, open.size(), n};
    }
    /** Модель списка «Усиления»: центры кнопок строк (строка 76, панель 38 на источник + 4); [n] — конец содержимого. */
    static int[] layout(int n, int[] lines, java.util.Set<Integer> open, int listTop, float zk, int offset) {
        int[] ys = new int[n + 1]; int y = Math.round(listTop + 27 * zk) - offset;
        for (int i = 0; i < n; i++) { ys[i] = y; y += Math.round(76 * zk); if (open.contains(i)) y += Math.round((38 * lines[i] + 4) * zk); }
        ys[n] = y + offset; return ys;
    }
}
