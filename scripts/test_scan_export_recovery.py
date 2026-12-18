#!/usr/bin/env python3
"""Actual ScanActivity export method + controlled uploader/Android doubles, not an Android test."""
from pathlib import Path
import shutil,subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/ScanActivity.java').read_text()
a=s.index('        private void export(Uri uri) throws Exception {');pos=s.index('{',a);depth=0
for i in range(pos,len(s)):
 if s[i]=='{':depth+=1
 elif s[i]=='}':
  depth-=1
  if depth==0:break
method=s[a:i+1]
files={
'android/net/Uri.java':'package android.net;public class Uri {}',
'ru/doublejoy/asylumhelper/ExportRecoveryTest.java':'''package ru.doublejoy.asylumhelper;
import android.net.Uri;import java.io.*;import java.util.zip.*;
class ExportRecoveryTest{
 static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}
 public static void main(String[] a)throws Exception{
  File d=new File(a[0]);ok(d.mkdir(),"dir");try(FileOutputStream f=new FileOutputStream(new File(d,"existing.jpg"))){f.write(new byte[]{1});}
  File stage=new File(d,".stage");ok(stage.mkdir(),"stage");try(FileOutputStream f=new FileOutputStream(new File(stage,"saved.jpg"))){f.write(new byte[]{9});}
  ProfileUploader.staged=new File(stage,"saved.jpg");TransferJob job=new TransferJob(new FakeContext(d));job.run();
  boolean found=false;try(ZipInputStream z=new ZipInputStream(new ByteArrayInputStream(job.app.res.out.toByteArray()))){ZipEntry e;while((e=z.getNextEntry())!=null){byte[] b=z.readAllBytes();if(b.length==1&&b[0]==9)found=true;}}
  ok(found,"interrupted cleanup data must be in manual export");ok(!ProfileUploader.busy,"manual export releases guard");
  job.app.res.fail=true;boolean failed=false;try{job.run();}catch(Exception ex){failed=true;}ok(failed&&!ProfileUploader.busy,"manual export releases guard after output failure");
  ProfileUploader.busy=true;boolean rejected=false;try{job.run();}catch(Exception ex){rejected=true;}ok(rejected&&ProfileUploader.busy,"manual export refuses while upload owns files without releasing its guard");
  System.out.println("PASS actual export method: recover before listing and exclude concurrent transfer");
 }
}
class TransferJob {final FakeContext app;TransferJob(FakeContext c){app=c;}void run()throws Exception{export(new Uri());}
''' + method + '''}
class FakeContext {File dir;Resolver res=new Resolver();FakeContext(File f){dir=f;}File getExternalFilesDir(String s){return dir;}Resolver getContentResolver(){return res;}}
class Resolver {boolean fail;ByteArrayOutputStream out=new ByteArrayOutputStream();OutputStream openOutputStream(Uri u,String mode)throws IOException{if(fail)throw new IOException("injected failure");return out;}}
class ProfileUploader {static File staged;static boolean busy;static boolean beginManualExport(File dir){if(busy)return false;busy=true;if(staged!=null&&staged.exists())staged.renameTo(new File(dir,"recovered.jpg"));return true;}static void endManualExport(){busy=false;}}
'''
}
with tempfile.TemporaryDirectory(prefix='scan-export-') as t:
 p=Path(t)
 for name,text in files.items():
  f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),*map(str,p.rglob('*.java'))],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.ExportRecoveryTest',str(p/'scan')],check=True)
