package ru.doublejoy.asylumhelper;

import java.util.*;
import static ru.doublejoy.asylumhelper.EquipmentTransferPlan.*;

public class EquipmentTransferPlanTest {
    static int assertions;
    static void ok(boolean b) { assertions++; if (!b) throw new AssertionError(); }
    static void rejects(Runnable r) {
        assertions++;
        try { r.run(); } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException e) { return; }
        throw new AssertionError("Expected refusal");
    }
    static Place p(String hero) { return new Place(hero, Slot.SWORD); }
    static Map<Place,String> inventory() {
        Map<Place,String> m = new HashMap<>();
        for (String h : Arrays.asList("donor", "target", "other"))
            for (Slot s : Slot.values()) m.put(new Place(h,s), "");
        m.put(p("donor"), "session-item-1");
        m.put(new Place("donor",Slot.GLOVES), "session-item-2");
        return m;
    }
    static Snapshot snap(long seq, Map<Place,String> m) { return new Snapshot("session-1",seq,m); }
    static EquipmentTransferPlan plan() {
        return new EquipmentTransferPlan(snap(1,inventory()), Arrays.asList(
            new Move(p("donor"),p("target"),"session-item-1"),
            new Move(new Place("donor",Slot.GLOVES),new Place("target",Slot.GLOVES),"session-item-2")));
    }
    static Gate approved(EquipmentTransferPlan plan) {
        Gate g = new Gate(plan); g.approve(plan.confirmationId,snap(2,inventory())); return g;
    }
    static Map<Place,String> afterFirst() {
        Map<Place,String> m=inventory();m.put(p("donor"),"");m.put(p("target"),"session-item-1");return m;
    }
    public static void main(String[] args) {
        EquipmentTransferPlan plan=plan();
        ok(plan.confirmationId.equals(plan().confirmationId));
        rejects(() -> plan.moves.clear());
        rejects(() -> plan.initial.items.clear());
        Map<Place,String> copied=inventory();Snapshot immutable=snap(1,copied);copied.clear();ok(immutable.items.size()==12);
        Map<Place,String> incomplete=inventory();incomplete.remove(p("target"));rejects(() -> snap(1,incomplete));
        Map<Place,String> duplicate=inventory();duplicate.put(p("target"),"session-item-1");rejects(() -> snap(1,duplicate));
        Map<Place,String> unknown=inventory();unknown.put(p("target"),null);rejects(() -> snap(1,unknown));
        rejects(() -> new Move(p("donor"),new Place("target",Slot.BOOTS),"session-item-1"));
        rejects(() -> new Move(p("donor"),p("donor"),"session-item-1"));
        rejects(() -> new EquipmentTransferPlan(plan.initial,Collections.<Move>emptyList()));
        rejects(() -> new EquipmentTransferPlan(plan.initial,Arrays.asList(new Move(p("donor"),p("target"),"wrong"))));
        Map<Place,String> occupied=inventory();occupied.put(p("target"),"another-sword");
        rejects(() -> new EquipmentTransferPlan(snap(1,occupied),plan.moves));
        rejects(() -> new EquipmentTransferPlan(plan.initial,Arrays.asList(plan.moves.get(0),new Move(p("target"),p("other"),"session-item-1"))));
        List<Move> reversed=new ArrayList<>(plan.moves);Collections.reverse(reversed);
        ok(!plan.confirmationId.equals(new EquipmentTransferPlan(plan.initial,reversed).confirmationId));
        Gate unapproved=new Gate(plan);rejects(() -> unapproved.begin(snap(2,inventory())));ok(unapproved.isStopped());
        Gate wrongApproval=new Gate(plan);rejects(() -> wrongApproval.approve("wrong",snap(2,inventory())));
        Gate stale=new Gate(plan);rejects(() -> stale.approve(plan.confirmationId,plan.initial));
        Gate wrongSession=new Gate(plan);rejects(() -> wrongSession.approve(plan.confirmationId,new Snapshot("another",2,inventory())));
        Gate changed=new Gate(plan);Map<Place,String> changedItems=inventory();changedItems.put(p("other"),"unexpected");
        rejects(() -> changed.approve(plan.confirmationId,snap(2,changedItems)));
        Gate twice=approved(plan);rejects(() -> twice.approve(plan.confirmationId,snap(3,inventory())));
        Gate staleBegin=approved(plan);rejects(() -> staleBegin.begin(snap(2,inventory())));
        Gate pending=approved(plan);pending.begin(snap(3,inventory()));rejects(() -> pending.begin(snap(4,inventory())));
        Gate noPending=approved(plan);rejects(() -> noPending.confirmAfter(snap(3,inventory())));
        Gate unchanged=approved(plan);unchanged.begin(snap(3,inventory()));rejects(() -> unchanged.confirmAfter(snap(4,inventory())));
        ok(unchanged.isStopped());rejects(() -> unchanged.confirmAfter(snap(5,afterFirst())));
        Gate offTarget=approved(plan);offTarget.begin(snap(3,inventory()));
        Map<Place,String> bad=afterFirst();bad.put(p("other"),"unexpected");rejects(() -> offTarget.confirmAfter(snap(4,bad)));
        Gate badSequence=approved(plan);badSequence.begin(snap(3,inventory()));rejects(() -> badSequence.confirmAfter(snap(3,afterFirst())));
        Gate cancelled=approved(plan);cancelled.cancel();rejects(() -> cancelled.begin(snap(3,inventory())));
        Gate g=approved(plan);ok(!g.isComplete());ok(g.begin(snap(3,inventory()))==plan.moves.get(0));
        g.confirmAfter(snap(4,afterFirst()));ok(!g.isComplete());
        ok(g.begin(snap(5,afterFirst()))==plan.moves.get(1));
        Map<Place,String> done=afterFirst();done.put(new Place("donor",Slot.GLOVES),"");done.put(new Place("target",Slot.GLOVES),"session-item-2");
        g.confirmAfter(snap(6,done));ok(g.isComplete());
        rejects(() -> g.begin(snap(7,done)));ok(g.isStopped());
        System.out.println("PASS EquipmentTransferPlan: " + assertions + " assertions (offline only)");
    }
}
