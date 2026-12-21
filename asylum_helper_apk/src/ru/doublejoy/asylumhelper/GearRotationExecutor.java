package ru.doublejoy.asylumhelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Исполнитель переодевания (запрос 19.12) — ОТДЕЛЬНЫЙ от нейрообхода движок.
 *
 * Нейрообход (HeroInspectorEngine) и его запреты не меняются: здесь свой конечный автомат,
 * который получает одно наблюдение кадра ({@link GearScreenReader.Obs}) и возвращает одно
 * действие ({@link Act}). Между любым жестом — новый кадр и подтверждение результата;
 * несоответствие, неизвестный экран, неоднозначная строка — немедленный STOP без повторов.
 * После STOP автомат возвращает только STOP: автоматического возобновления нет — только
 * новый осмотр при следующем запуске пользователем.
 *
 * Порядок: до первого жеста — осмотр всех десяти героев против ожидаемого состояния
 * (снимка или уже применённой части операции; расхождение — стоп, кроме ровно того изменения,
 * которое сделал бы сам перенос, — оно подтверждается осмотром и продолжением);
 * далее пары 1→1…5→5, слоты Меч/Наручи/Броня/Сапоги; пустой слот-источник пропускается;
 * вытесненная вещь получателя остаётся в инвентаре игры. Журнал и ожидаемое состояние
 * сохраняются после каждого подтверждённого действия.
 */
final class GearRotationExecutor {

    /** Действие, возвращаемое автомату на одно наблюдение. */
    static final class Act {
        static final int TAP = 1, SWIPE = 2, BACK = 3, FINISH = 5, STOP = 6;
        final int kind;
        final float x, y, x2, y2;
        final String why;

        private Act(int kind, float x, float y, float x2, float y2, String why) {
            this.kind = kind; this.x = x; this.y = y; this.x2 = x2; this.y2 = y2; this.why = why;
        }

        static Act tap(float x, float y, String why) { return new Act(TAP, x, y, 0, 0, why); }
        static Act swipe(float x0, float y0, float x1, float y1, String why) {
            return new Act(SWIPE, x0, y0, x1, y1, why);
        }
        static Act back(String why) { return new Act(BACK, 0, 0, 0, 0, why); }
        static Act finish(String why) { return mk(FINISH, why); }
        static Act stop(String why) { return mk(STOP, why); }
        private static Act mk(int k, String why) { return new Act(k, 0, 0, 0, 0, why); }
    }

    /** Связь с исполнителем кадров (ScriptRunner): журнал и фаза состояния. */
    interface Host {
        void journal(JSONObject entry);
        void phase(String phase, String op, String reason);
        void note(String s);
    }

    static final int MAX_GESTURES = 1200;
    private static final int MAX_PAGE_TURNS = 12;
    private static final int MAX_REWIND = 24;
    private static final int MAX_SAME_TAPS = 3;

    private final Host host;
    private final boolean restoreMode;
    private final JSONObject cfg;
    private final JSONObject snapshot;
    private final String[] sources = new String[HeroGearRotationPlan.TEAM];
    private final String[] recipients = new String[HeroGearRotationPlan.TEAM];
    /** Сколько пар реально настроено: 1 (одиночный перенос) или TEAM (пять пар). */
    private final int pairCount;
    private JSONObject expected;
    private JSONArray restoreMoves = new JSONArray();
    private int restoreIdx;
    private final List<String> preOrder = new ArrayList<String>();
    private int preIdx;
    private int pairIdx, slotIdx;
    private String subStage = ""; // "" | "src_done" — половина текущего перемещения уже на экране

    private String stage = "start";
    private String navNext = "";
    private String pendingHero = "";
    private String pendingHeroName = "";
    private boolean awaitingCard;
    private int pageTries, rewindTries, sameTaps, gestures;
    private String lastGridSig = "";
    private boolean stopped;
    private String stopReason = "";
    private final String startedOp;
    private JSONObject actualAtPre;

    GearRotationExecutor(Host host, boolean restoreMode, JSONObject state) {
        this.host = host;
        this.restoreMode = restoreMode;
        this.startedOp = restoreMode ? HeroGearRotationPlan.OP_RESTORE : HeroGearRotationPlan.OP_TRANSFER;
        this.cfg = state.optJSONObject("config");
        this.snapshot = state.optJSONObject("snapshot");
        // Ожидаемое состояние — ОТДЕЛЬНАЯ копия: оно меняется после каждого подтверждённого
        // шага, а снимок — запись базы, неизменяема. Общая ссылка затирала бы снимок
        // (проверено тестом GearRotationExecutorTest: restorePlan терял перемещения).
        JSONObject expIn = state.optJSONObject("expected");
        if (expIn == null) expIn = this.snapshot;
        this.expected = copyJson(expIn);
        JSONArray src = cfg != null ? cfg.optJSONArray("sources") : null;
        JSONArray dst = cfg != null ? cfg.optJSONArray("recipients") : null;
        if (src != null) for (int i = 0; i < HeroGearRotationPlan.TEAM && i < src.length(); i++) {
            sources[i] = src.optString(i);
        }
        if (dst != null) for (int i = 0; i < HeroGearRotationPlan.TEAM && i < dst.length(); i++) {
            recipients[i] = dst.optString(i);
        }
        int n = Math.min(src != null ? src.length() : 0, dst != null ? dst.length() : 0);
        this.pairCount = (n >= 1 && n <= HeroGearRotationPlan.TEAM) ? n : HeroGearRotationPlan.TEAM;
        JSONObject pr = state.optJSONObject("progress");
        if (pr != null) {
            subStage = "src_done".equals(pr.optString("sub")) ? "src_done" : "";
            pairIdx = pr.optInt("pair", 0);
            slotIdx = pr.optInt("slot", 0);
            restoreIdx = pr.optInt("move", 0);
            if (pairIdx < 0 || pairIdx >= pairCount) { pairIdx = 0; }
            if (slotIdx < 0 || slotIdx >= HeroGearRotationPlan.SLOT_KEYS.length) { slotIdx = 0; }
            if (restoreIdx < 0) restoreIdx = 0;
        }
        for (String s : sources) if (s != null && !s.isEmpty()) preOrder.add(s);
        for (String d : recipients) if (d != null && !d.isEmpty()) preOrder.add(d);
        if (restoreMode) {
            this.restoreMoves = HeroGearRotationPlan.restorePlan(this.snapshot, this.expected);
            // Набор: переносы до последнего ждали в очереди — отмена каждой группы, в обратном порядке.
            JSONArray pend = state.optJSONArray("pendingRestore");
            if (pend != null) {
                for (int i = pend.length() - 1; i >= 0; i--) {
                    JSONArray group = pend.optJSONArray(i);
                    if (group != null) for (int j = 0; j < group.length(); j++) {
                        JSONObject mv = group.optJSONObject(j);
                        if (mv != null) this.restoreMoves.put(mv);
                    }
                }
            }
        }
    }

