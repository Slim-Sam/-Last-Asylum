package ru.doublejoy.asylumhelper;
import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.json.*;

/** Находка 45: настоящие кадры 1.0.64 (Бестар, вкладка «Навык», 16:9 → 720x1280). Сеть экранов рисует ложную рамку
 * «БМ» на арте героя; её край с допуском задевал центр значка навыка 3 — ВЕТО и стоп. Теперь касание смещается
 * внутри значка вне всех запретных рамок; сами рамки не ослаблены. Без телефона и игры. */
public class Live64SkillBmTest {
    static int n;
    static void ok(boolean x,String why){if(!x)throw new AssertionError(why);n++;System.out.println("OK  "+why);}
    static void set(Object o,String f,Object v)throws Exception{Field x=HeroInspectorEngine.class.getDeclaredField(f);x.setAccessible(true);x.set(o,v);}
    static Bitmap load(File f)throws Exception{try(DataInputStream in=new DataInputStream(new FileInputStream(f))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static HeroInspectorEngine.PlannedAction tapSlot(SceneUiCnn s,Bitmap b,SceneUiCnn.SceneResult r,int physical)throws Exception{
        HeroInspectorEngine e=new HeroInspectorEngine(s,null,null,null,null);
        set(e,"skillWalkOrder",new int[]{0,1,2,3});set(e,"skillWalkSlot",physical);set(e,"skillWalkCount",4);
        Method m=HeroInspectorEngine.class.getDeclaredMethod("tapSkillWalkIcon",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);m.setAccessible(true);
        return (HeroInspectorEngine.PlannedAction)m.invoke(e,b,r,"seen");
    }
    static SceneUiCnn.SceneResult withBoxes(SceneUiCnn.SceneResult a,Map<String,List<SceneUiCnn.UiBox>> boxes){
        return new SceneUiCnn.SceneResult(a.sceneIdx,a.scene,a.sceneConfidence,a.runnerUpConfidence,a.sceneProbs,a.flagProbs,false,false,boxes,"test",false);
    }
    static boolean guard(float x,float y){return x>=.16f&&x<=.84f&&y>=.815f&&y<=.895f;}

    public static void main(String[] args)throws Exception{
        SceneUiCnn s=SceneUiCnn.get(new Context(new File(args[0])));
        File[] fs=new File(args[1]).listFiles((d,nm)->nm.endsWith(".raw"));Arrays.sort(fs);
        ok(fs.length==5,"5 настоящих кадров Бестар");
        for(File f:fs){
            Bitmap b=load(f);SceneUiCnn.SceneResult r=s.analyze(b);String id=f.getName();
            float[] sq=EquipmentTable.skillIconSquare(b,2);
            float cx=(sq[0]+sq[2])*.5f,cy=(sq[1]+sq[3])*.5f;
            ok(Math.abs(cx-.1167f)<.01f&&Math.abs(cy-.2891f)<.01f,id+": центр значка 3 — та же точка, что на телефоне ("+cx+","+cy+")");
            boolean hit=r.isTapInsideDangerZone(cx,cy);
            // The two frames on which the phone vetoed must reproduce; neighbours sit on the box edge (±0.001).
            if(id.endsWith("_000177.raw")||id.endsWith("_000046.raw"))ok(hit,id+": воспроизведено — центр значка 3 внутри ложной рамки «БМ»");
            HeroInspectorEngine.PlannedAction a=tapSlot(s,b,r,2);
            if(!hit){ok("tap".equals(a.kind)&&!a.decisionReason.contains("смещена"),id+": центр на краю рамки, но вне её — касание в центр");continue;}
            ok("tap".equals(a.kind)&&"Значок навыка 3".equals(a.targetLabel),id+": теперь касание значка 3, а не стоп: "+a.kind+" "+a.decisionReason);
            float w=sq[2]-sq[0],h=sq[3]-sq[1];
            ok(a.x0>=sq[0]+.2f*w-1e-4f&&a.x0<=sq[2]-.2f*w+1e-4f&&a.y0>=sq[1]+.2f*h-1e-4f&&a.y0<=sq[3]-.2f*h+1e-4f,id+": точка в центральных 60% значка ("+a.x0+","+a.y0+")");
            ok(!r.isTapInsideDangerZone(a.x0,a.y0)&&!guard(a.x0,a.y0),id+": точка вне всех запретных рамок и нижней кнопки траты");
            ok(a.decisionReason.contains("смещена"),id+": смещение записано в решение");
            for(int slot:new int[]{0,1,3}){
                HeroInspectorEngine.PlannedAction o=tapSlot(s,b,r,slot);
                float[] q=EquipmentTable.skillIconSquare(b,slot);
                ok("tap".equals(o.kind)&&Math.abs(o.x0-(q[0]+q[2])*.5f)<1e-5f&&Math.abs(o.y0-(q[1]+q[3])*.5f)<1e-5f&&!o.decisionReason.contains("смещена"),
                    id+": значок "+(slot+1)+" свободен — касание точно в центр, как раньше");
            }
        }
        Bitmap b=load(fs[0]);SceneUiCnn.SceneResult r=s.analyze(b);
        float[] sq=EquipmentTable.skillIconSquare(b,2);
        Map<String,List<SceneUiCnn.UiBox>> cover=new HashMap<>();
        cover.put("danger_bm_zone",new ArrayList<>(Collections.singletonList(new SceneUiCnn.UiBox("danger_bm_zone",.9f,sq[0]-.01f,sq[1]-.01f,sq[2]+.01f,sq[3]+.01f))));
        HeroInspectorEngine.PlannedAction a=tapSlot(s,b,withBoxes(r,cover),2);
        ok("stop".equals(a.kind)&&a.decisionReason.contains("ВЕТО"),"рамка закрывает весь значок — по-прежнему ВЕТО и стоп: "+a.decisionReason);
        for(String k:new String[]{"danger_bottom_spend_btn","danger_equip_remove_replace"}){
            Map<String,List<SceneUiCnn.UiBox>> m=new HashMap<>();
            m.put(k,new ArrayList<>(Collections.singletonList(new SceneUiCnn.UiBox(k,.9f,sq[0],sq[1],sq[2],sq[3]))));
            ok("stop".equals(tapSlot(s,b,withBoxes(r,m),2).kind),k+" поверх значка — стоп");
        }
        Map<String,List<SceneUiCnn.UiBox>> none=new HashMap<>();
        a=tapSlot(s,b,withBoxes(r,none),2);
        ok("tap".equals(a.kind)&&Math.abs(a.y0-(sq[1]+sq[3])*.5f)<1e-5f,"без рамок — центр значка, поведение не изменилось");
        System.out.println("Live64SkillBmTest PASS ("+n+")");
    }
}
