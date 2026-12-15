package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import android.content.Context;
import java.io.*;

/** Report 1.0.70 (15.12, BlueStacks): the clean «Стеллар» card was read as covered by a system/helper panel
 * (overlay_system_or_helper 0.60-0.79), six waits, STOP «перекрытие не исчезло» in both hero walks.
 * Production SceneUiCnn.analyze (automatic 96/144/192 passes) on the recorded frames; run 2 was held out of the fit. */
public class Live70StellarTest {
    static File dir;
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);System.out.println("OK  "+why);}
    static Bitmap load(String n)throws Exception{try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(new File(dir,n+".raw"))))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    public static void main(String[] a)throws Exception{
        SceneUiCnn scene=SceneUiCnn.get(new Context(new File(a[0])));dir=new File(a[1]);
        for(String n:a[2].split(",")){
            SceneUiCnn.SceneResult r=scene.analyze(load(n));
            float sys=r.flag("overlay_system_or_helper");
            ok("HERO_CARD_STATS".equals(r.scene)&&r.sceneConfidence>=.90f,n+": HERO_CARD_STATS ("+r.scene+" "+r.sceneConfidence+")");
            ok(sys<.55f&&!r.helperOverlayDetected,n+": no system/helper panel ("+sys+")");
        }
        // The overlay detector itself is intact: the same card under a helper pill / Android volume bar is still covered.
        for(String n:a[3].split(",")){
            SceneUiCnn.SceneResult r=scene.analyze(load(n));
            float sys=r.flag("overlay_system_or_helper");
            ok(sys>=.55f||r.helperOverlayDetected,n+": synthetic panel still vetoes ("+sys+", helperPixels="+r.helperOverlayDetected+")");
        }
    }
}
