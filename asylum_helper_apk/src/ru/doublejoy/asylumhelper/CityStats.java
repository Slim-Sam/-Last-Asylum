package ru.doublejoy.asylumhelper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Расчёт города по тому, что «Обход города» записал в профиль (игрок 16.12: «после обхода сказать, с какой скоростью и
 * сколько солдат он может обучить за раз, с какой скоростью идёт лечение, сколько дерева он получает в час»).
 * <p>
 * Источники (account_route): residence.send — уровни всех копий зданий, residence.overview — бонусы выживших по копиям,
 * boost.economy — «Усиление» Святилища → «Экономика» (итог всех источников, кроме выживших; у «Скорости лечения» —
 * вместе с выжившими).
 * <p>
 * Формулы — из клиента 1.0.124 (Lua 5.4, декомпиляция 16.12):
 * <ul>
 * <li>Полигон (ARMY_CAMP, BFInfantryBattalion): за раз {@code floor(upgradeCount × (1 + % без выживших + % выживших
 *     копии) + выжившие копии)} — SoldierUtils.GetBarrackTrainLimit → BenefitData.GetBarrackNumber;</li>
 * <li>время обучения {@code ceil(N × soldierCostTime / (1 + скорость обучения))} — UIBarrackPreparePart → GetBarrackTime;
 *     уровень солдат — самый высокий с unLockCampLevel ≤ уровня полигона (T10 ещё и по условию);</li>
 * <li>лечение одного солдата {@code hospitalCostTime / (1 + скорость лечения)} — GetHealTime;</li>
 * <li>вместимость лазаретов {@code Σ floor(cureCount × (1 + %)) + выжившие копии} — GetTotalHospitalCapcity;</li>
 * <li>продукция в час {@code speed × (1 + % без выживших и построек + % выживших копии)} — BuildingUtils.GetResProductSpeed
 *     (Ферма — BFFarm, Лесопилка — BFSawmill, Цветник — BFIronMine);</li>
 * <li>Казарма (PARADE_GROUND): лимит войска {@code Σ floor(soldierCap × (1 + %) + выжившие)} — GetSoldiersLimit.</li>
 * </ul>
 * Копии одного здания в «Обзоре» и в «Отправить» идут в одном порядке; если бонусов выживших меньше, чем копий,
 * у недостающих бонус считается нулём и это пишется в notes (число — нижняя граница).
 */
final class CityStats {
    private CityStats() {}

    // Уровни 1…30 (индекс = уровень − 1), клиент 1.0.124.
    static final int[] TRAIN_COUNT = {33, 52, 104, 155, 203, 254, 304, 351, 363, 371, 381, 393, 402, 411, 425, 434, 445,
        453, 463, 475, 484, 492, 502, 512, 524, 531, 544, 553, 561, 573}; // BFInfantryBattalion.upgradeCount
    static final int[] ARMY_CAP = {2027, 2275, 2549, 2784, 3014, 3221, 3429, 3612, 3813, 4034, 4218, 4449, 4639, 4815,
        5025, 5224, 5416, 5650, 5830, 6023, 6233, 6417, 6621, 6829, 7017, 7225, 7437, 7626, 7837, 8033}; // BFParadeGround.soldierCap
    static final int[] CURE_COUNT = {677, 726, 789, 847, 891, 922, 997, 1018, 1080, 1131, 1199, 1219, 1278, 1346, 1374,
        1411, 1464, 1543, 1592, 1639, 1661, 1694, 1760, 1793, 1835, 1871, 1924, 1954, 1975, 2030}; // BFHospitalBaseInfo
    static final int[] FOOD_WOOD_SPEED = {144, 2190, 3646, 4374, 5827, 6554, 8009, 9455, 10180, 11630, 12366, 13817,
        14540, 15997, 17443, 18179, 19630, 20350, 21803, 23252, 23987, 25440, 26165, 27619, 28345, 29790, 31246, 31972,
        33428, 34158}; // BFFarm.speed = BFSawmill.speed, в час
    static final int[] HERB_SPEED = {72, 1474, 2206, 2930, 3669, 4396, 5128, 5852, 6590, 7319, 8048, 8770, 9510, 10231,
        10960, 11696, 12426, 13152, 13885, 14613, 15340, 16070, 16800, 17533, 18263, 18990, 19730, 20457, 21186, 21912}; // BFIronMine
    /** Солдаты T1…T10: уровень полигона для открытия, секунд обучения и лечения одного (SoldierAttr). */
    static final int[] SOLDIER_UNLOCK = {1, 3, 6, 10, 14, 17, 20, 24, 27, 30};
    static final int[] SOLDIER_TRAIN_SEC = {40, 60, 80, 100, 120, 140, 160, 180, 200, 220};
    static final int[] SOLDIER_HEAL_SEC = {12, 18, 24, 30, 36, 42, 48, 54, 60, 66};

