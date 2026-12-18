package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import android.content.Context;
import java.io.*;
import java.lang.reflect.*;

/** Finding 36 on recorded 13.12 report JPEGs (20:9 phone, 1.0.62): the «>» over Джокер's playing card. */
public class Live63ArrowTest {
    static File dir;
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);System.out.println("OK  "+why);}
    static Bitmap load(String n)throws Exception{try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(new File(dir,n+".raw"))))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static boolean near(float[] p){return p!=null&&Math.abs(p[0]-.926f)<.01f&&Math.abs(p[1]-.478f)<.01f;}
    public static void main(String[] a)throws Exception{
        Context c=new Context(new File(a[0]));SceneUiCnn scene=SceneUiCnn.get(c);HeroIdCnn hero=HeroIdCnn.get(c);RuTextOcrCnn ocr=RuTextOcrCnn.get(c);dir=new File(a[1]);
        // 1. The arrow over the card (both 1.0.62 stops) and next to a silver armour detail (Марлена, skill tab).
        for(String n:new String[]{"joker_stats_b5939146_020","joker_stats_06b365cc_056","marlena_skill_71498a49_001"}){
            float[] p=HeroScreen.nextButton(load(n));
            ok(near(p),n+": «>» confirmed at "+(p==null?"null":p[0]+","+p[1]));
        }
        // 2. Plain arrows keep the old answer (the blue fallback is never consulted for them).
        for(String n:new String[]{"louis_stats_b5939146_019","kler_stats_b5939146_018"}){
            float[] p=HeroScreen.nextButton(load(n));
            ok(near(p),n+": plain «>» still confirmed at "+(p==null?"null":p[0]+","+p[1]));
        }
        // 3. No arrow: the card alone (synthetic, arrow pixels repainted), the roster, the city.
        for(String n:new String[]{"synthetic_joker_no_arrow","roster_b5939146_001","city_88a16978_001"})
            ok(HeroScreen.nextButton(load(n))==null,n+": no «>»");
        // 4. Engine: on Джокер's card the fast skip now taps the arrow instead of stopping.
        HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);
        Method m=HeroInspectorEngine.class.getDeclaredMethod("safeNextHeroTap",Bitmap.class,SceneUiCnn.SceneResult.class,String.class,String.class);m.setAccessible(true);
        Bitmap joker=load("joker_stats_b5939146_020");SceneUiCnn.SceneResult sr=scene.analyze(joker);
        ok("HERO_CARD_STATS".equals(sr.scene),"Джокер frame is HERO_CARD_STATS ("+sr.scene+")");
        HeroInspectorEngine.PlannedAction p=(HeroInspectorEngine.PlannedAction)m.invoke(e,joker,sr,"seen","Шаг 4: у героя «Джокер» БМ совпадает — перехожу к следующему");
        ok("tap".equals(p.kind)&&Math.abs(p.x0-.926f)<.01f&&Math.abs(p.y0-.478f)<.01f,"Джокер: tap on «>» ("+p.kind+" "+p.x0+","+p.y0+" | "+p.decisionReason+")");
        Bitmap none=load("synthetic_joker_no_arrow");
        p=(HeroInspectorEngine.PlannedAction)m.invoke(e,none,scene.analyze(none),"seen","x");
        ok("stop".equals(p.kind),"Without an arrow the walk still stops (no blind tap): "+p.decisionReason);
        System.out.println("Live63ArrowTest PASS");
    }
}
