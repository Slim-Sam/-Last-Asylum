package ru.doublejoy.asylumhelper;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** «Какое здание» (15.12): BuildingId.java против эталона numpy на кадрах обхода, которого сеть не видела. */
public class BuildingIdTest {
    static int n;
    static void ok(boolean x, String why) { if (!x) throw new AssertionError(why); n++; System.out.println("OK  " + why); }
    static int[] load(File f, int[] wh) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int w = in.readInt(), h = in.readInt(); wh[0] = w; wh[1] = h; int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++) p[i] = 0xff000000 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            return p;
        }
    }
    static float maxDiff(float[] a, JSONArray b) throws Exception {
        float m = 0; for (int i = 0; i < a.length; i++) m = Math.max(m, Math.abs(a[i] - (float) b.getDouble(i))); return m;
    }
    static int argmax(float[] a) { int t = 0; for (int i = 1; i < a.length; i++) if (a[i] > a[t]) t = i; return t; }

    public static void main(String[] a) throws Exception {
        JSONObject man = new JSONObject(new String(Files.readAllBytes(new File(a[0]).toPath()), "UTF-8"));
        byte[] raw = Files.readAllBytes(new File(a[2]).toPath());
        BuildingId m = BuildingId.fromBytes(raw);
        ok(BuildingId.NT == BuildingId.NAMES_RU.length && BuildingId.NT == BuildingId.BUILDING_IDS.length, "типов " + BuildingId.NT + ", названия и номера на месте");
        ok(BuildingId.MAP_T.length == BuildingId.MAP_X.length && BuildingId.MAP_T.length == BuildingId.MAP_Y.length && BuildingId.MAP_T.length >= 70, "на карте " + BuildingId.MAP_T.length + " зданий");
        boolean bad = false;
        try { BuildingId.fromBytes(Arrays.copyOf(raw, raw.length - 100)); } catch (RuntimeException e) { bad = true; }
        ok(bad, "обрезанные веса — отказ");
        JSONArray frames = man.getJSONArray("frames");
        int total = 0, fusedOk = 0, imgOk = 0, plateSeen = 0, plateOk = 0, coordOk = 0;
        for (int f = 0; f < frames.length(); f++) {
            JSONObject fr = frames.getJSONObject(f);
            int[] wh = new int[2]; int[] px = load(new File(a[1], fr.getString("raw")), wh);
            float camX = (float) fr.getJSONArray("cam").getDouble(0), camY = (float) fr.getJSONArray("cam").getDouble(1);
            JSONArray pts = fr.getJSONArray("points");
            List<float[]> scr = new ArrayList<>(), probs = new ArrayList<>();
            for (int i = 0; i < pts.length(); i++) {
                JSONObject p = pts.getJSONObject(i);
                float x = (float) p.getDouble("x"), y = (float) p.getDouble("y");
                long t0 = System.nanoTime();
                float[] pi = m.imageProbs(px, wh[0], wh[1], x, y);
                float d1 = maxDiff(pi, p.getJSONArray("img"));
                ok(d1 < 2e-3f, fr.getString("raw") + " (" + (int) x + "," + (int) y + "): картинка = эталон numpy (разница " + d1 + ", " + (System.nanoTime() - t0) / 1000000 + " мс)");
                float[] pp = null;
                if (!p.isNull("plate_box")) {
                    JSONArray b = p.getJSONArray("plate_box");
                    pp = m.plateProbs(px, wh[0], wh[1], b.getInt(0), b.getInt(1), b.getInt(2), b.getInt(3));
                    float d2 = maxDiff(pp, p.getJSONArray("plate"));
                    ok(d2 < 2e-3f, "  надпись = эталон numpy (разница " + d2 + ")");
                }
                BuildingId.Match mt = BuildingId.identify(pi, pp, x + camX, y + camY, BuildingId.SIGMA);
                ok(mt.instance == p.getInt("fused"), "  сочетание = эталон: " + (mt.instance < 0 ? "нет здания" : mt.nameRu() + " №" + mt.instance));
                int truth = p.getInt("truth"), tType = truth < 0 ? 0 : BuildingId.MAP_T[truth];
                total++; if (mt.instance == truth) fusedOk++; if (argmax(pi) == tType) imgOk++;
                if (pp != null) { plateSeen++; if (argmax(pp) == tType) plateOk++; }
                if (BuildingId.nearest(x + camX, y + camY) == truth) coordOk++;
                scr.add(new float[]{x, y}); probs.add(BuildingId.combine(pi, pp));
            }
            // Самопривязка: камера сбита на 70 px — опорные здания возвращают её к настоящему положению.
            float tx = (float) fr.getJSONArray("true_cam").getDouble(0), ty = (float) fr.getJSONArray("true_cam").getDouble(1);
            float[] c = BuildingId.cameraCorrection(scr, probs, camX + 60, camY - 36);
            if (c != null) {
                float ex = camX + 60 + c[0] - tx, ey = camY - 36 + c[1] - ty;
                ok(Math.hypot(ex, ey) < 25, fr.getString("raw") + ": самопривязка из сдвига 70 px → ошибка " + (int) Math.hypot(ex, ey) + " px");
            } else System.out.println("--  " + fr.getString("raw") + ": опорных (единственных на карте) зданий в кадре нет");
        }
        System.out.println("итог: картинка " + imgOk + "/" + total + ", надпись " + plateOk + "/" + plateSeen + ", координаты " + coordOk + "/" + total + ", все три " + fusedOk + "/" + total);
        ok(fusedOk >= total - 1 && imgOk >= total * 0.8 && total >= 15, "все три способа вместе узнают здания на незнакомом обходе");
        System.out.println("Всего проверок: " + n);
    }
}
