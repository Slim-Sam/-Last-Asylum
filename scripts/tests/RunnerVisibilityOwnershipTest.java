package ru.doublejoy.asylumhelper;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Looper;
import java.lang.reflect.*;
import java.util.*;

/** Actual Runner with deterministic queues and visibility-owner doubles; not Android. */
class RunnerVisibilityOwnershipTest {
 static final Set<Object> owners=Collections.newSetFromMap(new IdentityHashMap<Object,Boolean>());
 static boolean rejectHide;static final Looper main=Looper.getMainLooper();
 static void ok(boolean b,String m){if(!b)throw new AssertionError(m);}
 static HeroInspectorRunner create(){return new HeroInspectorRunner(new Context(),new HeroInspectorRunner.Callback(){
  public boolean onOverlayHide(Object owner){if(rejectHide)return false;owners.add(owner);return true;}
  public void onOverlayRestore(Object owner){owners.remove(owner);}
  public void onStatusChanged(String s){}public void onFinished(boolean b,String m,int n){}
 });}
 static void reset(){owners.clear();rejectHide=false;main.tasks.clear();main.reject=false;CaptureService.ready=true;CaptureService.video=false;CaptureService.acceptFrame=true;CaptureService.deferFrame=true;CaptureService.pendingFrame=null;AutoTapService.fg="game";}
 static void call(HeroInspectorRunner r,String name,Class<?>[] types,Object... args)throws Exception{Method m=HeroInspectorRunner.class.getDeclaredMethod(name,types);m.setAccessible(true);m.invoke(r,args);}
 static void next(HeroInspectorRunner r)throws Exception{call(r,"requestNextCycle",new Class<?>[]{long.class},0L);}
 static void after(HeroInspectorRunner r)throws Exception{HeroInspectorEngine.PlannedAction p=new HeroInspectorEngine.PlannedAction();p.kind="tap";p.targetLabel="test";call(r,"confirmAfterFrame",new Class<?>[]{int.class,HeroInspectorEngine.PlannedAction.class},1,p);}
 public static void main(String[]a)throws Exception {
  reset();HeroInspectorRunner old=create();next(old);main.one();main.one();ok(owners.size()==1&&CaptureService.pendingFrame!=null,"next capture owns hide while waiting");
  CaptureService.TimedFrameDone late=CaptureService.pendingFrame;old.stopByUser();ok(owners.isEmpty(),"stop releases its hide even when frame callback never arrives");
  Object newer=new Object();owners.add(newer);Bitmap lateBitmap=new Bitmap(720,1280);late.done(lateBitmap,1000);ok(lateBitmap.isRecycled()&&owners.contains(newer),"late old next-frame callback cannot release newer hide");
  reset();HeroInspectorRunner rejected=create();next(rejected);main.reject=true;main.one();ok(!rejected.running()&&owners.isEmpty(),"rejected hide delay stops and releases");
  reset();HeroInspectorRunner noHide=create();rejectHide=true;next(noHide);main.one();ok(!noHide.running()&&owners.isEmpty(),"rejected overlay hide blocks capture");
  reset();HeroInspectorRunner retry=create();next(retry);main.one();main.one();CaptureService.TimedFrameDone miss=CaptureService.pendingFrame;main.reject=true;miss.done(null,1000);ok(!retry.running()&&owners.isEmpty(),"rejected frame retry stops and releases");
  reset();HeroInspectorRunner noFrame=create();CaptureService.acceptFrame=false;next(noFrame);main.one();main.one();ok(!noFrame.running()&&owners.isEmpty(),"capture rejection stops and releases");
  reset();HeroInspectorRunner noOuter=create();main.reject=true;after(noOuter);ok(!noOuter.running()&&owners.isEmpty(),"rejected after-frame settle stops without hide");
  reset();HeroInspectorRunner noInner=create();after(noInner);main.reject=true;main.one();ok(!noInner.running()&&owners.isEmpty(),"rejected after-frame hide delay releases");
  reset();HeroInspectorRunner afterRunner=create();after(afterRunner);main.one();main.one();ok(owners.size()==1&&CaptureService.pendingFrame!=null,"after-frame owns its hide");late=CaptureService.pendingFrame;afterRunner.stopByUser();newer=new Object();owners.add(newer);Bitmap afterBitmap=new Bitmap(720,1280);late.done(afterBitmap,1000);ok(afterBitmap.isRecycled()&&owners.contains(newer),"late after-frame callback releases only old owner");
  reset();System.out.println("PASS actual Runner visibility: stop, late callbacks, retry and queue rejection");
 }
}
