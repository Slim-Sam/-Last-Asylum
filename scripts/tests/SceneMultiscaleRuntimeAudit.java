package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.Method;
import java.util.*;

/** Offline audit of actual runtime geometry/safety and automatic selection.
 * No engine actions, no writes to game or profile. Not a phone acceptance test.
 */
public final class SceneMultiscaleRuntimeAudit {
    static final String[] DANGER={"danger_bm_zone","danger_bottom_spend_btn","danger_equip_remove_replace"};
    static boolean inside(SceneUiCnn.SceneResult r,String key,float x,float y){
        for(SceneUiCnn.UiBox b:r.boxes(key,.30f))if(b.contains(x,y,.012f))return true;
        return false;
    }
    static String coverage(SceneUiCnn.SceneResult old,SceneUiCnn.SceneResult next,String key){
        int before=0,after=0,lost=0,added=0;
        for(int y=0;y<=80;y++)for(int x=0;x<=60;x++){
            boolean a=inside(old,key,x/60f,y/80f),b=inside(next,key,x/60f,y/80f);
            if(a)before++;if(b)after++;if(a&&!b)lost++;if(b&&!a)added++;
        }
        return before+","+after+","+lost+","+added;
    }
    static void valid(SceneUiCnn.SceneResult r){
        if(!Float.isFinite(r.sceneConfidence))throw new AssertionError("nonfinite scene");
        for(float f:r.flagProbs)if(!Float.isFinite(f)||f<0||f>1)throw new AssertionError("invalid flag");
        for(List<SceneUiCnn.UiBox> list:r.boxesByClass.values())for(SceneUiCnn.UiBox b:list)
            if(!Float.isFinite(b.x0)||!Float.isFinite(b.y0)||!Float.isFinite(b.x1)||!Float.isFinite(b.y1)
                ||b.x0<0||b.y0<0||b.x1>1||b.y1>1||b.x1<b.x0||b.y1<b.y0)throw new AssertionError("invalid box");
    }
    static String summary(SceneUiCnn.SceneResult r){
        return r.scene+","+r.sceneConfidence+","+r.hasBlockingErrorModal()+","+r.helperOverlayDetected
            +","+r.flagProbs[0]+","+r.flagProbs[1]+","+r.flagProbs[2]+","+r.resolutionRecovered;
    }
    public static void main(String[] args)throws Exception{
        SceneUiCnn old=SceneUiCnn.fromBytes(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[0])));
        SceneUiCnn next=SceneUiCnn.fromBytes(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[1])));
        Method raw=SceneUiCnn.class.getDeclaredMethod("analyzeAtWidth",Bitmap.class,int.class);raw.setAccessible(true);
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(args[2])))){
            int count=in.readInt();
            for(int i=0;i<count;i++){
                String tag=in.readUTF();int w=in.readInt(),h=in.readInt();int[] px=new int[w*h];
                for(int j=0;j<px.length;j++)px[j]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();
                Bitmap bm=new Bitmap(w,h,px);
                for(int width:new int[]{96,144,192,0}){
                    SceneUiCnn.SceneResult a=width==0?old.analyze(bm):(SceneUiCnn.SceneResult)raw.invoke(old,bm,width);
                    SceneUiCnn.SceneResult b=width==0?next.analyze(bm):(SceneUiCnn.SceneResult)raw.invoke(next,bm,width);
                    valid(a);valid(b);
                    String line=i+"\t"+tag+"\t"+width+"\t"+summary(a)+"\t"+summary(b);
                    for(String key:DANGER)line+="\t"+coverage(a,b,key);
                    System.out.println(line);
                }
                bm.recycle();
            }
        }
    }
}
