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
      'android/util/AtomicFile.java': '''package android.util; public class AtomicFile { final java.io.File f; public AtomicFile(java.io.File f){this.f=f;} public java.io.FileInputStream openRead()throws java.io.IOException{return new java.io.FileInputStream(f);} public java.io.FileOutputStream startWrite()throws java.io.IOException{return new java.io.FileOutputStream(f);} public void finishWrite(java.io.FileOutputStream out){try{out.close();}catch(java.io.IOException e){}} public void failWrite(java.io.FileOutputStream out){try{out.close();}catch(java.io.IOException e){}} }''',
      'ru/doublejoy/asylumhelper/ProfileTest.java': '''package ru.doublejoy.asylumhelper;
import android.content.*; import java.nio.file.*; import java.io.*;
public class ProfileTest {
 static class C extends Context {File d; C(File d){this.d=d;}public File getFilesDir(){return d;}public android.content.res.AssetManager getAssets(){return new android.content.res.AssetManager();}}
 public static void main(String[] args)throws Exception{
  File d=new File(args[0]); File f=new File(d,"profile_db.json");byte[] broken="broken profile".getBytes("UTF-8");Files.write(f.toPath(),broken);
  for(int i=0;i<2;i++){try{ProfileDb.get(new C(d));throw new AssertionError("corrupt profile accepted");}catch(IllegalStateException expected){} if(!java.util.Arrays.equals(broken,Files.readAllBytes(f.toPath())))throw new AssertionError("corrupt profile changed");}
  Files.write(f.toPath(),"{\\"heroes\\":[],\\"gear\\":[],\\"changes\\":[]}".getBytes("UTF-8"));
  ProfileDb p=ProfileDb.get(new C(d));p.addChange("test");if(!new String(Files.readAllBytes(f.toPath()),"UTF-8").contains("test"))throw new AssertionError("valid profile not saved");
  System.out.println("OK unreadable profile kept; repeated load fails; valid profile saved (JVM stubs)");
 }
}'''
    }
    for name,text in files.items():
        p=src/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(text,encoding='utf8')
    subprocess.run(['javac','-encoding','UTF-8','-cp',str(jar),'-d',str(classes),*[str(x) for x in src.rglob('*.java')],str(repo/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/ProfileDb.java')],check=True)
    subprocess.run(['java','-cp',f'{classes}:{jar}','ru.doublejoy.asylumhelper.ProfileTest',str(root)],check=True)
