package ru.doublejoy.asylumhelper;
import java.io.File;
import java.nio.file.Files;
import org.json.*;
public class ChartRejectedDiagnosticsTest {
 static void ok(boolean v,String m){if(!v)throw new AssertionError(m);}
 static JSONObject section(JSONArray m,String title){for(int i=0;i<m.length();i++)if(title.equals(m.optJSONObject(i).optString("title")))return m.optJSONObject(i);return null;}
 public static void main(String[] a)throws Exception {
  String raw=new String(Files.readAllBytes(new File(a[0]).toPath()),"UTF-8");
  String cls=HeroInspectorEngine.heroClassGenitiveRu("Гренвальд");
  JSONArray m=HeroInspectorEngine.mergeChartSectionPagesForClass(new JSONArray(raw),true,cls);
  int pct=0;
  for(int i=0;i<m.length();i++){JSONObject s=m.getJSONObject(i);if(!s.optBoolean("is_percent"))continue;pct++;
   ok(s.optBoolean("verified") && !s.has("rejected_rows") && s.getJSONArray("rows").length()>0,"real 1.0.57 pages: verified "+s);}
  ok(m.length()==25 && pct==21,"25 sections / 21 percent: "+m.length()+"/"+pct);
  JSONObject last=section(m,"Получаемый героем энерг. урон ↓");
  ok(last!=null && "30.0%".equals(last.optString("total")) && last.getJSONArray("rows").toString().contains("Бонус технологий"),"last section rows kept: "+last);
  // Drop the very last row (as if cut by the dialog edge): the section must be refused,
  // shown without rows, and keep exactly what was read for diagnosis.
  // The last section is visible on the last two pages (overlap); remove its final row from both.
  JSONArray pages=new JSONArray(raw);
  for(int k=pages.length()-2;k<pages.length();k++){JSONArray end=pages.getJSONArray(k);
   ok("row".equals(end.getJSONObject(end.length()-1).getString("kind")),"page ends with a row");
   end.remove(end.length()-1);}
  JSONArray cut=HeroInspectorEngine.mergeChartSectionPagesForClass(pages,true,cls);
  JSONObject s=section(cut,"Получаемый героем энерг. урон ↓");
  ok(s!=null && !s.optBoolean("verified",true) && s.getJSONArray("rows").length()==0,"cut section unverified, no rows shown: "+s);
  ok("row_count_1_of_2".equals(s.optString("rejected_reason")) && s.getJSONArray("rejected_rows").length()==1
     && "30.0%".equals(s.getJSONArray("rejected_rows").getJSONObject(0).optString("value")),"diagnostic kept: "+s);
  System.out.println("PASS chart rejected-section diagnostics (Гренвальд 11.12 pages: 21/21 verified; cut row -> "+s.optString("rejected_reason")+")");
 }
}
