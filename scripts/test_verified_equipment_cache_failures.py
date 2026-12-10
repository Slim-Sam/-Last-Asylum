#!/usr/bin/env python3
"""Real verified equipment cache, JVM storage-failure tests; no Android/device."""
from pathlib import Path
import ast, os, shutil, subprocess, tempfile
ROOT = Path(__file__).resolve().parents[1]
jar=Path(os.environ.get('HELPER_JSON_JAR','/tmp/helper-env/json.jar'))
if not jar.is_file(): raise SystemExit('Set HELPER_JSON_JAR to org.json jar')
files={
'ru/doublejoy/asylumhelper/VerifiedCacheFailureTest.java': '''package ru.doublejoy.asylumhelper;
import java.io.*;import java.nio.file.*;import org.json.*;
class VerifiedCacheFailureTest {
 static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}static float[] sig(int i){float[] x=new float[48];x[i]=1;return x;}
 static JSONObject detail(String slot,int lv){EquipmentTable.EquipEntry item=EquipmentTable.lookup(slot,"SSR",lv,0,0);ok(item!=null,"table fixture");return item.toSlotJson(Integer.toString(lv),"dialog_table_verified");}
 static void obstruct(File root)throws Exception {File target=new File(root,"verified_equipment_cache.json");Files.move(target.toPath(),new File(root,"backup.json").toPath());ok(target.mkdir(),"obstruct rename");}
 static void restore(File root)throws Exception {File target=new File(root,"verified_equipment_cache.json");ok(target.delete(),"remove empty obstruction");Files.move(new File(root,"backup.json").toPath(),target.toPath());}
 public static void main(String[] a)throws Exception {File root=new File(a[0]);ok(root.mkdir(),"temp dir");VerifiedEquipmentCache cache=new VerifiedEquipmentCache(root);
  cache.putVerifiedSlot("hero","tl",sig(0),"10","old",detail("tl",10),true,true,true);
  ok(cache.maySkipSlot("hero","tl",sig(0),"10"),"old valid entry");obstruct(root);
  boolean failed=false;try{cache.putVerifiedSlot("hero","tl",sig(1),"11","new",detail("tl",11),true,true,true);}catch(IOException ex){failed=true;}
  ok(failed,"forced storage failure");ok(!cache.maySkipSlot("hero","tl",sig(1),"11"),"failed write must not authorize unsaved slot");
  ok(cache.maySkipSlot("hero","tl",sig(0),"10"),"failed write must preserve previous in-memory slot");restore(root);
  cache.putVerifiedSlot("hero","br",sig(2),"12","other",detail("br",12),true,true,true);
  VerifiedEquipmentCache reopened=new VerifiedEquipmentCache(root);
  ok(reopened.maySkipSlot("hero","tl",sig(0),"10") && !reopened.maySkipSlot("hero","tl",sig(1),"11"),"later success must not publish failed slot");
  boolean[] equipped=new boolean[4];float[][] sigs={sig(0),sig(0),sig(0),sig(0)};String[] levels={"","","",""};
  cache.putVerifiedHero("hero","100","1",equipped,sigs,levels,false,null,new JSONObject().put("tag","old"));obstruct(root);
  failed=false;try{cache.putVerifiedHero("hero","200","1",equipped,sigs,levels,false,null,new JSONObject().put("tag","new"));}catch(IOException ex){failed=true;}
  ok(failed,"forced hero storage failure");ok("old".equals(cache.getVerifiedHeroSnapshot("hero").optString("tag")),"failed hero write must keep old snapshot");
  ok(!cache.maySkipHero("hero","200",equipped,sigs,levels,false,null),"failed hero write must not authorize unsaved hero");
  restore(root);cache.putVerifiedSlot("hero","tr",sig(3),"13","other",detail("tr",13),true,true,true);
  reopened=new VerifiedEquipmentCache(root);ok("old".equals(reopened.getVerifiedHeroSnapshot("hero").optString("tag")),"later success must not publish failed hero");
  System.out.println("PASS equipment cache storage failures preserve committed memory and disk");
 }
}'''
}
wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java','android/util/AtomicFile.java'}
for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
 if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr=='write_text' and n.args:
  d=n.func.value
  if isinstance(d,ast.BinOp) and isinstance(d.right,ast.Constant) and d.right.value in wanted:files[d.right.value]=ast.literal_eval(n.args[0])
assert wanted.issubset(files)
with tempfile.TemporaryDirectory(prefix='verified-cache-failures-') as tmp:
 p=Path(tmp)
 for name,content in files.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(content)
 javac=shutil.which('javac');java=shutil.which('java')
 if not javac or not java:raise SystemExit('JDK required')
 subprocess.run([javac,'-encoding','UTF-8','-cp',str(jar),'-d',str(p/'classes'),*map(str,p.rglob('*.java')),*[str(ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]],check=True)
 subprocess.run([java,'-cp',f'{p/"classes"}:{jar}','ru.doublejoy.asylumhelper.VerifiedCacheFailureTest',str(p/'cache')],check=True)
