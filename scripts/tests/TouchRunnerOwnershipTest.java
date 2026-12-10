package ru.doublejoy.asylumhelper;
import android.content.Context;
import java.lang.reflect.Method;

/** Real Runner ownership helpers against deterministic JVM service doubles. */
class TouchRunnerOwnershipTest {
 static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}
 static HeroInspectorRunner create(){return new HeroInspectorRunner(new Context(),new HeroInspectorRunner.Callback(){
  public boolean onOverlayHide(Object o){return true;}public void onOverlayRestore(Object o){}public void onStatusChanged(String s){}public void onFinished(boolean b,String m,int n){}
 });}
 static Object invoke(HeroInspectorRunner r,String name,Object token)throws Exception{
  Method m=HeroInspectorRunner.class.getDeclaredMethod(name,Object.class);m.setAccessible(true);return m.invoke(r,token);
 }
 public static void main(String[] args)throws Exception{
  HeroInspectorRunner a=create();Object first=new Object(),second=new Object();
  ok((boolean)invoke(a,"beginTouch",first),"first acquire");ok((boolean)invoke(a,"beginTouch",second),"second acquire");
  invoke(a,"endTouch",first);ok(OverlayService.pass&&OverlayService.owner==second,"stale same-run release cannot cancel new gesture");
  a.stopByUser();ok(!OverlayService.pass,"stop releases active gesture");
  ok(!(boolean)invoke(a,"beginTouch",new Object()),"stopped runner cannot acquire");
  HeroInspectorRunner old=create(),next=create();Object o=new Object(),n=new Object();
  ok((boolean)invoke(old,"beginTouch",o),"old runner acquire");ok((boolean)invoke(next,"beginTouch",n),"new runner acquire");
  old.stopByUser();ok(OverlayService.pass&&OverlayService.owner==n,"old runner stop cannot release new owner");
  invoke(old,"endTouch",o);ok(OverlayService.pass,"old callback cannot release new owner");
  next.stopByUser();ok(!OverlayService.pass,"new runner stop releases its own owner");
  HeroInspectorRunner rejected=create();android.os.Looper.getMainLooper().reject=true;
  HeroInspectorEngine.PlannedAction action=new HeroInspectorEngine.PlannedAction();action.kind="tap";action.targetLabel="test";
  Method dispatch=HeroInspectorRunner.class.getDeclaredMethod("dispatchActionOnMain",HeroInspectorEngine.PlannedAction.class,int.class);dispatch.setAccessible(true);dispatch.invoke(rejected,action,-1);
  ok(!OverlayService.pass&&!rejected.running(),"rejected gesture delay must release touch owner and stop");
  android.os.Looper.getMainLooper().reject=false;
  System.out.println("PASS actual Runner: gesture ownership, duplicate release, stopped and replaced runner");
 }
}
