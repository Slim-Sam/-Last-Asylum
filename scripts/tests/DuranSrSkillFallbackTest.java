package ru.doublejoy.asylumhelper;
import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.*;
import org.json.*;

public class DuranSrSkillFallbackTest {
 static void ok(boolean v,String msg){if(!v)throw new AssertionError(msg);}
 static void set(Object o,String key,Object value)throws Exception {Field f=o.getClass().getDeclaredField(key);f.setAccessible(true);f.set(o,value);}
 static HeroInspectorEngine.PlannedAction probe(HeroInspectorEngine e,Bitmap bm,SceneUiCnn.SceneResult sr,JSONObject plan,String source)throws Exception {
  set(e,"skillFrameSource",source);Method m=HeroInspectorEngine.class.getDeclaredMethod("confirmAmbiguousSkillPlan",Bitmap.class,SceneUiCnn.SceneResult.class,String.class,JSONObject.class);m.setAccessible(true);
  return (HeroInspectorEngine.PlannedAction)m.invoke(e,bm,sr,"fixture",plan);
 }
 static HeroInspectorEngine.PlannedAction step(HeroInspectorEngine e,Bitmap bm,SceneUiCnn.SceneResult sr,String source)throws Exception {
  Method m=HeroInspectorEngine.class.getDeclaredMethod("stepAnalyzed",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);m.setAccessible(true);
  return (HeroInspectorEngine.PlannedAction)m.invoke(e,bm,sr,source);
 }
 static Bitmap load(File f)throws Exception {try(DataInputStream in=new DataInputStream(new FileInputStream(f))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
 public static void main(String[] args)throws Exception {
  Context context=new Context(new File(args[0]));RuTextOcrCnn ocr=RuTextOcrCnn.get(context);File dir=new File(args[1]);
  Bitmap before=load(new File(dir,"start.raw")),chosen=load(new File(dir,"chosen.raw")),blank=load(new File(dir,"blank.raw"));
  ok(EquipmentTable.readHeroSkillsTab(before,ocr,false,"Дюран")==null,"Ordinary reader rejects JPEG third badge");
  JSONObject plan=EquipmentTable.planSkillDescriptionFallback(before,ocr,"Дюран",false);
  ok(plan!=null && plan.optInt("slot",-1)==2 && plan.optBoolean("sr_layout") && plan.optBoolean("requires_two_frame_probe"),"SR third combat slot selected: "+plan);
  ok(plan.getJSONArray("levels").toString().equals("[2,2,0,0,1]"),"No inferred target and no fourth combat slot: "+plan);
  ok(plan.getDouble("tap_x")<.3 && plan.getDouble("tap_y")<.4,"Tap combat icon, not support or upgrade");
  Bitmap second=load(new File(dir,"start2.raw"));
  ok(EquipmentTable.readHeroSkillsTab(second,ocr,false,"Дюран")==null,"Second real stop frame: ordinary reader still rejects third badge");
  JSONObject plan2=EquipmentTable.planSkillDescriptionFallback(second,ocr,"Дюран",false);
  ok(plan2!=null && plan2.toString().equals(plan.toString()),"Second real stop frame takes the same fallback plan: "+plan2);
  ok(EquipmentTable.readSelectedSkillDescription(before,ocr,"Дюран",false,plan)==null,"Ignored tap");
  ok(EquipmentTable.readSelectedSkillDescription(blank,ocr,"Дюран",false,plan)==null,"Missing description");
  ok(EquipmentTable.readSelectedSkillDescription(chosen,ocr,"Робин",false,plan)==null,"Plan bound to observed hero");
  JSONObject result=EquipmentTable.readSelectedSkillDescription(chosen,ocr,"Дюран",false,plan);
  System.out.println("Synthetic selected frame result: "+result);
  ok(result!=null && result.getJSONArray("levels").toString().equals("[2,2,2,0,1]"),"Synthetic SR response confirms selected description");
  JSONObject bad=new JSONObject(plan.toString());bad.put("slot",3);
  ok(EquipmentTable.readSelectedSkillDescription(chosen,ocr,"Дюран",false,bad)==null,"Cannot treat support as combat");
  bad=new JSONObject(plan.toString());bad.getJSONArray("levels").put(3,1);
  ok(EquipmentTable.readSelectedSkillDescription(chosen,ocr,"Дюран",false,bad)==null,"SR logical slot four remains zero");
  bad=new JSONObject(plan.toString());bad.put("max_level",25);
  ok(EquipmentTable.readSelectedSkillDescription(chosen,ocr,"Дюран",false,bad)==null,"Contradictory cap rejected");
  bad=new JSONObject(plan.toString());bad.put("slot5_unlocked",false);
  ok(EquipmentTable.readSelectedSkillDescription(chosen,ocr,"Дюран",false,bad)==null,"Contradictory support state rejected");
  for(String hero:new String[]{"SR","Дюран","Робин","Уильям","Кафа","H19","H25","H26","H29"})
   ok(EquipmentTable.planSkillDescriptionFallback(before,ocr,hero,false)!=null,"All recognized SR identities "+hero);
  ok(EquipmentTable.logicalSelectedSkill(3,true)==4 && EquipmentTable.logicalSelectedSkill(3,false)==3 && EquipmentTable.logicalSelectedSkill(2,true)==2,"SR physical support maps to logical slot 5 only");
  JSONObject complete=new JSONObject().put("rarity","SR").put("skills",result);
  ok(ProfileDb.hasCompleteSkills(complete),"Valid SR skills accepted");
  JSONObject invalid=new JSONObject(complete.toString());invalid.getJSONObject("skills").getJSONArray("levels").put(3,1);
  ok(!ProfileDb.hasCompleteSkills(invalid),"SR fourth combat slot cannot be invented");
  invalid=new JSONObject(complete.toString());invalid.getJSONObject("skills").getJSONArray("stars").put(3,1);
  ok(!ProfileDb.hasCompleteSkills(invalid),"SR fourth combat stars cannot be invented");
  for(String rarity:new String[]{"SR","SSR","UR"}) {
   invalid=new JSONObject().put("rarity",rarity).put("skills",new JSONObject(result.toString()));
   if(!rarity.equals("SR"))invalid.getJSONObject("skills").getJSONArray("levels").put(3,1);
   invalid.getJSONObject("skills").getJSONArray("levels").put(0,31);
   ok(!ProfileDb.hasCompleteSkills(invalid),"Combat level cannot exceed observed cap "+rarity);
  }
  JSONObject audit=EquipmentTable.skillReadAudit(before,ocr,"Дюран");
  ok(audit.getJSONArray("badges").getJSONObject(2).optInt("normal_value")==-1 && audit.getJSONArray("badges").getJSONObject(2).optInt("strict_value")==2,"Report distinguishes normal and diagnostic reader");
  ok(audit.getJSONArray("badges").getJSONObject(3).optString("role").equals("support"),"Report labels physical support");
  SceneUiCnn sc=SceneUiCnn.get(context);HeroIdCnn hero=HeroIdCnn.get(context);
  SceneUiCnn.SceneResult actual=sc.analyze(before);
  SceneUiCnn.SceneResult sr=new SceneUiCnn.SceneResult(actual.sceneIdx,"HERO_CARD_SKILL",.99f,actual.runnerUpConfidence,actual.sceneProbs,new float[actual.flagProbs.length],false,false,actual.boxesByClass,null,false);
  HeroInspectorEngine tapGuard=new HeroInspectorEngine(sc,hero,ocr,null,null);
  Method safe=HeroInspectorEngine.class.getDeclaredMethod("safeTap",SceneUiCnn.SceneResult.class,float.class,float.class,String.class,String.class,String.class);safe.setAccessible(true);
  for(float x:new float[]{Float.NaN,Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY}) {
   HeroInspectorEngine.PlannedAction action=(HeroInspectorEngine.PlannedAction)safe.invoke(tapGuard,sr,x,.3f,"fixture","test","test");
   ok(action.kind.equals("stop"),"Non-finite x must never authorize a tap");
   action=(HeroInspectorEngine.PlannedAction)safe.invoke(tapGuard,sr,.3f,x,"fixture","test","test");
   ok(action.kind.equals("stop"),"Non-finite y must never authorize a tap");
  }
  for(String mode:new String[]{"success","duplicate","ignored","wrong_hero"}) {
   HeroInspectorEngine e=new HeroInspectorEngine(sc,hero,ocr,null,null);
   set(e,"enteredThroughRoster",true);set(e,"curHeroNameRu","Дюран");set(e,"curHeroCode","H25");set(e,"curHeroRarity","SR");set(e,"subPhase",HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);set(e,"pendingHeroTab",2);
   JSONObject sums=new JSONObject();for(String k:new String[]{"attack","health","defense","leadership"})sums.put(k,new JSONObject().put("total",100).put("bonus_sum",100));
   set(e,"curHeroObs",new JSONObject().put("stat_popups",sums).put("rarity","SR"));
   HeroInspectorEngine.PlannedAction a=probe(e,before,sr,plan,"before1");ok(a!=null && a.kind.equals("wait"),"first probe "+mode);
   a=probe(e,before,sr,plan,"before2");ok(a!=null && a.kind.equals("tap") && a.targetLabel.contains("навыка 3"),"second probe taps SR combat 3 "+mode);
   if(mode.equals("wrong_hero"))set(e,"curHeroNameRu","Робин");
   for(int n=0;n<5;n++) {
    a=step(e,mode.equals("ignored")?before:chosen,sr,mode.equals("duplicate")?"before1":"after"+n);
    if(!a.kind.equals("wait"))break;
    ok(!e.currentPartialHeroRecord().has("skills"),"No write while waiting");
   }
   if(mode.equals("success"))ok(a.kind.equals("tap") && e.currentPartialHeroRecord().getJSONObject("skills").getJSONArray("levels").toString().equals("[2,2,2,0,1]"),"Two synthetic fresh frames accepted");
   else ok(a.kind.equals("stop") && !e.currentPartialHeroRecord().has("skills"),"Fails closed "+mode);
  }
  for(String rarity:new String[]{"SR","SSR","UR"}) {
   HeroInspectorEngine e=new HeroInspectorEngine(sc,hero,ocr,null,null);
   JSONObject old=new JSONObject().put("skills",new JSONObject().put("old",true)).put("skill_reader_revision",5).put("inspection_complete",true);
   set(e,"curHeroNameRu","SR".equals(rarity)?"Дюран":("SSR".equals(rarity)?"Хастар":"Марлена"));set(e,"curHeroRarity",rarity);set(e,"curHeroObs",old);
   Method record=HeroInspectorEngine.class.getDeclaredMethod("recordHeroSkillsTab",Bitmap.class,boolean.class);record.setAccessible(true);
   record.invoke(e,new Bitmap(720,1560,new int[720*1560]),false);
   ok(!old.has("skills") && !old.optBoolean("inspection_complete",true),"Unreadable current image cannot retain old skills "+rarity);
  }
  System.out.println("PASS Duran: JPEG replay and synthetic selected frame, not device execution");
 }
}
