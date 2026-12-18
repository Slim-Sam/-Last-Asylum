package ru.doublejoy.asylumhelper;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;

/** Retained filename: regression for retiring the old manual-resolution setting/bridge. */
public class SceneSettingsBridgeTest {
    static String read(Path root,String path)throws Exception{return new String(Files.readAllBytes(root.resolve(path)),StandardCharsets.UTF_8);}
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);}
    public static void main(String[] args)throws Exception{
        Path root=Paths.get(args[0]);
        String main=read(root,"asylum_helper_apk/src/ru/doublejoy/asylumhelper/MainActivity.java");
        String runner=read(root,"asylum_helper_apk/src/ru/doublejoy/asylumhelper/HeroInspectorRunner.java");
        String ui=read(root,"asylum_helper_apk/assets/helper.html");
        ok(!main.contains("sceneModelInputWidth")&&!main.contains("setSceneModelInputWidth"),"retired bridge cannot persist a hidden manual mode");
        ok(!runner.contains("scene_model_input_width")&&!runner.contains("forInputWidth("),"old stored selections cannot change automatic inference");
        ok(!ui.contains("scene-model-resolution")&&!ui.contains("initSceneModelSettings"),"no manual resolution control or startup handler remains");
        ok(ui.contains("recognition-auto-mode"),"explain automatic same-frame retries without asking for a restart");
        System.out.println("OK retired manual resolution UI/bridge/preference reader; automatic mode is not affected by old selections");
    }
}
