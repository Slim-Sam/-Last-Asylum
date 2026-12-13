package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import android.content.Context;
import java.io.*;
import java.lang.reflect.*;
import java.nio.file.Files;
import org.json.*;

/** Recorded JPEG sequence across sessions, not a live device replay. No DB writes. */
public class Live53OverlayRecoveryTest {
    static SceneUiCnn scene; static HeroIdCnn hero; static RuTextOcrCnn ocr;
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);}
    static void set(Object o,String n,Object v)throws Exception{Field f=o.getClass().getDeclaredField(n);f.setAccessible(true);f.set(o,v);}
    static Bitmap load(File f)throws Exception{try(DataInputStream in=new DataInputStream(new FileInputStream(f))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static HeroInspectorEngine engine(SceneUiCnn model)throws Exception{
        HeroInspectorEngine e=new HeroInspectorEngine(model,hero,ocr,null,null);
        set(e,"enteredThroughRoster",true);set(e,"curHeroNameRu","Люциус");set(e,"curHeroCode","H14");
        // Exact route point reached when the chart has closed. Earlier equipment
        // and stat reading are covered by the separate full route suite, not
        // fabricated here. Partial sums only establish the tab-entry prerequisite.
        set(e,"subPhase",HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);
        JSONObject stats=new JSONObject();for(String k:new String[]{"attack","health","defense","leadership"})stats.put(k,new JSONObject().put("total",100).put("bonus_sum",100));
        set(e,"curHeroObs",new JSONObject().put("stat_popups",stats));return e;
    }
    static void noRecord(HeroInspectorEngine e,HeroInspectorEngine.PlannedAction p){
        ok(p.completedHeroRecord==null,"No incomplete hero may be published");
        ok(!e.currentPartialHeroRecord().optBoolean("inspection_complete",false),"No false completion");
    }
    static void blocks(SceneUiCnn model,Bitmap b,String label)throws Exception{
        HeroInspectorEngine e=engine(model);HeroInspectorEngine.PlannedAction p=null;
        // Tab veto: six waits (scrolling banner: thirty slower waits); return-to-world route: ten waits.
        for(int i=0;i<45;i++){
            p=e.step(b,label+":"+i);noRecord(e,p);
            ok(p.kind.equals("wait")||p.kind.equals("stop"),label+" cannot dispatch gestures: "+p.decisionReason);
            ok(!e.currentPartialHeroRecord().has("skills"),label+" cannot supply skill data");
            if(p.kind.equals("stop"))break;
        }
        ok(p.kind.equals("stop"),label+" must be bounded");
    }
    public static void main(String[] args)throws Exception{
        Context c=new Context(new File(args[0]));scene=SceneUiCnn.get(c);hero=HeroIdCnn.get(c);ocr=RuTextOcrCnn.get(c);File dir=new File(args[1]);
        SceneUiCnn old=SceneUiCnn.fromBytes(Files.readAllBytes(new File(dir,"baseline.bin").toPath()));
        SceneUiCnn repair=SceneUiCnn.fromBytes(Files.readAllBytes(new File(dir,"repair.bin").toPath()));
        for(String invalid:new String[]{"bad15","bad16","bad17"}){
            boolean rejected=false;
            try{SceneUiCnn.fromBytes(Files.readAllBytes(new File(dir,invalid+".bin").toPath()));}
            catch(IllegalArgumentException expected){rejected=true;}
            ok(rejected,"Reject malformed residual tensor count/shape: "+invalid);
        }
        SceneUiCnn zero=SceneUiCnn.fromBytes(Files.readAllBytes(new File(dir,"zero_residual.bin").toPath()));
        Bitmap zeroFrame=load(new File(dir,"lucius_stats_a_640.raw"));
        ok(java.util.Arrays.equals(zero.analyze(zeroFrame).flagProbs,old.analyze(zeroFrame).flagProbs),"Zero residual is exactly backward compatible");
        // RED proof from the exact published53 asset, not an injected flag.
        for(String id:new String[]{"a","b"}){
            Bitmap b=load(new File(dir,"lucius_stats_"+id+"_640.raw"));
            SceneUiCnn.SceneResult r=old.analyze(b);
            ok(r.scene.equals("HERO_CARD_STATS")&&r.sceneConfidence>.99f,"Recorded clean card remains high-confidence");
            ok(!r.helperOverlayDetected&&r.flag("overlay_system_or_helper")>=.55f&&!RuTextOcrCnn.hasScrollingTopBanner(b),"Published53 reproduces wrong neural overlay veto");
            blocks(old,b,"old_false_positive_"+id);
        }
        JSONArray auditNames=new JSONArray(new String(Files.readAllBytes(new File(dir,"audit_names.json").toPath()),"UTF-8"));
        ok(auditNames.length()==14,"All original wait/stop miniatures must participate");
        for(int i=0;i<auditNames.length();i++){
            Bitmap b=load(new File(dir,auditNames.getString(i)));
            SceneUiCnn.SceneResult before=old.analyze(b),after=scene.analyze(b);
            ok(before.flag("overlay_system_or_helper")>=.55f,"Original saved mini reproduces old veto (not a resize)");
            ok(after.flag("overlay_system_or_helper")<.55f,"Post-fit correlated mini audit recovers: "+auditNames.getString(i));
            HeroInspectorEngine e=engine(scene);HeroInspectorEngine.PlannedAction p=e.step(b,"mini:"+i);noRecord(e,p);
            ok(p.kind.equals("tap")&&p.targetLabel.equals("Вкладка «Звёзды»"),"Mini resumes exact tab route");
        }
        for(int inputWidth:new int[]{96,144,192}){
            Bitmap b=load(new File(dir,"lucius_stats_a_640.raw"));float[] x=SceneUiCnn.makeCoordConvInput(b,inputWidth);
            SceneUiCnn.SceneResult before=old.forInputWidth(inputWidth).forwardCoordInput(x,false,false,inputWidth);
            // Bitwise lineage of the repair itself (as published, e711057); the shipped model since finding 39
            // differs only in scene tensors 8-11 and is checked against it right below.
            SceneUiCnn.SceneResult after=repair.forInputWidth(inputWidth).forwardCoordInput(x,false,false,inputWidth);
            SceneUiCnn.SceneResult live=scene.forInputWidth(inputWidth).forwardCoordInput(x,false,false,inputWidth);
            ok(java.util.Arrays.equals(before.sceneProbs,after.sceneProbs),"All scene logits/probabilities stay bitwise identical at every model width");
            ok(live.scene.equals(after.scene)&&Math.abs(live.flagProbs[0]-after.flagProbs[0])<.10f&&live.flag("overlay_system_or_helper")<.20f,"Shipped model keeps the repaired answer");
            for(String name:SceneUiCnn.BOX_CLASSES){
                java.util.List<SceneUiCnn.UiBox> a=after.boxes(name,0),z=live.boxes(name,0);
                ok(a.size()==z.size(),"Shipped model: detections unchanged");
                for(int n=0;n<a.size();n++)ok(a.get(n).score==z.get(n).score&&a.get(n).x0==z.get(n).x0&&a.get(n).y1==z.get(n).y1,"Shipped model: boxes bitwise unchanged");
            }
            for(int flag=1;flag<6;flag++)ok(before.flagProbs[flag]==after.flagProbs[flag],"Other safety flags frozen");
            for(String name:SceneUiCnn.BOX_CLASSES){
                java.util.List<SceneUiCnn.UiBox> a=before.boxes(name,0),z=after.boxes(name,0);
                ok(a.size()==z.size(),"All danger/navigation detections retained");
                for(int n=0;n<a.size();n++)ok(a.get(n).score==z.get(n).score&&a.get(n).x0==z.get(n).x0&&a.get(n).y0==z.get(n).y0&&a.get(n).x1==z.get(n).x1&&a.get(n).y1==z.get(n).y1,"All decoded coordinates bitwise frozen");
            }
            ok(after.flag("overlay_system_or_helper")<.20f,"Residual must survive forInputWidth cloning");
        }
        for(int width:new int[]{360,640,720,1080})for(String id:new String[]{"a","b"}){
            Bitmap stats=load(new File(dir,"lucius_stats_"+id+"_"+width+".raw"));
            SceneUiCnn.SceneResult r=scene.analyze(stats);
            System.out.println("clean "+id+" width="+width+" system_helper="+r.flag("overlay_system_or_helper")+" scene="+r.scene+" trace="+r.inputTrace);
            ok(r.flag("overlay_system_or_helper")<.20f&&!r.helperOverlayDetected,"Clean Lucius must no longer trigger overlay veto");
            ok(r.scene.equals("HERO_CARD_STATS")&&r.sceneConfidence>.99f,"Do not fabricate/alter scene confidence");
            HeroInspectorEngine e=engine(scene);
            HeroInspectorEngine.PlannedAction p=e.step(stats,"stats:"+id+":"+width);noRecord(e,p);
            ok(p.kind.equals("tap")&&p.targetLabel.equals("Вкладка «Звёзды»"),"After chart closes, dispatch actual STARS: "+p.decisionReason);
            Bitmap stars=load(new File(dir,"lucius_stars_"+width+".raw"));
            p=e.step(stars,"stars:"+id+":"+width);noRecord(e,p);
            ok(p.kind.equals("tap")&&p.targetLabel.equals("Вкладка «Навык»"),"Confirm real stars arrival then dispatch SKILL: "+p.decisionReason);
            // Lost gesture: displaying STARS must not be mistaken for SKILL arrival.
            p=e.step(stars,"not_arrived:"+id+":"+width);noRecord(e,p);
            ok(p.kind.equals("wait")&&!e.currentPartialHeroRecord().has("skills"),"Dispatched tap is not arrival proof");
            Bitmap skillA=load(new File(dir,"lucius_skill_a.raw")),skillB=load(new File(dir,"lucius_skill_b.raw"));
            p=e.step(skillA,"skillA:"+id+":"+width);noRecord(e,p);
            ok(p.kind.equals("wait")&&!e.currentPartialHeroRecord().has("skills"),"First JPEG skill observation cannot publish levels");
            p=e.step(skillB,"skillB:"+id+":"+width);noRecord(e,p);
            // 1.0.59: the second frame confirms the tab and the first description read of the
            // selected skill 1; the third confirms Lv.11/30 and selects skill 2. No skills yet.
            ok(p.kind.equals("wait")&&e.currentPartialHeroRecord().has("skill_tab_confirmation")&&!e.currentPartialHeroRecord().has("skills"),"Second matching observation confirms the tab: "+p.decisionReason);
            p=e.step(skillA,"skillA2:"+id+":"+width);noRecord(e,p);
            ok(p.kind.equals("tap")&&p.targetLabel.equals("Значок навыка 2")&&!e.currentPartialHeroRecord().has("skills"),"Skill 1 confirmed from its description, select skill 2: "+p.decisionReason);
        }
        for(String name:new String[]{"real_city_overlay","real_daskal_overlay","real_locked_overlay","synthetic_helper_pill","synthetic_system_volume"}){
            Bitmap b=load(new File(dir,name+".raw"));SceneUiCnn.SceneResult r=scene.analyze(b);
            System.out.println("overlay "+name+" system_helper="+r.flag("overlay_system_or_helper"));
            ok(r.flag("overlay_system_or_helper")>=.55f||r.helperOverlayDetected,"Real/synthetic overlay retained: "+name);
            blocks(scene,b,name);
        }
        blocks(scene,load(new File(dir,"marlena_awaken_banner.raw")),"real_scrolling_banner");
        blocks(scene,load(new File(dir,"error_1019.raw")),"real_error1019");
        // 11.12 (1.0.59): the game's news ticker stayed over Марлена's card through six quick waits and
        // stopped the run. Real device frame: the banner gets thirty 1 s waits, then still stops.
        Bitmap ticker=load(new File(dir,"marlena_card_banner_1211.raw"));
        ok(RuTextOcrCnn.hasScrollingTopBanner(ticker),"11.12 frame shows the scrolling banner");
        {
            HeroInspectorEngine e=engine(scene);HeroInspectorEngine.PlannedAction p=null;
            for(int i=0;i<=HeroInspectorEngine.MAX_BANNER_WAITS;i++){
                p=e.step(ticker,"ticker:"+i);noRecord(e,p);
                if(i<HeroInspectorEngine.MAX_BANNER_WAITS)ok(p.kind.equals("wait")&&p.durationMs==HeroInspectorEngine.BANNER_WAIT_MS,"Banner waits longer, not six quick frames ("+i+"): "+p.kind+" "+p.decisionReason);
            }
            ok(p.kind.equals("stop")&&!e.currentPartialHeroRecord().has("skills"),"A banner that never leaves still stops: "+p.decisionReason);
        }
        // Finding 26: the same ticker on the main screen hides the shop button, which failed HUD verification
        // (CNN: CITY 0.52 on a real WORLD frame) and stopped at once. Real 11.12 WORLD frame + the real ticker
        // strip from the card frame above (composite). The destination icon proves the undimmed HUD instead.
        {
            Bitmap clean=load(new File(dir,"world_clean_1211.raw")),bannerWorld=load(new File(dir,"world_banner_composite_1211.raw"));
            ok(!RuTextOcrCnn.hasScrollingTopBanner(clean)&&SceneUiCnn.locateMainHudHeroButton(clean)!=null,"Clean WORLD frame: HUD confirmed, no ticker");
            ok(RuTextOcrCnn.hasScrollingTopBanner(bannerWorld),"Composite shows the ticker");
            SceneUiCnn.SceneResult br=scene.analyze(bannerWorld);
            // CITY/WORLD under the ticker is the CNN's lean (this WORLD frame reads CITY); the Hero button is the same.
            ok(SceneUiCnn.locateMainHudHeroButton(bannerWorld)!=null&&("WORLD_MAP".equals(br.scene)||"CITY".equals(br.scene))&&br.sceneConfidence>=.9f,"Ticker over the HUD: main screen still confirmed: "+br.scene+" "+br.sceneConfidence);
            HeroInspectorEngine land=new HeroInspectorEngine(scene,hero,ocr,null,null);HeroInspectorEngine.PlannedAction p=null;
            for(int i=0;i<3;i++){p=land.step(bannerWorld,"world_ticker:"+i);
                ok(p.kind.equals("wait")&&p.durationMs==HeroInspectorEngine.BANNER_WAIT_MS,"Ticker on start screen waits without tapping ("+i+"): "+p.kind+" "+p.decisionReason);}
            p=land.step(clean,"world_clean");
            ok(p.kind.equals("tap")&&"Кнопка «Герой»".equals(p.targetLabel),"Ticker gone -> Hero button: "+p.kind+" "+p.decisionReason);
            HeroInspectorEngine stuck=new HeroInspectorEngine(scene,hero,ocr,null,null);
            for(int i=0;i<=HeroInspectorEngine.MAX_BANNER_WAITS;i++)p=stuck.step(bannerWorld,"world_stuck:"+i);
            ok(p.kind.equals("stop"),"Ticker that never leaves the start screen stops: "+p.decisionReason);
            // Dimmed HUD under the ticker (a modal) must still fail: darken everything except the ticker strip.
            int bw=bannerWorld.getWidth(),bh=bannerWorld.getHeight();int[] px=new int[bw*bh];bannerWorld.getPixels(px,0,bw,0,0,bw,bh);
            for(int y=Math.round(.12f*bh);y<bh;y++)for(int x=0;x<bw;x++){int q=px[y*bw+x];px[y*bw+x]=0xff000000|((((q>>16)&255)*2/5)<<16)|((((q>>8)&255)*2/5)<<8)|((q&255)*2/5);}
            Bitmap dimmed=new Bitmap(bw,bh,px);
            ok(SceneUiCnn.locateMainHudHeroButton(dimmed)==null,"Dimmed HUD under the ticker is not accepted");
        }
        // Finding 27: the destination-icon templates (20:9) never matched 16:9 frames, so the final return
        // to the world could not be confirmed on the current 720x1280 phone. Real 16:9 WORLD (11.12) and CITY (08.12).
        {
            Bitmap world16=load(new File(dir,"world_clean_1211.raw")),city16=load(new File(dir,"city_clean_1208.raw"));
            ok("WORLD_MAP".equals(SceneUiCnn.confirmedMainHudScene(world16)),"16:9 WORLD destination icon confirmed: "+SceneUiCnn.confirmedMainHudScene(world16));
            ok("CITY".equals(SceneUiCnn.confirmedMainHudScene(city16)),"16:9 CITY destination icon confirmed: "+SceneUiCnn.confirmedMainHudScene(city16));
            ok("WORLD_MAP".equals(SceneUiCnn.confirmedMainHudScene(load(new File(dir,"world_banner_composite_1211.raw")))),"Destination icon unaffected by the ticker");
            HeroInspectorEngine ret=new HeroInspectorEngine(scene,hero,ocr,null,null);set(ret,"enteredThroughRoster",true);set(ret,"returningToWorld",true);
            HeroInspectorEngine.PlannedAction p=ret.step(city16,"return_city16");
            ok(p.kind.equals("tap")&&"Кнопка «Мир»".equals(p.targetLabel),"16:9 territory after the roster -> «Мир»: "+p.kind+" "+p.decisionReason);
            p=ret.step(world16,"return_world16");
            ok(p.kind.equals("finish"),"16:9 world confirmed -> run finishes: "+p.kind+" "+p.decisionReason);
        }
        // Explicit diagnostics; helper pixels and system overlay keep the six-wait budget, the banner its own.
        Bitmap b=load(new File(dir,"lucius_stats_a_640.raw"));SceneUiCnn.SceneResult clear=scene.analyze(b);
        Method analyzed=HeroInspectorEngine.class.getDeclaredMethod("stepAnalyzed",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);analyzed.setAccessible(true);
        for(int source=0;source<3;source++){
            float[] flags=clear.flagProbs.clone();if(source==0)flags[0]=.6f;if(source==1)flags[2]=.6f;
            SceneUiCnn.SceneResult veto=new SceneUiCnn.SceneResult(clear.sceneIdx,clear.scene,clear.sceneConfidence,clear.runnerUpConfidence,clear.sceneProbs,flags,false,source==2,clear.boxesByClass);
            HeroInspectorEngine e=engine(scene);
            int budget=source==1?HeroInspectorEngine.MAX_BANNER_WAITS:6;long ms=source==1?HeroInspectorEngine.BANNER_WAIT_MS:450L;
            for(int i=0;i<=budget;i++){
                HeroInspectorEngine.PlannedAction p=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,veto,"veto:"+source+":"+i);
                noRecord(e,p);ok(p.kind.equals(i<budget?"wait":"stop"),"Never weaken veto budget");
                if(i<budget)ok(p.durationMs==ms,"Wait length for source "+source+": "+p.durationMs);
                ok(p.decisionReason.contains("system_helper_cnn=")&&p.decisionReason.contains("scrolling_banner_pixels="),"Report independent veto evidence");
                ok(p.seenSummary.contains("systemHelperCnn=")&&p.seenSummary.contains("helperPixels="),"Saved log contains previously missing flags");
            }
        }
        // A cleared frame resets the banner budget; a later banner starts again from 1.
        {
            float[] flags=clear.flagProbs.clone();flags[2]=.6f;
            SceneUiCnn.SceneResult veto=new SceneUiCnn.SceneResult(clear.sceneIdx,clear.scene,clear.sceneConfidence,clear.runnerUpConfidence,clear.sceneProbs,flags,false,false,clear.boxesByClass);
            HeroInspectorEngine e=engine(scene);HeroInspectorEngine.PlannedAction p=null;
            for(int i=0;i<10;i++)p=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,veto,"veto_reset:"+i);
            ok(p.decisionReason.contains("(10/"+HeroInspectorEngine.MAX_BANNER_WAITS+")"),"Banner counter: "+p.decisionReason);
            p=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,clear,"clear");noRecord(e,p);
            ok(!p.decisionReason.contains("перекрыт"),"Clear frame is not vetoed: "+p.decisionReason);
            p=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,veto,"veto_again");
            ok(p.kind.equals("wait")&&p.decisionReason.contains("(1/"+HeroInspectorEngine.MAX_BANNER_WAITS+")"),"Budget resets after a clear frame: "+p.decisionReason);
        }
        System.out.println("PASS live53 overlay: published53 RED reproduced; actual corrected model stats->stars->two skill frames; lost gesture; real/synthetic overlays/error/banner block; no completion/DB publication. JPEG derivatives, NOT device acceptance.");
    }
}
