package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.util.*;

/** Diagnostic only. "branch" is the PRE-fix verifiedDigits rule (agree/cnn92/tmpl/UNVERIFIED);
 * "chosen" and ok are what the current RuTextOcrCnn.readCardStats returns. */
public class CardStatsBranchProbe {
    static Bitmap load(File f) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int w = in.readInt(), h = in.readInt(); int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++) p[i] = 0xff000000 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            return new Bitmap(w, h, p);
        }
    }
    public static void main(String[] a) throws Exception {
        RuTextOcrCnn ocr = RuTextOcrCnn.get(new Context(new File(a[0])));
        File[] files = new File(a[1]).listFiles((d, n) -> n.endsWith(".raw"));
        Arrays.sort(files);
        String[] keys = {"bm", "attack", "health", "defense", "leadership"};
        for (File f : files) {
            Bitmap bm = load(f);
            RuTextOcrCnn.CardStatsRead r = ocr.readCardStats(bm);
            Map<String, float[]> boxes = RuTextOcrCnn.locateCardStatBoxes(bm);
            StringBuilder sb = new StringBuilder(f.getName()).append(" ok=").append(r.crossCheckedOk)
                .append(" chosen=").append(String.join(",", r.bm, r.attack, r.health, r.defense, r.leadership));
            for (String k : keys) {
                float[] bx = boxes.get(k);
                RuTextOcrCnn.OcrLine line = r.lines.get(k);
                String cnn = line == null ? "" : line.digitsOnly();
                float conf = line == null ? 0f : line.confidence;
                String tmpl = ""; float[] rej = {Float.NaN};
                if (bx != null) tmpl = DigitOcr.read(bm, bx[0], bx[1], bx[2], bx[3], k.equals("bm") ? 0 : 1, rej);
                float max = k.equals("bm") ? DigitOcr.GOLD_REJECT : DigitOcr.WHITE_REJECT;
                String branch = bx == null ? "nobox" : (!cnn.isEmpty() && cnn.equals(tmpl)) ? "agree"
                    : (line != null && conf >= .92f && !cnn.isEmpty()) ? "cnn92" : (!tmpl.isEmpty() && rej[0] <= max) ? "tmpl" : "UNVERIFIED";
                sb.append(String.format(Locale.ROOT, " | %s cnn=%s(%.2f) tmpl=%s(%.1f) -> %s", k, cnn, conf, tmpl, rej[0], branch));
            }
            System.out.println(sb);
        }
    }
}
