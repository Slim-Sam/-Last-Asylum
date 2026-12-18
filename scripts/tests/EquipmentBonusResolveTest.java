package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import java.io.*;
import java.util.*;

/** EquipmentTable.resolveFourSlotsWithPopupBonus finishes all 4 slots without opening a dialog
 * and caches them as icon_table_verified. Neighbouring slots' stages compensate in the
 * (ATK, HP, DEF) bonus, so a unique match must survive a one-step icon misread. */
public class EquipmentBonusResolveTest {
    static final String[] K = {"tl", "bl", "tr", "br"};
    static void ok(boolean b, String why) { if (!b) throw new AssertionError(why); }
    static Bitmap load(File f) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int w = in.readInt(), h = in.readInt(); int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++) p[i] = 0xff000000 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            return new Bitmap(w, h, p);
        }
    }
    static List<EquipmentTable.EquipEntry> seq(String k, int lv) {
        List<EquipmentTable.EquipEntry> out = new ArrayList<>();
        for (int st = 0; st <= 5; st++) for (int sg = 0; sg <= 4; sg++) {
            EquipmentTable.EquipEntry e = EquipmentTable.lookup(k, "UR", lv, st, sg);
            if (e != null && e.level == lv && e.stars == st && e.stage == sg) out.add(e);
        }
        return out;
    }
    static EquipmentTable.EquipEntry stateOf(String k, int lv, int st, int sg) {
        for (EquipmentTable.EquipEntry e : seq(k, lv)) if (e.stars == st && e.stage == sg) return e;
        throw new AssertionError("no UR " + k + " Lv" + lv + " " + st + "*" + sg);
    }
    static EquipmentTable.IconRead icon(int slot, List<EquipmentTable.EquipEntry> cands) {
        EquipmentTable.EquipEntry p = cands.get(0);
        return new EquipmentTable.IconRead(slot, true, false, p.rarity, Integer.toString(p.level), p.level, 10f,
            p.stars, p.stage, cands.size() == 1, true, p, cands);
    }
    static long[] bonus(EquipmentTable.EquipEntry[] c) {
        long a = 0, h = 0, d = 0;
        for (int i = 0; i < 4; i++) { a += c[i].totalAtk100; h += c[i].totalHp100; d += c[i].totalDef100; } // R/SR boots carry ATK
        return new long[]{a / 100, h / 100, d / 100};
    }
    static String fmt(EquipmentTable.EquipEntry[] c) {
        if (c == null) return "null";
        StringBuilder sb = new StringBuilder();
        for (EquipmentTable.EquipEntry e : c) sb.append(e.rarity).append(e.level).append(' ').append(e.stars).append('*').append(e.stage).append("; ");
        return sb.toString();
    }

    public static void main(String[] a) throws Exception {
        // 1. Concrete case, Lv10 UR set: true sword 0★/1, bracers 0★/1, armor 0★/0, boots 0★/3.
        // Sword icon read clean as 0★/0 (one ray missed); bracers partial (0★/1..0★/3).
        // Sword 0★/0 + bracers 0★/2 gives the very same bonus: the old code verified both wrong.
        List<List<EquipmentTable.EquipEntry>> s = new ArrayList<>();
        for (String k : K) s.add(seq(k, 10));
        EquipmentTable.EquipEntry[] truth = {s.get(0).get(1), s.get(1).get(1), s.get(2).get(0), s.get(3).get(3)};
        EquipmentTable.EquipEntry[] alias = {s.get(0).get(0), s.get(1).get(2), s.get(2).get(0), s.get(3).get(3)};
        ok(Arrays.equals(bonus(truth), bonus(alias)), "Lv10 alias premise: " + Arrays.toString(bonus(truth)) + " vs " + Arrays.toString(bonus(alias)));
        EquipmentTable.IconRead[] reads = {
            icon(0, Collections.singletonList(s.get(0).get(0))),
            icon(1, Arrays.asList(s.get(1).get(2), s.get(1).get(1), s.get(1).get(3))),
            icon(2, Collections.singletonList(s.get(2).get(0))),
            icon(3, Arrays.asList(s.get(3).get(3), s.get(3).get(2), s.get(3).get(4)))};
        EquipmentTable.EquipEntry[] got = EquipmentTable.resolveFourSlotsWithPopupBonus(reads, null, bonus(truth));
        ok(got == null, "one-ray sword misread verified a compensating set: " + fmt(got) + " (truth " + fmt(truth) + ")");
        // A dialog-verified sword removes the ambiguity: the bonus then pins bracers exactly.
        got = EquipmentTable.resolveFourSlotsWithPopupBonus(reads, new EquipmentTable.EquipEntry[]{truth[0], null, null, null}, bonus(truth));
        ok(got != null && got[1].stage == 1 && got[3].stage == 3, "fixed sword: " + fmt(got));

        // 2. Model over every same-level UR set Lv10..60 (step 2): every clean (stage 0) slot misread as
        // its clean neighbour, partial slots read as truth±1. Never a wrong unique answer.
        long scen = 0, resolved = 0;
        List<String> wrong = new ArrayList<>();
        for (int lv = 10; lv <= 60; lv += 2) {
            s.clear();
            for (String k : K) s.add(seq(k, lv));
            int[] n = {s.get(0).size(), s.get(1).size(), s.get(2).size(), s.get(3).size()};
            for (int i0 = 0; i0 < n[0]; i0++) for (int i1 = 0; i1 < n[1]; i1++) for (int i2 = 0; i2 < n[2]; i2++) for (int i3 = 0; i3 < n[3]; i3++) {
                int[] ti = {i0, i1, i2, i3};
                EquipmentTable.EquipEntry[] t = new EquipmentTable.EquipEntry[4];
                for (int q = 0; q < 4; q++) t[q] = s.get(q).get(ti[q]);
                long[] b = bonus(t);
                List<List<EquipmentTable.EquipEntry>> nar = new ArrayList<>();
                for (int q = 0; q < 4; q++) {
                    List<EquipmentTable.EquipEntry> sq = s.get(q); int x = ti[q];
                    nar.add(t[q].stage > 0 ? new ArrayList<>(sq.subList(Math.max(0, x - 1), Math.min(sq.size(), x + 2))) : Collections.singletonList(sq.get(x)));
                }
                for (int q = 0; q < 4; q++) {
                    if (t[q].stage > 0 || t[q].stars == 5) continue;
                    for (int d = -1; d <= 1; d += 2) {
                        int y = ti[q] + d;
                        if (y < 0 || y >= n[q]) continue;
                        EquipmentTable.IconRead[] r = new EquipmentTable.IconRead[4];
                        for (int z = 0; z < 4; z++) r[z] = icon(z, z == q ? Collections.singletonList(s.get(q).get(y)) : nar.get(z));
                        scen++;
                        EquipmentTable.EquipEntry[] m = EquipmentTable.resolveFourSlotsWithPopupBonus(r, null, b);
                        if (m != null) { resolved++; if (wrong.size() < 5) wrong.add("truth " + fmt(t) + " -> " + fmt(m)); }
                    }
                }
            }
        }
        ok(scen > 500000, "too few misread scenarios " + scen);
        ok(wrong.isEmpty(), "misread icon sets verified wrongly (" + resolved + " of " + scen + "): " + wrong);

        // 2b. Finding 28: R/SR boots give ATK only (table and ЗНАНИЯ/40). Summing ATK over sword and
        // bracers alone (a) rejected the exact set and (b) verified a compensating wrong one:
        // UR Lv24 true sword 0★/1 + bracers 1★/1 + R boots ≡ sword 0★/0 + bracers 1★/2 without boots ATK.
        EquipmentTable.EquipEntry rBoots = EquipmentTable.lookup("br", "R", 0, 0, 0);
        EquipmentTable.EquipEntry srBoots = EquipmentTable.lookup("br", "SR", 15, 0, 0);
        ok(rBoots != null && rBoots.totalAtk100 > 0 && srBoots != null && srBoots.totalAtk100 > 0, "R/SR boots ATK premise");
        EquipmentTable.EquipEntry[] lowBoots = {stateOf("tl", 24, 0, 1), stateOf("bl", 24, 1, 1), stateOf("tr", 24, 0, 0), rBoots};
        EquipmentTable.EquipEntry[] lowAlias = {stateOf("tl", 24, 0, 0), stateOf("bl", 24, 1, 2), lowBoots[2], rBoots};
        long[] lowBonus = bonus(lowBoots);
        EquipmentTable.EquipEntry[] exact = {lowBoots[0], lowBoots[1], lowBoots[2], srBoots};
        got = EquipmentTable.resolveFourSlotsWithPopupBonus(new EquipmentTable.IconRead[]{
            icon(0, Collections.singletonList(exact[0])), icon(1, Collections.singletonList(exact[1])),
            icon(2, Collections.singletonList(exact[2])), icon(3, Collections.singletonList(srBoots))}, exact, bonus(exact));
        ok(got != null && got[3] == srBoots, "exact set with SR boots rejected: " + fmt(got));
        got = EquipmentTable.resolveFourSlotsWithPopupBonus(new EquipmentTable.IconRead[]{
            icon(0, Arrays.asList(lowAlias[0], lowBoots[0])), icon(1, Arrays.asList(lowAlias[1], lowBoots[1])),
            icon(2, Collections.singletonList(lowBoots[2])), icon(3, Collections.singletonList(rBoots))}, null, lowBonus);
        ok(got == null || (got[0] == lowBoots[0] && got[1] == lowBoots[1]),
            "R boots: compensating sword/bracers verified: " + fmt(got) + " (truth " + fmt(lowBoots) + ")");

        // 3. Real device 720 cards (helper_data/scans) with real «Бонус снаряжения»: still 0 dialogs.
        Object[][] real = {
            {"artur_720.raw", new long[]{6828L, 1583676L, 10849L}, new int[][]{{0, 1}, {0, 0}, {2, 0}, {2, 0}}},
            {"daskal_720.raw", new long[]{6728L, 1601676L, 10929L}, new int[][]{{0, 0}, {0, 0}, {2, 2}, {2, 0}}}};
        for (Object[] c : real) {
            Bitmap bm = load(new File(a[0], (String) c[0]));
            float[][] boxes = EquipmentTable.refineFourSlotSquares(bm);
            EquipmentTable.IconRead[] r = new EquipmentTable.IconRead[4];
            for (int i = 0; i < 4; i++) r[i] = EquipmentTable.analyzeSlotIcon(bm, i, boxes[i], false);
            EquipmentTable.EquipEntry[] m = EquipmentTable.resolveFourSlotsWithPopupBonus(r, null, (long[]) c[1]);
            int[][] want = (int[][]) c[2];
            ok(m != null, c[0] + " no longer resolves without dialogs");
            for (int i = 0; i < 4; i++) ok(m[i].stars == want[i][0] && m[i].stage == want[i][1], c[0] + " slot " + i + ": " + fmt(m));
        }
        // 4. Stale cache (report 1.0.72, 16.12 20:37): Daskal boots UR Lv52 were cached as 2★/0, then
        // upgraded to 2★/1 — same badge level, near-identical icon, so maySkipSlot let the stale entry
        // through. The stat windows said ATK 6728 / HP 1938410 / DEF 11508, which only 2★/1 gives.
        EquipmentTable.EquipEntry sword = stateOf("tl", 44, 0, 0), bracers = stateOf("bl", 44, 0, 0);
        EquipmentTable.EquipEntry armor = stateOf("tr", 56, 3, 0);
        EquipmentTable.EquipEntry bootsStale = stateOf("br", 52, 2, 0), bootsTrue = stateOf("br", 52, 2, 1);
        long[] daskal = {6728L, 1938410L, 11508L};
        EquipmentTable.EquipEntry[] trueSet = {sword, bracers, armor, bootsTrue};
        ok(Arrays.equals(EquipmentTable.slotsBonus(trueSet), daskal), "Daskal 2*1 premise: " + Arrays.toString(EquipmentTable.slotsBonus(trueSet)));
        EquipmentTable.EquipEntry[] cachedAll = {sword, bracers, armor, bootsStale};
        ok(!Arrays.equals(EquipmentTable.slotsBonus(cachedAll), daskal), "stale 2*0 must differ from the windows");
        ok(EquipmentTable.fixedSlotsContradictPopupBonus(new EquipmentTable.IconRead[4], cachedAll, daskal),
            "all four slots from cache, sum != popup bonus: must be rejected");
        ok(!EquipmentTable.fixedSlotsContradictPopupBonus(new EquipmentTable.IconRead[4], trueSet, daskal),
            "true cached set must be kept");
        // Boots from the stale cache, the rest read from icons: no combination reaches the bonus.
        EquipmentTable.IconRead[] dr = {icon(0, Collections.singletonList(sword)), icon(1, Collections.singletonList(bracers)),
            icon(2, Collections.singletonList(armor)), null};
        ok(EquipmentTable.fixedSlotsContradictPopupBonus(dr, new EquipmentTable.EquipEntry[]{null, null, null, bootsStale}, daskal),
            "stale cached boots + icons must be rejected");
        // After rejection the boots icon (2★/0..2★/1 partial read) together with the bonus pins 2★/1.
        dr[3] = icon(3, Arrays.asList(bootsStale, bootsTrue));
        got = EquipmentTable.resolveFourSlotsWithPopupBonus(dr, null, daskal);
        ok(got != null && got[3].stars == 2 && got[3].stage == 1, "boots re-read from icon: " + fmt(got));
        // Unknown pool (unconfident icon) or no bonus: nothing to prove, the cache stays.
        ok(!EquipmentTable.fixedSlotsContradictPopupBonus(new EquipmentTable.IconRead[4],
            new EquipmentTable.EquipEntry[]{null, null, null, bootsStale}, daskal), "unknown icons: keep cache");
        ok(!EquipmentTable.fixedSlotsContradictPopupBonus(new EquipmentTable.IconRead[4], cachedAll, null), "no bonus: keep cache");

        System.out.println("EquipmentBonusResolveTest OK: Lv10 compensation rejected; " + scen
            + " one-step icon misreads, none verified; real 720 Arthur/Daskal still resolve; stale cached 2*0 boots rejected");
    }
}
