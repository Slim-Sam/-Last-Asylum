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

import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Place;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Slot;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Snapshot;

/**
 * Plan of equipment operations: MOVE into an empty slot, or EXCHANGE of two
 * items (the game's «Замена» button). Pure model: performs no taps.
 *
 * Donor/recipient pairs: donor i gives all four slots to recipient i. A
 * recipient's current item goes to the donor's slot (exchange). An empty donor
 * slot is never taken from. Item references are session-local and must be
 * corroborated by a live adapter; this class cannot prove identity.
 */
final class EquipmentOpPlan {
    enum Kind { MOVE, EXCHANGE }

    static final class Op {
        final Kind kind;
        final Place a;      // MOVE: source; EXCHANGE: first place
        final Place b;      // MOVE: target (empty); EXCHANGE: second place
        final String itemA; // item currently at a
        final String itemB; // EXCHANGE: item currently at b; MOVE: ""

        Op(Kind kind, Place a, Place b, String itemA, String itemB) {
            if (kind == null || a == null || b == null || a.equals(b) || a.slot != b.slot)
                throw new IllegalArgumentException("Invalid op places");
            if (itemA == null || itemA.isEmpty()) throw new IllegalArgumentException("Missing item");
            if (kind == Kind.MOVE && (itemB == null || !itemB.isEmpty()))
                throw new IllegalArgumentException("MOVE takes no second item");
            if (kind == Kind.EXCHANGE && (itemB == null || itemB.isEmpty() || itemB.equals(itemA)))
                throw new IllegalArgumentException("EXCHANGE needs two distinct items");
            this.kind = kind;
            this.a = a;
            this.b = b;
            this.itemA = itemA;
            this.itemB = itemB;
        }

        static Op move(Place from, Place to, String item) {
            return new Op(Kind.MOVE, from, to, item, "");
        }

        static Op exchange(Place first, Place second, String itemFirst, String itemSecond) {
            return new Op(Kind.EXCHANGE, first, second, itemFirst, itemSecond);
        }

        /** The operation that restores the state before this one was applied. */
        Op reversed() {
            return kind == Kind.MOVE ? move(b, a, itemA) : exchange(a, b, itemB, itemA);
        }
    }

    static final class Plan {
        final Snapshot initial;
        final List<Op> ops;
        /** Confirmation must refer to this exact snapshot AND ordered operations. */
        final String confirmationId;

        Plan(Snapshot initial, List<Op> ops) {
            if (initial == null || ops == null || ops.isEmpty() || ops.size() > 100)
                throw new IllegalArgumentException("Missing or oversized plan");
            Map<Place, String> state = new TreeMap<>(initial.items);
            Set<String> used = new HashSet<>();
            for (Op op : ops) {
                if (op == null || !used.add(op.itemA)
                        || (op.kind == Kind.EXCHANGE && !used.add(op.itemB)))
                    throw new IllegalArgumentException("Repeated item in plan");
                apply(state, op);
            }
            this.initial = initial;
            this.ops = Collections.unmodifiableList(new ArrayList<>(ops));
            this.confirmationId = digest();
        }

