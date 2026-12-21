package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

/** EquipmentScreenReader on real 720 device hero cards (helper_data/scans): the hero is
 * recognized by icon via HeroIdCnn, all four slots come back occupied with stable unique
 * refs, and the verified Snapshot builds twice with identical items. A null frame stops. */
public class EquipmentScreenReaderTest {
    static int checks;

    static void ok(boolean b, String why) {
        checks++;
        if (!b) throw new AssertionError(why);
    }

    static Bitmap load(File f) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int w = in.readInt(), h = in.readInt();
            int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++)
                p[i] = 0xff000000 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            return new Bitmap(w, h, p);
        }
    }

    public static void main(String[] a) throws Exception {
        HeroIdCnn cnn = HeroIdCnn.fromBytes(Files.readAllBytes(Paths.get(a[1])));
        String[][] cards = {
                {"artur_720.raw", "Артур"},
                {"daskal_720.raw", "Даскал"},
        };
        for (String[] c : cards) {
            Bitmap bm = load(new File(a[0], c[0]));
            EquipmentScreenReader.CardRead r =
                    EquipmentScreenReader.readCard(cnn, bm, 0.90f, 0.05f, false);
            ok(c[1].equals(r.hero.heroName), c[0] + ": hero=" + r.hero.heroName);
            ok(EquipmentScreenAdapter.isHeroKnown(r.hero, 0.90f, 0.05f),
                    c[0] + ": hero known (conf=" + r.hero.confidence + ", margin=" + r.hero.margin + ")");
            List<EquipmentScreenAdapter.SlotObservation> slots = r.slots;
            ok(slots.size() == 4, c[0] + ": four slots");
            for (EquipmentScreenAdapter.SlotObservation s : slots)
                ok(s.state == EquipmentScreenAdapter.SlotState.OCCUPIED,
                        c[0] + ": " + s.slot + " state=" + s.state);
            EquipmentTransferPlan.Snapshot snap = EquipmentScreenReader.snapshot(r, "reader-test", 1);
            ok(snap.items.size() == 4, c[0] + ": snapshot has 4 items");
            if ("artur_720.raw".equals(c[0])) {
                System.out.println("DEMO hero=" + r.hero.heroName
                        + " conf=" + r.hero.confidence + " margin=" + r.hero.margin);
                for (EquipmentScreenAdapter.SlotObservation s : r.slots)
                    System.out.println("DEMO " + s.slot + " " + s.state + " " + s.itemRef);
            }
            // Re-read of the same frame must re-derive the same refs and items — the Gate
            // compares a fresh snapshot against its expected state after every move.
            EquipmentScreenReader.CardRead again =
                    EquipmentScreenReader.readCard(cnn, bm, 0.90f, 0.05f, false);
            for (int i = 0; i < 4; i++)
                ok(slots.get(i).itemRef.equals(again.slots.get(i).itemRef),
                        c[0] + ": ref stable slot " + slots.get(i).slot);
            EquipmentTransferPlan.Snapshot snap2 = EquipmentScreenReader.snapshot(again, "reader-test", 2);
            ok(snap.items.equals(snap2.items), c[0] + ": snapshot items stable across reads");
        }
        try {
            EquipmentScreenReader.readCard(cnn, null, 0.90f, 0.05f, false);
            throw new AssertionError("null frame must stop");
        } catch (EquipmentScreenAdapter.Stopped expected) {
            checks++;
        }
        System.out.println("EquipmentScreenReaderTest PASS (" + checks + ")");
    }
}
