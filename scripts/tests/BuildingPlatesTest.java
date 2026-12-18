package ru.doublejoy.asylumhelper;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** Подписи зданий (14.12): Java-детектор против эталона numpy/scipy на настоящих снимках обхода города. */
public class BuildingPlatesTest {
    static int n;
    static void ok(boolean x, String why) { if (!x) throw new AssertionError(why); n++; System.out.println("OK  " + why); }
    static int[] load(File f, int[] wh) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int w = in.readInt(), h = in.readInt(); wh[0] = w; wh[1] = h; int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++) p[i] = 0xff000000 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            return p;
        }
    }
    public static void main(String[] a) throws Exception {
        JSONObject man = new JSONObject(new String(Files.readAllBytes(new File(a[0]).toPath()), "UTF-8"));
        JSONArray rows = man.getJSONArray("samples");
        int all = 0, skips = 0;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject r = rows.getJSONObject(i);
            String name = new File(r.getString("image")).getName().replace(".jpg", "");
            int[] wh = new int[2];
            int[] px = load(new File(a[1], name + ".raw"), wh);
            long t0 = System.nanoTime();
            List<BuildingPlates.Target> got = BuildingPlates.plan(px, wh[0], wh[1]);
            long ms = (System.nanoTime() - t0) / 1000000;
            JSONArray exp = r.getJSONArray("targets");
            ok(got.size() == exp.length(), name + ": подписей " + got.size() + " = эталон " + exp.length() + " (" + ms + " мс)");
            for (int k = 0; k < exp.length(); k++) {
                JSONObject e = exp.getJSONObject(k); JSONArray b = e.getJSONArray("box"), t = e.getJSONArray("tap");
                BuildingPlates.Target g = null;
                for (BuildingPlates.Target c : got) if (c.x0 == b.getInt(0) && c.y0 == b.getInt(1) && c.x1 == b.getInt(2) && c.y1 == b.getInt(3)) g = c;
                ok(g != null, name + ": подпись " + b + " найдена");
                ok(g.tapX == t.getInt(0) && g.tapY == t.getInt(1), name + ": касание " + t);
                ok(g.skip == e.getBoolean("skip"), name + ": значок над зданием " + (g.skip ? "есть — пропуск" : "нет"));
                ok(!BuildingPlates.hud(g.tapX, g.tapY, 1280) && g.fx > .15f && g.fx < .84f && g.fy > .13f && g.fy < .83f, name + ": касание вне интерфейса");
                all++; if (g.skip) skips++;
            }
        }
        ok(all >= 25 && skips >= 6, "всего подписей " + all + ", пропусков со значком " + skips);
        // Лагерь исследователя (оранжевый значок боя над крышей) — не нажимать; Мастерская ворона — нажимать.
        int[] wh = new int[2];
        List<BuildingPlates.Target> c3 = BuildingPlates.plan(load(new File(a[1], "c664db28_city_r02_c03.raw"), wh), wh[0], wh[1]);
        boolean camp = false; for (BuildingPlates.Target t : c3) if (t.y0 > 620 && t.y0 < 690 && t.x0 > 360 && t.x0 < 400) camp = t.skip;
        ok(camp, "Лагерь исследователя: значок над крышей → пропуск");
        List<BuildingPlates.Target> c5 = BuildingPlates.plan(load(new File(a[1], "c664db28_city_r02_c05.raw"), wh), wh[0], wh[1]);
        boolean raven = false; for (BuildingPlates.Target t : c5) if (t.y0 > 530 && t.y0 < 570 && t.x0 < 120) raven = !t.skip;
        ok(raven, "Мастерская ворона: значка нет → касание разрешено");
        // Масштаб: тот же кадр 1080x1920 даёт те же точки в долях экрана.
        int[] small = load(new File(a[1], "c664db28_city_r02_c04.raw"), wh);
        int[] big = new int[1080 * 1920];
        for (int y = 0; y < 1920; y++) for (int x = 0; x < 1080; x++) big[y * 1080 + x] = small[(y * 2 / 3) * 720 + x * 2 / 3];
        List<BuildingPlates.Target> s = BuildingPlates.plan(small, 720, 1280), bg = BuildingPlates.plan(big, 1080, 1920);
        ok(s.size() == bg.size(), "1080x1920: столько же подписей (" + bg.size() + ")");
        for (int k = 0; k < s.size(); k++) ok(Math.abs(s.get(k).fx - bg.get(k).fx) < .01f && Math.abs(s.get(k).fy - bg.get(k).fy) < .01f, "1080x1920: касание " + k + " в тех же долях");
        // Пустой / однотонный кадр.
        int[] gray = new int[720 * 1280]; Arrays.fill(gray, 0xff808080);
        ok(BuildingPlates.plan(gray, 720, 1280).isEmpty(), "однотонный кадр — подписей нет");
        System.out.println("BuildingPlatesTest PASS (" + n + ")");
    }
}
