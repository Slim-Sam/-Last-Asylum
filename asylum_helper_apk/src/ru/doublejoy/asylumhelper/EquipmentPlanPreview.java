package ru.doublejoy.asylumhelper;

import java.util.ArrayList;
import java.util.List;

import ru.doublejoy.asylumhelper.EquipmentOpPlan.Op;
import ru.doublejoy.asylumhelper.EquipmentOpPlan.Plan;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Snapshot;

/**
 * Confirmation preview for an equipment plan (step 2, no taps). Pure text
 * rendering of what the executor would do: donor/recipient pairs, MOVE /
 * EXCHANGE per slot, explicitly skipped empty donor slots, and a short
 * confirmation id. The Android UI shows this verbatim; without the player's
 * confirmation the runner is never started.
 */
final class EquipmentPlanPreview {
    private EquipmentPlanPreview() {}

    static List<String> lines(Snapshot snapshot, List<String> donors, List<String> recipients, Plan plan) {
        if (snapshot == null || donors == null || recipients == null || plan == null)
            throw new IllegalArgumentException("Missing preview input");
        if (donors.size() != recipients.size() || donors.isEmpty())
            throw new IllegalArgumentException("Invalid donor/recipient lists");
        List<String> out = new ArrayList<>();
        out.add("Переодевание: " + donors.size() + " пар(ы)");
        for (int i = 0; i < donors.size(); i++)
            out.add("Донор: " + donors.get(i) + " -> Получатель: " + recipients.get(i));
        out.add("Операции: " + plan.ops.size());
        for (Op op : plan.ops) {
            if (op.kind == EquipmentOpPlan.Kind.MOVE) {
                out.add("MOVE " + op.a.hero + " " + op.a.slot.name()
                        + " -> " + op.b.hero + " " + op.b.slot.name()
                        + " (" + op.itemA + ")");
            } else {
                out.add("EXCHANGE " + op.a.hero + " " + op.a.slot.name()
                        + " (" + op.itemA + ") <-> " + op.b.hero + " " + op.b.slot.name()
                        + " (" + op.itemB + ")");
            }
        }
        for (String skipped : EquipmentOpPlan.skippedSlots(snapshot, donors, recipients))
            out.add("Пропуск: " + skipped);
        String id = plan.confirmationId;
        out.add("Подтверждение: " + (id.length() > 12 ? id.substring(0, 12) + "…" : id));
        out.add("Без подтверждения ничего не нажимается.");
        return out;
    }

    static String render(Snapshot snapshot, List<String> donors, List<String> recipients, Plan plan) {
        StringBuilder sb = new StringBuilder();
        for (String line : lines(snapshot, donors, recipients, plan)) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }
}
