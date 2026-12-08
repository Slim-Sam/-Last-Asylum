package ru.doublejoy.asylumhelper;
import java.util.*;

/** Actual MainActivity bridge methods are inserted byte-for-byte by the JVM harness. */
public class SceneSettingsBridgeTest {
    static class Prefs {
        final Map<String,Object> values=new HashMap<>();boolean fail;
        int getInt(String key,int def){Object value=values.get(key);if(value==null)return def;if(!(value instanceof Integer))throw new ClassCastException();return (Integer)value;}
        Editor edit(){return new Editor();}
        class Editor {String key;int value;Editor putInt(String k,int v){key=k;value=v;return this;}boolean commit(){if(fail)return false;values.put(key,value);return true;}}
    }
    static final Prefs prefs=new Prefs();
    static class Host {
        Prefs getSharedPreferences(String name,int mode){if(!name.equals("script_settings"))throw new AssertionError("wrong preferences namespace");return prefs;}
        // BRIDGE_METHODS
    }
    static void ok(boolean b,String message){if(!b)throw new AssertionError(message);}
    public static void main(String[] args){
        Host host=new Host();ok(host.sceneModelInputWidth()==96,"default trained size");
        for(int width:new int[]{96,144,192}){
            ok(host.setSceneModelInputWidth(width),"preset saved");
            ok(new Host().sceneModelInputWidth()==width,"selection survives bridge recreation");
        }
        for(int invalid:new int[]{0,-1,97,128,720,1080,Integer.MAX_VALUE})
            ok(!host.setSceneModelInputWidth(invalid)&&host.sceneModelInputWidth()==192,"invalid bridge input cannot change selection");
        prefs.fail=true;ok(!host.setSceneModelInputWidth(144)&&host.sceneModelInputWidth()==192,"failed commit cannot claim success");prefs.fail=false;
        prefs.values.put("scene_model_input_width",720);ok(host.sceneModelInputWidth()==96,"future/invalid stored preset falls back safely");
        prefs.values.put("scene_model_input_width","192");ok(host.sceneModelInputWidth()==96,"corrupt preference type handled");
        ok(host.setSceneModelInputWidth(144)&&host.sceneModelInputWidth()==144,"valid write repairs corrupt stored setting");
        System.out.println("OK actual native settings bridge: defaults, all presets, persistence, validation, failed commits, corrupt preference fallback");
    }
}
