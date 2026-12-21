package ru.doublejoy.asylumhelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Модель переодевания героев (запрос 19.12): «Перенести экипировку» и «Вернуть экипировку по базе».
 *
 * Это ЧИСТАЯ МОДЕЛЬ (только org.json и java.util): два списка по пять героев из базы, пары 1→1…5→5,
 * снимок исходного состояния всех десяти, план переноса/возврата и машинa состояний операции.
 * Она ничего не нажимает на экране — исполнение и проверки кадров делает {@link GearRotationExecutor}.
 *
 * Правила, которые держит модель:
 *  — ровно пять источников и пять получателей, порядок списков задаёт пары; повтор или пересечение
 *    героев — отказ с причиной, а не «магия»;
 *  — пустой слот-источник пропускается; вещь получателя при замене сохраняется (вытесняется в инвентарь);
 *  — снимок — только подтверждённые записи базы: непрочитанный слот не считается пустым;
 *  — состояние операции: готово / перенос выполняется / перенос завершён / возврат выполняется /
 *    возврат завершён / остановлено с причиной; повторный перенос и возврат без завершённого переноса
 *    блокируются понятным сообщением.
 */
final class HeroGearRotationPlan {
    /** Схема сохранённого состояния операции (снимок + журнал). */
    static final int STATE_SCHEMA = 1;
    static final int TEAM = 5;
    /** Порядок операции: Меч, Наручи, Броня, Сапоги (ключи слотов как в базе). */
    static final String[] SLOT_KEYS = {"tl", "bl", "tr", "br"};
    static final String[] SLOT_NAMES_RU = {"Меч", "Наручи", "Броня", "Сапоги"};

    static final String PH_READY = "ready";
    static final String PH_TRANSFERRING = "transferring";
    static final String PH_TRANSFERRED = "transferred";
    static final String PH_RESTORING = "restoring";
    static final String PH_RESTORED = "restored";
    static final String PH_STOPPED = "stopped";

    static final String OP_TRANSFER = "transfer";
    static final String OP_RESTORE = "restore";

    private HeroGearRotationPlan() {}

    // ------------------------------------------------------------------ вещь/слот

    /**
     * Состояние одного слота героя: пусто / вещь с подтверждёнными признаками / неизвестно.
     * Неизвестное состояние НИКОГДА не превращается в пустое — это отдельный отказ.
     */
    static final class Item {
        static final int EMPTY = 0, ITEM = 1, UNKNOWN = 2;

        final int state;
        final String slotKey;
        final String rarity;
        final int level;
        final int stars;
        final int stage;
        final long bm;
        final String itemName;
        final boolean tableVerified;

        private Item(int state, String slotKey, String rarity, int level, int stars, int stage,
                     long bm, String itemName, boolean tableVerified) {
            this.state = state;
            this.slotKey = slotKey;
            this.rarity = rarity;
            this.level = level;
            this.stars = stars;
            this.stage = stage;
            this.bm = bm;
            this.itemName = itemName;
            this.tableVerified = tableVerified;
        }

        static Item emptySlot(String slotKey) {
            return new Item(EMPTY, slotKey, "", -1, -1, -1, 0, "", false);
        }

        static Item unknownSlot(String slotKey) {
            return new Item(UNKNOWN, slotKey, "", -1, -1, -1, 0, "", false);
        }

        /** Вещь, прочитанная с кадра (список/карточка): признаки экрана, не подтверждение таблицы. */
        static Item fromScreen(String slotKey, String rarity, int level, int stars, int stage,
                               long bm, String itemName) {
            return new Item(ITEM, slotKey, rarity, level, stars, stage, bm, itemName, false);
        }

