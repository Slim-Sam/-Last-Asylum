#!/usr/bin/env python3
"""Actual OverlayService.play startup handoff on JVM doubles; not Android."""
from pathlib import Path
import os,shutil,subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/OverlayService.java').read_text()
a=s.index('    private boolean play(org.json.JSONArray routes,');b=s.index('    private void options(',a)
play=s[a:b]
jar=Path(os.environ.get('HELPER_JSON_JAR','/tmp/helper-env/json.jar'))
code='''package ru.doublejoy.asylumhelper;
import android.widget.Toast;
class Duty {interface Done{void done(String msg,int shots);}}
class AutoTapService {static boolean enabled(){return true;}}
class CaptureService {static boolean isReady(){return true;}static boolean isRecording(){return false;}}
class AutoRoute {static boolean accept=true;static boolean autoSend(Object c){return false;}static class Player {interface Listener{void changed();void ended(String message,int shots);}Listener listener;Player(Object c,org.json.JSONArray a,Listener l){listener=l;}boolean start(){return accept;}void end(){listener.ended("stop",0);}}}
class ProfileUploader {interface Callback{void progress(int sent,int total,String s);void done(boolean ok,String s);}static boolean hasToken(Object c){return false;}static boolean start(Object c,Callback cb){return false;}}
class OverlayService {static OverlayService instance;AutoRoute.Player player;Object teacher,heroSweep,cnnInspector,scriptRunner;int menu,armDelete;int renders;Object getApplicationContext(){return this;}void render(){renders++;}boolean start(org.json.JSONArray routes,Duty.Done hook){return play(routes,hook,true);}
''' + play + '''
}
class PlayerStartHandoffTest {static void ok(boolean b,String m){if(!b)throw new AssertionError(m);}public static void main(String[]args){
 OverlayService s=new OverlayService();OverlayService.instance=s;int[] callbacks={0};Duty.Done done=(m,n)->callbacks[0]++;
 AutoRoute.accept=false;ok(!s.start(new org.json.JSONArray(),done),"rejected initial queue must report start failure");ok(s.player==null&&callbacks[0]==0,"rejected start clears player without synchronous Duty completion");
 AutoRoute.accept=true;ok(s.start(new org.json.JSONArray(),done),"accepted queue reports start");ok(s.player!=null&&callbacks[0]==0,"accepted player remains active");s.player.end();ok(s.player==null&&callbacks[0]==1,"later completion clears player and notifies Duty once");
 System.out.println("PASS actual play: rejected start vs asynchronous Duty completion");}}
'''
with tempfile.TemporaryDirectory(prefix='player-start-') as t:
 p=Path(t);f=p/'ru/doublejoy/asylumhelper/Test.java';f.parent.mkdir(parents=True);f.write_text(code)
 toast=p/'android/widget/Toast.java';toast.parent.mkdir(parents=True);toast.write_text('package android.widget;public class Toast {public static final int LENGTH_LONG=1,LENGTH_SHORT=0;public static Toast makeText(Object c,String s,int n){return new Toast();}public void show(){}}')
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-cp',str(jar),'-d',str(p/'classes'),str(f),str(toast)],check=True)
 subprocess.run([shutil.which('java'),'-cp',f'{p / "classes"}:{jar}','ru.doublejoy.asylumhelper.PlayerStartHandoffTest'],check=True)
