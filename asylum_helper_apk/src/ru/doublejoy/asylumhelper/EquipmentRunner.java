package ru.doublejoy.asylumhelper;

import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;

import ru.doublejoy.asylumhelper.EquipmentOpPlan.Op;
import ru.doublejoy.asylumhelper.EquipmentOpPlan.Plan;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Place;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Snapshot;

/**
 * Executes a confirmed equipment plan through a live adapter. Every step is
 * journaled as planned/done and verified against a fresh snapshot of the
 * whole covered inventory. Any mismatch stops the run; there is no retry,
 * no blind continuation and no automatic rollback.
 */
final class EquipmentRunner {
    interface Adapter {
        Snapshot observe();
        void perform(Op op);
    }

    static final class Stopped extends RuntimeException {
        Stopped(String message) { super(message); }
    }

    static void run(Plan plan, String confirmationId, Adapter adapter, EquipmentJournal journal)
            throws IOException {
        if (plan == null || confirmationId == null || adapter == null || journal == null)
            throw new IllegalArgumentException("Missing plan, confirmation, adapter or journal");
        if (!plan.confirmationId.equals(confirmationId))
            throw new Stopped("Confirmation mismatch: nothing was tapped");
        Map<Place, String> expected = new TreeMap<>(plan.initial.items);
        long lastSequence = plan.initial.sequence;
        for (int i = 0; i < plan.ops.size(); i++) {
            Op op = plan.ops.get(i);
            Snapshot fresh = adapter.observe();
            checkFresh(fresh, plan.initial.session, lastSequence, expected);
            lastSequence = fresh.sequence;
            journal.planned(fresh.session, i, op);
            try {
                adapter.perform(op);
            } catch (RuntimeException e) {
                throw new Stopped("Tap not confirmed by game: " + e.getMessage());
            }
            Map<Place, String> after = new TreeMap<>(expected);
            EquipmentOpPlan.apply(after, op);
            Snapshot post = adapter.observe();
            checkFresh(post, plan.initial.session, lastSequence, after);
            journal.done(fresh.session, i);
            expected = after;
            lastSequence = post.sequence;
        }
    }

    private static void checkFresh(Snapshot s, String session, long lastSequence,
                                   Map<Place, String> expected) {
        if (s == null || !session.equals(s.session) || s.sequence <= lastSequence
                || !expected.equals(s.items))
            throw new Stopped("Game state changed or is unknown; stopped without further taps");
    }

    /**
     * Fail-closed placeholder for the future screen adapter. It refuses every
     * call until real screen recognition (hero icons, slots, item list) is
     * implemented and verified. Never use it to tap the game.
     */
    static final class UnconfirmedGameAdapter implements Adapter {
        @Override public Snapshot observe() {
            throw new IllegalStateException("Screen adapter not implemented: observe refused");
        }

        @Override public void perform(Op op) {
            throw new IllegalStateException("Screen adapter not implemented: perform refused");
        }
    }
}
