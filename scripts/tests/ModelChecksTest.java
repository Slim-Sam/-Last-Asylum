package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

/**
 * Обновление сетей из GitHub (14.12): экзамен ModelChecks на эталонных кадрах APK и подмена весов в CnnOps.
 * args: assetsDir rawFramesDir variantsDir tmpDir
 */
public class ModelChecksTest {
    static int n;
    static void ok(boolean b, String why) { if (!b) throw new AssertionError(why); n++; System.out.println("OK  " + why); }
    static Bitmap load(File f) throws Exception {
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
            int w = in.readInt(), h = in.readInt(); int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++) p[i] = 0xff000000 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            return new Bitmap(w, h, p);
        }
    }
    static byte[] read(File f) throws IOException { return Files.readAllBytes(f.toPath()); }

    public static void main(String[] a) throws Exception {
        File assets = new File(a[0]), raw = new File(a[1]), variants = new File(a[2]), tmp = new File(a[3]);
        Map<String, Bitmap> frames = new HashMap<>();
        for (String[] c : ModelChecks.CASES) {
            ok(new File(assets, ModelChecks.ASSET_DIR + "/" + c[0]).isFile(), "эталонный кадр в APK: " + c[0]);
            frames.put(c[0], load(new File(raw, c[0] + ".raw")));
        }
        for (String m : ModelChecks.MODELS) {
            byte[] builtin = read(new File(assets, m));
            String r = ModelChecks.check(m, builtin, frames);
            ok(r == null, "встроенная " + m + " сдаёт экзамен" + (r == null ? "" : ": " + r));
            for (String kind : new String[]{"zero", "flip", "trunc"}) {
                File v = new File(variants, m + "." + kind);
                String why = ModelChecks.check(m, read(v), frames);
                System.out.println("    " + m + "." + kind + " → " + why);
                ok(why != null, m + ": испорченные веса (" + kind + ") отклонены");
            }
        }
        ok(ModelChecks.check(ModelChecks.SCENE, read(new File(assets, ModelChecks.HERO)), frames) != null, "веса другой сети под чужим именем — отказ");
        ok(ModelChecks.check("evil.bin", read(new File(assets, ModelChecks.SCENE)), frames) != null, "неизвестное имя сети — отказ");
        Map<String, Bitmap> missing = new HashMap<>(frames); missing.remove("skill_kler.jpg");
        ok(ModelChecks.check(ModelChecks.HERO, read(new File(assets, ModelChecks.HERO)), missing) != null, "нет эталонного кадра — отказ, а не «сдано»");

        // --- подмена весов в CnnOps ---
        ok(CnnOps.overrideModel(ModelChecks.SCENE) == null, "без каталога (тесты, старт) — только встроенные");
        File dir = new File(tmp, "models"); dir.mkdirs();
        CnnOps.setModelOverrideDir(dir);
        byte[] scene = read(new File(assets, ModelChecks.SCENE));
        Files.write(new File(dir, ModelChecks.SCENE).toPath(), scene);
        ok(CnnOps.overrideModel(ModelChecks.SCENE) == null, "файл без записанной контрольной суммы не используется");
        Files.write(new File(dir, ModelChecks.SCENE + ".sha256").toPath(), "00".repeat(32).getBytes("US-ASCII"));
        ok(CnnOps.overrideModel(ModelChecks.SCENE) == null, "контрольная сумма не совпала (порча) — не используется");
        Files.write(new File(dir, ModelChecks.SCENE + ".sha256").toPath(), CnnOps.sha256Hex(scene).getBytes("US-ASCII"));
        ok(Arrays.equals(CnnOps.overrideModel(ModelChecks.SCENE), scene), "установленная копия с верной суммой используется");
        android.content.Context ctx = new android.content.Context(assets);
        SceneUiCnn.dropCache();
        ok("CITY".equals(SceneUiCnn.get(ctx).analyze(frames.get("city_169.jpg")).scene), "SceneUiCnn.get берёт установленную копию и работает");
        byte[] hero = read(new File(assets, ModelChecks.HERO));
        Files.write(new File(dir, ModelChecks.SCENE).toPath(), hero);
        Files.write(new File(dir, ModelChecks.SCENE + ".sha256").toPath(), CnnOps.sha256Hex(hero).getBytes("US-ASCII"));
        SceneUiCnn.dropCache();
        SceneUiCnn fallback = SceneUiCnn.get(ctx);
        ok("CITY".equals(fallback.analyze(frames.get("city_169.jpg")).scene), "неразборчивая копия → встроенная сеть, обход не падает");
        ok(!new File(dir, ModelChecks.SCENE).exists() && !new File(dir, ModelChecks.SCENE + ".sha256").exists(), "неразборчивая копия удалена");
        ok(CnnOps.overrideModel("../" + ModelChecks.SCENE) == null, "имя с путём не принимается");
        CnnOps.setModelOverrideDir(null); SceneUiCnn.dropCache();
        System.out.println("ModelChecksTest PASS (" + n + ")");
    }
}
