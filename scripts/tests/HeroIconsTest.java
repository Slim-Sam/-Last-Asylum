package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import java.io.*;
import java.nio.file.*;

/** Портреты героев в «Боевых отрядах»: надпись редкости на настоящих карточках (облик после возвышения)
 * и строгий белый список файлов, которые страница может получить через мост heroIcon(). */
public class HeroIconsTest {
    static File dir;
    static void ok(boolean b, String why) { if (!b) throw new AssertionError(why); System.out.println("OK  " + why); }
    static Bitmap load(String n) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(new File(dir, n + ".raw"))))) {
            int w = in.readInt(), h = in.readInt(); int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++) p[i] = 0xff000000 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            return new Bitmap(w, h, p);
        }
    }
    static String eq(String a) { return a == null ? "null" : a; }

    public static void main(String[] a) throws Exception {
        File assets = new File(a[0]); dir = new File(a[1]);
        // 1. Надпись редкости на карточке героя (вкладка «Статы»), 720x1560 и 720x1280.
        for (int i = 3; i <= 29; i++) {
            String want = i <= 14 ? "UR" : (i <= 25 ? "SSR" : "SR");
            String got = HeroScreen.cardRarityBadge(load(String.format("card_%02d", i)));
            ok(want.equals(got), String.format("card_%02d: %s (прочитано %s)", i, want, eq(got)));
        }
        String[][] more = {
            {"grenwald_878127de_034", "SSR"}, {"kafa_4d1447da_053", "SR"}, {"kafa209_16299962_031", "SR"},
            {"daskal_card_clean", "UR"}, {"zoya_card_no_weapon", "UR"}, {"marlena_frost_1560_card", "UR"},
            {"sh_stats_s3_030", "UR"},
        };
        for (String[] m : more) {
            String got = HeroScreen.cardRarityBadge(load(m[0]));
            ok(m[1].equals(got), m[0] + ": " + m[1] + " (прочитано " + eq(got) + ")");
        }
        // Вкладка звёзд: надписи нет — ничего не выдумываем.
        ok(HeroScreen.cardRarityBadge(load("sh_stars_s3_031")) == null, "вкладка звёзд: надписи нет -> null");

        // 2. Надпись ниже табличной редкости — ошибка чтения; выше — возвышение (Эш SSR -> UR).
        ok("UR".equals(HeroInspectorEngine.acceptCardRarity("UR", "SSR")), "Эш: таблица SSR, на карточке UR -> UR (облик _sj)");
        ok(HeroInspectorEngine.acceptCardRarity("SR", "SSR") == null, "надпись SR у SSR-героя отброшена");
        ok("SSR".equals(HeroInspectorEngine.acceptCardRarity("SSR", "SSR")), "SSR = SSR принято");
        ok(HeroInspectorEngine.acceptCardRarity(null, "UR") == null, "нет надписи -> null");

        // 3. Белый список моста: только hero_icons/NN[_jx|_sj].webp, никаких путей и чужих файлов.
        String[] bad = {null, "", "1", "00", "32", "99", "../helper.html", "01/../x", "01.webp", "01_jx", "04_jx",
            "09_sj", "10_xx", "hero_id_cnn", "1a", "-1", "01_jx_", "09_jx\u0000", "٠١"};
        for (String k : bad) ok(HeroIcons.assetPath(k) == null, "отказ для ключа " + (k == null ? "null" : "'" + k.replace("\u0000", "\\0") + "'"));
        int files = 0;
        for (int n = 1; n <= 31; n++) {
            String no = String.format("%02d", n);
            for (String key : new String[]{no, no + "_jx", no + "_sj"}) {
                String path = HeroIcons.assetPath(key);
                File file = new File(assets, "hero_icons/" + key + ".webp");
                if (path == null) { ok(!file.exists(), "файл вне белого списка отсутствует: " + key); continue; }
                ok(path.equals("hero_icons/" + key + ".webp"), "путь " + key);
                ok(file.exists(), "файл есть: " + path);
                ok(HeroIcons.isSafeWebp(Files.readAllBytes(file.toPath())), "WebP и <= 16 КБ: " + path);
                files++;
            }
        }
        ok(files == 39, "всего портретов 39 (31 + 6 _jx + 2 _sj), найдено " + files);
        String[] listed = new File(assets, "hero_icons").list();
        ok(listed != null && listed.length == 39, "в assets/hero_icons ровно 39 файлов");
        System.out.println("HeroIconsTest: OK");
    }
}
