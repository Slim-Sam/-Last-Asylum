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
  // 1.0.59: badges are diagnostics only. The level of the selected skill 4 comes from its
  //    own description (Lv.3/15, both scales); 13 vs 3 on badge 2 no longer matters,
  //    because skill 2 is itself selected and read before its level is accepted.
  int[] sel=EquipmentTable.readSelectedSkillLevel(gren,why=new JSONObject());
  ok(sel!=null && sel[0]==3 && sel[1]==3 && sel[2]==15,"Гренвальд selected description: "+why);
  JSONObject audit=new JSONObject(new String(Files.readAllBytes(new File(a[3]).toPath()),"UTF-8"));
  ok(audit.getJSONArray("badges").length()==4,"device badge audit fixture intact");
  System.out.println("PASS skill badge geometry (device table "+two+" two-digit / "+leftArt+" left-artwork), Lucius badges + Гренвальд description 11.12 frames");
 }
}