    private static JSONObject copyJson(JSONObject o) {
        try {
            return o != null ? new JSONObject(o.toString()) : null;
        } catch (Exception e) {
            return null;
        }
    }

    boolean isStopped() { return stopped; }

    /**
     * Ключ слота, для которого может быть открыт диалог/список (читатель сверяет вещь в диалоге
     * именно с ним). При возврате — слот текущего перемещения; при отсутствии перемещений null.
     */
    String slotHint() {
        if (restoreMode) {
            JSONObject mv = currentMove();
            return mv != null ? mv.optString("slot") : null;
        }
        return HeroGearRotationPlan.SLOT_KEYS[Math.min(Math.max(slotIdx, 0),
            HeroGearRotationPlan.SLOT_KEYS.length - 1)];
    }
    String stopReason() { return stopReason; }
    String stage() { return stage; }

    // ------------------------------------------------------------------ главный вход

    /** Одно наблюдение → одно действие. После STOP — всегда STOP, без автоматических повторов. */
    Act onObs(GearScreenReader.Obs o) {
        if (stopped) {
            return Act.stop(stopReason);
        }
        try {
            return decide(o);
        } catch (Throwable e) {
            return stopInternal("сбой автомата: " + e);
        }
    }

    private Act decide(GearScreenReader.Obs o) {
        if (o == null) return stopInternal("пустое наблюдение кадра");
        if (o.errorPlate) return stopInternal("на экране окно ошибки игры — немедленный стоп");
        switch (stage) {
            case "start": return stStart(o);
            case "rewind": return stRewind(o);
            case "nav": return stNav(o);
            case "pre_card": return stPreCard(o);
            case "main_begin": return stMainBegin(o);
            case "src_card": return stSrcCard(o);
            case "src_open": return stSrcOpen(o);
            case "src_dialog": return stSrcDialog(o);
            case "src_confirm": return stSrcConfirm(o);
            case "dst_card": return stDstCard(o);
            case "dst_open": return stDstOpen(o);
            case "dst_dialog": return stDstDialog(o);
            case "dst_list": return stDstList(o);
            case "dst_confirm": return stDstConfirm(o);
            case "rpre_done": return stRPreDone(o);
            case "r_begin": return stRBegin(o);
            case "r_card": return stRCard(o);
            case "r_open": return stROpen(o);
            case "r_dialog": return stRDialog(o);
            case "r_list": return stRList(o);
            case "r_confirm": return stRConfirm(o);
            case "rfinal_card": return stRFinalCard(o);
            default: return stopInternal("неизвестное состояние автомата: " + stage);
        }
    }

    // ------------------------------------------------------------------ старт и отмотка

    private Act stStart(GearScreenReader.Obs o) {
        if ("CITY".equals(o.scene)) {
            if (o.navHero == null) return stopInternal("нет кнопки «Герой» на городском HUD");
            return tapAct(o.navHero.cx, o.navHero.cy, "Открываю список героев из города");
        }
        if ("HERO_LIST".equals(o.scene)) {
            stage = "rewind";
            return stRewind(o);
        }
        if (o.scene != null && o.scene.startsWith("HERO_CARD")) {
            return Act.back("Возвращаюсь из карточки к списку героев");
        }
        return stopInternal("неожиданный стартовый экран: " + o.scene);
    }

    /** Отмотка списка к началу: пока сетка не станет неподвижной (макс. 24 движения). */
    private Act stRewind(GearScreenReader.Obs o) {
        if ("CITY".equals(o.scene)) {
            if (o.navHero == null) return stopInternal("нет кнопки «Герой» на городском HUD");
            return tapAct(o.navHero.cx, o.navHero.cy, "Открываю список героев из города");
        }
        if (!"HERO_LIST".equals(o.scene)) {
            if (o.scene != null && o.scene.startsWith("HERO_CARD")) {
                return Act.back("Возвращаюсь из карточки к списку героев");
            }
            return stopInternal("неожиданный экран на отмотке: " + o.scene);
        }
        String sig = gridSig(o);
        if (sig.isEmpty()) return stopInternal("список героев открыт, но сетка портретов не подтверждена");
        if (sig.equals(lastGridSig) || rewindTries >= MAX_REWIND) {
            lastGridSig = "";
            if (preOrder.isEmpty()) return stopInternal("нет героев для осмотра");
            return gotoHero(o, preOrder.get(0), "pre_card");
        }
        lastGridSig = sig;
        rewindTries++;
        return swipeAct(0.5f, 0.30f, 0.5f, 0.74f, "Отматываю список героев к началу");
    }

    /** Цель навигации: выйти из текущей карточки (если она не цель) и найти героя в сетке. */
    private Act gotoHero(GearScreenReader.Obs o, String hero, String nextStage) {
        pendingHero = hero;
        pendingHeroName = heroName(hero);
        stage = "nav";
        navNext = nextStage;
        pageTries = 0;
        sameTaps = 0;
        awaitingCard = false;
        return stNav(o);
    }

