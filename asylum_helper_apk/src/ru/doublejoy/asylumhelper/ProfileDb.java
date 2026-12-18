package ru.doublejoy.asylumhelper;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Существующая локальная база профиля. Старые отпечатки вещей и имён —
 * эвристические признаки, а не доказательство личности или полноты данных.
 * Новые наблюдения о снаряжении хранятся отдельно в EquipmentObservationStore;
 * этот отдельный компонент ещё не подключён к маршруту в приложении.
 */
final class ProfileDb {
    static final int NAME_FP_DIFF = 55;     // отпечаток имени: тот же герой ≤38 между сессиями, разные ≥100 (замер 05.12)
    static final int NAME_FP_LOOSE = 40;    // свободный порог: дополнительно требует совпадения ширины имени ±20%
    static final int GEAR_FP_DIFF = 350;    // иконка вещи: та же вещь, если разница меньше (та же ~ ≤160, другая ≥ ~500)
    private static final String FILE = "profile_db.json";
    private static ProfileDb instance;

    private final Context c;
    private JSONObject db;

    private ProfileDb(Context c) { this.c = c.getApplicationContext(); }

    static synchronized ProfileDb get(Context c) {
        if (instance == null) { ProfileDb loaded = new ProfileDb(c); loaded.load(); instance = loaded; }
        return instance;
    }

    private void load() {
        File f = new File(c.getFilesDir(), FILE);
        android.util.AtomicFile atomic = new android.util.AtomicFile(f);
        // Никогда не заменять пустой базой существующий файл, который не удалось прочесть.
        if (f.exists() || new File(f.getPath() + ".bak").exists()) {
            try (FileInputStream in = atomic.openRead(); java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                db = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
                if (healLoadedDb()) {
                    save();
                }
                return;
            } catch (Exception e) { throw new IllegalStateException("Не удалось прочитать профиль; файл сохранён, работа остановлена", e); }
        }
        try {
            // A new installation has no account facts until the game is read.
            // Never import a bundled account snapshot, even if an old asset remains.
            db = new JSONObject().put("v", 1).put("heroes", new JSONArray());
            save();
        } catch (Exception e) { throw new IllegalStateException("Не удалось создать профиль; работа остановлена", e); }
    }

    private synchronized void save() {
        android.util.AtomicFile atomic = new android.util.AtomicFile(new File(c.getFilesDir(), FILE));
        FileOutputStream out = null;
        try {
            out = atomic.startWrite();
            out.write(db.toString().getBytes(StandardCharsets.UTF_8));
            atomic.finishWrite(out);
        } catch (Exception e) {
            if (out != null) atomic.failWrite(out);
            throw new IllegalStateException("Не удалось сохранить профиль; прежний файл сохранён", e);
        }
    }

    private static JSONArray arr(JSONObject o, String key) {
        JSONArray a = o.optJSONArray(key);
        if (a == null) { a = new JSONArray(); try { o.put(key, a); } catch (Exception ignored) {} }
        return a;
    }

