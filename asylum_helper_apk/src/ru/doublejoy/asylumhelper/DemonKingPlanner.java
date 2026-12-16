package ru.doublejoy.asylumhelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * «Король демонов» (16.12, игрок: «переодеть героев на новый состав для демона… именно Помощник должен это решить»).
 *
 * Помощник сам выбирает пятёрку для отряда 1 и раскладку мечей и наручей под каждого из трёх королей.
 * Входные данные — только то, что Помощник прочитал сам: герои обхода (атака, уровни и звёзды навыков,
 * пробуждение, надетые меч и наручи). Механика героев — из helper_data.json: hero_skills (значения навыков
 * по уровням и звёздам) и demon_kit (сколько целей бьёт навык, КД, пассивы; build_demon_kit.py).
 *
 * Модель (эталон и проверка — scripts/demon_king_planner_ref.py):
 *   урон героя = атака в бою × Σ(значение навыка × попадания × применений за бой) × личные бонусы
 *                × 1,5 классу с бонусом события × (1 + урон по монстрам);
 *   атака в бою = атака карточки − свои меч и наручи + назначенные, × (1 + бонус фракции + баффы атаки).
 *   Фракция: 5 одного класса +20%, 4 → +15%, 3+2 → +10%, 3 → +5%.
 * Король почти не бьёт (ЗНАНИЯ/37): броня, сапоги, танки и лечение в расчёт не входят.
 *
 * Из диаграммы характеристик героя (chart_sections обхода), если она прочитана:
 *   шанс крита = 5% (Formula 50002) + «Шанс крита↑» без своего снаряжения + назначенный меч + свои пассивы;
 *   крит бьёт ×(2 + «Урон крита↑») (Formula 50004), сопротивления у короля нет;
 *   ожидание прямого удара = 1 + шанс × (1 + урон крита); горение и кровотечение без крита (Formula 50007);
 *   «Скорость перезарядки навыков» делит КД навыков 2 и 3; «Урон монстрам↑» и «Урон героя-класса↑» — множители.
 *
 * Это только план: ничего не нажимает. Переодевание по плану — отдельный этап (нужна запись смены героя в отряде).
 */
final class DemonKingPlanner {
    /** Король → класс, которому событие даёт +50% урона (AbyssBoss.benefitType, экраны игрока 01–03.12). */
    static final String[][] KINGS = {{"Колдун", "Воин"}, {"Рейнджер", "Колдун"}, {"Воин", "Рейнджер"}};
    static final double BASE_CRIT = 0.05;      // Formula 50002: max(0, 0.05 + n1 − n2)
    static final double CRIT_BASE_MULT = 2.0;  // Formula 50004: крит ×(2 + урон крита − сопротивление)
    static final double LEVEL_GAMMA = 1.0;
    static final double CAST_SECONDS = 1.5;  // автоатака не идёт, пока герой применяет навык (допущение)
    static final double CLOSE_MARGIN = 0.10; // второй вариант ближе 10% — «проверить ударом»

    static final class Item {
        final String owner, slot, label;
        final double atk;
        double crit;   // меч: из диаграммы героя (со звёздами и вехами), иначе из base_stats_summary
        final long bm;
        Item(String owner, String slot, JSONObject g) {
            this.owner = owner;
            this.slot = slot;
            double a = g.optDouble("hero_bonus_atk_exact", Double.NaN);
            if (Double.isNaN(a) || a == 0) a = g.optDouble("card_base_atk", 0);
            this.atk = Double.isNaN(a) ? 0 : a;
            double c = 0;
            for (String part : g.optString("base_stats_summary", "").split(";")) {
                if (part.toLowerCase(Locale.ROOT).contains("крит") && part.contains("%")) {
                    String[] pp = part.split("\\+");
                    try { c += Double.parseDouble(pp[pp.length - 1].replace("%", "").replace(",", ".").trim()) / 100.0; }
                    catch (NumberFormatException ignored) {}
                }
            }
            this.crit = c;
            String lv = g.has("level") && !g.isNull("level") ? String.valueOf(g.opt("level")) : "";
            this.label = (g.optString("rarity", "?") + " " + lv).trim();
            this.bm = g.optLong("bm", 0);
        }
    }

