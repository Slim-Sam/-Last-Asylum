package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.util.*;

/** Real model weights/inference and synthetic safety fusion; no Android/game actions. */
public class SceneInputSizeTest {
    static void ok(boolean value,String message){if(!value)throw new AssertionError(message);}
    static Bitmap load(File file)throws Exception {
        try(DataInputStream in=new DataInputStream(new FileInputStream(file))){
            int w=in.readInt(),h=in.readInt();int[] px=new int[w*h];
            for(int i=0;i<px.length;i++)px[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();
            return new Bitmap(w,h,px);
        }
    }
    static SceneUiCnn.SceneResult result(int scene,float confidence,float[] flags,Map<String,List<SceneUiCnn.UiBox>> boxes){
        float[] probs=new float[SceneUiCnn.SCENE_NAMES.length];probs[scene]=confidence;
        return new SceneUiCnn.SceneResult(scene,SceneUiCnn.SCENE_NAMES[scene],confidence,.1f,probs,flags,false,false,boxes);
    }
    static Map<String,List<SceneUiCnn.UiBox>> boxes(String key,float x){
        Map<String,List<SceneUiCnn.UiBox>> b=new HashMap<>();
        b.put(key,Collections.singletonList(new SceneUiCnn.UiBox(key,.99f,x,.7f,x+.05f,.8f)));return b;
    }
    public static void main(String[] args)throws Exception {
        SceneUiCnn standard=SceneUiCnn.get(new Context(new File(args[0])));
        ok(standard.inputResolution().equals("96x128"),"default remains trained resolution");
        for(int width:new int[]{0,95,97,128,256,720,1080,Integer.MAX_VALUE}){
            ok(!SceneUiCnn.isSupportedInputWidth(width),"bounded preset validation");
            try{standard.forInputWidth(width);throw new AssertionError("arbitrary resolution accepted");}catch(IllegalArgumentException expected){}
        }
        try{standard.forwardCoordInput(new float[1],false,false,144);throw new AssertionError("bad tensor accepted");}catch(IllegalArgumentException expected){}
        String[] names={"return_world_720","return_territory_720","hero_list_inactive","tab_stars","tab_awaken",
            "em43_celia_skill_1_720","em48_ulfrid_skill_720","griffith_skill_stop_360"};
        for(String name:names){
            Bitmap bm=load(new File(args[1],name+".raw"));
            SceneUiCnn.SceneResult base=standard.analyzeStandard(bm);
            SceneUiCnn.SceneResult explicit=standard.forInputWidth(96).analyzeStandard(bm);
            ok(base.scene.equals(explicit.scene)&&Arrays.equals(base.sceneProbs,explicit.sceneProbs)&&Arrays.equals(base.flagProbs,explicit.flagProbs),"default exact parity");
            for(int width:new int[]{96,144,192}){
                float[] tensor=SceneUiCnn.makeCoordConvInput(bm,width);int height=width*4/3;
                ok(tensor.length==width*height*5,"selected resolution really reaches RGB+coordinates tensor");
                ok(Math.abs(tensor[3]-.5f/height)<1e-6f&&Math.abs(tensor[4]-.5f/width)<1e-6f,"coordinates normalize to selected size");
                ok(Math.abs(tensor[tensor.length-1]-(width-.5f)/width)<1e-6f,"last x coordinate");
                SceneUiCnn configured=standard.forInputWidth(width);
                ok(configured.inputResolution().equals(width+"x"+height),"immutable configured view");
                long start=System.nanoTime();SceneUiCnn.SceneResult sr=width==96?configured.analyzeStandard(bm):configured.analyze(bm);long elapsed=(System.nanoTime()-start)/1000000L;
                ok(Float.isFinite(sr.sceneConfidence),"finite scene output");
                if(width!=96){
                    ok(sr.boxesByClass.get("nav_hero_button")==base.boxesByClass.get("nav_hero_button")
                        || sameBoxes(sr.boxes("nav_hero_button",0),base.boxes("nav_hero_button",0)),"do not replace standard navigation coordinates");
                    for(int i=0;i<3;i++)ok(sr.flagProbs[i]>=base.flagProbs[i],"standard overlay veto never weakened");
                }
                for(List<SceneUiCnn.UiBox> list:sr.boxesByClass.values())for(SceneUiCnn.UiBox b:list)
                    ok(b.x0>=0&&b.y0>=0&&b.x1<=1&&b.y1<=1&&b.x1>=b.x0&&b.y1>=b.y0,"normalized boxes independent of grid shape");
                System.out.println("MODEL_INPUT "+name+" "+configured.inputResolution()+" "+sr.scene+" "+sr.sceneConfidence+" ms="+elapsed);
            }
            SceneUiCnn.SceneResult automatic=standard.analyze(bm);
            if(!SceneUiCnn.needsResolutionRetry(base))ok(Arrays.equals(base.sceneProbs,automatic.sceneProbs)&&Arrays.equals(base.flagProbs,automatic.flagProbs),"accepted standard result must not be changed");
            System.out.println("AUTO_INPUT "+name+" "+automatic.inputTrace+" -> "+automatic.scene+" recovered="+automatic.resolutionRecovered);
            ok(standard.inputResolution().equals("96x128"),"other configured views never mutate cached standard instance");bm.recycle();
        }
        Map<String,List<SceneUiCnn.UiBox>> empty=new HashMap<>();float[] flags=new float[6];
        SceneUiCnn.SceneResult high=result(7,.99f,flags,empty);
        ok(SceneUiCnn.guardExperimentalResult(result(6,.8f,flags,empty),high).scene.equals("UNKNOWN"),"confident conflict must block, not auto-correct");
        ok(SceneUiCnn.guardExperimentalResult(result(5,.6f,flags,empty),high).scene.equals("UNKNOWN"),"locked boundary cannot be cleared by high-resolution model");
        ok(SceneUiCnn.guardExperimentalResult(result(7,.4f,flags,empty),high).scene.equals("HERO_CARD_SKILL"),"larger input can affect scene result when standard evidence is weak");
        float[] referenceFlags={.6f,.1f,.7f,.1f,.9f,.1f},detailFlags={.1f,.6f,.1f,.9f,.1f,.9f};
        SceneUiCnn.SceneResult merged=SceneUiCnn.guardExperimentalResult(result(7,.4f,referenceFlags,empty),result(7,.99f,detailFlags,empty));
        ok(merged.flagProbs[0]==.6f&&merged.flagProbs[1]==.6f&&merged.flagProbs[2]==.7f&&merged.hasBlockingErrorModal(),"overlay/error union");
        ok(merged.flagProbs[3]==.1f&&merged.flagProbs[4]==.9f&&merged.flagProbs[5]==.1f,"substate flags stay calibrated standard, both open and closed states");
        for(String danger:new String[]{"danger_bm_zone","danger_bottom_spend_btn","danger_equip_remove_replace"}){
            SceneUiCnn.SceneResult union=SceneUiCnn.guardExperimentalResult(result(7,.8f,flags,boxes(danger,.1f)),result(7,.9f,flags,boxes(danger,.7f)));
            ok(union.isTapInsideDangerZone(.12f,.75f)&&union.isTapInsideDangerZone(.72f,.75f),"both danger detections veto taps");
        }
        Map<String,List<SceneUiCnn.UiBox>> nav=boxes("nav_hero_button",.1f);
        SceneUiCnn.SceneResult mergedNav=SceneUiCnn.guardExperimentalResult(result(7,.8f,flags,nav),result(7,.9f,flags,boxes("nav_hero_button",.7f)));
        ok(mergedNav.box("nav_hero_button",.5f).x0==.1f,"uncalibrated dense-grid navigation coordinates never used");
        AutoSceneResolutionTest.main(args);
        GriffithSceneFailureTest.main(args);
        System.out.println("OK scene input presets: actual 96/144/192 tensors, variable convolution/pooling grids, default parity, normalized coordinates, isolated cached model, bounded inputs and standard safety vetoes");
    }
    static boolean sameBoxes(List<SceneUiCnn.UiBox> a,List<SceneUiCnn.UiBox> b){
        if(a.size()!=b.size())return false;for(int i=0;i<a.size();i++){SceneUiCnn.UiBox x=a.get(i),y=b.get(i);if(x.x0!=y.x0||x.y0!=y.y0||x.x1!=y.x1||x.y1!=y.y1||x.score!=y.score)return false;}return true;
    }
}
