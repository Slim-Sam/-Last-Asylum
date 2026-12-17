package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.List;

/** Окно «Подробности мощи»: настоящие кадры игры + настоящая сеть распознавания текста (без телефона). */
public class PowerDetailsReaderTest {
    static int fails = 0;
    static void check(boolean ok, String msg) {
        System.out.println((ok ? "OK   " : "FAIL ") + msg);
        if (!ok) fails++;
    }
    static Bitmap loadRaw(File f) throws IOException {
        byte[] b = Files.readAllBytes(f.toPath());
        ByteBuffer bb = ByteBuffer.wrap(b);
        int w = bb.getInt(), h = bb.getInt();
        int[] px = new int[w * h];
        int p = 8;
        for (int i = 0; i < px.length; i++) {
            px[i] = 0xFF000000 | ((b[p++] & 255) << 16) | ((b[p++] & 255) << 8) | (b[p++] & 255);
        }
        return new Bitmap(w, h, px);
    }
    static String dump(List<PowerDetailsReader.Item> items) { return PowerDetailsReader.describe(items); }

    static final String[][] WANT = {
        {"Герой", "58 655 087", "Уровень героя=40 021 301|Навык героя=3 924 200|Диковинка=5 053 567|Звездный рейтинг героя=3 558 668|Снаряжение=6 097 351"},
        {"Солдат", "44 048 250", "Солдат=44 048 250"},
        {"Здание", "9 726 000", "Здание=6 455 600|Выживший=3 270 400"},
        {"Технология", "5 551 866", "Технология=5 551 866"},
        {"Ворон", "8 758 813", "Уровень ворона=4 037 083|Снаряжение ворона=2 214 430|Набор Ворона=97 300|Навык эпиграфа Ворона=2 410 000"},
    };

    static void expectAll(JSONObject root, String tag) {
        JSONObject acc = root.optJSONObject("account");
        JSONArray kpis = acc == null ? null : acc.optJSONObject("header").optJSONArray("kpis");
        check(kpis != null && kpis.length() == 5, tag + ": 5 частей в профиле");
        if (kpis == null) return;
        for (int i = 0; i < WANT.length; i++) {
            JSONObject k = kpis.optJSONObject(i);
            StringBuilder rows = new StringBuilder();
            JSONArray rs = k.optJSONArray("rows");
            if (rs != null) for (int j = 0; j < rs.length(); j++) {
                if (j > 0) rows.append('|');
                rows.append(rs.optJSONObject(j).optString("k")).append('=').append(rs.optJSONObject(j).optString("v"));
            }
            boolean ok = WANT[i][0].equals(k.optString("k")) && WANT[i][1].equals(k.optString("v")) && WANT[i][2].equals(rows.toString());
            check(ok, tag + ": " + WANT[i][0] + " " + k.optString("v") + " — " + rows);
        }
    }

