#!/usr/bin/env python3
"""Actual legacy HeroSweep logging methods, mocked queue and Android bitmap, not Android."""
from pathlib import Path
import shutil,subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/AutoRoute.java').read_text()
def method(start):
 a=s.index(start);p=s.index('{',a);depth=0
 for i in range(p,len(s)):
  if s[i]=='{':depth+=1
  elif s[i]=='}':
   depth-=1
   if not depth:return s[a:i+1]
 raise ValueError(start)
mini=method('        private String miniName(long time, int step)')
log=method('        private void logStep(String found, String verdict, String tap, boolean screen)')
code='''package ru.doublejoy.asylumhelper;
import org.json.*;import java.util.*;import android.graphics.Bitmap;
class Legacy {int stepNo,landingState;final String miniRunId=UUID.randomUUID().toString().replace("-","");JSONObject hero;Bitmap frame=new Bitmap();Db db=new Db();String who(){return "hero";}void run(){logStep("found","verdict","tap",true);}
''' + mini + log + '''}
class CaptureService {interface MiniDone{void done(boolean saved);}static boolean accept=true,defer=false,success=true;static Runnable callback;static boolean saveMini(Bitmap b,String n,MiniDone d){if(!accept)return false;if(defer)callback=()->d.done(success);else d.done(success);return true;}}
class Db {List<JSONObject> steps=new ArrayList<>();void addStep(JSONObject o){steps.add(o);}void finishMiniStep(JSONObject o,String n,boolean success){if(!n.equals(o.optString("screen_pending")))return;o.remove("screen_pending");try{if(success)o.put("screen",n);else o.put("screen_save_failed",true);}catch(Exception e){throw new RuntimeException(e);}}}
class LegacyMiniStatusTest {
 static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}
 public static void main(String[]args){Legacy l=new Legacy();CaptureService.defer=true;l.run();JSONObject o=l.db.steps.get(0);ok(o.has("screen_pending")&&!o.has("screen"),"pending is not a saved file");CaptureService.success=false;CaptureService.callback.run();ok(!o.has("screen_pending")&&!o.has("screen")&&o.optBoolean("screen_save_failed"),"failed write is reported");
  CaptureService.defer=false;CaptureService.accept=false;l.run();o=l.db.steps.get(1);ok(o.optBoolean("screen_save_failed")&&!o.has("screen"),"queue refusal is reported");
  CaptureService.accept=true;CaptureService.success=true;l.run();o=l.db.steps.get(2);ok(o.has("screen")&&!o.has("screen_pending")&&l.db.steps.size()==3,"immediate success published once");
  System.out.println("PASS actual legacy logStep: pending, failed, rejected and completed mini");
 }
}
'''
with tempfile.TemporaryDirectory(prefix='legacy-mini-status-') as t:
 p=Path(t);f=p/'ru/doublejoy/asylumhelper/LegacyMiniStatusTest.java';f.parent.mkdir(parents=True);f.write_text(code)
 bitmap=p/'android/graphics/Bitmap.java';bitmap.parent.mkdir(parents=True);bitmap.write_text('package android.graphics;public class Bitmap {public boolean isRecycled(){return false;}}')
 jar='/tmp/helper-env/json.jar'
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-cp',jar,'-d',str(p/'classes'),str(f),str(bitmap)],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes')+':'+jar,'ru.doublejoy.asylumhelper.LegacyMiniStatusTest'],check=True)
