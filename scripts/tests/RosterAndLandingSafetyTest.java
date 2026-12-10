package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.json.*;

/** Real engine and model, synthetic grid/scene injections; no Android or game gestures. */
public class RosterAndLandingSafetyTest {
    static void ok(boolean x,String message){if(!x)throw new AssertionError(message);}
    static Bitmap load(File f)throws Exception {try(DataInputStream in=new DataInputStream(new FileInputStream(f))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static HeroIdCnn.GridDetection card(int id,int col,float y){
        float x=.12f+.24f*col;return new HeroIdCnn.GridDetection(col,x-.10f,y-.07f,x+.10f,y+.07f,
            new HeroIdCnn.HeroMatch(id,.99f,.01f,0,0,new float[1],new float[1]));
    }
    static HeroInspectorEngine.PlannedAction rewind(HeroInspectorEngine e,List<HeroIdCnn.GridDetection> cards)throws Exception{
        Method m=HeroInspectorEngine.class.getDeclaredMethod("rewindRoster",List.class,String.class);m.setAccessible(true);
        return (HeroInspectorEngine.PlannedAction)m.invoke(e,cards,"test");
    }
    static HeroInspectorEngine.PlannedAction land(HeroInspectorEngine e,Bitmap b,SceneUiCnn.SceneResult s)throws Exception{
        Method m=HeroInspectorEngine.class.getDeclaredMethod("stepLandingToFirstHero",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);m.setAccessible(true);
        return (HeroInspectorEngine.PlannedAction)m.invoke(e,b,s,"test");
    }
    static SceneUiCnn.SceneResult world(boolean overlay){
        Map<String,List<SceneUiCnn.UiBox>> boxes=new HashMap<>();
        boxes.put("nav_hero_button",Collections.singletonList(new SceneUiCnn.UiBox("nav_hero_button",.99f,.05f,.9f,.15f,.97f)));
        return new SceneUiCnn.SceneResult(2,"WORLD_MAP",.99f,.01f,new float[13],new float[6],false,overlay,boxes);
    }
    static void set(HeroInspectorEngine e,String n,Object value)throws Exception {
        Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);f.set(e,value);
    }
    static Object get(HeroInspectorEngine e,String n)throws Exception {
        Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);return f.get(e);
    }
    static HeroInspectorEngine.PlannedAction invoke(HeroInspectorEngine e,String name,Class<?>[] types,Object... args)throws Exception {
        Method m=HeroInspectorEngine.class.getDeclaredMethod(name,types);m.setAccessible(true);
        return (HeroInspectorEngine.PlannedAction)m.invoke(e,args);
    }
    static SceneUiCnn.SceneResult cardScene(boolean danger) {
        Map<String,List<SceneUiCnn.UiBox>> boxes=new HashMap<>();
        boxes.put("nav_next_hero",Collections.singletonList(new SceneUiCnn.UiBox("nav_next_hero",.99f,.90f,.45f,.96f,.51f)));
        if(danger)boxes.put("danger_bm_zone",Collections.singletonList(new SceneUiCnn.UiBox("danger_bm_zone",.99f,.90f,.45f,.96f,.51f)));
        return new SceneUiCnn.SceneResult(2,"HERO_CARD_STATS",.99f,.01f,new float[13],new float[6],false,false,boxes);
    }
    static JSONObject completeHero()throws Exception {
        JSONObject stats=new JSONObject();for(String key:new String[]{"attack","health","defense","leadership"})stats.put(key,new JSONObject().put("total",100).put("bonus_sum",100));
        return new JSONObject().put("hero_code","H01").put("name","Марлена").put("rarity","UR").put("stat_popups",stats)
            .put("skills",new JSONObject().put("levels",new JSONArray("[2,2,2,2,1]")).put("stars",new JSONArray("[0,0,0,0,0]"))
                .put("max_level",30).put("slot5_unlocked",true));
    }
    public static void main(String[] args)throws Exception {
        Context c=new Context(new File(args[0]));SceneUiCnn scene=SceneUiCnn.get(c);HeroIdCnn hero=HeroIdCnn.get(c);RuTextOcrCnn ocr=RuTextOcrCnn.get(c);
        HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);
        List<HeroIdCnn.GridDetection> initial=Arrays.asList(card(1,0,.26f),card(2,1,.44f),card(3,2,.63f),card(6,3,.63f));
        List<HeroIdCnn.GridDetection> lower=Arrays.asList(card(3,2,.26f),card(6,3,.26f),card(4,1,.44f),card(5,0,.63f));
        HeroInspectorEngine.PlannedAction down=rewind(e,initial);
        ok("swipe".equals(down.kind)&&Math.abs(down.x0-initial.get(2).tapX)<.0001&&Math.abs(down.y0-.63f)<.001&&down.y1<down.y0,"probe starts at recognized card center, points down roster");
        HeroInspectorEngine.PlannedAction up=rewind(e,lower);
        ok("swipe".equals(up.kind)&&Math.abs(up.x0-lower.get(2).tapX)<.0001&&Math.abs(up.y0-.44f)<.001&&up.y1>up.y0,"return starts at recognized card center, not row gutter");
        ok("swipe".equals(rewind(e,lower).kind),"one unchanged return retries");
        ok("stop".equals(rewind(e,lower).kind),"two unchanged returns without movement cannot claim top");
        ok(HeroInspectorEngine.rosterMotion(initial,lower)==-1 && HeroInspectorEngine.rosterMotion(lower,initial)==1,"match two distinct portraits to establish direction");
        List<HeroIdCnn.GridDetection> jitter=Arrays.asList(card(1,0,.27f),card(2,1,.45f),card(3,2,.64f),card(6,3,.64f));
        ok(HeroInspectorEngine.rosterMotion(initial,jitter)==0,"detector jitter is not motion");
        List<HeroIdCnn.GridDetection> duplicates=Arrays.asList(card(3,2,.20f),card(3,2,.26f),card(6,3,.26f));
        ok(HeroInspectorEngine.rosterMotion(initial,duplicates)==0,"duplicate classifications cannot establish motion");
        List<HeroIdCnn.GridDetection> crossDuplicate=Arrays.asList(card(3,2,.26f),card(3,0,.26f),card(6,3,.26f));
        ok(HeroInspectorEngine.rosterMotion(initial,crossDuplicate)==0,"same predicted hero in another column is not independent evidence");
        HeroInspectorEngine noCards=new HeroInspectorEngine(scene,hero,ocr,null,null);
        ok("stop".equals(rewind(noCards,Arrays.asList(card(1,0,.20f)) ).kind),"no card in safe starting region stops without gesture");
        HeroInspectorEngine normal=new HeroInspectorEngine(scene,hero,ocr,null,null);
        rewind(normal,initial);rewind(normal,lower);rewind(normal,initial);rewind(normal,initial);
        ok(rewind(normal,initial)==null,"movement back to top plus two stable frames allows boundary");
        Bitmap fixtureTop=load(new File(args[1],"fixture_top.raw")), fixtureMid=load(new File(args[1],"fixture_mid.raw"));
        List<HeroIdCnn.GridDetection> ft=hero.scanHeroListGrid(fixtureTop,.78f),fm=hero.scanHeroListGrid(fixtureMid,.78f);
        ok(HeroInspectorEngine.rosterMotion(ft,fm)==-1 && HeroInspectorEngine.rosterMotion(fm,ft)==1,"synthetically shifted fixture matches directional motion");
        Bitmap blank=new Bitmap(720,1280,new int[720*1280]);
        ok("stop".equals(land(e,blank,world(false)).kind),"fabricated confident map and box cannot tap blank frame");
        ok("stop".equals(land(e,fixtureTop,world(false)).kind),"confident map misclassification cannot tap roster as HUD");
        // A confident CNN box and a remembered fixed position must not authorize
        // a blind arrow tap. Synthetic glyph validates only the control flow.
        Class<?>[] tapTypes={Bitmap.class,SceneUiCnn.SceneResult.class,String.class,String.class};
        HeroInspectorEngine arrowEngine=new HeroInspectorEngine(scene,hero,ocr,null,null);
        ok("stop".equals(invoke(arrowEngine,"safeNextHeroTap",tapTypes,blank,cardScene(false),"test","go").kind),"CNN box without optical arrow cannot authorize tap");
        int[] arrowPixels=new int[720*1280];Arrays.fill(arrowPixels,0xff000000);
        for(int y=605;y<638;y++)for(int x=658;x<683;x++)arrowPixels[y*720+x]=0xffffffff;
        Bitmap syntheticArrow=new Bitmap(720,1280,arrowPixels);
        ok(HeroScreen.nextButton(syntheticArrow)!=null,"synthetic optical witness detected");
        ok("tap".equals(invoke(arrowEngine,"safeNextHeroTap",tapTypes,syntheticArrow,cardScene(false),"test","go").kind),"detected location can pass existing safety checks");
        ok("stop".equals(invoke(arrowEngine,"safeNextHeroTap",tapTypes,syntheticArrow,cardScene(true),"test","go").kind),"detected location inside danger zone remains vetoed");
        Class<?>[] advanceTypes={Bitmap.class,SceneUiCnn.SceneResult.class,String.class};
        HeroInspectorEngine advance=new HeroInspectorEngine(scene,hero,ocr,null,null);
        JSONObject complete=completeHero();set(advance,"curHeroObs",complete);set(advance,"curHeroCode","H01");set(advance,"curHeroNameRu","Марлена");set(advance,"heroSkillsObserved",true);set(advance,"curHeroAllEquipSlotsVerified",true); // Simulated prerequisite; this test isolates the arrow.
        HeroInspectorEngine.PlannedAction blocked=invoke(advance,"handleAdvanceNextHero",advanceTypes,blank,cardScene(false),"test");
        ok("stop".equals(blocked.kind) && blocked.completedHeroRecord==complete && complete.optBoolean("inspection_complete"),"validated hero survives missing arrow, but navigation stops");
        ok("H01".equals(get(advance,"curHeroCode")) && ((Set<?>)get(advance,"visitedHeroCodes")).isEmpty(),"missing arrow cannot mark attempted navigation or clear identity");
        HeroInspectorEngine proceed=new HeroInspectorEngine(scene,hero,ocr,null,null);
        set(proceed,"curHeroObs",completeHero());set(proceed,"curHeroCode","H01");set(proceed,"curHeroNameRu","Марлена");set(proceed,"heroSkillsObserved",true);set(proceed,"curHeroAllEquipSlotsVerified",true);
        HeroInspectorEngine.PlannedAction next=invoke(proceed,"handleAdvanceNextHero",advanceTypes,syntheticArrow,cardScene(false),"test");
        ok("tap".equals(next.kind) && next.completedHeroRecord!=null && get(proceed,"curHeroCode")==null && ((Set<?>)get(proceed,"visitedHeroCodes")).contains("H01"),"actual detected arrow permits completed hero transition");
        HeroInspectorEngine retry=new HeroInspectorEngine(scene,hero,ocr,null,null);
        for(int i=0;i<3;i++) {
            HeroInspectorEngine.PlannedAction r=invoke(retry,"retryNextHeroTransition",tapTypes,blank,cardScene(false),"test","Марлена");
            ok((i<2?"wait":"stop").equals(r.kind),"missing arrow waits for fresh frames then stops; never taps");
        }
        HeroInspectorEngine validRetry=new HeroInspectorEngine(scene,hero,ocr,null,null);
        ok("tap".equals(invoke(validRetry,"retryNextHeroTransition",tapTypes,syntheticArrow,cardScene(false),"test","Марлена").kind),"retry requires visible arrow");
        HeroInspectorEngine dangerRetry=new HeroInspectorEngine(scene,hero,ocr,null,null);
        ok("stop".equals(invoke(dangerRetry,"retryNextHeroTransition",tapTypes,syntheticArrow,cardScene(true),"test","Марлена").kind),"retry keeps danger veto");
        Bitmap realWorld=load(new File(args[1],"world.raw"));
        HeroInspectorEngine.PlannedAction real=land(e,realWorld,world(false));
        ok("tap".equals(real.kind)&&"Кнопка «Герой»".equals(real.targetLabel),"actual world fixture confirms HUD: "+real.decisionReason);
        ok("stop".equals(land(e,realWorld,world(true)).kind),"overlay vetoes even real HUD");
        File reported=new File(args[1],"observed.raw");
        if(reported.isFile()){
            Bitmap image=load(reported);List<HeroIdCnn.GridDetection> grid=hero.scanHeroListGrid(image,.78f);
            ok(!grid.isEmpty(),"actual failed return frame recognized");
            File topFile=new File(args[1],"top.raw");if(topFile.isFile()) {
                List<HeroIdCnn.GridDetection> top=hero.scanHeroListGrid(load(topFile),.78f);
                ok(HeroInspectorEngine.rosterMotion(top,grid)==-1 && HeroInspectorEngine.rosterMotion(grid,top)==1,
                    "real reported portraits establish correct directional motion");
            }
            HeroInspectorEngine observed=new HeroInspectorEngine(scene,hero,ocr,null,null);
            rewind(observed,initial);
            java.lang.reflect.Field probe=HeroInspectorEngine.class.getDeclaredField("rosterProbeDown");probe.setAccessible(true);probe.set(observed,false);
            HeroInspectorEngine.PlannedAction choice=rewind(observed,grid);
            ok("swipe".equals(choice.kind)&&choice.y0>=.27f&&choice.y0<=.52f&&Math.abs(choice.y0-.35f)>.01f,"actual failed frame uses card center, not old .35 gutter: "+choice.y0);
            System.out.println("OK failed 407ad48e JPEG with real HeroIdCnn: reverse swipe starts at "+choice.x0+", "+choice.y0);
        } else System.out.println("NOTE actual 407ad48e JPEG absent; synthetic roster coverage remains");
        System.out.println("OK actual engine: roster boundary, HUD, next-hero optical guard, bounded retry and danger veto");
    }
}
