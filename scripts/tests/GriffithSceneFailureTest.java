package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.File;
import java.lang.reflect.Field;
import org.json.JSONObject;

/** Regression for insufficient route prerequisites; NOT a recovery replay.
 * Unlike handler-only tests, exercises public step() and the global scene gate.
 * No verified stat sums or hero code are provided, so even readable evidence
 * cannot authorize the new narrow path. Synthetic labels are not fresh captures.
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
            "the CNN itself must remain uncertain; no fabricated confidence");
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
                "public dispatcher remains closed without route prerequisites");
            ok(plan.completedHeroRecord == null && !observations.has("skills"),
                "diagnostic evidence must never write skills through the closed global gate");
            ok(plan.decisionReason.contains(i < 3 ? "переходном" : "не подтверждён моделью"),
                "missing prerequisites preserve the global .55 gate");
        }
        failed.recycle();
        System.out.println("OK Griffith without route prerequisites: WAIT3/STOP, readable identity/strict key, no taps or skill writes");
    }
}