    /** Отпечаток (эскиз) в компактный массив чисел для JSON. */
    static String fpToJson(int[] fp) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < fp.length; i++) { if (i > 0) sb.append(','); sb.append(fp[i]); }
        return sb.append(']').toString();
    }

    static int fpL1(JSONArray a, int[] b) {
        if (a == null || a.length() != b.length) return Integer.MAX_VALUE;
        int s = 0;
        for (int i = 0; i < b.length; i++) s += Math.abs(a.optInt(i) - b[i]);
        return s;
    }

    private static String now() { return new java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.ROOT).format(new java.util.Date()); }

    // ---------- журнал ----------
    private void appendChange(String what) {
        JSONArray ch = arr(db, "changes");
        JSONObject o = new JSONObject();
        try { o.put("t", now()); o.put("what", what); } catch (Exception ignored) {}
        ch.put(o);
        while (ch.length() > 200) { JSONArray b = new JSONArray(); for (int i = 1; i < ch.length(); i++) b.put(ch.opt(i)); ch = b; try { db.put("changes", ch); } catch (Exception ignored) {} }
    }

    public synchronized void addChange(String what) {
        appendChange(what);
        save();
    }

    // ---------- герои ----------
    /** Поиск по отпечатку имени — не OCR и не доказательство личности героя.
     * Не выбираем запись при нескольких кандидатах или совпадении с «?». */
    public synchronized JSONObject heroByFp(int[] avFp, int nameCols) {
        JSONArray hs = arr(db, "heroes");
        JSONObject best = null;
        for (int i = 0; i < hs.length(); i++) {
            JSONObject h = hs.optJSONObject(i);
            if (h == null) continue;
            int d = fpL1(h.optJSONArray("avFp"), avFp);
            if (d > NAME_FP_DIFF) continue;
            if (d > NAME_FP_LOOSE && nameCols > 0) {
                int sc = h.optInt("nameCols", 0);
                if (sc <= 0 || Math.abs(sc - nameCols) > 0.20 * Math.max(sc, nameCols)) continue;
            }
            // Даже «?» учитывается как возможный конфликт: нельзя молча выбирать
            // другую запись или связывать неопознанную с именованной.
            String name = h.optString("name", "").trim();
            if (name.isEmpty() || "?".equals(name) || best != null) return null;
            best = h;
        }
        return best;
    }

    /** Миграция со старого отпечатка-портрета (запрос 50): БМ ±5% + атака ±8% + HP ±8% + ширина
     *  имени ±20% — дрейф между обходами много меньше, а разные герои (даже с близким БМ, как
     *  Анни/Клэр) различаются статами. Порядок в карусели НЕ используется: у seed-записей он из
     *  дампа (90/91/…) и не совпадает с позицией карусели. */
    public synchronized JSONObject heroForMigration(String power, String atk, String hp, int nameCols) {
        JSONArray hs = arr(db, "heroes");
        long cur = parseNum(power), ca = parseNum(atk), chp = parseNum(hp);
        if (cur <= 0 || ca <= 0 || chp <= 0) return null;
        for (int i = 0; i < hs.length(); i++) {
            JSONObject h = hs.optJSONObject(i);
            if (h == null) continue;
            long p = parseNum(h.optString("power", "")), a = parseNum(h.optString("atk", "")), b = parseNum(h.optString("hp", ""));
            if (p <= 0 || a <= 0 || b <= 0) continue;
            if (Math.abs(cur - p) > 0.05 * p) continue;
            if (Math.abs(ca - a) > 0.08 * a) continue;
            if (Math.abs(chp - b) > 0.08 * b) continue;
            int sc = h.optInt("nameCols", 0);
            if (sc > 0 && nameCols > 0 && Math.abs(sc - nameCols) > 0.20 * Math.max(sc, nameCols)) continue;
            return h;
        }
        return null;
    }

    /** Loose-миграция (07.12): когда статы не прочитаны (панель прокручена, полоса не нашлась).
     *  БМ ±3% + отряд совпадает + ширина имени ±20% (у seed ширины нет — не требуем).
     *  Только для записей без отпечатка имени (seed или старый портрет); Анни/Клэр (БМ в 1,9%)
     *  различаются отрядом (3 против 1). */
    public synchronized JSONObject heroForMigrationLoose(String power, int nameCols, String squad) {
        JSONArray hs = arr(db, "heroes");
        long cur = parseNum(power);
        if (cur <= 0) return null;
        JSONObject best = null; double bestScore = Double.MAX_VALUE, second = Double.MAX_VALUE;
        for (int i = 0; i < hs.length(); i++) {
            JSONObject h = hs.optJSONObject(i);
            if (h == null) continue;
            JSONArray a = h.optJSONArray("avFp");
            if (a != null && a.length() > 0 && a.length() < 300) continue;   // уже с отпечатком имени — не мигрируем повторно
            long p = parseNum(h.optString("power", ""));
            if (p <= 0 || Math.abs(cur - p) > 0.03 * p) continue;
            int sc = h.optInt("nameCols", 0);
            if (sc > 0 && nameCols > 0 && Math.abs(sc - nameCols) > 0.20 * Math.max(sc, nameCols)) continue;
            double score = Math.abs(cur - p) / (double) p / 0.03;
            String oldSquad = h.optString("squad", "");
            if (!oldSquad.isEmpty() && squad != null && !squad.isEmpty()) {
                if (!oldSquad.equals(squad)) continue;   // отряд другой — не он
            }
            if (score < bestScore) { second = bestScore; bestScore = score; best = h; }
            else if (score < second) { second = score; }
        }
        //adopt только при уверенности: единственный близкий кандидат (Хастар/Селия в 0,8% БМ и одном отряде — двусмысленны)
        if (best == null || bestScore > 1.0 || second - bestScore < 0.3) return null;
        return best;
    }

    // ---------- телеметрия тапов (в памяти; уходит в manifest каждой посылки снимков) ----------
    private final JSONArray taps = new JSONArray();
    private static final int TAPS_CAP = 80;

    /** Запись телеметрии автотапа/свайпа: что и куда. На диск не пишется — кольцевой буфер. */
    public synchronized void addTap(String what) {
        JSONObject o = new JSONObject();
        try { o.put("t", now()); o.put("what", what); } catch (Exception ignored) {}
        taps.put(o);
        while (taps.length() > TAPS_CAP) taps.remove(0);
    }

    /** Последние тапы для manifest (копия). */
    public synchronized JSONArray recentTaps() {
        JSONArray out = new JSONArray();
        for (int i = 0; i < taps.length(); i++) out.put(taps.opt(i));
        return out;
    }

    // ---------- шаг-отчёты протокола решений (в памяти; в manifest посылки) ----------
    private final JSONArray stepsArr = new JSONArray();
    private static final int STEPS_CAP = 400;

    /** Шаг протокола: скрин(файл)+что нашёл+вывод+куда тап. */
    public synchronized void addStep(JSONObject o) {
        stepsArr.put(o);
        while (stepsArr.length() > STEPS_CAP) stepsArr.remove(0);
    }

    /** Update only the step that still awaits this specific mini publication. */
    synchronized void finishMiniStep(JSONObject step, String name, boolean saved) {
        if (step == null || name == null || !name.equals(step.optString("screen_pending"))) return;
        step.remove("screen_pending");
        try {
            if (saved) step.put("screen", name);
            else step.put("screen_save_failed", true);
        } catch (Exception ignored) { }
    }

    synchronized void markCnnScreenPruned(String screen) {
        for (int i = 0; i < stepsArr.length(); i++) {
            JSONObject step = stepsArr.optJSONObject(i);
            if (step != null && "cnn".equals(step.optString("phase")) && screen.equals(step.optString("screen"))) {
                step.remove("screen");
                try { step.put("screen_pruned", true); } catch (Exception ignored) {}
            }
        }
    }

    /** Independent snapshot: a later mini callback/prune must not mutate an in-flight manifest. */
    public synchronized JSONArray recentSteps() {
        try { return new JSONArray(stepsArr.toString()); }
        catch (Exception e) { throw new IllegalStateException("Не удалось скопировать шаги журнала", e); }
    }

    /** Удалить конкретного героя (07.12: «?»-дубли сбоев удаляются по объекту, не по БМ —
     *  БМ дубля отличается от seed на 2–3%, дедап по БМ ±0.5% их не ловит). */
    public synchronized void removeHero(JSONObject h) {
        JSONArray hs = arr(db, "heroes");
        for (int i = 0; i < hs.length(); i++) {
            if (hs.opt(i) == h) { hs.remove(i); save(); return; }
        }
    }

    /** Последние записи журнала — уходят в manifest посылки снимков (07.12: дежурство-отчёты
     *  до ассистента не доходят, журнал видим только через веб-панель на телефоне). */
    public synchronized JSONArray recentChanges(int max) {
        JSONArray ch = arr(db, "changes");
        JSONArray out = new JSONArray();
        for (int i = Math.max(0, ch.length() - max); i < ch.length(); i++) out.put(ch.opt(i));
        return out;
    }

    /** Сводка героев для manifest: имя, БМ, отряд, число вещей — состояние базы в посылке. */
    public synchronized JSONArray heroSummary() {
        JSONArray hs = arr(db, "heroes");
        JSONArray out = new JSONArray();
        for (int i = 0; i < hs.length(); i++) {
            JSONObject h = hs.optJSONObject(i);
            if (h == null) continue;
            try {
                JSONObject o = new JSONObject();
                o.put("name", h.optString("name", "?"));
                o.put("power", h.optString("power", ""));
                o.put("squad", h.optString("squad", ""));
                if(h.has("squad_source"))o.put("squad_source",h.optString("squad_source"));
                if(h.has("squad_updated"))o.put("squad_updated",h.optString("squad_updated"));
                if(h.has("squad_observation"))o.put("squad_observation",h.optJSONObject("squad_observation"));
                o.put("slots", h.optJSONObject("slots") == null ? 0 : h.optJSONObject("slots").length());
                o.put("fp", h.optJSONArray("avFp") == null ? 0 : h.optJSONArray("avFp").length());
                out.put(o);
            } catch (Exception ignored) {}
        }
        return out;
    }

    /** Зафиксировать отпечаток имени у героя после миграции; заодно убрать «?»-дубли
     *  с тем же БМ (07.12: сбой 04.12 наделал дубль-«?» со слотами Марлены). */
    public synchronized void adoptNameFp(JSONObject h, int[] fp, int nameCols) {
        try {
            h.put("avFp", new JSONArray(fpToJson(fp)));
            if (nameCols > 0) h.put("nameCols", nameCols);
            h.put("seed", false);
            h.put("updated", now());
            long p = parseNum(h.optString("power", ""));
            JSONArray hs = arr(db, "heroes");
            for (int i = hs.length() - 1; i >= 0; i--) {
                JSONObject o = hs.optJSONObject(i);
                if (o == null || o == h) continue;
                if (!"?".equals(o.optString("name", ""))) continue;
                long op = parseNum(o.optString("power", ""));
                if (p > 0 && op > 0 && Math.abs(op - p) <= 0.005 * p) {
                    hs.remove(i);
                    addChange("Убрал пустого героя-дубль: БМ " + o.optString("power", "?"));
                }
            }
        } catch (Exception ignored) {}
        save();
    }

    private static long parseNum(String s) {
        try { return Long.parseLong(s.replaceAll("[^0-9]", "")); } catch (Exception e) { return -1; }
    }

    public synchronized int heroCount() { return arr(db, "heroes").length(); }

    public synchronized JSONObject heroAt(int i) { return arr(db, "heroes").optJSONObject(i); }

    /** Новый герой без идентификации по исторической БМ стартовой базы. */
    public synchronized JSONObject newHero(int[] avFp, int nameCols, String power, String atk, String hp, String def, String lead) {
        int order = 0;
        for (int i = 0; i < heroCount(); i++) order = Math.max(order, heroAt(i).optInt("order", 0) + 1);
        JSONObject h = new JSONObject();
        try {
            h.put("name", "?");
            h.put("order", order);
            h.put("avFp", new JSONArray(fpToJson(avFp)));
            if (nameCols > 0) h.put("nameCols", nameCols);
            h.put("slots", new JSONObject());
            h.put("power", power == null ? "" : power);
            h.put("atk", atk == null ? "" : atk);
            h.put("hp", hp == null ? "" : hp);
            h.put("def", def == null ? "" : def);
            h.put("lead", lead == null ? "" : lead);
            h.put("added", now());
            arr(db, "heroes").put(h);
        } catch (Exception ignored) {}
        save();
        return h;
    }

    /** Обновить статы героя (после распознавания карточки). */
    public synchronized void updateStats(JSONObject hero, String power, String atk, String hp, String def, String lead) {
        try {
            if (power != null && !power.isEmpty()) hero.put("power", power);
            if (atk != null && !atk.isEmpty()) hero.put("atk", atk);
            if (hp != null && !hp.isEmpty()) hero.put("hp", hp);
            if (def != null && !def.isEmpty()) hero.put("def", def);
            if (lead != null && !lead.isEmpty()) hero.put("lead", lead);
            hero.put("updated", now());
            save();
        } catch (Exception ignored) {}
    }

    /** Переименовать героя (имя разбирается ассистентом по снимкам). */
    public synchronized void rename(JSONObject hero, String name) {
        try { if (name != null && !name.isEmpty()) { hero.put("name", name); save(); } } catch (Exception ignored) {}
    }

    /** Обновить слот героя (отпечаток вещи в слоте). lvl — уровень вещи с бейджа, −1 = не распознан. */
    public synchronized void setHeroSlot(JSONObject hero, String slot, String gearFp, String rarity, int stars, int lvl) {
        try {
            JSONObject slots = hero.optJSONObject("slots");
            if (slots == null) { slots = new JSONObject(); hero.put("slots", slots); }
            JSONObject s = new JSONObject();
            s.put("gear", gearFp == null ? "" : gearFp);
            s.put("rarity", rarity == null ? "" : rarity);
            s.put("stars", stars);
            if (lvl >= 0) s.put("lvl", lvl);
            slots.put(slot, s);
            hero.put("updated", now());
            save();
        } catch (Exception ignored) {}
    }

    // ---------- снаряжение ----------
    /** Только кандидат по отпечатку, НЕ доказательство личности вещи, состояния или переноса.
     * При нескольких похожих записях ничего не выбираем; поиск не меняет журнал. */
    public synchronized JSONObject gearByFp(int[] fp, String owner) {
        if (fp == null || fp.length == 0) return null;
        JSONArray gs = arr(db, "gear");
        JSONObject candidate = null;
        for (int i = 0; i < gs.length(); i++) {
            JSONObject g = gs.optJSONObject(i);
            if (g == null || fpL1(g.optJSONArray("fp"), fp) > GEAR_FP_DIFF) continue;
            if (candidate != null) return null;
            candidate = g;
        }
        return candidate;
    }

    /** Внести вещь. owner может быть "" — вещь без известного владельца; lvl — уровень с бейджа, −1 = неизвестен. */
    public synchronized JSONObject addGear(int[] fp, String rarity, int stars, int lvl, String owner, String slot) {
        JSONObject g = new JSONObject();
        try {
            g.put("fp", new JSONArray(fpToJson(fp)));
            g.put("rarity", rarity == null ? "" : rarity);
            g.put("stars", stars);
            if (lvl >= 0) g.put("lvl", lvl);
            if (owner != null) g.put("owner", owner);
            if (slot != null && !slot.isEmpty()) g.put("slot", slot);
            g.put("added", now());
            arr(db, "gear").put(g);
            addChange("Новая вещь: " + (rarity == null ? "" : rarity) + " " + stars + "★"
                    + (lvl >= 0 ? " ур." + lvl : "") + " у " + (owner == null ? "?" : owner) + ", слот " + slot);
        } catch (Exception ignored) {}
        save();
        return g;
    }

    /** Записать уровень вещи (с бейджа слота или со снимка всплывашки). */
    public synchronized void setGearLvl(JSONObject g, int lvl) {
        if (g == null || lvl < 0) return;
        try { g.put("lvl", lvl); save(); } catch (Exception ignored) {}
    }

    /** Записать фактическую звёздность вещи (заполненные клетки полосы слота). */
    public synchronized void setGearStars(JSONObject g, int stars) {
        if (g == null || stars < 0) return;
        try { g.put("stars", stars); save(); } catch (Exception ignored) {}
    }

    /** Записать уровень пробуждения героя (с панели «Пробуждение»; изменение — в журнал). */
    public synchronized void setAwaken(JSONObject hero, String lvl) {
        if (hero == null || lvl == null || lvl.isEmpty()) return;
        try {
            String old = hero.optString("awaken", "");
            if (!old.equals(lvl)) addChange("Пробуждение «" + hero.optString("name", "?") + "»: "
                    + (old.isEmpty() ? "?" : old) + " → " + lvl);
            hero.put("awaken", lvl);
            hero.put("updated", now());
            save();
        } catch (Exception ignored) {}
    }

    /** Sole assignment-writing API. Called ONLY by HeroInspectorRunner after a
     * fresh identified card observation, never by imports, generic upserts or caches.
     * null/unknown preserves the previous assignment; empty is a confirmed absence. */
    synchronized boolean updateSquadFromHeroInspection(String code, String name, String value) {
        return updateSquadFromHeroInspection(code,name,value,null);
    }

    synchronized boolean updateSquadFromHeroInspection(String code, String name, String value, JSONObject observation) {
        if (code == null || code.isEmpty() || name == null || name.isEmpty()
                || (value != null && !(value.isEmpty() || value.matches("[1-4]")))) return false;
        JSONArray hs = arr(db, "heroes");
        JSONObject target = null;
        for (int i=0; i<hs.length(); i++) {
            JSONObject h = hs.optJSONObject(i);
            if (h != null && code.equals(h.optString("hero_code")) && name.equals(h.optString("name"))) {
                if (target != null) return false;
                target = h;
            }
        }
        if (target == null) return false;
        final JSONObject previousDb;
        try { previousDb = new JSONObject(db.toString()); }
        catch (org.json.JSONException e) { throw new IllegalStateException("Не удалось подготовить сохранение отряда", e); }
        try {
            JSONObject cv = target.optJSONObject("cnn_verified");
            if(observation!=null) {
                JSONObject evidence=new JSONObject(observation.toString());
                evidence.put("write_status",value==null?"kept_unknown":"applied");
                evidence.put("status",value==null?"unknown":value.isEmpty()?"absent":"assigned");
                if(value==null)evidence.remove("value");else evidence.put("value",value);
                target.put("squad_observation",evidence);
                if(cv!=null)cv.put("squad_observation",new JSONObject(evidence.toString()));
            }
            if(value==null){save();return false;}
            target.put("squad", value);
            target.put("squad_source", "hero_inspector");
            target.put("squad_updated", now());
            if (cv != null) {
                cv.put("squad", value);
                cv.put("squad_source", "hero_inspector");
            }
            save();
            return true;
        } catch (org.json.JSONException e) {
            db = previousDb;
            return false;
        } catch (RuntimeException e) {
            db = previousDb;
            throw e;
        }
    }

    public synchronized int gearCount() { return arr(db, "gear").length(); }

    /** Краткая сводка для плашки и отчётов. */
    public synchronized String summary() {
        return "героев " + arr(db, "heroes").length() + ", вещей " + arr(db, "gear").length() + ", правок " + arr(db, "changes").length();
    }

    /**
     * Обновить или создать запись героя ТОЛЬКО при верифицированном имени и коде (HeroIdCnn + RuTextOcrCnn).
     * Никогда не создаёт безымянные «?»-записи и не перезаписывает другого героя.
     */
    static final long ABS_STAT_TOLERANCE = 4L;

    static boolean hasCompleteSkills(JSONObject hero) {
        JSONObject sk = hero != null ? hero.optJSONObject("skills") : null;
        if (sk == null) return false;
        JSONArray levels = sk.optJSONArray("levels"), stars = sk.optJSONArray("stars");
        if (levels == null || stars == null || levels.length() != 5 || stars.length() != 5
                || sk.optInt("max_level", -1) < 1 || sk.optInt("max_level", 100) > 40
                || !sk.has("slot5_unlocked")) return false;
        boolean sr = "SR".equals(hero.optString("rarity"));
        int maxLevel=sk.optInt("max_level",-1);
        if(sr && maxLevel>30)return false;
        for (int i = 0; i < 5; i++) {
            int lv = levels.optInt(i, -1), st = stars.optInt(i, -1);
            int min = i < 3 || (i == 3 && !sr) ? 1 : 0;
            if (lv < min || lv > 40 || st < 0 || st > 5) return false;
            if (i < (sr ? 3 : 4) && lv > maxLevel) return false;
            // Physical SR support is logical slot 5, never combat slot 4.
            if (sr && i == 3 && (lv != 0 || st != 0)) return false;
        }
        return sk.optBoolean("slot5_unlocked") ? levels.optInt(4, -1) == 1 : levels.optInt(4, -1) == 0;
    }

    static boolean hasVerifiedStatSums(JSONObject hero) {
        JSONObject stats = hero != null ? hero.optJSONObject("stat_popups") : null;
        if (stats == null) return false;
        for (String key : new String[]{"attack", "health", "defense", "leadership"}) {
            JSONObject stat = stats.optJSONObject(key);
            if (stat == null) return false;
            long total = stat.optLong("total", -1), sum = stat.optLong("bonus_sum", -1);
            if (total <= 0 || sum < 0 || Math.abs(total - sum) > ABS_STAT_TOLERANCE) return false;
        }
        return true;
    }

    public synchronized JSONObject upsertVerifiedHeroByName(
            String heroCode, int heroId, String nameRu, String rarity,
            String level, String power, String atk, String hp, String def, String lead,
            JSONObject verifiedExtra) {
        if (nameRu == null || nameRu.trim().isEmpty() || "?".equals(nameRu.trim()) || "UNKNOWN".equals(nameRu.trim())) {
            return null;
        }
        // A caller's completion flag is not proof. Reject the entire write
        // before touching memory or disk if required evidence is incomplete or
        // the layout's rarity disagrees with the named record. Partial updates
        // retain their existing, separate behavior.
        if (verifiedExtra != null && verifiedExtra.optBoolean("inspection_complete", false)) {
            String recordRarity = verifiedExtra.optString("rarity", "");
            if (!("UR".equals(recordRarity) || "SSR".equals(recordRarity) || "SR".equals(recordRarity))
                    || !recordRarity.equals(rarity)
                    || verifiedExtra.optBoolean("skill_revalidation_required", false)
                    || !hasCompleteSkills(verifiedExtra) || !hasVerifiedStatSums(verifiedExtra)) return null;
        }
        String cleanName = nameRu.trim();
        // Mutations below must not leak into later journal writes when the
        // atomic file write fails. Take the snapshot before even arr() can add
        // a missing array. The lock is held until commit or rollback.
        final JSONObject previousDb;
        try { previousDb = new JSONObject(db.toString()); }
        catch (org.json.JSONException e) { throw new IllegalStateException("Не удалось подготовить сохранение героя", e); }
        try {
            JSONArray hs = arr(db, "heroes");
            JSONObject target = null;
            for (int i = 0; i < hs.length(); i++) {
                JSONObject h = hs.optJSONObject(i);
                if (h != null && cleanName.equalsIgnoreCase(h.optString("name", "").trim())) {
                    target = h;
                    break;
                }
            }
            if (target == null) {
                int order = 0;
                for (int i = 0; i < hs.length(); i++) {
                    JSONObject h = hs.optJSONObject(i);
                    if (h != null) order = Math.max(order, h.optInt("order", 0) + 1);
                }
                target = new JSONObject();
                target.put("name", cleanName);
                target.put("order", order);
                target.put("slots", new JSONObject());
                target.put("added", now());
                hs.put(target);
                // Part of this same save; addChange() would commit an empty
                // hero before all verified fields have been prepared.
                appendChange("Добавлен герой (CNN): «" + cleanName + "»");
            }
            if (heroCode != null && !heroCode.isEmpty()) target.put("hero_code", heroCode);
            if (heroId > 0) target.put("hero_id", heroId);
            if (rarity != null && !rarity.isEmpty()) target.put("rarity", rarity);
            if (level != null && !level.isEmpty()) target.put("level", level);
            if (power != null && !power.isEmpty()) target.put("power", power);
            if (atk != null && !atk.isEmpty()) target.put("atk", atk);
            if (hp != null && !hp.isEmpty()) target.put("hp", hp);
            if (def != null && !def.isEmpty()) target.put("def", def);
            if (lead != null && !lead.isEmpty()) target.put("lead", lead);
            if (verifiedExtra != null) {
                // Generic data updates cannot carry assignments, even when marked complete.
                // Keep the current DB assignment; only the dedicated runner path may change it.
                verifiedExtra = new JSONObject(verifiedExtra.toString());
                verifiedExtra.remove("squad");
                verifiedExtra.remove("squad_observed");
                verifiedExtra.remove("squad_source");
                if (target.has("squad")) {
                    verifiedExtra.put("squad", target.optString("squad"));
                    if (target.has("squad_source")) verifiedExtra.put("squad_source", target.optString("squad_source"));
                }
                JSONObject prevCnn = target.optJSONObject("cnn_verified");
                boolean prevMarkedComplete = prevCnn != null && prevCnn.optBoolean("inspection_complete", false);
                boolean prevComplete = prevMarkedComplete && hasCompleteSkills(prevCnn) && hasVerifiedStatSums(prevCnn);
                boolean nextComplete = verifiedExtra.optBoolean("inspection_complete", false);
                String prevBm = prevCnn != null ? prevCnn.optString("bm", "").trim() : "";
                String nextBm = verifiedExtra.optString("bm", "").trim();
                boolean bmChanged = !nextBm.isEmpty() && !nextBm.equals(prevBm);
                if (prevCnn == null || (!prevMarkedComplete && !verifiedExtra.optBoolean("skill_revalidation_required",false)) || nextComplete) {
                    target.put("cnn_verified", new JSONObject(verifiedExtra.toString()));
                } else if ((bmChanged || !prevComplete || verifiedExtra.optBoolean("skill_revalidation_required",false)) && prevCnn != null) {
                    // БМ героя изменилась, но новый обход ещё на промежуточном шаге: обновляем БМ и уже сверенные
                    // поля, не стирая прежние stat_popups / equipment_slots до завершения полного осмотра.
                    prevCnn.put("bm", nextBm);
                    prevCnn.put("inspection_complete", false);
                    if(verifiedExtra.optBoolean("skill_revalidation_required",false)) {
                        prevCnn.put("skill_revalidation_required",true);
                        prevCnn.remove("skills");prevCnn.remove("skill_tab_confirmation");
                        prevCnn.remove("skill_reader_revision");prevCnn.remove("skill_read_audit");
                    }
                    if(verifiedExtra.has("skill_read_audit"))prevCnn.put("skill_read_audit",verifiedExtra.optJSONObject("skill_read_audit"));
                    JSONObject nextPop = verifiedExtra.optJSONObject("stat_popups");
                    if (nextPop != null && nextPop.length() > 0) {
                        JSONObject prevPop = prevCnn.optJSONObject("stat_popups");
                        if (prevPop == null) {
                            prevPop = new JSONObject();
                            prevCnn.put("stat_popups", prevPop);
                        }
                        java.util.Iterator<String> keys = nextPop.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            prevPop.put(k, nextPop.opt(k));
                        }
                    }
                    JSONObject nextEq = verifiedExtra.optJSONObject("equipment_slots");
                    if (nextEq != null && nextEq.length() > 0) {
                        prevCnn.put("equipment_slots", new JSONObject(nextEq.toString()));
                    }
                    JSONObject checks = verifiedExtra.optJSONObject("stat_sum_checks");
                    if (checks != null) prevCnn.put("stat_sum_checks", new JSONObject(checks.toString()));
                    JSONObject nextSk = verifiedExtra.optJSONObject("skills");
                    if (nextSk != null) {
                        prevCnn.put("skills", new JSONObject(nextSk.toString()));
                    }
                    if (verifiedExtra.has("awaken_level")) {
                        prevCnn.put("awaken_level", verifiedExtra.optInt("awaken_level", 0));
                    }
                    if (verifiedExtra.has("card_rarity")) {
                        prevCnn.put("card_rarity", verifiedExtra.optString("card_rarity", ""));
                    }
                }
            }
            reconcileHeroFromCnn(target);
            target.put("seed", false);
            target.put("updated", now());
            save();
            return target;
        } catch (Exception e) {
            // Existing external JSONObject references become stale after a failed
            // write; never return them as a saved record. Future DB operations
            // see the pre-write snapshot, not unsaved hero data.
            db = previousDb;
            throw new IllegalStateException("Не удалось сохранить подтверждённого героя", e);
        }
    }

    /**
     * Самолечение локальной базы при старте и обновлении:
     *   1) удаляет старые сбойные «?»-записи с фантомным БМ из восьмёрок (88888 / 888888 / 8888888);
     *   2) синхронизирует статы карточки (attack/health/defense/leadership) с математически сверенным
     *      итогом окон STAT_POPUP (исправляет обрезку вроде «1633» -> «71633» у Артура);
     *   3) синхронизирует счётчик надетых доспехов target.slots из cnn_verified.equipment_slots.
     */
    private boolean healLoadedDb() {
        if (db == null) return false;
        boolean dirty = false;
        JSONArray chs = db.optJSONArray("cnn_heroes");
        if (chs != null) {
            for (int i = 0; i < chs.length(); i++) {
                if (healCnnHeroRecord(chs.optJSONObject(i))) dirty = true;
            }
        }
        JSONArray hs = arr(db, "heroes");
        for (int i = hs.length() - 1; i >= 0; i--) {
            JSONObject h = hs.optJSONObject(i);
            if (h == null) continue;
            String nm = h.optString("name", "").trim();
            String pw = h.optString("power", "").trim();
            if ("?".equals(nm) && pw.length() >= 4 && pw.matches("8+")) {
                hs.remove(i);
                dirty = true;
                continue;
            }
            if (reconcileHeroFromCnn(h)) {
                dirty = true;
            }
        }
        return dirty;
    }

    /** Исправляет исторические подписи 10-строчного окна Здоровья («Бонус Зала чести») и мусорные секции скролла. */
    private static boolean healCnnHeroRecord(JSONObject cv) {
        if (cv == null) return false;
        boolean changed = false;
        try {
            JSONObject popups = cv.optJSONObject("stat_popups");
            if (popups != null) {
                JSONObject hpPop = popups.optJSONObject("health");
                if (hpPop != null) {
                    JSONArray rows = hpPop.optJSONArray("rows");
                    if (rows != null && rows.length() == 10) {
                        JSONObject r7 = rows.optJSONObject(7);
                        if (r7 != null && !"Бонус Зала чести".equals(r7.optString("label", ""))) {
                            String[] hpLabels = {
                                "Общее Здоровье героя", "Бонус уровня", "Бонус звездного уровня",
                                "Бонус снаряжения", "Бонус зданий", "Бонус Ворона",
                                "Звездная система", "Бонус Зала чести", "Пробуждение героя", "Эксклюзивное оружие"
                            };
                            JSONArray newLines = new JSONArray();
                            for (int k = 0; k < 10; k++) {
                                JSONObject rk = rows.optJSONObject(k);
                                if (rk != null) {
                                    rk.put("label", hpLabels[k]);
                                    newLines.put(hpLabels[k] + ": " + rk.optLong("value", 0L));
                                }
                            }
                            hpPop.put("lines", newLines);
                            changed = true;
                        }
                    }
                }
            }
            JSONArray cs = cv.optJSONArray("chart_sections");
            if (cs != null && cs.length() > 0) {
                String heroName = cv.optString("name", "").trim();
                String expGen = expectedHeroClassGenitive(heroName);
                JSONArray cleaned = new JSONArray();
                java.util.HashSet<String> seenTitles = new java.util.HashSet<String>();
                boolean csDirty = false;
                for (int i = 0; i < cs.length(); i++) {
                    JSONObject sec = cs.optJSONObject(i);
                    if (sec == null) continue;
                    String title = sec.optString("title", "").trim();
                    if (title.isEmpty()) { csDirty = true; continue; }
                    char c0 = title.charAt(0);
                    boolean startsUpperRu = (c0 >= 'А' && c0 <= 'Я') || c0 == 'Ё';
                    boolean isFlatTitle = "Общая Атака героя".equals(title)
                        || "Общее Здоровье героя".equals(title)
                        || "Общая Защита героя".equals(title)
                        || "Лидерство".equals(title);
                    if (!startsUpperRu || (i >= 4 && isFlatTitle)) {
                        csDirty = true;
                        continue;
                    }
                    if (!expGen.isEmpty()) {
                        String targetSub = "героя-" + expGen;
                        String rewritten = title
                            .replace("героя-воина", targetSub)
                            .replace("героя-рейнджера", targetSub)
                            .replace("героя-колдуна", targetSub);
                        if (!rewritten.equals(title)) {
                            title = rewritten;
                            sec.put("title", title);
                            csDirty = true;
                        }
                    }
                    if (!seenTitles.add(title)) {
                        csDirty = true;
                        continue;
                    }
                    if (("Общая Защита героя ↑".equals(title) || "Общее Здоровье героя ↑".equals(title)
                            || "Общая Атака героя ↑".equals(title)) && "50.6%".equals(sec.optString("total", ""))) {
                        sec.put("total", "5.0%");
                        csDirty = true;
                    }
                    JSONArray srows = sec.optJSONArray("rows");
                    if (srows != null) {
                        for (int k = 0; k < srows.length(); k++) {
                            JSONObject rk = srows.optJSONObject(k);
                            if (rk == null) continue;
                            if ("Эпоха".equals(rk.optString("label", ""))) {
                                rk.put("label", "Бонус эры");
                                csDirty = true;
                            }
                            if ("Звездная система".equals(rk.optString("label", ""))
                                    && "50.6%".equals(rk.optString("value", ""))) {
                                rk.put("value", "5.0%");
                                csDirty = true;
                            }
                        }
                    }
                    cleaned.put(sec);
                }
                if (csDirty) {
                    cv.put("chart_sections", cleaned);
                    changed = true;
                }
            }
        } catch (Exception ignored) {
        }
        return changed;
    }

    private static String expectedHeroClassGenitive(String nameRu) {
        if (nameRu == null || nameRu.trim().isEmpty()) return "";
        String n = nameRu.trim();
        if ("Синтия".equals(n) || "Красная Леди".equals(n) || "Шэдоу".equals(n)
                || "Гриффит".equals(n) || "Эш".equals(n) || "Бестар".equals(n)
                || "Робин".equals(n) || "Луи".equals(n) || "Белл".equals(n)) {
            return "рейнджера";
        }
        if ("Анни".equals(n) || "Джокер".equals(n) || "Ульфрид".equals(n)
                || "Хастар".equals(n) || "Стеллар".equals(n) || "Гренвальд".equals(n)
                || "Кафа".equals(n) || "Билли".equals(n) || "Николь".equals(n)) {
            return "колдуна";
        }
        if ("Марлена".equals(n) || "Даскал".equals(n) || "Артур".equals(n)
                || "Клэр".equals(n) || "Харпер".equals(n) || "Зоя".equals(n)
                || "Белла".equals(n) || "Люциус".equals(n) || "Селия".equals(n)
                || "Кессо".equals(n) || "Сивир".equals(n) || "Дюран".equals(n)
                || "Уильям".equals(n)) {
            return "воина";
        }
        return "";
    }

    private static boolean reconcileHeroFromCnn(JSONObject h) {
        if (h == null) return false;
        JSONObject cv = h.optJSONObject("cnn_verified");
        if (cv == null) return false;
        boolean changed = healCnnHeroRecord(cv);
        try {
            String cvBm = cv.optString("bm", "").trim();
            if (!cvBm.isEmpty() && !cvBm.equals(h.optString("power", "").trim())) {
                h.put("power", cvBm);
                changed = true;
            }
            String cvLv = cv.optString("level", "").trim();
            if (!cvLv.isEmpty() && !cvLv.equals(h.optString("level", "").trim())) {
                h.put("level", cvLv);
                changed = true;
            }
            if (cv.has("awaken_level")) {
                int awkLv = cv.optInt("awaken_level", -1);
                if (awkLv >= 0) {
                    String awkStr = "Lv." + awkLv;
                    if (!awkStr.equals(h.optString("awaken", "").trim())) {
                        h.put("awaken", awkStr);
                        changed = true;
                    }
                }
            }
            JSONObject popups = cv.optJSONObject("stat_popups");
            String[][] map = {
                {"attack", "atk"},
                {"health", "hp"},
                {"defense", "def"},
                {"leadership", "lead"}
            };
            for (int i = 0; i < map.length; i++) {
                String cKey = map[i][0];
                String hKey = map[i][1];
                String bestVal = cv.optString(cKey, "").trim();
                if (popups != null) {
                    JSONObject p = popups.optJSONObject(cKey);
                    if (p != null) {
                        long t = p.optLong("total", -1L);
                        if (t > 0L) bestVal = Long.toString(t);
                    }
                }
                if (!bestVal.isEmpty()) {
                    if (!bestVal.equals(cv.optString(cKey, "").trim())) {
                        cv.put(cKey, bestVal);
                        changed = true;
                    }
                    if (!bestVal.equals(h.optString(hKey, "").trim())) {
                        h.put(hKey, bestVal);
                        changed = true;
                    }
                }
            }
            JSONObject eqSlots = cv.optJSONObject("equipment_slots");
            if (eqSlots != null && eqSlots.length() > 0) {
                JSONObject hSlots = h.optJSONObject("slots");
                if (hSlots == null) {
                    hSlots = new JSONObject();
                    h.put("slots", hSlots);
                }
                String[] sks = {"tl", "bl", "tr", "br"};
                for (int i = 0; i < sks.length; i++) {
                    String sk = sks[i];
                    JSONObject es = eqSlots.optJSONObject(sk);
                    if (es == null) continue;
                    boolean equipped = es.optBoolean("equipped", !"EMPTY".equals(es.optString("rarity", "")));
                    if (!equipped) {
                        if (hSlots.has(sk)) {
                            hSlots.remove(sk);
                            changed = true;
                        }
                        continue;
                    }
                    String rar = es.optString("rarity", "");
                    int lv = es.has("level") ? es.optInt("level", -1)
                        : parseBadgeInt(es.optString("badge_level", es.optString("card_badge_level", "")));
                    int stars = es.optInt("stars", 0);
                    JSONObject prevS = hSlots.optJSONObject(sk);
                    if (prevS == null
                            || !rar.equals(prevS.optString("rarity", ""))
                            || lv != prevS.optInt("lvl", -1)) {
                        JSONObject ns = new JSONObject();
                        ns.put("gear", "cnn:" + sk);
                        ns.put("rarity", rar);
                        ns.put("stars", stars);
                        if (lv >= 0) ns.put("lvl", lv);
                        hSlots.put(sk, ns);
                        changed = true;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return changed;
    }

    private static int parseBadgeInt(String s) {
        if (s == null || s.isEmpty()) return -1;
        String tail = s;
        int sep = -1;
        for (int i = 0; i < tail.length(); i++) {
            char ch = tail.charAt(i);
            if (ch == '.' || ch == ',' || ch == 'v' || ch == 'V' || ch == 'у' || ch == 'У') sep = i;
        }
        if (sep >= 0 && sep + 1 < tail.length()) tail = tail.substring(sep + 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tail.length(); i++) {
            char ch = tail.charAt(i);
            if (ch >= '0' && ch <= '9') sb.append(ch);
        }
        String digits = sb.toString();
        if (digits.isEmpty() || digits.length() > 3) return -1;
        try {
            int val = Integer.parseInt(digits);
            if (digits.length() == 3 && val > 100 && (digits.charAt(0) == '2' || digits.charAt(0) == '1')) {
                val = Integer.parseInt(digits.substring(1));
            }
            return (val >= 0 && val <= 100) ? val : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static long[] extractPopupEquipBonusLocal(JSONObject heroObs) {
        if (heroObs == null) return null;
        JSONObject popups = heroObs.optJSONObject("stat_popups");
        if (popups == null) return null;
        Long atk = findEquipRowLocal(popups.optJSONObject("attack"));
        Long hp = findEquipRowLocal(popups.optJSONObject("health"));
        Long def = findEquipRowLocal(popups.optJSONObject("defense"));
        if (atk == null || hp == null || def == null) return null;
        return new long[]{atk.longValue(), hp.longValue(), def.longValue()};
    }

    private static Long findEquipRowLocal(JSONObject popupObj) {
        if (popupObj == null) return null;
        JSONArray rows = popupObj.optJSONArray("rows");
        if (rows == null) return null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject r = rows.optJSONObject(i);
            if (r != null && "Бонус снаряжения".equals(r.optString("label", "")) && r.has("value")) {
                return Long.valueOf(r.optLong("value", -1L));
            }
        }
        return null;
    }

    /** Возвращает все локально накопленные верифицированные CNN-карточки героев для журнала выгрузки. */
    public synchronized JSONArray cnnVerifiedSummary() {
        JSONArray out = new JSONArray();
        JSONArray hs = arr(db, "heroes");
        for (int i = 0; i < hs.length(); i++) {
            JSONObject h = hs.optJSONObject(i);
            if (h == null) continue;
            JSONObject cv = h.optJSONObject("cnn_verified");
            if (cv != null) out.put(cv);
        }
        return out;
    }

    /**
     * Полная сводка героев из ProfileDb для отображения в главном окне Помощника (вкладка «Профиль» и «Босс»):
     * сортирует героев по убыванию БМ и отдаёт как CNN-осмотренных героев (со статами, бонусом снаряжения и 4 слотами),
     * без исторических seed-записей: только наблюдения CNN или подтверждённые назначения.
     * Существующий файл базы и составы при этом не изменяются.
     */
    /** Правка корня базы под её блокировкой (для чтения окон аккаунта, напр. PowerDetailsReader). */
    interface RootEdit {
        /** @return запись в журнал изменений или null; база сохраняется, только если она изменилась. */
        String apply(JSONObject root) throws org.json.JSONException;
    }

    public synchronized String editRoot(RootEdit edit) {
        try {
            String before = db.toString();
            String change = edit.apply(db);
            if (change != null) appendChange(change);
            if (!before.equals(db.toString())) save();
            return change;
        } catch (org.json.JSONException e) { return null; }
    }

    /** 16.12: числа окон маршрута «Обхода города» (RouteReader) — в отчёт; null, пока ничего не прочитано. */
    public synchronized JSONObject routeSummary() {
        JSONObject r = db.optJSONObject("account_route");
        try { return r == null ? null : new JSONObject(r.toString()); } catch (org.json.JSONException e) { return null; }
    }

    /** Раздел account для моста getAccountObservations() или "null", пока Помощник ничего не прочитал. */
    public synchronized String accountObservationsJson() {
        JSONObject account = db.optJSONObject("account");
        if (account == null || account.optInt("schema", 0) != 1) return "null";
        JSONObject header = account.optJSONObject("header");
        JSONArray kpis = header == null ? null : header.optJSONArray("kpis");
        if (kpis == null || kpis.length() == 0) return "null";
        return account.toString();
    }

    public synchronized JSONObject verifiedHeroesUiJson() {
        JSONObject res = new JSONObject();
        try {
            JSONArray hs = arr(db, "heroes");
            java.util.List<JSONObject> items = new java.util.ArrayList<JSONObject>();
            int cnnCount = 0;
            String[] slotOrder = {"tl", "bl", "tr", "br"};
            String[] slotNamesRu = {"Меч", "Наручи", "Броня", "Сапоги"};

            for (int i = 0; i < hs.length(); i++) {
                JSONObject h = hs.optJSONObject(i);
                if (h == null) continue;
                String name = h.optString("name", "").trim();
                if (name.isEmpty() || "?".equals(name)) continue;

                JSONObject cv = h.optJSONObject("cnn_verified");
                boolean hasCnn = (cv != null && cv.length() > 0);
                if (!hasCnn && !"hero_inspector".equals(h.optString("squad_source"))) continue;
                if (hasCnn) cnnCount++;

                JSONObject card = new JSONObject();
                card.put("name", name);
                card.put("hero_code", cv != null ? cv.optString("hero_code", h.optString("hero_code", "")) : h.optString("hero_code", ""));
                card.put("rarity", hasCnn ? cv.optString("rarity", "") : "");
                // Надпись редкости с карточки — для иконки после возвышения (Клэр, Эш); правила обхода её не читают.
                String cardRarity = hasCnn ? cv.optString("card_rarity", "") : "";
                if ("UR".equals(cardRarity) || "SSR".equals(cardRarity) || "SR".equals(cardRarity)) card.put("card_rarity", cardRarity);
                int heroIdForIcon = hasCnn ? cv.optInt("hero_id", h.optInt("hero_id", 0)) : h.optInt("hero_id", 0);
                if (heroIdForIcon > 0) card.put("hero_id", heroIdForIcon);
                card.put("squad", h.optString("squad", ""));
                card.put("squad_source", h.optString("squad_source", ""));
                card.put("squad_updated", h.optString("squad_updated", ""));
                if(h.has("squad_observation"))card.put("squad_observation",h.optJSONObject("squad_observation"));
                card.put("level", hasCnn ? cv.optString("level", "") : "");
                String bm = hasCnn ? cv.optString("bm", "") : "";
                card.put("bm", bm);
                card.put("attack", hasCnn ? cv.optString("attack", "") : "");
                card.put("health", hasCnn ? cv.optString("health", "") : "");
                card.put("defense", hasCnn ? cv.optString("defense", "") : "");
                card.put("leadership", hasCnn ? cv.optString("leadership", "") : "");
                // Legacy free-text awaken/seed values have no reliable per-field provenance.
                card.put("updated", hasCnn ? cv.optString("updated", h.optString("updated", "")) : h.optString("squad_updated", ""));
                card.put("cnn_inspected", hasCnn);
                card.put("inspection_complete", hasCnn && cv.optBoolean("inspection_complete", false));

                if (cv != null) {
                    long[] eqBonus = extractPopupEquipBonusLocal(cv);
                    if (eqBonus != null) {
                        JSONArray eb = new JSONArray();
                        eb.put(eqBonus[0]);
                        eb.put(eqBonus[1]);
                        eb.put(eqBonus[2]);
                        card.put("equip_bonus", eb);
                    }
                    card.put("has_exclusive_weapon", cv.has("exclusive_weapon_lines"));
                    if (cv.has("exclusive_weapon_lines")) {
                        JSONArray ewl = cv.optJSONArray("exclusive_weapon_lines");
                        if (ewl != null) card.put("exclusive_weapon_lines", ewl);
                    }
                    JSONObject spObj = cv.optJSONObject("stat_popups");
                    if (spObj != null) {
                        card.put("stat_popups", normalizeStatPopupsForUi(spObj));
                    }
                    JSONArray chartSecs = cv.optJSONArray("chart_sections");
                    if (chartSecs != null) {
                        card.put("chart_sections", chartSecs);
                    }
                    JSONObject skObj = cv.optJSONObject("skills");
                    if (skObj != null) {
                        card.put("skills", skObj);
                    }
                    if (cv.has("awaken_level")) {
                        int awkLv = cv.optInt("awaken_level", -1);
                        if (awkLv >= 0) card.put("awaken_level", awkLv);
                    }
                    // UR-герои: явное «есть / нет» для вкладки «Пробуждение» и эксклюзивного оружия.
                    JSONObject awkTab = cv.optJSONObject("awaken_tab");
                    if (awkTab != null) card.put("awaken_tab", awkTab);
                    JSONObject exWeapon = cv.optJSONObject("exclusive_weapon");
                    if (exWeapon != null) card.put("exclusive_weapon", exWeapon);
                    JSONObject eqObj = cv.optJSONObject("equipment_slots");
                    JSONArray slotsArr = new JSONArray();
                    if (eqObj != null) {
                        for (int s = 0; s < slotOrder.length; s++) {
                            String sk = slotOrder[s];
                            JSONObject rawSlot = eqObj.optJSONObject(sk);
                            if (rawSlot == null) continue;
                            JSONObject sj = new JSONObject();
                            sj.put("slot_key", sk);
                            sj.put("slot_name_ru", rawSlot.optString("slot_name_ru", slotNamesRu[s]));
                            boolean eq = rawSlot.optBoolean("equipped", !"EMPTY".equals(rawSlot.optString("rarity", "")));
                            sj.put("equipped", eq);
                            boolean tv = rawSlot.optBoolean("table_verified",
                                rawSlot.optBoolean("resolved_from_icon_table", false)
                                || rawSlot.optString("resolution_source", "").endsWith("table_verified"));
                            sj.put("table_verified", tv);
                            sj.put("rarity", rawSlot.optString("rarity", ""));
                            int slv = rawSlot.has("level") ? rawSlot.optInt("level", -1)
                                : parseBadgeInt(rawSlot.optString("badge_level", rawSlot.optString("card_badge_level", "")));
                            if (slv >= 0) sj.put("level", slv);
                            sj.put("star_label", rawSlot.optString("star_label", ""));
                            if (rawSlot.has("bm")) sj.put("bm", rawSlot.optLong("bm", 0L));
                            sj.put("item_name_ru", rawSlot.optString("item_name_ru", rawSlot.optString("item_name", "")));
                            if (rawSlot.has("hero_bonus_atk_exact")) sj.put("hero_bonus_atk_exact", rawSlot.optDouble("hero_bonus_atk_exact", 0.0));
                            if (rawSlot.has("hero_bonus_hp_exact")) sj.put("hero_bonus_hp_exact", rawSlot.optDouble("hero_bonus_hp_exact", 0.0));
                            if (rawSlot.has("hero_bonus_def_exact")) sj.put("hero_bonus_def_exact", rawSlot.optDouble("hero_bonus_def_exact", 0.0));
                            if (rawSlot.has("card_base_atk")) sj.put("card_base_atk", rawSlot.optLong("card_base_atk", 0L));
                            if (rawSlot.has("card_base_hp")) sj.put("card_base_hp", rawSlot.optLong("card_base_hp", 0L));
                            if (rawSlot.has("card_base_def")) sj.put("card_base_def", rawSlot.optLong("card_base_def", 0L));
                            if (!rawSlot.optString("base_stats_summary", "").isEmpty()) {
                                sj.put("base_stats_summary", rawSlot.optString("base_stats_summary", ""));
                            }
                            JSONArray ms = rawSlot.optJSONArray("milestone_bonuses");
                            if (ms != null) sj.put("milestone_bonuses", ms);
                            slotsArr.put(sj);
                        }
                    }
                    card.put("slots", slotsArr);
                }
                items.add(card);
            }

            java.util.Collections.sort(items, new java.util.Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    long pa = parseNum(a.optString("bm", ""));
                    long pb = parseNum(b.optString("bm", ""));
                    return Long.compare(pb, pa);
                }
            });

            JSONArray outArr = new JSONArray();
            for (int i = 0; i < items.size(); i++) {
                outArr.put(items.get(i));
            }
            res.put("ok", true);
            res.put("cnn_count", cnnCount);
            res.put("total_count", outArr.length());
            res.put("heroes", outArr);
        } catch (Exception e) {
            try {
                res.put("ok", false);
            } catch (Exception ignored) {
            }
        }
        return res;
    }

    /** Автолечение 10/11-строчной всплывашки «Здоровье» из старых обходов, где строка 7 — «Бонус Зала чести». */
    private static JSONObject normalizeStatPopupsForUi(JSONObject spObj) {
        try {
            JSONObject copy = new JSONObject(spObj.toString());
            JSONObject hp = copy.optJSONObject("health");
            if (hp != null) {
                JSONArray rows = hp.optJSONArray("rows");
                if (rows != null && rows.length() == 10) {
                    JSONObject r7 = rows.optJSONObject(7);
                    if (r7 != null && !"Бонус Зала чести".equals(r7.optString("label", ""))) {
                        String[] tail10 = {"Бонус Зала чести", "Пробуждение героя", "Эксклюзивное оружие"};
                        for (int k = 0; k < tail10.length; k++) {
                            JSONObject rk = rows.optJSONObject(7 + k);
                            if (rk != null) rk.put("label", tail10[k]);
                        }
                    }
                } else if (rows != null && rows.length() >= 11) {
                    JSONObject r10 = rows.optJSONObject(10);
                    if (r10 != null && r10.optString("label", "").startsWith("Строка")) {
                        String[] tail = {"Бонус Зала чести", "Пробуждение героя", "Эксклюзивное оружие", "Выживший"};
                        for (int k = 0; k < tail.length && (7 + k) < rows.length(); k++) {
                            JSONObject rk = rows.optJSONObject(7 + k);
                            if (rk != null) rk.put("label", tail[k]);
                        }
                    }
                }
            }
            return copy;
        } catch (Exception e) {
            return spObj;
        }
    }
}
