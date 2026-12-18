package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** EquipmentTable.verifyOpenDialog closes the item dialog without reading its tabs and the
 * entry is cached as dialog_table_verified, so a wrong entry is worse than null (null only
 * costs reading the tabs). Real device dialogs + exhaustive single-digit BM misreads. */
public class EquipmentDialogVerifyTest {
    static final String[] KEYS = {"tl", "bl", "tr", "br"};
    static void ok(boolean b, String why) { if (!b) throw new AssertionError(why); }
    static Bitmap load(File f) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int w = in.readInt(), h = in.readInt(); int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++) p[i] = 0xff000000 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            return new Bitmap(w, h, p);
        }
    }
    static String fmt(EquipmentTable.EquipEntry e) {
        return e == null ? "null" : e.slotKey + " " + e.rarity + " Lv" + e.level + " " + e.stars + "*" + e.stage + " bm" + e.bm;
    }
    static boolean same(EquipmentTable.EquipEntry e, JSONObject t) {
        if (e == null || t == null) return e == null && t == null;
        return e.rarity.equals(t.getString("rarity")) && e.level == t.getInt("level") && e.stars == t.getInt("stars")
            && e.stage == t.getInt("stage") && e.bm == t.getLong("bm");
    }

    public static void main(String[] a) throws Exception {
        JSONObject frames = new JSONObject(new String(Files.readAllBytes(new File(a[0]).toPath()), StandardCharsets.UTF_8)).getJSONObject("frames");
        File raw = new File(a[1]);

        // 1. Real dialogs: the opened slot gives exactly the eye-checked item (also when the BM
        // OCR misread one digit); any other slot key must not be "verified" by icon alone.
        int verified = 0;
        List<String> bad = new ArrayList<>();
        for (String stem : new TreeSet<>(frames.keySet())) {
            JSONObject f = frames.getJSONObject(stem);
            Bitmap bm = load(new File(raw, stem + ".raw"));
            String slot = f.getString("slot");
            JSONObject want = f.isNull("expected") ? null : f.getJSONObject("expected");
            for (String k : KEYS) {
                EquipmentTable.EquipEntry got = EquipmentTable.verifyOpenDialog(bm, k);
                if (k.equals(slot)) {
                    if (!same(got, want)) bad.add(stem + " " + k + ": " + fmt(got) + " != " + want);
                    else if (got != null) verified++;
                } else if (got != null) {
                    bad.add(stem + " opened " + slot + " but key " + k + " verified as " + fmt(got));
                }
            }
        }
        ok(bad.isEmpty(), "real dialogs (" + bad.size() + "): " + bad.subList(0, Math.min(10, bad.size())));
        ok(verified >= 44, "real dialogs verified " + verified + " < 44");

        // 2. Every equipped table row, every single-digit misread the gold reader can make:
        // never a different row (stars/stage/level would be cached as verified).
        Method decide = EquipmentTable.class.getDeclaredMethod("decideDialogEntry", String.class, String.class, int.class,
            long.class, float.class, EquipmentTable.EquipEntry.class);
        decide.setAccessible(true);
        Method variants = EquipmentTable.class.getDeclaredMethod("confusableVariants", long.class);
        variants.setAccessible(true);
        int tried = 0;
        List<String> wrong = new ArrayList<>();
        String[] rars = {"R", "SR", "SSR", "UR", "MR"};
        for (String k : KEYS) for (String r : rars) for (int lv = 0; lv <= 100; lv++) for (int st = 0; st <= 5; st++) for (int sg = 0; sg <= 4; sg++) {
            EquipmentTable.EquipEntry e = EquipmentTable.lookup(k, r, lv, st, sg);
            if (e == null || !e.equipped || e.level != lv || e.stars != st || e.stage != sg) continue;
            if (r.equals("MR") != e.rarity.equals("MR") || (!r.equals("MR") && !e.rarity.equals(r))) continue;
            @SuppressWarnings("unchecked") List<Long> vs = (List<Long>) variants.invoke(null, e.bm);
            for (long v : vs) {
                for (int iconLv : new int[]{lv, -1}) {
                    for (EquipmentTable.EquipEntry icon : new EquipmentTable.EquipEntry[]{null, e}) {
                        tried++;
                        EquipmentTable.EquipEntry got = (EquipmentTable.EquipEntry) decide.invoke(null, k, e.rarity, iconLv, v, 20f, icon);
                        if (got != null && got.bm != e.bm) wrong.add(fmt(e) + " read " + v + " iconLv " + iconLv + (icon == null ? "" : " +icon") + " -> " + fmt(got));
                    }
                }
            }
            // An exact read must still verify on its own.
            EquipmentTable.EquipEntry exact = (EquipmentTable.EquipEntry) decide.invoke(null, k, e.rarity, lv, e.bm, 20f, null);
            ok(exact == null || exact.bm == e.bm, "exact read " + fmt(e) + " -> " + fmt(exact));
        }
        ok(tried > 50000, "too few misreads tried: " + tried);
        ok(wrong.isEmpty(), "single-digit BM misreads verified a different row (" + wrong.size() + "): " + wrong.subList(0, Math.min(10, wrong.size())));

        // 3. The concrete case: UR bracers Lv20 1★/4 (BM 116535) read as 110535 hit 1★/1 uniquely.
        EquipmentTable.EquipEntry s14 = EquipmentTable.lookup("bl", "UR", 20, 1, 4);
        EquipmentTable.EquipEntry s11 = EquipmentTable.lookup("bl", "UR", 20, 1, 1);
        ok(s14 != null && s11 != null && s14.bm == 116535L && s11.bm == 110535L, "table rows " + fmt(s14) + " / " + fmt(s11));
        ok(decide.invoke(null, "bl", "UR", 20, 110535L, 20f, null) == null, "110535 must be ambiguous with 116535");
        ok(decide.invoke(null, "bl", "UR", 20, 116535L, 20f, null) == null, "116535 must be ambiguous with 110535");
        // Icon candidate is kept when the BM read is one known confusion away (163798 read as 103798)...
        EquipmentTable.EquipEntry boots = EquipmentTable.lookup("br", "UR", 44, 0, 0);
        ok(boots != null && boots.bm == 163798L, "boots row " + fmt(boots));
        ok(decide.invoke(null, "br", "UR", 44, 103798L, 20.8f, boots) == boots, "icon + 6/0 misread");
        // ...but not when a readable BM belongs to another item (stale or neighbouring dialog).
        ok(decide.invoke(null, "br", "UR", 44, 172090L, 20f, boots) == null, "icon contradicted by readable BM");
        // An unreadable BM (reject over the limit) leaves the icon candidate alone.
        ok(decide.invoke(null, "br", "UR", 44, 385685L, 26.1f, boots) == boots, "unreadable BM");
        System.out.println("EquipmentDialogVerifyTest OK: real dialogs " + frames.length() + " (verified " + verified
            + ", other slot keys all null); single-digit misreads " + tried + ", none verified a different row");
    }
}