    private Act stNav(GearScreenReader.Obs o) {
        if (o.scene != null && o.scene.startsWith("HERO_CARD")) {
            if (awaitingCard) {
                // карточка открылась после нашего нажатия — она и есть цель
                awaitingCard = false;
                sameTaps = 0;
                stage = navNext;
                return decide(o);
            }
            // карточка «на пути» — уходим в список и продолжаем поиск
            return Act.back("Возвращаюсь из карточки к списку героев");
        }
        awaitingCard = false;
        if ("CITY".equals(o.scene)) {
            if (o.navHero == null) return stopInternal("нет кнопки «Герой» на городском HUD");
            return tapAct(o.navHero.cx, o.navHero.cy, "Открываю список героев из города");
        }
        if (!"HERO_LIST".equals(o.scene)) {
            return stopInternal("неожиданный экран по пути к герою «" + pendingHeroName + "»: " + o.scene);
        }
        if (!o.allTabActive) {
            if (sameTaps >= MAX_SAME_TAPS) return stopInternal("вкладка «Все» не активируется");
            sameTaps++;
            float x = o.listAllTab != null ? o.listAllTab.cx : 0.140f;
            float y = o.listAllTab != null ? o.listAllTab.cy : 0.098f;
            return tapAct(x, y, "Включаю вкладку «Все»");
        }
        HeroIdCnn.GridDetection hit = findHero(o, pendingHero);
        if (hit == null && "ambiguous".equals(o.note)) {
            return stopInternal("два портрета похожи на героя «" + pendingHeroName + "» — неоднозначно");
        }
        if (hit == null) {
            if (o.grid == null || o.grid.isEmpty()) {
                return stopInternal("сетка портретов не распознана — не гадаю, где герой «"
                    + pendingHeroName + "»");
            }
            if (pageTries >= MAX_PAGE_TURNS) {
                return stopInternal("герой «" + pendingHeroName + "» не найден за "
                    + MAX_PAGE_TURNS + " страниц списка");
            }
            pageTries++;
            return swipeAct(0.5f, 0.74f, 0.5f, 0.30f, "Ищу «" + pendingHeroName + "» ниже по списку");
        }
        if (sameTaps >= MAX_SAME_TAPS) {
            return stopInternal("карточка героя «" + pendingHeroName + "» не открывается");
        }
        sameTaps++;
        awaitingCard = true;
        return tapAct(hit.tapX, hit.tapY, "Открываю «" + pendingHeroName + "» ("
            + String.format(Locale.ROOT, "p=%.2f", hit.match.confidence) + ")");
    }

    // ------------------------------------------------------------------ предварительный осмотр

    private Act stPreCard(GearScreenReader.Obs o) {
        if (preIdx >= preOrder.size()) return stAfterPre(o);
        String hero = preOrder.get(preIdx);
        String err = null;
        if (restoreMode) {
            err = preRestoreCheck(o, hero);
        } else {
            err = preTransferCheck(o, hero);
        }
        if (err != null) return stopInternal(err);
        preIdx++;
        if (preIdx < preOrder.size()) {
            return gotoHero(o, preOrder.get(preIdx), "pre_card");
        }
        return stAfterPre(o);
    }

    /** Осмотр до первого жеста (перенос): сначала adopt своего незавершённого шага, потом сверка. */
    private String preTransferCheck(GearScreenReader.Obs o, String hero) {
        adoptPendingTransfer(o, hero);
        return verifyCard(o, hero, expected, null);
    }

    /**
     * Подтверждение осмотром ровно того изменения, которое делает перенос:
     * источник уже пуст после «Удалить» (sub=src_done) или получатель уже надел вещь
     * (перерыв случился между кадром и сохранением). Всё прочее — стоп.
     */
    private String adoptPendingTransfer(GearScreenReader.Obs o, String hero) {
        if (pairIdx >= pairCount) return null;
        String slot = HeroGearRotationPlan.SLOT_KEYS[slotIdx];
        int si = HeroGearRotationPlan.slotIndex(slot);
        if (o.slots == null || si < 0 || si >= o.slots.length) return null;
        HeroGearRotationPlan.Item screen = o.slots[si];
        String src = sources[pairIdx], dst = recipients[pairIdx];
        if (hero.equals(src)) {
            HeroGearRotationPlan.Item want = slotState(src, slot, expected);
            if (want != null && want.isItem() && screen != null && screen.isEmpty()) {
                setSlot(expected, src, slot, HeroGearRotationPlan.Item.emptySlot(slot));
                if (subStage.isEmpty()) subStage = "src_done";
                journal(heroName(src), src, slot, "inspect_confirm", want.describe(), "пусто", "",
                    true, "осмотр подтвердил: вещь уже снята перед перерывом");
                return null;
            }
        } else if (hero.equals(dst)) {
            HeroGearRotationPlan.Item want = slotState(dst, slot, expected);
            HeroGearRotationPlan.Item item = slotState(src, slot, snapshot);
            if ("src_done".equals(subStage) && want != null && want.isItem() && item != null
                    && item.isItem() && screen != null && screen.isItem() && screen.featuresMatch(item)) {
                setSlot(expected, dst, slot, screen);
                journal(heroName(dst), dst, slot, "inspect_confirm", want.describe(),
                    screen.describe(), "", true, "осмотр подтвердил: перенос уже применён к получателю");
                advanceMove();
                return null;
            }
        }
        return null;
    }

    /** Осмотр перед возвратом: факт = ожидаемый результат переноса; adopt — только своё действие возврата. */
    private String preRestoreCheck(GearScreenReader.Obs o, String hero) {
        adoptPendingRestore(o, hero);
        String base = verifyCard(o, hero, expected, null);
        if (base != null) return "перед возвратом состояние не совпадает с ожидаемым результатом переноса: " + base;
        if (actualAtPre == null) actualAtPre = new JSONObject();
        try {
            JSONObject h = new JSONObject();
            JSONArray arr = new JSONArray();
            for (int i = 0; i < 4; i++) {
                HeroGearRotationPlan.Item it = readSlot(o, HeroGearRotationPlan.SLOT_KEYS[i]);
                arr.put(it != null ? it.toJson() : HeroGearRotationPlan.Item.unknownSlot(
                    HeroGearRotationPlan.SLOT_KEYS[i]).toJson());
            }
            h.put("name", heroName(hero));
            h.put("slots", arr);
            actualAtPre.put(hero, h);
        } catch (Exception ignored) {}
        return null;
    }

