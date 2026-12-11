package ru.doublejoy.asylumhelper;
import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.*;
import org.json.*;

/** Skill walk on Хастар (4 combat skills) and SR Дюран (3 combat skills + support).
 * Real report JPEGs for skill 1, synthetic selections for the others. No device claim. */
public class SkillWalkHeroes59Test {
    static SceneUiCnn scene; static HeroIdCnn hero; static RuTextOcrCnn ocr; static File dir;
    static void ok(boolean x,String why){if(!x)throw new AssertionError(why);}
    static void set(Object o,String n,Object v)throws Exception{Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);f.set(o,v);}
    static Bitmap load(String n)throws Exception{try(DataInputStream in=new DataInputStream(new FileInputStream(new File(dir,n+".raw")))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static HeroInspectorEngine engine(String name,String code,String rarity)throws Exception{
        HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);
        set(e,"enteredThroughRoster",true);set(e,"curHeroNameRu",name);set(e,"curHeroCode",code);set(e,"curHeroRarity",rarity);
        set(e,"subPhase",HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);set(e,"pendingHeroTab",2);
        JSONObject stats=new JSONObject();for(String k:new String[]{"attack","health","defense","leadership"})stats.put(k,new JSONObject().put("total",100).put("bonus_sum",100));
        set(e,"curHeroObs",new JSONObject().put("stat_popups",stats).put("rarity",rarity));return e;
    }
    static SceneUiCnn.SceneResult result(Bitmap b,float p,String trace){
        SceneUiCnn.SceneResult a=scene.analyze(b);
        return new SceneUiCnn.SceneResult(a.sceneIdx,"HERO_CARD_SKILL",p,a.runnerUpConfidence,a.sceneProbs,new float[a.flagProbs.length],false,false,a.boxesByClass,trace,false);
    }
    static HeroInspectorEngine.PlannedAction step(HeroInspectorEngine e,Bitmap b,SceneUiCnn.SceneResult r,String src)throws Exception{
        Method m=HeroInspectorEngine.class.getDeclaredMethod("stepAnalyzed",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);m.setAccessible(true);
        return (HeroInspectorEngine.PlannedAction)m.invoke(e,b,r,src);
    }
    /** Feeds each selected frame on fresh sources until the walk leaves the skill tab. */
    static HeroInspectorEngine.PlannedAction walk(HeroInspectorEngine e,Bitmap[] frames,float p,String trace,String tag)throws Exception{
        HeroInspectorEngine.PlannedAction a=null;int cur=0,n=0,taps=0;
        while(n++<40){
            Bitmap b=frames[cur];a=step(e,b,result(b,p,trace),tag+":"+n);
            ok(!"stop".equals(a.kind),tag+" stopped: "+a.decisionReason);
            if("tap".equals(a.kind)){
                if(a.targetLabel.startsWith("Вкладка"))return a;
                ok(a.targetLabel.equals("Значок навыка "+(cur+2)),tag+" taps the next skill: "+a.targetLabel);
                ok(!e.currentPartialHeroRecord().has("skills"),"No skills before the walk ends");
                cur++;taps++;
            }
        }
        throw new AssertionError(tag+" did not finish");
    }

    public static void main(String[] args)throws Exception{
        Context c=new Context(new File(args[0]));scene=SceneUiCnn.get(c);hero=HeroIdCnn.get(c);ocr=RuTextOcrCnn.get(c);dir=new File(args[1]);
        String[][] khastar={{"11a9","96x128:HERO_CARD_SKILL@0.687396;144x192:HERO_CARD_SKILL@0.93665195;192x256:HERO_CARD_STARS@0.5640411;no_agreement"},
            {"7c81","96x128:HERO_CARD_SKILL@0.6411116;144x192:HERO_CARD_SKILL@0.93785316;192x256:HERO_CARD_STARS@0.5924741;no_agreement"}};
        for(String[] k:khastar){
            Bitmap[] f=new Bitmap[4];for(int i=0;i<4;i++){f[i]=load("k"+k[0]+"_s"+i);
                int[] r=EquipmentTable.readSelectedSkillLevel(f[i],null);ok(r!=null&&r[0]==i&&r[1]==5&&r[2]==30,"Хастар "+k[0]+" skill "+(i+1));}
            HeroInspectorEngine e=engine("Хастар","H21","SSR");
            HeroInspectorEngine.PlannedAction a=walk(e,f,.65f,k[1],"Хастар "+k[0]);
            JSONObject sk=e.currentPartialHeroRecord().getJSONObject("skills");
            ok("[5,5,5,5,1]".equals(sk.getJSONArray("levels").toString())&&sk.getInt("max_level")==30&&HeroInspectorEngine.hasCompleteSkills(e.currentPartialHeroRecord()),"Хастар skills "+sk);
            ok(a.completedHeroRecord==null,"Skill segment only");
        }
        for(String d:new String[]{"d1","d2"}){
            Bitmap[] f=new Bitmap[3];for(int i=0;i<3;i++){f[i]=load(d+"_s"+i);
                int[] r=EquipmentTable.readSelectedSkillLevel(f[i],null);ok(r!=null&&r[0]==i&&r[1]==2&&r[2]==30,"Дюран "+d+" skill "+(i+1));}
            HeroInspectorEngine e=engine("Дюран","H25","SR");
            walk(e,f,.99f,null,"Дюран "+d);
            JSONObject obs=e.currentPartialHeroRecord(),sk=obs.getJSONObject("skills");
            ok("[2,2,2,0,1]".equals(sk.getJSONArray("levels").toString())&&sk.getJSONArray("stars").getInt(3)==0&&sk.getInt("max_level")==30
                &&HeroInspectorEngine.hasCompleteSkills(obs),"SR Дюран: three combat skills, no slot 4: "+sk);
            ok(obs.getJSONArray("skill_level_reads").length()==6,"Six description reads");
            // The selected SR support (physical icon 4) is never taken for combat skill 2.
            Bitmap support=load(d+"_support");int[] rs=EquipmentTable.readSelectedSkillLevel(support,null);
            ok(rs==null||rs[0]==3,"Support selection stays physical 4");
            e=engine("Дюран","H25","SR");SceneUiCnn.SceneResult r0=result(f[0],.99f,null);
            step(e,f[0],r0,"s1");HeroInspectorEngine.PlannedAction a=step(e,f[0],r0,"s2");
            ok("tap".equals(a.kind)&&"Значок навыка 2".equals(a.targetLabel),"Select SR skill 2");
            for(int n=0;n<10&&!"stop".equals(a.kind);n++){a=step(e,support,result(support,.99f,null),"sup"+n);ok(!e.currentPartialHeroRecord().has("skills"),"Support never fills combat skill 2");}
            ok("stop".equals(a.kind),"Support selected instead of skill 2 ends in a bounded stop");
        }
        // Unreadable screen after old data: old skills are dropped and the hero is not complete.
        HeroInspectorEngine e=engine("Марлена","H01","UR");
        e.currentPartialHeroRecord().put("skills",new JSONObject().put("old",true)).put("skill_reader_revision",5).put("inspection_complete",true);
        Method start=HeroInspectorEngine.class.getDeclaredMethod("startSkillWalk",Bitmap.class,SceneUiCnn.SceneResult.class,String.class,String.class);start.setAccessible(true);
        Bitmap blank=new Bitmap(720,1280,new int[720*1280]);SceneUiCnn.SceneResult rb=result(blank,.99f,null);
        HeroInspectorEngine.PlannedAction a=(HeroInspectorEngine.PlannedAction)start.invoke(e,blank,rb,"seen","b0");
        for(int n=1;n<12&&!"stop".equals(a.kind);n++){ok(!"tap".equals(a.kind),"Blank screen is never tapped");a=step(e,blank,rb,"b"+n);}
        ok("stop".equals(a.kind)&&!e.currentPartialHeroRecord().has("skills")&&!e.currentPartialHeroRecord().optBoolean("inspection_complete",true),"Old skills dropped, hero incomplete");
        System.out.println("PASS SkillWalkHeroes59: Хастар x2 and SR Дюран x2 walks, support/blank negatives; synthetic selections, no device claim");
    }
}
