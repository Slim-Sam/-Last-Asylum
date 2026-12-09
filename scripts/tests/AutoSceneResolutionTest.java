package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import java.util.*;
import java.lang.reflect.*;

/** Deterministic same-bitmap inference passes + actual engine confirmation gate. */
public class AutoSceneResolutionTest {
    static void ok(boolean value,String why){if(!value)throw new AssertionError(why);}
    static final Map<String,List<SceneUiCnn.UiBox>> EMPTY=new HashMap<>();
    static SceneUiCnn.SceneResult r(int scene,float confidence){return SceneInputSizeTest.result(scene,confidence,new float[6],EMPTY);}
    static final class Pass implements SceneUiCnn.ResolutionPass {
        final Bitmap expected;final SceneUiCnn.SceneResult[] values;final List<Integer> calls=new ArrayList<>();
        Pass(Bitmap bm,SceneUiCnn.SceneResult... values){expected=bm;this.values=values;}
        public SceneUiCnn.SceneResult run(Bitmap image,int width){
            ok(image==expected,"all resolutions must see the SAME bitmap without copies/captures");
            int index=calls.size();ok(index<values.length&&width==new int[]{96,144,192}[index],"bounded ordered 96->144->192 passes");
            calls.add(width);return values[index];
        }
    }
    static SceneUiCnn.SceneResult auto(Bitmap b,SceneUiCnn.SceneResult... results){return SceneUiCnn.analyzeAutomatic(b,new Pass(b,results));}
    static HeroInspectorEngine.PlannedAction gate(HeroInspectorEngine engine,SceneUiCnn.SceneResult sr,String source)throws Exception {
        Method m=HeroInspectorEngine.class.getDeclaredMethod("resolutionRecoveryGate",SceneUiCnn.SceneResult.class,String.class);m.setAccessible(true);
        return (HeroInspectorEngine.PlannedAction)m.invoke(engine,sr,source);
    }
    static boolean wait(HeroInspectorEngine.PlannedAction plan){return plan!=null&&HeroInspectorEngine.ACT_WAIT.equals(plan.kind);}
    public static void main(String[] args)throws Exception {
        Bitmap bitmap=new Bitmap(1,1,new int[]{0xff000000});
        Pass fast=new Pass(bitmap,r(7,.9f));SceneUiCnn.SceneResult normal=SceneUiCnn.analyzeAutomatic(bitmap,fast);
        ok(fast.calls.equals(Arrays.asList(96))&&!normal.resolutionRecovered&&normal.inputTrace.endsWith(";standard"),"accepted standard frame stays single-pass");
        for(float score:new float[]{.55f,.58307946f,.6888843f,.68960816f,.74999f}){
            Pass edge=new Pass(bitmap,r(7,score),r(7,.9f),r(7,.8f));
            SceneUiCnn.SceneResult retried=SceneUiCnn.analyzeAutomatic(bitmap,edge);
            ok(edge.calls.size()==3&&retried.resolutionRecovered,"below .75 retries, including recorded Hastar51 confidences");
        }
        Pass accepted=new Pass(bitmap,r(7,.75f));SceneUiCnn.analyzeAutomatic(bitmap,accepted);
        ok(accepted.calls.size()==1,"inclusive dispatcher .75 acceptance is unchanged");
        for(int tab:new int[]{4,6,7,8})ok(SceneUiCnn.needsResolutionRetry(r(tab,.69f)),"all weak hero tabs use dispatcher threshold");
        for(int dialog:new int[]{1,2,3,9,10,11,12}){
            Pass nativePath=new Pass(bitmap,r(dialog,.69f));SceneUiCnn.analyzeAutomatic(bitmap,nativePath);
            ok(nativePath.calls.size()==1,"already accepted native/dialog paths must not acquire irrelevant experimental vetoes");
        }
        for(float score:new float[]{.55f,.6f,.74999f,.9f}){
            Pass locked=new Pass(bitmap,r(5,score));SceneUiCnn.SceneResult boundary=SceneUiCnn.analyzeAutomatic(bitmap,locked);
            ok(locked.calls.size()==1&&!boundary.resolutionRecovered&&boundary.scene.equals("HERO_CARD_LOCKED"),"credible standard LOCKED must not be overridden");
        }
        SceneUiCnn.SceneResult weak=r(6,.4f),medium=r(7,.9f),large=r(7,.8f);
        Pass fallback=new Pass(bitmap,weak,medium,large);SceneUiCnn.SceneResult recovered=SceneUiCnn.analyzeAutomatic(bitmap,fallback);
        ok(fallback.calls.equals(Arrays.asList(96,144,192))&&recovered.scene.equals("HERO_CARD_SKILL")&&recovered.resolutionRecovered&&recovered.sceneConfidence==.8f,"two confident alternatives must agree, use lower confidence");
        ok(recovered.inputTrace.contains("144x192:")&&recovered.inputTrace.contains("192x256:")&&recovered.inputTrace.endsWith("agreed_144_192"),"all attempted resolutions and outcomes are audited");
        ok(!auto(bitmap,weak,r(7,.99f),r(6,.98f)).resolutionRecovered,"conflict cannot be solved by choosing highest confidence");
        SceneUiCnn.SceneResult rejectedDanger=auto(bitmap,weak,
            SceneInputSizeTest.result(7,.99f,new float[6],SceneInputSizeTest.boxes("danger_bottom_spend_btn",.1f)),r(6,.7f));
        ok(rejectedDanger.boxesByClass==weak.boxesByClass&&!rejectedDanger.isTapInsideDangerZone(.12f,.75f),"rejected model outputs must not poison standard native-reading evidence");
        ok(!auto(bitmap,weak,r(7,.99f),r(7,.74f)).resolutionRecovered,"single confident larger pass is not enough");
        ok(!auto(bitmap,weak,r(7,.99f),r(6,.2f)).resolutionRecovered,"even weak contradiction is not consensus");
        ok(auto(bitmap,weak,r(7,.75f),r(7,.75f)).resolutionRecovered,"inclusive confirmation threshold .75");
        ok(!auto(bitmap,weak,r(5,.99f),r(5,.99f)).resolutionRecovered,"alternate sizes cannot establish locked-hero boundary");
        ok(!auto(bitmap,r(0,.99f),medium,large).resolutionRecovered,"confident UNKNOWN must not be overruled");
        ok(!auto(bitmap,weak,r(7,Float.NaN),large).resolutionRecovered,"invalid candidate scores cannot authorize recovery");
        ok(!auto(bitmap,weak,r(7,Float.POSITIVE_INFINITY),large).resolutionRecovered,"unbounded scores cannot authorize recovery");
        for(int flag=0;flag<3;flag++){
            float[] f=new float[6];f[flag]=.6f;
            SceneUiCnn.SceneResult blocked=SceneInputSizeTest.result(7,.4f,f,EMPTY);
            Pass noRetry=new Pass(bitmap,blocked);SceneUiCnn.analyzeAutomatic(bitmap,noRetry);ok(noRetry.calls.size()==1,"baseline overlay/error/banner forbids retries");
            Pass veto=new Pass(bitmap,weak,blocked);SceneUiCnn.SceneResult stopped=SceneUiCnn.analyzeAutomatic(bitmap,veto);
            ok(veto.calls.size()==2&&!stopped.resolutionRecovered&&stopped.scene.equals("UNKNOWN")&&stopped.flagProbs[flag]>=.6f,"alternative veto preserved and stops third pass");
        }
        SceneUiCnn.SceneResult refDanger=SceneInputSizeTest.result(6,.4f,new float[]{0,0,0,.1f,.9f,.1f},SceneInputSizeTest.boxes("danger_bm_zone",.1f));
        SceneUiCnn.SceneResult midDanger=SceneInputSizeTest.result(7,.9f,new float[]{0,0,0,.9f,.1f,.9f},SceneInputSizeTest.boxes("danger_bm_zone",.4f));
        SceneUiCnn.SceneResult highDanger=SceneInputSizeTest.result(7,.8f,new float[6],SceneInputSizeTest.boxes("danger_bm_zone",.7f));
        SceneUiCnn.SceneResult union=auto(bitmap,refDanger,midDanger,highDanger);
        ok(union.isTapInsideDangerZone(.12f,.75f)&&union.isTapInsideDangerZone(.42f,.75f)&&union.isTapInsideDangerZone(.72f,.75f),"union of ALL THREE danger passes vetoes taps");
        ok(union.flagProbs[3]==.1f&&union.flagProbs[4]==.9f&&union.flagProbs[5]==.1f,"substate flags remain standard, not invented by resized inputs");
        HeroInspectorEngine engine=new HeroInspectorEngine(null,null,null,null,null);
        ok(wait(gate(engine,recovered,"capture:1")),"first recovered observation waits without advancing engine");
        ok(wait(gate(engine,recovered,"capture:1")),"re-reading/resizing same source never counts as a fresh proof");
        ok(gate(engine,recovered,"capture:2")==null,"second independent agreeing capture can enter normal route checks");
        engine=new HeroInspectorEngine(null,null,null,null,null);
        ok(wait(gate(engine,recovered,"one")),"first proof");gate(engine,weak,"uncertain");
        ok(wait(gate(engine,recovered,"two")),"uncertainty breaks confirmation continuity");
        ok(gate(engine,recovered,"three")==null,"two new consecutive confirmations recover without restarting traversal");
        engine=new HeroInspectorEngine(null,null,null,null,null);
        for(int i=0;i<4;i++)ok(wait(gate(engine,recovered,"same")),"bounded wait for independent capture");
        ok(HeroInspectorEngine.ACT_STOP.equals(gate(engine,recovered,"same").kind),"no infinite repeat on same source");
        engine=new HeroInspectorEngine(null,null,null,null,null);
        ok(HeroInspectorEngine.ACT_STOP.equals(gate(engine,recovered,null).kind),"missing provenance fails closed");
        bitmap.recycle();
        System.out.println("OK automatic resolution: same-bitmap ordered bounded passes, no cherry-picking, consensus, errors/overlays/locked veto, all danger zones, independent fresh-frame confirmation, no route restart");
    }
}
