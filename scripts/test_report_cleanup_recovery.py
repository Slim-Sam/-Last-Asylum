#!/usr/bin/env python3
"""Actual report cleanup with artificial interrupted/changed trees, not Android."""
from pathlib import Path
import os,shutil,subprocess,tempfile
repo=Path(__file__).resolve().parents[1]
jar=Path(os.environ.get('HELPER_JSON_JAR','/tmp/helper-env/json.jar'))
if not jar.is_file(): raise SystemExit('Set HELPER_JSON_JAR to org.json jar')
code='''package ru.doublejoy.asylumhelper;
import java.io.*;import java.nio.file.*;import java.util.*;import org.json.*;
class RecoveryTest {
 static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}
 static File stage(File root,String id,String fingerprint){return new File(new File(root,"decision_reports"),".uploaded-"+id+"_"+fingerprint);}
 public static void main(String[] args)throws Exception {
  File base=new File(args[0]);DecisionReportStore store=new DecisionReportStore(base);
  String id=store.createSession();DecisionReportStore.UploadSnapshot snap=store.uploadSnapshot(id);File old=new File(base,"decision_reports/"+id),tmp=stage(base,id,snap.fingerprint);
  ok(old.renameTo(tmp),"stage report");File evidence=new File(tmp,"late.bin");Files.write(evidence.toPath(),new byte[]{9,8,7});
  store.finishUploadedCleanup();File restored=new File(old,"late.bin");
  ok((evidence.isFile()&&Arrays.equals(Files.readAllBytes(evidence.toPath()),new byte[]{9,8,7}))||(restored.isFile()&&Arrays.equals(Files.readAllBytes(restored.toPath()),new byte[]{9,8,7})),"changed staged report evidence must not be silently deleted");
  ok(!tmp.exists()&&store.pendingCleanupCount()==0&&store.uploadableSessions().contains(id),"readable changed stage returns to pending report list");
  DecisionReportStore.UploadSnapshot changed=store.uploadSnapshot(id);ok(!changed.fingerprint.equals(snap.fingerprint),"changed report obtains independent fingerprint");
  JSONObject priorAck=new JSONObject();for(int n=1;n<=snap.parts;n++)priorAck.put(snap.receipt(n),new String(new char[64]).replace('\0','a'));
  ok(!store.removeUploaded(changed,priorAck)&&restored.exists(),"old acknowledgements cannot delete changed evidence");
  byte[] zipped=store.uploadPart(changed,1);boolean inZip=false;try(java.util.zip.ZipInputStream zin=new java.util.zip.ZipInputStream(new ByteArrayInputStream(zipped))){java.util.zip.ZipEntry e;while((e=zin.getNextEntry())!=null)if(e.getName().equals("raw/late.bin")){ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[128];int n;while((n=zin.read(buf))!=-1)out.write(buf,0,n);inZip=Arrays.equals(out.toByteArray(),new byte[]{9,8,7});}}ok(inZip,"recovered new bytes are included in next raw archive");
  String unacked=store.createSession();DecisionReportStore.UploadSnapshot unackedSnap=store.uploadSnapshot(unacked);File unackedDir=new File(base,"decision_reports/"+unacked),unackedStage=stage(base,unacked,unackedSnap.fingerprint);
  ok(unackedDir.renameTo(unackedStage),"stage report without durable acknowledgements");ok(store.pendingCleanupCount()==1&&store.finishUploadedCleanup()==0&&unackedDir.isDirectory(),"no-ack stage restored without deletion");ok(!store.removeUploaded(unackedSnap,new JSONObject())&&unackedDir.exists(),"restored no-ack report remains pending");
  String partial=store.createSession();DecisionReportStore.UploadSnapshot partialSnap=store.uploadSnapshot(partial);File partialDir=new File(base,"decision_reports/"+partial),partialStage=stage(base,partial,partialSnap.fingerprint);ok(partialDir.renameTo(partialStage),"stage partial report");Files.delete(new File(partialStage,"session.json").toPath());File fragment=new File(partialStage,"remaining.bin");Files.write(fragment.toPath(),new byte[]{5,4,3});
  ok(store.finishUploadedCleanup()==1&&store.pendingCleanupCount()==1&&Arrays.equals(Files.readAllBytes(fragment.toPath()),new byte[]{5,4,3}),"partial stage without metadata remains visible and intact");
  String conflict=store.createSession();DecisionReportStore.UploadSnapshot conflictSnap=store.uploadSnapshot(conflict);File conflictDir=new File(base,"decision_reports/"+conflict),conflictStage=stage(base,conflict,conflictSnap.fingerprint);ok(conflictDir.renameTo(conflictStage),"stage conflicting report");ok(conflictDir.mkdir(),"create colliding current report directory");File occupant=new File(conflictDir,"keep.bin");Files.write(occupant.toPath(),new byte[]{2,1});
  ok(store.finishUploadedCleanup()==2&&store.pendingCleanupCount()==2&&occupant.isFile()&&new File(conflictStage,"session.json").isFile(),"name conflict preserves both report trees");
  File unknown=new File(base,"decision_reports/.uploaded-not-a-valid-stage");Files.write(unknown.toPath(),new byte[]{7});ok(store.finishUploadedCleanup()==3&&store.pendingCleanupCount()==3&&unknown.isFile(),"unknown cleanup entry is visible and retained");
  System.out.println("PASS staged report recovery");
 }
}
'''
with tempfile.TemporaryDirectory(prefix='report-cleanup-recovery-') as tmp:
 p=Path(tmp);f=p/'ru/doublejoy/asylumhelper/RecoveryTest.java';f.parent.mkdir(parents=True);f.write_text(code)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-cp',str(jar),'-d',str(p/'classes'),str(repo/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/DecisionReportStore.java'),str(f)],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes')+os.pathsep+str(jar),'ru.doublejoy.asylumhelper.RecoveryTest',str(p)],check=True)