    /**
     * Святилище ур. 1…30 — окно «Подробнее» (BFCastleBase: heroLvCap, heroLife, heroAttack = heroDefend; ур. 2–3 без
     * своего heroLvCap — берётся значение по умолчанию 5), мощь — Building 1001NN.ability. Таблица одна у всех игроков:
     * игрок 16.12 прислал окно — ур. 22–30 совпали до единицы, поэтому окно не открывается, нужен только уровень здания.
     */
    static final int[] CASTLE_HERO_CAP = {5, 5, 5, 15, 25, 30, 35, 40, 45, 50, 55, 60, 65, 70, 75, 80, 85, 90, 95, 100,
        105, 110, 115, 120, 125, 130, 135, 140, 145, 150};
    static final int[] CASTLE_HERO_LIFE = {1600, 3300, 5000, 6600, 8300, 10100, 11700, 13400, 15100, 16700, 18400, 20200,
        21800, 23500, 25200, 26800, 28500, 30200, 31900, 33600, 35300, 36900, 38600, 40400, 42000, 43700, 45400, 47000,
        48700, 50500};
    static final int[] CASTLE_HERO_ATK = {25, 48, 70, 94, 120, 145, 169, 193, 217, 241, 262, 288, 310, 336, 358, 386, 407,
        431, 456, 479, 504, 528, 554, 579, 603, 624, 647, 674, 695, 723}; // = heroDefend
    static final int[] CASTLE_POWER = {899, 1599, 2499, 3399, 4399, 5299, 6199, 6999, 8299, 9699, 11999, 14899, 17699,
        21199, 25599, 30899, 37399, 45699, 54899, 67300, 81500, 98300, 116700, 137300, 164400, 195900, 232300, 275200,
        325300, 384300};

    static int at(int[] t, int level) { return level >= 1 && level <= t.length ? t[level - 1] : -1; }
    static int tierFor(int campLevel) {
        int tier = 0;
        for (int i = 0; i < SOLDIER_UNLOCK.length; i++) if (campLevel >= SOLDIER_UNLOCK[i]) tier = i + 1;
        return tier;
    }

    /** Бонусы выживших одной копии здания: подпись (у процентов — с «%» в конце) → значение (проценты — доли). */
    static final class Copy {
        final java.util.Map<String, Double> v = new java.util.LinkedHashMap<>();
        double get(String label) { Double d = v.get(label); return d == null ? 0 : d; }
    }

    /** Строки здания из «Обзора» → копии: новая копия, когда подпись повторилась. null — здания в «Обзоре» нет. */
    static List<Copy> copies(JSONObject overview, String building) {
        if (overview == null) return null;
        JSONArray bs = overview.optJSONArray("buildings");
        if (bs == null) return null;
        List<Copy> out = null; Copy cur = null;
        for (int i = 0; i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            if (b == null || !building.equals(b.optString("name"))) continue;
            if (out == null) out = new ArrayList<>();
            cur = null; // новая группа (повтор здания после разрыва) — с новой копии
            JSONArray rows = b.optJSONArray("rows");
            for (int j = 0; rows != null && j < rows.length(); j++) {
                JSONObject r = rows.optJSONObject(j);
                String label = r == null ? "?" : r.optString("label", "?");
                if ("?".equals(label) || !r.has("value")) continue;
                double val = r.optDouble("value");
                if ("%".equals(r.optString("unit"))) { val /= 100.0; label += "%"; } // «Вместимость лазарета↑» бывает и целым, и %
                if (cur == null || cur.v.containsKey(label)) { cur = new Copy(); out.add(cur); }
                cur.v.put(label, val);
            }
        }
        return out;
    }

