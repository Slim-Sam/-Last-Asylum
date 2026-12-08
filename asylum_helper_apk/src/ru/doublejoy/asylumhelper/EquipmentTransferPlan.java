package ru.doublejoy.asylumhelper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Offline-only first stage of equipment transfer. No taps, database writes,
 * resource spending or squad changes. Not connected to the Android runner.
 *
 * itemRef MUST be a session-local reference corroborated by a future live
 * inventory adapter, NOT an icon hash, OCR level or observation-store ID.
 * This class validates a caller's model; it cannot prove screen/item identity.
 * V1 allows transfers only into empty slots, not swaps or implicit unequipping.
 */
final class EquipmentTransferPlan {
    enum Slot { SWORD, ARMOR, GLOVES, BOOTS }

    static final class Place implements Comparable<Place> {
        final String hero;
        final Slot slot;
        Place(String hero, Slot slot) {
            this.hero = required(hero);
            if (slot == null) throw new IllegalArgumentException("Missing slot");
            this.slot = slot;
        }
        @Override public int compareTo(Place p) {
            int c = hero.compareTo(p.hero);
            return c == 0 ? slot.compareTo(p.slot) : c;
        }
        @Override public boolean equals(Object o) {
            return o instanceof Place && compareTo((Place)o) == 0;
        }
        @Override public int hashCode() { return 31 * hero.hashCode() + slot.hashCode(); }
    }

    static final class Move {
        final Place from, to;
        final String itemRef;
        Move(Place from, Place to, String itemRef) {
            if (from == null || to == null || from.equals(to) || from.slot != to.slot)
                throw new IllegalArgumentException("Invalid source/target slot");
            this.from = from;
            this.to = to;
            this.itemRef = required(itemRef);
        }
    }

    /** Complete coverage of all four normal slots of every involved hero.
     * Empty string means positively observed empty; missing key means unknown.
     * Freshness/authenticity is an adapter responsibility, never inferred here.
     */
    static final class Snapshot {
        final String session;
        final long sequence;
        final Map<Place, String> items;
        Snapshot(String session, long sequence, Map<Place, String> items) {
            this.session = required(session);
            if (sequence < 0 || items == null || items.isEmpty())
                throw new IllegalArgumentException("Missing snapshot");
            this.sequence = sequence;
            TreeMap<Place, String> copy = new TreeMap<>();
            Set<String> refs = new HashSet<>();
            Set<String> heroes = new HashSet<>();
            for (Map.Entry<Place, String> e : items.entrySet()) {
                if (e.getKey() == null || e.getValue() == null)
                    throw new IllegalArgumentException("Unknown slot");
                String ref = e.getValue();
                if (!ref.isEmpty()) {
                    required(ref);
                    if (!refs.add(ref)) throw new IllegalArgumentException("Ambiguous item reference");
                }
                copy.put(e.getKey(), ref);
                heroes.add(e.getKey().hero);
            }
            for (String hero : heroes) for (Slot slot : Slot.values()) {
                if (!copy.containsKey(new Place(hero, slot)))
                    throw new IllegalArgumentException("Incomplete hero equipment");
            }
            this.items = Collections.unmodifiableMap(copy);
        }
    }

    final Snapshot initial;
    final List<Move> moves;
    /** Confirmation must refer to this exact snapshot AND ordered plan. */
    final String confirmationId;

    EquipmentTransferPlan(Snapshot initial, List<Move> moves) {
        if (initial == null || moves == null || moves.isEmpty() || moves.size() > 100)
            throw new IllegalArgumentException("Missing or oversized plan");
        this.initial = initial;
        List<Move> copy = new ArrayList<>(moves);
        TreeMap<Place, String> state = new TreeMap<>(initial.items);
        Set<String> moved = new HashSet<>();
        for (Move m : copy) {
            if (m == null || !moved.add(m.itemRef))
                throw new IllegalArgumentException("Repeated item transfer");
            apply(state, m);
        }
        this.moves = Collections.unmodifiableList(copy);
        this.confirmationId = digest();
    }

    private static void apply(Map<Place, String> state, Move m) {
        if (!m.itemRef.equals(state.get(m.from)))
            throw new IllegalArgumentException("Source item mismatch");
        if (!"".equals(state.get(m.to)))
            throw new IllegalArgumentException("Target occupied or unknown; swaps not supported");
        state.put(m.from, "");
        state.put(m.to, m.itemRef);
    }

    /** State gate for a FUTURE executor. This class itself performs no actions.
     * Any failed check latches STOP. No auto-retry, rollback or resume after
     * process death; take a new inventory snapshot and request new approval.
     */
    static final class Gate {
        private final EquipmentTransferPlan plan;
        private Map<Place, String> expected;
        private long lastSequence;
        private int next;
        private boolean approved, pending, stopped;

        Gate(EquipmentTransferPlan plan) {
            if (plan == null) throw new IllegalArgumentException("Missing plan");
            this.plan = plan;
            expected = new TreeMap<>(plan.initial.items);
            lastSequence = plan.initial.sequence;
        }
        void approve(String confirmationId, Snapshot fresh) {
            if (approved || stopped || !plan.confirmationId.equals(confirmationId)) fail();
            check(fresh);
            approved = true;
        }
        Move begin(Snapshot fresh) {
            if (!approved || stopped || pending || next >= plan.moves.size()) fail();
            check(fresh);
            pending = true;
            return plan.moves.get(next);
        }
        void confirmAfter(Snapshot fresh) {
            if (stopped || !pending) fail();
            Map<Place, String> after = new TreeMap<>(expected);
            apply(after, plan.moves.get(next));
            // Verify the WHOLE covered inventory, not merely the destination.
            if (!valid(fresh) || !after.equals(fresh.items)) fail();
            expected = after;
            lastSequence = fresh.sequence;
            pending = false;
            next++;
        }
        void cancel() { stopped = true; }
        boolean isStopped() { return stopped; }
        boolean isComplete() { return !stopped && approved && !pending && next == plan.moves.size(); }
        private boolean valid(Snapshot s) {
            return s != null && plan.initial.session.equals(s.session) && s.sequence > lastSequence;
        }
        private void check(Snapshot s) {
            if (!valid(s) || !expected.equals(s.items)) fail();
            lastSequence = s.sequence;
        }
        private void fail() {
            stopped = true;
            throw new IllegalStateException("Transfer stopped; new observation and approval required");
        }
    }

    private String digest() {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            field(md, "equipment-transfer-v1");
            field(md, initial.session);
            field(md, Long.toString(initial.sequence));
            field(md, Integer.toString(initial.items.size()));
            for (Map.Entry<Place, String> e : initial.items.entrySet()) {
                place(md, e.getKey()); field(md, e.getValue());
            }
            field(md, Integer.toString(moves.size()));
            for (Move m : moves) { place(md, m.from); place(md, m.to); field(md, m.itemRef); }
            StringBuilder out = new StringBuilder();
            for (byte b : md.digest()) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }
    private static void place(MessageDigest md, Place p) { field(md, p.hero); field(md, p.slot.name()); }
    private static void field(MessageDigest md, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        md.update((byte)(b.length >>> 24)); md.update((byte)(b.length >>> 16));
        md.update((byte)(b.length >>> 8)); md.update((byte)b.length); md.update(b);
    }
    private static String required(String s) {
        if (s == null || s.trim().isEmpty() || !s.equals(s.trim()) || s.length() > 256)
            throw new IllegalArgumentException("Missing or invalid identifier");
        return s;
    }
}