    static final class Hero {
        final String name, key, cls, squad;
        final double atk, atkCd;
        final double critOther, critDmg, cdr, monsterChart, classDmg;
        final boolean hasChart;
        final int[] levels = new int[10], stars = new int[10];
        final int awaken;
        final JSONObject entry, kit;
        final Item tl, bl;
        Hero(JSONObject raw, String key, JSONObject entry, JSONObject kit) {
            this.name = raw.optString("name");
            this.key = key;
            this.entry = entry;
            this.kit = kit;
            this.cls = entry.optString("c");
            this.atk = parseDouble(raw.opt("attack"));
            this.atkCd = entry.optDouble("atkCd", 1.0);
            JSONObject s = raw.optJSONObject("skills");
            JSONArray lv = s == null ? null : s.optJSONArray("levels");
            JSONArray st = s == null ? null : s.optJSONArray("stars");
            if (lv == null) { levels[0] = levels[1] = levels[2] = levels[3] = 1; }
            else for (int i = 0; i < lv.length() && i < 10; i++) levels[i] = lv.optInt(i);
            if (st != null) for (int i = 0; i < st.length() && i < 10; i++) stars[i] = st.optInt(i);
            this.awaken = (int) parseDouble(raw.opt("awaken_level"));
            this.squad = raw.isNull("squad") ? "" : raw.optString("squad", "");
            JSONObject eq = raw.optJSONObject("equipment_slots");
            this.tl = item(eq, "tl");
            this.bl = item(eq, "bl");
            Map<String, double[]> totals = new HashMap<>();
            Map<String, Map<String, Double>> rows = new HashMap<>();
            JSONArray ch = raw.optJSONArray("chart_sections");
            for (int i = 0; ch != null && i < ch.length(); i++) {
                JSONObject sec = ch.optJSONObject(i);
                if (sec == null) continue;
                String title = sec.optString("title", "");
                totals.put(title, new double[]{pct(sec.opt("total"))});
                Map<String, Double> r = new HashMap<>();
                JSONArray rr = sec.optJSONArray("rows");
                for (int k = 0; rr != null && k < rr.length(); k++) {
                    JSONObject o = rr.optJSONObject(k);
                    if (o != null) r.put(o.optString("label", ""), pct(o.opt("value")));
                }
                rows.put(title, r);
            }
            double[] critTotal = totals.get("Шанс крита ↑");
            Double gearCrit = rows.containsKey("Шанс крита ↑") ? rows.get("Шанс крита ↑").get("Снаряжение") : null;
            if (gearCrit != null && tl != null) tl.crit = Math.max(0.0, gearCrit - (bl == null ? 0.0 : bl.crit));
            this.critOther = critTotal == null ? 0.0 : Math.max(0.0, critTotal[0] - (gearCrit == null ? 0.0 : gearCrit));
            this.critDmg = total(totals, "Урон крита ↑");
            this.cdr = total(totals, "Скорость перезарядки навыков");
            this.monsterChart = total(totals, "Урон монстрам ↑");
            double cd = 0.0;
            if (ch != null) for (int i = 0; i < ch.length(); i++) {
                JSONObject sec = ch.optJSONObject(i);
                String t = sec == null ? "" : sec.optString("title", "");
                if (t.startsWith("Урон героя-") && t.endsWith("↑")) { cd = totals.get(t)[0]; break; }
            }
            this.classDmg = cd;
            this.hasChart = critTotal != null;
        }
        private static double total(Map<String, double[]> totals, String title) {
            double[] v = totals.get(title);
            return v == null ? 0.0 : v[0];
        }
        double cd(double cd) { return cd / (1 + cdr); }
        double critMult(double chance) { return 1 + Math.min(1.0, Math.max(0.0, chance)) * (CRIT_BASE_MULT - 1 + critDmg); }
        double selfCrit() {
            double c = 0;
            JSONArray pas = passives();
            for (int k = 0; k < pas.length(); k++) {
                JSONObject p = pas.optJSONObject(k);
                if ("self_crit".equals(p.optString("kind")))
                    c += sval(p.optInt("slot"), p.has("comp") ? p.optInt("comp") : -1) / 100.0 * p.optDouble("uptime", 1.0);
            }
            return c;
        }
        private Item item(JSONObject eq, String slot) {
            JSONObject g = eq == null ? null : eq.optJSONObject(slot);
            return g != null && g.optBoolean("equipped") ? new Item(name, slot, g) : null;
        }
        JSONObject skill(int slot) {
            JSONArray arr = entry.optJSONArray("skills");
            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && o.optInt("slot") == slot) return o;
            }
            return null;
        }
        private final double[][] svalCache = new double[6][4];
        private final boolean[][] svalKnown = new boolean[6][4];
        double sval(int slot, int comp) {
            int c = comp + 1;
            if (slot >= 1 && slot <= 5 && c >= 0 && c < 4 && svalKnown[slot][c]) return svalCache[slot][c];
            JSONObject s = skill(slot);
            double v = s == null ? 0 : scaleValue(s, levels[slot - 1], stars[slot - 1], comp);
            if (slot >= 1 && slot <= 5 && c >= 0 && c < 4) { svalCache[slot][c] = v; svalKnown[slot][c] = true; }
            return v;
        }
        double ownAtk() { return (tl == null ? 0 : tl.atk) + (bl == null ? 0 : bl.atk); }
        double ownCrit() { return (tl == null ? 0 : tl.crit) + (bl == null ? 0 : bl.crit); }
        JSONArray passives() { JSONArray p = kit.optJSONArray("pas"); return p == null ? new JSONArray() : p; }
        JSONObject awakenKit() { JSONObject a = kit.optJSONObject("aw"); return a == null ? new JSONObject() : a; }
    }

    static final class Plan {
        String king, bonusCls;
        double total, runnerUpTotal;
        final List<Hero> team = new ArrayList<>();
        final List<Hero> runnerUp = new ArrayList<>();
        final Map<String, Item> assign = new HashMap<>();   // имя|слот
        final Map<String, Double> per = new HashMap<>();
    }

    private final List<Hero> heroes = new ArrayList<>();
    private final List<String> skipped = new ArrayList<>();
    private final double fight;
    private final List<Item> poolTl = new ArrayList<>(), poolBl = new ArrayList<>();
    /** [герой][число героев его класса в отряде 0..5] → {сумма % атаки за бой, личный множитель}. */
    private final double[][][] baseCache;

    DemonKingPlanner(JSONArray cnnHeroes, JSONObject helperData) {
        JSONObject catalog = helperData.optJSONObject("hero_skills");
        JSONObject kitAll = helperData.optJSONObject("demon_kit");
        if (catalog == null || kitAll == null) throw new IllegalArgumentException("нет hero_skills/demon_kit в helper_data.json");
        JSONObject kits = kitAll.optJSONObject("heroes");
        fight = kitAll.optDouble("fight_s", 30);
        for (int i = 0; cnnHeroes != null && i < cnnHeroes.length(); i++) {
            JSONObject raw = cnnHeroes.optJSONObject(i);
            if (raw == null) continue;
            String name = raw.optString("name", "");
            if (name.isEmpty()) continue;
            if (parseDouble(raw.opt("attack")) <= 0) { skipped.add(name + " (нет атаки)"); continue; }
            String key = name + " (" + raw.optString("rarity", "") + ")";
            if (!catalog.has(key)) key = name;
            JSONObject entry = catalog.optJSONObject(key), kit = kits == null ? null : kits.optJSONObject(key);
            if (entry == null || kit == null) { skipped.add(name + " (нет в каталоге)"); continue; }
            Hero h = new Hero(raw, key, entry, kit);
            heroes.add(h);
        }
        for (Hero h : heroes) { if (h.tl != null) poolTl.add(h.tl); if (h.bl != null) poolBl.add(h.bl); }
        Comparator<Item> byAtk = (a, b) -> a.atk != b.atk ? Double.compare(b.atk, a.atk) : Double.compare(b.crit, a.crit);
        Collections.sort(poolTl, byAtk);   // устойчивая сортировка, как sorted() в эталоне
        Collections.sort(poolBl, byAtk);
        baseCache = new double[heroes.size()][6][];
    }

    List<Hero> heroes() { return heroes; }
    List<String> skipped() { return skipped; }

    // ---------- навыки ----------

    static double scaleValue(JSONObject skill, int level, int tier, int comp) {
        JSONObject sc = skill.optJSONObject("scale");
        if (sc == null) return 0;
        JSONArray tiers = sc.optJSONArray("tiers");
        if (tiers == null || tiers.length() == 0) return 0;
        JSONArray row = tiers.optJSONArray(Math.max(0, Math.min(tier, tiers.length() - 1)));
        int m = sc.optInt("maxLv", 1);
        int lv = Math.max(1, Math.min(level, m));
        double t = m > 1 ? Math.pow((lv - 1) / (double) (m - 1), LEVEL_GAMMA) : 1.0;
        double best = 0;
        boolean first = true;
        for (int i = 0; row != null && i < row.length(); i++) {
            JSONArray ab = row.optJSONArray(i);
            double v = ab.optDouble(0) + (ab.optDouble(1) - ab.optDouble(0)) * t;
            if (comp >= 0) { if (i == Math.min(comp, row.length() - 1)) return v; continue; }
            if (first || v > best) { best = v; first = false; }
        }
        return best;
    }

    static int casts(double cd, double init, double fight) {
        if (fight < init) return 0;
        return (int) Math.floor((fight - init) / cd) + 1;
    }

    private static double byTier(JSONArray arr, int tier) {
        return arr.optDouble(Math.max(0, Math.min(tier, arr.length() - 1)));
    }

    private int castCount(Hero h) {
        int n = 0;
        JSONObject sk = h.kit.optJSONObject("sk");
        for (int slot = 2; slot <= 3; slot++) {
            JSONObject s = h.skill(slot);
            if (s == null) continue;
            JSONObject row = sk == null ? null : sk.optJSONObject(String.valueOf(slot));
            double cd = row != null && row.optDouble("cd", 0) > 0 ? row.optDouble("cd") : (s.optDouble("cd", 0) > 0 ? s.optDouble("cd") : 5.0);
            double init = row != null && row.optDouble("init", 0) > 0 ? row.optDouble("init") : cd;
            n += casts(h.cd(cd), h.cd(init), fight);
        }
        return n;
    }

    /** {сумма «% атаки × попадания» за бой / 100 — прямые удары, то же — горение/кровотечение, личный множитель}. */
    private double[] heroMultiplier(int idx, int same) {
        double[] cached = baseCache[idx][same];
        if (cached != null) return cached;
        Hero h = heroes.get(idx);
        JSONObject sk = h.kit.optJSONObject("sk");
        JSONObject aw = h.awakenKit();
        double total = 0, dots = 0;
        java.util.Iterator<String> it = sk.keys();
        List<String> slots = new ArrayList<>();
        while (it.hasNext()) slots.add(it.next());
        Collections.sort(slots);
        for (String ss : slots) {
            int slot = Integer.parseInt(ss);
            JSONObject row = sk.optJSONObject(ss);
            int tier = h.stars[slot - 1];
            double hits = byTier(row.optJSONArray("h"), tier);
            if (slot == 3 && h.awaken >= 10 && aw.optInt("lv10_slot3_hits", 0) > 0) hits = aw.optInt("lv10_slot3_hits");
            double perHit = h.sval(slot, -1);
            if (slot == 3 && h.awaken >= 10 && aw.optDouble("lv10_slot3_bonus", 0) > 0) perHit *= 1 + aw.optDouble("lv10_slot3_bonus") / 100.0;
            JSONArray dotArr = row.optJSONArray("dot");
            double dot = dotArr == null ? 0 : byTier(dotArr, tier);
            double n;
            if (slot == 1) n = Math.max(0.0, fight - CAST_SECONDS * castCount(h)) / h.atkCd;
            else n = casts(h.cd(row.optDouble("cd")), h.cd(row.optDouble("init")), fight);
            total += n * hits * perHit;
            dots += n * hits * dot;
        }
        JSONArray opening = aw.optJSONArray("lv20_opening");
        if (h.awaken >= 20 && opening != null) total += opening.optDouble(0) * opening.optDouble(1);
        JSONArray ultExtra = aw.optJSONArray("lv20_ult_extra");
        JSONObject ult = sk.optJSONObject("2");
        if (h.awaken >= 20 && ultExtra != null && ult != null)
            total += casts(h.cd(ult.optDouble("cd")), h.cd(ult.optDouble("init")), fight) * ultExtra.optDouble(0)
                * Math.min(ultExtra.optDouble(1), aw.optDouble("charges_per_class", 0) * same);
        if (h.awaken >= 1 && aw.optDouble("burn_stack_per_class", 0) > 0)
            dots += aw.optDouble("burn_stack_per_class") * same * aw.optDouble("burn_uptime", 1) * fight;
        double mult = 1.0;
        if (h.awaken >= 1 && aw.optDouble("charges_per_class", 0) > 0)
            mult *= 1 + aw.optDouble("charges_per_class") * same * aw.optDouble("charge_pct", 1) / 100.0 * 0.6;
        double[] r = {total / 100.0, dots / 100.0, mult};
        baseCache[idx][same] = r;
        return r;
    }

    static double factionBonus(List<String> classes) {
        Map<String, Integer> cnt = new HashMap<>();
        for (String c : classes) cnt.put(c, cnt.getOrDefault(c, 0) + 1);
        List<Integer> counts = new ArrayList<>(cnt.values());
        Collections.sort(counts, Collections.reverseOrder());
        int a = counts.isEmpty() ? 0 : counts.get(0), b = counts.size() > 1 ? counts.get(1) : 0;
        if (a >= 5) return 0.20;
        if (a == 4) return 0.15;
        if (a == 3) return b == 2 ? 0.10 : 0.05;
        return 0.0;
    }

    // ---------- оценка пятёрки ----------

    /** Урон пятёрки с лучшей раскладкой мечей/наручей; out (если не null) получает раскладку и урон по героям. */
    double evaluate(int[] idx, String bonusCls, Plan out) {
        int n = idx.length;
        Hero[] team = new Hero[n];
        List<String> classes = new ArrayList<>();
        for (int i = 0; i < n; i++) { team[i] = heroes.get(idx[i]); classes.add(team[i].cls); }
        double fb = factionBonus(classes);
        double[] m = new double[n], dm = new double[n], pm = new double[n], atkBuff = new double[n], monster = new double[n];
        for (int i = 0; i < n; i++) {
            int same = 0;
            for (Hero x : team) if (x.cls.equals(team[i].cls)) same++;
            double[] b = heroMultiplier(idx[i], same);
            m[i] = b[0]; dm[i] = b[1]; pm[i] = b[2]; atkBuff[i] = fb;
        }
        for (Hero src : team) {
            JSONArray pas = src.passives();
            for (int k = 0; k < pas.length(); k++) {
                JSONObject p = pas.optJSONObject(k);
                String kind = p.optString("kind");
                int slot = p.optInt("slot");
                double v = src.sval(slot, p.has("comp") ? p.optInt("comp") : -1) / 100.0;
                int star = src.stars[slot - 1];
                if ("atk_class".equals(kind)) {
                    for (int i = 0; i < n; i++) if (team[i].cls.equals(p.optString("cls"))) atkBuff[i] += v;
                } else if ("atk_all_uptime".equals(kind)) {
                    double dur = star >= 3 && p.has("dur3") ? p.optDouble("dur3") : p.optDouble("dur");
                    for (int i = 0; i < n; i++) atkBuff[i] += v * Math.min(1.0, dur / p.optDouble("cd"));
                } else if ("monster_team".equals(kind)) {
                    for (int i = 0; i < n; i++) monster[i] += v;
                } else if ("monster_class_uptime".equals(kind)) {
                    double dur = star >= 2 && p.has("dur2") ? p.optDouble("dur2") : p.optDouble("dur");
                    for (int i = 0; i < n; i++)
                        if (team[i].cls.equals(p.optString("cls")) && team[i] != src) monster[i] += v * Math.min(1.0, dur / p.optDouble("cd"));
                }
            }
        }
        // Лучшие мечи/наручи — героям с наибольшим уроном на единицу атаки.
        Integer[] order = new Integer[n];
        final double[] vpa = new double[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
            double e = team[i].critMult(BASE_CRIT + team[i].critOther + team[i].selfCrit());
            vpa[i] = (m[i] * e + dm[i]) * pm[i] * (team[i].cls.equals(bonusCls) ? 1.5 : 1.0) * (1 + atkBuff[i]);
        }
        java.util.Arrays.sort(order, (a, b) -> Double.compare(vpa[b], vpa[a]));
        Item[] tl = new Item[n], bl = new Item[n];
        for (int r = 0; r < n; r++) {
            if (r < poolTl.size()) tl[order[r]] = poolTl.get(r);
            if (r < poolBl.size()) bl[order[r]] = poolBl.get(r);
        }
        double[] atkNow = new double[n], critNow = new double[n];
        for (int i = 0; i < n; i++) {
            atkNow[i] = team[i].atk - team[i].ownAtk() + (tl[i] == null ? 0 : tl[i].atk) + (bl[i] == null ? 0 : bl[i].atk);
            critNow[i] = (tl[i] == null ? 0 : tl[i].crit) + (bl[i] == null ? 0 : bl[i].crit);
        }
        for (Hero src : team) {
            JSONArray pas = src.passives();
            for (int k = 0; k < pas.length(); k++) {
                JSONObject p = pas.optJSONObject(k);
                String kind = p.optString("kind");
                if (!"monster_top".equals(kind) && !"atk_top_uptime".equals(kind)) continue;
                int slot = p.optInt("slot");
                double v = src.sval(slot, p.has("comp") ? p.optInt("comp") : -1) / 100.0;
                List<Integer> cand = new ArrayList<>();
                for (int i = 0; i < n; i++) if ("atk_top_uptime".equals(kind) || team[i].cls.equals(p.optString("cls"))) cand.add(i);
                Collections.sort(cand, (a, b) -> Double.compare(atkNow[b], atkNow[a]));
                int top = Math.min(p.optInt("n"), cand.size());
                for (int c = 0; c < top; c++) {
                    int i = cand.get(c);
                    if ("monster_top".equals(kind)) monster[i] += v;
                    else {
                        int star = src.stars[slot - 1];
                        double dur = star >= 2 && p.has("dur2") ? p.optDouble("dur2") : p.optDouble("dur");
                        atkBuff[i] += v * Math.min(1.0, dur / p.optDouble("cd"));
                    }
                }
            }
        }
        double total = 0;
        for (int i = 0; i < n; i++) {
            Hero h = team[i];
            double self = pm[i];
            JSONArray pas = h.passives();
            for (int k = 0; k < pas.length(); k++) {
                JSONObject p = pas.optJSONObject(k);
                String kind = p.optString("kind");
                double v = h.sval(p.optInt("slot"), p.has("comp") ? p.optInt("comp") : -1) / 100.0;
                if ("self_dmg".equals(kind) || "self_atk".equals(kind)) self *= 1 + v;
            }
            double e = h.critMult(BASE_CRIT + h.critOther + critNow[i] + h.selfCrit());
            double cls = h.cls.equals(bonusCls) ? 1.5 : 1.0;
            double d = atkNow[i] * (1 + atkBuff[i]) * (m[i] * e + dm[i]) * self * cls
                * (1 + monster[i] + h.monsterChart) * (1 + h.classDmg);
            total += d;
            if (out != null) {
                out.per.put(h.name, d);
                if (tl[i] != null) out.assign.put(h.name + "|tl", tl[i]);
                if (bl[i] != null) out.assign.put(h.name + "|bl", bl[i]);
            }
        }
        return total;
    }

    /** Полный перебор пятёрок (C(28,5) ≈ 98 тыс.) для одного короля. */
    Plan plan(String king, String bonusCls) {
        int n = heroes.size();
        Plan p = new Plan();
        p.king = king;
        p.bonusCls = bonusCls;
        if (n < 5) return p;
        int[] best = null, second = null;
        double bestV = -1, secondV = -1;
        int[] c = {0, 1, 2, 3, 4};
        while (true) {
            double v = evaluate(c, bonusCls, null);
            if (v > bestV) { secondV = bestV; second = best; bestV = v; best = c.clone(); }
            else if (v > secondV) { secondV = v; second = c.clone(); }
            int i = 4;
            while (i >= 0 && c[i] == n - 5 + i) i--;
            if (i < 0) break;
            c[i]++;
            for (int j = i + 1; j < 5; j++) c[j] = c[j - 1] + 1;
        }
        p.total = evaluate(best, bonusCls, p);
        for (int i : best) p.team.add(heroes.get(i));
        if (second != null) { p.runnerUpTotal = secondV; for (int i : second) p.runnerUp.add(heroes.get(i)); }
        return p;
    }

    List<Plan> planAll() {
        List<Plan> out = new ArrayList<>();
        for (String[] k : KINGS) out.add(plan(k[0], k[1]));
        return out;
    }

    // ---------- вывод ----------

    static String slotName(String slot) { return "tl".equals(slot) ? "меч" : "наручи"; }

    String format(Plan p) {
        StringBuilder b = new StringBuilder();
        b.append("Король: ").append(p.king).append(" скверны — +50% урона: ").append(p.bonusCls).append('\n');
        if (p.team.isEmpty()) return b.append("  Мало героев в профиле — сначала «Обход героев».\n").toString();
        b.append("  Отряд 1: ");
        for (int i = 0; i < p.team.size(); i++) b.append(i == 0 ? "" : ", ").append(p.team.get(i).name);
        b.append('\n');
        List<Hero> sorted = new ArrayList<>(p.team);
        Collections.sort(sorted, (a, c) -> Double.compare(p.per.getOrDefault(c.name, 0.0), p.per.getOrDefault(a.name, 0.0)));
        for (Hero h : sorted) {
            b.append("   • ").append(h.name).append(" (").append(h.cls).append(")");
            b.append(String.format(Locale.ROOT, " ~%.0f%%", 100 * p.per.getOrDefault(h.name, 0.0) / Math.max(1e-9, p.total)));
            for (String s : new String[]{"tl", "bl"}) {
                Item it = p.assign.get(h.name + "|" + s);
                Item own = "tl".equals(s) ? h.tl : h.bl;
                if (it == null) b.append("; ").append(slotName(s)).append(" — нет");
                else if (it == own) b.append("; ").append(slotName(s)).append(" свой ").append(it.label);
                else b.append("; ").append(slotName(s)).append(' ').append(it.label).append(" ← ").append(it.owner);
            }
            b.append('\n');
        }
        if (!p.runnerUp.isEmpty() && p.total > 0) {
            double gap = 1 - p.runnerUpTotal / p.total;
            if (gap < CLOSE_MARGIN) {
                b.append("  Почти равно (−").append(String.format(Locale.ROOT, "%.1f", gap * 100)).append("%): ");
                for (int i = 0; i < p.runnerUp.size(); i++) b.append(i == 0 ? "" : ", ").append(p.runnerUp.get(i).name);
                b.append(" — проверить одним ударом\n");
            }
        }
        return b.toString();
    }

    String formatAll(List<Plan> plans) {
        StringBuilder b = new StringBuilder();
        for (Plan p : plans) b.append(format(p)).append('\n');
        b.append("Учтено героев: ").append(heroes.size());
        if (!skipped.isEmpty()) b.append(" · без данных: ").append(String.join(", ", skipped));
        int noChart = 0;
        for (Hero h : heroes) if (!h.hasChart) noChart++;
        b.append("\nОценка по навыкам, атаке и вещам из обхода; крит, перезарядка и урон — из диаграммы характеристик");
        if (noChart > 0) b.append(" (без диаграммы: ").append(noChart).append(" — крит 5%)");
        b.append("; броня и сапоги не трогаются (король почти не бьёт).");
        return b.toString();
    }

    /** План в журнал (ProfileUploader): что Помощник решил и почему. */
    JSONObject toJson(List<Plan> plans) {
        JSONObject o = new JSONObject();
        try {
            JSONArray arr = new JSONArray();
            for (Plan p : plans) {
                JSONObject j = new JSONObject();
                j.put("king", p.king).put("bonus_class", p.bonusCls).put("total", Math.round(p.total));
                JSONArray team = new JSONArray();
                for (Hero h : p.team) {
                    JSONObject t = new JSONObject().put("name", h.name).put("class", h.cls)
                        .put("est", Math.round(p.per.getOrDefault(h.name, 0.0)));
                    for (String s : new String[]{"tl", "bl"}) {
                        Item it = p.assign.get(h.name + "|" + s);
                        if (it != null) t.put(s, new JSONObject().put("from", it.owner).put("label", it.label).put("atk", Math.round(it.atk)).put("bm", it.bm));
                    }
                    team.put(t);
                }
                j.put("team", team);
                if (!p.runnerUp.isEmpty()) {
                    JSONArray ru = new JSONArray();
                    for (Hero h : p.runnerUp) ru.put(h.name);
                    j.put("runner_up", ru).put("runner_up_total", Math.round(p.runnerUpTotal));
                }
                arr.put(j);
            }
            o.put("plans", arr).put("heroes", heroes.size());
            if (!skipped.isEmpty()) o.put("skipped", new JSONArray(skipped));
        } catch (Exception ignored) {}
        return o;
    }

    /** «41.0%» → 0.41. */
    static double pct(Object v) {
        if (v == null || v == JSONObject.NULL) return 0;
        return parseDouble(String.valueOf(v).replace("%", "")) / 100.0;
    }

    static double parseDouble(Object v) {
        if (v == null || v == JSONObject.NULL) return 0;
        if (v instanceof Number) return ((Number) v).doubleValue();
        try { return Double.parseDouble(String.valueOf(v).replace(" ", "").replace(",", ".")); }
        catch (NumberFormatException e) { return 0; }
    }
}