    private String adoptPendingRestore(GearScreenReader.Obs o, String hero) {
        JSONObject mv = restoreMoves.length() > restoreIdx ? restoreMoves.optJSONObject(restoreIdx) : null;
        if (mv == null || !hero.equals(mv.optString("hero"))) return null;
        String slot = mv.optString("slot");
        int si = HeroGearRotationPlan.slotIndex(slot);
        if (o.slots == null || si < 0 || si >= o.slots.length) return null;
        HeroGearRotationPlan.Item screen = o.slots[si];
        HeroGearRotationPlan.Item wantCur = mv.optJSONObject("current") != null
            ? HeroGearRotationPlan.Item.fromJson(mv.optJSONObject("current")) : null;
        HeroGearRotationPlan.Item target = mv.optJSONObject("target") != null
            ? HeroGearRotationPlan.Item.fromJson(mv.optJSONObject("target")) : null;
        String action = mv.optString("action");
        boolean done = false;
        if ("unequip".equals(action)) {
            done = wantCur != null && wantCur.isItem() && screen != null && screen.isEmpty();
        } else if (target != null) {
            done = screen != null && screen.isItem() && screen.featuresMatch(target);
        }
        if (done) {
            setSlot(expected, hero, slot, screen);
            journal(heroName(hero), hero, slot, "inspect_confirm",
                wantCur != null ? wantCur.describe() : "пусто", screen.describe(), "", true,
                "осмотр подтвердил: действие возврата уже выполнено перед перерывом");
            restoreIdx++;
            return null;
        }
        return null;
    }

    /** Переключение после полного предварительного осмотра. */
    private Act stAfterPre(GearScreenReader.Obs o) {
        if (restoreMode) {
            stage = "rpre_done";
            return stRPreDone(o);
        }
        stage = "main_begin";
        return stMainBegin(o);
    }

    // ------------------------------------------------------------------ перенос: основной проход

    private Act stMainBegin(GearScreenReader.Obs o) {
        while (pairIdx < pairCount) {
            String src = sources[pairIdx];
            String slot = HeroGearRotationPlan.SLOT_KEYS[slotIdx];
            HeroGearRotationPlan.Item sItem = slotState(src, slot, snapshot);
            if (sItem == null) {
                return stopInternal("нет исходного состояния «" + heroName(src) + "» · "
                    + HeroGearRotationPlan.slotName(slot));
            }
            if (sItem.isEmpty()) {
                journal(heroName(src), src, slot, "skip", "пусто", "пусто", "", true,
                    "слот-источник пуст — пропущен");
                advanceMove();
                continue;
            }
            // возобновление после перерыва: половина перемещения уже на экране
            if ("src_done".equals(subStage)) {
                return gotoHero(o, recipients[pairIdx], "dst_card");
            }
            subStage = "";
            return gotoHero(o, src, "src_card");
        }
        host.phase(HeroGearRotationPlan.PH_TRANSFERRED, HeroGearRotationPlan.OP_TRANSFER, "");
        return Act.finish("Перенос завершён: все пары пройдены, экипировка получателей подтверждена кадрами");
    }

    private Act stSrcCard(GearScreenReader.Obs o) {
        String src = sources[pairIdx];
        String slot = HeroGearRotationPlan.SLOT_KEYS[slotIdx];
        String err = verifyCard(o, src, expected, null);
        if (err != null) return stopInternal("источник: " + err);
        HeroGearRotationPlan.Item sItem = slotState(src, slot, expected);
        if (sItem == null || !sItem.isItem()) {
            return stopInternal("у источника нет подтверждённой вещи в слоте «"
                + HeroGearRotationPlan.slotName(slot) + "» — стоп");
        }
        if (o.slotBoxes == null || o.slotBoxes[slotIdx] == null) {
            return stopInternal("бокс слота не найден на карточке");
        }
        stage = "src_open";
        float[] b = o.slotBoxes[slotIdx];
        return tapAct(0.5f * (b[0] + b[2]), 0.5f * (b[1] + b[3]),
            "Открываю слот «" + HeroGearRotationPlan.slotName(slot) + "» источника");
    }

    private Act stSrcOpen(GearScreenReader.Obs o) {
        if (!o.dialogOpen) {
            return stopInternal("диалог экипировки не открылся (экран: " + o.scene + ")");
        }
        stage = "src_dialog";
        return stSrcDialog(o);
    }

    private Act stSrcDialog(GearScreenReader.Obs o) {
        String src = sources[pairIdx];
        String slot = HeroGearRotationPlan.SLOT_KEYS[slotIdx];
        HeroGearRotationPlan.Item want = slotState(src, slot, expected);
        if (o.dialogEntry == null) {
            return stopInternal("предмет в диалоге не подтверждён читателем — не нажимаю вслепую");
        }
        HeroGearRotationPlan.Item got = entryItem(o, slot);
        if (want == null || !want.featuresMatch(got)) {
            return stopInternal("в диалоге «" + got.describe() + "», ожидалась «"
                + (want != null ? want.describe() : "?") + "» — стоп");
        }
        if (o.deleteBtn == null) return stopInternal("кнопка «Удалить» не найдена в диалоге");
        stage = "src_confirm";
        return tapAct(o.deleteBtn[0], o.deleteBtn[1],
            "Снимаю «" + got.describe() + "» («Удалить» — предмет уходит в инвентарь, не разбирается)");
    }

    private Act stSrcConfirm(GearScreenReader.Obs o) {
        String src = sources[pairIdx];
        String slot = HeroGearRotationPlan.SLOT_KEYS[slotIdx];
        if (o.dialogOpen || o.listOpen) {
            return stopInternal("окно не закрылось после «Удалить» — стоп");
        }
        String err = verifyCard(o, src, expected, new int[]{slotIdx, 1});
        if (err != null) return stopInternal("после снятия: " + err);
        HeroGearRotationPlan.Item now = readSlot(o, slot);
        if (now == null || !now.isEmpty()) {
            return stopInternal("слот «" + HeroGearRotationPlan.slotName(slot)
                + "» не стал пустым после «Удалить» — стоп");
        }
        HeroGearRotationPlan.Item before = slotState(src, slot, expected);
        setSlot(expected, src, slot, HeroGearRotationPlan.Item.emptySlot(slot));
        subStage = "src_done";
        journal(heroName(src), src, slot, "unequip",
            before != null ? before.describe() : "", "пусто", "", true,
            "«Удалить» подтверждён: слот пуст, вещь в инвентаре");
        return gotoHero(o, recipients[pairIdx], "dst_card");
    }