        /**
         * Запись слота из базы (equipment_slots героя). Отказ — если слот не прочитан или у вещи
         * нет подтверждённых признаков (редкость/уровень/БМ): такое состояние нельзя планировать.
         */
        static Item fromDb(String slotKey, JSONObject rawSlot) {
            if (rawSlot == null) {
                throw new IllegalArgumentException("слот «" + slotName(slotKey) + "» не прочитан в базе");
            }
            boolean eq = rawSlot.optBoolean("equipped",
                !"EMPTY".equals(rawSlot.optString("rarity", "")));
            if (!eq) {
                if (!"EMPTY".equals(rawSlot.optString("rarity", "")) && rawSlot.has("rarity")) {
                    // rarity есть, но equipped=false и не EMPTY — непонятное состояние, не выдумываем
                    throw new IllegalArgumentException(
                        "слот «" + slotName(slotKey) + "» в базе в неоднозначном состоянии");
                }
                return emptySlot(slotKey);
            }
            String rarity = rawSlot.optString("rarity", "");
            int level = rawSlot.has("level") ? rawSlot.optInt("level", -1)
                : parseBadgeInt(rawSlot.optString("badge_level", rawSlot.optString("card_badge_level", "")));
            long bm = rawSlot.optLong("bm", 0L);
            if (rarity.isEmpty() || level < 0 || bm <= 0) {
                throw new IllegalArgumentException(
                    "слот «" + slotName(slotKey) + "»: вещь без подтверждённых признаков (редкость/уровень/БМ)");
            }
            int stars = -1, stage = -1;
            String starLabel = rawSlot.optString("star_label", "");
            int[] ss = parseStars(starLabel);
            if (ss != null) { stars = ss[0]; stage = ss[1]; }
            boolean tv = rawSlot.optBoolean("table_verified",
                rawSlot.optBoolean("resolved_from_icon_table", false)
                    || rawSlot.optString("resolution_source", "").endsWith("table_verified"));
            return new Item(ITEM, slotKey, rarity, level, stars, stage, bm,
                rawSlot.optString("item_name_ru", rawSlot.optString("item_name", "")), tv);
        }

        static Item fromJson(JSONObject o) {
            int st = o.optInt("state", UNKNOWN);
            return new Item(st, o.optString("slot", ""), o.optString("rarity", ""),
                o.optInt("level", -1), o.optInt("stars", -1), o.optInt("stage", -1),
                o.optLong("bm", 0), o.optString("item", ""), o.optBoolean("table_verified", false));
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("state", state);
                o.put("slot", slotKey);
                if (state == ITEM) {
                    o.put("rarity", rarity);
                    o.put("level", level);
                    if (stars >= 0) o.put("stars", stars);
                    if (stage >= 0) o.put("stage", stage);
                    o.put("bm", bm);
                    o.put("item", itemName);
                    o.put("table_verified", tableVerified);
                }
            } catch (Exception ignored) {}
            return o;
        }

        boolean isEmpty() { return state == EMPTY; }
        boolean isItem() { return state == ITEM; }

        /** Та же самая вещь (та же физическая экипировка по подтверждённым признакам). */
        boolean sameAs(Item o) {
            if (o == null || state != o.state) return false;
            if (state == EMPTY) return true;
            if (state == UNKNOWN) return false;
            if (!rarity.equals(o.rarity) || level != o.level || bm != o.bm) return false;
            if (stars >= 0 && o.stars >= 0 && stars != o.stars) return false;
            if (stage >= 0 && o.stage >= 0 && stage != o.stage) return false;
            return true;
        }

        /**
         * Чтение строки списка замены против вещи из базы: редкость + уровень + БМ обязательны,
         * звёзды сверяются, когда прочитаны обе стороны. Позиция строки и иконка сами по себе
         * предмет не идентифицируют.
         */
        boolean featuresMatch(Item read) {
            if (state != ITEM || read == null || read.state != ITEM) return false;
            if (!rarity.equals(read.rarity) || level != read.level || bm != read.bm) return false;
            if (stars >= 0 && read.stars >= 0 && stars != read.stars) return false;
            return true;
        }

