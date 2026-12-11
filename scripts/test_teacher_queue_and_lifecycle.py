#!/usr/bin/env python3
"""Exercise extracted Teacher methods with controllable queues/callbacks; not Android."""
from pathlib import Path
import os, shutil, subprocess, tempfile
root=Path(__file__).resolve().parents[1]
s=Path(os.environ.get('TEACHER_SOURCE',str(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/AutoRoute.java'))).read_text()
has_token='        private boolean active(int token)' in s
start=s.index('        private boolean onTouch(MotionEvent e)')
end=s.index('    // ---------- повтор ----------',start)
methods=s[start:end]
# The slice includes Teacher's closing brace; a test wrapper provides its fields.
jar=Path(os.environ.get('HELPER_JSON_JAR','/tmp/helper-env/json.jar'))
if not jar.is_file(): raise SystemExit('Set HELPER_JSON_JAR to org.json jar')
code='''package ru.doublejoy.asylumhelper;
import java.util.*;import java.text.*;import org.json.*;
class View {static final int VISIBLE=0,INVISIBLE=4;int visibility=VISIBLE;void setVisibility(int v){visibility=v;}void setBackground(Object x){}}
class MotionEvent {static final int ACTION_DOWN=0,ACTION_UP=1,ACTION_CANCEL=3;int action;float x,y;MotionEvent(int a,float x,float y){action=a;this.x=x;this.y=y;}int getActionMasked(){return action;}float getRawX(){return x;}float getRawY(){return y;}}
class Layout {int flags;static final int FLAG_NOT_TOUCHABLE=16;}
class WindowManager {static class LayoutParams extends Layout{}boolean failDisable,failEnable;void updateViewLayout(View v,Layout l){if(((l.flags&Layout.FLAG_NOT_TOUCHABLE)!=0&&failDisable)||((l.flags&Layout.FLAG_NOT_TOUCHABLE)==0&&failEnable))throw new IllegalStateException("injected window failure");}void removeView(View v){}}
class Metrics {int widthPixels=720,heightPixels=1280;}
class Handler {long reject=-1;Queue<Runnable> q=new ArrayDeque<>();boolean postDelayed(Runnable r,long ms){if(reject==ms)return false;q.add(r);return true;}void next(){q.remove().run();}void run(){int n=0;while(!q.isEmpty()){if(++n>100)throw new AssertionError("queue loop");next();}}}
class CaptureService {interface ThumbDone{void done(byte[] b);}interface ShotDone{void done(boolean b);}static int shots,thumbs;static byte[] thumb;static ShotDone pending;static boolean grabThumb(ThumbDone cb){thumbs++;if(thumb!=null)cb.done(thumb);return thumb!=null;}static boolean takeScreenshot(String k,ShotDone cb){shots++;pending=cb;return true;}}
class AutoTapService {interface Done{void done(boolean b);}static int gestures,backs;static String fg="game";static String foreground(){return fg;}static Done pending;static boolean gesture(float a,float b,float c,float d,long ms,Done cb){gestures++;pending=cb;return true;}static boolean back(){backs++;return true;}}
class Teacher {
 static final long MIN_WAIT=800,MAX_WAIT=6000;static final int MAX_ROUTES=12,MAX_STEPS=300;static final String GAME="game";static Handler main=new Handler();Object c=new Object(),frame=new Object();WindowManager wm=new WindowManager();WindowManager.LayoutParams lp=new WindowManager.LayoutParams();View panel=new View(),layer=new View();Metrics dm=new Metrics();JSONArray steps=new JSONArray();String name="test",category="test";boolean busy,finished,touchDown;long lastEnd,downAt;float downX,downY;byte[] downThumb;int downToken,shots,ended,saves;Runnable onEnd=()->ended++;
 static String enc(byte[] b){return java.util.Base64.getEncoder().encodeToString(b);}static void toast(Object c,String s){}static JSONArray load(Object c){return new JSONArray();}void save(Object c,JSONArray a){saves++;}void update(){}int dp(float n){return (int)n;}void touch(int action){onTouch(new MotionEvent(action,100,150));}
 void thumb(Runnable r){busy=true;withThumb(new JSONObject(),downToken,0,r);}void tap(){busy=true;forward(new JSONObject());}void take(){shot();}void goBack(){back();}void end(boolean b){finish(b);}
''' + methods + '''
class TeacherQueueTest {static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}static void reset(){Teacher.main=new Handler();CaptureService.pending=null;CaptureService.shots=CaptureService.thumbs=0;CaptureService.thumb=null;AutoTapService.fg="game";AutoTapService.gestures=AutoTapService.backs=0;AutoTapService.pending=null;}static boolean passthrough(Teacher t){return (t.lp.flags&Layout.FLAG_NOT_TOUCHABLE)!=0;}
 public static void main(String[]args){
 Teacher t;
 reset();t=new Teacher();Teacher.main.reject=50;t.thumb(()->{throw new AssertionError("cannot proceed without scheduling thumb wait");});ok(!t.busy,"refused thumbnail retry must release busy");
 reset();t=new Teacher();Teacher.main.reject=60;t.tap();ok(!t.busy&&!passthrough(t)&&AutoTapService.gestures==0,"refused gesture delay must release layer and busy");
 reset();t=new Teacher();Teacher.main.reject=250;t.tap();Teacher.main.next();AutoTapService.pending.done(true);ok(!t.busy&&!passthrough(t)&&t.steps.length()==1,"refused gesture release delay restores layer");
 reset();t=new Teacher();CaptureService.thumb=new byte[]{1};Teacher.main.reject=80;t.take();ok(!t.busy&&t.panel.visibility==View.VISIBLE&&CaptureService.shots==0,"refused shot delay restores panel and busy");
 reset();t=new Teacher();CaptureService.thumb=new byte[]{1};Teacher.main.reject=300;t.goBack();ok(!t.busy&&AutoTapService.backs==1&&t.steps.length()==1,"refused back release delay clears busy");
 reset();t=new Teacher();t.goBack();t.end(false);Teacher.main.run();ok(t.finished&&t.ended==1&&AutoTapService.backs==0,"cancel during thumbnail wait cannot send Back later");
 reset();t=new Teacher();t.take();t.end(false);Teacher.main.run();ok(CaptureService.shots==0,"cancel during thumbnail wait cannot schedule a screenshot");
 reset();t=new Teacher();CaptureService.thumb=new byte[]{1};t.take();Teacher.main.next();ok(CaptureService.shots==1,"capture accepted");t.shots=1;t.end(true);ok(!t.finished&&t.saves==0,"save must wait while a shot is pending");t.end(false);CaptureService.pending.done(true);ok(t.finished&&t.steps.length()==0,"late screenshot completion cannot mutate cancelled route");
 reset();t=new Teacher();t.tap();Teacher.main.next();t.end(false);AutoTapService.pending.done(true);Teacher.main.run();ok(t.steps.length()==0&&t.ended==1,"late gesture completion cannot mutate cancelled route");
 reset();t=new Teacher();Teacher.main.reject=250;t.tap();Teacher.main.next();AutoTapService.Done old=AutoTapService.pending;old.done(true);t.tap();ok(t.busy&&passthrough(t),"new gesture acquires layer");old.done(true);ok(t.busy&&passthrough(t)&&t.steps.length()==1,"stale gesture callback cannot release or add to new operation");Teacher.main.next();AutoTapService.pending.done(true);ok(!t.busy&&t.steps.length()==2,"new gesture completes normally");
 reset();t=new Teacher();CaptureService.thumb=new byte[]{1};t.take();Teacher.main.next();CaptureService.pending.done(true);ok(!t.busy&&t.shots==1&&t.steps.length()==1&&t.panel.visibility==View.VISIBLE,"successful shot restores panel and records once");t.end(true);ok(t.finished&&t.saves==1,"completed shot can be saved");
 reset();t=new Teacher();t.tap();Teacher.main.next();AutoTapService.pending.done(true);AutoTapService.pending.done(true);ok(t.steps.length()==1,"duplicate gesture completion records at most once");Teacher.main.run();ok(!t.busy&&!passthrough(t),"duplicate gesture completion restores layer once");
 reset();t=new Teacher();CaptureService.thumb=new byte[]{1};t.touch(MotionEvent.ACTION_UP);Teacher.main.run();ok(AutoTapService.gestures==0&&CaptureService.thumbs==0,"unpaired up cannot send gesture");
 reset();t=new Teacher();CaptureService.thumb=new byte[]{1};t.touch(MotionEvent.ACTION_DOWN);t.touch(MotionEvent.ACTION_CANCEL);t.touch(MotionEvent.ACTION_UP);Teacher.main.run();ok(AutoTapService.gestures==0,"cancelled touch cannot send gesture");
 reset();t=new Teacher();AutoTapService.fg="other";t.touch(MotionEvent.ACTION_DOWN);t.touch(MotionEvent.ACTION_UP);Teacher.main.run();ok(CaptureService.thumbs==0&&AutoTapService.gestures==0,"touch outside game cannot capture thumbnail or send gesture");
 reset();t=new Teacher();CaptureService.thumb=new byte[]{1};t.touch(MotionEvent.ACTION_DOWN);t.touch(MotionEvent.ACTION_UP);AutoTapService.fg="other";Teacher.main.run();ok(AutoTapService.gestures==0&&!t.busy&&!passthrough(t),"foreground change before gesture aborts and restores controls");
 reset();t=new Teacher();t.goBack();AutoTapService.fg="other";Teacher.main.run();ok(AutoTapService.backs==0&&!t.busy,"foreground change during thumbnail wait blocks back");
 reset();t=new Teacher();CaptureService.thumb=new byte[]{1};t.take();AutoTapService.fg="other";Teacher.main.run();ok(CaptureService.shots==0&&!t.busy&&t.panel.visibility==View.VISIBLE,"foreground change before shot blocks capture and restores panel");
 reset();t=new Teacher();AutoTapService.fg="other";t.take();t.goBack();ok(CaptureService.thumbs==0&&CaptureService.shots==0&&AutoTapService.backs==0,"outside game buttons cannot request thumbnail, back or shot");
 reset();t=new Teacher();t.touch(MotionEvent.ACTION_DOWN);t.touch(MotionEvent.ACTION_UP);Teacher.main.run();ok(AutoTapService.gestures==0&&t.steps.length()==0&&!t.busy&&!passthrough(t),"touch without thumbnail is neither forwarded nor recorded (replay would always stop on it)");
 reset();t=new Teacher();t.goBack();Teacher.main.run();ok(AutoTapService.backs==0&&t.steps.length()==0&&!t.busy,"back without thumbnail is not recorded");
 reset();t=new Teacher();t.take();Teacher.main.run();ok(CaptureService.shots==0&&t.steps.length()==0&&!t.busy&&t.panel.visibility==View.VISIBLE,"shot without thumbnail is not recorded");
 reset();t=new Teacher();CaptureService.thumb=new byte[]{1};t.touch(MotionEvent.ACTION_DOWN);t.touch(MotionEvent.ACTION_UP);Teacher.main.next();ok(AutoTapService.gestures==1,"normal paired touch sends gesture");AutoTapService.pending.done(true);Teacher.main.run();ok(!t.busy&&t.steps.length()==1,"normal paired gesture records once");
 reset();t=new Teacher();t.wm.failDisable=true;t.tap();Teacher.main.run();ok(t.finished&&t.ended==1&&AutoTapService.gestures==0,"failed passthrough cancels training without gesture");
 reset();t=new Teacher();t.tap();Teacher.main.next();t.wm.failEnable=true;AutoTapService.pending.done(true);Teacher.main.run();ok(t.finished&&t.ended==1&&t.saves==0,"failed touch restore cancels training instead of trapping user");
 System.out.println("PASS Teacher queue refusals, cancel and pending callbacks (JVM doubles)");}}
'''
if not has_token: code=code.replace('withThumb(new JSONObject(),downToken,0,r)', 'withThumb(new JSONObject(),0,r)')
if os.environ.get('TEACHER_CASE'):
 code='\n'.join(line for line in code.splitlines() if not line.strip().startswith('reset();t=') or os.environ['TEACHER_CASE'] in line)
with tempfile.TemporaryDirectory(prefix='teacher-queue-') as d:
 p=Path(d);f=p/'ru/doublejoy/asylumhelper/Test.java';f.parent.mkdir(parents=True);f.write_text(code)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-cp',str(jar),'-d',str(p/'classes'),str(f)],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes')+os.pathsep+str(jar),'ru.doublejoy.asylumhelper.TeacherQueueTest'],check=True)
