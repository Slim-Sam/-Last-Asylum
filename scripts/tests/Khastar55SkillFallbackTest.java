package ru.doublejoy.asylumhelper;
import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.*;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** Native audit + JPEG derivatives + deliberately fabricated post-tap frame.
 * Not a recreation of the original RGB or an Android device test. */
public class Khastar55SkillFallbackTest {
 static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}
 static void set(Object o,String key,Object v)throws Exception{Field f=o.getClass().getDeclaredField(key);f.setAccessible(true);f.set(o,v);}
 static Bitmap load(File f)throws Exception{try(DataInputStream d=new DataInputStream(new FileInputStream(f))){int w=d.readInt(),h=d.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|d.readUnsignedByte()<<16|d.readUnsignedByte()<<8|d.readUnsignedByte();return new Bitmap(w,h,p);}}
 static HeroInspectorEngine engine(SceneUiCnn sc,HeroIdCnn hero,RuTextOcrCnn ocr)throws Exception{
  HeroInspectorEngine e=new HeroInspectorEngine(sc,hero,ocr,null,null);set(e,"enteredThroughRoster",true);set(e,"curHeroNameRu","Хастар");set(e,"curHeroCode","test-Hastar");set(e,"subPhase",HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);set(e,"pendingHeroTab",2);set(e,"skillFrameSource","test:first");
  JSONObject sums=new JSONObject();for(String k:new String[]{"attack","health","defense","leadership"})sums.put(k,new JSONObject().put("total",100).put("bonus_sum",100));set(e,"curHeroObs",new JSONObject().put("stat_popups",sums));return e;
 }
 static HeroInspectorEngine.PlannedAction probe(HeroInspectorEngine e,Bitmap b,SceneUiCnn.SceneResult s,JSONObject plan,String source)throws Exception{
  set(e,"skillFrameSource",source);Method m=HeroInspectorEngine.class.getDeclaredMethod("confirmAmbiguousSkillPlan",Bitmap.class,SceneUiCnn.SceneResult.class,String.class,JSONObject.class);m.setAccessible(true);return (HeroInspectorEngine.PlannedAction)m.invoke(e,b,s,"fixture",plan);
 }
 static HeroInspectorEngine.PlannedAction step(HeroInspectorEngine e,Bitmap b,SceneUiCnn.SceneResult s,String source)throws Exception{
  Method m=HeroInspectorEngine.class.getDeclaredMethod("stepAnalyzed",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);m.setAccessible(true);return (HeroInspectorEngine.PlannedAction)m.invoke(e,b,s,source);
 }
 static SceneUiCnn.SceneResult metadata(SceneUiCnn.SceneResult r,float conf,boolean overlay,Map<String,List<SceneUiCnn.UiBox>> boxes){return new SceneUiCnn.SceneResult(r.sceneIdx,"HERO_CARD_SKILL",conf,r.runnerUpConfidence,r.sceneProbs,new float[r.flagProbs.length],false,overlay,boxes,r.inputTrace,false);}
 public static void main(String[] args)throws Exception {
  Context c=new Context(new File(args[0]));SceneUiCnn sc=SceneUiCnn.get(c);HeroIdCnn hero=HeroIdCnn.get(c);RuTextOcrCnn ocr=RuTextOcrCnn.get(c);File dir=new File(args[1]);
  for(String name:new String[]{"11a9","7c81"}) {
   JSONObject audit=new JSONObject(new String(Files.readAllBytes(new File(dir,name+"_native_audit.json").toPath()),"UTF-8"));
   ok(EquipmentTable.ambiguousSkillTarget(audit)==1,"Recorded native audit targets top-right only");ok(EquipmentTable.shortSkillFallbackWitness(audit,1)==5,"Native text + positive360 agree, no level accepted");
   for(String mode:new String[]{"no_scale","scale_conflict","native_conflict","two_unknown","erased","multidigit","zero"}) {
    JSONObject neg=new JSONObject(audit.toString());JSONObject badge=neg.getJSONArray("badges").getJSONObject(1);
    if(mode.equals("no_scale"))neg.remove("width360_key");
    if(mode.equals("scale_conflict"))neg.put("width400_key","0:5/30:5:15:5:5");
    if(mode.equals("native_conflict"))badge.put("full_value",4);
    if(mode.equals("two_unknown"))neg.getJSONArray("badges").getJSONObject(2).put("strict_value",-1);
    if(mode.equals("erased")){badge.remove("full_value");badge.remove("left");badge.remove("right");}
    if(mode.equals("multidigit"))badge.put("template_value",15);
    if(mode.equals("zero"))badge.put("full_value",0);
    if(mode.equals("two_unknown")||mode.equals("erased"))ok(EquipmentTable.ambiguousSkillTarget(neg)<0,"Recorded audit negative "+mode);
    else ok(EquipmentTable.shortSkillFallbackWitness(neg,1)<0,"No short level witness when "+mode);
   }
   Bitmap before=load(new File(dir,name+"_start.raw")),chosen=load(new File(dir,name+"_chosen.raw")),blank=load(new File(dir,name+"_blank.raw"));
   ok(EquipmentTable.confirmedSelectedSkill(before)==0,"Start selects first slot");ok(EquipmentTable.confirmedSelectedSkill(chosen)==1,"Synthetic response selects second slot");
   JSONObject plan=EquipmentTable.planSkillDescriptionFallbackFromAudit(before,ocr,"Хастар",false,audit);
   ok(plan!=null&&plan.getInt("slot")==1&&plan.getInt("short_level_witness")==5&&plan.getJSONArray("levels").getInt(1)==0,"Hybrid plan selects right icon without pre-filling level: "+plan);
   ok(EquipmentTable.readSelectedSkillDescription(before,ocr,"Хастар",false,plan)==null,"Ignored tap is not confirmation");
   JSONObject values=EquipmentTable.readSelectedSkillDescription(chosen,ocr,"Хастар",false,plan);
   ok(values!=null&&values.getJSONArray("levels").toString().equals("[5,5,5,5,1]"),"Synthetic selected5 central reading, not a device claim: "+values);
   ok(EquipmentTable.readSelectedSkillDescription(blank,ocr,"Хастар",false,plan)==null,"Missing center fails closed");
   JSONObject missing=new JSONObject(plan.toString());missing.remove("short_level_witness");
   JSONObject noWitnessResult=EquipmentTable.readSelectedSkillDescription(chosen,ocr,"Хастар",false,missing);
   String selectedStrict=EquipmentTable.strictSkillEvidenceKey(chosen,ocr,"Хастар");
   Bitmap shortFrame=load(new File(dir,name+"_chosen_360.raw"));
   String otherStrict=EquipmentTable.strictSkillEvidenceKey(shortFrame,ocr,"Хастар");
   JSONObject shortResult=EquipmentTable.readSelectedSkillDescription(shortFrame,ocr,"Хастар",false,missing);
   ok(otherStrict!=null && shortResult!=null && shortResult.getJSONArray("levels").toString().equals("[5,5,5,5,1]"),"Without initial witness accept only strict proof on selected image");
   ok(selectedStrict==null && noWitnessResult==null,"Unwitnessed short value without strict selected proof is rejected");
   JSONObject falseSelection=new JSONObject(audit.toString());falseSelection.put("selected_slot",3);
   ok(EquipmentTable.planSkillDescriptionFallbackFromAudit(before,ocr,"Хастар",false,falseSelection)==null,"Audit and optical selection must match even with same level");
   JSONObject wrong=new JSONObject(plan.toString());wrong.put("short_level_witness",4);
   ok(EquipmentTable.readSelectedSkillDescription(chosen,ocr,"Хастар",false,wrong)==null,"Conflicting selected level rejected");
   SceneUiCnn.SceneResult actual=sc.analyze(before);
   String trace=name.equals("11a9")?"96x128:HERO_CARD_SKILL@0.687396;144x192:HERO_CARD_SKILL@0.93665195;192x256:HERO_CARD_STARS@0.5640411;no_agreement":"96x128:HERO_CARD_SKILL@0.6411116;144x192:HERO_CARD_SKILL@0.93785316;192x256:HERO_CARD_STARS@0.5924741;no_agreement";
   SceneUiCnn.SceneResult r=new SceneUiCnn.SceneResult(actual.sceneIdx,"HERO_CARD_SKILL",.65f,actual.runnerUpConfidence,actual.sceneProbs,new float[actual.flagProbs.length],false,false,actual.boxesByClass,trace,false);
   {
    HeroInspectorEngine e=engine(sc,hero,ocr);HeroInspectorEngine.PlannedAction p=probe(e,before,r,plan,"duplicate");
    for(int i=0;i<4;i++)p=probe(e,before,r,plan,"duplicate");
    ok(p.kind.equals("stop")&&!e.currentPartialHeroRecord().has("skills"),"Repeated source cannot authorize selection");
    String conflict="96x128:HERO_CARD_SKILL@0.65;144x192:EQUIPMENT_DIALOG@0.8;192x256:HERO_CARD_STARS@0.6;no_agreement";
    SceneUiCnn.SceneResult bad=new SceneUiCnn.SceneResult(r.sceneIdx,r.scene,.65f,r.runnerUpConfidence,r.sceneProbs,r.flagProbs,false,false,r.boxesByClass,conflict,false);
    e=engine(sc,hero,ocr);ok(probe(e,before,bad,plan,"conflict")==null&&!e.currentPartialHeroRecord().has("skills"),"Conflicting dialog resolution cannot authorize icon selection");
    e=engine(sc,hero,ocr);ok(probe(e,before,r,plan,"before_overlay").kind.equals("wait"),"First safe probe");
    SceneUiCnn.SceneResult obscured=metadata(r,.4f,true,r.boxesByClass);
    ok(step(e,before,obscured,"overlay").kind.equals("wait"),"Low confidence helper overlay waits");
    ok(probe(e,before,r,plan,"after_overlay_1").kind.equals("wait"),"Overlay invalidates first probe");
    ok(probe(e,before,r,plan,"after_overlay_2").kind.equals("tap"),"Two new safe probes required after overlay");
   }
   for(String mode:new String[]{"success","ignored","duplicate","blank","helper","wrong_hero","danger"}) {
    HeroInspectorEngine e=engine(sc,hero,ocr);SceneUiCnn.SceneResult initial=r;
    if(mode.equals("danger")){Map<String,List<SceneUiCnn.UiBox>> boxes=new HashMap<String,List<SceneUiCnn.UiBox>>(r.boxesByClass);boxes.put("danger_bottom_spend_btn",Arrays.asList(new SceneUiCnn.UiBox("danger_bottom_spend_btn",1f,.80f,.10f,.99f,.24f)));initial=metadata(r,.65f,false,boxes);}
    HeroInspectorEngine.PlannedAction a=probe(e,before,initial,plan,"test:first");
    ok(a!=null&&a.kind.equals("wait")&&!e.currentPartialHeroRecord().has("skills"),"First hybrid probe waits without writes");
    a=probe(e,before,initial,plan,"test:second");
    ok(a!=null,"Second hybrid probe invocation");if(mode.equals("danger")){ok(a.kind.equals("stop")&&!e.currentPartialHeroRecord().has("skills"),"Danger veto");continue;}
    ok(a.kind.equals("tap")&&a.targetLabel.contains("навыка 2")&&a.y0<.25f,"Only top-right skill, not upgrade or next hero");ok(!e.currentPartialHeroRecord().has("skills"),"No skills before confirmation");
    if(mode.equals("wrong_hero"))set(e,"curHeroNameRu","Люциус");
    for(int n=0;n<5;n++){
      Bitmap img=mode.equals("ignored")?before:mode.equals("blank")?blank:chosen;
      SceneUiCnn.SceneResult next=mode.equals("helper")?metadata(r,.65f,true,r.boxesByClass):r;
      a=step(e,img,next,mode.equals("duplicate")?"test:first":"test:fresh:"+n);
      if(!a.kind.equals("wait"))break;
      ok(!e.currentPartialHeroRecord().has("skills"),"WAIT never writes skills");
    }
    if(mode.equals("success"))ok(a.kind.equals("tap")&&a.targetLabel.contains("Характеристики")&&e.currentPartialHeroRecord().getJSONObject("skills").getJSONArray("levels").toString().equals("[5,5,5,5,1]"),"Two distinct synthetic selected descriptions advance");
    else ok(a.kind.equals("stop")&&!e.currentPartialHeroRecord().has("skills"),"Bounded stop/no skills "+mode+" "+a.decisionReason);
    ok(a.completedHeroRecord==null,"Not full hero or DB");
   }
  }
  System.out.println("PASS Khastar55: native audits + hybrid JPEG plan + synthetic selection; negatives and danger veto; no device claim");
 }
}
