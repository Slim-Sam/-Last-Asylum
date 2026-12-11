package ru.doublejoy.asylumhelper;
import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.nio.file.*;
import org.json.*;

/** 11.12 Гренвальд stop: one-digit labels with left artwork vs. permissive two-digit guesses. */
public class SkillGeometry57Test {
 static void ok(boolean v,String m){if(!v)throw new AssertionError(m);}
 static Bitmap load(File f)throws Exception {try(DataInputStream in=new DataInputStream(new FileInputStream(f))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
 public static void main(String[] a)throws Exception {
  File dir=new File(a[1]);
  // 1) Device geometry: the veto never fires on a real two-digit badge; one-digit
  //    left-artwork labels all end at the one-digit edge.
  JSONObject table=new JSONObject(new String(Files.readAllBytes(new File(a[2]).toPath()),"UTF-8"));
  JSONArray rows=table.getJSONArray("rows");int two=0,leftArt=0;
  for(int i=0;i<rows.length();i++){JSONArray r=rows.getJSONArray(i);
   int strict=r.isNull(0)?-1:r.getInt(0);boolean single=r.getBoolean(3),art=r.getBoolean(4);float right=(float)r.getDouble(6);
   if(strict>=10){two++;ok(!EquipmentTable.twoDigitTemplateContradictsGeometry(single,right,strict),"real two-digit badge vetoed: "+r);}
   if(art && strict>=1 && strict<=9){leftArt++;ok(right<=EquipmentTable.SINGLE_DIGIT_RIGHT_EDGE,"one-digit left-artwork label beyond edge: "+r);}
  }
  ok(two>=40 && leftArt>=4,"fixture covers real two-digit and left-artwork badges: "+two+"/"+leftArt);
  ok(EquipmentTable.twoDigitTemplateContradictsGeometry(false,.7176f,13),"Гренвальд device geometry: 13 at right=.7176 is not two digits");
  ok(!EquipmentTable.twoDigitTemplateContradictsGeometry(false,.764f,11),"narrowest real 11 kept");
  ok(!EquipmentTable.twoDigitTemplateContradictsGeometry(true,.7176f,13) && !EquipmentTable.twoDigitTemplateContradictsGeometry(false,.70f,9),"only wide-layout two-digit templates");

  Context context=new Context(new File(a[0]));RuTextOcrCnn ocr=RuTextOcrCnn.get(context);
  // 2) Real 11.12 Lucius frame: two-digit badges unaffected; diagnostics name the outcome.
  Bitmap lucius=load(new File(dir,"lucius.raw"));
  JSONObject why=new JSONObject();
  String key=EquipmentTable.strictSkillEvidenceKey(lucius,ocr,"Люциус",why);
  ok("0:11/30:11:11:11:11".equals(key),"Lucius strict key: "+key+" "+why);
  ok("positive".equals(why.optString("reason")) && why.getJSONObject("ordinary_reading").getJSONArray("levels").toString().equals("[11,11,11,11,1]"),"Lucius diagnostic: "+why);
  // 3) Real 11.12 Гренвальд report JPEG (NOT native RGB): a rejected strict read is
  //    reported exactly, nothing is guessed, and the fallback targets only badge 2.
  Bitmap gren=load(new File(dir,"gren.raw"));
  why=new JSONObject();
  ok(EquipmentTable.strictSkillEvidenceKey(gren,ocr,"Гренвальд",why)==null && "native_scale_unconfirmed".equals(why.optString("reason")),"Гренвальд JPEG reason: "+why);
  JSONObject plan=EquipmentTable.planSkillDescriptionFallback(gren,ocr,"Гренвальд",false);
  ok(plan!=null && plan.getInt("slot")==1 && plan.getJSONArray("levels").toString().equals("[3,0,3,3,0]"),"fallback only for unconfirmed badge 2: "+plan);
  // 4) Reader conflict with every badge strictly readable (device audit 11.12): the
  //    disputed badge becomes the ONLY tap target; nothing else qualifies.
  JSONObject audit=new JSONObject(new String(Files.readAllBytes(new File(a[3]).toPath()),"UTF-8"));
  ok(EquipmentTable.ambiguousSkillTarget(audit)==-1,"device audit has no unreadable badge (why it never tapped)");
  JSONObject ord=new JSONObject().put("max_level",15).put("levels",new JSONArray("[3,13,3,3,0]"));
  ok(EquipmentTable.conflictSkillTarget(audit,ord)==1,"ordinary 13 vs strict 3 -> tap badge 2");
  ok(EquipmentTable.conflictSkillTarget(audit,new JSONObject(ord.toString()).put("levels",new JSONArray("[3,3,3,3,0]")))==-1,"agreement -> no tap");
  ok(EquipmentTable.conflictSkillTarget(audit,new JSONObject(ord.toString()).put("levels",new JSONArray("[3,13,4,3,0]")))==-1,"two conflicts -> no guess");
  ok(EquipmentTable.conflictSkillTarget(audit,new JSONObject(ord.toString()).put("max_level",25))==-1,"different cap -> no tap");
  ok(EquipmentTable.conflictSkillTarget(audit,new JSONObject(ord.toString()).put("levels",new JSONArray("[3,16,3,3,0]")))==-1,"ordinary above cap is not a witness");
  ok(EquipmentTable.conflictSkillTarget(audit,null)==-1,"ordinary missing -> unknown badge, no tap");
  JSONObject split=new JSONObject(audit.toString()).put("width360_key","3:3/15:3:4:3:3");
  ok(EquipmentTable.conflictSkillTarget(split,ord)==-1,"strict scales disagree -> no conflict target");
  JSONObject wrongSel=new JSONObject(audit.toString()).put("description_level",4);
  ok(EquipmentTable.conflictSkillTarget(wrongSel,ord)==-1,"selected badge must equal description");
  // Hybrid (device audit + report-JPEG pixels; NOT native RGB): the plan taps badge 2,
  // zeroes its disputed level and records both readings.
  JSONObject hp=EquipmentTable.planSkillDescriptionFallbackFromAudit(gren,ocr,"Гренвальд",false,audit);
  ok(hp!=null && hp.getInt("slot")==1 && hp.getJSONArray("levels").toString().equals("[3,0,3,3,0]")
     && hp.getJSONObject("reader_conflict").getInt("ordinary")==13 && hp.getJSONObject("reader_conflict").getInt("strict")==3
     && !hp.has("short_level_witness") && hp.optBoolean("requires_two_frame_probe"),"conflict plan: "+hp);
  System.out.println("PASS skill badge geometry (device table "+two+" two-digit / "+leftArt+" left-artwork), Lucius + Гренвальд 11.12 frames");
 }
}
