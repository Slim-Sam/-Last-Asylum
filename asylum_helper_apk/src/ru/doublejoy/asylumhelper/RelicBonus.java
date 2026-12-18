package ru.doublejoy.asylumhelper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Бонусы реликвий по таблице игры (игрок 17.12: «таблицу естественно встроить; с какого-то уровня реликвия начинает
 * исследоваться частями и потихоньку прибавляет бонус»). Данные — helper_data.json relic_table / relic_types
 * (DecorateUpgrade клиента v1.0.124, собирает build_lab_relics.py), формула — DecorationData.GetDecorateTotalBenefit:
 *
 * <ul>
 *   <li>пройденные уровни дают extrabenefit своей последней звезды (поле prev);</li>
 *   <li>уровень без звёзд — benefit + extrabenefit (fix);</li>
 *   <li>уровень со звёздами («Уровень: 4 → 5», полоса «16/54»): benefit растёт ровно по фрагментам
 *       b0 + (b1 − b0) · N / M, плюс extrabenefit последней достигнутой звезды (пороги stars).</li>
 * </ul>
 * Показ — как в игре: целые вниз (floor), проценты — ×100 с двумя знаками. Проверено на окнах 02.12 и 16.12:
 * Эполет воина 5 · 45/162 → 60066, Зуб зверя 43/162 → 59814, Эполет колдуна 24/162 → 409, рейнджера 19/162 → 403,
 * Панацея 4 · 8/54 → 2153 и 1.54 %, 16/54 → 2266 и 1.57 %.
 *
 * <p>Фрагменты уровня видны только в окне реликвии, поэтому окно открывается, когда «Детали бонусов» «Обзора» не
 * объясняются уже известным (уровни галереи + фрагменты прошлого чтения). Не прочитано и не выводится однозначно —
 * не выдумывается.
 */
final class RelicBonus {
    final Map<String, Relic> byName = new LinkedHashMap<>();
    final Map<String, String> typeName = new TreeMap<>(); // тип → подпись «Деталей бонусов»
    final Map<String, Boolean> typeInt = new TreeMap<>();

