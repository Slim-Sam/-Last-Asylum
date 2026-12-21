package ru.doublejoy.asylumhelper;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import ru.doublejoy.asylumhelper.EquipmentOpPlan.Op;
import ru.doublejoy.asylumhelper.EquipmentOpPlan.Plan;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Place;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Slot;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Snapshot;

public class EquipmentOpPlanTest {
    static int checks;

    static void check(boolean b, String msg) {
        checks++;
        if (!b) throw new AssertionError(msg);
    }

    static void expectThrows(Class<? extends Throwable> type, Runnable r, String msg) {
        checks++;
        try {
            r.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) return;
            throw new AssertionError(msg + " (wrong exception: " + t + ")");
        }
        throw new AssertionError(msg + " (no exception)");
    }

    static final String SESSION = "session-1";
    static final String DONOR = "Марлена";
    static final String RECIPIENT = "Клэр";
    static final String OTHER = "Зоя";

    static Map<Place, String> initialState() {
        Map<Place, String> m = new TreeMap<>();
        for (String h : Arrays.asList(DONOR, RECIPIENT, OTHER))
            for (Slot s : Slot.values()) m.put(new Place(h, s), "");
        m.put(new Place(DONOR, Slot.SWORD), "m-sword");
        m.put(new Place(DONOR, Slot.ARMOR), "m-armor");
        m.put(new Place(DONOR, Slot.GLOVES), "m-gloves");
        m.put(new Place(DONOR, Slot.BOOTS), "m-boots");
        m.put(new Place(RECIPIENT, Slot.ARMOR), "d-armor");
        m.put(new Place(RECIPIENT, Slot.BOOTS), "d-boots");
        return m;
    }

    /** Fake game: applies ops to a state map, can fail or change state externally. */
    static final class Mock implements EquipmentRunner.Adapter {
        final Map<Place, String> state = new TreeMap<>(initialState());
        long seq = 10;
        int performs;
        int failOnPerform = -1;
        Runnable afterPerform;

        @Override public Snapshot observe() {
            return new Snapshot(SESSION, seq++, new TreeMap<>(state));
        }

        @Override public void perform(Op op) {
            performs++;
            if (performs == failOnPerform) throw new IllegalStateException("tap not confirmed by game");
            EquipmentOpPlan.apply(state, op);
            if (afterPerform != null) afterPerform.run();
        }
    }

    static Snapshot snap(long seq, Map<Place, String> items) {
        return new Snapshot(SESSION, seq, items);
    }

    static Plan planForPair() {
        return EquipmentOpPlan.forPairs(snap(1, initialState()),
                Collections.singletonList(DONOR), Collections.singletonList(RECIPIENT));
    }

    static File tempJournal() throws Exception {
        File f = File.createTempFile("equipment-journal", ".log");
        f.delete();
        f.deleteOnExit();
        return f;
    }

    public static void main(String[] args) throws Exception {
        // 1. Plan from donor/recipient pair: MOVE where recipient slot empty, EXCHANGE where occupied.
        Plan plan = planForPair();
        check(plan.ops.size() == 4, "4 operations for 4 slots");
        check(plan.ops.get(0).kind == EquipmentOpPlan.Kind.MOVE, "empty recipient sword -> MOVE");
        check(plan.ops.get(1).kind == EquipmentOpPlan.Kind.EXCHANGE, "occupied recipient armor -> EXCHANGE");
        check(plan.ops.get(2).kind == EquipmentOpPlan.Kind.MOVE, "empty recipient gloves -> MOVE");
        check(plan.ops.get(3).kind == EquipmentOpPlan.Kind.EXCHANGE, "occupied recipient boots -> EXCHANGE");

        // 2. Confirmation id: deterministic, order-sensitive.
        Plan again = planForPair();
        check(plan.confirmationId.equals(again.confirmationId), "confirmation id deterministic");
        List<Op> reversed = new ArrayList<>(plan.ops);
        Collections.reverse(reversed);
        Plan other = new Plan(plan.initial, reversed);
        check(!plan.confirmationId.equals(other.confirmationId), "confirmation id changes with order");

        // 3. Invalid plans fail closed.
        expectThrows(IllegalArgumentException.class, () -> new Plan(plan.initial,
                Arrays.asList(Op.move(new Place(DONOR, Slot.SWORD), new Place(RECIPIENT, Slot.SWORD), "m-sword"),
                        Op.move(new Place(DONOR, Slot.SWORD), new Place(RECIPIENT, Slot.SWORD), "m-sword"))),
                "repeated item rejected");
        expectThrows(IllegalArgumentException.class, () -> new Plan(plan.initial,
                Collections.singletonList(Op.move(new Place(DONOR, Slot.ARMOR), new Place(RECIPIENT, Slot.ARMOR), "m-armor"))),
                "MOVE into occupied slot rejected");
        expectThrows(IllegalArgumentException.class, () -> EquipmentOpPlan.forPairs(plan.initial,
                Arrays.asList(DONOR, DONOR), Arrays.asList(RECIPIENT, "Луи")),
                "duplicate donor rejected");
        expectThrows(IllegalArgumentException.class, () -> EquipmentOpPlan.forPairs(plan.initial,
                Collections.singletonList(DONOR), Collections.singletonList(DONOR)),
                "hero as donor and recipient rejected");
        Map<Place, String> incomplete = new TreeMap<>(initialState());
        incomplete.remove(new Place(RECIPIENT, Slot.BOOTS));
        expectThrows(IllegalArgumentException.class, () -> snap(1, incomplete),
                "incomplete hero equipment rejected");

        // 4. Empty donor slot is skipped explicitly (recipient keeps its item).
        Map<Place, String> donorEmpty = new TreeMap<>(initialState());
        donorEmpty.put(new Place(DONOR, Slot.GLOVES), "");
        Snapshot withEmpty = snap(1, donorEmpty);
        Plan skippedPlan = EquipmentOpPlan.forPairs(withEmpty,
                Collections.singletonList(DONOR), Collections.singletonList(RECIPIENT));
        check(skippedPlan.ops.size() == 3, "empty donor gloves -> skipped, 3 ops left");
        List<String> skipped = EquipmentOpPlan.skippedSlots(withEmpty,
                Collections.singletonList(DONOR), Collections.singletonList(RECIPIENT));
        check(skipped.size() == 1 && skipped.get(0).contains("GLOVES"), "skipped slot reported for UI");

        // 5. Full run with a fake game, then journal contents.
        File jf = tempJournal();
        EquipmentJournal journal = new EquipmentJournal(jf);
        Mock game = new Mock();
        EquipmentRunner.run(plan, plan.confirmationId, game, journal);
        check(game.performs == 4, "fake game performed 4 operations");
        check(game.state.get(new Place(RECIPIENT, Slot.SWORD)).equals("m-sword"), "recipient got donor sword");
        check(game.state.get(new Place(RECIPIENT, Slot.ARMOR)).equals("m-armor"), "recipient got donor armor");
        check(game.state.get(new Place(DONOR, Slot.ARMOR)).equals("d-armor"), "donor got recipient's old armor (exchange)");
        check(game.state.get(new Place(DONOR, Slot.BOOTS)).equals("d-boots"), "donor got recipient's old boots (exchange)");
        check(!journal.hasUnfinished(), "no unfinished operation after full run");
        check(Files.readAllLines(jf.toPath()).size() == 8, "journal: 4 planned + 4 done lines");

        // 6. Restore from the journal after a fresh reload (persistence).
        EquipmentJournal reloaded = new EquipmentJournal(jf);
        check(!reloaded.hasUnfinished(), "reloaded journal has no unfinished operation");
        Snapshot now = game.observe();
        Plan restore = reloaded.restorePlan(SESSION, now);
        check(restore.ops.size() == 4, "restore plan reverses all 4 operations");
        EquipmentRunner.run(restore, restore.confirmationId, game, reloaded);
        reloaded.restored(SESSION);
        check(game.state.equals(new TreeMap<>(initialState())), "restore returns exact initial equipment");
        expectThrows(IllegalStateException.class, () -> reloaded.restorePlan(SESSION, game.observe()),
                "second restore refused (session closed)");

        // 7. Stop on a tap the game did not confirm; the unfinished op blocks restore.
        File jf2 = tempJournal();
        EquipmentJournal j2 = new EquipmentJournal(jf2);
        Mock failing = new Mock();
        failing.failOnPerform = 2;
        expectThrows(EquipmentRunner.Stopped.class,
                () -> { try { EquipmentRunner.run(plan, plan.confirmationId, failing, j2); }
                        catch (java.io.IOException e) { throw new RuntimeException(e); } },
                "unconfirmed tap stops the run");
        check(j2.hasUnfinished(), "planned without done is unfinished");
        expectThrows(IllegalStateException.class, () -> j2.restorePlan(SESSION, failing.observe()),
                "restore refused while operation is unfinished");

        // 8. Wrong confirmation id: nothing happens.
        File jf3 = tempJournal();
        EquipmentJournal j3 = new EquipmentJournal(jf3);
        Mock idle = new Mock();
        expectThrows(EquipmentRunner.Stopped.class,
                () -> { try { EquipmentRunner.run(plan, "wrong-id", idle, j3); }
                        catch (java.io.IOException e) { throw new RuntimeException(e); } },
                "wrong confirmation id refused");
        check(idle.performs == 0 && !j3.hasUnfinished(), "wrong confirmation: no tap, no journal entry");

        // 9. External change in game after a done step: run stops, next step never tapped.
        File jf4 = tempJournal();
        EquipmentJournal j4 = new EquipmentJournal(jf4);
        Mock moved = new Mock();
        moved.afterPerform = () -> moved.state.put(new Place(RECIPIENT, Slot.BOOTS), "");
        expectThrows(EquipmentRunner.Stopped.class,
                () -> { try { EquipmentRunner.run(plan, plan.confirmationId, moved, j4); }
                        catch (java.io.IOException e) { throw new RuntimeException(e); } },
                "external change stops the run");
        check(j4.hasUnfinished() && moved.performs == 1, "external change at post-check leaves op unfinished; next step never tapped");

        // 10. Plan requires exact snapshot: a restore against an inconsistent state is refused.
        Map<Place, String> wrong = new TreeMap<>(initialState());
        wrong.put(new Place(RECIPIENT, Slot.SWORD), "stranger");
        expectThrows(IllegalArgumentException.class,
                () -> new Plan(snap(30, wrong), Collections.singletonList(
                        Op.move(new Place(RECIPIENT, Slot.SWORD), new Place(DONOR, Slot.SWORD), "m-sword"))),
                "restore against mismatched state refused");

        // 11. Live adapter is a fail-closed stub.
        expectThrows(IllegalStateException.class,
                () -> new EquipmentRunner.UnconfirmedGameAdapter().observe(),
                "unconfirmed game adapter refuses to observe");

        System.out.println("EquipmentOpPlanTest PASS (" + checks + ")");
    }
}
