package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** Real HeroInspectorEngine.readSlotBadgeLevel on real hero cards. A card badge level is
 * a cache key (maySkipSlot/maySkipHero) and must equal the dialog level later, so an
 * unverified level is worse than none: an empty level only costs opening the item dialog. */
public class SlotBadgeLevelTest {
    static void ok(boolean b, String why) { if (!b) throw new AssertionError(why); }
    static Bitmap load(File f) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int w = in.readInt(), h = in.readInt(); int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++) p[i] = 0xff000000 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            return new Bitmap(w, h, p);
        }
    }
    public static void main(String[] a) throws Exception {
        Context c = new Context(new File(a[0]));
        HeroInspectorEngine e = new HeroInspectorEngine(SceneUiCnn.get(c), HeroIdCnn.get(c), RuTextOcrCnn.get(c), null, null);
        Method read = HeroInspectorEngine.class.getDeclaredMethod("readSlotBadgeLevel", Bitmap.class, float[].class);
        read.setAccessible(true);
        JSONObject truth = new JSONObject(new String(Files.readAllBytes(new File(a[2]).toPath()), StandardCharsets.UTF_8));
        File frames = new File(a[1]);

        // 1. Mini-JPEG cards (360) and their 720/1080 enlargements: never a wrong level.
        List<String> wrong = new ArrayList<>();
        Map<Integer, Integer> read0 = new TreeMap<>();
        JSONObject cards = truth.getJSONObject("cards");
        for (String stem : new TreeSet<>(cards.keySet())) {
            JSONArray t = cards.getJSONArray(stem);
            for (int width : new int[]{360, 720, 1080}) {
                Bitmap bm = load(new File(frames, stem + "_" + width + ".raw"));
                float[][] boxes = EquipmentTable.refineFourSlotSquares(bm);
                for (int i = 0; i < 4; i++) {
                    String got = (String) read.invoke(e, bm, boxes[i]);
                    if (got.isEmpty() || t.isNull(i)) continue;
                    read0.merge(width, 1, Integer::sum);
                    if (!got.equals(t.getString(i))) wrong.add(stem + "_" + width + ":" + i + "=" + got + "/" + t.getString(i));
                }
            }
        }
        ok(wrong.isEmpty(), "unverified slot badge levels on real cards (" + wrong.size() + "): " + wrong.subList(0, Math.min(12, wrong.size())));

        // 2. Native 1080x2340 captures downscaled to the device capture width (CAP_MAX_W=720):
        // every equipped badge must still be read, and exactly.
        JSONObject nat = truth.getJSONObject("native");
        int nativeRead = 0;
        for (String stem : new TreeSet<>(nat.keySet())) {
            JSONArray t = nat.getJSONObject(stem).getJSONArray("levels");
            Bitmap bm = load(new File(a[3], stem + "_720.raw"));
            float[][] boxes = EquipmentTable.refineFourSlotSquares(bm);
            for (int i = 0; i < 4; i++) {
                String got = (String) read.invoke(e, bm, boxes[i]);
                ok(got.equals(t.getString(i)), stem + " native slot " + i + ": " + got + " != " + t.getString(i));
                nativeRead++;
            }
        }

        // 2b. 720x1552 lesson video card (Marlena): template 60 at reject 24.4/22.5 is confirmed
        // by DigitOcr; the former CNN fallback returned 49 and 9.
        JSONObject vid = truth.getJSONObject("video");
        for (String stem : new TreeSet<>(vid.keySet())) {
            JSONArray t = vid.getJSONObject(stem).getJSONArray("levels");
            Bitmap bm = load(new File(a[3], stem + ".raw"));
            float[][] boxes = EquipmentTable.refineFourSlotSquares(bm);
            for (int i = 0; i < 4; i++) {
                String got = (String) read.invoke(e, bm, boxes[i]);
                ok(got.equals(t.getString(i)), stem + " video slot " + i + ": " + got + " != " + t.getString(i));
                nativeRead++;
            }
        }

        // 3. Cache consequence: Marlena's armor shows Lv.44; the cache still holds the same
        // item verified at Lv.4. Any read that matches the stale level would skip the slot.
        Bitmap card = load(new File(frames, "card_03_720.raw"));
        float[] box = EquipmentTable.refineFourSlotSquares(card)[2];
        float[] sig = VerifiedEquipmentCache.computeSlotIconSignature(card, box[0], box[1], box[2], box[3]);
        File dir = Files.createTempDirectory("badge-cache").toFile();
        VerifiedEquipmentCache cache = new VerifiedEquipmentCache(dir);
        for (int stale : new int[]{4, 40}) {
            EquipmentTable.EquipEntry item = EquipmentTable.lookup("tr", "UR", stale, 0, 0);
            ok(item != null, "table item Lv." + stale);
            cache.putVerifiedSlot("marlena", "tr", sig, Integer.toString(stale), "obs",
                item.toSlotJson(Integer.toString(stale), "dialog_table_verified"), true, true, true);
            String lv = (String) read.invoke(e, card, box);
            ok(!cache.maySkipSlot("marlena", "tr", sig, lv), "Lv.44 armor skipped as cached Lv." + stale + " (read " + lv + ")");
        }
        System.out.println("SlotBadgeLevelTest OK: card levels read per width " + read0 + ", none wrong; native720+video " + nativeRead + " exact");
    }
}