        private String digest() {
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                field(md, "equipment-op-v1");
                field(md, initial.session);
                field(md, Long.toString(initial.sequence));
                field(md, Integer.toString(initial.items.size()));
                for (Map.Entry<Place, String> e : initial.items.entrySet()) {
                    place(md, e.getKey());
                    field(md, e.getValue());
                }
                field(md, Integer.toString(ops.size()));
                for (Op op : ops) {
                    field(md, op.kind.name());
                    place(md, op.a);
                    place(md, op.b);
                    field(md, op.itemA);
                    field(md, op.itemB);
                }
                StringBuilder out = new StringBuilder();
                for (byte x : md.digest()) out.append(String.format(java.util.Locale.ROOT, "%02x", x & 255));
                return out.toString();
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new AssertionError(e);
            }
        }
    }

    static void apply(Map<Place, String> state, Op op) {
        if (!op.itemA.equals(state.get(op.a))) throw new IllegalArgumentException("Source item mismatch");
        if (op.kind == Kind.MOVE) {
            if (!"".equals(state.get(op.b))) throw new IllegalArgumentException("Target occupied or unknown");
            state.put(op.a, "");
            state.put(op.b, op.itemA);
        } else {
            if (!op.itemB.equals(state.get(op.b))) throw new IllegalArgumentException("Second item mismatch");
            state.put(op.a, op.itemB);
            state.put(op.b, op.itemA);
        }
    }

    /**
     * Donor i → recipient i, all four slots. Empty donor slot: nothing taken.
     * Empty recipient slot: MOVE. Occupied recipient slot: EXCHANGE («Замена»).
     */
    static Plan forPairs(Snapshot snap, List<String> donors, List<String> recipients) {
        if (snap == null || donors == null || recipients == null
                || donors.isEmpty() || donors.size() != recipients.size() || donors.size() > 25)
            throw new IllegalArgumentException("Donors and recipients must pair up (1..25)");
        Set<String> seen = new HashSet<>();
        for (String h : donors) if (!seen.add(h)) throw new IllegalArgumentException("Duplicate hero");
        for (String h : recipients) if (!seen.add(h)) throw new IllegalArgumentException("Hero used twice");
        List<Op> ops = new ArrayList<>();
        for (int i = 0; i < donors.size(); i++) {
            String d = donors.get(i), r = recipients.get(i);
            for (Slot slot : Slot.values()) {
                Place pd = new Place(d, slot), pr = new Place(r, slot);
                String itemD = snap.items.get(pd), itemR = snap.items.get(pr);
                if (itemD == null || itemR == null) throw new IllegalArgumentException("Unknown slot");
                if (itemD.isEmpty()) continue;
                ops.add(itemR.isEmpty() ? Op.move(pd, pr, itemD) : Op.exchange(pd, pr, itemD, itemR));
            }
        }
        if (ops.isEmpty()) throw new IllegalArgumentException("Nothing to move");
        return new Plan(snap, ops);
    }

    /** Executes the plan one operation at a time; every step is checked against a fresh snapshot. */
    static final class Gate {
        private final Plan plan;
        private Map<Place, String> expected;
        private long lastSequence;
        private int next;
        private boolean approved, pending, stopped;

        Gate(Plan plan) {
            if (plan == null) throw new IllegalArgumentException("Missing plan");
            this.plan = plan;
            this.expected = new TreeMap<>(plan.initial.items);
            this.lastSequence = plan.initial.sequence;
        }

        void approve(String confirmationId, Snapshot fresh) {
            if (approved || stopped || !plan.confirmationId.equals(confirmationId)) fail();
            check(fresh);
            approved = true;
        }

        Op begin(Snapshot fresh) {
            if (!approved || stopped || pending || next >= plan.ops.size()) fail();
            check(fresh);
            pending = true;
            return plan.ops.get(next);
        }

        void confirmAfter(Snapshot fresh) {
            if (stopped || !pending) fail();
            Map<Place, String> after = new TreeMap<>(expected);
            apply(after, plan.ops.get(next));
            if (!valid(fresh) || !after.equals(fresh.items)) fail();
            expected = after;
            lastSequence = fresh.sequence;
            pending = false;
            next++;
        }

        void cancel() { stopped = true; }
        boolean isStopped() { return stopped; }
        boolean isComplete() { return !stopped && approved && !pending && next == plan.ops.size(); }

        private boolean valid(Snapshot s) {
            return s != null && plan.initial.session.equals(s.session) && s.sequence > lastSequence;
        }

        private void check(Snapshot s) {
            if (!valid(s) || !expected.equals(s.items)) fail();
            lastSequence = s.sequence;
        }

        private void fail() {
            stopped = true;
            throw new IllegalStateException("Stopped: new observation and approval required");
        }
    }

    private static void place(MessageDigest md, Place p) {
        field(md, p.hero);
        field(md, p.slot.name());
    }

    private static void field(MessageDigest md, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        md.update((byte) (b.length >>> 24));
        md.update((byte) (b.length >>> 16));
        md.update((byte) (b.length >>> 8));
        md.update((byte) b.length);
        md.update(b);
    }
}