    /** Уровни копий здания из «Отправить» (порядок экрана); пусто — здания нет. */
    static List<Integer> levels(JSONObject send, String building) {
        List<Integer> out = new ArrayList<>();
        JSONArray bs = send == null ? null : send.optJSONArray("buildings");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            if (b == null || !building.equals(b.optString("name"))) continue;
            JSONArray lv = b.optJSONArray("levels");
            for (int j = 0; lv != null && j < lv.length(); j++) out.add(lv.optInt(j, -1));
        }
        return out;
    }

    /** Значение строки «Экономики» («39.00%» → 0.39); NaN — не прочитано. */
    static double econ(JSONObject economy, String label) {
        JSONObject rows = economy == null ? null : economy.optJSONObject("rows");
        JSONObject r = rows == null ? null : rows.optJSONObject(label);
        if (r == null) return Double.NaN;
        String s = r.optString("v", "").replace(",", "").trim();
        try {
            if (s.endsWith("%")) return Double.parseDouble(s.substring(0, s.length() - 1)) / 100.0;
            return Double.parseDouble(s);
        } catch (NumberFormatException e) { return Double.NaN; }
    }

    /** Сумма строки по всем зданиям «Обзора» (общий бонус выживших, например «Скорость обучения↑»). */
    static double overviewSum(JSONObject overview, String label) {
        double s = 0;
        JSONArray bs = overview == null ? null : overview.optJSONArray("buildings");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONArray rows = bs.optJSONObject(i) == null ? null : bs.optJSONObject(i).optJSONArray("rows");
            for (int j = 0; rows != null && j < rows.length(); j++) {
                JSONObject r = rows.optJSONObject(j);
                if (r != null && label.equals(r.optString("label")) && r.has("value"))
                    s += "%".equals(r.optString("unit")) ? r.optDouble("value") / 100.0 : r.optDouble("value");
            }
        }
        return s;
    }

    /**
     * Расчёт по account_route. null — уровней зданий («Отправить») ещё нет.
     * {"train":{"per_camp":[{"level","tier","count","sec"}],"count","speed"},"heal":{…},"hospital_cap",
     *  "production":{"food","wood","herb"},"army_cap","notes":[…]}
     */
    static JSONObject compute(JSONObject route) throws JSONException { return compute(route, null); }
    /** То же и Святилище: потолок уровня героя и кто из героев (cnn_heroes: name, level) в него упёрся. */
    static JSONObject compute(JSONObject route, JSONArray heroes) throws JSONException {
        if (route == null) return null;
        JSONObject res = route.optJSONObject("residence");
        JSONObject send = res == null ? null : res.optJSONObject("send");
        if (send == null) return null;
        JSONObject ov = res.optJSONObject("overview");
        JSONObject boost = route.optJSONObject("boost");
        JSONObject eco = boost == null ? null : boost.optJSONObject("economy");
        JSONArray notes = new JSONArray();
        if (ov == null) notes.put("нет «Обзора» Резиденции — бонусы выживших не учтены");
        if (eco == null) notes.put("нет «Экономики» Святилища — общие бонусы не учтены");
        JSONObject out = new JSONObject();

        // --- обучение ---
        double trainSpeed = nz(econ(eco, "Скорость обучения↑")) + overviewSum(ov, "Скорость обучения↑");
        double trainPct = nz(econ(eco, "Вместимость обучения↑"));
        List<Integer> camps = levels(send, "Полигон");
        List<Copy> campW = copies(ov, "Полигон");
        note(notes, "Полигон", camps.size(), campW);
        JSONArray per = new JSONArray(); int total = 0;
        for (int i = 0; i < camps.size(); i++) {
            int lv = camps.get(i), base = at(TRAIN_COUNT, lv);
            if (base < 0) continue;
            Copy c = campW != null && i < campW.size() ? campW.get(i) : new Copy();
            int n = (int) Math.max(0, Math.floor(base * (1 + trainPct + c.get("Вместимость обучения↑%")) + Math.floor(c.get("Вместимость обучения"))));
            int tier = tierFor(lv);
            long sec = (long) Math.ceil(n * (double) SOLDIER_TRAIN_SEC[tier - 1] / Math.max(0.01, 1 + trainSpeed));
            per.put(new JSONObject().put("level", lv).put("tier", tier).put("count", n).put("sec", sec)
                .put("sec_one", SOLDIER_TRAIN_SEC[tier - 1] / Math.max(0.01, 1 + trainSpeed)));
            total += n;
        }
        out.put("train", new JSONObject().put("per_camp", per).put("count", total).put("speed", trainSpeed).put("cap_pct", trainPct));

        // --- лечение ---
        double healSpeed = econ(eco, "Скорость лечения↑"); // «Экономика» уже с выжившими (PlayerBenefitDisplay: 601)
        if (Double.isNaN(healSpeed)) healSpeed = overviewSum(ov, "Скорость лечения↑");
        double capPct = nz(econ(eco, "Вместимость лазарета↑"));
        List<Integer> hosp = levels(send, "Лазарет");
        List<Copy> hospW = copies(ov, "Лазарет");
        note(notes, "Лазарет", hosp.size(), hospW);
        // проценты вместимости от выживших идут в общий бонус (GetHealCapacity берёт все источники)
        if (hospW != null) for (Copy c : hospW) if (c.v.containsKey("Вместимость лазарета↑%")) capPct += c.get("Вместимость лазарета↑%");
        int cap = 0;
        for (int i = 0; i < hosp.size(); i++) {
            int base = at(CURE_COUNT, hosp.get(i));
            if (base < 0) continue;
            Copy c = hospW != null && i < hospW.size() ? hospW.get(i) : new Copy();
            cap += (int) Math.floor(base * (1 + capPct)) + (int) Math.floor(c.get("Вместимость лазарета↑"));
        }
        int topTier = 0; for (int lv : camps) topTier = Math.max(topTier, tierFor(lv));
        JSONObject heal = new JSONObject().put("speed", healSpeed).put("capacity", cap);
        if (topTier > 0) {
            double one = SOLDIER_HEAL_SEC[topTier - 1] / Math.max(0.01, 1 + healSpeed);
            heal.put("tier", topTier).put("sec_one", one).put("per_hour", (int) Math.floor(3600 / one));
            if (cap > 0) heal.put("full_sec", (long) Math.ceil(cap * one));
        }
        out.put("heal", heal);

        // --- продукция ---
        JSONObject prod = new JSONObject();
        prod.put("food", production(send, ov, eco, "Ферма", "Продукция зерна↑", FOOD_WOOD_SPEED, notes));
        prod.put("wood", production(send, ov, eco, "Лесопилка", "Продукция древесины↑", FOOD_WOOD_SPEED, notes));
        prod.put("herb", production(send, ov, eco, "Цветник", "Продукция травы↑", HERB_SPEED, notes));
        out.put("production", prod);

        // --- лимит войска ---
        double armyPct = nz(econ(eco, "Вместимость солдат в казармах↑"));
        List<Integer> bar = levels(send, "Казарма");
        List<Copy> barW = copies(ov, "Казарма");
        note(notes, "Казарма", bar.size(), barW);
        int army = 0;
        for (int i = 0; i < bar.size(); i++) {
            int base = at(ARMY_CAP, bar.get(i));
            if (base < 0) continue;
            Copy c = barW != null && i < barW.size() ? barW.get(i) : new Copy();
            army += (int) Math.floor(base * (1 + armyPct + c.get("Вместимость солдат в казармах↑%")) + c.get("Вместимость казарм"));
        }
        out.put("army_cap", army);
        JSONObject castle = castle(send, heroes);
        if (castle != null) out.put("castle", castle);
        JSONObject vip = vip(route);
        if (vip != null) out.put("vip", vip);
        out.put("notes", notes);
        return out;
    }

    /** Строки «Усиления», которым VIP что-то даёт, и короткие подписи для отчёта. */
    static final String[][] VIP_ROWS = {{"Скорость строительства↑", "стройка"}, {"Скорость исследований↑", "исследования"},
        {"Скорость обучения↑", "обучение"}, {"Скорость лечения↑", "лечение"}, {"Продукция зерна↑", "зерно"}, {"Продукция древесины↑", "дерево"},
        {"Продукция травы↑", "трава"}, {"Вместимость солдат в казармах↑", "казармы"}, {"Скорость создания снаряжения героя↑", "снаряжение"},
        {"Здоровье героя-воина↑", "герои (здоровье, атака, защита)"}, {"Общая скорость похода↑", "поход"}};
    /**
     * Уровень VIP со значка города (account_route.vip, игрок 16.12) → доля VIP по таблице игры в каждой строке
     * (VipBadge.SHARE). Это часть чисел «Усиления», уже учтённых в расчётах выше, — отдельно видно, сколько даёт VIP.
     */
    static JSONObject vip(JSONObject route) throws JSONException {
        JSONObject v = route == null ? null : route.optJSONObject("vip");
        int lv = v == null ? -1 : v.optInt("level", -1);
        if (lv < 0 || lv > VipBadge.MAX_LEVEL) return null;
        JSONObject rows = new JSONObject();
        for (String[] r : VIP_ROWS) rows.put(r[0], VipBadge.share(r[0], lv) / 100.0);
        JSONObject out = new JSONObject().put("level", lv).put("rows", rows);
        // окно VIP (17.12): действует ли VIP, сколько осталось, очки до следующего уровня
        if (v.has("window_ms")) out.put("from", "window");
        long now = System.currentTimeMillis(), until = v.optLong("until_ms", -1);
        out.put("active", VipWindow.active(v, now));
        if (until > now) out.put("days_left", (until - now) / VipWindow.DAY_MS);
        if (v.optLong("next", 0) > 0) out.put("points", v.optLong("points")).put("next", v.optLong("next"));
        return out;
    }

    /**
     * Святилище по уровню из «Отправить»: {level, hero_cap, hero_life, hero_atk, hero_def, power, next_cap?,
     * heroes_at_cap?, heroes_total?, below_cap?:[{name, level}]}; null — уровня нет.
     */
    static JSONObject castle(JSONObject send, JSONArray heroes) throws JSONException {
        List<Integer> lv = levels(send, "Святилище");
        int level = lv.isEmpty() ? -1 : lv.get(0);
        if (at(CASTLE_HERO_CAP, level) < 0) return null;
        int cap = at(CASTLE_HERO_CAP, level);
        JSONObject c = new JSONObject().put("level", level).put("hero_cap", cap).put("hero_life", at(CASTLE_HERO_LIFE, level))
            .put("hero_atk", at(CASTLE_HERO_ATK, level)).put("hero_def", at(CASTLE_HERO_ATK, level)).put("power", at(CASTLE_POWER, level));
        if (level < CASTLE_HERO_CAP.length) c.put("next_cap", at(CASTLE_HERO_CAP, level + 1));
        if (heroes == null) return c;
        int atCap = 0, total = 0;
        List<JSONObject> below = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < heroes.length(); i++) {
            JSONObject h = heroes.optJSONObject(i);
            if (h == null) continue;
            String name = h.optString("name", "").trim(), ls = h.optString("level", "").replaceAll("[^0-9]", "");
            if (name.isEmpty() || "?".equals(name) || ls.isEmpty() || ls.length() > 3 || !seen.add(name)) continue;
            int hl = Integer.parseInt(ls);
            if (hl < 1 || hl > cap) continue; // выше потолка не бывает — значит, уровень прочитан неверно
            total++;
            if (hl == cap) atCap++; else below.add(new JSONObject().put("name", name).put("level", hl));
        }
        if (total == 0) return c;
        java.util.Collections.sort(below, (a, b) -> b.optInt("level") - a.optInt("level"));
        JSONArray bl = new JSONArray(); for (JSONObject o : below) bl.put(o);
        return c.put("heroes_total", total).put("heroes_at_cap", atCap).put("below_cap", bl);
    }

    private static long production(JSONObject send, JSONObject ov, JSONObject eco, String building, String label, int[] speed, JSONArray notes) {
        List<Integer> lv = levels(send, building);
        List<Copy> w = copies(ov, building);
        note(notes, building, lv.size(), w);
        double pct = nz(econ(eco, label)), sum = 0;
        for (int i = 0; i < lv.size(); i++) {
            int base = at(speed, lv.get(i));
            if (base < 0) continue;
            Copy c = w != null && i < w.size() ? w.get(i) : new Copy();
            sum += base * (1 + pct + c.get(label + "%"));
        }
        return Math.round(sum);
    }

    private static void note(JSONArray notes, String building, int n, List<Copy> w) {
        if (w == null || n == 0) return;
        if (w.size() < n) notes.put(building + ": бонусы выживших прочитаны у " + w.size() + " из " + n + " — у остальных не учтены");
        else if (w.size() > n) notes.put(building + ": бонусов выживших " + w.size() + ", а копий " + n + " — лишние не учтены");
    }
    private static double nz(double d) { return Double.isNaN(d) ? 0 : d; }

    static String dur(double sec) {
        long s = Math.round(sec);
        if (s < 60) return s + " с";
        long d = s / 86400, h = s % 86400 / 3600, m = s % 3600 / 60;
        if (d > 0) return d + " д " + h + " ч " + m + " мин";
        if (h > 0) return h + " ч " + String.format(Locale.ROOT, "%02d", m) + " мин";
        return m + " мин " + (s % 60) + " с";
    }
    static String num(long v) { return String.format(Locale.ROOT, "%,d", v).replace(',', ' '); }
    static String pct(double v) { return String.format(Locale.ROOT, "%.1f%%", v * 100).replace(".0%", "%"); }

    /** Текст для игрока (по-русски, коротко). */
    static String text(JSONObject s) {
        if (s == null) return "Расчёта нет: сначала пройди «Обход города» до Резиденции (вкладка «Отправить» даёт уровни зданий).";
        StringBuilder b = new StringBuilder();
        JSONObject tr = s.optJSONObject("train");
        JSONArray per = tr == null ? null : tr.optJSONArray("per_camp");
        if (per != null && per.length() > 0) {
            b.append("Обучение (скорость +").append(pct(tr.optDouble("speed"))).append("): за раз ").append(num(tr.optInt("count"))).append(" солдат на ").append(per.length()).append(" полигонах\n");
            for (int i = 0; i < per.length(); i++) {
                JSONObject p = per.optJSONObject(i);
                b.append("  · полигон ур. ").append(p.optInt("level")).append(": ").append(num(p.optInt("count"))).append(" × T").append(p.optInt("tier"))
                    .append(" за ").append(dur(p.optDouble("sec"))).append(" (1 солдат ").append(String.format(Locale.ROOT, "%.0f", p.optDouble("sec_one"))).append(" с)")
                    .append(p.optInt("tier") == 10 ? " — T10, если он открыт" : "").append('\n');
            }
        }
        JSONObject h = s.optJSONObject("heal");
        if (h != null) {
            b.append("Лечение (скорость +").append(pct(h.optDouble("speed"))).append(")");
            if (h.has("sec_one")) b.append(": T").append(h.optInt("tier")).append(" — ").append(String.format(Locale.ROOT, "%.1f", h.optDouble("sec_one"))).append(" с на солдата, ~").append(num(h.optInt("per_hour"))).append(" в час");
            b.append("\n  · вместимость лазаретов ").append(num(h.optInt("capacity")));
            if (h.has("full_sec")) b.append(", полный лазарет — ").append(dur(h.optDouble("full_sec")));
            b.append('\n');
        }
        JSONObject p = s.optJSONObject("production");
        if (p != null) b.append("В час: дерево ").append(num(p.optLong("wood"))).append(", зерно ").append(num(p.optLong("food"))).append(", трава ").append(num(p.optLong("herb"))).append('\n');
        if (s.optInt("army_cap") > 0) b.append("Лимит войска (казармы): ").append(num(s.optInt("army_cap"))).append('\n');
        JSONObject c = s.optJSONObject("castle");
        if (c != null) {
            b.append("Святилище ур. ").append(c.optInt("level")).append(": потолок уровня героя ").append(c.optInt("hero_cap"))
                .append("; героям +").append(num(c.optInt("hero_life"))).append(" здоровья, +").append(c.optInt("hero_atk"))
                .append(" атаки и защиты; мощь здания ").append(num(c.optInt("power"))).append('\n');
            if (c.has("next_cap")) b.append("  · ур. ").append(c.optInt("level") + 1).append(" поднимет потолок до ").append(c.optInt("next_cap")).append('\n');
            else b.append("  · Святилище на максимуме — выше ").append(c.optInt("hero_cap")).append(" героя не поднять\n");
            if (c.has("heroes_total")) {
                b.append("  · на потолке ").append(c.optInt("heroes_at_cap")).append(" из ").append(c.optInt("heroes_total")).append(" героев");
                JSONArray bl = c.optJSONArray("below_cap");
                if (bl != null && bl.length() > 0) {
                    b.append("; ещё можно качать: ");
                    for (int i = 0; i < bl.length(); i++) {
                        JSONObject o = bl.optJSONObject(i);
                        b.append(i == 0 ? "" : ", ").append(o.optString("name")).append(' ').append(o.optInt("level"));
                    }
                }
                b.append('\n');
            }
        }
        JSONObject vp = s.optJSONObject("vip");
        if (vp != null) {
            JSONObject vr = vp.optJSONObject("rows");
            boolean on = vp.optBoolean("active", true);
            b.append("VIP ").append(vp.optInt("level")).append("window".equals(vp.optString("from")) ? " (окно VIP)" : " (значок в городе)")
                .append(on ? " даёт:" : " не активен — бонусы VIP сейчас не действуют; при активном дал бы:");
            boolean any = false;
            for (String[] r : VIP_ROWS) {
                double x = vr == null ? 0 : vr.optDouble(r[0], 0);
                if (x <= 0) continue;
                b.append(any ? ", " : " ").append(r[1]).append(" +").append(String.format(Locale.ROOT, x == Math.rint(x) ? "%.0f" : "%.1f", x)).append('%');
                any = true;
            }
            if (!any) b.append(" пока ничего");
            b.append('\n');
            if (vp.has("days_left") || vp.has("next")) {
                b.append("VIP:");
                if (vp.has("days_left")) b.append(" осталось ").append(vp.optLong("days_left")).append(" д.");
                if (vp.has("next")) b.append(vp.has("days_left") ? ";" : "").append(" очки ").append(String.format(Locale.ROOT, "%,d / %,d", vp.optLong("points"), vp.optLong("next")).replace(',', ' '))
                    .append(" — до VIP ").append(vp.optInt("level") + 1).append(" ещё ").append(String.format(Locale.ROOT, "%,d", vp.optLong("next") - vp.optLong("points")).replace(',', ' '));
                b.append('\n');
            }
        }
        JSONArray n = s.optJSONArray("notes");
        for (int i = 0; n != null && i < n.length(); i++) b.append("⚠ ").append(n.optString(i)).append('\n');
        return b.toString().trim();
    }
}
