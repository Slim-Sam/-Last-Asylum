package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import android.content.Context;
import java.io.*;
import java.lang.reflect.*;
import org.json.JSONObject;

/** Every UR hero is searched for the «Пробуждение» tab and the exclusive weapon slot (player request after
 * finding 43). Absence is recorded explicitly and only when proven; real report JPEGs. */
public class Live65UrSlotsTest {
    static File dir; static SceneUiCnn scene; static HeroIdCnn hero; static RuTextOcrCnn ocr;
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);System.out.println("OK  "+why);}
    static Bitmap load(String n)throws Exception{try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(new File(dir,n+".raw"))))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static Field field(String n)throws Exception{Field f=HeroInspectorEngine.class.getDeclaredField(n);f.setAccessible(true);return f;}
    static void set(HeroInspectorEngine e,String n,Object v)throws Exception{field(n).set(e,v);}
    static Object get(HeroInspectorEngine e,String n)throws Exception{return field(n).get(e);}
    static Object call(HeroInspectorEngine e,String n,Class<?>[] t,Object... a)throws Exception{Method m=HeroInspectorEngine.class.getDeclaredMethod(n,t);m.setAccessible(true);return m.invoke(e,a);}
    /** The engine right after closing the stats chart (step 7: exclusive weapon check), hero entered on its card. */
    static HeroInspectorEngine atStep7(String name,String code,String rarity,boolean slotSeenOnEntry,Bitmap card)throws Exception{
        HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,null,null);
        set(e,"enteredThroughRoster",true);set(e,"curHeroNameRu",name);set(e,"curHeroCode",code);set(e,"curHeroRarity",rarity);
        set(e,"subPhase",HeroInspectorEngine.HeroSubPhase.EXCL_WEAPON_OPEN);set(e,"chartCloseRetries",2);
        set(e,"curHeroHasExclWeapon",slotSeenOnEntry);set(e,"curEquipSlotBoxes",EquipmentTable.refineFourSlotSquares(card));
        set(e,"curHeroObs",new JSONObject().put("name",name));return e;
    }
    public static void main(String[] a)throws Exception{
        Context c=new Context(new File(a[0]));scene=SceneUiCnn.get(c);hero=HeroIdCnn.get(c);ocr=RuTextOcrCnn.get(c);dir=new File(a[1]);
        Bitmap banner=load("daskal_card_banner_over_slot"),clean=load("daskal_card_clean"),zoya=load("zoya_card_no_weapon");
        Bitmap frost=load("marlena_frost_1560_card"),shadow=load("sh_stats_s3_030");
        // 0. The real frames.
        ok(HeroInspectorEngine.locateExclusiveWeaponSlot(banner)==null,"notification «Получен сундук…» hides Даскал's weapon slot from the detector");
        ok(HeroInspectorEngine.locateExclusiveWeaponSlot(clean)!=null,"clean Даскал card: slot found");
        ok(HeroInspectorEngine.locateExclusiveWeaponSlot(zoya)==null,"Зоя: no weapon slot");
        int[][] tz=HeroScreen.tabs(zoya),ts=HeroScreen.tabs(shadow);
        ok(tz!=null&&tz.length==3&&ts!=null&&ts.length==4,"tab bar: Зоя 3, Шэдоу 4");
        ok(HeroScreen.tabs(frost)==null,"720x1560 card: tab bar unreadable (formerly silently taken as 3 tabs)");

        // 1. Slot seen on entry, covered now: never recorded as absent. Bounded waits, then STOP without a record.
        HeroInspectorEngine e=atStep7("Даскал","H02","UR",true,clean);
        HeroInspectorEngine.PlannedAction p=e.step(banner,"b1");
        ok("wait".equals(p.kind)&&p.decisionReason.contains("(1/2)"),"covered slot: wait for a new frame (1/2) — "+p.decisionReason);
        p=e.step(banner,"b2");ok("wait".equals(p.kind)&&p.decisionReason.contains("(2/2)"),"covered slot: wait (2/2)");
        p=e.step(banner,"b3");ok("stop".equals(p.kind)&&!e.currentPartialHeroRecord().has("exclusive_weapon"),"still covered: STOP, absence not recorded — "+p.decisionReason);
        // ... the notification goes away: the slot is opened as usual.
        e=atStep7("Даскал","H02","UR",true,clean);
        p=e.step(banner,"b1");ok("wait".equals(p.kind),"covered: wait");
        p=e.step(clean,"c1");ok("tap".equals(p.kind)&&"Слот эксклюзивного оружия".equals(p.targetLabel),"slot visible again: open the weapon ("+p.targetLabel+")");

        // 2. Covered on entry, visible at step 7: the weapon exists (5th skill and cache depend on it).
        e=atStep7("Даскал","H02","UR",false,clean);
        p=e.step(clean,"c2");
        ok("tap".equals(p.kind)&&"Слот эксклюзивного оружия".equals(p.targetLabel),"slot missed on entry, seen now: open it");
        ok((Boolean)get(e,"curHeroHasExclWeapon")&&get(e,"curHeroExclWeaponSig")!=null,"weapon presence + signature corrected for skills/cache");

        // 3. UR without weapon: absence confirmed by two captures and written explicitly.
        e=atStep7("Зоя","H04","UR",false,zoya);
        p=e.step(zoya,"z1");
        ok(!"Слот эксклюзивного оружия".equals(p.targetLabel),"Зоя: no weapon tap ("+p.kind+" "+p.targetLabel+")");
        JSONObject ew=e.currentPartialHeroRecord().optJSONObject("exclusive_weapon");
        ok(ew!=null&&!ew.getBoolean("present")&&"two_card_captures_no_slot".equals(ew.getString("method")),"Зоя: exclusive_weapon {present:false} recorded "+ew);
        // Non-UR heroes: unchanged, no new field.
        e=atStep7("Белла","H13","SSR",false,zoya);p=e.step(zoya,"s1");
        ok(!e.currentPartialHeroRecord().has("exclusive_weapon"),"SSR hero: no UR fields");

        // 4. Tab count: the current frame first, then the count read on this hero's card; UR unknown = STOP (-1).
        Class<?>[] tt={int[][].class,boolean.class};
        e=atStep7("Марлена","H01","UR",false,clean);
        ok((Integer)call(e,"heroTabCount",tt,HeroScreen.tabs(frost),true)==-1,"UR, unreadable tab bar, unknown count, choosing after «Навык»: -1 (stop instead of skipping «Пробуждение»)");
        ok((Integer)call(e,"heroTabCount",tt,HeroScreen.tabs(frost),false)==3,"UR, unknown count, choosing «Звёзды»/«Навык»: legacy 3, no stop (same choice for 3 and 4 tabs)");
        set(e,"curHeroTabCount",4);
        ok((Integer)call(e,"heroTabCount",tt,HeroScreen.tabs(frost),true)==4,"UR, unreadable bar: count from the hero's card (4)");
        ok((Integer)call(e,"heroTabCount",tt,tz,true)==3&&(Integer)get(e,"curHeroTabCount")==3,"readable bar wins and updates the memory");
        e=atStep7("Белла","H13","SSR",false,clean);
        ok((Integer)call(e,"heroTabCount",tt,null,true)==3,"non-UR unknown: legacy 3");
        float x4=(Float)call(e,"tabCenterNormX",new Class<?>[]{Bitmap.class,int[][].class,int.class,int.class},shadow,null,3,4);
        float real4=.5f*(ts[3][0]+ts[3][1])/shadow.getWidth();
        ok(Math.abs(x4-real4)<.03f,"fallback 4-tab position of «Пробуждение» "+x4+" vs real "+real4);

        // 5. Explicit awakening status in the record.
        e=atStep7("Зоя","H04","UR",false,zoya);set(e,"curHeroTabCount",3);
        call(e,"putUrAwakenStatus",new Class<?>[]{});
        JSONObject at=e.currentPartialHeroRecord().getJSONObject("awaken_tab");
        ok(!at.getBoolean("present")&&at.getInt("tab_count")==3&&at.getBoolean("level_read")
            &&!e.currentPartialHeroRecord().getJSONObject("exclusive_weapon").getBoolean("present"),"Зоя: awaken_tab {present:false} + exclusive_weapon recorded "+at);
        e=atStep7("Шэдоу","H10","UR",false,shadow);set(e,"curHeroTabCount",4);set(e,"curHeroAwakenTabVisited",true);
        ((JSONObject)get(e,"curHeroObs")).put("awaken_level",0);
        call(e,"putUrAwakenStatus",new Class<?>[]{});at=e.currentPartialHeroRecord().getJSONObject("awaken_tab");
        ok(at.getBoolean("present")&&at.getInt("level")==0&&at.getBoolean("visited")&&at.getBoolean("level_read"),"Шэдоу: awaken_tab present, Lv.0 "+at);
        ok(VerifiedEquipmentCache.savedHeroTabCount(e.currentPartialHeroRecord())==4,"cache reads 4 tabs from the record");
        e=atStep7("Шэдоу","H10","UR",false,shadow);set(e,"curHeroTabCount",4);
        call(e,"putUrAwakenStatus",new Class<?>[]{});at=e.currentPartialHeroRecord().getJSONObject("awaken_tab");
        ok(at.getBoolean("present")&&!at.getBoolean("level_read"),"4 tabs but level not read: marked, so the cache will inspect the hero again");
        e=atStep7("Белла","H13","SSR",false,zoya);call(e,"putUrAwakenStatus",new Class<?>[]{});
        ok(!e.currentPartialHeroRecord().has("awaken_tab"),"SSR: no awaken_tab field");
        System.out.println("PASS live65 UR slots: awakening tab and exclusive weapon searched on every UR hero; absence only when proven");
    }
}