    private Act stDstCard(GearScreenReader.Obs o) {
        String dst = recipients[pairIdx];
        String slot = HeroGearRotationPlan.SLOT_KEYS[slotIdx];
        String err = verifyCard(o, dst, expected, null);
        if (err != null) return stopInternal("получатель: " + err);
        if (o.slotBoxes == null || o.slotBoxes[slotIdx] == null) {
            return stopInternal("бокс слота не найден на карточке получателя");
        }
        stage = "dst_open";
        float[] b = o.slotBoxes[slotIdx];
        return tapAct(0.5f * (b[0] + b[2]), 0.5f * (b[1] + b[3]),
            "Открываю слот «" + HeroGearRotationPlan.slotName(slot) + "» получателя");
    }

    private Act stDstOpen(GearScreenReader.Obs o) {
        String dst = recipients[pairIdx];
        String slot = HeroGearRotationPlan.SLOT_KEYS[slotIdx];
        HeroGearRotationPlan.Item displaced = slotState(dst, slot, expected);
        if (o.dialogOpen) {
            if (displaced == null || !displaced.isItem()) {
                return stopInternal("открыт диалог, а слот получателя ожидался пустым — стоп");
            }
            if (o.dialogEntry == null) {
                return stopInternal("вещь получателя в диалоге не подтверждена — стоп");
            }
            HeroGearRotationPlan.Item got = entryItem(o, slot);
            if (!displaced.featuresMatch(got)) {
                return stopInternal("в диалоге получателя «" + got.describe() + "», ожидалась вытесняемая «"
                    + displaced.describe() + "» — стоп");
            }
            stage = "dst_dialog";
            return stDstDialog(o);
        }
        if (o.listOpen) {
            if (displaced != null && displaced.isItem()) {
                return stopInternal("список открылся вместо диалога занятого слота — стоп");
            }
            stage = "dst_list";
            return stDstList(o);
        }
        return stopInternal("слот получателя не открылся (экран: " + o.scene + ")");
    }

    private Act stDstDialog(GearScreenReader.Obs o) {
        if (o.replaceBtn == null) return stopInternal("кнопка «Заменить» не найдена в диалоге");
        stage = "dst_list";
        return tapAct(o.replaceBtn[0], o.replaceBtn[1],
            "Открываю список замены («Заменить») — вытесняемая вещь сохранится в инвентаре");
    }

    private Act stDstList(GearScreenReader.Obs o) {
        String slot = HeroGearRotationPlan.SLOT_KEYS[slotIdx];
        HeroGearRotationPlan.Item srcItem = slotState(sources[pairIdx], slot, snapshot);
        if (srcItem == null || !srcItem.isItem()) {
            return stopInternal("нет исходной вещи для сверки списка");
        }
        HeroGearRotationPlan.Item displaced = displacedNow();
        String err = checkListContinuity(o, slot, displaced != null && displaced.isItem() ? displaced : null);
        if (err != null) return stopInternal(err);
        int match = -1, matches = 0;
        if (o.rows != null) {
            for (int i = 0; i < o.rows.length; i++) {
                GearScreenReader.Obs.Row r = o.rows[i];
                if (r.itemOk && r.item != null && r.item.featuresMatch(srcItem)) {
                    matches++;
                    match = i;
                }
            }
        }
        if (matches == 0) {
            return stopInternal("вещь «" + srcItem.describe() + "» не найдена среди прочитанных строк списка — стоп");
        }
        if (matches > 1) {
            return stopInternal("одинаковых строк с «" + srcItem.describe() + "»: " + matches
                + " — неоднозначно, не выбираю наугад");
        }
        stage = "dst_confirm";
        float[] btn = o.rows[match].btn;
        return tapAct(btn[0], btn[1], "Ставлю «" + srcItem.describe() + "» получателю (строка "
            + (match + 1) + ", единственное совпадение признаков)");
    }

    private Act stDstConfirm(GearScreenReader.Obs o) {
        String dst = recipients[pairIdx];
        String src = sources[pairIdx];
        String slot = HeroGearRotationPlan.SLOT_KEYS[slotIdx];
        if (o.listOpen || o.dialogOpen) {
            return stopInternal("замена не подтверждена — окно списка ещё открыто");
        }
        // Слот получателя уже содержит вещь источника — ровно то, что делает этот шаг (mode 2),
        // как src_confirm при снятии (mode 1); остальные три слота обязаны совпасть.
        String err = verifyCard(o, dst, expected, new int[]{slotIdx, 2});
        if (err != null) return stopInternal("после замены: " + err);
        HeroGearRotationPlan.Item now = readSlot(o, slot);
        HeroGearRotationPlan.Item want = slotState(src, slot, snapshot);
        if (now == null || !now.isItem() || want == null || !want.featuresMatch(now)) {
            return stopInternal("слот получателя не содержит перенесённую вещь (прочитано: "
                + (now != null ? now.describe() : "нет") + ") — стоп");
        }
        HeroGearRotationPlan.Item displaced = slotState(dst, slot, snapshot);
        setSlot(expected, dst, slot, now);
        journal(heroName(dst), dst, slot, "replace",
            displaced != null && displaced.isItem() ? displaced.describe() : "пусто",
            now.describe(), "", true,
            displaced != null && displaced.isItem()
                ? "вытесненная вещь сохранена в инвентаре игры" : "слот был пуст");
        subStage = "";
        advanceMove();
        stage = "main_begin";
        return stMainBegin(o);
    }

    // ------------------------------------------------------------------ возврат по базе

    private Act stRPreDone(GearScreenReader.Obs o) {
        // осмотр завершён; план возврата уже построен по ожидаемому состоянию (оно сверено с экраном)
        stage = "r_begin";
        return stRBegin(o);
    }

    private Act stRBegin(GearScreenReader.Obs o) {
        while (restoreIdx < restoreMoves.length()) {
            JSONObject mv = restoreMoves.optJSONObject(restoreIdx);
            if (mv == null) { restoreIdx++; continue; }
            if ("blocked".equals(mv.optString("action"))) {
                return stopInternal("план возврата: «" + mv.optString("hero_name") + "» · "
                    + mv.optString("slot_name") + " — " + mv.optString("reason"));
            }
            return gotoHero(o, mv.optString("hero"), "r_card");
        }
        // все перемещения выполнены — финальная сверка обоих пятёрок с записями базы
        preIdx = 0;
        return gotoHero(o, preOrder.get(0), "rfinal_card");
    }

