package ru.doublejoy.asylumhelper;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Запрос 19.12 — тесты модели переодевания: настройки списков (1 или 5 пар: одиночный перенос
 * либо пять пятёрок; уникальность, порядок пар, отказы на пересечениях/неполноте/разной длине),
 * план переноса (пустой слот-источник — skip, вытесненная вещь сохраняется, порядок пар и
 * Меч/Наручи/Броня/Сапоги), точный возврат по записям базы, блокировки запуска и устаревание
 * снимка — для обоих режимов. Чистый JSON, без устройства.
 */
public class HeroGearRotationPlanTest {

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    /** База прочитанных героев в форме verifiedHeroesUiJson: 10 героев H01…H10, по 4 слота. */
    private static JSONObject heroesUi() {
        try {
            JSONObject root = new JSONObject();
            root.put("ok", true);
            JSONArray heroes = new JSONArray();
            for (int h = 1; h <= 10; h++) {
                JSONObject card = new JSONObject();
                String code = String.format(java.util.Locale.ROOT, "H%02d", h);
                card.put("hero_code", code);
                card.put("name", "Герой " + code);
                card.put("rarity", "UR");
                card.put("level", 40 + h);
                card.put("bm", "BM" + h);
                JSONArray slots = new JSONArray();
                for (int s = 0; s < 4; s++) {
                    JSONObject sl = new JSONObject();
                    sl.put("slot_key", HeroGearRotationPlan.SLOT_KEYS[s]);
                    sl.put("slot_name_ru", HeroGearRotationPlan.SLOT_NAMES_RU[s]);
                    if (h == 1 && s == 0) {           // H01 · Меч — пустой слот-источник
                        sl.put("equipped", false);
                        sl.put("rarity", "EMPTY");
                    } else {
                        sl.put("equipped", true);
                        sl.put("table_verified", true);
                        sl.put("rarity", "UR");
                        sl.put("level", 10 + h * 3 + s);
                        sl.put("bm", 100000L + h * 1000L + s);
                        sl.put("item_name_ru", "Предмет " + code + " слот " + s);
                    }
                    slots.put(sl);
                }
                card.put("slots", slots);
                heroes.put(card);
            }
            root.put("heroes", heroes);
            return root;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static JSONObject cfg(JSONArray src, JSONArray dst) {
        try {
            JSONObject c = new JSONObject();
            c.put("sources", src);
            c.put("recipients", dst);
            return c;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static JSONArray arr(String... keys) {
        JSONArray a = new JSONArray();
        for (String k : keys) a.put(k);
        return a;
    }

    private static JSONObject goodCfg() {
        return cfg(arr("H01", "H02", "H03", "H04", "H05"),
                   arr("H06", "H07", "H08", "H09", "H10"));
    }

    /** Применение плана возврата к состоянию (как это сделал бы исполнитель). */
    private static void applyRestore(JSONObject state, JSONArray plan) throws Exception {
        for (int i = 0; i < plan.length(); i++) {
            JSONObject mv = plan.getJSONObject(i);
            String action = mv.getString("action");
            check(!"blocked".equals(action), "в плане возврата блокировка: " + mv);
            String hero = mv.getString("hero");
            String slot = mv.getString("slot");
            JSONObject h = state.getJSONObject(hero);
            HeroGearRotationPlan.HeroState hs = HeroGearRotationPlan.HeroState.fromJson(hero, h);
            HeroGearRotationPlan.Item[] slots = hs.slots.clone();
            int si = HeroGearRotationPlan.slotIndex(slot);
            if ("unequip".equals(action)) {
                slots[si] = HeroGearRotationPlan.Item.emptySlot(slot);
            } else if ("equip".equals(action) || "replace".equals(action)) {
                slots[si] = HeroGearRotationPlan.Item.fromJson(mv.getJSONObject("target"));
            } else {
                throw new AssertionError("неизвестное действие возврата: " + action);
            }
            state.put(hero, new HeroGearRotationPlan.HeroState(hero, hs.name, slots).toJson());
        }
    }

    private static boolean sameState(JSONObject a, JSONObject b) throws Exception {
        if (a.length() != b.length()) return false;
        java.util.Iterator<String> it = a.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (!b.has(k)) return false;
            HeroGearRotationPlan.HeroState ha = HeroGearRotationPlan.HeroState.fromJson(k, a.getJSONObject(k));
            HeroGearRotationPlan.HeroState hb = HeroGearRotationPlan.HeroState.fromJson(k, b.getJSONObject(k));
            if (!ha.name.equals(hb.name)) return false;
            for (int i = 0; i < 4; i++) {
                if (!ha.slots[i].sameAs(hb.slots[i])) return false;
            }
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        JSONObject ui = heroesUi();
        JSONObject good = goodCfg();

        // ---------------------------------------------------------------- настройки
        check(HeroGearRotationPlan.validateConfig(good, ui) == null, "годный конфиг должен пройти");
        check(HeroGearRotationPlan.validateConfig(null, ui) != null, "нет конфига — отказ");
        JSONObject four = cfg(arr("H01", "H02", "H03", "H04"), arr("H06", "H07", "H08", "H09", "H10"));
        String err = HeroGearRotationPlan.validateConfig(four, ui);
        check(err != null && err.contains("1 или 5"), "4 источника — отказ с «1 или 5», got: " + err);
        JSONObject fourSame = cfg(arr("H01", "H02", "H03", "H04"), arr("H06", "H07", "H08", "H09"));
        err = HeroGearRotationPlan.validateConfig(fourSame, ui);
        check(err != null && err.contains("1 или 5"), "4+4 — допустимы только 1 или 5, got: " + err);
        JSONObject mismatch = cfg(arr("H01"), arr("H06", "H07", "H08", "H09", "H10"));
        err = HeroGearRotationPlan.validateConfig(mismatch, ui);
        check(err != null && err.contains("разной длины"), "1+5 — отказ про разную длину, got: " + err);
        JSONObject zero = cfg(new JSONArray(), new JSONArray());
        err = HeroGearRotationPlan.validateConfig(zero, ui);
        check(err != null && err.contains("1 или 5"), "пустые списки — отказ, got: " + err);
        JSONObject single = cfg(arr("H01"), arr("H06"));
        check(HeroGearRotationPlan.validateConfig(single, ui) == null, "одиночный 1+1 — проходит");
        JSONObject singleCross = cfg(arr("H01"), arr("H01"));
        err = HeroGearRotationPlan.validateConfig(singleCross, ui);
        check(err != null && err.contains("и в источниках, и в получателях"),
              "одиночный герой в обоих списках — отказ, got: " + err);
        JSONObject dup = cfg(arr("H01", "H02", "H02", "H04", "H05"),
                             arr("H06", "H07", "H08", "H09", "H10"));
        err = HeroGearRotationPlan.validateConfig(dup, ui);
        check(err != null && err.contains("повторяется"), "повтор в списке — отказ, got: " + err);
        JSONObject cross = cfg(arr("H01", "H02", "H03", "H04", "H05"),
                               arr("H05", "H07", "H08", "H09", "H10"));
        err = HeroGearRotationPlan.validateConfig(cross, ui);
        check(err != null && err.contains("и в источниках, и в получателях"),
              "пересечение списков — отказ, got: " + err);
        JSONObject unknown = cfg(arr("H01", "H02", "H03", "H04", "H99"),
                                 arr("H06", "H07", "H08", "H09", "H10"));
        err = HeroGearRotationPlan.validateConfig(unknown, ui);
        check(err != null && err.contains("не найден в базе"), "неизвестный герой — отказ, got: " + err);
        JSONObject emptySlotCfg = cfg(arr("H01", "H02", "H03", "H04", ""),
                                      arr("H06", "H07", "H08", "H09", "H10"));
        err = HeroGearRotationPlan.validateConfig(emptySlotCfg, ui);
        check(err != null && err.contains("не заполнено"), "пустое место — отказ, got: " + err);
        JSONObject noHeroes = new JSONObject();
        noHeroes.put("heroes", new JSONArray());
        err = HeroGearRotationPlan.validateConfig(good, noHeroes);
        check(err != null && err.contains("нет прочитанных героев"), "пустая база — отказ, got: " + err);

        // ---------------------------------------------------------------- снимок
        JSONObject snap = HeroGearRotationPlan.buildSnapshot(good, ui);
        check(snap.length() == 10, "снимок — ровно десять героев");
        check(HeroGearRotationPlan.staleness(snap, ui) == null, "свежий снимок не устарел");
        // слот без подтверждённых признаков не сохраняется как «исходное»
        JSONObject uiBad = new JSONObject(ui.toString());
        JSONObject h01 = uiBad.getJSONArray("heroes").getJSONObject(0);
        h01.getJSONArray("slots").getJSONObject(1).remove("bm");
        try {
            HeroGearRotationPlan.buildSnapshot(good, uiBad);
            throw new AssertionError("слот без БМ — обязан отказ");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("подтверждённых признаков"),
                  "причина отказа про признаки, got: " + expected.getMessage());
        }
        // устаревание: база перечитала и БМ изменился
        JSONObject uiChanged = new JSONObject(ui.toString());
        JSONObject hc = uiChanged.getJSONArray("heroes").getJSONObject(1);
        hc.getJSONArray("slots").getJSONObject(0).put("bm", 777777L);
        String stale = HeroGearRotationPlan.staleness(snap, uiChanged);
        check(stale != null && stale.contains("снимок устарел"), "изменение базы — устаревание, got: " + stale);
        // герой исчез из базы
        JSONObject uiGone = new JSONObject(ui.toString());
        uiGone.getJSONArray("heroes").remove(9);
        stale = HeroGearRotationPlan.staleness(snap, uiGone);
        check(stale != null && stale.contains("больше не в базе"), "герой исчез — устаревание, got: " + stale);

        // ---------------------------------------------------------------- новое состояние
        JSONObject state = HeroGearRotationPlan.newState(good, snap);
        check("ready".equals(state.getString("phase")), "фаза ready");
        check(state.getJSONObject("progress").getInt("pair") == 0
              && state.getJSONObject("progress").getInt("slot") == 0
              && state.getJSONObject("progress").getInt("move") == 0, "прогресс в нуле");
        check(state.has("expected") && state.has("snapshot") && state.has("journal"), "поля состояния");

        // ---------------------------------------------------------------- план переноса
        JSONArray plan = HeroGearRotationPlan.transferPlan(good, snap);
        check(plan.length() == 20, "план: 5 пар × 4 слота = 20 записей, got " + plan.length());
        int[] pairWanted = {1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5};
        String[] slotWanted = {"tl", "bl", "tr", "br", "tl", "bl", "tr", "br", "tl", "bl", "tr", "br",
                               "tl", "bl", "tr", "br", "tl", "bl", "tr", "br"};
        for (int i = 0; i < 20; i++) {
            JSONObject mv = plan.getJSONObject(i);
            check(mv.getInt("pair") == pairWanted[i], "пара #" + i + ": ожидалась " + pairWanted[i]);
            check(mv.getString("slot").equals(slotWanted[i]),
                  "слот #" + i + ": ожидался " + slotWanted[i] + ", got " + mv.getString("slot"));
        }
        // пустой слот-источник (H01 · Меч) — skip, а не перенос
        JSONObject mv0 = plan.getJSONObject(0);
        check("skip".equals(mv0.getString("action")) && mv0.getString("reason").contains("пуст"),
              "H01 · Меч пуст — skip, got: " + mv0);
        // занятый слот получателя — вытесненная вещь видна в плане (сохраняется в инвентаре)
        JSONObject mv1 = plan.getJSONObject(1); // пара 1, H01·Наручи → H06·Наручи
        check("move".equals(mv1.getString("action")), "пара 1 · Наручи — move");
        check(mv1.has("displaced") && mv1.get("displaced") instanceof JSONObject,
              "вытесненная вещь получателя показана в плане");
        JSONObject displaced = mv1.getJSONObject("displaced");
        check(displaced.getLong("bm") == 100000L + 6 * 1000L + 1, "displaced — вещь H06·Наручи из базы");
        check(mv1.getJSONObject("item").getLong("bm") == 100000L + 1 * 1000L + 1,
              "переносимая вещь — H01·Наручи");

        // ---------------------------------------------------------------- ожидаемое после переноса
        JSONObject exp = HeroGearRotationPlan.expectedAfterTransfer(good, snap);
        HeroGearRotationPlan.HeroState s01 = HeroGearRotationPlan.HeroState.fromJson("H01", snap.getJSONObject("H01"));
        HeroGearRotationPlan.HeroState e01 = HeroGearRotationPlan.HeroState.fromJson("H01", exp.getJSONObject("H01"));
        check(e01.slots[0].isEmpty(), "H01 · Меч пуст после переноса");
        check(s01.slots[0].isEmpty(), "в снимке H01 · Меч и так пуст — исходное не тронуто");
        HeroGearRotationPlan.HeroState e06 = HeroGearRotationPlan.HeroState.fromJson("H06", exp.getJSONObject("H06"));
        HeroGearRotationPlan.HeroState x01 = HeroGearRotationPlan.HeroState.fromJson("H01", snap.getJSONObject("H01"));
        check(e06.slots[1].isItem() && e06.slots[1].featuresMatch(x01.slots[1]),
              "H06 получил вещь H01 в Наручи");
        HeroGearRotationPlan.HeroState s06 = HeroGearRotationPlan.HeroState.fromJson("H06", snap.getJSONObject("H06"));
        check(s06.slots[1].featuresMatch(e06.slots[1]) == false
              || s06.slots[1].bm != e06.slots[1].bm, "слот H06 изменился — значит, был занят");

        // ---------------------------------------------------------------- возврат: точное восстановление обеих пятёрок
        JSONArray restore = HeroGearRotationPlan.restorePlan(snap, exp);
        check(restore.length() > 0, "план возврата непуст");
        JSONObject restored = new JSONObject(exp.toString());
        applyRestore(restored, restore);
        check(sameState(restored, snap), "после возврата обе пятёрки равны снимку базы");
        // и наоборот: возврат от факта к снимку никогда не «улучшает» снимок — снимок неизменяем
        check(sameState(snap, HeroGearRotationPlan.buildSnapshot(good, ui)),
              "снимок пересобирается тем же — запись базы не перезаписана действием");

        // ---------------------------------------------------------------- блокировки запуска
        check(HeroGearRotationPlan.transferBlocked("ready", "") == null, "ready — перенос можно");
        check(HeroGearRotationPlan.transferBlocked("transferring", "transfer") != null,
              "уже выполняется — блок");
        check(HeroGearRotationPlan.transferBlocked("restoring", "restore") != null,
              "идёт возврат — перенос блок");
        check(HeroGearRotationPlan.transferBlocked("transferred", "transfer") != null,
              "уже выполнен — блок до возврата");
        check(HeroGearRotationPlan.transferBlocked("stopped", "restore") != null,
              "прерванный возврат — перенос блок");
        check(HeroGearRotationPlan.transferBlocked("stopped", "transfer") == null,
              "прерванный перенос — новый запуск после осмотра разрешён");
        check(HeroGearRotationPlan.restoreBlocked("transferred", "transfer") == null,
              "после завершённого переноса возврат можно");
        check(HeroGearRotationPlan.restoreBlocked("ready", "") != null,
              "без переноса возврат блок");
        check(HeroGearRotationPlan.restoreBlocked("stopped", "transfer") != null,
              "прерванный перенос — возврат без завершённого переноса запрещён");
        check(HeroGearRotationPlan.restoreBlocked("restoring", "restore") != null, "возврат уже идёт — блок");
        check(HeroGearRotationPlan.restoreBlocked("restored", "restore") != null, "уже возвращено — блок");

        // ---------------------------------------------------------------- журнал
        JSONObject je = HeroGearRotationPlan.journalEntry("H01", "Герой H01", "tl", "unequip",
            "UR 44 101000", "пусто", "frame.png", true, "подтверждено");
        check(je.getBoolean("ok") && je.getString("action").equals("unequip")
              && je.getString("slot_name").length() > 0 && je.has("ts"), "запись журнала полна");

        // ---------------------------------------------------------------- одиночный режим: один герой → другой
        JSONObject snap1 = HeroGearRotationPlan.buildSnapshot(single, ui);
        check(snap1.length() == 2, "одиночный снимок — ровно два героя, got " + snap1.length());
        check(HeroGearRotationPlan.staleness(snap1, ui) == null, "одиночный снимок свежий");
        JSONArray plan1 = HeroGearRotationPlan.transferPlan(single, snap1);
        check(plan1.length() == 4, "одиночный план: 1 пара × 4 слота = 4 записи, got " + plan1.length());
        for (int i = 0; i < plan1.length(); i++) {
            check(plan1.getJSONObject(i).getInt("pair") == 1, "одиночный план: пара всегда 1");
        }
        check("skip".equals(plan1.getJSONObject(0).getString("action")),
              "H01 · Меч пуст — skip и в одиночном режиме, got: " + plan1.getJSONObject(0));
        JSONObject exp1 = HeroGearRotationPlan.expectedAfterTransfer(single, snap1);
        HeroGearRotationPlan.HeroState e01s = HeroGearRotationPlan.HeroState.fromJson("H01", exp1.getJSONObject("H01"));
        for (int i = 0; i < 4; i++) {
            check(e01s.slots[i].isEmpty(), "одиночный: H01 слот " + i + " пуст после переноса");
        }
        HeroGearRotationPlan.HeroState e06s = HeroGearRotationPlan.HeroState.fromJson("H06", exp1.getJSONObject("H06"));
        HeroGearRotationPlan.HeroState s01s = HeroGearRotationPlan.HeroState.fromJson("H01", snap1.getJSONObject("H01"));
        check(e06s.slots[1].isItem() && e06s.slots[1].featuresMatch(s01s.slots[1]),
              "одиночный: H06 получил вещь H01 в Наручи");
        JSONArray restore1 = HeroGearRotationPlan.restorePlan(snap1, exp1);
        check(restore1.length() > 0, "одиночный возврат: план непуст");
        JSONObject restored1 = new JSONObject(exp1.toString());
        applyRestore(restored1, restore1);
        check(sameState(restored1, snap1), "одиночный возврат: оба героя равны снимку базы");
        JSONObject st1 = HeroGearRotationPlan.newState(single, snap1);
        check("ready".equals(st1.getString("phase"))
              && st1.getJSONObject("progress").getInt("pair") == 0, "одиночное состояние готово");

        System.out.println("HeroGearRotationPlanTest OK");
    }
}
