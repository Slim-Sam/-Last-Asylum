package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import android.content.Context;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.json.*;

/** Real engine/identity OCR, scene injections model a failed stats window.
 * Does not drive Android/the game or claim independent captures for copied pixels.
 */
public class StatReadSkipTest {
    static HeroIdCnn hero;static RuTextOcrCnn ocr;static SceneUiCnn scene;
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);}
    static void set(HeroInspectorEngine e,String n,Object x)throws Exception{Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);f.set(e,x);}
    static Object get(HeroInspectorEngine e,String n)throws Exception{Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);return f.get(e);}
    static Bitmap load(File f)throws Exception{try(DataInputStream in=new DataInputStream(new FileInputStream(f))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static SceneUiCnn.SceneResult result(int index){return new SceneUiCnn.SceneResult(index,SceneUiCnn.SCENE_NAMES[index],.99f,.01f,new float[13],new float[6],false,false,new HashMap<String,List<SceneUiCnn.UiBox>>());}
    static HeroInspectorEngine.PlannedAction step(HeroInspectorEngine e,Bitmap b,SceneUiCnn.SceneResult r,String source)throws Exception{
        Method m=HeroInspectorEngine.class.getDeclaredMethod("stepAnalyzed",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);m.setAccessible(true);
        return (HeroInspectorEngine.PlannedAction)m.invoke(e,b,r,source);
    }
    static HeroInspectorEngine failing(Bitmap bm,String source)throws Exception{
        HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);
        int id=ocr.readHeroName(bm).heroClassIdx;ok(id>0,"real fixture identity");
        set(e,"enteredThroughRoster",true);set(e,"curHeroCode",HeroIdCnn.HERO_CODES[id]);set(e,"curHeroId",HeroIdCnn.HERO_IDS[id]);set(e,"curHeroNameRu",HeroIdCnn.HERO_NAMES_RU[id]);
        JSONObject obs=new JSONObject().put("chart_pages",new JSONArray().put("raw OCR page"))
            .put("stat_sum_checks",new JSONObject().put("health",new JSONObject().put("total",100).put("bonus_sum",90).put("difference",10)));
        set(e,"curHeroObs",obs);set(e,"subPhase",HeroInspectorEngine.HeroSubPhase.STAT_POPUPS);
        set(e,"statPopupOpen",true);set(e,"statPopupOcclusionRetries",99);
        HeroInspectorEngine.PlannedAction p=step(e,bm,result(9),source); // No localized popup box after bounded retries.
        ok(p.kind.equals("wait")&&p.completedHeroRecord==null,"read failure records diagnostic and waits, not STOP or commit");
        ok(e.currentPartialHeroRecord()==null&&e.statReadErrorCount()==1,"rejected hero is report-only");
        JSONObject d=e.currentStatReadDiagnostic();ok(d.getString("phase").equals("STAT_POPUPS")&&!d.getBoolean("database_write"),"typed diagnostic");
        ok(d.getJSONObject("observations").getJSONObject("stat_sum_checks").getJSONObject("health").getInt("difference")==10,"actual discrepancy not rounded away");
        d.getJSONObject("observations").put("mutated",true);obs.put("late_mutation",true);
        ok(!e.currentStatReadDiagnostic().getJSONObject("observations").has("mutated")&&!e.currentStatReadDiagnostic().getJSONObject("observations").has("late_mutation"),"immutable diagnostic copy");
        return e;
    }
    public static void main(String[] args)throws Exception{
        Context c=new Context(new File(args[0]));scene=SceneUiCnn.get(c);hero=HeroIdCnn.get(c);ocr=RuTextOcrCnn.get(c);
        Bitmap card=load(new File(args[1],"card_03.raw"));
        int[] damagedPixels=new int[card.getWidth()*card.getHeight()];card.getPixels(damagedPixels,0,card.getWidth(),0,0,card.getWidth(),card.getHeight());
        for(float[] box:RuTextOcrCnn.locateCardStatBoxes(card).values())
            for(int y=Math.max(0,(int)(box[1]*card.getHeight()));y<Math.min(card.getHeight(),(int)(box[3]*card.getHeight()));y++)
                for(int x=Math.max(0,(int)(box[0]*card.getWidth()));x<Math.min(card.getWidth(),(int)(box[2]*card.getWidth()));x++)damagedPixels[y*card.getWidth()+x]=0xff000000;
        Bitmap unreadable=new Bitmap(card.getWidth(),card.getHeight(),damagedPixels);
        ok(!ocr.readCardStats(unreadable).crossCheckedOk,"synthetic erased numbers really fail OCR, not an injected error flag");
        HeroInspectorEngine summary=new HeroInspectorEngine(scene,hero,ocr,null,null);set(summary,"enteredThroughRoster",true);
        HeroInspectorEngine.PlannedAction summaryFailure=step(summary,unreadable,result(4),"summary-error");
        ok(summaryFailure.kind.equals("wait")&&summary.currentStatReadDiagnostic()!=null&&summary.currentPartialHeroRecord()==null,
            "summary numeric failure after real identity resolution must be report-only: "+summaryFailure.decisionReason);
        HeroInspectorEngine.PlannedAction summarySkip=step(summary,card,result(4),"summary-recovery");
        ok(summarySkip.kind.equals("stop")&&summarySkip.completedHeroRecord==null,"unreadable summary cannot bypass locked-preview boundary without independent ownership proof");
        File ownershipDir=new File(args[1],"ownership-cache");ownershipDir.mkdirs();
        VerifiedEquipmentCache ownedCache=new VerifiedEquipmentCache(ownershipDir);
        int ownedId=ocr.readHeroName(card).heroClassIdx;String ownedCode=HeroIdCnn.HERO_CODES[ownedId];
        JSONObject oldVerified=new JSONObject().put("hero_code",ownedCode).put("inspection_complete",true).put("attack","old verified value");
        ownedCache.putVerifiedHero(ownedCode,"1","150",new boolean[4],new float[4][],new String[4],false,null,oldVerified);
        String oldSnapshot=ownedCache.getVerifiedHeroSnapshot(ownedCode).toString();
        HeroInspectorEngine knownSummary=new HeroInspectorEngine(scene,hero,ocr,null,ownedCache);set(knownSummary,"enteredThroughRoster",true);
        ok(step(knownSummary,unreadable,result(4),"known-summary-error").kind.equals("wait"),"known-owned summary failure is recorded");
        HeroInspectorEngine.PlannedAction knownSkip=step(knownSummary,card,result(4),"known-summary-recovery");
        ok(knownSkip.kind.equals("tap")&&knownSkip.completedHeroRecord==null,"previous complete ownership proof allows safe skip, not reusing old numbers as new readings");
        ok(ownedCache.getVerifiedHeroSnapshot(ownedCode).toString().equals(oldSnapshot),"old verified snapshot is not overwritten by failed stat read");
        HeroInspectorEngine e=failing(card,"failed:1");String code=(String)get(e,"curHeroCode");
        ok(step(e,card,result(4),"failed:1").kind.equals("wait"),"same source cannot authorize skip");
        ok(step(e,card,result(10),"new:2").kind.equals("back"),"only positively recognized stat dialog can close");
        HeroInspectorEngine.PlannedAction next=step(e,card,result(4),"new:3");
        ok(next.kind.equals("tap")&&next.targetLabel.equals("Стрелка следующего героя «>»")&&next.completedHeroRecord==null,"safe skip uses observed arrow without hero record: "+next.decisionReason);
        ok(e.statReadSkippedCount()==1&&e.getVisitedHeroCodes().contains(code)&&e.currentPartialHeroRecord()==null,"skip is counted separately and prevents cycles");
        ok(step(e,card,result(4),"ignored:4").completedHeroRecord==null,"ignored arrow never commits rejected hero");
        Bitmap second=load(new File(args[1],"card_04.raw"));
        HeroInspectorEngine.PlannedAction resume=step(e,second,result(4),"next:5");
        ok(!resume.kind.equals("stop")&&e.currentPartialHeroRecord()!=null,"next actual hero resumes normal inspection: "+resume.decisionReason);
        ok(!e.currentPartialHeroRecord().has("stat_sum_checks")&&e.statReadErrorCount()==1,"bad hero numbers never bleed into next hero");
        // A second independent hero failure is collected in the SAME traversal.
        set(e,"subPhase",HeroInspectorEngine.HeroSubPhase.STAT_POPUPS);set(e,"statPopupOpen",true);set(e,"statPopupOcclusionRetries",99);
        ok(step(e,second,result(9),"second-failure").kind.equals("wait")&&e.statReadErrorCount()==2,"collect multiple heroes, not just first failure");
        ok(step(e,second,result(4),"second-next").completedHeroRecord==null,"second failed hero never commits");
        for(String mode:new String[]{"identity","locked","unknown","overlay","danger","no_arrow","same_source"}){
            HeroInspectorEngine negative=failing(card,"bad");SceneUiCnn.SceneResult r=result(4);Bitmap image=card;
            if(mode.equals("identity"))image=second;
            if(mode.equals("locked"))r=result(5);
            if(mode.equals("unknown"))r=result(0);
            if(mode.equals("overlay"))r=new SceneUiCnn.SceneResult(4,"HERO_CARD_STATS",.99f,.01f,new float[13],new float[]{.9f,0,0,0,0,0},false,true,new HashMap<String,List<SceneUiCnn.UiBox>>());
            if(mode.equals("danger")){
                Map<String,List<SceneUiCnn.UiBox>> boxes=new HashMap<>();boxes.put("danger_bm_zone",Collections.singletonList(new SceneUiCnn.UiBox("danger_bm_zone",.99f,0,0,1,1)));
                r=new SceneUiCnn.SceneResult(4,"HERO_CARD_STATS",.99f,.01f,new float[13],new float[6],false,false,boxes);
            }
            if(mode.equals("no_arrow")){
                int[] px=new int[card.getWidth()*card.getHeight()];card.getPixels(px,0,card.getWidth(),0,0,card.getWidth(),card.getHeight());
                for(int y=card.getHeight()/4;y<card.getHeight()*3/4;y++)for(int x=card.getWidth()*85/100;x<card.getWidth();x++)px[y*card.getWidth()+x]=0xff000000;
                image=new Bitmap(card.getWidth(),card.getHeight(),px);
            }
            HeroInspectorEngine.PlannedAction p=null;
            for(int i=0;i<8;i++){
                p=step(negative,image,r,mode.equals("same_source")?"bad":"new:"+i);
                ok(!p.kind.equals("tap")&&!p.kind.equals("back")&&p.completedHeroRecord==null,"forbidden recovery must not gesture/write: "+mode);
                if(p.kind.equals("stop"))break;
            }
            ok(p.kind.equals("stop"),"bounded refusal: "+mode);
        }
        HeroInspectorEngine blocked=failing(card,"modal");SceneUiCnn.SceneResult modal=new SceneUiCnn.SceneResult(0,"UNKNOWN",.99f,.01f,new float[13],new float[]{0,1,0,0,0,0},true,false,new HashMap<String,List<SceneUiCnn.UiBox>>());
        ok(step(blocked,card,modal,"modal:new").kind.equals("stop"),"real modal gate is not converted to a skip");
        System.out.println("PASS stat-read skip: actual dispatcher/identity OCR, report-only snapshots, multiple heroes, fresh-frame bounded recovery, observed arrow, no incomplete records, all safety negatives");
    }
}