    private Act stRCard(GearScreenReader.Obs o) {
        JSONObject mv = currentMove();
        if (mv == null) { stage = "r_begin"; return stRBegin(o); }
        String hero = mv.optString("hero");
        String slot = mv.optString("slot");
        String err = verifyCard(o, hero, expected, null);
        if (err != null) return stopInternal("возврат: " + err);
        HeroGearRotationPlan.Item cur = readSlot(o, slot);
        HeroGearRotationPlan.Item wantCur = slotState(hero, slot, expected);
        if (cur == null || wantCur == null || !cur.sameAs(wantCur)) {
            return stopInternal("слот «" + HeroGearRotationPlan.slotName(slot) + "» изменился после осмотра ("
                + (cur != null ? cur.describe() : "?") + " вместо "
                + (wantCur != null ? wantCur.describe() : "?") + ") — стоп без действий");
        }
        if (o.slotBoxes == null || o.slotBoxes[slotIndex(slot)] == null) {
            return stopInternal("бокс слота не найден на карточке");
        }
        stage = "r_open";
        float[] b = o.slotBoxes[slotIndex(slot)];
        String action = mv.optString("action");
        String verb = "unequip".equals(action) ? "снимаю лишнее"
            : ("equip".equals(action) ? "открываю пустой слот" : "открываю занятый слот для замены");
        return tapAct(0.5f * (b[0] + b[2]), 0.5f * (b[1] + b[3]),
            verb + " «" + HeroGearRotationPlan.slotName(slot) + "»");
    }

    private Act stROpen(GearScreenReader.Obs o) {
        JSONObject mv = currentMove();
        if (mv == null) { stage = "r_begin"; return stRBegin(o); }
        String action = mv.optString("action");
        if (o.dialogOpen) {
            stage = "r_dialog";
            return stRDialog(o);
        }
        if (o.listOpen) {
            if (!"equip".equals(action)) {
                return stopInternal("список открылся вместо диалога занятого слота — стоп");
            }
            stage = "r_list";
            return stRList(o);
        }
        return stopInternal("слот не открылся при возврате (экран: " + o.scene + ")");
    }

    private Act stRDialog(GearScreenReader.Obs o) {
        JSONObject mv = currentMove();
        if (mv == null) { stage = "r_begin"; return stRBegin(o); }
        String slot = mv.optString("slot");
        String action = mv.optString("action");
        HeroGearRotationPlan.Item wantCur = mv.optJSONObject("current") != null
            ? HeroGearRotationPlan.Item.fromJson(mv.optJSONObject("current")) : null;
        if (o.dialogEntry == null) return stopInternal("предмет в диалоге не подтверждён — стоп");
        HeroGearRotationPlan.Item got = entryItem(o, slot);
        if (wantCur == null || !wantCur.featuresMatch(got)) {
            return stopInternal("в диалоге «" + got.describe() + "», ожидалась «"
                + (wantCur != null ? wantCur.describe() : "?") + "» — стоп");
        }
        if ("unequip".equals(action)) {
            if (o.deleteBtn == null) return stopInternal("кнопка «Удалить» не найдена");
            stage = "r_confirm";
            return tapAct(o.deleteBtn[0], o.deleteBtn[1],
                "Снимаю лишнее «" + got.describe() + "» («Удалить»)");
        }
        if (o.replaceBtn == null) return stopInternal("кнопка «Заменить» не найдена");
        stage = "r_list";
        return tapAct(o.replaceBtn[0], o.replaceBtn[1],
            "Открываю список замены для возврата своей вещи");
    }

    private Act stRList(GearScreenReader.Obs o) {
        JSONObject mv = currentMove();
        if (mv == null) { stage = "r_begin"; return stRBegin(o); }
        String slot = mv.optString("slot");
        HeroGearRotationPlan.Item target = mv.optJSONObject("target") != null
            ? HeroGearRotationPlan.Item.fromJson(mv.optJSONObject("target")) : null;
        if (target == null) return stopInternal("в плане возврата нет целевой вещи");
        HeroGearRotationPlan.Item cur = mv.optJSONObject("current") != null
            ? HeroGearRotationPlan.Item.fromJson(mv.optJSONObject("current")) : null;
        String err = checkListContinuity(o, slot, cur != null && cur.isItem() ? cur : null);
        if (err != null) return stopInternal(err);
        int match = -1, matches = 0;
        if (o.rows != null) {
            for (int i = 0; i < o.rows.length; i++) {
                GearScreenReader.Obs.Row r = o.rows[i];
                if (r.itemOk && r.item != null && r.item.featuresMatch(target)) {
                    matches++;
                    match = i;
                }
            }
        }
        if (o.rows == null || o.rows.length == 0) return stopInternal("список замены не распознан — стоп");
        if (matches == 0) {
            return stopInternal("свою вещь «" + target.describe() + "» не нашёл в прочитанных строках — стоп");
        }
        if (matches > 1) {
            return stopInternal("строк с «" + target.describe() + "»: " + matches + " — неоднозначно");
        }
        stage = "r_confirm";
        float[] btn = o.rows[match].btn;
        return tapAct(btn[0], btn[1], "Возвращаю «" + target.describe() + "» (строка " + (match + 1) + ")");
    }

