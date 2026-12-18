package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** Real RuTextOcrCnn.readCardStats on 28 real report mini-JPEG cards (27 heroes + Kafa)
 * and their synthetic 720/1080 enlargements. Expected values were visually checked
 * on the source JPEGs for the contested fields. Not a device or native-capture test. */
public class CardStatsCrossCheckTest {
    static void ok(boolean b, String why) { if (!b) throw new AssertionError(why); }
    static Bitmap load(File f) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int w = in.readInt(), h = in.readInt(); int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++) p[i] = 0xff000000 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            return new Bitmap(w, h, p);
        }
    }
    public static void main(String[] a) throws Exception {
        // Policy: agreement, or the gold BM template alone at reject <= 25. Never CNN alone.
        ok(RuTextOcrCnn.verifiedDigits("3731302", "3731302", 40f, 0).equals("3731302"), "agreement accepted");
        ok(RuTextOcrCnn.verifiedDigits("13731302", "3731302", 19.3f, 0).equals("3731302"), "confident gold template beats CNN shield digit");
        ok(RuTextOcrCnn.verifiedDigits("2639726", "72639726", 40.6f, 0).isEmpty(), "uncertain gold template is not accepted alone");
        ok(RuTextOcrCnn.verifiedDigits("2639726", "", 0f, 0).isEmpty(), "CNN alone is never accepted, even confident");
        ok(RuTextOcrCnn.verifiedDigits("5145983", "5165983", 10f, 1).isEmpty(), "white stats require agreement");
        ok(RuTextOcrCnn.verifiedDigits("", "", 0f, 1).isEmpty() && RuTextOcrCnn.verifiedDigits(null, null, 0f, 0).isEmpty(), "nothing read");

        RuTextOcrCnn ocr = RuTextOcrCnn.get(new Context(new File(a[0])));
        JSONObject truth = new JSONObject(new String(Files.readAllBytes(new File(a[2]).toPath()), StandardCharsets.UTF_8));
        Map<Integer, Integer> accepted = new TreeMap<>();
        List<String> agreedWrong = new ArrayList<>();
        for (String stem : new TreeSet<>(truth.keySet())) {
            JSONArray t = truth.getJSONArray(stem);
            for (int width : new int[]{360, 720, 1080}) {
                List<String> names = new ArrayList<>();
                if (stem.equals("kafa")) for (int i = 1; i <= 3; i++) names.add("kafa_upgrade_" + i + "_" + width + ".raw");
                else names.add(stem + "_" + width + ".raw");
                for (String name : names) {
                    Bitmap bm = load(new File(a[1], name));
                    RuTextOcrCnn.CardStatsRead r = ocr.readCardStats(bm);
                    String[] got = {r.bm, r.attack, r.health, r.defense, r.leadership};
                    // Known open case: at 360 both readers can agree on a box that cut a
                    // leading digit (card_07 defense 3669 for 63669). Such frames are
                    // currently rejected by other fields; only accepted frames are trusted.
                    for (int k = 0; k < 5; k++)
                        if (!got[k].isEmpty() && !got[k].equals(t.getString(k))) {
                            ok(!r.crossCheckedOk, name + " cross-checked with wrong field " + k + ": " + got[k]);
                            agreedWrong.add(name + ":" + k + "=" + got[k]);
                        }
                    if (r.crossCheckedOk) {
                        for (int k = 0; k < 5; k++) ok(got[k].equals(t.getString(k)), name + " cross-checked but wrong field " + k);
                        accepted.merge(width, 1, Integer::sum);
                    }
                }
            }
        }
        // Coverage guard on the device geometry proxy: every enlarged 720 card is still read.
        ok(accepted.getOrDefault(720, 0) == 30, "all 30 cards at 720 must stay readable: " + accepted);
        ok(accepted.getOrDefault(1080, 0) >= 28, "1080 coverage: " + accepted);
        ok(agreedWrong.size() <= 3, "new agreed-but-wrong summary fields: " + agreedWrong);

        // Native 1080x2340 captures. The shield icon's gold rim touches the BM search
        // start: before the rim filter the template read 4220370 as 24220370 and the
        // CNN 1948524 as 71948524 (conf 0.97, previously accepted as-is).
        JSONObject nat = new JSONObject(new String(Files.readAllBytes(new File(a[4]).toPath()), StandardCharsets.UTF_8)).getJSONObject("frames");
        for (String stem : new TreeSet<>(nat.keySet())) {
            JSONArray t = nat.getJSONObject(stem).getJSONArray("stats");
            RuTextOcrCnn.CardStatsRead r = ocr.readCardStats(load(new File(a[3], stem + ".raw")));
            String[] got = {r.bm, r.attack, r.health, r.defense, r.leadership};
            ok(r.crossCheckedOk, stem + " native card must be cross-checked: " + Arrays.toString(got));
            for (int k = 0; k < 5; k++) ok(got[k].equals(t.getString(k)), stem + " native field " + k + ": " + got[k] + " != " + t.getString(k));
        }
        int nativeAccepted = 0;
        File[] all = new File(a[3]).listFiles(); Arrays.sort(all);
        for (File f : all) {
            RuTextOcrCnn.CardStatsRead r = ocr.readCardStats(load(f));
            // Largest BM in this set is 4,442,412; an 8-digit value is the icon read as a digit.
            ok(r.bm.length() <= 7, f.getName() + " BM with icon digit: " + r.bm);
            if (r.crossCheckedOk) nativeAccepted++;
        }
        ok(nativeAccepted >= 31, "native hero cards cross-checked: " + nativeAccepted);
        System.out.println("CardStatsCrossCheckTest OK, cross-checked frames per width " + accepted
            + "; agreed-wrong fields only in rejected frames: " + agreedWrong
            + "; native 1080x2340 cross-checked " + nativeAccepted + "/" + all.length);
    }
}
