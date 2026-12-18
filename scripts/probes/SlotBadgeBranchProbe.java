package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.Method;
import java.util.*;

/** Diagnostic only: which branch of HeroInspectorEngine.readSlotBadgeLevel decides each
 * equipment-slot badge level on real cards. The decision is recomputed step by step and
 * compared with the real private method (via reflection). */
public class SlotBadgeBranchProbe {
    static Bitmap load(File f) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int w = in.readInt(), h = in.readInt(); int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++) p[i] = 0xff000000 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            return new Bitmap(w, h, p);
        }
    }
    public static void main(String[] a) throws Exception {
        Context c = new Context(new File(a[0]));
        RuTextOcrCnn ocr = RuTextOcrCnn.get(c);
        HeroInspectorEngine e = new HeroInspectorEngine(SceneUiCnn.get(c), HeroIdCnn.get(c), ocr, null, null);
        Method real = HeroInspectorEngine.class.getDeclaredMethod("readSlotBadgeLevel", Bitmap.class, float[].class);
        real.setAccessible(true);
        File[] files = new File(a[1]).listFiles((d, n) -> n.endsWith(".raw"));
        Arrays.sort(files);
        for (File f : files) {
            Bitmap bm = load(f);
            float[][] boxes = EquipmentTable.refineFourSlotSquares(bm);
            for (int i = 0; i < 4; i++) {
                float[] box = boxes[i];
                EquipmentTable.IconRead ir = EquipmentTable.analyzeSlotIcon(bm, i, box, false);
                String branch, val;
                float[] cr = new float[1];
                String clean = EquipmentTable.readBadgeLevelClean(bm, box, false, cr);
                float sx0 = box[0], sy0 = box[1], sw = box[2] - box[0], sh = box[3] - box[1];
                RuTextOcrCnn.OcrLine line = ocr.readBox(bm, sx0 + 0.20f * sw, sy0 + 0.03f * sh, sx0 + 0.82f * sw, sy0 + 0.28f * sh);
                String norm = VerifiedEquipmentCache.normalizeBadgeLevel(line.rawText);
                float[] rej = new float[1];
                String d2 = DigitOcr.read(bm, sx0 + 0.48f * sw, sy0 + 0.04f * sh, sx0 + 0.80f * sw, sy0 + 0.27f * sh, 1, rej);
                String norm2 = VerifiedEquipmentCache.normalizeBadgeLevel(d2);
                if (!ir.badgeLevel.isEmpty() && ir.levelReject <= 22.5f) { branch = "icon"; val = VerifiedEquipmentCache.normalizeBadgeLevel(ir.badgeLevel); }
                else if (!clean.isEmpty() && cr[0] <= 22.5f) { branch = "clean"; val = VerifiedEquipmentCache.normalizeBadgeLevel(clean); }
                else if (!norm.isEmpty() && line.confidence >= 0.52f) { branch = "cnn52"; val = norm; }
                else if (!norm2.isEmpty() && rej[0] <= 35f) { branch = "digit35"; val = norm2; }
                else if (!norm.isEmpty()) { branch = "CNN_LOWCONF"; val = norm; }
                else { val = VerifiedEquipmentCache.normalizeBadgeLevel(line.digitsOnly()); branch = val.isEmpty() ? "none" : "CNN_DIGITS_ONLY"; }
                if (!branch.equals("icon")) {
                    String r = (String) real.invoke(e, bm, box);
                    if (!r.equals(val)) throw new AssertionError(f.getName() + " slot " + i + " probe " + val + " real " + r);
                }
                System.out.println(String.format(Locale.ROOT,
                    "%s slot=%d branch=%s lv=%s empty=%s box=%.4f,%.4f,%.4f,%.4f | icon=%s(%.1f) clean=%s(%.1f) cnn=%s(%.2f) digit=%s(%.1f)",
                    f.getName(), i, branch, val, ir.definitelyEmpty, box[0], box[1], box[2], box[3], ir.badgeLevel, ir.levelReject, clean, cr[0],
                    line.rawText, line.confidence, d2, rej[0]));
            }
        }
    }
}
