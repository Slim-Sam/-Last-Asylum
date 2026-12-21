package ru.doublejoy.asylumhelper;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import ru.doublejoy.asylumhelper.EquipmentOpPlan.Plan;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Place;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Slot;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Snapshot;

public class EquipmentPlanPreviewTest {
    static int checks;

    static void check(boolean b, String msg) {
        checks++;
        if (!b) throw new AssertionError(msg);
    }

    static Map<Place, String> state() {
        Map<Place, String> m = new TreeMap<>();
        for (String h : Arrays.asList("Марлена", "Клэр"))
            for (Slot s : Slot.values()) m.put(new Place(h, s), "");
        m.put(new Place("Марлена", Slot.SWORD), "m-sword");
        m.put(new Place("Марлена", Slot.ARMOR), "m-armor");
        m.put(new Place("Клэр", Slot.ARMOR), "d-armor");
        return m;
    }

    public static void main(String[] args) {
        Snapshot snap = new Snapshot("session-1", 1, state());
        List<String> donors = Collections.singletonList("Марлена");
        List<String> recipients = Collections.singletonList("Клэр");
        Plan plan = EquipmentOpPlan.forPairs(snap, donors, recipients);
        String text = EquipmentPlanPreview.render(snap, donors, recipients, plan);
        check(text.contains("Марлена"), "donor name in preview");
        check(text.contains("Клэр"), "recipient name in preview");
        check(text.contains("MOVE"), "MOVE op in preview");
        check(text.contains("EXCHANGE"), "EXCHANGE op in preview");
        check(text.contains("Пропуск"), "skipped slot in preview");
        check(text.contains("Без подтверждения"), "confirmation warning in preview");
        check(plan.ops.size() == 2, "2 ops (sword MOVE, armor EXCHANGE), gloves/boots skipped");
        List<String> lines = EquipmentPlanPreview.lines(snap, donors, recipients, plan);
        check(lines.size() >= 6, "preview has header, pairs, ops, skips, id, warning");
        System.out.println("DEMO-PLAN\n" + text);
        System.out.println("EquipmentPlanPreviewTest PASS (" + checks + ")");
    }
}
