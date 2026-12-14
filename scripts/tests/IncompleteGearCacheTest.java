package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.json.*;

/** Real engine/cache, injected scene and cache fixture; not device or game interaction. */
public class IncompleteGearCacheTest {
    static void check(boolean x,String why){if(!x)throw new AssertionError(why);}
    static void set(Object o,String n,Object v)throws Exception{Field f=o.getClass().getDeclaredField(n);f.setAccessible(true);f.set(o,v);}
    static Object get(Object o,String n)throws Exception{Field f=o.getClass().getDeclaredField(n);f.setAccessible(true);return f.get(o);}
    static Bitmap load(File f)throws Exception{try(DataInputStream in=new DataInputStream(new FileInputStream(f))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    static SceneUiCnn.SceneResult scene(){return new SceneUiCnn.SceneResult(4,"HERO_CARD_STATS",.99f,.01f,new float[13],new float[6],false,false,new HashMap<String,List<SceneUiCnn.UiBox>>());}
    static HeroInspectorEngine.PlannedAction run(HeroInspectorEngine engine,Bitmap b)throws Exception{
        Method m=HeroInspectorEngine.class.getDeclaredMethod("handleEquipmentSlots",Bitmap.class,SceneUiCnn.SceneResult.class,String.class,String.class);m.setAccessible(true);
        return (HeroInspectorEngine.PlannedAction)m.invoke(engine,b,scene(),"fixture","fixture");
    }
    static String badge(HeroInspectorEngine engine,Bitmap b,float[] box,EquipmentTable.IconRead ir)throws Exception{
        if(!ir.badgeLevel.isEmpty() && ir.levelReject<=22.5f)return VerifiedEquipmentCache.normalizeBadgeLevel(ir.badgeLevel);
        Method m=HeroInspectorEngine.class.getDeclaredMethod("readSlotBadgeLevel",Bitmap.class,float[].class);m.setAccessible(true);return (String)m.invoke(engine,b,box);
    }
    public static void main(String[] args)throws Exception{
        Context c=new Context(new File(args[0]));SceneUiCnn sceneCnn=SceneUiCnn.get(c);HeroIdCnn hero=HeroIdCnn.get(c);RuTextOcrCnn ocr=RuTextOcrCnn.get(c);
        Bitmap b=load(new File(args[1],"card.raw"));float[][] boxes=EquipmentTable.refineFourSlotSquares(b);
        HeroInspectorEngine probe=new HeroInspectorEngine(sceneCnn,hero,ocr,null,null);int selected=-1;String level="";
        for(int i=0;i<4;i++){EquipmentTable.IconRead v=EquipmentTable.analyzeSlotIcon(b,i,boxes[i],false);String lv=badge(probe,b,boxes[i],v);System.out.println("slot "+i+" badge="+lv+" empty="+v.definitelyEmpty+" raw="+v.badgeLevel);if(!v.definitelyEmpty&&!lv.isEmpty()){selected=i;level=lv;break;}}
        check(selected>=0,"fixture must have identifiable equipped badge");String[] keys={"tl","bl","tr","br"};String key=keys[selected];float[] sig=VerifiedEquipmentCache.computeSlotIconSignature(b,boxes[selected][0],boxes[selected][1],boxes[selected][2],boxes[selected][3]);
        EquipmentTable.EquipEntry item=null;
        for(String rarity:new String[]{"R","SR","SSR","UR","MR"})for(int stars=0;stars<=5;stars++)for(int stage=0;stage<=5;stage++){
            EquipmentTable.EquipEntry candidate=EquipmentTable.lookup(key,rarity,Integer.parseInt(level),stars,stage);
            if(item==null && candidate!=null && candidate.equipped)item=candidate;
        }
        check(item!=null,"fixture badge must have a valid table row");
        for(int kind=0;kind<4;kind++){
            VerifiedEquipmentCache cache=new VerifiedEquipmentCache(new File(args[1],"cache"+kind));
            JSONObject detail=kind==0?null:kind==1?new JSONObject().put("rarity","BOGUS").put("level",Integer.parseInt(level)):item.toSlotJson(level,"dialog_table_verified");
            if(kind==2) detail.put("bm",item.bm+1);
            cache.putVerifiedSlot("TEST",key,sig,level,"fixture",detail,true,true,true);
            boolean[] equipped=new boolean[4];equipped[selected]=true;float[][] sigs=new float[4][];String[] levels=new String[4];
            for(int i=0;i<4;i++){sigs[i]=VerifiedEquipmentCache.computeSlotIconSignature(b,boxes[i][0],boxes[i][1],boxes[i][2],boxes[i][3]);levels[i]=i==selected?level:"";}
            JSONObject snapSlots=new JSONObject();
            for(int i=0;i<4;i++)snapSlots.put(keys[i],i==selected?item.toSlotJson(level,"dialog_table_verified"):EquipmentTable.EquipEntry.empty(i).toSlotJson("","empty"));
            JSONObject snapshot=new JSONObject().put("inspection_complete",true).put("equipment_slots",snapSlots);
            cache.putVerifiedHero("TEST","123","1",equipped,sigs,levels,false,null,snapshot);
            boolean canSkip=cache.maySkipHero("TEST","123",equipped,sigs,levels,false,null);
            check(canSkip==(kind==3),"invalid slot details authorized whole-hero skip, or valid blocked: kind="+kind);
            if(kind==3) {
                // UR heroes: the «Пробуждение» tab will appear on every one of them; a new 4th tab must not be
                // hidden behind an unchanged BM/equipment skip. Old snapshots: awaken_level present = 4 tabs.
                check(cache.maySkipHero("TEST","123",equipped,sigs,levels,false,null,3,true),"UR: 3 tabs as saved may skip");
                check(!cache.maySkipHero("TEST","123",equipped,sigs,levels,false,null,4,true),"UR: a new «Пробуждение» tab forces full inspection");
                check(!cache.maySkipHero("TEST","123",equipped,sigs,levels,false,null,-1,true),"UR: unreadable tab bar with 3 saved tabs is not a skip");
                check(cache.maySkipHero("TEST","123",equipped,sigs,levels,false,null,4,false),"non-UR rule unchanged");
                JSONObject awakened=new JSONObject(snapshot.toString()).put("awaken_level",23);
                cache.putVerifiedHero("TEST","123","1",equipped,sigs,levels,false,null,awakened);
                check(cache.maySkipHero("TEST","123",equipped,sigs,levels,false,null,4,true)
                    &&cache.maySkipHero("TEST","123",equipped,sigs,levels,false,null,-1,true),"UR: old snapshot with awaken_level = 4 tabs; 4 tabs never disappear");
                JSONObject unread=new JSONObject(snapshot.toString()).put("awaken_tab",new JSONObject().put("present",true).put("level_read",false));
                cache.putVerifiedHero("TEST","123","1",equipped,sigs,levels,false,null,unread);
                check(!cache.maySkipHero("TEST","123",equipped,sigs,levels,false,null,4,true),"UR: tab present but level unread -> inspect again");
                JSONObject absent=new JSONObject(snapshot.toString()).put("awaken_tab",new JSONObject().put("present",false).put("level_read",true));
                cache.putVerifiedHero("TEST","123","1",equipped,sigs,levels,false,null,absent);
                check(VerifiedEquipmentCache.savedHeroTabCount(absent)==3&&cache.maySkipHero("TEST","123",equipped,sigs,levels,false,null,3,true)
                    &&!cache.maySkipHero("TEST","123",equipped,sigs,levels,false,null,4,true),"UR: explicit absent tab, then it appears");
                cache.putVerifiedHero("TEST","123","1",equipped,sigs,levels,false,null,snapshot);
                int empty=(selected+1)%4;
                float[][] bad=sigs.clone();bad[empty]=sigs[empty].clone();bad[empty][0]=Float.NaN;
                check(!cache.maySkipHero("TEST","123",equipped,bad,levels,false,null),"NaN empty signature authorized skip");
                bad[empty][0]=Float.POSITIVE_INFINITY;
                check(!cache.maySkipHero("TEST","123",equipped,bad,levels,false,null),"infinite empty signature authorized skip");
                float[] badEquipped=sigs[selected].clone();badEquipped[0]=Float.POSITIVE_INFINITY;
                check(!cache.maySkipSlot("TEST",key,badEquipped,level),"infinite equipped signature authorized skip");
                cache.putVerifiedHero("TEST","123","1",equipped,sigs,levels,true,sig,snapshot);
                check(cache.maySkipHero("TEST","123",equipped,sigs,levels,true,sig),"valid exclusive signature");
                float[] badExcl=sig.clone();badExcl[0]=Float.NaN;
                check(!cache.maySkipHero("TEST","123",equipped,sigs,levels,true,badExcl),"NaN exclusive signature authorized skip");
                float[] huge=sig.clone();Arrays.fill(huge,1f);
                check(!cache.maySkipHero("TEST","123",equipped,sigs,levels,true,huge),"unnormalized exclusive signature authorized skip");
                Field rootField=VerifiedEquipmentCache.class.getDeclaredField("rootJson");rootField.setAccessible(true);
                JSONObject root=(JSONObject)rootField.get(cache);
                JSONArray saved=root.getJSONObject("heroes").getJSONObject("TEST").getJSONArray("exclusive_weapon_sig");
                Object original=saved.get(0);saved.put(0,"NaN");
                check(!cache.maySkipHero("TEST","123",equipped,sigs,levels,true,sig),"malformed stored signature authorized skip");
                saved.put(0,original.toString());
                check(!cache.maySkipHero("TEST","123",equipped,sigs,levels,true,sig),"string-valued stored signature authorized skip");
                saved.put(0,original);
                cache.putVerifiedHero("TEST","123","1",equipped,sigs,levels,false,null,snapshot);
                EquipmentTable.EquipEntry other=null;
                for(String rarity:new String[]{"R","SR","SSR","UR","MR"})for(int stars=0;stars<=5;stars++)for(int stage=0;stage<=5;stage++){
                    EquipmentTable.EquipEntry candidate=EquipmentTable.lookup(key,rarity,Integer.parseInt(level),stars,stage);
                    if(other==null && candidate!=null && candidate.equipped && (candidate.baseId!=item.baseId || candidate.stars!=item.stars || candidate.stage!=item.stage))other=candidate;
                }
                check(other!=null,"second table row fixture");
                cache.putVerifiedSlot("TEST",key,sig,level,"new",other.toSlotJson(level,"dialog_table_verified"),true,true,true);
                check(!cache.maySkipHero("TEST","123",equipped,sigs,levels,false,null),"changed slot cache authorized stale hero snapshot");
                cache.putVerifiedSlot("TEST",key,sig,level,"fixture",item.toSlotJson(level,"dialog_table_verified"),true,true,true);
            }
            if(args.length>2 && args[2].equals("hero")) continue;
            HeroInspectorEngine e=new HeroInspectorEngine(sceneCnn,hero,ocr,null,cache);set(e,"curHeroCode","TEST");set(e,"curHeroNameRu","fixture");
            set(e,"curEquipSlotBoxes",boxes);boolean[] done={true,true,true,true};done[selected]=false;set(e,"curHeroSlotDone",done);
            set(e,"curHeroIconReads",new EquipmentTable.IconRead[4]);set(e,"curHeroDialogResolved",new EquipmentTable.EquipEntry[4]);
            JSONObject initialSlots=new JSONObject();for(int i=0;i<4;i++)if(i!=selected)initialSlots.put(keys[i],EquipmentTable.EquipEntry.empty(i).toSlotJson("","empty"));
            set(e,"curHeroObs",new JSONObject().put("equipment_slots",initialSlots));
            HeroInspectorEngine.PlannedAction action=run(e,b);
            check(((boolean[])get(e,"curHeroSlotDone"))[selected]==(kind==3),"invalid cache details marked done or valid rejected: kind="+kind+" action="+action.targetLabel);
            check(action.completedHeroRecord==null,"not a complete hero record");
            check(e.currentPartialHeroRecord().getJSONObject("equipment_slots").has(key)==(kind==3),"wrong cached slot recorded");
        }
        Method finish=HeroInspectorEngine.class.getDeclaredMethod("finishAllEquipmentSlots",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);finish.setAccessible(true);
        for(String mode:new String[]{"raw","missing","wrong_badge","contradiction","not_done","valid","all_empty"}) {
            HeroInspectorEngine e=new HeroInspectorEngine(sceneCnn,hero,ocr,null,null);
            JSONObject slotData=new JSONObject();boolean[] eq=new boolean[4],done={true,true,true,true};String[] levels=new String[4];
            for(int i=0;i<4;i++){
                boolean isItem=i==selected && !mode.equals("all_empty");eq[i]=isItem;levels[i]=isItem?level:"";
                JSONObject slot=isItem?item.toSlotJson(level,"dialog_table_verified"):EquipmentTable.EquipEntry.empty(i).toSlotJson("","empty");
                if(i==selected && mode.equals("raw"))slot=new JSONObject().put("slot_key",key).put("upgrade_tab_lines",new JSONArray().put("unresolved"));
                if(i==selected && mode.equals("contradiction"))slot.put("bm",item.bm+1);
                if(i==selected && mode.equals("wrong_badge"))levels[i]="0".equals(level)?"1":"0";
                if(i==selected && mode.equals("not_done"))done[i]=false;
                if(i!=selected || !mode.equals("missing"))slotData.put(keys[i],slot);
            }
            set(e,"curHeroObs",new JSONObject().put("inspection_complete",false).put("equipment_slots",slotData));
            set(e,"curHeroSlotEquipped",eq);set(e,"curHeroSlotDone",done);set(e,"curHeroSlotBadgeLevels",levels);
            HeroInspectorEngine.PlannedAction out=(HeroInspectorEngine.PlannedAction)finish.invoke(e,b,scene(),"fixture");
            boolean valid=mode.equals("valid")||mode.equals("all_empty");
            check(((boolean)get(e,"curHeroAllEquipSlotsVerified"))==valid,"incorrect slot completion "+mode);
            check(valid?!HeroInspectorEngine.ACT_STOP.equals(out.kind):HeroInspectorEngine.ACT_STOP.equals(out.kind),"wrong finish action "+mode+": "+out.kind);
            check(out.completedHeroRecord==null&&!e.currentPartialHeroRecord().optBoolean("inspection_complete"),"no completed hero at slot stage");
        }
        // Independent final guard even if a caller jumps straight to NEXT_HERO.
        HeroInspectorEngine incomplete=new HeroInspectorEngine(sceneCnn,hero,ocr,null,null);
        JSONObject stats=new JSONObject();for(String stat:new String[]{"attack","health","defense","leadership"})stats.put(stat,new JSONObject().put("total",10).put("bonus_sum",10));
        JSONObject skills=new JSONObject().put("levels",new JSONArray().put(1).put(1).put(1).put(1).put(1)).put("stars",new JSONArray().put(0).put(0).put(0).put(0).put(0)).put("max_level",1).put("slot5_unlocked",true);
        set(incomplete,"curHeroObs",new JSONObject().put("rarity","UR").put("stat_popups",stats).put("skills",skills).put("inspection_complete",false));set(incomplete,"heroSkillsObserved",true);
        Method next=HeroInspectorEngine.class.getDeclaredMethod("handleAdvanceNextHero",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);next.setAccessible(true);
        HeroInspectorEngine.PlannedAction blocked=(HeroInspectorEngine.PlannedAction)next.invoke(incomplete,b,scene(),"fixture");
        check(HeroInspectorEngine.ACT_STOP.equals(blocked.kind)&&blocked.completedHeroRecord==null&&!incomplete.currentPartialHeroRecord().optBoolean("inspection_complete"),"final hero guard rejects missing gear proof");
        System.out.println("PASS real engine/cache: invalid cached or primary gear cannot complete slot/hero; valid cache and completed gear remain accepted");
    }
}
