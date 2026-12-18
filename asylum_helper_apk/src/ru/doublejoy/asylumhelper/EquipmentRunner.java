package ru.doublejoy.asylumhelper;

import java.io.IOException;

import ru.doublejoy.asylumhelper.EquipmentOpPlan.Gate;
import ru.doublejoy.asylumhelper.EquipmentOpPlan.Op;
import ru.doublejoy.asylumhelper.EquipmentOpPlan.Plan;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Snapshot;

/**
 * Drives a plan through an adapter. Any failed check stops the run: no retry,
 * no rollback. The journal keeps the unfinished operation, so restore refuses
 * until a new observation is confirmed by the player.
 */
final class EquipmentRunner {
    /** Live game access. Implementations must read screens and perform taps. */
    interface Adapter {
        /** Fresh inventory of every covered hero; sequence strictly increases. */
        Snapshot observe();

        /** One operation (tap sequence). Throws if the game did not confirm it. */
        void perform(Op op);
    }

    static final class Stopped extends RuntimeException {
        Stopped(String message, Throwable cause) { super(message, cause); }
    }

    /**
     * Real screen adapter is intentionally absent: game screens are not yet
     * described or verified. Fails closed on every call.
     */
    static final class UnconfirmedGameAdapter implements Adapter {
        @Override public Snapshot observe() {
            throw new IllegalStateException("Адаптер экранов не подтверждён: нужна проверка экранов игры");
        }

        @Override public void perform(Op op) {
            throw new IllegalStateException("Адаптер экранов не подтверждён: нужна проверка экранов игры");
        }
    }

    static void run(Plan plan, String confirmationId, Adapter adapter, EquipmentJournal journal)
            throws IOException {
        Gate gate = new Gate(plan);
        String session = plan.initial.session;
        try {
            gate.approve(confirmationId, adapter.observe());
            while (!gate.isComplete()) {
                Snapshot s = adapter.observe();
                Op op = gate.begin(s);
                journal.planned(session, s.sequence, op);
                adapter.perform(op);
                journal.done(session, s.sequence);
                gate.confirmAfter(adapter.observe());
            }
        } catch (IOException e) {
            gate.cancel();
            throw e;
        } catch (RuntimeException e) {
            gate.cancel();
            throw new Stopped(String.valueOf(e.getMessage()), e);
        }
    }
}