        /** Короткое описание для плана и журнала. */
        String describe() {
            if (state == EMPTY) return "пусто";
            if (state == UNKNOWN) return "неизвестно";
            StringBuilder sb = new StringBuilder();
            if (!itemName.isEmpty()) sb.append(itemName).append(' ');
            else if (!slotKey.isEmpty()) sb.append(slotName(slotKey)).append(' ');
            sb.append(rarity).append(" ").append(level);
            if (stars >= 0) sb.append("★").append(stars);
            sb.append(" · БМ ").append(bm);
            if (!tableVerified) sb.append(" (без сверки таблицы)");
            return sb.toString();
        }
    }

    /** Состояние всех четырёх слотов одного героя. */
    static final class HeroState {
        final String key;
        final String name;
        final Item[] slots; // в порядке SLOT_KEYS

        HeroState(String key, String name, Item[] slots) {
            this.key = key;
            this.name = name;
            this.slots = slots;
        }

        Item slot(String slotKey) {
            int i = slotIndex(slotKey);
            return i < 0 ? null : slots[i];
        }

        /** Карточка из verifiedHeroesUiJson → состояние героя; отказ — если слот не прочитан. */
        static HeroState fromCard(JSONObject card) {
            String key = card.optString("hero_code", "").trim();
            String name = card.optString("name", "").trim();
            if (key.isEmpty()) {
                key = name; // без кода — именем, но тогда уникальность проверит validateConfig
            }
            JSONArray arr = card.optJSONArray("slots");
            Map<String, JSONObject> byKey = new LinkedHashMap<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject s = arr.optJSONObject(i);
                    if (s != null) byKey.put(s.optString("slot_key"), s);
                }
            }
            Item[] slots = new Item[SLOT_KEYS.length];
            for (int i = 0; i < SLOT_KEYS.length; i++) {
                slots[i] = Item.fromDb(SLOT_KEYS[i], byKey.get(SLOT_KEYS[i]));
            }
            return new HeroState(key, name, slots);
        }

        static HeroState fromJson(String key, JSONObject o) {
            Item[] slots = new Item[SLOT_KEYS.length];
            JSONArray arr = o.optJSONArray("slots");
            for (int i = 0; i < SLOT_KEYS.length; i++) {
                JSONObject so = null;
                if (arr != null && i < arr.length()) so = arr.optJSONObject(i);
                slots[i] = so == null ? Item.unknownSlot(SLOT_KEYS[i]) : Item.fromJson(so);
            }
            return new HeroState(key, o.optString("name", ""), slots);
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("name", name);
                JSONArray arr = new JSONArray();
                for (Item s : slots) arr.put(s.toJson());
                o.put("slots", arr);
            } catch (Exception ignored) {}
            return o;
        }
    }

    // ------------------------------------------------------------------ конфигурация

    /**
     * Валидация двух пятёрок: ровно пять в каждом списке, все герои есть в базе (с кодом героя),
     * без повторов внутри списка и без пересечения между списками. null — конфигурация годна.
     */
    static String validateConfig(JSONObject cfg, JSONObject heroesUi) {
        if (cfg == null) return "настройки не сохранены";
        JSONArray src = cfg.optJSONArray("sources");
        JSONArray dst = cfg.optJSONArray("recipients");
        if (src == null || dst == null) return "нужны два списка: источники и получатели";
        int n = src.length();
        if (n != 1 && n != TEAM) {
            return "нужно 1 или " + TEAM + " героев в каждом списке (сейчас "
                + n + ") — одиночный перенос или пять пар";
        }
        if (dst.length() != n) {
            return "списки разной длины: " + n + " источников и " + dst.length()
                + " получателей — пары должны совпадать";
        }
        Map<String, String> known = heroNames(heroesUi);
        if (known.isEmpty()) return "в базе нет прочитанных героев — сначала обход героев";
        String[][] lists = {listKeys(src), listKeys(dst)};
        String[] listNames = {"источники", "получатели"};
        for (int l = 0; l < 2; l++) {
            Map<String, Integer> seen = new LinkedHashMap<>();
            for (int i = 0; i < n; i++) {
                String key = lists[l][i];
                if (key == null || key.isEmpty()) {
                    return listNames[l] + ": место " + (i + 1) + " не заполнено";
                }
                if (!known.containsKey(key)) {
                    return listNames[l] + ": «" + key + "» не найден в базе прочитанных героев";
                }
                Integer was = seen.put(key, i);
                if (was != null) {
                    return listNames[l] + ": герой «" + known.get(key) + "» повторяется (места "
                        + (was + 1) + " и " + (i + 1) + ") — пары должны быть однозначны";
                }
            }
        }
        for (int i = 0; i < n; i++) {
            String s = lists[0][i];
            for (int j = 0; j < n; j++) {
                String d = lists[1][j];
                if (s.equals(d)) {
                    return "герой «" + known.get(s) + "» и в источниках, и в получателях — "
                        + "такая схема небезопасна, убери его из одного списка";
                }
            }
        }
        return null;
    }

    /**
     * Снимок исходного состояния десяти героев из базы. Отказ с причиной, если герой не найден
     * или какой-то слот не прочитан/без подтверждённых признаков: такое «исходное» не сохраняем.
     */
    static JSONObject buildSnapshot(JSONObject cfg, JSONObject heroesUi) {
        String bad = validateConfig(cfg, heroesUi);
        if (bad != null) throw new IllegalArgumentException(bad);
        Map<String, JSONObject> cards = heroCards(heroesUi);
        JSONObject snap = new JSONObject();
        try {
            for (String list : new String[]{"sources", "recipients"}) {
                JSONArray arr = cfg.optJSONArray(list);
                for (int i = 0; i < arr.length(); i++) {
                    String key = arr.optString(i);
                    JSONObject card = cards.get(key);
                    if (card == null) {
                        throw new IllegalArgumentException("герой «" + key + "» исчез из базы");
                    }
                    HeroState hs = HeroState.fromCard(card); // может бросить с причиной по слоту
                    snap.put(key, hs.toJson());
                }
            }
        } catch (org.json.JSONException e) {
            throw new IllegalArgumentException("снимок не собрался: " + e.getMessage());
        }
        return snap;
    }

    /**
     * Актуальность снимка по базе: если новый обход перечитал экипировку и записи изменились,
     * снимок устарел — перенос/возврат блокируются до пересохранения настроек. null — база совпадает.
     */
    static String staleness(JSONObject snapshot, JSONObject heroesUi) {
        if (snapshot == null || snapshot.length() == 0) return "снимок пуст — пересохрани настройки";
        Map<String, JSONObject> cards = heroCards(heroesUi);
        List<String> problems = new ArrayList<>();
        java.util.Iterator<String> it = snapshot.keys();
        while (it.hasNext()) {
            String key = it.next();
            JSONObject card = cards.get(key);
            if (card == null) {
                problems.add("герой «" + key + "» больше не в базе");
                continue;
            }
            HeroState now;
            try {
                now = HeroState.fromCard(card);
            } catch (IllegalArgumentException e) {
                problems.add(key + ": " + e.getMessage());
                continue;
            }
            HeroState was = HeroState.fromJson(key, snapshot.optJSONObject(key));
            for (int i = 0; i < SLOT_KEYS.length; i++) {
                if (!was.slots[i].sameAs(now.slots[i])) {
                    problems.add((now.name.isEmpty() ? key : now.name) + " · "
                        + SLOT_NAMES_RU[i] + ": база читает «" + now.slots[i].describe()
                        + "», в снимке «" + was.slots[i].describe() + "»");
                }
            }
        }
        if (problems.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("снимок устарел — база изменилась: ");
        for (int i = 0; i < problems.size() && i < 3; i++) {
            if (i > 0) sb.append("; ");
            sb.append(problems.get(i));
        }
        if (problems.size() > 3) sb.append(" и ещё ").append(problems.size() - 3);
        return sb.toString();
    }

    // ------------------------------------------------------------------ планы

    /**
     * План переноса: пары 1→1…5→5, внутри пары — слоты в порядке Меч/Наручи/Броня/Сапоги.
     * Пустой слот-источник — запись action="skip" (её видно в плане, жестов нет).
     * displaced — что стоит в слоте получателя и что вытеснится (сохраняется в инвентаре).
     */
    static JSONArray transferPlan(JSONObject cfg, JSONObject snapshot) {
        JSONArray out = new JSONArray();
        JSONArray src = cfg.optJSONArray("sources");
        JSONArray dst = cfg.optJSONArray("recipients");
        if (src == null || dst == null || snapshot == null) return out;
        Map<String, String> names = snapshotNames(snapshot);
        for (int p = 0; p < Math.min(src.length(), dst.length()); p++) {
            String sk = src.optString(p), dk = dst.optString(p);
            HeroState sH = snapshot.has(sk) ? HeroState.fromJson(sk, snapshot.optJSONObject(sk)) : null;
            HeroState dH = snapshot.has(dk) ? HeroState.fromJson(dk, snapshot.optJSONObject(dk)) : null;
            for (int i = 0; i < SLOT_KEYS.length; i++) {
                try {
                    JSONObject mv = new JSONObject();
                    mv.put("pair", p + 1);
                    mv.put("src", sk);
                    mv.put("src_name", names.getOrDefault(sk, sH != null ? sH.name : sk));
                    mv.put("dst", dk);
                    mv.put("dst_name", names.getOrDefault(dk, dH != null ? dH.name : dk));
                    mv.put("slot", SLOT_KEYS[i]);
                    mv.put("slot_name", SLOT_NAMES_RU[i]);
                    Item sItem = sH != null ? sH.slots[i] : Item.unknownSlot(SLOT_KEYS[i]);
                    Item dItem = dH != null ? dH.slots[i] : Item.unknownSlot(SLOT_KEYS[i]);
                    if (sItem.state == Item.UNKNOWN || dItem.state == Item.UNKNOWN) {
                        mv.put("action", "blocked");
                        mv.put("reason", "исходное состояние слота не подтверждено");
                    } else if (sItem.isEmpty()) {
                        mv.put("action", "skip");
                        mv.put("reason", "слот-источник пуст");
                    } else {
                        mv.put("action", "move");
                        mv.put("item", sItem.toJson());
                        mv.put("displaced", dItem.isEmpty() ? JSONObject.NULL : dItem.toJson());
                    }
                    out.put(mv);
                } catch (Exception ignored) {}
            }
        }
        return out;
    }

    /** Ожидаемое состояние всех десяти после завершённого переноса (получатели надеты, источники пусты). */
    static JSONObject expectedAfterTransfer(JSONObject cfg, JSONObject snapshot) {
        JSONObject exp = new JSONObject();
        try {
            JSONArray src = cfg.optJSONArray("sources"), dst = cfg.optJSONArray("recipients");
            if (src == null || dst == null || snapshot == null) return exp;
            java.util.Iterator<String> sIt = snapshot.keys();
            while (sIt.hasNext()) {
                String k = sIt.next();
                exp.put(k, snapshot.optJSONObject(k));
            }
            for (int p = 0; p < Math.min(src.length(), dst.length()); p++) {
                String sk = src.optString(p), dk = dst.optString(p);
                JSONObject sO = snapshot.optJSONObject(sk);
                JSONObject dO = snapshot.optJSONObject(dk);
                if (sO == null || dO == null) continue;
                HeroState sH = HeroState.fromJson(sk, sO), dH = HeroState.fromJson(dk, dO);
                Item[] nD = dH.slots.clone();
                for (int i = 0; i < SLOT_KEYS.length; i++) {
                    if (sH.slots[i].isItem()) nD[i] = sH.slots[i]; // получатель надел вещь источника
                }
                // источники: слоты, из которых вещь ушла, становятся пустыми
                Item[] nS = new Item[SLOT_KEYS.length];
                for (int i = 0; i < SLOT_KEYS.length; i++) {
                    nS[i] = sH.slots[i].isItem() ? Item.emptySlot(SLOT_KEYS[i]) : sH.slots[i];
                }
                exp.put(sk, new HeroState(sk, sH.name, nS).toJson());
                exp.put(dk, new HeroState(dk, dH.name, nD).toJson());
            }
        } catch (Exception ignored) {}
        return exp;
    }

    /**
     * План возврата к снимку по ФАКТИЧЕСКОМУ состоянию (после сверки с ожидаемым результатом переноса).
     * Для каждого слота, где факт ≠ снимок: unequip (снять лишнее), equip (надеть своё в пустой),
     * replace (заменить чужое на своё). Порядок — герои снимка, слоты SLOT_KEYS.
     */
    static JSONArray restorePlan(JSONObject snapshot, JSONObject actual) {
        JSONArray out = new JSONArray();
        if (snapshot == null || actual == null) return out;
        Map<String, String> names = snapshotNames(snapshot);
        java.util.Iterator<String> sk = snapshot.keys();
        while (sk.hasNext()) {
            String key = sk.next();
            HeroState want = HeroState.fromJson(key, snapshot.optJSONObject(key));
            JSONObject aO = actual.optJSONObject(key);
            HeroState have = aO != null ? HeroState.fromJson(key, aO)
                : new HeroState(key, want.name, new Item[]{
                    Item.unknownSlot("tl"), Item.unknownSlot("bl"),
                    Item.unknownSlot("tr"), Item.unknownSlot("br")});
            for (int i = 0; i < SLOT_KEYS.length; i++) {
                Item w = want.slots[i], h = have.slots[i];
                if (w.sameAs(h)) continue;
                try {
                    JSONObject mv = new JSONObject();
                    mv.put("hero", key);
                    mv.put("hero_name", names.getOrDefault(key, want.name));
                    mv.put("slot", SLOT_KEYS[i]);
                    mv.put("slot_name", SLOT_NAMES_RU[i]);
                    if (h.state == Item.UNKNOWN || w.state == Item.UNKNOWN) {
                        mv.put("action", "blocked");
                        mv.put("reason", "состояние слота не подтверждено");
                    } else if (h.isItem() && w.isEmpty()) {
                        mv.put("action", "unequip");
                        mv.put("current", h.toJson());
                    } else if (h.isEmpty() && w.isItem()) {
                        mv.put("action", "equip");
                        mv.put("target", w.toJson());
                    } else if (h.isItem() && w.isItem()) {
                        mv.put("action", "replace");
                        mv.put("current", h.toJson());
                        mv.put("target", w.toJson());
                    } else {
                        mv.put("action", "blocked");
                        mv.put("reason", "неизвестное состояние слота");
                    }
                    out.put(mv);
                } catch (Exception ignored) {}
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ машинa состояний

    /**
     * Блокировка запуска переноса. null — можно запускать; иначе — понятное сообщение.
     * Прерванная операция (stopped) не блокируется здесь: исполнитель обязан заново осмотреть
     * всех десяти героев до первого жеста — автоматического продолжения нет.
     */
    static String transferBlocked(String phase, String op) {
        if (PH_TRANSFERRING.equals(phase)) return "перенос уже выполняется";
        if (PH_RESTORING.equals(phase)) return "сейчас идёт возврат экипировки — дождись или останови";
        if (PH_TRANSFERRED.equals(phase)) {
            return "перенос уже выполнен — сначала «Вернуть экипировку по базе»";
        }
        if (PH_STOPPED.equals(phase) && OP_RESTORE.equals(op)) {
            return "возврат был прерван и не завершён — сначала заверши «Вернуть экипировку по базе»";
        }
        return null; // ready / restored / stopped(перенос — после нового осмотра)
    }

    /** Блокировка запуска возврата: только завершённый перенос делает возврат осмысленным. */
    static String restoreBlocked(String phase, String op) {
        if (PH_TRANSFERRED.equals(phase)) return null;
        if (PH_TRANSFERRING.equals(phase)) return "перенос ещё выполняется — возврат рано";
        if (PH_RESTORING.equals(phase)) return "возврат уже выполняется";
        if (PH_RESTORED.equals(phase)) return "экипировка уже возвращена по базе";
        if (PH_STOPPED.equals(phase) && OP_TRANSFER.equals(op)) {
            return "перенос был прерван и не завершён — возврат без завершённого переноса запрещён";
        }
        if (PH_STOPPED.equals(phase)) return null; // прерванный возврат — после нового осмотра
        return "перенос не выполнялся — возвращать пока нечего (сначала «Перенести экипировку»)";
    }

    // ------------------------------------------------------------------ состояние операции (JSON)

    /** Новое состояние «готово» для конфигурации и снимка. */
    static JSONObject newState(JSONObject cfg, JSONObject snapshot) {
        JSONObject st = new JSONObject();
        try {
            st.put("schema", STATE_SCHEMA);
            st.put("config", cfg);
            // Независимые копии: ожидаемое состояние меняется исполнителем, снимок — нет.
            JSONObject snapCopy = snapshot != null ? new JSONObject(snapshot.toString()) : null;
            st.put("snapshot", snapCopy);
            st.put("expected", snapCopy != null ? new JSONObject(snapshot.toString()) : null);
            JSONObject pr = new JSONObject();
            pr.put("pair", 0);
            pr.put("slot", 0);
            pr.put("move", 0);
            pr.put("sub", "");
            st.put("progress", pr);
            st.put("phase", PH_READY);
            st.put("op", "");
            st.put("reason", "");
            st.put("journal", new JSONArray());
            st.put("updated", System.currentTimeMillis());
        } catch (Exception ignored) {}
        return st;
    }

    static JSONObject journalEntry(String hero, String heroName, String slot, String action,
                                   String before, String after, String frame, boolean ok, String note) {
        JSONObject o = new JSONObject();
        try {
            o.put("ts", System.currentTimeMillis());
            o.put("hero", hero);
            o.put("hero_name", heroName);
            o.put("slot", slot);
            o.put("slot_name", slotName(slot));
            o.put("action", action);
            o.put("before", before == null ? "" : before);
            o.put("after", after == null ? "" : after);
            o.put("frame", frame == null ? "" : frame);
            o.put("ok", ok);
            if (note != null && !note.isEmpty()) o.put("note", note);
        } catch (Exception ignored) {}
        return o;
    }

    // ------------------------------------------------------------------ утилиты

    static int slotIndex(String slotKey) {
        for (int i = 0; i < SLOT_KEYS.length; i++) if (SLOT_KEYS[i].equals(slotKey)) return i;
        return -1;
    }

    /** Вещь, прочитанная с кадра (для {@link GearScreenReader}). */
    static Item fromScreen(String slotKey, String rarity, int level, int stars, int stage,
                           long bm, String itemName) {
        return Item.fromScreen(slotKey, rarity, level, stars, stage, bm, itemName);
    }

    static String slotName(String slotKey) {
        int i = slotIndex(slotKey);
        return i < 0 ? slotKey : SLOT_NAMES_RU[i];
    }

    /** Коды героев из списка JSON. */
    static String[] listKeys(JSONArray arr) {
        String[] out = new String[TEAM];
        for (int i = 0; i < TEAM; i++) out[i] = arr.optString(i, "");
        return out;
    }

    /** Имя для отображения: code → имя из карточки базы. */
    static Map<String, String> heroNames(JSONObject heroesUi) {
        Map<String, String> out = new LinkedHashMap<>();
        JSONArray hs = heroesUi != null ? heroesUi.optJSONArray("heroes") : null;
        if (hs == null) return out;
        for (int i = 0; i < hs.length(); i++) {
            JSONObject c = hs.optJSONObject(i);
            if (c == null) continue;
            String code = c.optString("hero_code", "").trim();
            String name = c.optString("name", "").trim();
            if (code.isEmpty()) code = name;
            if (!code.isEmpty() && !out.containsKey(code)) out.put(code, name);
        }
        return out;
    }

    static Map<String, JSONObject> heroCards(JSONObject heroesUi) {
        Map<String, JSONObject> out = new LinkedHashMap<>();
        JSONArray hs = heroesUi != null ? heroesUi.optJSONArray("heroes") : null;
        if (hs == null) return out;
        for (int i = 0; i < hs.length(); i++) {
            JSONObject c = hs.optJSONObject(i);
            if (c == null) continue;
            String code = c.optString("hero_code", "").trim();
            String name = c.optString("name", "").trim();
            if (code.isEmpty()) code = name;
            if (!code.isEmpty() && !out.containsKey(code)) out.put(code, c);
        }
        return out;
    }

    static Map<String, String> snapshotNames(JSONObject snapshot) {
        Map<String, String> out = new LinkedHashMap<>();
        if (snapshot == null) return out;
        java.util.Iterator<String> it = snapshot.keys();
        while (it.hasNext()) {
            String k = it.next();
            JSONObject o = snapshot.optJSONObject(k);
            out.put(k, o != null ? o.optString("name", k) : k);
        }
        return out;
    }

    private static int parseBadgeInt(String s) {
        if (s == null || s.isEmpty()) return -1;
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) if (c >= '0' && c <= '9') sb.append(c);
        if (sb.length() == 0) return -1;
        try {
            return Integer.parseInt(sb.toString());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** «★4» / «4★» / «4/5» → {stars, stage}; null — не разобрано. */
    private static int[] parseStars(String label) {
        if (label == null || label.isEmpty()) return null;
        int stars = -1, stage = -1;
        StringBuilder num = new StringBuilder();
        for (int i = 0; i < label.length(); i++) {
            char c = label.charAt(i);
            if (c >= '0' && c <= '9') num.append(c);
            else if (num.length() > 0 && (c == '/' || c == '★')) {
                int v;
                try {
                    v = Integer.parseInt(num.toString());
                } catch (NumberFormatException e) {
                    return null;
                }
                if (stars < 0) stars = v;
                else { stage = v; break; }
                num.setLength(0);
            }
        }
        if (stars < 0 && num.length() > 0) {
            try {
                stars = Integer.parseInt(num.toString());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return stars < 0 ? null : new int[]{stars, stage};
    }
}
