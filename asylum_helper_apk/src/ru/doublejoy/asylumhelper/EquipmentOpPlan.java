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
 * Plan of equipment operations for donor/recipient pairs: MOVE into an empty
 * slot, or EXCHANGE of two items (the game's «Замена» button). Pure model:
 * performs no taps and writes nothing.
 *
 * Donor i gives all four slots to recipient i. An empty donor slot is skipped
 * (the recipient keeps its item; the skip must be shown in the UI plan, it is
 * not a silent decision). An occupied recipient slot becomes an EXCHANGE: the
 * donor item goes to the recipient, the recipient's old item goes to the
 * donor slot. Item references are session-local and must be corroborated by a
 * live adapter; this class cannot prove identity.
 */
final class EquipmentOpPlan {
    enum Kind { MOVE, EXCHANGE }

    static final class Op {
        final Kind kind;
        final Place a;      // MOVE: source (donor); EXCHANGE: first place (donor)
        final Place b;      // MOVE: target (recipient, empty); EXCHANGE: second place (recipient)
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
                for (byte b : md.digest())
                    out.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
                return out.toString();
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new AssertionError(e);
            }
        }
    }

    /** Applies one operation to a mutable state map, validating both places. */
    static void apply(Map<Place, String> state, Op op) {
        if (state == null || op == null) throw new IllegalArgumentException("Missing state or op");
        if (!op.itemA.equals(state.get(op.a)))
            throw new IllegalArgumentException("Source item mismatch");
        if (op.kind == Kind.MOVE) {
            if (!"".equals(state.get(op.b)))
                throw new IllegalArgumentException("MOVE target occupied or unknown");
            state.put(op.a, "");
            state.put(op.b, op.itemA);
        } else {
            if (!op.itemB.equals(state.get(op.b)))
                throw new IllegalArgumentException("Exchange item mismatch");
            state.put(op.a, op.itemB);
            state.put(op.b, op.itemA);
        }
    }

    /**
     * Builds a plan from donor/recipient pairs. Donor i gives all four slots to
     * recipient i. Empty donor slots are skipped (no op); occupied recipient
     * slots become EXCHANGE. The snapshot must contain complete equipment for
     * every involved hero.
     */
    static Plan forPairs(Snapshot snapshot, List<String> donors, List<String> recipients) {
        validatePairs(snapshot, donors, recipients);
        List<Op> ops = new ArrayList<>();
        for (int i = 0; i < donors.size(); i++) {
            String donor = donors.get(i);
            String recipient = recipients.get(i);
            for (Slot slot : Slot.values()) {
                Place from = new Place(donor, slot);
                Place to = new Place(recipient, slot);
                String donorItem = snapshot.items.get(from);
                String recipientItem = snapshot.items.get(to);
                if (donorItem == null || recipientItem == null)
                    throw new IllegalArgumentException("Incomplete hero equipment");
                if (donorItem.isEmpty()) continue; // skip: recipient keeps its item
                if (recipientItem.isEmpty()) ops.add(Op.move(from, to, donorItem));
                else ops.add(Op.exchange(from, to, donorItem, recipientItem));
            }
        }
        return new Plan(snapshot, ops);
    }

    /** Human-readable list of skipped slots (empty donor slot), for the UI plan. */
    static List<String> skippedSlots(Snapshot snapshot, List<String> donors, List<String> recipients) {
        validatePairs(snapshot, donors, recipients);
        List<String> skipped = new ArrayList<>();
        for (int i = 0; i < donors.size(); i++) {
            String donor = donors.get(i);
            String recipient = recipients.get(i);
            for (Slot slot : Slot.values()) {
                String donorItem = snapshot.items.get(new Place(donor, slot));
                if (donorItem != null && donorItem.isEmpty())
                    skipped.add(donor + " -> " + recipient + " " + slot.name() + ": слот донора пуст, пропущен");
            }
        }
        return skipped;
    }

    private static void validatePairs(Snapshot snapshot, List<String> donors, List<String> recipients) {
        if (snapshot == null || donors == null || recipients == null
                || donors.isEmpty() || donors.size() != recipients.size() || donors.size() > 20)
            throw new IllegalArgumentException("Invalid donor/recipient lists");
        Set<String> seenDonors = new HashSet<>();
        Set<String> seenRecipients = new HashSet<>();
        for (int i = 0; i < donors.size(); i++) {
            String donor = required(donors.get(i));
            String recipient = required(recipients.get(i));
            if (donor.equals(recipient))
                throw new IllegalArgumentException("Hero cannot be donor and recipient");
            if (!seenDonors.add(donor) || !seenRecipients.add(recipient))
                throw new IllegalArgumentException("Duplicate donor or recipient");
            for (Slot slot : Slot.values()) {
                if (!snapshot.items.containsKey(new Place(donor, slot))
                        || !snapshot.items.containsKey(new Place(recipient, slot)))
                    throw new IllegalArgumentException("Hero equipment not in snapshot");
            }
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

    private static String required(String s) {
        if (s == null || s.trim().isEmpty() || !s.equals(s.trim()) || s.length() > 256)
            throw new IllegalArgumentException("Missing or invalid identifier");
        return s;
    }
}