    private Act stRConfirm(GearScreenReader.Obs o) {
        JSONObject mv = currentMove();
        if (mv == null) { stage = "r_begin"; return stRBegin(o); }
        String hero = mv.optString("hero");
        String slot = mv.optString("slot");
        String action = mv.optString("action");
        if (o.listOpen || o.dialogOpen) {
            return stopInternal("действие возврата не подтверждено — окно ещё открыто");
        }
        // Сверка карточки после нашего действия: слот действия мог измениться ровно так,
        // как меняет его возврат (пусто для «Удалить», целевая вещь для надевания/замены) —
        // как src_confirm при переносе; прочие три слота обязаны совпасть с ожидаемым.
        int exMode = "unequip".equals(action) ? 1 : 3;
        String err = verifyCard(o, hero, expected,
            new int[]{HeroGearRotationPlan.slotIndex(slot), exMode});
        if (err != null) return stopInternal("после действия возврата: " + err);
        HeroGearRotationPlan.Item now = readSlot(o, slot);
        HeroGearRotationPlan.Item wantTarget = mv.optJSONObject("target") != null
            ? HeroGearRotationPlan.Item.fromJson(mv.optJSONObject("target"))
            : HeroGearRotationPlan.Item.emptySlot(slot);
        HeroGearRotationPlan.Item wantCur = mv.optJSONObject("current") != null
            ? HeroGearRotationPlan.Item.fromJson(mv.optJSONObject("current")) : null;
        if ("unequip".equals(action)) {
            if (now == null || !now.isEmpty()) {
                return stopInternal("слот не стал пустым после «Удалить» — стоп");
            }
        } else {
            if (now == null || !now.isItem() || !wantTarget.featuresMatch(now)) {
                return stopInternal("слот не содержит возвращаемую вещь (прочитано: "
                    + (now != null ? now.describe() : "нет") + ") — стоп");
            }
        }
        setSlot(expected, hero, slot, now);
        journal(heroName(hero), hero, slot, action,
            wantCur != null ? wantCur.describe() : "пусто", now.describe(), "", true,
            "действие возврата подтверждено кадром");
        restoreIdx++;
        stage = "r_begin";
        return stRBegin(o);
    }

    private Act stRFinalCard(GearScreenReader.Obs o) {
        String hero = preOrder.get(preIdx);
        String err = verifyCard(o, hero, snapshot, null);
        if (err != null) {
            return stopInternal("финальная сверка с записями базы не прошла: " + err);
        }
        preIdx++;
        if (preIdx < preOrder.size()) {
            return gotoHero(o, preOrder.get(preIdx), "rfinal_card");
        }
        host.phase(HeroGearRotationPlan.PH_RESTORED, HeroGearRotationPlan.OP_RESTORE, "");
        return Act.finish("Возврат завершён: все десять героев сверены с записями базы");
    }

    // ------------------------------------------------------------------ сверки

    /**
     * Проверка карточки: нужный экран и вкладка «Характеристики», имя И портрет героя,
     * все четыре слота как в ожидаемом состоянии. except = {slotIdx, mode}:
     * mode 1 — слот может быть пуст (наш «Удалить»), mode 2 — слот может быть уже перенесённой вещью.
     */
    private String verifyCard(GearScreenReader.Obs o, String hero, JSONObject state, int[] except) {
        if (o.scene == null || !o.scene.startsWith("HERO_CARD")) {
            return "ожидалась карточка героя, экран: " + o.scene;
        }
        if (!"HERO_CARD_STATS".equals(o.scene)) {
            return "карточка не на вкладке «Характеристики» (" + o.scene + ")";
        }
        int wantClass = classIdxOf(hero);
        if (wantClass <= 0) return "у героя «" + heroName(hero) + "» нет кода для поиска в списке";
        if (o.heroName == null || o.heroName.isEmpty()) return "имя героя не прочитано с карточки";
        if (!o.heroName.equals(heroName(hero))) {
            return "открыт другой герой: прочитано «" + o.heroName + "», ожидался «" + heroName(hero) + "»";
        }
        if (o.portraitClassIdx > 0 && o.portraitClassIdx != wantClass) {
            return "портрет не совпал с кодом " + hero;
        }
        if (!o.portraitOk) return "портрет героя не подтверждён моделью";
        if (o.slots == null) return "слоты карточки не прочитаны";
        for (int i = 0; i < 4; i++) {
            String slot = HeroGearRotationPlan.SLOT_KEYS[i];
            HeroGearRotationPlan.Item want = slotState(hero, slot, state);
            HeroGearRotationPlan.Item got = o.slots[i];
            if (want == null) return "нет ожидаемого состояния слота " + slot;
            if (except != null && except[0] == i) {
                if (except[1] == 1 && got != null && got.isEmpty()) continue;
                if (except[1] == 2) {
                    // допустимо ровно состояние результата нашего шага: вещь источника в слоте получателя
                    HeroGearRotationPlan.Item srcItem = pairIdx < sources.length
                        ? slotState(sources[pairIdx], slot, snapshot) : null;
                    if (got != null && got.isItem() && srcItem != null && got.featuresMatch(srcItem)) continue;
                }
                if (except[1] == 3) {
                    // возврат: слот может уже содержать целевую вещь текущего перемещения
                    JSONObject cm = currentMove();
                    HeroGearRotationPlan.Item tgt = cm != null && cm.optJSONObject("target") != null
                        ? HeroGearRotationPlan.Item.fromJson(cm.optJSONObject("target")) : null;
                    if (tgt != null && got != null && got.isItem() && got.featuresMatch(tgt)) continue;
                }
                // исключение не подошло — падаем в общую сверку ниже
            }
            if (got == null || !got.sameAs(want)) {
                return "слот «" + HeroGearRotationPlan.slotName(slot) + "»: на экране «"
                    + (got != null ? got.describe() : "не прочитан") + "», ожидалось «" + want.describe() + "»";
            }
        }
        return null;
    }

    /** Связность списка: текущий блок должен совпадать с вещью, из которой пришли; пустой слот — пусто. */
    private String checkListContinuity(GearScreenReader.Obs o, String slot,
                                       HeroGearRotationPlan.Item fromDialog) {
        if (!o.listOpen) return "не список замены (экран: " + o.scene + ")";
        if (o.rows == null || o.rows.length == 0) return "в списке нет прочитанных строк";
        if (o.listCurrentRead) {
            boolean currentIsItem = o.listCurrent != null && o.listCurrent.isItem();
            boolean fromIsItem = fromDialog != null && fromDialog.isItem();
            if (fromIsItem && !currentIsItem) {
                return "в списке текущий блок пуст, а вещь в диалоге была — не то окно";
            }
            if (fromIsItem && !fromDialog.featuresMatch(o.listCurrent)) {
                return "текущий блок списка «" + o.listCurrent.describe()
                    + "» не совпадает с вещью из диалога «" + fromDialog.describe() + "» — стоп";
            }
            if (!fromIsItem && currentIsItem) {
                return "слот был пустым, а текущий блок списка показывает «"
                    + o.listCurrent.describe() + "» — не то окно";
            }
        } else if (fromDialog != null && fromDialog.isItem()) {
            return "текущий блок списка не прочитан — связность с диалогом не подтверждена";
        }
        return null;
    }

