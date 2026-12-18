#!/usr/bin/env python3
"""Real report prune retry on artificial interrupted/changed files; not Android."""
from pathlib import Path
import os,shutil,subprocess,tempfile
repo=Path(__file__).resolve().parents[1]
jar=Path(os.environ.get('HELPER_JSON_JAR','/tmp/helper-env/json.jar'))
if not jar.is_file():raise SystemExit('Set HELPER_JSON_JAR to org.json jar')
code='''package ru.doublejoy.asylumhelper;
import java.io.*;import java.nio.file.*;import java.util.*;import org.json.*;
class PruneRecoveryTest {
 static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}
 static void fails(DecisionReportStore s,String id,int n)throws Exception{boolean failed=false;try{s.pruneConfirmedImages(id,n,"CARD");}catch(IOException expected){failed=true;}ok(failed,"changed retained image must prevent cleanup");}
 static void test(File root,String which)throws Exception {
  ok(root.mkdir(),"fresh fixture");DecisionReportStore s=new DecisionReportStore(root);byte[] before={(byte)255,(byte)216,(byte)255,1,2},after={(byte)255,(byte)216,(byte)255,3,4},replacement={(byte)255,(byte)216,(byte)255,9,8};
  String id=s.createSession();int n=s.begin(id,before,720,1280,"seen","plan","tap","target");s.finish(id,n,"executed",after,"confirmed","verified");
  File step=new File(root,"decision_reports/"+id+"/000001"),first=new File(step,"before.jpg"),last=new File(step,"outcome/after.jpg"),marker=new File(step,"images_pruned.json");
  Files.write(marker.toPath(),new JSONObject().put("reason","expected_next_step_observed").put("expected_scene","CARD").put("created_ms",1).toString().getBytes("UTF-8"));
  if(which.equals("before")||which.equals("after")) {
   File changed=which.equals("before")?first:last;Files.write(changed.toPath(),replacement);fails(s,id,n);
   ok(Arrays.equals(Files.readAllBytes(changed.toPath()),replacement)&&first.isFile()&&last.isFile(),"no image is deleted when either is changed");
  } else if(which.equals("view")) {
   boolean refused=false;try{s.steps(id);}catch(IOException expected){refused=expected.getMessage().contains("не завершена");}ok(refused,"interrupted cleanup must not falsely advertise remaining files as pruned");
   refused=false;try{s.image(id,n,false);}catch(IOException expected){refused=expected.getMessage().contains("не завершена");}ok(refused,"image reports interrupted cleanup instead of claiming removal");
   refused=false;try{s.exportZip(id,new ByteArrayOutputStream());}catch(IOException expected){refused=true;}ok(refused&&first.isFile()&&last.isFile(),"compact export fails closed with both files intact");
  } else if(which.equals("partial")) {
   Files.delete(first.toPath());s.pruneConfirmedImages(id,n,"CARD");ok(!first.exists()&&!last.exists(),"retry removes unchanged remaining after file");s.pruneConfirmedImages(id,n,"CARD");
  } else if(which.equals("partial-after")) {
   Files.delete(last.toPath());s.pruneConfirmedImages(id,n,"CARD");ok(!first.exists()&&!last.exists(),"retry removes unchanged remaining before file");
  } else if(which.equals("intact")) {
   s.pruneConfirmedImages(id,n,"CARD");ok(!first.exists()&&!last.exists(),"retry completes when both retained files still match");
  } else throw new AssertionError("unknown case");
 }
 public static void main(String[] args)throws Exception {File base=new File(args[0]);String selected=System.getenv("PRUNE_CASE");for(String c:new String[]{"before","after","view","partial","partial-after","intact"})if(selected==null||selected.equals(c))test(new File(base,c),c);System.out.println("PASS report prune interrupted retry preserves changed files (JVM)");}
}
'''
with tempfile.TemporaryDirectory(prefix='report-prune-recovery-') as tmp:
 p=Path(tmp);f=p/'ru/doublejoy/asylumhelper/PruneRecoveryTest.java';f.parent.mkdir(parents=True);f.write_text(code)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-cp',str(jar),'-d',str(p/'classes'),str(repo/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/DecisionReportStore.java'),str(f)],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes')+os.pathsep+str(jar),'ru.doublejoy.asylumhelper.PruneRecoveryTest',str(p)],check=True)
