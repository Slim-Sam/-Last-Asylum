#!/usr/bin/env python3
"""Inject new report bytes during cleanup (JVM, not Android).

Default: inject after the cleanup rename; exit 0 means those bytes survive.
REPORT_RACE_POINT=after-check inserts a new file after the snapshot check;
REPORT_RACE_POINT=changed-file modifies a listed file after that check.
REPORT_RACE_POINT=before-unlink modifies a listed file after its last hash;
that mode currently fails and illustrates a remaining race. REPORT_STORE_SOURCE
can select an older source. These timings do not establish Android reachability.
"""
from pathlib import Path
import os,shutil,subprocess,sys,tempfile
root=Path(__file__).resolve().parents[2]
source=Path(os.environ.get('REPORT_STORE_SOURCE',str(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/DecisionReportStore.java'))).read_text()
jar=Path(os.environ.get('HELPER_JSON_JAR','/tmp/helper-env/json.jar'))
if not jar.is_file():raise SystemExit('Set HELPER_JSON_JAR to org.json jar')
point=os.environ.get('REPORT_RACE_POINT','after-rename')
if point=='after-rename':
    needle='            if(tombstone.exists() || !dir.renameTo(tombstone))throw new IOException("Не удалось начать очистку отправленного отчёта");'
elif point in ('after-check','changed-file'):
    needle='            if(!checked.fingerprint.equals(snapshot.fingerprint))return false;'
elif point=='before-unlink':
    needle='        if(!file.delete())throw new IOException("Не удалось удалить отправленный отчёт");'
else: raise SystemExit('Unknown REPORT_RACE_POINT')
assert source.count(needle)==1
if point=='before-unlink':
    source=source.replace(needle,'        if(file.isFile())ReportCleanupRace.injectFile(file);\n'+needle)
else:
    source=source.replace(needle,needle+'\n            ReportCleanupRace.inject(tombstone);')
code='''package ru.doublejoy.asylumhelper;
import java.io.*;import java.nio.file.*;import java.util.*;import org.json.*;
class ReportCleanupRace {
 static void inject(File stage)throws IOException {Files.write(new File(stage,"new_evidence.bin").toPath(),new byte[]{9,8,7});}
 static void injectFile(File f)throws IOException {Files.write(f.toPath(),new byte[]{9,8,7});}
 public static void main(String[]a)throws Exception {
  File base=new File(a[0]);DecisionReportStore s=new DecisionReportStore(base);String id=s.createSession();DecisionReportStore.UploadSnapshot snap=s.uploadSnapshot(id);
  JSONObject receipts=new JSONObject();for(int n=1;n<=snap.parts;n++)receipts.put(snap.receipt(n),new String(new char[64]).replace('\\0','a'));
  boolean removed=false;try {removed=s.removeUploaded(snap,receipts);} catch(IOException expected) {} File original=new File(base,"decision_reports/"+id+"/new_evidence.bin"),stage=new File(base,"decision_reports/.uploaded-"+id+"_"+snap.fingerprint+"/new_evidence.bin");
  if(removed||!((original.isFile()&&Arrays.equals(Files.readAllBytes(original.toPath()),new byte[]{9,8,7}))||(stage.isFile()&&Arrays.equals(Files.readAllBytes(stage.toPath()),new byte[]{9,8,7}))))throw new AssertionError("new unconfirmed report evidence disappeared after cleanup rename");
  System.out.println("PASS changed report after cleanup rename is retained (JVM injection)");
 }
}
'''
if point in ('changed-file','before-unlink'): code=code.replace('new_evidence.bin','session.json')
with tempfile.TemporaryDirectory(prefix='report-cleanup-race-') as d:
 p=Path(d);src=p/'ru/doublejoy/asylumhelper';src.mkdir(parents=True)
 (src/'DecisionReportStore.java').write_text(source);(src/'ReportCleanupRace.java').write_text(code)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-cp',str(jar),'-d',str(p/'classes'),str(src/'DecisionReportStore.java'),str(src/'ReportCleanupRace.java')],check=True)
 sys.exit(subprocess.run([shutil.which('java'),'-cp',str(p/'classes')+os.pathsep+str(jar),'ru.doublejoy.asylumhelper.ReportCleanupRace',str(p)]).returncode)