    // ------------------------------------------------------------------ утилиты

    private HeroGearRotationPlan.Item entryItem(GearScreenReader.Obs o, String slot) {
        EquipmentTable.EquipEntry e = o.dialogEntry;
        return HeroGearRotationPlan.fromScreen(slot, e.rarity, e.level, e.stars, e.stage,
            e.bm, e.itemNameRu);
    }

    /** Полное перемещение завершено — впереди следующий слот/пара. */
    private void advanceMove() {
        slotIdx++;
        if (slotIdx >= HeroGearRotationPlan.SLOT_KEYS.length) {
            slotIdx = 0;
            pairIdx++;
        }
        subStage = "";
    }

    /** Прогресс для сохранения (ScriptRunner опрашивает после каждого действия). */
    JSONObject progressJson() {
        try {
            JSONObject p = new JSONObject();
            p.put("pair", pairIdx);
            p.put("slot", slotIdx);
            p.put("move", restoreIdx);
            p.put("sub", subStage);
            return p;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    JSONObject expectedJson() { return expected; }

    private JSONObject currentMove() {
        return restoreMoves.length() > restoreIdx ? restoreMoves.optJSONObject(restoreIdx) : null;
    }

    private HeroGearRotationPlan.Item slotState(String hero, String slot, JSONObject state) {
        if (state == null || hero == null) return null;
        JSONObject h = state.optJSONObject(hero);
        if (h == null) return null;
        return HeroGearRotationPlan.HeroState.fromJson(hero, h).slot(slot);
    }

    private HeroGearRotationPlan.Item displacedNow() {
        if (pairIdx >= pairCount) return null;
        return slotState(recipients[pairIdx], HeroGearRotationPlan.SLOT_KEYS[slotIdx], snapshot);
    }

    private HeroGearRotationPlan.Item readSlot(GearScreenReader.Obs o, String slot) {
        int i = HeroGearRotationPlan.slotIndex(slot);
        return i >= 0 && o.slots != null && i < o.slots.length ? o.slots[i] : null;
    }

    private void setSlot(JSONObject state, String hero, String slot, HeroGearRotationPlan.Item item) {
        try {
            JSONObject h = state.optJSONObject(hero);
            if (h == null) return;
            HeroGearRotationPlan.HeroState hs = HeroGearRotationPlan.HeroState.fromJson(hero, h);
            HeroGearRotationPlan.Item[] slots = hs.slots.clone();
            slots[HeroGearRotationPlan.slotIndex(slot)] = item;
            state.put(hero, new HeroGearRotationPlan.HeroState(hero, hs.name, slots).toJson());
        } catch (Exception ignored) {}
    }

    private String heroName(String key) {
        JSONObject h = snapshot != null ? snapshot.optJSONObject(key) : null;
        String n = h != null ? h.optString("name", "") : "";
        return n.isEmpty() ? key : n;
    }

    private int classIdxOf(String key) {
        if (key == null || key.length() < 3 || key.charAt(0) != 'H') return -1;
        try {
            int v = Integer.parseInt(key.substring(1));
            return v >= 1 && v <= 31 ? v : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private int slotIndex(String slot) {
        int i = HeroGearRotationPlan.slotIndex(slot);
        return i >= 0 ? i : 0;
    }

    private String gridSig(GearScreenReader.Obs o) {
        if (o.grid == null || o.grid.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (HeroIdCnn.GridDetection d : o.grid) {
            sb.append(d.match.classIdx).append(':')
              .append(Math.round(d.tapY * 100f)).append(';');
        }
        return sb.toString();
    }

    /** Поиск целевого героя в сетке: единственное уверенное совпадение класса. */
    private HeroIdCnn.GridDetection findHero(GearScreenReader.Obs o, String hero) {
        int want = classIdxOf(hero);
        if (o.grid == null || want <= 0) return null;
        HeroIdCnn.GridDetection best = null;
        int ambiguous = 0;
        for (HeroIdCnn.GridDetection d : o.grid) {
            if (d.match == null || d.match.classIdx != want) continue;
            if (d.match.confidence < 0.78f) continue;
            if (best == null) {
                best = d;
            } else {
                float boxH = d.y1 - d.y0;
                boolean sameCell = d.col == best.col
                    && Math.abs(d.tapY - best.tapY) < 0.8f * Math.max(boxH, 0.01f);
                if (!sameCell) ambiguous++;
            }
        }
        if (ambiguous > 0) {
            o.note = "ambiguous";
            return null;
        }
        return best;
    }

    private void journal(String heroName, String hero, String slot, String action,
                         String before, String after, String frame, boolean ok, String note) {
        try {
            host.journal(HeroGearRotationPlan.journalEntry(hero, heroName, slot, action,
                before, after, frame, ok, note));
        } catch (Throwable ignored) {}
    }

    private Act tapAct(float x, float y, String why) {
        gestures++;
        if (gestures > MAX_GESTURES) {
            return stopInternal("достигнут лимит жестов (" + MAX_GESTURES + ")");
        }
        if (x <= 0.02f || x >= 0.98f || y <= 0.02f || y >= 0.98f) {
            return stopInternal(String.format(Locale.ROOT,
                "координата вне безопасной зоны: %.3f,%.3f", x, y));
        }
        return Act.tap(x, y, why);
    }

    private Act swipeAct(float x0, float y0, float x1, float y1, String why) {
        gestures++;
        if (gestures > MAX_GESTURES) return stopInternal("достигнут лимит жестов");
        return Act.swipe(x0, y0, x1, y1, why);
    }

    private Act stopInternal(String reason) {
        stopped = true;
        stopReason = reason;
        host.phase(HeroGearRotationPlan.PH_STOPPED, startedOp, reason);
        host.note("СТОП: " + reason);
        return Act.stop(reason);
    }
}
