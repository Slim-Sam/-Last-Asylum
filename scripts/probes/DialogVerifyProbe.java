package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.Method;
import java.util.*;

/** Diagnostic only: inputs and result of EquipmentTable.verifyOpenDialog on real
 * equipment-dialog frames, for every slot key (the frame alone does not name the slot). */
public class DialogVerifyProbe {
    static Bitmap load(File f) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int w = in.readInt(), h = in.readInt(); int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++) p[i] = 0xff000000 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            return new Bitmap(w, h, p);
        }
    }
    public static void main(String[] a) throws Exception {
        SceneUiCnn scene = SceneUiCnn.get(new Context(new File(a[0])));
        Method bmRead = EquipmentTable.class.getDeclaredMethod("readDialogOrangeBm", Bitmap.class, float[].class);
        bmRead.setAccessible(true);
        File[] files = new File(a[1]).listFiles((d, n) -> n.endsWith(".raw"));
        Arrays.sort(files);
        for (File f : files) {
            Bitmap bm = load(f);
            SceneUiCnn.SceneResult sr = scene.analyze(bm);
            float[] rej = new float[1];
            long dbm = (Long) bmRead.invoke(null, bm, rej);
            StringBuilder sb = new StringBuilder(f.getName()).append(" scene=").append(sr.scene)
                .append(String.format(Locale.ROOT, "(%.2f)", sr.sceneConfidence))
                .append(" dialogBm=").append(dbm).append(String.format(Locale.ROOT, "(%.1f)", rej[0]));
            for (String key : new String[]{"tl", "bl", "tr", "br"}) {
                EquipmentTable.EquipEntry e = EquipmentTable.verifyOpenDialog(bm, key);
                sb.append(" | ").append(key).append("=");
                if (e == null) sb.append("null");
                else sb.append(e.rarity).append(" Lv").append(e.level).append(" ").append(e.stars).append("*").append(e.stage)
                    .append(" bm").append(e.bm).append(" ").append(e.itemNameRu);
            }
            System.out.println(sb);
        }
    }
}
