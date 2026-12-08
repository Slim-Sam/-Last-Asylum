package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.File;
import java.lang.reflect.Field;
import org.json.JSONObject;

/** Known failure regression, NOT a recovery claim or independent live evidence.
 * Unlike handler-only tests, this exercises public step() and the global scene gate.
 * Repeated pixels with synthetic source labels simulate a failed wait loop, not fresh proofs.
 */
public class GriffithSceneFailureTest {
    static void ok(boolean value, String reason) { if (!value) throw new AssertionError(reason); }
    static void set(HeroInspectorEngine e, String name, Object value) throws Exception {
        Field f = HeroInspectorEngine.class.getDeclaredField(name); f.setAccessible(true); f.set(e, value);
    }
    public static void main(String[] args) throws Exception {
        Context context = new Context(new File(args[0]));
        SceneUiCnn scene = SceneUiCnn.get(context);
        RuTextOcrCnn ocr = RuTextOcrCnn.get(context);
        HeroIdCnn hero = HeroIdCnn.get(context);
        Bitmap failed = SceneInputSizeTest.load(new File(args[1], "griffith_skill_stop_360.raw"));
        SceneUiCnn.SceneResult sr = scene.analyze(failed);
        ok(!sr.resolutionRecovered && sr.sceneConfidence < .55f && sr.inputTrace.endsWith("no_agreement"),
            "known Griffith failure must not be silently advertised as resolved");
        ok("3:1/30:5:5:5:1".equals(EquipmentTable.strictSkillEvidenceKey(failed, ocr, "Гриффит")),
            "the actual failure still has readable selected4/levels; not a missing-digit regression");
        RuTextOcrCnn.HeroNameRead name = ocr.readHeroName(failed);
        ok("Гриффит".equals(name.matchedHeroRu) && name.confidence >= .90f,
            "identity OCR on diagnostic mini is readable; do not confuse this with native reproduction");
        HeroInspectorEngine engine = new HeroInspectorEngine(scene, hero, ocr, null, null);
        set(engine, "enteredThroughRoster", true);
        set(engine, "subPhase", HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);
        set(engine, "pendingHeroTab", 2);
        JSONObject observations = new JSONObject();
        set(engine, "curHeroObs", observations); set(engine, "curHeroNameRu", "Гриффит");
        for (int i = 0; i < 4; i++) {
            HeroInspectorEngine.PlannedAction plan = engine.step(failed, "synthetic_failed_retry:" + i);
            ok((i < 3 ? HeroInspectorEngine.ACT_WAIT : HeroInspectorEngine.ACT_STOP).equals(plan.kind),
                "full public dispatcher must remain closed, not merely pass a direct subtab-handler test");
            ok(plan.completedHeroRecord == null && !observations.has("skills"),
                "diagnostic evidence must never write skills through the closed global gate");
            ok(plan.decisionReason.contains(i < 3 ? "переходном" : "не подтверждён моделью"),
                "the failure is the global .55 scene gate before skill corroboration");
        }
        failed.recycle();
        System.out.println("OK known Griffith failure: public step WAIT3/STOP, readable identity/strict skill key, auto no_agreement, no taps or skill writes; NOT a fix");
    }
}
