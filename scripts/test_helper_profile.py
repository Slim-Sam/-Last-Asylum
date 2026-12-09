#!/usr/bin/env python3
"""JVM smoke-test защиты непрошедшего чтение профиля. Требует JDK и org.json jar; не Android-тест."""
from pathlib import Path
import subprocess, sys, tempfile
repo = Path(__file__).resolve().parents[1]
if len(sys.argv)!=2: raise SystemExit('Передайте путь к org.json jar')
jar = Path(sys.argv[1]).resolve()
with tempfile.TemporaryDirectory(prefix='helper-profile-test-') as temp:
    root = Path(temp); src=root/'src'; classes=root/'classes'; classes.mkdir()
    files={
      'android/content/Context.java': '''package android.content; public abstract class Context { public Context getApplicationContext(){return this;} public abstract java.io.File getFilesDir(); public abstract android.content.res.AssetManager getAssets(); }''',
      'android/content/res/AssetManager.java': '''package android.content.res; public class AssetManager { public java.io.InputStream open(String n) throws java.io.IOException { return new java.io.ByteArrayInputStream("{\\"heroes\\":[],\\"gear\\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8)); } }''',
      'android/util/AtomicFile.java': '''package android.util; public class AtomicFile { public static boolean failNext; final java.io.File f; public AtomicFile(java.io.File f){this.f=f;} public java.io.FileInputStream openRead()throws java.io.IOException{return new java.io.FileInputStream(f);} public java.io.FileOutputStream startWrite()throws java.io.IOException{if(failNext){failNext=false;throw new java.io.IOException("injected failure");}return new java.io.FileOutputStream(f);} public void finishWrite(java.io.FileOutputStream out){try{out.close();}catch(java.io.IOException e){}} public void failWrite(java.io.FileOutputStream out){try{out.close();}catch(java.io.IOException e){}} }''',
      'ru/doublejoy/asylumhelper/ProfileTest.java': '''package ru.doublejoy.asylumhelper;
import android.content.*; import java.nio.file.*; import java.io.*;
public class ProfileTest {
 static class C extends Context {File d; C(File d){this.d=d;}public File getFilesDir(){return d;}public android.content.res.AssetManager getAssets(){return new android.content.res.AssetManager();}}
 public static void main(String[] args)throws Exception{
  File d=new File(args[0]); File f=new File(d,"profile_db.json");byte[] broken="broken profile".getBytes("UTF-8");Files.write(f.toPath(),broken);
  for(int i=0;i<2;i++){try{ProfileDb.get(new C(d));throw new AssertionError("corrupt profile accepted");}catch(IllegalStateException expected){} if(!java.util.Arrays.equals(broken,Files.readAllBytes(f.toPath())))throw new AssertionError("corrupt profile changed");}
  Files.write(f.toPath(),"{\\"heroes\\":[],\\"gear\\":[],\\"changes\\":[]}".getBytes("UTF-8"));
  ProfileDb p=ProfileDb.get(new C(d));p.addChange("test");if(!new String(Files.readAllBytes(f.toPath()),"UTF-8").contains("test"))throw new AssertionError("valid profile not saved");
  // Однозначная именованная запись допустима, но «?» и любые пересекающиеся
  // кандидаты не должны выбираться, даже когда один отпечаток ближе другого.
  java.lang.reflect.Field field=ProfileDb.class.getDeclaredField("db");field.setAccessible(true);
  org.json.JSONArray hs=((org.json.JSONObject)field.get(p)).getJSONArray("heroes");
  org.json.JSONObject named=new org.json.JSONObject().put("name","Марлена").put("avFp",new org.json.JSONArray("[10,20,30]"));
  org.json.JSONObject unknown=new org.json.JSONObject().put("name","?").put("avFp",new org.json.JSONArray("[10,20,30]"));
  hs.put(named);
  if(p.heroByFp(new int[]{10,20,30},0)!=named)throw new AssertionError("unique named hero missing");
  hs.put(unknown);
  if(p.heroByFp(new int[]{10,20,30},0)!=null)throw new AssertionError("unknown collision matched");
  hs.remove(0);
  if(p.heroByFp(new int[]{10,20,30},0)!=null)throw new AssertionError("unknown matched");
  hs.remove(0);hs.put(named);hs.put(new org.json.JSONObject().put("name","Даскал").put("avFp",new org.json.JSONArray("[11,20,30]")));
  if(p.heroByFp(new int[]{10,20,30},0)!=null)throw new AssertionError("multiple named candidates matched");
  if(p.heroByFp(new int[]{200,200,200},0)!=null)throw new AssertionError("unmatched hero selected");
  org.json.JSONObject db=(org.json.JSONObject)field.get(p);
  org.json.JSONArray gs=db.getJSONArray("gear");
  org.json.JSONObject one=new org.json.JSONObject().put("fp",new org.json.JSONArray("[10,20,30]")).put("owner","Другой герой");
  gs.put(one);
  int changes=db.getJSONArray("changes").length();
  if(p.gearByFp(new int[]{10,20,30},"Марлена")!=one)throw new AssertionError("candidate missing");
  if(db.getJSONArray("changes").length()!=changes)throw new AssertionError("fingerprint guessed transfer");
  gs.put(new org.json.JSONObject().put("fp",new org.json.JSONArray("[11,20,30]")));
  if(p.gearByFp(new int[]{10,20,30},"Марлена")!=null)throw new AssertionError("ambiguous gear matched");
  if(p.gearByFp(null,"Марлена")!=null)throw new AssertionError("null gear matched");
  org.json.JSONObject attack=new org.json.JSONObject().put("name","Марлена").put("squad","9").put("squad_observed",true).put("squad_source","hero_inspector");
  org.json.JSONObject verified=p.upsertVerifiedHeroByName("H01",1,"Марлена","UR","150","100","10","20","30","40",attack);
  if(verified.has("squad") || verified.getJSONObject("cnn_verified").has("squad"))throw new AssertionError("generic upsert injected squad");
  if(!p.updateSquadFromHeroInspection("H01","Марлена","2"))throw new AssertionError("script assignment rejected");
  p.upsertVerifiedHeroByName("H01",1,"Марлена","UR","150","100","10","20","30","40",attack);
  if(!"2".equals(verified.getString("squad")) || !"2".equals(verified.getJSONObject("cnn_verified").getString("squad")))throw new AssertionError("generic cache replaced squad");
  if(p.updateSquadFromHeroInspection("H01","Марлена",null) || p.updateSquadFromHeroInspection("H01","Марлена","12") || p.updateSquadFromHeroInspection("WRONG","Марлена","1") || p.updateSquadFromHeroInspection("H01","Другой","1"))throw new AssertionError("invalid observation accepted");
  if(!"2".equals(verified.getString("squad")))throw new AssertionError("unknown cleared assignment");
  if(!p.updateSquadFromHeroInspection("H01","Марлена",""))throw new AssertionError("confirmed absence rejected");
  if(!"".equals(verified.getString("squad")))throw new AssertionError("confirmed absence not saved");
  org.json.JSONObject read=new org.json.JSONObject().put("status","assigned").put("value","2").put("reason","single_glyph_separated");
  verified.put("squad","2");verified.remove("squad_source");verified.getJSONObject("cnn_verified").put("squad","2").remove("squad_source");
  if(!p.updateSquadFromHeroInspection("H01","Марлена","2",read))throw new AssertionError("unchanged old2 not confirmed");
  if(!"hero_inspector".equals(verified.optString("squad_source")) || !"hero_inspector".equals(verified.getJSONObject("cnn_verified").optString("squad_source")))throw new AssertionError("same-value2 lacks source");
  if(!"applied".equals(verified.getJSONObject("squad_observation").optString("write_status")))throw new AssertionError("write outcome absent");
  org.json.JSONObject unknownRead=new org.json.JSONObject().put("status","unknown").put("reason","glyph_ambiguous");
  if(p.updateSquadFromHeroInspection("H01","Марлена",null,unknownRead))throw new AssertionError("unknown marked applied");
  if(!"2".equals(verified.optString("squad")) || !"hero_inspector".equals(verified.optString("squad_source")) || !"kept_unknown".equals(verified.getJSONObject("squad_observation").optString("write_status")))throw new AssertionError("unknown must keep known assignment with diagnostic");
  if(!p.updateSquadFromHeroInspection("H01","Марлена","4",read) || !"4".equals(verified.optString("squad")))throw new AssertionError("fourth squad rejected");
  for(String invalid:new String[]{"0","5","6","7","8","9","-1","1.0"," 2","12"}) {
    if(p.updateSquadFromHeroInspection("H01","Марлена",invalid,read) || !"4".equals(verified.optString("squad")))throw new AssertionError("invalid squad changed assignment: "+invalid);
  }
  p.updateSquadFromHeroInspection("H01","Марлена","3",read);
  java.lang.reflect.Field singleton=ProfileDb.class.getDeclaredField("instance");singleton.setAccessible(true);singleton.set(null,null);
  p=ProfileDb.get(new C(d));
  org.json.JSONArray summary=p.cnnVerifiedSummary();
  boolean found=false;for(int i=0;i<summary.length();i++){org.json.JSONObject row=summary.getJSONObject(i);if("Марлена".equals(row.optString("name"))){found=true;if(!"3".equals(row.optString("squad")))throw new AssertionError("reload changed assignment");}}
  if(!found)throw new AssertionError("assignment not exported");
  org.json.JSONArray rootSummary=p.heroSummary();boolean rootFound=false;
  for(int i=0;i<rootSummary.length();i++){org.json.JSONObject row=rootSummary.getJSONObject(i);if("Марлена".equals(row.optString("name"))){rootFound=true;if(!"hero_inspector".equals(row.optString("squad_source")) || !row.has("squad_observation"))throw new AssertionError("root provenance/diagnostic not exported");}}
  if(!rootFound)throw new AssertionError("root hero missing");
  hs=((org.json.JSONObject)field.get(p)).getJSONArray("heroes");
  // Historical snapshots must not enter UI, even on an upgraded installation.
  org.json.JSONObject legacy=new org.json.JSONObject().put("name","Исторический").put("seed",true).put("power","123456").put("atk","9999").put("awaken","Lv.21");
  hs.put(legacy);
  org.json.JSONObject partial=new org.json.JSONObject().put("name","Частичный").put("power","123456").put("atk","9999").put("level","150").put("rarity","UR").put("awaken","Lv.21")
    .put("cnn_verified",new org.json.JSONObject().put("bm","654321").put("inspection_complete",false));
  hs.put(partial);
  hs.put(new org.json.JSONObject().put("name","ПустойCNN").put("cnn_verified",new org.json.JSONObject()));
  org.json.JSONObject assignedOnly=new org.json.JSONObject().put("name","Назначение").put("squad","4").put("squad_source","hero_inspector").put("power","111111");
  hs.put(assignedOnly);
  String beforeUi=((org.json.JSONObject)field.get(p)).toString();
  org.json.JSONObject ui=p.verifiedHeroesUiJson();
  boolean foundPartial=false,foundAssigned=false;
  org.json.JSONArray uiHeroes=ui.getJSONArray("heroes");
  int observedCount=0;
  for(int i=0;i<uiHeroes.length();i++) {
    org.json.JSONObject row=uiHeroes.getJSONObject(i);String n=row.optString("name");
    if("Исторический".equals(n)||"ПустойCNN".equals(n))throw new AssertionError("historical/empty record displayed");
    if(row.optBoolean("cnn_inspected"))observedCount++;
    if("Частичный".equals(n)) {
      foundPartial=true;
      if(!"654321".equals(row.optString("bm"))||row.optBoolean("inspection_complete"))throw new AssertionError("partial observation lost");
      for(String key:new String[]{"attack","health","defense","leadership","level","rarity","awaken"})if(!row.optString(key).isEmpty())throw new AssertionError("seed field leaked: "+key);
    }
    if("Назначение".equals(n)) {
      foundAssigned=true;
      if(!"4".equals(row.optString("squad"))||!row.optString("bm").isEmpty()||row.optBoolean("cnn_inspected"))throw new AssertionError("assignment-only provenance lost");
    }
  }
  if(!foundPartial||!foundAssigned||ui.getInt("cnn_count")!=observedCount||ui.getInt("total_count")!=uiHeroes.length())throw new AssertionError("observation counts wrong");
  if(!beforeUi.equals(((org.json.JSONObject)field.get(p)).toString()))throw new AssertionError("UI mutated saved data");
  org.json.JSONObject newUnknown=p.newHero(new int[]{70,80,90},3,"123456","1","2","3","4");
  if(newUnknown==legacy||!"?".equals(newUnknown.optString("name"))||!legacy.optBoolean("seed"))throw new AssertionError("identity inferred from historical power");
  if(!"4".equals(assignedOnly.optString("squad")))throw new AssertionError("assignment overwritten");
  // A failed write MUST NOT be returned as a successfully saved hero.
  byte[] onDisk=Files.readAllBytes(f.toPath());android.util.AtomicFile.failNext=true;
  try{p.upsertVerifiedHeroByName("H01",1,"Марлена","UR","150","100","10","20","30","40",attack);throw new AssertionError("failed hero save reported success");}
  catch(IllegalStateException expected){}
  if(!java.util.Arrays.equals(onDisk,Files.readAllBytes(f.toPath())))throw new AssertionError("failed hero save changed on-disk profile");
  // New installation must work without opening any seed asset.
  singleton.set(null,null);File fresh=new File(d,"fresh");fresh.mkdir();
  ProfileDb empty=ProfileDb.get(new C(fresh));
  if(empty.heroCount()!=0||empty.verifiedHeroesUiJson().getInt("total_count")!=0)throw new AssertionError("new profile prepopulated");
  System.out.println("OK empty installation; legacy snapshots hidden, partial fields never filled from seed; UI read-only; assignments preserved");
  System.out.println("OK unreadable profile kept; valid profile saved; uncertain hero and gear fingerprints rejected; no inferred transfer (JVM stubs)");
 }
}'''
    }
    for name,text in files.items():
        p=src/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(text,encoding='utf8')
    subprocess.run(['javac','-encoding','UTF-8','-cp',str(jar),'-d',str(classes),*[str(x) for x in src.rglob('*.java')],str(repo/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/ProfileDb.java')],check=True)
    subprocess.run(['java','-cp',f'{classes}:{jar}','ru.doublejoy.asylumhelper.ProfileTest',str(root)],check=True)
