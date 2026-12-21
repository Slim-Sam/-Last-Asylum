package ru.doublejoy.asylumhelper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Place;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Slot;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Snapshot;

/**
 * Recognition contract for the equipment-transfer screen adapter (step 1:
 * recognition only, no taps). Pure decision layer: the Android layer feeds it
 * already-recognized values (hero CNN match, slot reads, item-list rows) and
 * this class either builds a verified {@link Snapshot} / chooses a unique list
 * row, or stops with a reason. It never taps, never guesses identity, and
 * never treats an icon hash as a unique item id.
 *
 * Hero identity comes from {@code HeroIdCnn} (31 heroes, classes H01–H31);
 * the caller maps classIdx to a Russian name and passes confidence/margin.
 * Slot state comes from {@code EquipmentTable.analyzeSlotIcon} converted by
 * the caller: EMPTY only when definitely empty, OCCUPIED only when confident
 * with a corroborated session-local itemRef, otherwise UNKNOWN.
 */
final class EquipmentScreenAdapter {
    /** Conservative defaults matching the hero sweep (confidence ≥ 0.90). */
    static final float MIN_CONFIDENCE = 0.90f;
    static final float MIN_MARGIN = 0.05f;

    enum SlotState { EMPTY, OCCUPIED, UNKNOWN }

    static final class Stopped extends RuntimeException {
        Stopped(String message) { super(message); }
    }

    static final class HeroObservation {
        final String heroName;
        final int classIdx;
        final float confidence;
        final float margin;

        HeroObservation(String heroName, int classIdx, float confidence, float margin) {
            this.heroName = heroName;
            this.classIdx = classIdx;
            this.confidence = confidence;
            this.margin = margin;
        }
    }

    static final class SlotObservation {
        final Slot slot;
        final SlotState state;
        final String itemRef; // session-local ref for OCCUPIED; "" for EMPTY

        SlotObservation(Slot slot, SlotState state, String itemRef) {
            if (slot == null || state == null) throw new IllegalArgumentException("Missing slot or state");
            this.slot = slot;
            this.state = state;
            this.itemRef = itemRef == null ? "" : itemRef;
        }

        static SlotObservation empty(Slot slot) {
            return new SlotObservation(slot, SlotState.EMPTY, "");
        }

        static SlotObservation occupied(Slot slot, String itemRef) {
            return new SlotObservation(slot, SlotState.OCCUPIED, itemRef);
        }

        static SlotObservation unknown(Slot slot) {
            return new SlotObservation(slot, SlotState.UNKNOWN, "");
        }
    }

    /** One visible row of the item-choice list (icon, rarity, level, stars, BM, Replace button). */
    static final class ItemRow {
        final String itemRef;
        final String rarity;
        final int level;
        final int stars;
        final long bm;
        final boolean replaceVisible;

        ItemRow(String itemRef, String rarity, int level, int stars, long bm, boolean replaceVisible) {
            this.itemRef = itemRef;
            this.rarity = rarity;
            this.level = level;
            this.stars = stars;
            this.bm = bm;
            this.replaceVisible = replaceVisible;
        }
    }

    static boolean isHeroKnown(HeroObservation h, float minConf, float minMargin) {
        return h != null && h.classIdx > 0 && h.heroName != null && !h.heroName.isEmpty()
                && !"UNKNOWN".equals(h.heroName)
                && Float.isFinite(h.confidence) && Float.isFinite(h.margin)
                && h.confidence >= minConf && h.margin >= minMargin;
    }

    /**
     * Builds a verified snapshot for one hero from recognized observations.
     * Throws {@link Stopped} on unknown hero, unknown slot, missing/duplicate
     * slot, or missing/duplicate itemRef. The returned snapshot is the only
     * input the planner/runner accept.
     */
    static Snapshot buildSnapshot(String session, long sequence, HeroObservation hero,
                                  List<SlotObservation> slots, float minConf, float minMargin) {
        if (!isHeroKnown(hero, minConf, minMargin))
            throw new Stopped("Hero not recognized by icon; stopped without taps");
        if (slots == null || slots.size() != Slot.values().length)
            throw new Stopped("Need exactly four slot observations");
        Set<Slot> seen = new HashSet<>();
        Map<Place, String> items = new TreeMap<>();
        for (SlotObservation s : slots) {
            if (s == null || !seen.add(s.slot))
                throw new Stopped("Missing or duplicate slot observation");
            if (s.state == SlotState.UNKNOWN)
                throw new Stopped("Slot " + s.slot.name() + " not recognized; stopped");
            if (s.state == SlotState.EMPTY) {
                items.put(new Place(hero.heroName, s.slot), "");
            } else {
                if (s.itemRef == null || s.itemRef.trim().isEmpty())
                    throw new Stopped("Occupied slot " + s.slot.name() + " has no item reference");
                items.put(new Place(hero.heroName, s.slot), s.itemRef);
            }
        }
        // Snapshot validates completeness and unique item refs.
        return new Snapshot(session, sequence, items);
    }

    /**
     * Chooses the unique visible list row for the target item. Duplicate
     * visible items (e.g. two identical UR44 gloves with the same BM) are
     * ambiguous: stop instead of guessing by position.
     */
    static ItemRow chooseRow(List<ItemRow> rows, String targetItemRef) {
        if (rows == null || targetItemRef == null || targetItemRef.trim().isEmpty())
            throw new Stopped("Missing item list or target reference");
        List<ItemRow> matches = new ArrayList<>();
        for (ItemRow r : rows) {
            if (r != null && targetItemRef.equals(r.itemRef) && r.replaceVisible) matches.add(r);
        }
        if (matches.isEmpty())
            throw new Stopped("Target item not found in visible list; stopped");
        if (matches.size() > 1)
            throw new Stopped("Ambiguous duplicate items in list; stopped, open details to distinguish");
        return matches.get(0);
    }
}
