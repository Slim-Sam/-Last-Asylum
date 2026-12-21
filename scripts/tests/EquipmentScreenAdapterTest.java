package ru.doublejoy.asylumhelper;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import ru.doublejoy.asylumhelper.EquipmentScreenAdapter.HeroObservation;
import ru.doublejoy.asylumhelper.EquipmentScreenAdapter.ItemRow;
import ru.doublejoy.asylumhelper.EquipmentScreenAdapter.SlotObservation;
import ru.doublejoy.asylumhelper.EquipmentScreenAdapter.Stopped;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Place;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Slot;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Snapshot;

public class EquipmentScreenAdapterTest {
    static int checks;

    static void check(boolean b, String msg) {
        checks++;
        if (!b) throw new AssertionError(msg);
    }

    static void expectStopped(Runnable r, String msg) {
        checks++;
        try {
            r.run();
        } catch (Stopped e) {
            return;
        } catch (Throwable t) {
            throw new AssertionError(msg + " (wrong exception: " + t + ")");
        }
        throw new AssertionError(msg + " (no exception)");
    }

    static HeroObservation hero(String name, int idx, float conf, float margin) {
        return new HeroObservation(name, idx, conf, margin);
    }

    static List<SlotObservation> fullSlots() {
        return Arrays.asList(
                SlotObservation.occupied(Slot.SWORD, "item-sword"),
                SlotObservation.empty(Slot.ARMOR),
                SlotObservation.occupied(Slot.GLOVES, "item-gloves"),
                SlotObservation.empty(Slot.BOOTS));
    }

    public static void main(String[] args) {
        float minConf = EquipmentScreenAdapter.MIN_CONFIDENCE;
        float minMargin = EquipmentScreenAdapter.MIN_MARGIN;

        // 1. Known hero + complete slots -> snapshot.
        Snapshot s = EquipmentScreenAdapter.buildSnapshot("session-1", 5,
                hero("Марлена", 1, 0.95f, 0.40f), fullSlots(), minConf, minMargin);
        check(s.items.get(new Place("Марлена", Slot.SWORD)).equals("item-sword"), "sword item in snapshot");
        check(s.items.get(new Place("Марлена", Slot.ARMOR)).equals(""), "empty armor in snapshot");
        check(s.items.size() == 4, "snapshot has 4 slots");

        // 2. Unknown hero (class 0 / low confidence / low margin) -> stop.
        expectStopped(() -> EquipmentScreenAdapter.buildSnapshot("session-1", 5,
                hero("UNKNOWN", 0, 0.99f, 0.90f), fullSlots(), minConf, minMargin),
                "class 0 hero refused");
        expectStopped(() -> EquipmentScreenAdapter.buildSnapshot("session-1", 5,
                hero("Марлена", 1, 0.50f, 0.40f), fullSlots(), minConf, minMargin),
                "low confidence hero refused");
        expectStopped(() -> EquipmentScreenAdapter.buildSnapshot("session-1", 5,
                hero("Марлена", 1, 0.95f, 0.01f), fullSlots(), minConf, minMargin),
                "low margin hero refused");
        expectStopped(() -> EquipmentScreenAdapter.buildSnapshot("session-1", 5,
                hero("Марлена", 1, Float.NaN, 0.40f), fullSlots(), minConf, minMargin),
                "NaN confidence hero refused");

        // 3. Unknown slot -> stop.
        List<SlotObservation> withUnknown = Arrays.asList(
                SlotObservation.occupied(Slot.SWORD, "item-sword"),
                SlotObservation.unknown(Slot.ARMOR),
                SlotObservation.empty(Slot.GLOVES),
                SlotObservation.empty(Slot.BOOTS));
        expectStopped(() -> EquipmentScreenAdapter.buildSnapshot("session-1", 5,
                hero("Марлена", 1, 0.95f, 0.40f), withUnknown, minConf, minMargin),
                "unknown slot refused");

        // 4. Missing slot / duplicate slot -> stop.
        expectStopped(() -> EquipmentScreenAdapter.buildSnapshot("session-1", 5,
                hero("Марлена", 1, 0.95f, 0.40f),
                Arrays.asList(SlotObservation.empty(Slot.SWORD), SlotObservation.empty(Slot.ARMOR)),
                minConf, minMargin),
                "incomplete slots refused");
        expectStopped(() -> EquipmentScreenAdapter.buildSnapshot("session-1", 5,
                hero("Марлена", 1, 0.95f, 0.40f),
                Arrays.asList(SlotObservation.empty(Slot.SWORD), SlotObservation.empty(Slot.SWORD),
                        SlotObservation.empty(Slot.GLOVES), SlotObservation.empty(Slot.BOOTS)),
                minConf, minMargin),
                "duplicate slot refused");

        // 5. Occupied slot without itemRef -> stop.
        List<SlotObservation> noRef = Arrays.asList(
                SlotObservation.occupied(Slot.SWORD, ""),
                SlotObservation.empty(Slot.ARMOR),
                SlotObservation.empty(Slot.GLOVES),
                SlotObservation.empty(Slot.BOOTS));
        expectStopped(() -> EquipmentScreenAdapter.buildSnapshot("session-1", 5,
                hero("Марлена", 1, 0.95f, 0.40f), noRef, minConf, minMargin),
                "occupied slot without ref refused");

        // 6. Unique list row -> chosen; missing -> stop; duplicates -> stop.
        ItemRow target = new ItemRow("item-sword", "UR", 60, 4, 355823L, true);
        ItemRow other = new ItemRow("item-other", "UR", 44, 0, 172090L, true);
        ItemRow hidden = new ItemRow("item-hidden", "UR", 44, 0, 172090L, false);
        ItemRow chosen = EquipmentScreenAdapter.chooseRow(
                Arrays.asList(other, target, hidden), "item-sword");
        check(chosen == target, "unique visible row chosen");
        expectStopped(() -> EquipmentScreenAdapter.chooseRow(
                Arrays.asList(other, hidden), "item-sword"),
                "missing row refused");
        ItemRow dup1 = new ItemRow("item-gloves", "UR", 44, 0, 172090L, true);
        ItemRow dup2 = new ItemRow("item-gloves", "UR", 44, 0, 172090L, true);
        expectStopped(() -> EquipmentScreenAdapter.chooseRow(
                Arrays.asList(dup1, dup2), "item-gloves"),
                "duplicate rows refused (open details to distinguish)");
        expectStopped(() -> EquipmentScreenAdapter.chooseRow(
                Collections.<ItemRow>emptyList(), "item-sword"),
                "empty list refused");

        System.out.println("EquipmentScreenAdapterTest PASS (" + checks + ")");
    }
}
