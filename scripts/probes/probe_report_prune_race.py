#!/usr/bin/env python3
"""Known report-prune race: change a file between its final hash and unlink.

Uses real DecisionReportStore code with one injected artificial interleaving on
JVM fixtures. Exit 1 currently means the new bytes were removed. It does not
establish whether another writer can do this on a real Android device.
"""
from pathlib import Path
import os,shutil,subprocess,sys,tempfile
root=Path(__file__).resolve().parents[2]
source=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/DecisionReportStore.java').read_text()
jar=Path(os.environ.get('HELPER_JSON_JAR','/tmp/helper-env/json.jar'))
if not jar.is_file():raise SystemExit('Set HELPER_JSON_JAR to org.json jar')
needle='            deleteImage(before);'
assert source.count(needle)==1
source=source.replace(needle,'            PruneRace.inject(before);\n'+needle)
code='''package ru.doublejoy.asylumhelper;
import java.io.*;import java.nio.file.*;import java.util.*;
class PruneRace {
 static void inject(File f)throws IOException {Files.write(f.toPath(),new byte[]{(byte)255,(byte)216,(byte)255,9,8});}
 public static void main(String[]a)throws Exception {
  File base=new File(a[0]);DecisionReportStore s=new DecisionReportStore(base);byte[] first={(byte)255,(byte)216,(byte)255,1,2},last={(byte)255,(byte)216,(byte)255,3,4};
  String id=s.createSession();int n=s.begin(id,first,720,1280,"seen","plan","tap","target");s.finish(id,n,"executed",last,"confirmed","verified");
  s.pruneConfirmedImages(id,n,"CARD");File f=new File(base,"decision_reports/"+id+"/000001/before.jpg");
  if(!f.isFile()||!Arrays.equals(Files.readAllBytes(f.toPath()),new byte[]{(byte)255,(byte)216,(byte)255,9,8}))throw new AssertionError("image changed after final hash was removed");
  System.out.println("PASS late changed image preserved");
 }
}
'''
with tempfile.TemporaryDirectory(prefix='report-prune-race-') as t:
 p=Path(t);src=p/'ru/doublejoy/asylumhelper';src.mkdir(parents=True)
 (src/'DecisionReportStore.java').write_text(source);(src/'PruneRace.java').write_text(code)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-cp',str(jar),'-d',str(p/'classes'),str(src/'DecisionReportStore.java'),str(src/'PruneRace.java')],check=True)
 sys.exit(subprocess.run([shutil.which('java'),'-cp',str(p/'classes')+os.pathsep+str(jar),'ru.doublejoy.asylumhelper.PruneRace',str(p)]).returncode)
