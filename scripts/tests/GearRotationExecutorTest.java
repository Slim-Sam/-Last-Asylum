package ru.doublejoy.asylumhelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Запрос 19.12 — исполнитель переодевания на синтетических кадрах (без устройства):
 * полный цикл переноса пять пар × четыре слота с подтверждением каждого шага новым кадром,
 * точный возврат по плану базы, и отказы: неоднозначная строка списка, не тот предмет в диалоге,
 * окно ошибки игры, чужая карточка — немедленный STOP и никаких повторов после STOP.
 */
public class GearRotationExecutorTest {

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static final String[] PRE = {"H01", "H02", "H03", "H04", "H05",
                                         "H06", "H07", "H08", "H09", "H10"};
    private static final String[] SRC = {"H01", "H02", "H03", "H04", "H05"};
    private static final String[] DST = {"H06", "H07", "H08", "H09", "H10"};

    private static final class Host implements GearRotationExecutor.Host {
        final List<JSONObject> journal = new ArrayList<JSONObject>();
        String phase = "", op = "", reason = "";
        @Override public void journal(JSONObject entry) { journal.add(entry); }
        @Override public void phase(String p, String o, String r) { phase = p; op = o; reason = r; }
        @Override public void note(String s) { }
    }

    // ---------------------------------------------------------------- данные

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
                JSONArray slots = new JSONArray();
                for (int s = 0; s < 4; s++) {
                    JSONObject sl = new JSONObject();
                    sl.put("slot_key", HeroGearRotationPlan.SLOT_KEYS[s]);
                    sl.put("slot_name_ru", HeroGearRotationPlan.SLOT_NAMES_RU[s]);
                    // H01 · Меч пуст (пропуск), H06 · Броня пуста (путь «список без диалога»)
                    if ((h == 1 && s == 0) || (h == 6 && s == 2)) {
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

    private static JSONObject cfgJson() throws Exception {
        JSONArray src = new JSONArray(), dst = new JSONArray();
        for (String s : SRC) src.put(s);
        for (String d : DST) dst.put(d);
        JSONObject cfg = new JSONObject();
        cfg.put("sources", src);
        cfg.put("recipients", dst);
        return cfg;
    }

    private static JSONObject stateReady(JSONObject ui) throws Exception {
        JSONObject cfg = cfgJson();
        JSONObject snap = HeroGearRotationPlan.buildSnapshot(cfg, ui);
        return HeroGearRotationPlan.newState(cfg, snap);
    }

    private static HeroGearRotationPlan.Item itemOf(JSONObject world, String hero, String slot) {
        return HeroGearRotationPlan.HeroState.fromJson(hero, world.getJSONObject(hero)).slot(slot);
    }

    private static void setSlot(JSONObject world, String hero, String slot,
                                HeroGearRotationPlan.Item item) throws Exception {
        HeroGearRotationPlan.HeroState hs = HeroGearRotationPlan.HeroState.fromJson(hero, world.getJSONObject(hero));
        HeroGearRotationPlan.Item[] slots = hs.slots.clone();
        slots[HeroGearRotationPlan.slotIndex(slot)] = item;
        world.put(hero, new HeroGearRotationPlan.HeroState(hero, hs.name, slots).toJson());
    }

    private static JSONObject copy(JSONObject o) { return new JSONObject(o.toString()); }

    // ---------------------------------------------------------------- кадры

    private static List<HeroIdCnn.GridDetection> grid() {
        List<HeroIdCnn.GridDetection> g = new ArrayList<HeroIdCnn.GridDetection>();
        for (int i = 0; i < 10; i++) {
            HeroIdCnn.HeroMatch m = new HeroIdCnn.HeroMatch(i + 1, 0.95f, 0.30f, 0.9f, 0.05f,
                new float[34], new float[16]);
            float x0 = 0.10f + (i % 5) * 0.17f, y0 = 0.20f + (i / 5) * 0.30f;
            g.add(new HeroIdCnn.GridDetection(i % 5, x0, y0, x0 + 0.14f, y0 + 0.24f, m));
        }
        return g;
    }

    private static GearScreenReader.Obs listObs() {
        GearScreenReader.Obs o = new GearScreenReader.Obs();
        o.scene = "HERO_LIST";
        o.allTabActive = true;
        o.grid = grid();
        o.listAllTab = new SceneUiCnn.UiBox("list_all_tab", 0.5f, 0.05f, 0.07f, 0.24f, 0.12f);
        return o;
    }

    private static GearScreenReader.Obs cardObs(JSONObject world, String hero) {
        GearScreenReader.Obs o = new GearScreenReader.Obs();
        o.scene = "HERO_CARD_STATS";
        int cls = Integer.parseInt(hero.substring(1));
        o.heroName = HeroGearRotationPlan.HeroState.fromJson(hero, world.getJSONObject(hero)).name;
        o.heroClassIdx = cls;
        o.heroNameConf = 0.99f;
        o.portraitClassIdx = cls;
        o.portraitOk = true;
        o.portraitConf = 0.95f;
        o.statsTab = true;
        o.cardTabsSeen = true;
        o.slotBoxes = new float[4][];
        o.slots = new HeroGearRotationPlan.Item[4];
        for (int i = 0; i < 4; i++) {
            String slot = HeroGearRotationPlan.SLOT_KEYS[i];
            o.slotBoxes[i] = new float[]{0.10f + i * 0.21f, 0.36f, 0.27f + i * 0.21f, 0.50f};
            HeroGearRotationPlan.Item it = itemOf(world, hero, slot);
            o.slots[i] = it != null ? it : HeroGearRotationPlan.Item.unknownSlot(slot);
        }
        return o;
    }

    private static EquipmentTable.EquipEntry entryOf(String slot, HeroGearRotationPlan.Item it) {
        int idx = HeroGearRotationPlan.slotIndex(slot);
        return new EquipmentTable.EquipEntry(idx, slot, true, 1, it.rarity,
            it.itemName.isEmpty() ? "Предмет" : it.itemName, it.level, 44, it.stars, it.stage,
            it.bm, 0, 0, 0, 0, 0, 0, "", null);
    }

    private static GearScreenReader.Obs dialogObs(String slot, HeroGearRotationPlan.Item item) {
        GearScreenReader.Obs o = new GearScreenReader.Obs();
        o.scene = "GEAR_DIALOG";
        o.dialogOpen = true;
        o.deleteBtn = new float[]{0.811f, 0.172f};
        o.replaceBtn = new float[]{0.810f, 0.226f};
        if (item != null && item.isItem()) o.dialogEntry = entryOf(slot, item);
        return o;
    }

    /** Список замены: current — верхний блок, target — искомая строка (индекс 2), остальные — другие вещи. */
    private static GearScreenReader.Obs replaceListObs(String slot, HeroGearRotationPlan.Item current,
                                                       HeroGearRotationPlan.Item target) {
        GearScreenReader.Obs o = new GearScreenReader.Obs();
        o.scene = "GEAR_LIST";
        o.listOpen = true;
        o.listCurrent = current != null ? current : HeroGearRotationPlan.Item.emptySlot(slot);
        o.listCurrentRead = true;
        o.rows = new GearScreenReader.Obs.Row[4];
        for (int i = 0; i < 4; i++) {
            GearScreenReader.Obs.Row r = new GearScreenReader.Obs.Row();
            r.btn = new float[]{0.776f, 0.403f + i * 0.108f};
            if (i == 2) {
                r.item = target;
                r.itemOk = true;
            } else {
                r.item = HeroGearRotationPlan.Item.fromScreen(slot, "MR", 30 + i, -1, -1,
                    555000L + i, "Другой предмет " + i);
                r.itemOk = true;
            }
            o.rows[i] = r;
        }
        return o;
    }

    // ---------------------------------------------------------------- водитель кадров

    private static final class Driver {
        final GearRotationExecutor exec;
        final Host host;
        final JSONObject world;                 // фактический мир, который показывают кадры
        final JSONObject snapshot;
        final boolean restoreMode;
        final JSONArray restoreMoves;
        final int preTotal;                     // сколько героев осматривает исполнитель (длина preOrder)
        final List<String> preHeroes = new ArrayList<String>(); // preOrder исполнителя: источники, затем получатели
        int preServed, rfinalServed, lastKind = -1, steps;
        String faultStage = "", fault = "";

        Driver(JSONObject state, boolean restore, JSONObject world, Host host) {
            this.exec = new GearRotationExecutor(host, restore, state);
            this.host = host;
            this.world = world;
            this.snapshot = state.getJSONObject("snapshot");
            this.restoreMode = restore;
            this.restoreMoves = restore
                ? HeroGearRotationPlan.restorePlan(state.getJSONObject("snapshot"),
                    state.getJSONObject("expected")) : new JSONArray();
            // как в исполнителе: сначала источники, затем получатели (пересечений нет — validateConfig)
            JSONObject cf = state.optJSONObject("config");
            JSONArray sc = cf != null ? cf.optJSONArray("sources") : null;
            JSONArray dc = cf != null ? cf.optJSONArray("recipients") : null;
            if (sc != null) for (int i = 0; i < sc.length(); i++) {
                String k = sc.optString(i);
                if (!k.isEmpty()) preHeroes.add(k);
            }
            if (dc != null) for (int i = 0; i < dc.length(); i++) {
                String k = dc.optString(i);
                if (!k.isEmpty()) preHeroes.add(k);
            }
            this.preTotal = preHeroes.size();
        }

        /**
         * Цель перехода. Карточка приходит на стадии nav (после нашего тапа по портрету) и там же
         * перехватывается исполнителем как pre_card/src_card/dst_card/r_card/rfinal_card, поэтому
         * счётчики осмотра двигаются здесь — при выдаче карты.
         */
        private String navTarget() {
            if (preServed < preTotal) return preHeroes.get(preServed++);
            JSONObject pr = exec.progressJson();
            if (restoreMode) {
                int mv = pr.optInt("move", 0);
                if (mv < restoreMoves.length()) return restoreMoves.getJSONObject(mv).getString("hero");
                return preHeroes.get(rfinalServed++);
            }
            int pair = Math.min(pr.optInt("pair", 0), 4);
            return "src_done".equals(pr.optString("sub", "")) ? DST[pair] : SRC[pair];
        }

        private boolean navCardPending() {
            return "nav".equals(exec.stage()) && lastKind == GearRotationExecutor.Act.TAP;
        }

        private GearScreenReader.Obs frame() throws Exception {
            String st = exec.stage();
            if ("start".equals(st) || "rewind".equals(st)) return listObs();
            if ("nav".equals(st)) {
                return lastKind == GearRotationExecutor.Act.TAP ? cardObs(world, navTarget())
                                                               : listObs();
            }
            JSONObject pr = exec.progressJson();
            int pair = Math.min(pr.optInt("pair", 0), 4);
            int slotIdx = Math.min(pr.optInt("slot", 0), 3);
            String slot = HeroGearRotationPlan.SLOT_KEYS[slotIdx];
            // перенос: переносимая вещь всегда из снимка (слот источника в мире уже пуст)
            HeroGearRotationPlan.Item moving = itemOf(snapshot, SRC[pair], slot);
            if ("src_card".equals(st)) return cardObs(world, SRC[pair]);
            if ("src_open".equals(st)) return dialogObs(slot, itemOf(world, SRC[pair], slot));
            if ("src_confirm".equals(st)) {
                setSlot(world, SRC[pair], slot, HeroGearRotationPlan.Item.emptySlot(slot));
                return cardObs(world, SRC[pair]);
            }
            if ("dst_card".equals(st)) return cardObs(world, DST[pair]);
            if ("dst_open".equals(st)) {
                HeroGearRotationPlan.Item d = itemOf(world, DST[pair], slot);
                if (d != null && d.isItem()) return dialogObs(slot, d);
                return replaceListObs(slot, null, moving);
            }
            if ("dst_list".equals(st)) {
                HeroGearRotationPlan.Item d = itemOf(world, DST[pair], slot);
                return replaceListObs(slot, d != null && d.isItem() ? d : null, moving);
            }
            if ("dst_confirm".equals(st)) {
                setSlot(world, DST[pair], slot, moving);
                return cardObs(world, DST[pair]);
            }
            // возврат (r_card приходит через nav; дальше — живые стадии после жестов)
            JSONObject mv = restoreMoves.getJSONObject(pr.optInt("move", 0));
            String hero = mv.getString("hero");
            String sl = mv.getString("slot");
            String action = mv.getString("action");
            HeroGearRotationPlan.Item target = mv.has("target")
                ? HeroGearRotationPlan.Item.fromJson(mv.getJSONObject("target")) : null;
            HeroGearRotationPlan.Item current = mv.has("current")
                ? HeroGearRotationPlan.Item.fromJson(mv.getJSONObject("current")) : null;
            if ("r_open".equals(st)) {
                if ("equip".equals(action)) return replaceListObs(sl, null, target);
                return dialogObs(sl, current);
            }
            if ("r_dialog".equals(st)) return dialogObs(sl, current);
            if ("r_list".equals(st)) return replaceListObs(sl, current, target);
            if ("r_confirm".equals(st)) {
                if ("unequip".equals(action)) {
                    setSlot(world, hero, sl, HeroGearRotationPlan.Item.emptySlot(sl));
                } else {
                    setSlot(world, hero, sl, target);
                }
                return cardObs(world, hero);
            }
            throw new AssertionError("кадр для неизвестной стадии: " + st);
        }

        private GearScreenReader.Obs applyFault() throws Exception {
            if ("dst_list".equals(faultStage)) {
                // две одинаковые строки с искомой вещью — неоднозначно
                GearScreenReader.Obs f = frame();
                f.rows[3].item = f.rows[2].item;
                return f;
            }
            if ("src_dialog".equals(faultStage)) {
                int pair = Math.min(exec.progressJson().optInt("pair", 0), 4);
                String slot = HeroGearRotationPlan.SLOT_KEYS[Math.min(exec.progressJson().optInt("slot", 0), 3)];
                HeroGearRotationPlan.Item wrong = HeroGearRotationPlan.Item.fromScreen(slot, "UR",
                    44, -1, -1, 424242L, "Чужой предмет");
                return dialogObs(slot, wrong);
            }
            if ("pre_card".equals(faultStage)) {
                // карточка «не того героя» на осмотре
                GearScreenReader.Obs f = cardObs(world, PRE[Math.min(preServed, 9)]);
                f.heroName = "Совсем другой герой";
                return f;
            }
            // неожиданное окно ошибки игры на карточке
            GearScreenReader.Obs base = cardObs(world, navTarget());
            base.errorPlate = true;
            return base;
        }

        private boolean injectNow() {
            if (fault.isEmpty()) return false;
            String st = exec.stage();
            // диалог приходит на стадии src_open (src_dialog — транзитная внутри того же кадра)
            if ("src_dialog".equals(faultStage)) return "src_open".equals(st);
            if ("dst_list".equals(faultStage)) return "dst_list".equals(st);
            if ("pre_card".equals(faultStage)) return navCardPending() && preServed < 10;
            if ("src_card".equals(faultStage)) return navCardPending() && preServed >= 10 && !restoreMode;
            return false;
        }

        /** Прогон до STOP или FINISH; maxSteps — кадров ИМЕННО на этот запуск. */
        String run(int maxSteps) {
            int limit = steps + maxSteps;
            while (steps < limit) {
                steps++;
                if (exec.isStopped()) return "STOP: " + exec.stopReason();
                GearScreenReader.Obs o;
                boolean inject = injectNow();
                try {
                    o = inject ? applyFault() : frame();
                } catch (Throwable e) {
                    return "DRIVER: " + e;
                }
                if (inject) fault = "";
                GearRotationExecutor.Act a = exec.onObs(o);
                lastKind = a.kind;
                if (a.kind == GearRotationExecutor.Act.STOP) return "STOP: " + a.why;
                if (a.kind == GearRotationExecutor.Act.FINISH) return "FINISH: " + a.why;
                if (exec.isStopped()) return "STOP: " + exec.stopReason();
            }
            return "DRIVER: не завершился за " + maxSteps + " кадров (стадия " + exec.stage() + ")";
        }
    }

    // ---------------------------------------------------------------- сценарии

    public static void main(String[] args) throws Exception {
        JSONObject ui = heroesUi();
        JSONObject state = stateReady(ui);
        JSONObject snapshot = state.getJSONObject("snapshot");
        JSONObject exp = HeroGearRotationPlan.expectedAfterTransfer(state.getJSONObject("config"), snapshot);

        // ============================================================ 1. полный перенос
        Host h1 = new Host();
        Driver d1 = new Driver(state, false, copy(snapshot), h1);
        String res = d1.run(6000);
        check(res.startsWith("FINISH"),
            "перенос должен завершиться: " + res + " (стадия " + d1.exec.stage() + ")");
        check(h1.phase.equals("transferred"), "фаза transferred, got " + h1.phase);
        HeroGearRotationPlan.HeroState w01 = HeroGearRotationPlan.HeroState.fromJson("H01", d1.world.getJSONObject("H01"));
        check(w01.slots[0].isEmpty() && w01.slots[1].isEmpty() && w01.slots[2].isEmpty()
              && w01.slots[3].isEmpty(), "H01: все четыре слота пусты после переноса");
        HeroGearRotationPlan.HeroState w06 = HeroGearRotationPlan.HeroState.fromJson("H06", d1.world.getJSONObject("H06"));
        HeroGearRotationPlan.HeroState e06 = HeroGearRotationPlan.HeroState.fromJson("H06", exp.getJSONObject("H06"));
        for (int i = 0; i < 4; i++) {
            check(w06.slots[i].sameAs(e06.slots[i]),
                "H06 слот " + i + ": мир «" + w06.slots[i].describe() + "» ≠ ожидание «"
                    + e06.slots[i].describe() + "»");
        }
        HeroGearRotationPlan.HeroState s06 = HeroGearRotationPlan.HeroState.fromJson("H06", snapshot.getJSONObject("H06"));
        check(s06.slots[1].isItem(), "снимок H06 · Наручи не тронут — вытесненная вещь сохранена");
        int confirms = 0, unequips = 0, replaces = 0, skips = 0;
        for (JSONObject je : h1.journal) {
            String a = je.getString("action");
            if ("unequip".equals(a)) unequips++;
            if ("replace".equals(a)) replaces++;
            if ("skip".equals(a)) skips++;
            if (je.getBoolean("ok")) confirms++;
        }
        check(skips == 1, "ровно один пропуск (H01 · Меч), got " + skips);
        check(unequips >= 19 && replaces >= 18,
            "снятий " + unequips + ", замен " + replaces + " — минимум по плану");
        check(confirms == h1.journal.size(), "каждая запись журнала подтверждена");
        check(d1.steps > 100, "прогон осмысленно длинный: " + d1.steps + " кадров");

        // ============================================================ 2. неоднозначная строка → STOP, без повторов
        Driver d2 = new Driver(stateReady(ui), false, copy(snapshot), new Host());
        d2.faultStage = "dst_list";
        d2.fault = "dup";
        String r2 = d2.run(6000);
        check(r2.contains("STOP") && (r2.contains("неоднозначно") || r2.contains("одинаковых строк")),
              "две одинаковые строки — STOP про неоднозначность, got: " + r2);
        check(d2.exec.isStopped(), "исполнитель помечен остановленным");
        String r2b = d2.run(5);
        check(r2b.startsWith("STOP"), "после STOP никакого авто-продолжения, got: " + r2b);

        // ============================================================ 3. не тот предмет в диалоге → STOP
        Driver d3 = new Driver(stateReady(ui), false, copy(snapshot), new Host());
        d3.faultStage = "src_dialog";
        d3.fault = "wrong";
        String r3 = d3.run(6000);
        check(r3.contains("STOP") && r3.contains("ожидалась"), "чужая вещь в диалоге — STOP, got: " + r3);
        String r3b = d3.run(3);
        check(r3b.startsWith("STOP"), "после STOP только STOP, got: " + r3b);

        // ============================================================ 4. окно ошибки игры → STOP
        Driver d4 = new Driver(stateReady(ui), false, copy(snapshot), new Host());
        d4.faultStage = "src_card";
        d4.fault = "plate";
        String r4 = d4.run(6000);
        check(r4.contains("STOP") && r4.contains("окно ошибки"), "errorPlate — STOP, got: " + r4);

        // ============================================================ 5. чужая карточка при осмотре → STOP
        Driver d5 = new Driver(stateReady(ui), false, copy(snapshot), new Host());
        d5.faultStage = "pre_card";
        d5.fault = "name";
        String r5 = d5.run(6000);
        check(r5.contains("STOP") && r5.contains("другой герой"), "чужое имя — STOP, got: " + r5);

        // ============================================================ 6. полный возврат по базе
        JSONObject st6 = HeroGearRotationPlan.newState(state.getJSONObject("config"), snapshot);
        st6.put("expected", exp);
        st6.put("phase", "transferred");
        st6.put("op", "transfer");
        Host h6 = new Host();
        Driver d6 = new Driver(st6, true, copy(exp), h6);
        String r6 = d6.run(8000);
        check(r6.startsWith("FINISH"),
            "возврат должен завершиться: " + r6 + " (стадия " + d6.exec.stage() + ")");
        check(h6.phase.equals("restored"), "фаза restored, got " + h6.phase);
        for (String k : PRE) {
            HeroGearRotationPlan.HeroState w = HeroGearRotationPlan.HeroState.fromJson(k, d6.world.getJSONObject(k));
            HeroGearRotationPlan.HeroState s = HeroGearRotationPlan.HeroState.fromJson(k, snapshot.getJSONObject(k));
            for (int i = 0; i < 4; i++) {
                check(w.slots[i].sameAs(s.slots[i]),
                    "возврат: " + k + " слот " + i + " «" + w.slots[i].describe()
                        + "» ≠ базе «" + s.slots[i].describe() + "»");
            }
        }
        int finalConfirms = 0;
        for (JSONObject je : h6.journal) if (je.getBoolean("ok")) finalConfirms++;
        check(finalConfirms == h6.journal.size() && h6.journal.size() > 10,
            "возврат: журнал подтверждён, записей " + h6.journal.size());

        // ============================================================ 7. возврат без переноса блокирован моделью
        JSONObject st7 = HeroGearRotationPlan.newState(state.getJSONObject("config"), snapshot);
        check(HeroGearRotationPlan.restoreBlocked(st7.getString("phase"), st7.optString("op")) != null,
            "возврат без переноса — блок");

        // ============================================================ 8. одиночный режим: один герой → другой
        JSONObject cfg1 = new JSONObject();
        JSONArray src1 = new JSONArray(), dst1 = new JSONArray();
        src1.put("H01");
        dst1.put("H06");
        cfg1.put("sources", src1);
        cfg1.put("recipients", dst1);
        check(HeroGearRotationPlan.validateConfig(cfg1, ui) == null, "одиночный конфиг валиден");
        JSONObject snap1 = HeroGearRotationPlan.buildSnapshot(cfg1, ui);
        check(snap1.length() == 2, "одиночный снимок — два героя, got " + snap1.length());
        JSONObject st1 = HeroGearRotationPlan.newState(cfg1, snap1);
        Host h8 = new Host();
        Driver d8 = new Driver(st1, false, copy(snap1), h8);
        String r8 = d8.run(6000);
        check(r8.startsWith("FINISH"),
            "одиночный перенос должен завершиться: " + r8 + " (стадия " + d8.exec.stage() + ")");
        check(h8.phase.equals("transferred"), "одиночная фаза transferred, got " + h8.phase);
        HeroGearRotationPlan.HeroState w01s = HeroGearRotationPlan.HeroState.fromJson("H01", d8.world.getJSONObject("H01"));
        for (int i = 0; i < 4; i++) {
            check(w01s.slots[i].isEmpty(), "одиночный: H01 слот " + i + " пуст после переноса");
        }
        JSONObject exp1 = HeroGearRotationPlan.expectedAfterTransfer(cfg1, snap1);
        HeroGearRotationPlan.HeroState w06s = HeroGearRotationPlan.HeroState.fromJson("H06", d8.world.getJSONObject("H06"));
        HeroGearRotationPlan.HeroState e06s = HeroGearRotationPlan.HeroState.fromJson("H06", exp1.getJSONObject("H06"));
        for (int i = 0; i < 4; i++) {
            check(w06s.slots[i].sameAs(e06s.slots[i]),
                "одиночный: H06 слот " + i + " «" + w06s.slots[i].describe() + "» ≠ ожидание «"
                    + e06s.slots[i].describe() + "»");
        }
        JSONObject st1r = HeroGearRotationPlan.newState(cfg1, snap1);
        st1r.put("expected", exp1);
        st1r.put("phase", "transferred");
        st1r.put("op", "transfer");
        Host h9 = new Host();
        Driver d9 = new Driver(st1r, true, copy(exp1), h9);
        String r9 = d9.run(6000);
        check(r9.startsWith("FINISH"),
            "одиночный возврат должен завершиться: " + r9 + " (стадия " + d9.exec.stage() + ")");
        check(h9.phase.equals("restored"), "одиночная фаза restored, got " + h9.phase);
        for (String k : new String[]{"H01", "H06"}) {
            HeroGearRotationPlan.HeroState w = HeroGearRotationPlan.HeroState.fromJson(k, d9.world.getJSONObject(k));
            HeroGearRotationPlan.HeroState s = HeroGearRotationPlan.HeroState.fromJson(k, snap1.getJSONObject(k));
            for (int i = 0; i < 4; i++) {
                check(w.slots[i].sameAs(s.slots[i]),
                    "одиночный возврат: " + k + " слот " + i + " «" + w.slots[i].describe()
                        + "» ≠ базе «" + s.slots[i].describe() + "»");
            }
        }

        System.out.println("GearRotationExecutorTest OK (" + d1.steps + " кадров переноса, "
            + d6.steps + " кадров возврата, " + d8.steps + " кадров одиночного переноса)");
    }
}