    static final class Level {
        final Map<String, Double> prev = new TreeMap<>(), fix, b0, b1;
        final int tc; final int[] starAt; final List<Map<String, Double>> starEx = new ArrayList<>();
        Level(JSONObject o) throws JSONException {
            put(prev, o.optJSONObject("prev"));
            if (o.has("fix")) { fix = new TreeMap<>(); put(fix, o.getJSONObject("fix")); b0 = b1 = null; tc = 0; starAt = new int[0]; }
            else {
                fix = null; b0 = new TreeMap<>(); b1 = new TreeMap<>();
                put(b0, o.getJSONObject("b0")); put(b1, o.getJSONObject("b1")); tc = o.getInt("tc");
                JSONArray st = o.getJSONArray("stars"); starAt = new int[st.length()];
                for (int i = 0; i < st.length(); i++) {
                    starAt[i] = st.getJSONArray(i).getInt(0);
                    Map<String, Double> m = new TreeMap<>(); put(m, st.getJSONArray(i).getJSONObject(1)); starEx.add(m);
                }
            }
        }
        boolean parts() { return fix == null; }
        private static void put(Map<String, Double> m, JSONObject o) {
            if (o == null) return;
            for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) { String k = it.next(); m.put(k, o.optDouble(k)); }
        }
    }

    static final class Relic {
        final int id, max; final String name, quality;
        final Map<Integer, Level> levels = new TreeMap<>();
        Relic(JSONObject o) throws JSONException {
            id = o.getInt("id"); max = o.getInt("max"); name = o.getString("name"); quality = o.optString("quality");
            JSONObject lv = o.getJSONObject("levels");
            for (java.util.Iterator<String> it = lv.keys(); it.hasNext(); ) { String k = it.next(); levels.put(Integer.parseInt(k), new Level(lv.getJSONObject(k))); }
        }
        /** Уровень со звёздами: фрагментов на уровень (M в «N/M»); 0 — уровень без частей (или 0 / нет такого). */
        int parts(int level) { Level l = levels.get(level); return l != null && l.parts() ? l.tc : 0; }
        /** Типы бонусов этой реликвии на уровне. */
        java.util.Set<String> types(int level) {
            java.util.Set<String> s = new java.util.TreeSet<>();
            Level l = levels.get(level);
            if (l == null) return s;
            s.addAll(l.prev.keySet());
            if (l.fix != null) s.addAll(l.fix.keySet()); else { s.addAll(l.b0.keySet()); s.addAll(l.b1.keySet()); }
            return s;
        }
        /** Бонус по типам (сырые значения таблицы) на уровне level с frag фрагментами (для уровня без частей — любое). Уровень 0 — пусто. */
        Map<String, Double> total(int level, int frag) {
            Map<String, Double> acc = new TreeMap<>();
            Level l = levels.get(level);
            if (l == null) return acc;
            add(acc, l.prev, 1);
            if (l.fix != null) { add(acc, l.fix, 1); return acc; }
            int f = Math.max(0, Math.min(l.tc, frag));
            java.util.Set<String> ts = new java.util.TreeSet<>(l.b0.keySet()); ts.addAll(l.b1.keySet());
            for (String t : ts) {
                double a = l.b0.getOrDefault(t, 0.0), b = l.b1.getOrDefault(t, 0.0);
                acc.merge(t, a + (b - a) * f / l.tc, Double::sum);
            }
            Map<String, Double> reach = null;
            for (int i = 0; i < l.starAt.length; i++) if (f >= l.starAt[i]) reach = l.starEx.get(i);
            if (reach != null) add(acc, reach, 1);
            return acc;
        }
        private static void add(Map<String, Double> acc, Map<String, Double> m, double k) { for (Map.Entry<String, Double> e : m.entrySet()) acc.merge(e.getKey(), e.getValue() * k, Double::sum); }
    }

    RelicBonus(JSONObject helperData) throws JSONException {
        JSONArray t = helperData.getJSONArray("relic_table");
        for (int i = 0; i < t.length(); i++) { Relic r = new Relic(t.getJSONObject(i)); byName.put(r.name, r); }
        JSONObject ty = helperData.getJSONObject("relic_types");
        for (java.util.Iterator<String> it = ty.keys(); it.hasNext(); ) {
            String k = it.next(); JSONObject o = ty.getJSONObject(k);
            typeName.put(k, o.getString("name")); typeInt.put(k, o.optBoolean("int"));
        }
    }

    private static RelicBonus cached;
    static synchronized RelicBonus get(android.content.Context ctx) {
        if (cached != null) return cached;
        try (java.io.InputStream in = ctx.getAssets().open("helper_data.json")) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            cached = new RelicBonus(new JSONObject(new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) { return null; }
        return cached;
    }

    /** Как игра показывает значение: «2266», «1.57%». */
    String show(String type, double v) {
        if (Boolean.TRUE.equals(typeInt.get(type))) return String.valueOf((long) Math.floor(v + 1e-9));
        return String.format(Locale.ROOT, "%.2f%%", Math.round(v * 10000 + 1e-7) / 100.0);
    }
    /** Подпись «Деталей бонусов» → тип; null — не знаем. */
    String typeOf(String label) { for (Map.Entry<String, String> e : typeName.entrySet()) if (e.getValue().equals(label)) return e.getKey(); return null; }

    /** Значения окна совпадают с таблицей для уровня и фрагментов (подпись → показ). Пусто — не с чем сверять (false). */
    boolean matchesWindow(Relic r, int level, int frag, Map<String, String> shown) {
        if (shown == null || shown.isEmpty()) return false;
        Map<String, Double> t = r.total(level, frag);
        for (Map.Entry<String, String> e : shown.entrySet()) {
            String ty = typeOf(e.getKey());
            if (ty == null || !t.containsKey(ty)) return false;
            if (!same(show(ty, t.get(ty)), e.getValue())) return false;
        }
        return true;
    }
    static boolean same(String a, String b) { return a.replace("+", "").replace(",", "").equals(b.replace("+", "").replace(",", "")); }

    /**
     * Сводка по аккаунту: уровни (имя → уровень) и фрагменты (имя → {уровень, N}) против «Деталей бонусов» «Обзора»
     * (подпись → показ). Реликвии на уровне с частями без фрагментов — «неизвестные»; если такая в своём типе одна,
     * её N выводится перебором 0…M: годится ровно одно значение по всем её типам — inferred. Итог — calc (тип-подпись →
     * показ, только у полностью известных типов), match (все типы «Обзора» сошлись), unknown, inferred.
     */
    final class Sum {
        final Map<String, String> calc = new TreeMap<>();
        final Map<String, Integer> inferred = new TreeMap<>();
        final List<String> unknown = new ArrayList<>(), mismatch = new ArrayList<>();
        boolean match;
    }
    Sum sum(Map<String, Integer> levels, Map<String, int[]> frags, Map<String, String> overview) {
        Sum s = new Sum();
        Map<String, Integer> known = new TreeMap<>(); // имя → N (для уровней с частями)
        List<String> unk = new ArrayList<>();
        for (Map.Entry<String, Integer> e : levels.entrySet()) {
            Relic r = byName.get(e.getKey());
            if (r == null || e.getValue() <= 0) continue;
            if (r.parts(e.getValue()) == 0) continue;
            int[] f = frags == null ? null : frags.get(e.getKey());
            if (f != null && f[0] == e.getValue()) known.put(e.getKey(), f[1]); else unk.add(e.getKey());
        }
        // вывод N неизвестных по «Обзору»: тип, где неизвестная одна
        boolean progress = overview != null && !overview.isEmpty();
        while (progress && !unk.isEmpty()) {
            progress = false;
            for (String name : new ArrayList<>(unk)) {
                Relic r = byName.get(name); int L = levels.get(name);
                java.util.Set<Integer> cand = null;
                for (String ty : r.types(L)) {
                    String label = typeName.get(ty), want = overview.get(label);
                    if (want == null) continue;
                    boolean alone = true;
                    for (String o : unk) if (!o.equals(name) && byName.get(o).types(levels.get(o)).contains(ty)) alone = false;
                    if (!alone) continue;
                    double rest = 0;
                    for (Map.Entry<String, Integer> e : levels.entrySet()) {
                        if (e.getKey().equals(name)) continue;
                        Relic q = byName.get(e.getKey());
                        if (q == null || e.getValue() <= 0) continue;
                        Integer n = known.get(e.getKey());
                        rest += q.total(e.getValue(), n == null ? 0 : n).getOrDefault(ty, 0.0);
                    }
                    java.util.Set<Integer> ok = new java.util.TreeSet<>();
                    for (int f = 0; f < r.parts(L); f++) if (same(show(ty, rest + r.total(L, f).getOrDefault(ty, 0.0)), want)) ok.add(f);
                    if (cand == null) cand = ok; else cand.retainAll(ok);
                }
                if (cand != null && cand.size() == 1) {
                    int f = cand.iterator().next();
                    known.put(name, f); s.inferred.put(name, f); unk.remove(name); progress = true;
                }
            }
        }
        s.unknown.addAll(unk);
        Map<String, Double> tot = new TreeMap<>();
        java.util.Set<String> unkTypes = new java.util.TreeSet<>();
        for (Map.Entry<String, Integer> e : levels.entrySet()) {
            Relic r = byName.get(e.getKey());
            if (r == null || e.getValue() <= 0) continue;
            if (unk.contains(e.getKey())) { unkTypes.addAll(r.types(e.getValue())); continue; }
            Integer n = known.get(e.getKey());
            for (Map.Entry<String, Double> t : r.total(e.getValue(), n == null ? 0 : n).entrySet()) tot.merge(t.getKey(), t.getValue(), Double::sum);
        }
        for (Map.Entry<String, Double> t : tot.entrySet()) if (!unkTypes.contains(t.getKey())) s.calc.put(typeName.get(t.getKey()), show(t.getKey(), t.getValue()));
        boolean all = overview != null && !overview.isEmpty() && unk.isEmpty();
        if (overview != null) for (Map.Entry<String, String> e : overview.entrySet()) {
            String c = s.calc.get(e.getKey());
            if (c == null) { all = false; continue; }
            if (!same(c, e.getValue())) { all = false; s.mismatch.add(e.getKey()); }
        }
        s.match = all;
        return s;
    }

    /**
     * Нужно ли открыть окно реликвии name на уровне level: уровень с частями и её типы в «Обзоре» не объясняются
     * известным (у реликвии нет фрагментов этого уровня — ни из этого захода, ни из прошлого чтения, — или с ними
     * сумма не сходится и её не вывести однозначно).
     */
    boolean wantWindow(String name, int level, Map<String, Integer> levels, Map<String, int[]> frags, Map<String, String> overview) {
        Relic r = byName.get(name);
        if (r == null || r.parts(level) == 0) return false;
        Sum s = sum(levels, frags, overview);
        if (s.inferred.containsKey(name)) return false;
        if (s.unknown.contains(name)) return true;
        for (String ty : r.types(level)) if (s.mismatch.contains(typeName.get(ty))) return true;
        return false;
    }
}
