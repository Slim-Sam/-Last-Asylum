package ru.doublejoy.asylumhelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/** Сверка DemonKingPlanner с эталоном scripts/demon_king_planner_ref.py (expected_plan.json). */
public final class DemonKingPlannerTest {
    static int checks;
    static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }
    static boolean close(double a, double b) { return Math.abs(a - b) <= 1e-6 * Math.max(1, Math.abs(b)); }

    public static void main(String[] a) throws Exception {
        JSONObject data = new JSONObject(new String(Files.readAllBytes(Paths.get(a[0])), StandardCharsets.UTF_8));
        JSONArray cnn = new JSONObject(new String(Files.readAllBytes(Paths.get(a[1])), StandardCharsets.UTF_8)).getJSONArray("cnn_heroes");
        JSONObject exp = new JSONObject(new String(Files.readAllBytes(Paths.get(a[2])), StandardCharsets.UTF_8));
        DemonKingPlanner pl = new DemonKingPlanner(cnn, data);
        check(pl.heroes().size() == 28, "героев " + pl.heroes().size());
        List<String> names = new ArrayList<>();
        for (DemonKingPlanner.Hero h : pl.heroes()) names.add(h.name);
        // 1) оценки отдельных пятёрок
        JSONArray probes = exp.getJSONArray("probes");
        for (int i = 0; i < probes.length(); i++) {
            JSONObject p = probes.getJSONObject(i);
            JSONArray t = p.getJSONArray("team");
            int[] idx = new int[t.length()];
            for (int k = 0; k < idx.length; k++) idx[k] = names.indexOf(t.getString(k));
            String bonus = null;
            for (String[] kg : DemonKingPlanner.KINGS) if (kg[0].equals(p.getString("king"))) bonus = kg[1];
            double v = pl.evaluate(idx, bonus, null);
            check(close(v, p.getDouble("total")), p.getString("king") + " " + t + ": java " + v + " vs ref " + p.getDouble("total"));
        }
        // 2) полный перебор: тот же лучший состав, раскладка и урон
        long t0 = System.nanoTime();
        List<DemonKingPlanner.Plan> plans = pl.planAll();
        long ms = (System.nanoTime() - t0) / 1_000_000;
        JSONArray kings = exp.getJSONArray("kings");
        for (int i = 0; i < kings.length(); i++) {
            JSONObject k = kings.getJSONObject(i);
            DemonKingPlanner.Plan p = plans.get(i);
            check(p.king.equals(k.getString("king")), "порядок королей");
            check(close(p.total, k.getDouble("total")), p.king + ": total " + p.total + " vs " + k.getDouble("total"));
            JSONArray team = k.getJSONArray("team");
            for (int j = 0; j < team.length(); j++) check(p.team.get(j).name.equals(team.getString(j)), p.king + ": состав " + j);
            JSONObject as = k.getJSONObject("assign");
            check(as.length() == p.assign.size(), p.king + ": число вещей");
            for (String key : as.keySet()) check(p.assign.get(key) != null && p.assign.get(key).owner.equals(as.getString(key)), p.king + ": " + key);
        }
        // 3) бонус фракции и защита от пустого профиля
        List<String> cls = new ArrayList<>();
        for (String c : new String[]{"Воин", "Воин", "Воин", "Колдун", "Колдун"}) cls.add(c);
        check(DemonKingPlanner.factionBonus(cls) == 0.10, "3+2");
        cls.set(4, "Рейнджер");
        check(DemonKingPlanner.factionBonus(cls) == 0.05, "3+1+1");
        cls.set(3, "Воин"); cls.set(4, "Воин");
        check(DemonKingPlanner.factionBonus(cls) == 0.20, "5");
        DemonKingPlanner empty = new DemonKingPlanner(new JSONArray(), data);
        check(empty.planAll().get(0).team.isEmpty(), "пустой профиль");
        check(empty.formatAll(empty.planAll()).contains("Обход героев"), "подсказка при пустом профиле");
        String text = pl.formatAll(plans);
        check(text.contains("Отряд 1: ") && text.contains("← "), "текст плана");
        check(pl.toJson(plans).getJSONArray("plans").length() == 3, "json плана");
        System.out.println(text);
        System.out.println("DemonKingPlannerTest PASS " + checks + " проверок, перебор трёх королей " + ms + " мс");
    }
}
