package ru.doublejoy.asylumhelper;
import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.json.*;

/** Skill levels come only from the selected skill's own description. Real 1.0.58
 * Бестар report JPEGs (resized to 720x1280) plus synthetic selections of skills 3/4;
 * device scene results injected at the dispatcher boundary. No device claim. */
public class SkillWalk59Test {
    static SceneUiCnn scene; static HeroIdCnn hero; static RuTextOcrCnn ocr; static File dir;
    static final String T64="96x128:HERO_CARD_SKILL@0.72591794;144x192:HERO_CARD_SKILL@0.46047843;192x256:HERO_CARD_STARS@0.94170064;no_agreement";
    static final String T65="96x128:HERO_CARD_LOCKED@0.5205604;144x192:HERO_CARD_STARS@0.5727603;192x256:HERO_CARD_STARS@0.9051145;no_agreement";
    static void ok(boolean x,String why){if(!x)throw new AssertionError(why);}
    static void set(Object o,String n,Object v)throws Exception{Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);f.set(o,v);}
    static Object get(Object o,String n)throws Exception{Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);return f.get(o);}
    static Bitmap load(String n)throws Exception{try(DataInputStream in=new DataInputStream(new FileInputStream(new File(dir,n+".raw")))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static HeroInspectorEngine engine(String name)throws Exception{
        HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);
        set(e,"enteredThroughRoster",true);set(e,"curHeroNameRu",name);set(e,"curHeroCode","H40");
        set(e,"subPhase",HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);set(e,"pendingHeroTab",2);
        JSONObject stats=new JSONObject();for(String k:new String[]{"attack","health","defense","leadership"})stats.put(k,new JSONObject().put("total",100).put("bonus_sum",100));
        set(e,"curHeroObs",new JSONObject().put("stat_popups",stats));return e;
    }
    static SceneUiCnn.SceneResult recorded(Bitmap b,String sceneName,float p,String trace,float[] flags,boolean helper,Map<String,List<SceneUiCnn.UiBox>> boxes){
        SceneUiCnn.SceneResult a=scene.analyze(b);
        return new SceneUiCnn.SceneResult(a.sceneIdx,sceneName,p,a.runnerUpConfidence,a.sceneProbs,flags==null?a.flagProbs:flags,false,helper,boxes==null?a.boxesByClass:boxes,trace,false);
    }
    static SceneUiCnn.SceneResult r64(Bitmap b){return recorded(b,"HERO_CARD_SKILL",.72591794f,T64,null,false,null);}
    static SceneUiCnn.SceneResult r65(Bitmap b){return recorded(b,"HERO_CARD_LOCKED",.5205604f,T65,null,false,null);}
    static HeroInspectorEngine.PlannedAction step(HeroInspectorEngine e,Bitmap b,SceneUiCnn.SceneResult r,String src)throws Exception{
        Method m=HeroInspectorEngine.class.getDeclaredMethod("stepAnalyzed",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);m.setAccessible(true);
        return (HeroInspectorEngine.PlannedAction)m.invoke(e,b,r,src);
    }
    static boolean noSkills(HeroInspectorEngine e){return !e.currentPartialHeroRecord().has("skills");}
    static void waits(HeroInspectorEngine.PlannedAction a,HeroInspectorEngine e,String why){ok("wait".equals(a.kind)&&noSkills(e),why+": "+a.kind+" "+a.decisionReason);}
    static void tapsIcon(HeroInspectorEngine.PlannedAction a,int n,SceneUiCnn.SceneResult r,String why){
        ok("tap".equals(a.kind)&&("Значок навыка "+n).equals(a.targetLabel),why+": "+a.kind+" "+a.targetLabel+" "+a.decisionReason);
        ok(!r.isTapInsideDangerZone(a.x0,a.y0)&&!(a.x0>=.16f&&a.x0<=.84f&&a.y0>=.815f&&a.y0<=.895f),"Icon tap passes danger checks");
    }

    public static void main(String[] args)throws Exception{
        Context c=new Context(new File(args[0]));scene=SceneUiCnn.get(c);hero=HeroIdCnn.get(c);ocr=RuTextOcrCnn.get(c);dir=new File(args[1]);
        Bitmap stars=load("stars"),s1=load("slot1"),s2=load("slot2"),s3=load("slot3"),s4=load("slot4");
        // 1. Reader: the selected icon and its own description, both scales agree.
        Bitmap[] sel={s1,s2,s3,s4};
        for(int i=0;i<4;i++)for(int w:new int[]{720,640,1080}){
            Bitmap b=w==720?sel[i]:Bitmap.createScaledBitmap(sel[i],w,Math.round(1280f*w/720f),true);
            JSONObject audit=new JSONObject();int[] r=EquipmentTable.readSelectedSkillLevel(b,audit);
            ok(r!=null&&r[0]==i&&r[1]==2&&r[2]==15,"Бестар skill "+(i+1)+" at "+w+": "+audit);
        }
        for(String neg:new String[]{"stars","two_selected","blank_description","overlay"})
            ok(EquipmentTable.readSelectedSkillLevel(load(neg),null)==null,"No level from "+neg);
        // Description regressions: the legacy strict green ink lost strokes here.
        String[][] desc={{"cynthia12","0","12","30"},{"zoya24","0","24","25"},{"daskal23","0","23","30"},{"lucius11","0","11","30"},
            {"ulfrid1","0","1","1"},{"griffith_slot4","3","1","30"},{"duran_sr","0","2","30"}};
        for(String[] d:desc){int[] r=EquipmentTable.readSelectedSkillLevel(load(d[0]),null);
            ok(r!=null&&r[0]==Integer.parseInt(d[1])&&r[1]==Integer.parseInt(d[2])&&r[2]==Integer.parseInt(d[3]),"Description "+d[0]+": "+Arrays.toString(r));}
        // 1.0.60 device stop (13.12, Марлена): awakened cap «Lv.36/36» was rejected as «not 1 or a multiple of 5».
        for(String m:new String[]{"marlena_a","marlena_b"})for(int w:new int[]{720,640,1080}){
            Bitmap src=load(m),b=w==720?src:Bitmap.createScaledBitmap(src,w,Math.round(1280f*w/720f),true);
            JSONObject audit=new JSONObject();int[] r=EquipmentTable.readSelectedSkillLevel(b,audit);
            ok(r!=null&&r[0]==0&&r[1]==36&&r[2]==36,"Марлена Lv.36/36 "+m+" at "+w+": "+audit);
        }
        ok(EquipmentTable.readSelectedSkillLevel(load("marlena_stars"),null)==null,"No level from Марлена stars tab");
        int[] gameCaps={1,2,3,4,6,8,10,15,20,25,30,31,32,33,34,35,36,37,38,39,40};
        for(int m=0;m<=45;m++)ok(EquipmentTable.isGameSkillCap(m)==(Arrays.binarySearch(gameCaps,m)>=0),"HeroSkillUpgrade cap set: "+m);
        ok(EquipmentTable.combatSkillCount("Дюран")==3&&EquipmentTable.combatSkillCount("Бестар")==4,"SR has three combat skills");

        // 2. Device sequence that hung 1.0.58: now a bounded walk over all four skills.
        HeroInspectorEngine e=engine("Бестар");
        SceneUiCnn.SceneResult a64=r64(s1),a65=r65(s2),a3=r65(s3),a4=r65(s4);
        HeroInspectorEngine.PlannedAction p=step(e,s1,a64,"064a");waits(p,e,"Tab arrival first proof");
        p=step(e,s1,a64,"064b");waits(p,e,"Arrival confirmed; first description read of skill 1");
        ok(Boolean.TRUE.equals(get(e,"skillWalkActive"))&&e.currentPartialHeroRecord().has("skill_tab_confirmation"),"Walk started after two-frame arrival");
        p=step(e,s1,a64,"064b");waits(p,e,"Same capture is not a second read");
        p=step(e,s1,a64,"064c");tapsIcon(p,2,a64,"Skill 1 confirmed; select skill 2");
        ok(Math.abs(p.x0-.881f)<.01f&&Math.abs(p.y0-.161f)<.01f,"Same icon centre the device tapped: "+p.x0+","+p.y0);
        p=step(e,s2,a65,"065a");waits(p,e,"LOCKED/STARS disagreement no longer stalls the walk");
        p=step(e,s2,a65,"065b");tapsIcon(p,3,a65,"Skill 2 confirmed");
        p=step(e,s3,a3,"s3a");waits(p,e,"Skill 3 first read");
        p=step(e,s3,a3,"s3b");tapsIcon(p,4,a3,"Skill 3 confirmed");
        p=step(e,s4,a4,"s4a");waits(p,e,"Skill 4 first read");
        p=step(e,s4,a4,"s4b");
        int[][] tabs=HeroScreen.tabs(s4);String next=tabs!=null&&tabs.length>3?"Вкладка «Пробуждение»":"Вкладка «Характеристики»";
        ok("tap".equals(p.kind)&&next.equals(p.targetLabel),"After four skills switch tab: "+p.targetLabel+" "+p.decisionReason);
        JSONObject obs=e.currentPartialHeroRecord(),sk=obs.getJSONObject("skills");
        ok("[2,2,2,2,0]".equals(sk.getJSONArray("levels").toString())&&"[2,2,2,1,0]".equals(sk.getJSONArray("stars").toString())
            &&sk.getInt("max_level")==15&&!sk.getBoolean("slot5_unlocked"),"Бестар skills: "+sk);
        ok("selected_description".equals(sk.getString("level_source"))&&obs.getJSONArray("skill_level_reads").length()==8,"Eight description reads exported");
        ok(obs.getInt("skill_reader_revision")==6&&!HeroInspectorEngine.needsSkillRefresh(obs)&&HeroInspectorEngine.hasCompleteSkills(obs),"Revision 6 complete");
        ok(p.completedHeroRecord==null&&!obs.optBoolean("inspection_complete"),"Skill segment is not a whole hero");
        ok(HeroInspectorEngine.needsSkillRefresh(new JSONObject().put("skills",sk).put("skill_reader_revision",5)),"Badge-read records are refreshed");

        // 3. Ignored tap: re-tap once after two stale frames, then bounded stop without data.
        e=engine("Бестар");step(e,s1,a64,"i1");step(e,s1,a64,"i2");p=step(e,s1,a64,"i3");tapsIcon(p,2,a64,"Select skill 2");
        p=step(e,s1,a64,"i4");waits(p,e,"Old selection right after tap waits");
        p=step(e,s1,a64,"i5");waits(p,e,"Still old selection waits");
        p=step(e,s1,a64,"i6");tapsIcon(p,2,a64,"One repeat tap");
        for(int n=0;n<8&&!"stop".equals(p.kind);n++){p=step(e,s1,a64,"i7_"+n);ok(!"tap".equals(p.kind),"No third tap");}
        ok("stop".equals(p.kind)&&noSkills(e)&&!Boolean.TRUE.equals(get(e,"skillWalkActive")),"Ignored taps end in stop without skills");

        // 4. Wrong tab / wrong hero / overlay never select icons and never write.
        e=engine("Бестар");step(e,s1,a64,"w1");step(e,s1,a64,"w2");step(e,s1,a64,"w3");
        SceneUiCnn.SceneResult rs=recorded(stars,"HERO_CARD_STARS",.99f,"96x128:HERO_CARD_STARS@0.99;standard",null,false,null);
        for(int n=0;n<9&&!"stop".equals(p.kind);n++){p=step(e,stars,rs,"stars"+n);ok(!"tap".equals(p.kind),"Stars tab cannot be tapped as skills");}
        ok("stop".equals(p.kind)&&noSkills(e),"Stars tab during the walk ends in stop");
        HeroInspectorEngine wrong=engine("Люциус");
        for(int n=0;n<5;n++){p=step(wrong,s1,a64,"wrong"+n);ok(!"tap".equals(p.kind)&&noSkills(wrong),"Different identity cannot start the walk");}
        e=engine("Бестар");step(e,s1,a64,"o1");step(e,s1,a64,"o2");
        float[] flags=a64.flagProbs.clone();flags[1]=.9f;SceneUiCnn.SceneResult over=recorded(s1,"HERO_CARD_SKILL",.73f,T64,flags,false,null);
        for(int n=0;n<7;n++){p=step(e,s1,over,"ov"+n);ok(!"tap".equals(p.kind)&&noSkills(e),"Overlay blocks icon taps");}
        ok("stop".equals(p.kind),"Persistent overlay stops");
        // 5. Changing description between frames does not confirm.
        e=engine("Бестар");step(e,s1,a64,"c1");step(e,s1,a64,"c2");set(e,"skillWalkPrevKey","3/15");
        p=step(e,s1,a64,"c3");waits(p,e,"Different previous level restarts confirmation");
        // 6. Danger veto still applies to the icon tap.
        e=engine("Бестар");step(e,s1,a64,"d1");step(e,s1,a64,"d2");
        Map<String,List<SceneUiCnn.UiBox>> boxes=new HashMap<String,List<SceneUiCnn.UiBox>>(a64.boxesByClass);
        boxes.put("danger_bottom_spend_btn",Arrays.asList(new SceneUiCnn.UiBox("danger_bottom_spend_btn",.99f,.8f,.1f,.95f,.25f)));
        p=step(e,s1,recorded(s1,"HERO_CARD_SKILL",.72591794f,T64,null,false,boxes),"d3");
        ok("stop".equals(p.kind)&&noSkills(e),"Danger zone over the icon vetoes the tap: "+p.decisionReason);
        System.out.println("PASS SkillWalk59: levels only from selected descriptions; Бестар sequence completes; ignored taps, wrong tab/hero, overlay, changing reads and danger stay fail-closed; no device claim");
    }
}
