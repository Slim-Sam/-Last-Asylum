package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import android.content.Context;
import java.io.*;

/** Finding 33 on recorded 13.12 report JPEGs (plus labelled synthetic negatives). No DB writes. */
public class WorldAura61Test {
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);System.out.println("OK  "+why);}
    static Bitmap load(File f)throws Exception{try(DataInputStream in=new DataInputStream(new FileInputStream(f))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    public static void main(String[] a)throws Exception{
        Context c=new Context(new File(a[0]));SceneUiCnn scene=SceneUiCnn.get(c);HeroIdCnn hero=HeroIdCnn.get(c);RuTextOcrCnn ocr=RuTextOcrCnn.get(c);File dir=new File(a[1]);
        for(String id:new String[]{"a","b"}) for(int width:new int[]{640,720,1080}){
            String tag="world_aura_"+id+"@"+width;Bitmap b=load(new File(dir,"world_aura_"+id+"_"+width+".raw"));
            ok(SceneUiCnn.locateMainHudHeroButton(b)!=null,tag+": Hero button confirmed despite aura in chat strip");
            ok("WORLD_MAP".equals(SceneUiCnn.confirmedMainHudScene(b)),tag+": destination icon = WORLD_MAP");
            SceneUiCnn.SceneResult r=scene.analyze(b);
            ok("WORLD_MAP".equals(r.scene)&&r.sceneConfidence>=.9f,tag+": scene "+r.scene+" "+r.sceneConfidence+" ("+r.inputTrace+")");
            HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);
            HeroInspectorEngine.PlannedAction p=e.step(b,tag);
            ok(p.kind.equals("tap")&&"Кнопка «Герой»".equals(p.targetLabel),tag+": landing taps Hero: "+p.kind+" "+p.decisionReason);
            SceneUiCnn.UiBox nav=SceneUiCnn.locateMainHudHeroButton(b);
            ok(nav.cx>.02f&&nav.cx<.16f&&nav.cy>.86f&&nav.cy<.97f,tag+": Hero box bottom-left "+nav.cx+","+nav.cy);
        }
        Bitmap dim=load(new File(dir,"synthetic_dimmed.raw"));
        ok(SceneUiCnn.locateMainHudHeroButton(dim)==null,"Synthetic dimmed copy (modal) is rejected");
        Bitmap hidden=load(new File(dir,"synthetic_no_destination.raw"));
        ok(SceneUiCnn.locateMainHudHeroButton(hidden)==null,"Synthetic: chat strip fails and no destination icon -> rejected");
        {HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);HeroInspectorEngine.PlannedAction p=null;
         for(int i=0;i<12;i++){p=e.step(hidden,"hidden:"+i);ok(!p.kind.equals("tap"),"Unproven HUD never taps ("+i+"): "+p.kind);if(p.kind.equals("stop"))break;}
         ok(p.kind.equals("stop"),"Unproven HUD stops bounded");}
        Bitmap world=load(new File(dir,"world_clean_1211.raw")),city=load(new File(dir,"city_clean_1208.raw")),roster=load(new File(dir,"roster.raw"));
        ok(SceneUiCnn.locateMainHudHeroButton(world)!=null&&"WORLD_MAP".equals(SceneUiCnn.confirmedMainHudScene(world)),"Earlier clean WORLD still confirmed");
        ok(SceneUiCnn.locateMainHudHeroButton(city)!=null&&"CITY".equals(SceneUiCnn.confirmedMainHudScene(city)),"Earlier clean CITY still confirmed");
        ok(SceneUiCnn.locateMainHudHeroButton(roster)==null,"Roster is not a main HUD");
        System.out.println("WorldAura61Test PASS");
    }
}