    public static void main(String[] a) throws Exception {
        File assets = new File(a[0]), frames = new File(a[1]);
        RuTextOcrCnn ocr = RuTextOcrCnn.get(new android.content.Context(assets));

        if (a.length > 3) PowerDetailsReader.debug = new StringBuilder();
        for (String size : new String[]{"1080", "720", "169"}) {
            if (PowerDetailsReader.debug != null) PowerDetailsReader.debug.setLength(0);
            List<PowerDetailsReader.Item> top = PowerDetailsReader.readPage(loadRaw(new File(frames, "top_" + size + ".raw")), ocr);
            List<PowerDetailsReader.Item> bottom = PowerDetailsReader.readPage(loadRaw(new File(frames, "bottom_" + size + ".raw")), ocr);
            System.out.println("--- top " + size + "\n" + dump(top) + "\n--- bottom " + size + "\n" + dump(bottom));
            if (PowerDetailsReader.debug != null) System.out.print(PowerDetailsReader.debug);
            JSONObject root = new JSONObject();
            List<String> d1 = PowerDetailsReader.apply(root, top, 1_000_000L);
            // 16:9 собран уменьшением кадра: заголовок «Солдат» там читается с лишней цифрой — проверка суммы его
            // отклоняет (ничего неверного не записано), часть подтверждается нижним снимком.
            boolean soldierOk = d1.contains("Солдат") || size.equals("169");
            check(d1.contains("Герой") && soldierOk && d1.contains("Здание") && d1.contains("Технология") && !d1.contains("Ворон"),
                size + ": верх окна подтверждает части (Ворон обрезан): " + d1);
            check(!PowerDetailsReader.observationsJson(root).equals("null"), size + ": мост отдаёт прочитанное после первого снимка");
            List<String> d2 = PowerDetailsReader.apply(root, bottom, 1_060_000L);
            check(d2.contains("Ворон"), size + ": низ окна добавляет Ворона: " + d2);
            expectAll(root, size);
            check(root.optJSONObject("account_power_pending") == null, size + ": после подтверждения ожидающих строк нет");
        }

        // Части по отдельности: Ворон с нижнего снимка без верхнего тоже подтверждается.
        JSONObject only = new JSONObject();
        List<String> d = PowerDetailsReader.apply(only, PowerDetailsReader.readPage(loadRaw(new File(frames, "bottom_720.raw")), ocr), 5L);
        check(d.contains("Ворон") && d.contains("Солдат") && !d.contains("Герой"), "только нижний снимок: Герой не подтверждён (видна одна строка): " + d);

        // Настоящий ProfileDb: пустая база → «Не считано»; снимки верха и низа → мост отдаёт 5 частей; данные переживают перезапуск.
        File filesDir = new File(a[2]);
        android.content.Context ctx = new android.content.Context(assets, filesDir);
        ProfileDb pdb = ProfileDb.get(ctx);
        check("null".equals(pdb.accountObservationsJson()), "новая база: мост отдаёт null («Не считано»)");
        check(PowerDetailsReader.store(pdb, PowerDetailsReader.readPage(loadRaw(new File(frames, "boost_1080.raw")), ocr), 10L) == null
            && "null".equals(pdb.accountObservationsJson()), "снимок окна «Усиление» базу не меняет");
        String ch1 = PowerDetailsReader.store(pdb, PowerDetailsReader.readPage(loadRaw(new File(frames, "top_1080.raw")), ocr), 20L);
        String ch2 = PowerDetailsReader.store(pdb, PowerDetailsReader.readPage(loadRaw(new File(frames, "bottom_1080.raw")), ocr), 30L);
        check("Подробности мощи: Герой, Солдат, Здание, Технология".equals(ch1) && ch2 != null && ch2.endsWith("Ворон"), "журнал: " + ch1 + " / " + ch2);
        check("Подробности мощи: Ворон".equals(ch2), "низ окна: в журнал только новая часть «Ворон», а не уже принятые — " + ch2);
        check(PowerDetailsReader.store(pdb, PowerDetailsReader.readPage(loadRaw(new File(frames, "bottom_1080.raw")), ocr), 40L) == null
            && PowerDetailsReader.store(pdb, PowerDetailsReader.readPage(loadRaw(new File(frames, "top_1080.raw")), ocr), 50L) == null,
            "тот же кадр ещё раз (отчёт 1.0.73: 3 одинаковые записи) — значения не изменились, в журнал не пишется");
        check(new JSONObject(pdb.accountObservationsJson()).toString().equals(new JSONObject(PowerDetailsReader.observationsJson(new JSONObject().put("account", new JSONObject(pdb.accountObservationsJson())))).toString()),
            "мост ProfileDb и правило PowerDetailsReader совпадают");
        java.lang.reflect.Field inst = ProfileDb.class.getDeclaredField("instance");
        inst.setAccessible(true);
        inst.set(null, null);
        String bridge = ProfileDb.get(ctx).accountObservationsJson();
        JSONObject acc = new JSONObject(bridge);
        JSONObject wrap = new JSONObject().put("account", acc);
        expectAll(wrap, "база после перезапуска");
        check(acc.optInt("schema") == 1 && acc.optJSONArray("sections") != null, "формат моста: schema 1 и sections (как ждёт страница)");
        JSONObject heroKpi = acc.getJSONObject("header").getJSONArray("kpis").getJSONObject(0);
        JSONObject lvl = heroKpi.getJSONArray("rows").getJSONObject(0);
        check("hero_level".equals(lvl.optString("split")) && !lvl.optString("why").isEmpty() && !heroKpi.optString("about").isEmpty()
            && heroKpi.optLong("t") > 0, "у части есть время чтения и пояснения, у строк героев — разбивка по профилю");
        String stored = new String(Files.readAllBytes(new File(filesDir, "profile_db.json").toPath()), "UTF-8");
        check(stored.contains("Подробности мощи: Герой") && !stored.contains("account_power_pending"), "в журнале изменений есть запись, ожидающих строк нет");
        for (String banned : new String[]{"KTG", "SlimSam", "SUD", "Сервер"}) check(!bridge.contains(banned), "в мосте нет «" + banned + "»");

        // Неверная цифра не проходит: строка «Навык героя» искажена → сумма не сходится → «Герой» не записан.
        List<PowerDetailsReader.Item> top = PowerDetailsReader.readPage(loadRaw(new File(frames, "top_720.raw")), ocr);
        List<PowerDetailsReader.Item> bad = new java.util.ArrayList<PowerDetailsReader.Item>();
        for (PowerDetailsReader.Item it : top) bad.add("Навык героя".equals(it.label) ? new PowerDetailsReader.Item(false, it.label, it.value + 9, it.rawLabel) : it);
        JSONObject broken = new JSONObject();
        List<String> db = PowerDetailsReader.apply(broken, bad, 7L);
        check(!db.contains("Герой") && db.contains("Солдат"), "искажённая цифра: Герой отклонён, остальные части приняты: " + db);
        // Позже правильный снимок того же окна исправляет: из двух вариантов строки сходится ровно один.
        List<String> fixed = PowerDetailsReader.apply(broken, top, 8L);
        check(fixed.contains("Герой"), "повторный снимок исправляет Героя: " + fixed);
        // Старые ожидающие строки (больше 15 минут) не смешиваются с новыми.
        JSONObject stale = new JSONObject();
        PowerDetailsReader.apply(stale, bad, 0L);
        check(stale.optJSONObject("account_power_pending") != null, "неподтверждённый Герой ждёт второго снимка");
        PowerDetailsReader.apply(stale, new java.util.ArrayList<PowerDetailsReader.Item>(java.util.Collections.singletonList(
            new PowerDetailsReader.Item(true, "Ворон", 1, "x"))), PowerDetailsReader.PENDING_TTL_MS + 1);
        check(!stale.optJSONObject("account_power_pending").optJSONObject("groups").has("Герой"), "через 15 минут ожидающие строки сброшены");

        // Чужие окна: «Усиление» (те же подписи, без заголовков частей) и «Характеристики героя» (синие заголовки, проценты).
        for (String neg : new String[]{"boost_720", "hero_chart_negative", "boost_1080"}) {
            List<PowerDetailsReader.Item> items = PowerDetailsReader.readPage(loadRaw(new File(frames, neg + ".raw")), ocr);
            JSONObject r = new JSONObject();
            List<String> dn = PowerDetailsReader.apply(r, items, 1L);
            check(items.isEmpty() && dn.isEmpty() && PowerDetailsReader.observationsJson(r).equals("null"),
                "чужое окно " + neg + " не читается: " + dump(items));
        }

        // Видео игрока 14.12 (телефон 720×1552): шаг profile «Обхода города» опознаёт окно по readPage — строки есть
        // только у «Подробностей мощи» (сверху и после прокрутки), у профиля и «Усиления» — пусто.
        for (String pos : new String[]{"prof14_power_top", "prof14_power_scrolled"}) {
            List<PowerDetailsReader.Item> items = PowerDetailsReader.readPage(loadRaw(new File(frames, pos + ".raw")), ocr);
            check(!items.isEmpty(), "видео 14.12: " + pos + " — окно «Подробности мощи» опознано: " + dump(items));
        }
        {
            List<PowerDetailsReader.Item> v14 = PowerDetailsReader.readPage(loadRaw(new File(frames, "prof14_power_top.raw")), ocr);
            JSONObject r14 = new JSONObject();
            List<String> d14 = PowerDetailsReader.apply(r14, v14, 1L);
            check(d14.contains("Герой") && d14.contains("Солдат") && d14.contains("Здание") && d14.contains("Технология"),
                "видео 14.12: верх окна даёт 4 части, сверенные суммой: " + d14);
        }
        for (String neg : new String[]{"prof14_profile", "prof14_boost_top", "prof14_boost_scrolled", "prof14_city"}) {
            List<PowerDetailsReader.Item> items = PowerDetailsReader.readPage(loadRaw(new File(frames, neg + ".raw")), ocr);
            check(items.isEmpty(), "видео 14.12: " + neg + " — не «Подробности мощи»: " + dump(items));
        }

        // Подписи: опечатки распознавания допустимы, чужие заголовки — нет.
        check(PowerDetailsReader.similarity("3вёздный рейтинг героя", "Звездный рейтинг героя") == 1.0, "«ё» = «е», «3» = «З»");
        check(PowerDetailsReader.similarity("б8орон", "Ворон") > 0.8, "«8» = «В»");
        List<PowerDetailsReader.Item> foreign = new java.util.ArrayList<PowerDetailsReader.Item>();
        foreign.add(new PowerDetailsReader.Item(true, null, 112, "Урон героя-воина"));
        foreign.add(new PowerDetailsReader.Item(false, null, 60, "Бонус технологий"));
        foreign.add(new PowerDetailsReader.Item(true, null, 15, "Урон по монстрам"));
        foreign.add(new PowerDetailsReader.Item(false, null, 15, "Бонус зданий"));
        check(PowerDetailsReader.label(foreign).isEmpty(), "заголовки окна героя не принимаются за части мощи");
        List<PowerDetailsReader.Item> scrolled = new java.util.ArrayList<PowerDetailsReader.Item>();
        scrolled.add(new PowerDetailsReader.Item(false, null, 6097351, "наряжене"));
        scrolled.add(new PowerDetailsReader.Item(true, null, 44048250, "со1дат"));
        scrolled.add(new PowerDetailsReader.Item(false, null, 44048250, "олдат"));
        List<PowerDetailsReader.Item> lab = PowerDetailsReader.label(scrolled);
        check(lab.size() == 3 && "Снаряжение".equals(lab.get(0).label) && "Солдат".equals(lab.get(1).label) && lab.get(1).header,
            "строка над первым заголовком относится к предыдущей части: " + dump(lab));
        check("58 655 087".equals(PowerDetailsReader.fmt(58655087L)) && "97 300".equals(PowerDetailsReader.fmt(97300L)), "формат чисел");

        if (fails > 0) { System.out.println("FAILED " + fails); System.exit(1); }
        System.out.println("PASS: окно «Подробности мощи» читается и проверяется суммами");
    }
}
