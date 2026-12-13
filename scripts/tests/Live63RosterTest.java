package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import android.content.Context;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;

/** Finding 37 on recorded report JPEGs (20:9 and 16:9 phones). Recorded order replayed, not a live device. */
public class Live63RosterTest {
    static File dir;
    static HeroIdCnn hero;
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);System.out.println("OK  "+why);}
    static Bitmap load(String n)throws Exception{try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(new File(dir,n+".raw"))))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static Object get(Object o,String n)throws Exception{Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);return f.get(o);}
    static List<HeroIdCnn.GridDetection> grid(Bitmap b){return hero.scanHeroListGrid(b,.78f);}
    /** The phone's detector disagreeing by two 0.014 steps: every card .028 lower, same pixels. */
    static List<HeroIdCnn.GridDetection> jitter(List<HeroIdCnn.GridDetection> g){
        List<HeroIdCnn.GridDetection> r=new ArrayList<>();
        for(HeroIdCnn.GridDetection d:g)r.add(new HeroIdCnn.GridDetection(d.col,d.x0,d.y0+.028f,d.x1,d.y1+.028f,d.match));
        return r;
    }
    static HeroInspectorEngine.PlannedAction rewind(HeroInspectorEngine e,List<HeroIdCnn.GridDetection> g,Bitmap b)throws Exception{
        Method m=HeroInspectorEngine.class.getDeclaredMethod("rewindRoster",List.class,String.class,Bitmap.class);m.setAccessible(true);
        return (HeroInspectorEngine.PlannedAction)m.invoke(e,g,"test",b);
    }
    static String kind(HeroInspectorEngine.PlannedAction p){return p==null?"top":p.kind;}
    /** Replays frames through the full dispatcher; returns the 1-based index of the first-hero tap, -1 if none. */
    static int replay(HeroInspectorEngine e,String[] frames,String label)throws Exception{
        for(int i=0;i<frames.length;i++){
            HeroInspectorEngine.PlannedAction p=e.step(load(frames[i]),label+":"+(i+1));
            System.out.println("    "+label+" "+frames[i]+": "+p.kind+" "+p.targetLabel+" | "+p.decisionReason);
            if("tap".equals(p.kind)){ok(p.targetLabel.contains("Марлена"),label+": the tap opens the first hero «Марлена»");return i+1;}
            ok("swipe".equals(p.kind),label+" "+frames[i]+": only list gestures before the first hero");
            if(i==0)ok(p.y1<p.y0,label+": the first gesture is the probe down the roster");
            else ok(p.y1>p.y0,label+" "+frames[i]+": later gestures return up");
        }
        return -1;
    }
    public static void main(String[] a)throws Exception{
        Context c=new Context(new File(a[0]));SceneUiCnn scene=SceneUiCnn.get(c);hero=HeroIdCnn.get(c);RuTextOcrCnn ocr=RuTextOcrCnn.get(c);dir=new File(a[1]);

        // 1. b5939146 (1.0.62): list already at the top. On the phone: probe + 6 returns. Frame 3 = frame 1 after the
        //    return, frame 4 did not move -> confirmed with probe + 2 returns.
        int tap=replay(new HeroInspectorEngine(scene,hero,ocr,null,null),new String[]{"top62_01","top62_02","top62_03","top62_04"},"b5939146");
        ok(tap==4,"b5939146: first hero opened on frame 4 (probe + 2 returns instead of probe + 6)");

        // 2. 047e4e56: start inside the list (Красная Леди). The return never lands on the start frame, so the old rule
        //    (two still frames at the top) applies and nothing is tapped early.
        tap=replay(new HeroInspectorEngine(scene,hero,ocr,null,null),new String[]{"mid_01","mid_02","mid_03","mid_04","mid_05","mid_06"},"047e4e56");
        ok(tap==6,"047e4e56: start inside the list -> top only after two still frames (frame 6), never earlier");

        // 3. a950c3ec (16:9): frame 4 = frame 3 — the first return was not taken by the game. A still frame without
        //    movement toward the top must not end the rewind; after the real return (5) one still frame (6) confirms.
        tap=replay(new HeroInspectorEngine(scene,hero,ocr,null,null),new String[]{"r169_02","r169_03","r169_04","r169_05","r169_06"},"a950c3ec");
        ok(tap==5,"a950c3ec: a return the game ignored is not a top; first hero after the real return + one still frame");

        // 4. Pixel stillness on real frames.
        float[] t1=HeroInspectorEngine.rosterProfile(load("top62_01")),t2=HeroInspectorEngine.rosterProfile(load("top62_02")),
            t3=HeroInspectorEngine.rosterProfile(load("top62_03")),t4=HeroInspectorEngine.rosterProfile(load("top62_04")),
            m1=HeroInspectorEngine.rosterProfile(load("mid_01")),m3=HeroInspectorEngine.rosterProfile(load("mid_03")),
            m5=HeroInspectorEngine.rosterProfile(load("mid_05")),m6=HeroInspectorEngine.rosterProfile(load("mid_06"));
        ok(HeroInspectorEngine.profilesStill(t3,t4)&&HeroInspectorEngine.profilesStill(t1,t3)&&HeroInspectorEngine.profilesStill(m5,m6),"Settled frames at the top are pixel-still");
        ok(!HeroInspectorEngine.profilesStill(t1,t2)&&!HeroInspectorEngine.profilesStill(t2,t3)&&!HeroInspectorEngine.profilesStill(m1,m3)&&!HeroInspectorEngine.profilesStill(m1,m5),"Scrolled frames (one row or more) are not pixel-still");
        float[] sh=HeroInspectorEngine.profileShift(t1,t2);
        ok(sh[0]>=60,"Probe scroll measured as a large shift ("+sh[0]+" bands)");
        ok(HeroInspectorEngine.rosterProfile(null)==null&&HeroInspectorEngine.rosterProfile(new Bitmap(720,1560,new int[720*1560]))==null&&!HeroInspectorEngine.profilesStill(null,t1),"No frame / flat frame gives no pixel evidence");

        // 5. The phone failure mode: same pixels, detector two steps off on the confirming frame.
        Bitmap b1=load("top62_01"),b2=load("top62_02"),b3=load("top62_03"),b4=load("top62_04");
        List<HeroIdCnn.GridDetection> j4=jitter(grid(b4));
        ok(!HeroInspectorEngine.rosterStill(grid(b3),j4),"Two-step detector jitter fails the detector stillness test (.025)");
        HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);
        rewind(e,grid(b1),b1);rewind(e,grid(b2),b2);rewind(e,grid(b3),b3);
        ok(rewind(e,j4,b4)==null,"With the frame pixels, the jittered still frame still confirms the top");
        HeroInspectorEngine detectorOnly=new HeroInspectorEngine(scene,hero,ocr,null,null);
        rewind(detectorOnly,grid(b1),null);rewind(detectorOnly,grid(b2),null);rewind(detectorOnly,grid(b3),null);
        ok("swipe".equals(kind(rewind(detectorOnly,j4,null))),"Detector alone (as on 1.0.62) resets stillness on the same frame and swipes again");

        // 6. Jitter cannot fake movement: probe and returns that were all ignored by the game stop without success.
        HeroInspectorEngine stuck=new HeroInspectorEngine(scene,hero,ocr,null,null);
        List<String> kinds=new ArrayList<>();
        List<HeroIdCnn.GridDetection> g1=grid(b1);
        for(int i=0;i<6;i++){HeroInspectorEngine.PlannedAction p=rewind(stuck,i%2==0?g1:jitter(g1),b1);kinds.add(kind(p));if(p==null||"stop".equals(p.kind))break;}
        ok(kinds.get(kinds.size()-1).equals("stop")&&!kinds.contains("top"),"List that never moves (detector jittering) is never taken as the top: "+kinds);
        ok(!Boolean.TRUE.equals(get(stuck,"rosterTopMovementSeen")),"Detector jitter on a pixel-still list is not movement");

        // 7. Probe moved the list, then every return was ignored: two still frames without movement up -> stop, never top.
        HeroInspectorEngine ignored=new HeroInspectorEngine(scene,hero,ocr,null,null);
        ok("swipe".equals(kind(rewind(ignored,grid(b1),b1))),"probe");
        ok("swipe".equals(kind(rewind(ignored,grid(b2),b2))),"probe moved -> return");
        ok("swipe".equals(kind(rewind(ignored,grid(b2),b2))),"return ignored once -> retry");
        ok("stop".equals(kind(rewind(ignored,grid(b2),b2))),"return ignored twice -> stop without success, not a top");

        // 8. Pixel stillness needs the same heroes in the same columns.
        HeroInspectorEngine other=new HeroInspectorEngine(scene,hero,ocr,null,null);
        rewind(other,grid(b1),b1);rewind(other,grid(b2),b2);rewind(other,grid(b3),b3);
        ok("swipe".equals(kind(rewind(other,grid(load("mid_01")),b4))),"Same pixels but different recognized heroes are not stillness");
    }
}
