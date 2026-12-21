package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Исполнитель декларативных скриптов {@link HelperScript} (запрос 14.12: обход города).
 *
 * Принципы как у нейрообхода: перед каждым жестом — служба включена, захват готов, нет записи видео,
 * на переднем плане игра; кадр снимается со скрытым окном Помощника; на время касания окно пропускает
 * пальцы. Сцена определяется по главному HUD (кнопка «Герой» + иконка назначения). Если после перехода
 * экран не тот, что ожидает скрипт, — диагностический снимок и стоп, а не «жму дальше вслепую».
 */
final class ScriptRunner {
    interface Callback {
        boolean onOverlayHide(Object owner);
        void onOverlayRestore(Object owner);
        void onStatusChanged(String status);
        void onFinished(boolean clean, String message, int shots);
    }

    private static final long HIDE_DELAY_MS = 240L;
    private static final long RUN_TIMEOUT_MS = 20L * 60 * 1000;
    private static final long SCENE_TAP_SETTLE_MS = 2600L, BACK_SETTLE_MS = 1600L;
    private static final int MAX_BACKS = 4;

    private final Context ctx;
    private final Callback cb;
    private final HelperScript script;
    /** Пул скриптов для шага run (набор): по id берётся подскрипт. Загружаются раз в start(). */
    private java.util.List<HelperScript> pool;
    private static boolean containsId(java.util.List<HelperScript> l, String id) { for (HelperScript s : l) if (s.id.equals(id)) return true; return false; }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WindowManager wm;
    private HandlerThread workerThread;
    private Handler worker;

    private volatile boolean stopped;
    private boolean finishing;
    private int stepIndex = -1, shots, pendingSaves, saveFailures, gestures, backs, probes, tickerWaits;
    /** Стек шага run: {HelperScript, stepIndex} — вложенные наборы. Пуст — текущий скрипт — корень. */
    private final java.util.Deque<Object[]> runStack = new java.util.ArrayDeque<>();
    /** Текущий скрипт выполнения (корень или подскрипт из шага run). */
    private HelperScript cur;
    /** Бегущая строка поверх города (отчёт 1.0.70): ждать её ухода, а не «Назад» — до 12 × 2,5 с на запуск. */
    private static final int TICKER_WAITS = 12; private static final long TICKER_WAIT_MS = 2500L;
    private String expectScene = "";
    private String status = "Запуск…";
    private long startedAt;
    private final StringBuilder log = new StringBuilder();
    /** Простой отчёт по шагам для игрока (17.12): что увидел, что нажал и зачем, снимок шага — один файл HTML. */
    private StepJournal journal;

    ScriptRunner(Context ctx, HelperScript script, Callback cb) {
        this.ctx = ctx.getApplicationContext();
        this.cb = cb;
        this.script = script;
        this.wm = (WindowManager) this.ctx.getSystemService(Context.WINDOW_SERVICE);
    }

    String status() { return status; }
    boolean running() { return !stopped; }
    String title() { return script.title; }

    boolean start() {
        workerThread = new HandlerThread("helper-script-worker");
        workerThread.start();
        worker = new Handler(workerThread.getLooper());
        startedAt = System.currentTimeMillis();
        journal = new StepJournal(script.title, startedAt);
        note("start " + script.id + " v" + script.version + " (" + script.source + ")");
        // Пул скриптов для шага run (наборы): подскрипты обхода города + другие доступные скрипты + наборы игрока.
        try {
            List<HelperScript> all = new ArrayList<>(RemoteScripts.available(ctx));
            for (HelperScript s : ScriptSets.load(ctx)) if (!containsId(all, s.id)) all.add(s);
            pool = all;
        } catch (RuntimeException ignored) { pool = null; }
        cur = script;
        setStatus("Запуск: " + script.title);
        if (!main.postDelayed(this::nextStep, 600)) { stop(false, "Не удалось запланировать скрипт"); return false; }
        return true;
    }

    /** Максимальная глубина вложенности шага run: защита от циклов наборов. */
    static final int MAX_RUN_DEPTH = 8;

    void stopByUser() { stop(false, "Скрипт остановлен тобой"); }

    // ---------- шаги ----------

    private void nextStep() {
        if (stopped) return;
        if (System.currentTimeMillis() - startedAt > RUN_TIMEOUT_MS) { stop(false, "Скрипт идёт дольше 20 минут — остановлен"); return; }
        // Цикл: шаг++ → если конец текущего (под)скрипта — поднять вложенный набор (пропустить его шаг run) или закончить корень.
        while (true) {
            stepIndex++;
            if (stepIndex >= cur.steps.length()) {
                if (!runStack.isEmpty()) { Object[] top = runStack.pop(); cur = (HelperScript) top[0]; stepIndex = (int) top[1]; continue; }
                stop(true, "«" + script.title + "» выполнен"); return;
            }
            break;
        }
        final JSONObject st = cur.steps.optJSONObject(stepIndex);
        String op = st.optString("op");
        switch (op) {
            case "scene": sceneStep(st, 0); break;
            case "wait": after(st.optLong("ms", 0)); break;
            case "tap": {
                float[] px = frac(st.optDouble("x"), st.optDouble("y"));
                touch(px[0], px[1], px[0], px[1], 60, 0, () -> after(st.optLong("wait", 1200)));
                break;
            }
            case "swipe": {
                float[] a = frac(st.optDouble("x0"), st.optDouble("y0")), b = frac(st.optDouble("x1"), st.optDouble("y1"));
                touch(a[0], a[1], b[0], b[1], st.optLong("ms", 600), st.optLong("hold", 0), () -> after(st.optLong("wait", 1000)));
                break;
            }
            case "back":
                back(() -> after(st.optLong("wait", BACK_SETTLE_MS)));
                break;
            case "pinch": pinchStep(st, 0, null); break;
            case "shot":
                setStatus("Снимок " + st.optString("key"));
                frame(bm -> analyze(bm, a -> {
                    if (!sceneAllowed(a, bm, st.optString("key"))) return;
                    save(bm, st.optString("key"));
                    bm.recycle();
                    after(st.optLong("wait", 300));
                }));
                break;
            case "sweep": new Sweep(st).begin(); break;
            case "probe": new Probe(st, ++probes).begin(); break;
            case "profile": new Profile(st).begin(); break;
            case "visit": new Visit(st).begin(); break;
            case "run": runStep(st); break;
            case "gear_transfer": gearStep(st, false); break;
            case "gear_restore": gearStep(st, true); break;
            default: stop(false, "Неизвестный шаг «" + op + "»"); // parse() already refuses these
        }
    }

    /** Шаг run (схема 6): взять скрипт из пула по id и выполнять его; по окончанию — следующий шаг набора. */
    private void runStep(JSONObject st) {
        String rid = st.optString("id", "");
        if (runStack.size() >= MAX_RUN_DEPTH) { stop(false, "Глубина вложенности наборов больше " + MAX_RUN_DEPTH + " — остановлено"); return; }
        HelperScript sub = null;
        if (pool != null) for (HelperScript h : pool) if (h.id.equals(rid)) { sub = h; break; }
        if (sub == null) { stop(false, "Набор: скрипт «" + rid + "» не найден среди доступных"); return; }
        note("run → " + sub.id + " v" + sub.version);
        setStatus("Набор: «" + sub.title + "»");
        runPairsJson = st.optJSONObject("pairs");
        runStack.push(new Object[]{cur, stepIndex});
        cur = sub;
        stepIndex = -1;
        after(st.optLong("wait", 400));
    }

    // ---------- переодевание героев (19.12): отдельный исполнитель, свои кадры и сверки ----------

    private GearRotationExecutor gearExec;
    private JSONObject gearStepJson;
    private JSONObject runPairsJson; // пары шага run, ведущего в переодевание (читает gearStep)
    private SceneUiCnn gearSceneCnn;
    private HeroIdCnn gearHeroCnn;
    private RuTextOcrCnn gearOcr;

    /**
     * Состояние для шага набора с замороженными парами: валидация пар, снимок с ТЕКУЩЕЙ базы,
     * fresh «готово». Незавершённый прошлый перенос (phase=transferred) уезжает в pendingRestore
     * группой отмены — «Вернуть» в конце набора вернёт все переносы (последний первым).
     * Черновик карточки (draft) сохраняем: после набора карточка показывает свои пары.
     */
    private String inlinePairsState(JSONObject st, JSONObject old) {
        try {
            JSONObject pairs = st.optJSONObject("pairs");
            if (pairs == null) return "у шага «Перенести экипировку» не запомнились пары — удали шаг и добавь заново";
            JSONObject cfg = new JSONObject();
            cfg.put("sources", pairs.getJSONArray("sources"));
            cfg.put("recipients", pairs.getJSONArray("recipients"));
            JSONObject heroesUi = ProfileDb.get(ctx).verifiedHeroesUiJson();
            String bad = HeroGearRotationPlan.validateConfig(cfg, heroesUi);
            if (bad != null) return "пары шага: " + bad;
            JSONObject snap;
            try {
                snap = HeroGearRotationPlan.buildSnapshot(cfg, heroesUi);
            } catch (IllegalArgumentException e) {
                return "пары шага: " + e.getMessage();
            }
            JSONObject fresh = HeroGearRotationPlan.newState(cfg, snap);
            if (old != null) {
                if (old.optJSONObject("draft") != null) {
                    fresh.put("draft", old.optJSONObject("draft"));
                } else if (old.optJSONObject("config") != null) {
                    JSONObject dr = new JSONObject();
                    dr.put("config", old.optJSONObject("config"));
                    dr.put("snapshot", old.optJSONObject("snapshot"));
                    fresh.put("draft", dr);
                }
                if (HeroGearRotationPlan.PH_TRANSFERRED.equals(old.optString("phase"))) {
                    JSONArray pend = new JSONArray();
                    JSONArray prev = old.optJSONArray("pendingRestore");
                    if (prev != null) for (int i = 0; i < prev.length(); i++) pend.put(prev.get(i));
                    pend.put(HeroGearRotationPlan.restorePlan(
                        old.optJSONObject("snapshot"), old.optJSONObject("expected")));
                    fresh.put("pendingRestore", pend);
                }
            }
            if (!GearRotationStore.save(ctx, fresh)) {
                return "не удалось сохранить состояние шага в хранилище Помощника";
            }
            return null;
        } catch (Exception e) {
            return "пары шага не разобраны: " + e;
        }
    }

    /**
     * Шаг gear_transfer / gear_restore: проверка настроек, состояния и актуальности снимка по базе,
     * затем цикл «кадр → чтение → одно действие» через {@link GearRotationExecutor}. Ни одного
     * собственного нажатия: только guarded-путь touch/back и подтверждение каждого результата.
     */
    private void gearStep(final JSONObject st, final boolean restore) {
        gearStepJson = st;
        JSONObject state = GearRotationStore.load(ctx);
        // Шаг набора со своими парами (заморожены в редакторе набора): свежее состояние по ним.
        // Пары лежат либо на самом шаге переодевания, либо на шаге run, который его вызвал.
        JSONObject pairsStep = st.has("pairs") ? st : (restore ? null : runPairsJson);
        if (!restore && pairsStep != null) {
            runPairsJson = null;
            String inlineErr = inlinePairsState(pairsStep, state);
            if (inlineErr != null) { stop(false, inlineErr); return; }
            state = GearRotationStore.load(ctx);
        }
        if (state == null) {
            stop(false, "Настройки переодевания не сохранены: открой Помощник, выбери пять источников и пять получателей");
            return;
        }
        String phase = state.optString("phase", "");
        String op = state.optString("op", "");
        // Прошлый прогон умер на середине: помечаем прерванным — автомат возобновится только после
        // нового осмотра всех десяти героев (правило «после прерывания нет авто-продолжения»).
        if ("transferring".equals(phase) || "restoring".equals(phase)) {
            try {
                state.put("phase", HeroGearRotationPlan.PH_STOPPED);
                state.put("op", "transferring".equals(phase)
                    ? HeroGearRotationPlan.OP_TRANSFER : HeroGearRotationPlan.OP_RESTORE);
                state.put("reason", "прошлый прогон прерван — нужен новый осмотр и подтверждение");
                state.put("updated", System.currentTimeMillis());
                GearRotationStore.save(ctx, state);
            } catch (Exception ignored) {}
            phase = state.optString("phase", "");
            op = state.optString("op", "");
        }
        String block = restore
            ? HeroGearRotationPlan.restoreBlocked(phase, op)
            : HeroGearRotationPlan.transferBlocked(phase, op);
        if (block != null) { stop(false, block); return; }
        // Свежий запуск (готово/возвращено): ожидаемое состояние = снимок, прогресс с нуля.
        if (HeroGearRotationPlan.PH_READY.equals(phase) || HeroGearRotationPlan.PH_RESTORED.equals(phase)) {
            try {
                JSONObject snapForExp = state.optJSONObject("snapshot");
                state.put("expected", snapForExp != null ? new JSONObject(snapForExp.toString()) : null);
                JSONObject pr = new JSONObject();
                pr.put("pair", 0); pr.put("slot", 0); pr.put("move", 0); pr.put("sub", "");
                state.put("progress", pr);
                GearRotationStore.save(ctx, state);
            } catch (Exception ignored) {}
        }
        JSONObject heroesUi;
        try {
            heroesUi = ProfileDb.get(ctx).verifiedHeroesUiJson();
        } catch (Exception e) {
            stop(false, "База героев недоступна: " + e);
            return;
        }
        String stale = HeroGearRotationPlan.staleness(state.optJSONObject("snapshot"), heroesUi);
        if (stale != null) {
            stop(false, stale + " — пересохрани настройки переодевания в Помощнике");
            return;
        }
        try {
            gearSceneCnn = SceneUiCnn.get(ctx);
            gearHeroCnn = HeroIdCnn.get(ctx);
            gearOcr = RuTextOcrCnn.get(ctx);
        } catch (Exception e) {
            stop(false, "Модели распознавания недоступны: " + e);
            return;
        }
        gearExec = new GearRotationExecutor(gearHost(), restore, state);
        setStatus(restore
            ? "Возврат по базе: предварительный осмотр десяти героев"
            : "Перенос экипировки: предварительный осмотр десяти героев");
        gearTick();
    }

    private GearRotationExecutor.Host gearHost() {
        return new GearRotationExecutor.Host() {
            @Override public void journal(JSONObject entry) {
                GearRotationStore.appendJournal(ctx, entry);
            }
            @Override public void phase(String phase, String op, String reason) {
                GearRotationStore.update(ctx, phase, op, reason);
            }
            @Override public void note(String s) {
                ScriptRunner.this.note(s);
            }
        };
    }

    /** Кадр → чтение в рабочем потоке → решение автомата в главном → одно действие. */
    private void gearTick() {
        if (stopped || gearExec == null) return;
        frame(bm -> {
            final Bitmap frame = bm;
            Handler w = worker;
            if (w == null) { bm.recycle(); stop(false, "Рабочий поток скрипта недоступен"); return; }
            w.post(() -> {
                final GearScreenReader.Obs obs = readGearFrame(frame);
                main.post(() -> {
                    if (stopped || gearExec == null) return;
                    GearRotationExecutor.Act act = gearExec.onObs(obs);
                    persistGear();
                    gearApply(act);
                });
            });
        });
    }

    private void gearApply(GearRotationExecutor.Act act) {
        if (act == null) { stop(false, "Пустое действие автомата переодевания"); return; }
        switch (act.kind) {
            case GearRotationExecutor.Act.TAP:
                setStatus(act.why);
                touch(act.x, act.y, act.x, act.y, 60, 0, () -> post(this::gearTick, 900));
                break;
            case GearRotationExecutor.Act.SWIPE:
                setStatus(act.why);
                touch(act.x, act.y, act.x2, act.y2, 600, 0, () -> post(this::gearTick, 1100));
                break;
            case GearRotationExecutor.Act.BACK:
                setStatus(act.why);
                back(() -> post(this::gearTick, BACK_SETTLE_MS));
                break;
            case GearRotationExecutor.Act.FINISH:
                note(act.why);
                persistGear();
                gearExec = null;
                after(gearStepJson != null ? gearStepJson.optLong("wait", 800) : 800);
                break;
            default: // STOP и всё прочее: состояние сохранено, без повторов
                persistGear();
                gearExec = null;
                stop(false, act.why);
                break;
        }
    }

    /** Чтение кадра в рабочем потоке (кадр всегда перерабатывается); сбой чтения — пустое наблюдение. */
    private GearScreenReader.Obs readGearFrame(Bitmap frame) {
        GearScreenReader.Obs obs;
        try {
            obs = GearScreenReader.read(frame, gearSceneCnn, gearHeroCnn, gearOcr,
                gearExec != null ? gearExec.slotHint() : null, true, true);
        } catch (Throwable e) {
            obs = new GearScreenReader.Obs();
            obs.note = "чтение кадра: " + e;
        }
        frame.recycle();
        return obs;
    }

    /** Ожидаемое состояние и прогресс — после каждого решения автомата (снимок потери — не страшен). */
    private void persistGear() {
        if (gearExec == null) return;
        try {
            JSONObject st = GearRotationStore.load(ctx);
            if (st == null) return;
            st.put("expected", gearExec.expectedJson());
            st.put("progress", gearExec.progressJson());
            st.put("updated", System.currentTimeMillis());
            GearRotationStore.save(ctx, st);
        } catch (Exception ignored) {}
    }

    private void after(long waitMs) { post(this::nextStep, Math.max(0, waitMs)); }

    /** Сам понимает, где он: город / карта мира / окно поверх. Переходит кнопкой назначения или «Назад». */
    private void sceneStep(final JSONObject st, final int attempt) {
        final String want = st.optString("want");
        final int tries = st.optInt("tries", 5);
        setStatus("Где я? " + sceneName(want) + " · попытка " + (attempt + 1));
        frame(bm -> analyze(bm, false, true, a -> {
            note("scene#" + attempt + "=" + a.scene);
            if (want.equals(a.scene)) {
                bm.recycle();
                expectScene = want;
                after(st.optLong("wait", 500));
                return;
            }
            if (attempt + 1 >= tries) {
                save(bm, cur.id + "_scene_fail");
                bm.recycle();
                stop(false, "Не удалось перейти: " + sceneName(want) + " (вижу: " + sceneName(a.scene) + ")");
                return;
            }
            if (a.exitDialog) note("exit dialog → «Назад» (= «Отмена»)");
            boolean onMainHud = "CITY".equals(a.scene) || "WORLD_MAP".equals(a.scene);
            if (onMainHud && a.destination != null) {
                float fx = a.destination[0] / bm.getWidth(), fy = a.destination[1] / bm.getHeight();
                bm.recycle();
                float[] px = frac(fx, fy);
                setStatus("Перехожу: " + sceneName(want));
                touch(px[0], px[1], px[0], px[1], 60, 0, () -> post(() -> sceneStep(st, attempt + 1), SCENE_TAP_SETTLE_MS));
            } else if (!a.exitDialog && (a.cross != null || a.arrow != null || (a.ring && a.emptySpot != null))) {
                // 15.12: окно — крестиком или стрелкой «←», кольцо здания — пустым местом; «Назад» здесь вызвал бы «Выйти из игры?»
                float fx = a.cross != null ? a.cross[0] / a.w : a.arrow != null ? a.arrow[0] / a.w : a.emptySpot[0];
                float fy = a.cross != null ? a.cross[1] / a.h : a.arrow != null ? a.arrow[1] / a.h : a.emptySpot[1];
                note(a.cross != null ? "scene: cross" : a.arrow != null ? "scene: arrow" : "scene: ring → empty");
                bm.recycle();
                if (++backs > MAX_BACKS) { stop(false, "Не узнаю экран после нескольких закрытий — остановлено"); return; }
                setStatus(a.cross != null ? "Закрываю окно крестиком" : a.arrow != null ? "Закрываю окно стрелкой «←»" : "Закрываю кольцо здания");
                float[] px = frac(fx, fy);
                touch(px[0], px[1], px[0], px[1], 60, 0, () -> post(() -> sceneStep(st, attempt + 1), BACK_SETTLE_MS));
            } else if (!a.exitDialog && a.ticker && a.avatarTop >= 0 && tickerWaits < TICKER_WAITS) {
                // отчёт 1.0.70: город под бегущей строкой — «Назад» здесь открыл бы «Выйти из игры?»
                bm.recycle(); tickerWaits++;
                note("scene: ticker → wait");
                setStatus("Жду, пока пройдёт бегущая строка");
                post(() -> sceneStep(st, attempt), TICKER_WAIT_MS);
            } else {
                bm.recycle();
                if (++backs > MAX_BACKS) { stop(false, "Не узнаю экран после нескольких «Назад» — остановлено"); return; }
                setStatus("Закрываю окно («Назад»)");
                back(() -> post(() -> sceneStep(st, attempt + 1), BACK_SETTLE_MS));
            }
        }));
    }

    /** Щипок; until_static — повторять, пока карта ещё меняется (упор масштаба). */
    private void pinchStep(final JSONObject st, final int done, final int[] prev) {
        if (stopped) return;
        final boolean untilStatic = st.optBoolean("until_static", false);
        final int times = st.optInt("times", 4);
        final String zoom = st.optString("zoom");
        if (untilStatic && prev == null) { // baseline before the first pinch
            frame(bm -> analyze(bm, a -> { boolean ok = sceneAllowed(a, bm, cur.id + "_pinch"); bm.recycle(); if (ok) pinchStep(st, done, a.grid); }));
            return;
        }
        if (done >= times) { note("pinch=" + done + " (limit)"); after(st.optLong("wait", 600)); return; }
        setStatus((("out".equals(zoom)) ? "Отдаляю" : "Приближаю") + " · " + (done + 1) + "/" + times);
        DisplayMetrics dm = metrics();
        boolean out = "out".equals(zoom);
        float[][] s = HelperScript.pinchStrokes(dm.widthPixels, dm.heightPixels,
            st.optDouble("span_from", out ? 0.34 : 0.06), st.optDouble("span_to", out ? 0.06 : 0.34));
        pinchGesture(s, st.optLong("ms", 700), () -> post(() -> {
            if (!untilStatic) { pinchStep(st, done + 1, null); return; }
            frame(bm -> analyze(bm, a -> {
                boolean ok = sceneAllowed(a, bm, cur.id + "_pinch");
                bm.recycle();
                if (!ok) return;
                double d = HelperScript.gridDiff(prev, a.grid);
                note("pinch" + (done + 1) + "=" + Math.round(d));
                if (d < st.optDouble("static_diff", 4)) { after(200); return; } // scale limit reached
                pinchStep(st, done + 1, a.grid);
            }));
        }, st.optLong("wait", 800)));
    }

    /**
     * Обход змейкой: в угол (вверх-влево) до упора, затем ряды вправо/влево со снимком каждой клетки,
     * между рядами — вниз. until_edge: край ряда/низ города определяется тем, что картинка не сдвинулась.
     */
    private final class Sweep {
        final JSONObject st; final String key; final int rows, corner; final boolean untilEdge, saveEdges;
        final double stepX, stepY, edge, edgeMedian; final long ms, hold, wait;
        int cols;
        int row, col, moved, cornerDone, dir = 1; int[] last;
        Sweep(JSONObject st) {
            this.st = st; key = st.optString("key"); cols = st.optInt("cols", 4); rows = st.optInt("rows", 4);
            corner = st.optInt("corner_swipes", 6); untilEdge = st.optBoolean("until_edge", true); saveEdges = st.optBoolean("save_edges", false);
            stepX = st.optDouble("step_x", 0.5); stepY = st.optDouble("step_y", 0.35); edge = st.optDouble("edge_diff", 7);
            edgeMedian = st.optDouble("edge_median", 2.5);
            ms = st.optLong("ms", 900); hold = st.optLong("hold", 120); wait = st.optLong("wait", 1000);
        }
        void begin() {
            if (st.optBoolean("cols_aspect", false)) {
                DisplayMetrics dm = metrics();
                cols = HelperScript.sweepCols(cols, dm.widthPixels, dm.heightPixels);
                note("cols=" + cols);
            }
            frame(bm -> analyze(bm, a -> {
                boolean ok = sceneAllowed(a, bm, key + "_start"); bm.recycle(); if (!ok) return;
                last = a.grid;
                cornerMove();
            }));
        }
        private void cornerMove() {
            if (cornerDone >= corner) { firstCell(); return; }
            setStatus("В угол города · " + (cornerDone + 1) + "/" + corner);
            move("up_left", (bm, a, d) -> {
                note("corner" + (cornerDone + 1) + "=" + Math.round(d));
                bm.recycle();
                cornerDone++;
                boolean stuck = !HelperScript.cameraMoved(last, a.grid, edge, edgeMedian);
                last = a.grid;
                if (stuck) cornerDone = corner;
                cornerMove();
            });
        }
        private void firstCell() {
            frame(bm -> analyze(bm, a -> {
                if (!sceneAllowed(a, bm, key + "_cell")) return;
                last = a.grid;
                save(bm, HelperScript.cellKey(key, row, col, 0, null)); bm.recycle();
                nextMove();
            }));
        }
        private void nextMove() {
            if (stopped) return;
            if (moved < cols - 1) {
                final String d = dir > 0 ? "right" : "left";
                setStatus("Город: ряд " + (row + 1) + ", клетка " + (col + 1 + dir) + " · снимков " + shots);
                move(d, (bm, a, diff) -> {
                    if (untilEdge && !HelperScript.cameraMoved(last, a.grid, edge, edgeMedian)) {
                        note("edge r" + (row + 1) + " " + d + "=" + Math.round(diff));
                        if (saveEdges) save(bm, HelperScript.cellKey(key, row, col + dir, diff, "_edge"));
                        bm.recycle();
                        last = a.grid;
                        rowDown();
                        return;
                    }
                    col += dir; moved++;
                    save(bm, HelperScript.cellKey(key, row, col, diff, null)); bm.recycle();
                    last = a.grid;
                    nextMove();
                });
                return;
            }
            rowDown();
        }
        private void rowDown() {
            if (row + 1 >= rows) { note("rows limit"); after(wait); return; }
            setStatus("Город: следующий ряд " + (row + 2) + " · снимков " + shots);
            move("down", (bm, a, diff) -> {
                if (untilEdge && !HelperScript.cameraMoved(last, a.grid, edge, edgeMedian)) {
                    note("bottom r" + (row + 1) + "=" + Math.round(diff));
                    if (saveEdges) save(bm, HelperScript.cellKey(key, row + 1, col, diff, "_edge"));
                    bm.recycle();
                    after(wait);
                    return;
                }
                row++; moved = 0; dir = -dir;
                save(bm, HelperScript.cellKey(key, row, col, diff, null)); bm.recycle();
                last = a.grid;
                nextMove();
            });
        }
        /** Проведение → пауза → кадр → проверка сцены → разница с предыдущим кадром. */
        private void move(String dir, MoveDone done) {
            DisplayMetrics dm = metrics();
            float[] g = HelperScript.viewDrag(dir, dm.widthPixels, dm.heightPixels, stepX, stepY);
            touch(g[0], g[1], g[2], g[3], ms, hold, () -> post(() -> frame(bm -> analyze(bm, a -> {
                if (!sceneAllowed(a, bm, key + "_lost")) return;
                done.moved(bm, a, HelperScript.gridDiff(last, a.grid));
            })), wait));
        }
    }
    private interface MoveDone { void moved(Bitmap bm, Analysis a, double diff); }

    /**
     * Разведка зданий (14.12): на текущем виде города находит подписи зданий ({@link BuildingPlates}) и по очереди
     * нажимает на корпус над подписью, снимает то, что открылось (кольцо кнопок или окно), и закрывает.
     * Нажимает ТОЛЬКО по зданиям и по пустому снегу: никаких кнопок кольца и окон (правило игрока: ни «Улучшить»,
     * ни «Ускорить», ни «Помощь», ни «Получить»). Здания со значком над крышей (сбор, бой, помощь) пропускаются.
     *
     * 15.12 (запуск на телефоне): нажатие на Мастерскую противоядий с готовым сбором СОБРАЛО ресурс (значок сбора —
     * белый кружок, не яркий — пропуск по значку его не видит). Теперь тип здания по подписи и картинке даёт
     * {@link BuildingId}: производственные здания (ферма, лесопилка, мастерская противоядий, железный рудник, цветник)
     * и ворота отрядов не нажимаются вовсе — их уровень виден на значке без нажатия. Нажатие на здание (Статуя
     * лорда) приближает камеру к нему и открывает кольцо; «Назад» кольцо НЕ закрывает, а открывает «Выйти из игры?».
     * Игрок: кольцо закрывать нажатием на пустое место; «Выйти из игры?» не вызывать (15.12). Что открылось, узнаётся
     * по кадру ({@link #decide}): окно — белый крестик ({@link HelperScript#closeCross}) или стрелка «←»
     * ({@link HelperScript#backArrow}), кольцо — синие круглые кнопки при скрытом интерфейсе
     * ({@link HelperScript#ringButtons}) → нажатие на ровный снег вдали от центра ({@link HelperScript#emptySpot}).
     * «Назад» — только если игра сама показала «Выйти из игры?» (= «Отмена»). Камера после кольца осталась приближенной — отдаление щипком
     * (только когда снова виден город с интерфейсом, т. е. кольцо закрыто) и новый план по подписям этого вида:
     * уже осмотренные типы и здание в центре (его камера и поставила туда) не нажимаются повторно.
     */
    private final class Probe {
        static final int ZOOM_OUT_MAX = 4, EMPTY_TRIES = 2, SETTLE_MAX = 5;
        final JSONObject st; final String key; final int no, max, backsMax; final double closeDiff; final long wait;
        List<BuildingPlates.Target> targets = new ArrayList<>(); List<Integer> targetTypes = new ArrayList<>();
        final java.util.Set<Integer> seenTypes = new java.util.HashSet<>();
        int[] base; int next, tapped, skipped, kept, replans, empties;
        Probe(JSONObject st, int no) {
            this.st = st; this.no = no; key = st.optString("key");
            max = st.optInt("max", 6); backsMax = st.optInt("backs", 3);
            closeDiff = st.optDouble("close_diff", 4); wait = st.optLong("wait", 1800);
        }
        void begin() {
            setStatus("Ищу здания на экране");
            plan(false);
        }
        /** План по подписям текущего вида. again — после отдаления: без здания в центре и уже осмотренных типов. */
        private void plan(final boolean again) {
            frame(bm -> analyze(bm, true, a -> {
                if (!sceneAllowed(a, bm, key + (again ? "_replan" : "_start"))) return;
                if (a.noTap == null) {
                    save(bm, key + no + "_nomodel"); bm.recycle();
                    stop(false, "Модель зданий не загрузилась — разведка не нажимает здания вслепую");
                    return;
                }
                base = a.grid; targets.clear(); targetTypes.clear(); next = 0;
                int sk = 0, kp = 0, near = 0;
                float k = bm.getWidth() / (float) BuildingPlates.W, cx = bm.getWidth() / 2f, cy = bm.getHeight() / 2f;
                for (int i = 0; i < a.plates.size(); i++) {
                    BuildingPlates.Target t = a.plates.get(i);
                    if (t.skip) { sk++; continue; }
                    if (a.noTap[i]) { kp++; continue; }
                    // После кольца — только узнанные и ещё не осмотренные типы: подпись того же здания после сдвига камеры
                    // иначе не отличить (15.12, BlueStacks 1.0.67: камера встаёт к зданию, «Статуя лорда» снова в кадре).
                    if (again && (Math.hypot(t.tapX * k - cx, t.tapY * k - cy) < 140 * k || a.types[i] <= 0 || seenTypes.contains(a.types[i]))) { near++; continue; }
                    targets.add(t); targetTypes.add(a.types[i]);
                }
                if (!again) { skipped = sk; kept = kp; }
                note(String.format(Locale.ROOT, "probe%d%s plates=%d skip=%d keep=%d seen=%d", no, again ? "r" + replans : "", a.plates.size(), sk, kp, near));
                save(bm, String.format(Locale.ROOT, "%s%d_%s_n%d_s%d_k%d", key, no, again ? "replan" + replans : "base", targets.size(), sk, kp)); bm.recycle();
                tapNext();
            }));
        }
        private String tag(BuildingPlates.Target t) {
            return String.format(Locale.ROOT, "%s%d_%02d_x%03d_y%03d", key, no, tapped, Math.round(t.fx * 1000), Math.round(t.fy * 1000));
        }
        /** Вид города совпал с исходным: та же сцена, камера на месте, ни кольца, ни окна. */
        private boolean sameAsBase(Analysis a) {
            double d = HelperScript.gridDiff(base, a.grid);
            int strong = HelperScript.gridStrongCells(base, a.grid, 35);
            return "CITY".equals(a.scene) && !a.exitDialog && d < closeDiff && strong <= 3;
        }
        private void tapNext() {
            if (stopped) return;
            if (next >= targets.size() || tapped >= max) {
                note(String.format(Locale.ROOT, "probe%d tapped=%d", no, tapped));
                after(st.optLong("after", 500));
                return;
            }
            final BuildingPlates.Target t = targets.get(next);
            final int type = targetTypes.get(next);
            next++; tapped++; empties = 0;
            final String tag = tag(t);
            if (type > 0) seenTypes.add(type);
            setStatus("Здание " + tapped + " из " + max + " · только смотрю");
            float[] px = frac(t.fx, t.fy);
            touch(px[0], px[1], px[0], px[1], 60, 0, () -> post(() -> frame(bm -> analyze(bm, false, true, a -> {
                double d = HelperScript.gridDiff(base, a.grid);
                int strong = HelperScript.gridStrongCells(base, a.grid, 35);
                note(String.format(Locale.ROOT, "%s scene=%s d=%d s=%d", tag.substring(key.length()), a.scene, Math.round(d), strong));
                save(bm, tag + "_tap"); bm.recycle();
                if (sameAsBase(a)) { tapNext(); return; } // nothing opened
                decide(tag, a, 0);
            })), wait));
        }
        /**
         * Что открылось после нажатия на здание — и чем это закрыть (игрок 15.12: «Выйти из игры?» не вызывать).
         * Раньше первым шёл «Назад»: окно он закрывал, а при кольце игра спрашивала «Выйти из игры?» — это и было
         * признаком кольца. Теперь «Назад» по кольцу не нажимается вовсе, всё узнаётся по кадру:
         * город с интерфейсом — камера сдвинулась, отдаление; окно с белым крестиком — крестик; окно на весь экран со
         * стрелкой «←» — стрелка; кольцо синих круглых кнопок (интерфейс города скрыт) — нажатие на пустой снег; окно
         * «Выйти из игры?», если игра всё же показала его сама, — одно «Назад» (= «Отмена»). Не понял — снимок и стоп.
         * Кнопки кольца и окон («Улучшить», «Ускорить», «Получить», «Собрать» и т. п.) не нажимаются никогда.
         */
        private void decide(final String tag, final Analysis a, final int n) {
            if (stopped) return;
            if (n >= SETTLE_MAX) { stopStuck(tag); return; }
            if (a.exitDialog) {
                note("exit dialog (shown by the game) → «Назад» = «Отмена»");
                setStatus("Закрываю «Выйти из игры?» («Назад» = «Отмена»)");
                back(() -> settle(tag, n + 1, BACK_SETTLE_MS));
                return;
            }
            if ("CITY".equals(a.scene) && a.avatarTop >= 0) { recover(tag, 0, a.grid); return; } // ничего не открыто, камера у здания
            if (a.cross != null) { tapAt(tag, a.cross[0] / a.w, a.cross[1] / a.h, "крестик окна", "cross", n); return; }
            if (a.arrow != null) { tapAt(tag, a.arrow[0] / a.w, a.arrow[1] / a.h, "стрелка «←» окна", "arrow", n); return; }
            if (a.ring && a.avatarTop < 0 && a.emptySpot != null && empties < EMPTY_TRIES) {
                empties++;
                tapAt(tag, a.emptySpot[0], a.emptySpot[1], "кольцо: нажатие на пустое место", "empty" + empties, n);
                return;
            }
            // кадр уже сохранён (…_tap / …_cN)
            note("unknown ring=" + a.ring + " scene=" + a.scene);
            stop(false, a.ring
                ? "Кольцо здания не закрылось нажатием на пустое место — остановлено, снимки сохранены"
                : "Не понял, что открылось после здания (нет ни крестика, ни стрелки, ни кольца) — остановлено, снимок сохранён");
        }
        /** Нажатие по найденной точке (доли кадра) и новый кадр через паузу. */
        private void tapAt(final String tag, final float fx, final float fy, final String what, final String code, final int n) {
            setStatus("Закрываю: " + what);
            note(String.format(Locale.ROOT, "%s x%03d y%03d", code, Math.round(fx * 1000), Math.round(fy * 1000)));
            float[] px = frac(fx, fy);
            touch(px[0], px[1], px[0], px[1], 60, 0, () -> settle(tag, n + 1, BACK_SETTLE_MS));
        }
        private void settle(final String tag, final int n, long delay) {
            post(() -> frame(bm -> analyze(bm, false, true, a -> {
                if (sameAsBase(a)) { bm.recycle(); tapNext(); return; }
                save(bm, tag + "_c" + n); bm.recycle();
                decide(tag, a, n);
            })), delay);
        }
        private void stopStuck(final String tag) {
            note(tag.substring(key.length()) + " stuck");
            stop(false, "После здания вид города не вернулся (" + SETTLE_MAX + " попыток закрыть) — остановлено, снимки сохранены");
        }
        /**
         * Кольцо/окно закрыто, но камера ушла к зданию и приблизилась: отдаление щипком, пока вид меняется
         * (не больше ZOOM_OUT_MAX), затем новый план. Щипок — только на городе с интерфейсом (кольца нет).
         */
        private void recover(final String tag, final int done, final int[] prev) {
            if (stopped) return;
            if (done >= ZOOM_OUT_MAX || replans >= max) {
                if (replans >= max) { note("probe" + no + " replans limit"); after(st.optLong("after", 500)); return; }
                nudge(); return;
            }
            setStatus("Отдаляю город после здания · " + (done + 1));
            DisplayMetrics dm = metrics();
            float[][] s = HelperScript.pinchStrokes(dm.widthPixels, dm.heightPixels, 0.34, 0.06);
            pinchGesture(s, 700, () -> post(() -> frame(bm -> analyze(bm, false, a -> {
                if (!"CITY".equals(a.scene) || a.exitDialog) {
                    save(bm, tag + "_zoom" + (done + 1)); bm.recycle();
                    stop(false, "После отдаления не виден город — остановлено, снимки сохранены");
                    return;
                }
                bm.recycle();
                if (!HelperScript.cameraMoved(prev, a.grid, 4, 2.5)) { nudge(); return; } // scale limit
                recover(tag, done + 1, a.grid);
            })), 900));
        }
        /**
         * Подписи зданий игра показывает только после движения камеры и прячет на неподвижном виде (1.0.67, BlueStacks:
         * после кольца план нового вида нашёл 0 подписей). Перед новым планом — короткий сдвиг камеры (палец в середине
         * экрана, без касания зданий: это проведение, не нажатие), направление чередуется, чтобы не уезжать.
         */
        private void nudge() {
            if (stopped) return;
            replans++;
            setStatus("Сдвигаю камеру, чтобы показались подписи");
            float d = (replans & 1) == 1 ? 0.08f : -0.08f;
            float[] a0 = frac(0.5f + d, 0.5f), a1 = frac(0.5f - d, 0.5f);
            touch(a0[0], a0[1], a1[0], a1[1], 600, 150, () -> post(() -> plan(true), 1100));
        }
    }


    /**
     * Профиль командира в начале «Обхода города» (игрок 15.12, по его видео 14.12): аватар слева вверху → окно
     * «Данные доктора» (ник, альянс, сервер #38, мощь, убийства, лайки) → снимок → крестик; общая мощь под аватаром →
     * «Подробности мощи» (снимок сверху и после прокрутки; строки сразу идут в профиль мощи) → крестики до города.
     * Окно «Усиление» (рейтинг SSS, «лучше, чем …%») игрок 15.12 убрал: для расчётов не нужно — не открывается.
     *
     * Нажимает ТОЛЬКО: аватар, число мощи, корону VIP (только если значок не прочитался) и белый крестик окна. «Усиление!», лайки, правка имени, «Аккаунт»,
     * «Настройки» не нажимаются; список прокручивается проведением в левой половине окна, вдали от кнопок. Закрытие — крестиком (игрок 15.12); «Назад» —
     * только когда открыто окно без крестика (не на городе: там «Назад» спрашивает «Выйти из игры?»), окно выхода
     * закрывается одним «Назад» (= «Отмена»). Что-то пошло не так — снимок и переход к следующему шагу, если город
     * снова виден; иначе стоп.
     */
    private final class Profile {
        static final int CLOSE_MAX = 6, BACKS_MAX = 2;
        static final int BANNER_MAX = 12; static final long BANNER_WAIT_MS = 2500; // бегущая строка — до 30 с
        final JSONObject st; final String key; final int scrolls; final long wait;
        int closes, backsUsed, scrolled, banners; int[] prev; float[] cross0;
        Profile(JSONObject st) { this.st = st; key = st.optString("key"); scrolls = st.optInt("scrolls", 4); wait = st.optLong("wait", 1800); }

        int vip1 = -1; boolean vipDone, vipNeedTap, vipTapped, powerTapped;
        /** Окно VIP: пауза после нажатия (окно догружается ≈1 с: «Активировать» до прихода времени), кадров не больше. */
        static final long VIP_SETTLE_MS = 1800, VIP_LOOK_MS = 900; static final int VIP_LOOKS = 6, VIP_OFF_READS = 3;
        VipWindow.Read vipPrev; int vipOff;
        void begin() { wantVip = true; find(0); }
        /**
         * Уровень VIP (игрок 16.12: «его же видно в городе»): значок читается на каждом кадре города шага профиля, пока
         * не подтверждён двумя одинаковыми чтениями; в базу (account_route.vip) идёт только подтверждённое. Отчёт 17.12
         * (13:59): на обоих кадрах значок не прочитался — окно VIP открывалось каждый раз; теперь кадров с городом
         * четыре (перед аватаром, после окна профиля, перед мощью, после окна мощи), окно — только когда подтверждения
         * нет после всех попыток или когда оно нужно по времени/уровню из базы.
         * Окно VIP (корона) открывается, когда значок не прочитан (игрок 17.12: «если VIP не читается, на него можно
         * нажать»), а также когда в базе нет времени VIP из окна, уровень сменился или время VIP по базе кончается
         * (меньше суток): без окна не узнать, действует ли VIP вообще (видео игрока 17.12 — «44d 13:04:53»).
         */
        private void vipRead(Analysis a) {
            if (a.vipNote != null) note("profile " + a.vipNote);
            if (vipDone || a.vip < 0) return;
            if (vip1 < 0) { vip1 = a.vip; return; }
            if (a.vip != vip1) {
                note("profile VIP не подтверждён: " + vip1 + " / " + a.vip);
                wantVip = false; vipDone = true;
                vipNeedTap = true; // игрок 17.12: «если VIP не читается, на него можно нажать»
                return;
            }
            wantVip = false; vipDone = true;
            storeVipBadge(vip1);
            JSONObject prev = null;
            try { JSONObject rs = ProfileDb.get(ctx).routeSummary(); prev = rs == null ? null : rs.optJSONObject("vip"); } catch (RuntimeException ignored) { }
            String why = VipWindow.whyOpen(prev, vip1, System.currentTimeMillis());
            if (why != null) { note("profile VIP " + vip1 + ": окно VIP — " + why); vipNeedTap = true; }
        }
        /**
         * Корона VIP → окно VIP (VipWindow): уровень, очки до следующего, «Осталось VIP-времени», набор. В окне не
         * нажимается ничего, кроме «←» (closeAll): «Забрать», сундук очков, «+», корзина, цена «Акции», «Активировать»
         * не трогаются. Корона не видна (закрыта) — не нажимается.
         */
        private void tapVip(Bitmap bm, Analysis a) {
            vipTapped = true;
            int w = bm.getWidth(), h = bm.getHeight(); int[] px = new int[w * h];
            bm.getPixels(px, 0, w, 0, 0, w, h);
            if (!HelperScript.vipCrown(px, w, h, a.avatarTop)) {
                save(bm, key + "_vip_city"); bm.recycle();
                note("profile VIP: корона под аватаром не видна — не нажимаю");
                openPower();
                return;
            }
            float[] p = HelperScript.vipTap(a.avatarTop, w);
            float fx = p[0] / w, fy = p[1] / h; bm.recycle();
            setStatus("Профиль: открываю окно VIP (корона)");
            vipPrev = null; vipOff = 0;
            tapThen(fx, fy, () -> onVip(0), VIP_SETTLE_MS);
        }
        private void onVip(final int n) {
            look((bm, a) -> {
                VipWindow.Read r = null;
                try {
                    RuTextOcrCnn ocr = RuTextOcrCnn.get(ctx);
                    int w = bm.getWidth(), h = bm.getHeight(); int[] px = new int[w * h];
                    bm.getPixels(px, 0, w, 0, 0, w, h);
                    r = VipWindow.read(bm, px, a.arrow, ocr);
                } catch (Exception e) { note("profile VIP window: " + e); }
                boolean win = r != null && r.window;
                note("profile VIP window " + n + ": " + (r == null ? "-" : r.toString()));
                if (win && r.ok() && r.activate && r.leftS < 0) vipOff++; else vipOff = 0;
                boolean done = win && VipWindow.agree(vipPrev, r) && (r.leftS >= 0 || vipOff >= VIP_OFF_READS);
                if (done) { save(bm, key + "_vip"); bm.recycle(); storeVipWindow(r); closeAll(Profile.this::openPower); return; }
                if (n + 1 < VIP_LOOKS && !a.exitDialog && !"CITY".equals(a.scene) && (win || n < 2)) {
                    vipPrev = win ? r : null; bm.recycle();
                    post(() -> onVip(n + 1), VIP_LOOK_MS);
                    return;
                }
                save(bm, key + (win ? "_vip_unsure" : "_vip_none")); bm.recycle();
                closeAll(Profile.this::openPower);
            });
        }
        /** Значок города: уровень; поля окна (очки, время VIP) из прошлого чтения остаются, пока уровень тот же. */
        private void storeVipBadge(int level) {
            final long now = System.currentTimeMillis();
            String change = ProfileDb.get(ctx).editRoot(root -> {
                JSONObject route = root.optJSONObject("account_route"), prev = route == null ? null : route.optJSONObject("vip");
                JSONObject v = new JSONObject().put("level", level);
                if (prev != null && prev.optInt("level", -1) == level)
                    for (String f : new String[]{"points", "next", "until_ms", "active", "window_ms"}) if (prev.has(f)) v.put(f, prev.get(f));
                return RouteReader.apply(root, "vip", null, v, now);
            });
            if (change != null) { routeReads++; note("route vip"); }
        }
        /** Окно VIP → account_route.vip: level, points/next, active, until_ms (сейчас + осталось), pack_ready. */
        private void storeVipWindow(VipWindow.Read r) {
            try {
                long now = System.currentTimeMillis();
                JSONObject v = r.json().put("window_ms", now);
                if (r.leftS >= 0) v.put("until_ms", now + r.leftS * 1000L);
                v.remove("left_s");
                note("profile VIP из окна: " + v);
                storeRoute("vip", null, v);
                if (r.packReady) note("profile VIP: ежедневный набор VIP не забран (помощник его не забирает)");
            } catch (JSONException e) { note("profile VIP store: " + e); }
        }
        private void find(final int attempt) {
            setStatus("Профиль: ищу аватар");
            look((bm, a) -> {
                if ((!"CITY".equals(a.scene) || a.avatarTop < 0) && attempt == 0) {
                    // бегущая строка поверх рамки аватара (телефон 15.12) — через 2,5 с её уже нет
                    bm.recycle(); post(() -> find(1), 2500); return;
                }
                if (!"CITY".equals(a.scene) || a.avatarTop < 0) {
                    note("profile: no avatar scene=" + a.scene);
                    save(bm, key + "_noavatar"); bm.recycle();
                    finish("аватар не найден");
                    return;
                }
                vipRead(a);
                float[] p = HelperScript.avatarTap(a.avatarTop, bm.getWidth());
                float fx = p[0] / bm.getWidth(), fy = p[1] / bm.getHeight(); bm.recycle();
                setStatus("Профиль: нажимаю аватар");
                tapThen(fx, fy, () -> onProfile(0));
            });
        }
        private void onProfile(final int retry) {
            look((bm, a) -> {
                note("profile window cross=" + (a.cross != null) + " scene=" + a.scene);
                if (a.cross != null && !"CITY".equals(a.scene)) { save(bm, key + "_profile"); bm.recycle(); closeAll(this::openPower); return; }
                if (retry == 0 && !"CITY".equals(a.scene) && !a.exitDialog && backsUsed < BACKS_MAX) {
                    // BlueStacks 15.12 (1.0.68): поверх профиля всплыло «Ты весьма популярен!» (новые лайки) — без крестика.
                    // Снимок всплывашки, «Назад» закрывает только её, и профиль под ней снимается повторно.
                    save(bm, key + "_profile_popup"); bm.recycle();
                    backsUsed++; setStatus("Профиль: всплывающее окно — «Назад»");
                    back(() -> post(() -> onProfile(1), BACK_SETTLE_MS));
                    return;
                }
                save(bm, key + "_profile_none"); bm.recycle();
                closeAll(this::openPower); // всплывающее окно без крестика или ничего не открылось
            });
        }
        private void openPower() {
            look((bm, a) -> {
                if (powerTapped) { bm.recycle(); finish(null); return; } // окно VIP после мощи — мощь уже открыта
                if (!"CITY".equals(a.scene) || a.avatarTop < 0) { save(bm, key + "_nopower"); bm.recycle(); finish("мощь под аватаром не видна"); return; }
                if (!vipDone) vipRead(a);
                if (vipNeedTap && !vipTapped) { tapVip(bm, a); return; }
                float[] p = HelperScript.powerTap(a.avatarTop, bm.getWidth());
                float fx = p[0] / bm.getWidth(), fy = p[1] / bm.getHeight(); bm.recycle();
                powerTapped = true;
                setStatus("Профиль: нажимаю общую мощь");
                tapThen(fx, fy, () -> onPower(0));
            });
        }
        private void onPower(final int retry) {
            look((bm, a) -> {
                note("power cross=" + (a.cross != null) + " rows=" + a.powerRows + (a.powerErr == null ? "" : " " + a.powerErr));
                if (a.cross != null && a.powerRows == 0 && retry == 0 && !"CITY".equals(a.scene)) { // окно ещё грузит строки
                    bm.recycle(); post(() -> onPower(1), 1200); return;
                }
                if (a.cross == null || a.powerRows == 0 || "CITY".equals(a.scene)) {
                    save(bm, key + "_power_none"); bm.recycle(); closeAll(() -> finish("«Подробности мощи» не опознаны")); return;
                }
                save(bm, key + "_power_1"); cross0 = a.cross; prev = a.grid;
                final float bw = bm.getWidth(), bh = bm.getHeight(); bm.recycle();
                scrolled = 0;
                scroll(0.33f, bw, bh, "_power_", () -> closeAll(() -> finish(null)));
            });
        }
        /** Прокрутка списка окна проведением снизу вверх в левой части; снимок после каждой, пока список движется. */
        private void scroll(final float xFrac, final float bw, final float bh, final String tag, final Runnable then) {
            if (scrolled >= scrolls) { then.run(); return; }
            float k = bw / 720f;
            float yA = (cross0[1] + 640 * k) / bh, yB = (cross0[1] + 280 * k) / bh;
            if (yA > 0.95f || yB < 0.05f) { then.run(); return; }
            float[] a0 = frac(xFrac, yA), a1 = frac(xFrac, yB);
            setStatus("Профиль: прокручиваю окно · " + (scrolled + 1));
            touch(a0[0], a0[1], a1[0], a1[1], 700, 120, () -> post(() -> look((bm, a) -> {
                double d = HelperScript.gridDiff(prev, a.grid);
                if (a.cross == null || "CITY".equals(a.scene)) { save(bm, key + tag + "lost"); bm.recycle(); closeAll(() -> finish("окно закрылось при прокрутке")); return; }
                scrolled++;
                if (d < 2.5) { bm.recycle(); note("scroll end " + tag + scrolled); then.run(); return; } // конец списка
                prev = a.grid;
                save(bm, key + tag + (scrolled + 1)); bm.recycle();
                scroll(xFrac, bw, bh, tag, then);
            }), 900));
        }
        /** Крестиками до города; окно без крестика — «Назад» (не больше BACKS_MAX), окно выхода — «Назад» = «Отмена». */
        private void closeAll(final Runnable then) {
            look((bm, a) -> {
                if ("CITY".equals(a.scene) && a.avatarTop >= 0 && !a.exitDialog) {
                    if (wantVip && !vipDone) vipRead(a);
                    if (!vipTapped && (!vipDone && powerTapped || vipNeedTap)) {
                        if (!vipDone) vipNeedTap = true; // игрок 17.12: «если VIP не читается, на него можно нажать»
                        tapVip(bm, a); return;
                    }
                    bm.recycle(); then.run(); return;
                }
                if ("CITY".equals(a.scene) && a.avatarTop < 0 && !a.exitDialog && a.cross == null && a.arrow == null && !a.ring && banners++ < BANNER_MAX) {
                    // отчёт 1.0.69: окно закрыто, но рамку аватара закрыла бегущая строка — ждать, «Назад» на городе нельзя
                    bm.recycle(); setStatus("Профиль: жду, пока пройдёт бегущая строка"); post(() -> closeAll(then), BANNER_WAIT_MS); return;
                }
                if (++closes > CLOSE_MAX) { save(bm, key + "_stuck"); bm.recycle(); stop(false, "Профиль: окна не закрылись — остановлено, снимок сохранён"); return; }
                if (a.exitDialog) { bm.recycle(); note("profile exit dialog → «Назад»"); back(() -> post(() -> closeAll(then), BACK_SETTLE_MS)); return; }
                if (a.cross != null || a.arrow != null) {
                    float[] p = a.cross != null ? a.cross : a.arrow;
                    float fx = p[0] / bm.getWidth(), fy = p[1] / bm.getHeight(); bm.recycle();
                    setStatus(a.cross != null ? "Профиль: закрываю окно крестиком" : "Профиль: закрываю окно стрелкой «←»");
                    tapThen(fx, fy, () -> closeAll(then), BACK_SETTLE_MS);
                    return;
                }
                if (a.ticker && a.avatarTop >= 0 && tickerWaits < TICKER_WAITS) { // город под бегущей строкой (1.0.70) — не «Назад»
                    tickerWaits++; closes--; bm.recycle(); setStatus("Профиль: жду, пока пройдёт бегущая строка"); post(() -> closeAll(then), TICKER_WAIT_MS); return;
                }
                if ("CITY".equals(a.scene) || backsUsed >= BACKS_MAX) { // на городе без аватара «Назад» нельзя — спросит выход
                    save(bm, key + "_stuck"); bm.recycle(); stop(false, "Профиль: не вижу ни крестика, ни города — остановлено, снимок сохранён"); return;
                }
                backsUsed++; bm.recycle();
                setStatus("Профиль: окно без крестика — «Назад»");
                back(() -> post(() -> closeAll(then), BACK_SETTLE_MS));
            });
        }
        private void finish(String problem) {
            wantVip = false;
            if (problem != null) note("profile: " + problem);
            else note("profile ok");
            after(st.optLong("after", 500));
        }
        private void tapThen(float fx, float fy, Runnable then) { tapThen(fx, fy, then, wait); }
        private void tapThen(float fx, float fy, final Runnable then, long settle) {
            float[] px = frac(fx, fy);
            touch(px[0], px[1], px[0], px[1], 60, 0, () -> post(then, settle));
        }
        private void look(final Looked done) {
            frame(bm -> analyze(bm, false, true, a -> done.got(bm, a)));
        }
    }
    private interface Looked { void got(Bitmap bm, Analysis a); }

    /**
     * Заход в здание по маршруту (16.12, схема 5; игрок после 1.0.68: «по одному снимку понять, где находится, и куда
     * двигаться дальше»; змейка и бесцельные нажатия не нужны). Для каждого захода из open:
     * <ol>
     * <li>закрыть всё до города с интерфейсом (крестик / стрелка «←» / пустой снег для кольца; «Назад» — только
     *     «Выйти из игры?», то есть «Отмена»);</li>
     * <li>{@link CityLocator} сразу по кадру; камера не узнана — отдалить щипком до упора (эталон снят при полном
     *     отдалении) и снова сверка. Игра масштаб при заходе в здание не меняет, поэтому отдаление обычно одно — перед
     *     первым зданием (отчёт 1.0.69, игрок: «после выхода из каждого здания он всегда хотел уменьшить масштаб»);</li>
     * <li>{@link CityLocator}: где камера; точка здания x/y карты → пиксель кадра; не в безопасной середине —
     *     проведение к середине и снова сверка ({@link HelperScript#centerDrag}); камера не узнана — до двух сдвигов
     *     вправо/вниз (провалы локатора — пустой снег у левого края), потом снимок и следующий заход;</li>
     * <li>нажатие на корпус (точки выбраны ниже значков над крышами); кольцо — только кнопка ring из ровно ring_of;</li>
     * <li>окно (крестик или стрелка, заголовок title): снимок, вкладки под заголовком, «›» (pages), прокрутки — снимок
     *     после каждого жеста, пока картинка меняется; заголовок сверяется после каждого жеста;</li>
     * <li>закрыть. Экран не узнан — снимок и стоп всего скрипта (правило игрока 15.12).</li>
     * </ol>
     */
    private final class Visit {
        static final int ZOOM_MAX = 6, NUDGE_MAX = 2, CENTER_MAX = 12, LOOK_RETRY = 2, CLOSE_MAX = 6; // v13: до Лаборатории (x 2893) от Статуи лорда — проводок больше
        static final int BANNER_MAX = 12; static final long BANNER_WAIT_MS = 2500; // бегущая строка — до 30 с
        static final long DRAG_SETTLE_MS = 1100, RETRY_MS = 1200, GESTURE_SETTLE_MS = 1000, COLLAPSE_SETTLE_MS = 700;
        final JSONObject st; final String key, name; final float mapX, mapY; final long wait; final JSONArray open;
        int entry, closes, zooms, nudges, centers, tab, scrolled, page, ok, banners, btab;
        boolean btabPhase; // нижние вкладки (Гнездо ворона): заголовок меняется, сверяется только стрелка
        boolean growTapped; // «Развитие Ворона»: синяя кнопка, открывающая панель, нажимается не больше одного раза
        JSONObject cur; String base = "", title = ""; float[] anchor; boolean anchorCross; int[] prev, first;
        final java.util.Set<String> statuesSeen = new java.util.HashSet<>(); // Храм: статуй три, «›» ходит по кругу
        // Резиденция: склейка кадров вкладки (ResidenceReader.Acc) — в профиль в конце вкладки
        ResidenceReader.Acc<ResidenceReader.Item> resOv; ResidenceReader.Acc<ResidenceReader.Slot> resSnd; String resKey;
        static final int STRAY_MAX = 1; int strays; // чужое окно вместо кольца — повторов нажатия здания
        boolean zoomTried; // отдаление — только если камера не узнана (игра масштаб при заходе в здание не меняет)
        // Зал реликвий / Лаборатория: склейка кадров (в профиль в конце окна) и открытые нераспознанные плитки
        static final int OPEN_MAX = 8;
        RelicReader.OverviewAcc relOv; final java.util.Map<String, RelicReader.GalleryAcc> relGal = new java.util.TreeMap<>();
        LabReader.Acc labAcc; CrowReader.Acc crowAcc; final java.util.Set<String> openedKeys = new java.util.HashSet<>(); int opens;
        // Игрок 17.12: ветка, процент которой не сходится с базой (прошлое чтение дерева), открывается и читается по
        // узлам (LabTreeReader); реликвия на уровне с частями — окно (фрагменты «N/M»), если «Обзор» не объяснён.
        static final int TREE_MAX = 18, FRAG_MAX = 16;
        int unreadOpens, trees, frags;
        LabTreeReader.Walk treeWalk; String treeName; int treeShots, treePct;
        final java.util.Map<String, JSONObject> treeRes = new java.util.TreeMap<>();
        JSONObject labBase; // account_route.lab_tree.techs прошлого чтения
        final java.util.Map<String, Integer> relBaseLv = new java.util.TreeMap<>();
        final java.util.Map<String, int[]> relFrag = new java.util.TreeMap<>(); // имя → {уровень, N}: прошлое + этот заход
        final java.util.Set<String> relFragRead = new java.util.TreeSet<>();
        final StringBuilder res = new StringBuilder();
        Visit(JSONObject st) {
            this.st = st; key = st.optString("key"); name = st.optString("name", key);
            mapX = (float) st.optDouble("x"); mapY = (float) st.optDouble("y");
            wait = st.optLong("wait", 2000); open = st.optJSONArray("open");
        }
        void begin() { nextEntry(); }

        private void nextEntry() {
            if (stopped) return;
            if (entry >= open.length()) {
                note("visit " + key + ": " + res);
                after(st.optLong("after", 500));
                return;
            }
            cur = open.optJSONObject(entry++);
            base = key + "_" + cur.optString("sub", "w" + entry);
            title = cur.optString("title", "");
            closes = 0; zooms = 0; nudges = 0; centers = 0; tab = 0; scrolled = 0; page = 0; anchor = null; banners = 0; btab = 0; btabPhase = false; growTapped = false;
            zoomTried = false; statuesSeen.clear(); strays = 0;
            resOv = null; resSnd = null; resKey = null; residenceTab = null;
            bldBegin();
            // Игрок 16.12: все статуи в базе на максимуме — в Храм не заходить (раз в неделю — перепроверка).
            if ("temple".equals(title) && RouteReader.templeAllMax(ProfileDb.get(ctx).routeSummary(), System.currentTimeMillis())) {
                result("max");
                post(this::nextEntry, 0);
                return;
            }
            // Отчёт 1.0.69, игрок: «после выхода из каждого здания он всегда хотел уменьшить масштаб». Камера после
            // здания остаётся при полном отдалении (Резиденция и Святилище — одна и та же камера 452,340) — сразу «где я».
            closeAll(this::locate);
        }
        private void result(String r) { res.append(res.length() == 0 ? "" : ",").append(cur.optString("sub", "w")).append('=').append(r); }
        private void skip(Bitmap bm, String tag, String why) {
            bldEnd();
            if (bm != null) { save(bm, base + "_" + tag); bm.recycle(); }
            result(why);
            closes = 0;
            closeAll(this::nextEntry);
        }

        // ---------- к зданию ----------
        private void zoomOut(final int[] before) {
            if (before == null) {
                look((bm, a) -> {
                    if (banner(a) && banners++ < BANNER_MAX) { bm.recycle(); post(() -> zoomOut(null), BANNER_WAIT_MS); return; }
                    if (!city(a)) { skip(bm, "nocity", "nocity"); return; }
                    int[] g = a.grid; bm.recycle(); zoomOut(g);
                });
                return;
            }
            setStatus(name + ": отдаляю · " + (zooms + 1));
            DisplayMetrics dm = metrics();
            float[][] s = HelperScript.pinchStrokes(dm.widthPixels, dm.heightPixels, 0.34, 0.06);
            pinchGesture(s, 700, () -> post(() -> afterZoom(before), 800));
        }
        private void afterZoom(final int[] before) {
            look((bm, a) -> {
                if (banner(a) && banners++ < BANNER_MAX) { bm.recycle(); setStatus(name + ": жду, пока пройдёт бегущая строка"); post(() -> afterZoom(before), BANNER_WAIT_MS); return; }
                if (!city(a)) { skip(bm, "zoom_lost", "zoom_lost"); return; }
                double d = HelperScript.gridDiff(before, a.grid); bm.recycle();
                if (d < 4 || ++zooms >= ZOOM_MAX) { zoomTried = true; locate(); return; }
                zoomOut(a.grid);
            });
        }
        private void locate() {
            setStatus(name + ": где я на карте?");
            frame(bm -> analyze(bm, false, true, true, a -> {
                lastW = a.w; lastH = a.h;
                if (banner(a) && banners++ < BANNER_MAX) { bm.recycle(); post(this::locate, BANNER_WAIT_MS); return; }
                if (!city(a)) { skip(bm, "nocity", "nocity"); return; }
                if (a.fix == null || !a.fix.ok()) {
                    note(key + " fix " + (a.fix == null ? "null" : String.format(Locale.ROOT, "%.2f", a.fix.score)));
                    if (a.ticker && tickerWaits < TICKER_WAITS) { // строка закрывает часть города — сначала дождаться её ухода
                        tickerWaits++; bm.recycle(); setStatus(name + ": жду, пока пройдёт бегущая строка"); post(this::locate, TICKER_WAIT_MS); return;
                    }
                    if (!zoomTried) { bm.recycle(); zoomTried = true; zoomOut(null); return; } // эталон снят при полном отдалении
                    if (nudges < NUDGE_MAX) {
                        bm.recycle();
                        DisplayMetrics dm = metrics();
                        float[] g = HelperScript.viewDrag(nudges++ == 0 ? "right" : "down", dm.widthPixels, dm.heightPixels, 0.3, 0.2);
                        touch(g[0], g[1], g[2], g[3], 800, 150, () -> post(this::locate, DRAG_SETTLE_MS));
                        return;
                    }
                    skip(bm, "lost", "lost");
                    return;
                }
                float[] p = CityLocator.toScreen(mapX, mapY, a.fix, a.w, a.h);
                float top = CityLocator.uiTop(a.avatarTop, a.w);
                float[] g = HelperScript.centerDrag(p[0], p[1], a.w, a.h, top);
                if (g != null) {
                    if (centers++ >= CENTER_MAX) { skip(bm, "far", "far"); return; }
                    // отчёт 1.0.70: 6 проводок не довели камеру до Храма — в журнал, куда камера реально сдвигалась
                    note(String.format(Locale.ROOT, "%s drag%d cam %.0f,%.0f", key, centers, a.fix.camX, a.fix.camY));
                    bm.recycle();
                    float[] s0 = frac(g[0] / a.w, g[1] / a.h), s1 = frac(g[2] / a.w, g[3] / a.h);
                    setStatus(name + ": веду камеру к зданию");
                    touch(s0[0], s0[1], s1[0], s1[1], 800, 150, () -> post(this::locate, DRAG_SETTLE_MS));
                    return;
                }
                note(String.format(Locale.ROOT, "%s cam %.0f,%.0f s%.2f", key, a.fix.camX, a.fix.camY, a.fix.score));
                float fx = p[0] / a.w, fy = p[1] / a.h; bm.recycle();
                setStatus(name + ": нажимаю здание");
                tapThen(fx, fy, () -> onTap(0), wait);
            }));
        }

        // ---------- что открылось ----------
        private void onTap(final int retry) {
            look((bm, a) -> {
                if (a.exitDialog) { bm.recycle(); note(key + " exit dialog → «Назад»"); back(() -> post(() -> skipNoShot("exit"), BACK_SETTLE_MS)); return; }
                boolean win = !"CITY".equals(a.scene) && (a.cross != null || a.arrow != null);
                if (cur.has("ring")) {
                    int of = cur.optInt("ring_of"), idx = cur.optInt("ring");
                    if (a.ringCenters.size() == of) {
                        save(bm, base + "_ring");
                        float[] c = a.ringCenters.get(idx);
                        float fx = c[0] / a.w, fy = c[1] / a.h; bm.recycle();
                        setStatus(name + ": кнопка кольца " + (idx + 1) + "/" + of);
                        tapThen(fx, fy, () -> onWindow(0), wait);
                        return;
                    }
                    if (a.ring) { note(key + " ring " + a.ringCenters.size() + "≠" + of); skip(bm, "ring_bad", "ring" + a.ringCenters.size()); return; }
                    // кольца нет, а окно то самое — принять (Гнездо ворона 08.12 открывалось сразу, 16.12 — кольцом)
                    if (win && !title.isEmpty() && title.equals(a.title)) { note(key + " ring: окно открылось сразу"); bm.recycle(); onWindow(0); return; }
                    // Телефон 16.12: вместо кольца Святилища открылся «Странный базар» (окно события) — закрыть и
                    // нажать здание ещё раз; второй промах — как раньше, пропуск с кадром.
                    if (win && strays < STRAY_MAX) {
                        strays++; save(bm, base + "_stray"); bm.recycle();
                        note(key + " ring: открылось чужое окно «" + a.title + "» → закрываю, снова к зданию");
                        closes = 0; centers = 0; closeAll(this::locate); return;
                    }
                    if (win) { skip(bm, "noring", "noring"); return; }
                } else if (win) { bm.recycle(); onWindow(0); return; }
                else if (a.ring) { skip(bm, "ring_unexp", "ring"); return; }
                if (retry < LOOK_RETRY) { bm.recycle(); post(() -> onTap(retry + 1), RETRY_MS); return; }
                if (city(a)) { skip(bm, "miss", "miss"); return; }
                unknown(bm, "unknown");
            });
        }
        private void skipNoShot(String why) { bldEnd(); result(why); closes = 0; closeAll(this::nextEntry); }
        private void onWindow(final int retry) {
            look((bm, a) -> {
                boolean win = !a.exitDialog && !"CITY".equals(a.scene) && (a.cross != null || a.arrow != null);
                boolean right = win && (title.isEmpty() || title.equals(a.title));
                if (!right && retry < LOOK_RETRY) { bm.recycle(); post(() -> onWindow(retry + 1), RETRY_MS); return; } // окно ещё грузится
                if (!win) {
                    if (city(a)) { skip(bm, "nowin", "nowin"); return; }
                    if (a.exitDialog) { bm.recycle(); back(() -> post(() -> skipNoShot("exit"), BACK_SETTLE_MS)); return; }
                    unknown(bm, "unknown"); return;
                }
                if (!right) { note(key + " title=" + a.title); skip(bm, "other", "other:" + a.title); return; }
                anchor = a.cross != null ? a.cross : a.arrow; anchorCross = a.cross != null;
                if (a.statue != null) statuesSeen.add(a.statue);
                save(bm, base + "_1"); prev = a.grid; first = a.grid;
                final float[] chev = a.chevron; bm.recycle();
                ok++;
                if (cur.has("button")) { pressButton(0); return; }
                JSONArray tabs = cur.optJSONArray("tabs");
                if (tabs != null) { tab = 0; nextTab(); return; }
                if (cur.optInt("pages", 0) > 0) { page = 0; nextPage(chev); return; }
                bldFeed(a);
                scrolled = 0; openUnread(a, () -> scroll(0, this::done));
            });
        }

        // ---------- чтение окна ----------
        private void nextTab() {
            final JSONArray tabs = cur.optJSONArray("tabs");
            if (tab >= tabs.length()) { done(); return; }
            JSONArray xy = tabs.optJSONArray(tab);
            final int t = tab;
            setStatus(name + ": вкладка " + (t + 1) + "/" + tabs.length());
            // anchor — пиксели кадра; смещение вкладки — в единицах ширины 720
            float kk = lastW / 720f;
            float fx = (anchor[0] + (float) xy.optDouble(0) * kk) / lastW, fy = (anchor[1] + (float) xy.optDouble(1) * kk) / lastH;
            resBegin(t);
            tapThen(fx, fy, () -> look((bm, a) -> {
                if (!same(a)) { resEnd(); skip(bm, "t" + (t + 1) + "_lost", "tab_lost"); return; }
                if (scrollsFor(t) > 0 && expandKey(t) == null) { prev = a.grid; bm.recycle(); toTop(t, 0); return; }
                tabFrame(bm, a, t);
            }), GESTURE_SETTLE_MS);
        }
        /**
         * Отчёт 1.0.72 (16.12, второй обход подряд): игра помнит прокрутку вкладки — «Обзор» и «Отправить» Резиденции
         * открылись у конца списка, прочитано 6 и 5 чисел вместо 53 и 21, и неполное чтение заменило полное. Перед
         * чтением вкладка с прокруткой тянется к началу (свайп вниз), пока картинка меняется; кадр начала — первый.
         */
        private void toTop(final int t, final int n) {
            float[] y = swipe(t, true);
            if (y == null) { look((bm, a) -> { if (!same(a)) { resEnd(); skip(bm, "t" + (t + 1) + "_lost", "tab_lost"); return; } tabFrame(bm, a, t); }); return; }
            float[] a0 = frac(0.5, y[1]), a1 = frac(0.5, y[0]);
            setStatus(name + ": к началу списка · " + (n + 1));
            touch(a0[0], a0[1], a1[0], a1[1], 700, 120, () -> post(() -> look((bm, a) -> {
                if (!same(a)) { resEnd(); skip(bm, "t" + (t + 1) + "_top_lost", "tab_lost"); return; }
                double d = HelperScript.gridDiff(prev, a.grid);
                prev = a.grid;
                if (d >= 2.5 && n + 1 < Math.max(TOP_MIN_DRAGS, scrollsFor(t))) { bm.recycle(); toTop(t, n + 1); return; }
                if (n > 0) note(key + " top t" + (t + 1) + "=" + n);
                tabFrame(bm, a, t);
            }), 900));
        }
        private static final int TOP_MIN_DRAGS = 4;
        /** Кадр вкладки t (после нажатия или у начала списка): чтение, снимок, раскрытие/прокрутка дальше. */
        private void tabFrame(Bitmap bm, Analysis a, final int t) {
                resFeed(a); bldFeed(a);
                JSONArray tk = cur.optJSONArray("tab_keys");
                if (a.mentors != null && tk != null) {
                    try { storeRoute("mentors", tk.optString(t), RouteReader.mentorsJson(a.mentors)); } catch (Exception ignored) { }
                }
                save(bm, base + "_t" + (t + 1)); prev = a.grid; bm.recycle();
                scrolled = 0;
                String bk = expandKey(t);
                if (bk != null) { new Expand(bk, t, () -> { tab++; nextTab(); }).step(); return; }
                openUnread(a, () -> scroll(t, () -> { resEnd(); tab++; nextTab(); }));
        }
        private void nextPage(final float[] chev) {
            int pages = cur.optInt("pages", 0);
            if (page >= pages || chev == null) { if (chev == null) note(key + " no ›"); done(); return; }
            setStatus(name + ": следующая страница · " + (page + 2));
            tapThen(chev[0] / lastW, chev[1] / lastH, () -> look((bm, a) -> {
                if (!same(a)) { skip(bm, "p" + (page + 2) + "_lost", "page_lost"); return; }
                double d = HelperScript.gridDiff(prev, a.grid), d0 = HelperScript.gridDiff(first, a.grid);
                if (d < 2.5 || (page > 0 && d0 < 2.5)) { bm.recycle(); note(key + " pages end " + (page + 1)); done(); return; } // по кругу
                if (a.statue != null && !statuesSeen.add(a.statue)) { bm.recycle(); note(key + " pages end " + (page + 1) + " (" + a.statue + " снова)"); done(); return; }
                page++;
                save(bm, base + "_p" + (page + 1)); prev = a.grid;
                float[] c = a.chevron; bm.recycle();
                nextPage(c);
            }), GESTURE_SETTLE_MS);
        }
        /**
         * Длина свайпа прокрутки (единицы 720); 0 — обычный свайп окна (с крестиком 360, со стрелкой 74 % → 36 % экрана).
         * «Обзор» Резиденции (окно со стрелкой) — 200: список там всего ~440 px, а обычный свайп с инерцией уносил
         * ~480 — кадры не перекрывались, строки между ними терялись (1.0.70: одна ферма, один полигон). ResidenceReader
         * для склейки нужно хотя бы две общие строки.
         */
        private int swipeFor(int t) {
            Object sw = cur.opt("swipe");
            int v = sw instanceof JSONArray ? ((JSONArray) sw).optInt(t, 0) : cur.optInt("swipe", 0);
            return v <= 0 ? 0 : Math.max(120, Math.min(420, v));
        }
        private int scrollsFor(int t) {
            Object sc = cur.opt("scrolls");
            if (sc instanceof JSONArray) return ((JSONArray) sc).optInt(t, 0);
            return cur.optInt("scrolls", 0);
        }
        /** Прокрутка списка снизу вверх; снимок после каждой, пока картинка меняется. */
        /** Проводка прокрутки вкладки t: {yA, yB} долей экрана; null — за краем. */
        private float[] swipe(int t) { return swipe(t, false); }
        /** full — обычный (длинный) свайп окна без поправки swipe вкладки: к началу списка точность не нужна. */
        private float[] swipe(int t, boolean full) {
            float kk = lastW / 720f, yA, yB;
            int sw = full ? 0 : swipeFor(t);
            if (anchorCross) { yA = (anchor[1] + 640 * kk) / lastH; yB = (anchor[1] + (640 - (sw > 0 ? sw : 360)) * kk) / lastH; }
            else { yA = 0.74f; yB = sw > 0 ? yA - sw * kk / lastH : 0.36f; }
            return yA > 0.95f || yB < 0.05f ? null : new float[]{yA, yB};
        }
        /** Повторить left проводок вкладки t без чтения (вернуть список туда, где он был). */
        private void replay(final int t, final int left, final Runnable then) {
            float[] y = swipe(t);
            if (left <= 0 || y == null) { then.run(); return; }
            float[] a0 = frac(0.5, y[0]), a1 = frac(0.5, y[1]);
            setStatus(name + ": возвращаю прокрутку · " + left);
            touch(a0[0], a0[1], a1[0], a1[1], 700, 120, () -> post(() -> replay(t, left - 1, then), 900));
        }
        /** Кадр не сдвинулся столько прокруток подряд — конец списка (одна неподвижная — ещё не конец). */
        static final int STILL_SCROLLS = 2;
        int stillScrolls;
        private void scroll(final int t, final Runnable then) {
            if (scrolled == 0) stillScrolls = 0;
            if (scrolled >= scrollsFor(t)) { then.run(); return; }
            float[] y = swipe(t);
            if (y == null) { then.run(); return; }
            float yA = y[0], yB = y[1];
            float[] a0 = frac(0.5, yA), a1 = frac(0.5, yB);
            setStatus(name + ": прокрутка · " + (scrolled + 1));
            touch(a0[0], a0[1], a1[0], a1[1], 700, 120, () -> post(() -> look((bm, a) -> {
                if (!same(a)) { resEnd(); skip(bm, "s_lost", "scroll_lost"); return; }
                double d = HelperScript.gridDiff(prev, a.grid);
                scrolled++;
                if (d < 2.5) {
                    // отчёт 1.0.73 (17.12, 720×1280): «Обзор» Резиденции встал на «Полигоне» — кадр почти не изменился
                    // (портрет сверху неподвижен, строки «Вместимость обучения» одинаковые), а список не кончился:
                    // Таверна, Хижина, склады не прочитаны. Конец — только когда кадр стоит после двух прокруток подряд.
                    if (++stillScrolls < STILL_SCROLLS && scrolled < scrollsFor(t)) {
                        bm.recycle(); note(key + " scroll still t" + (t + 1) + "=" + scrolled + " → ещё раз");
                        scroll(t, then); return;
                    }
                    stillScrolls = 0;
                    bm.recycle(); note(key + " scroll end t" + (t + 1) + "=" + scrolled); then.run(); return;
                }
                stillScrolls = 0;
                prev = a.grid;
                resFeed(a); bldFeed(a);
                save(bm, base + (cur.has("tabs") ? "_t" + (t + 1) : "") + "_s" + scrolled); bm.recycle();
                openUnread(a, () -> scroll(t, then));
            }), 900));
        }
        private void done() {
            JSONArray bt = cur.optJSONArray("btabs");
            if (bt != null && btab < bt.length()) { btabPhase = true; nextBtab(); return; } // Гнездо ворона: числа вкладок — до bldEnd
            bldEnd();
            result("ok"); closes = 0; closeAll(this::nextEntry);
        }
        /**
         * v13, Гнездо ворона: вкладки нижней полосы по очереди, снимок каждой. Точка — x от левого края и dy от нижнего
         * (HelperScript проверил: только сама полоса). После нажатия окно то же, если стрелка «←» на месте и нет крестика.
         */
        private void nextBtab() {
            final JSONArray bt = cur.optJSONArray("btabs");
            if (btab >= bt.length()) { done(); return; }
            JSONArray xy = bt.optJSONArray(btab);
            final int t = btab;
            setStatus(name + ": вкладка снизу " + (t + 1) + "/" + bt.length());
            float kk = lastW / 720f;
            float fx = (float) xy.optDouble(0) * kk / lastW, fy = (lastH + (float) xy.optDouble(1) * kk) / lastH;
            tapThen(fx, fy, () -> look((bm, a) -> {
                if (!same(a)) { skip(bm, "n" + (t + 1) + "_lost", "btab_lost"); return; }
                bldFeed(a);
                save(bm, base + "_n" + (t + 1)); prev = a.grid; bm.recycle();
                final float[] gb = a.crowPage == null ? null : a.crowPage.growButton;
                if (gb != null && !growTapped) { growTapped = true; tapGrow(gb, t); return; }
                btab++;
                nextBtab();
            }), GESTURE_SETTLE_MS);
        }

        /**
         * «Развитие Ворона» (игрок 17.12: «почему не сделать?»): панель с числами закрыта — один раз нажать синюю кнопку
         * «Развитие Ворона» посередине (CrowReader нашёл её по цвету) и прочитать открывшуюся панель. Кнопки панели
         * («Развить», «Быстрое добавление») не нажимаются: после этого нажатия — сразу следующая нижняя вкладка.
         */
        private void tapGrow(float[] at, final int t) {
            setStatus(name + ": Развитие Ворона");
            tapThen(at[0] / lastW, at[1] / lastH, () -> look((bm, a) -> {
                if (!same(a)) { skip(bm, "n" + (t + 1) + "g_lost", "btab_lost"); return; }
                bldFeed(a);
                save(bm, base + "_n" + (t + 1) + "g"); prev = a.grid; bm.recycle();
                btab++;
                nextBtab();
            }), GESTURE_SETTLE_MS);
        }

        /**
         * Статуя лорда (игрок 16.12): в «Зале специализации» нажать одну кнопку — «Навык специализации», узнанную по
         * шаблону (HelperScript.findButton); «Улучшить», «Сброс», стрелки профессий не нажимаются. Открылось окно
         * then_title — читать дерево (read lord), иначе снимок и закрыть.
         */
        private void pressButton(final int retry) {
            look((bm, a) -> {
                if (!same(a)) { skip(bm, "b_lost", "button_lost"); return; }
                final String btn = cur.optString("button");
                if (a.button == null) {
                    if (retry < LOOK_RETRY) { bm.recycle(); post(() -> pressButton(retry + 1), RETRY_MS); return; }
                    skip(bm, "nobutton", "nobutton"); return;
                }
                note(String.format(Locale.ROOT, "%s button %s %.2f", key, btn, a.button[2]));
                float fx = a.button[0] / a.w, fy = a.button[1] / a.h; bm.recycle();
                setStatus(name + ": «Навык специализации»");
                tapThen(fx, fy, () -> afterButton(0), wait);
            });
        }
        private void afterButton(final int retry) {
            look((bm, a) -> {
                String tt = cur.optString("then_title");
                boolean win = !a.exitDialog && !"CITY".equals(a.scene) && a.arrow != null && a.cross == null;
                if (!(win && tt.equals(a.title))) {
                    if (retry < LOOK_RETRY) { bm.recycle(); post(() -> afterButton(retry + 1), RETRY_MS); return; }
                    note(key + " after button title=" + a.title);
                    if (!win && !city(a) && !a.exitDialog) { unknown(bm, "b_unknown"); return; }
                    skip(bm, "b_other", "other:" + a.title); return;
                }
                anchor = a.arrow; anchorCross = false; title = tt;
                save(bm, base + "_b1"); prev = a.grid;
                if (!"lord".equals(cur.optString("read"))) { bm.recycle(); done(); return; }
                lordWalk = new LordReader.Walk(); lordShots = 0;
                lordStep(bm, a);
            });
        }
        LordReader.Walk lordWalk; int lordShots;
        /** Дерево лорда: решение по кадру — LordReader.Walk (проверен в HelperScriptTest); здесь только свайпы. */
        private void lordStep(Bitmap bm, Analysis a) {
            LordReader.Walk.Act act = lordWalk.next(a.lord, a.w, a.h);
            note(key + " lord " + (a.lord == null ? "-" : a.lord.toString()));
            if (act.kind != LordReader.Walk.DRAG) { bm.recycle(); lordFlush(); done(); return; }
            if (lordShots++ > 0) save(bm, base + "_l" + lordShots);
            bm.recycle();
            float[] s0 = frac(act.x / a.w, act.y / a.h), s1 = frac(act.x / a.w, act.y1 / a.h);
            setStatus(name + ": дерево навыков, " + act.why);
            touch(s0[0], s0[1], s1[0], s1[1], 900, 350, () -> post(() -> look((bm2, a2) -> {
                if (!same(a2)) { lordFlush(); skip(bm2, "l_lost", "lord_lost"); return; }
                lordStep(bm2, a2);
            }), 700)); // медленно и с задержкой — без инерции
        }
        private void lordFlush() {
            if (lordWalk == null) return;
            note(key + " lord: " + lordWalk.acc.summary());
            try { JSONObject v = lordWalk.acc.json(); if (v != null) storeRoute("lord", null, v); }
            catch (Exception e) { note(key + " lord: " + e); }
            lordWalk = null;
        }

        /**
         * Зал реликвий и Лаборатория (игрок 16.12: «прочитать весь профиль»; «заходить в каждую ветку или реликвию —
         * только если общий снимок не распознан»). Кадры склеиваются по вкладке, которую показывает экран (не по
         * нажатию); в профиль — account_route.relics.overview|ur|ssr|sr и account_route.lab, с дозаписью прошлого.
         */
        private void bldBegin() {
            bldEnd();
            relGal.clear(); openedKeys.clear(); opens = 0; unreadOpens = 0; trees = 0; frags = 0;
            treeRes.clear(); relBaseLv.clear(); relFrag.clear(); relFragRead.clear(); labBase = null; treeWalk = null;
            JSONObject rs = null;
            try { rs = ProfileDb.get(ctx).routeSummary(); } catch (RuntimeException ignored) { }
            if (rs != null && "lab".equals(title)) { JSONObject lt = rs.optJSONObject("lab_tree"); labBase = lt == null ? null : lt.optJSONObject("techs"); }
            if (rs != null && "relics".equals(title)) relBase(rs);
            if ("relics".equals(title)) { relOv = new RelicReader.OverviewAcc(); buildingRead = "relics"; }
            else if ("lab".equals(title)) { labAcc = new LabReader.Acc(); buildingRead = "lab"; }
            else if ("crow".equals(title)) { crowAcc = new CrowReader.Acc(); buildingRead = "crow"; }
        }
        private void bldFeed(Analysis a) {
            if (relOv != null && a.relicOv != null) relOv.add(a.relicOv);
            if (relOv != null && a.relicGal != null && a.relicTab != null) {
                RelicReader.GalleryAcc g = relGal.get(a.relicTab);
                if (g == null) { g = new RelicReader.GalleryAcc(a.relicTab); relGal.put(a.relicTab, g); }
                g.add(a.relicGal);
            }
            if (labAcc != null && a.labPage != null) labAcc.add(a.labPage);
            if (crowAcc != null && a.crowPage != null) crowAcc.add(a.crowPage);
        }
        private void bldEnd() {
            buildingRead = null;
            try {
                if (relOv != null) {
                    if (relOv.size() > 0) storeRoute("relics", "overview", relOv.json());
                    StringBuilder sb = new StringBuilder();
                    for (java.util.Map.Entry<String, RelicReader.GalleryAcc> e : relGal.entrySet()) {
                        int qi = "ur".equals(e.getKey()) ? 0 : "ssr".equals(e.getKey()) ? 1 : 2;
                        e.getValue().inferZeros(relOv.counts[qi]); // все полученные найдены — остальные не получены
                        JSONObject v = e.getValue().json();
                        sb.append(' ').append(e.getKey()).append('=').append(v.optInt("read")).append('/').append(v.optInt("of"));
                        if (v.optInt("read") > 0) storeMerged("relics", e.getKey(), v, "levels");
                    }
                    note(key + " relics: бонусов " + relOv.bonus.size() + ", мощь " + relOv.power + sb + ", открыто " + opens);
                    relicSumStore();
                }
                if (labAcc != null) {
                    JSONObject v = labAcc.json();
                    note(key + " lab: веток " + v.optInt("read") + "/" + v.optInt("of") + ", открыто " + opens + ", деревьев " + trees);
                    if (v.optInt("read") > 0) storeMerged("lab", null, v, "branches");
                    labTreeStore();
                }
                if (crowAcc != null) {
                    final JSONObject v = crowAcc.json();
                    note(key + " crow: кадров " + crowAcc.frames + ", " + (v == null ? "ничего" : v.toString()) + (crowAcc.conflict.isEmpty() ? "" : ", спорно " + crowAcc.conflict));
                    if (v != null) storeCrow(v);
                }
            } catch (Exception e) { note(key + " building: " + e); }
            relOv = null; labAcc = null; crowAcc = null; relGal.clear();
        }
        /**
         * Деревья веток → account_route.lab_tree.techs (имя ветки → levels {id: уровень}, read/of, sum/pct, pct_tile,
         * pct_ok). Ветки MAX и закрытые не открываются: у MAX все узлы на максимуме, у закрытой — нули. Прочих веток,
         * не открытых в этот раз, — прошлое чтение (дозапись).
         */
        private void labTreeStore() throws JSONException {
            LabTreeReader.Table tb = LabTreeReader.table(ctx);
            if (tb == null) return;
            for (java.util.Map.Entry<Integer, String> e : labAcc.vals.entrySet()) {
                if (labAcc.conflict.contains(e.getKey())) continue;
                LabTreeReader.Branch br = tb.byName(LabReader.BRANCHES[e.getKey()]);
                if (br == null || treeRes.containsKey(br.name)) continue;
                if ("max".equals(e.getValue()) || "locked".equals(e.getValue())) treeRes.put(br.name, LabTreeReader.all(br, "max".equals(e.getValue())));
                else if ("0%".equals(e.getValue())) treeRes.put(br.name, LabTreeReader.all(br, false).put("from", "zero"));
            }
            if (treeRes.isEmpty()) return;
            JSONObject t = new JSONObject();
            for (java.util.Map.Entry<String, JSONObject> e : treeRes.entrySet()) t.put(e.getKey(), e.getValue());
            storeMerged("lab_tree", null, new JSONObject().put("techs", t), "techs");
        }
        /**
         * Реликвии → account_route.relic_frag: frags (имя → [уровень, N, M]) — прочитанные в окне и выведенные из
         * «Обзора» однозначно (inferred); calc — «Детали бонусов» по таблице игры; match — все строки «Обзора» сошлись;
         * unknown — уровни с частями, у которых N не узнан (бонус по ним не выдумывается).
         */
        private void relicSumStore() throws JSONException {
            RelicBonus rb = RelicBonus.get(ctx);
            if (rb == null) return;
            java.util.Map<String, Integer> lv = relLevels();
            java.util.Map<String, String> ov = relOv.conflict.isEmpty() && !relOv.bonus.isEmpty() ? relOv.bonus : null;
            RelicBonus.Sum sm = rb.sum(lv, relFrag, ov);
            JSONObject fr = new JSONObject(), inf = new JSONObject(), calc = new JSONObject();
            for (java.util.Map.Entry<String, int[]> e : relFrag.entrySet()) {
                Integer L = lv.get(e.getKey()); RelicBonus.Relic r = rb.byName.get(e.getKey());
                if (L == null || r == null || L != e.getValue()[0] || r.parts(L) == 0) continue; // уровень с тех пор сменился
                fr.put(e.getKey(), new JSONArray().put(L).put(e.getValue()[1]).put(r.parts(L)));
            }
            for (java.util.Map.Entry<String, Integer> e : sm.inferred.entrySet()) {
                int L = lv.get(e.getKey());
                fr.put(e.getKey(), new JSONArray().put(L).put(e.getValue()).put(rb.byName.get(e.getKey()).parts(L)));
                inf.put(e.getKey(), e.getValue());
            }
            for (java.util.Map.Entry<String, String> e : sm.calc.entrySet()) calc.put(e.getKey(), e.getValue());
            JSONObject v = new JSONObject().put("frags", fr).put("calc", calc).put("match", sm.match);
            if (inf.length() > 0) v.put("inferred", inf);
            if (!sm.unknown.isEmpty()) v.put("unknown", new JSONArray(sm.unknown));
            if (!sm.mismatch.isEmpty()) v.put("mismatch", new JSONArray(sm.mismatch));
            if (relFragRead.size() > 0) v.put("windows", relFragRead.size());
            note(key + " relics: по таблице " + calc + (sm.match ? " — «Обзор» сошёлся" : ", неизвестно " + sm.unknown + ", не сошлось " + sm.mismatch) + ", выведено " + inf);
            storeRoute("relic_frag", null, v);
        }
        /** Нераспознанная плитка ветки (LabReader.Tile) или карточка реликвии (RelicReader.Card) этого кадра, которую стоит открыть; null — нечего. */
        private Object pickUnread(Analysis a) {
            if (labAcc != null && a.labPage != null) {
                if (unreadOpens < OPEN_MAX) for (LabReader.Tile t : a.labPage.unread) {
                    String k = LabReader.Acc.openKey(t);
                    if (openedKeys.contains(k) || !labAcc.wanted(t)) continue;
                    openedKeys.add(k); labAcc.unread++; unreadOpens++;
                    return t;
                }
                // процент ветки не сходится с базой — внутрь, читать каждое исследование
                if (trees < TREE_MAX) for (LabReader.Tile t : a.labPage.tiles) {
                    if (t.branch < 0 || !"pct".equals(t.state) || t.pct < 0) continue;
                    String k = "t" + t.branch;
                    if (openedKeys.contains(k) || !treeWanted(t.branch, t.pct)) continue;
                    openedKeys.add(k);
                    return t;
                }
            }
            if (relOv != null && a.relicGal != null && a.relicTab != null) {
                RelicReader.GalleryAcc g = relGal.get(a.relicTab);
                if (g != null && unreadOpens < OPEN_MAX) for (RelicReader.Card c : a.relicGal.unread) {
                    String k = a.relicTab + RelicReader.GalleryAcc.openKey(c);
                    if (openedKeys.contains(k) || !g.wanted(c)) continue;
                    openedKeys.add(k); g.opened++; unreadOpens++;
                    return c;
                }
                // уровень с частями, а «Детали бонусов» им не объяснены — окно реликвии (фрагменты «N/M»)
                if (g != null && frags < FRAG_MAX) for (RelicReader.Card c : a.relicGal.cards) {
                    if (!c.ok() || c.level <= 0) continue;
                    String nm = g.dict[c.idx], k = "f" + nm;
                    if (openedKeys.contains(k) || !relWanted(nm, c.level)) continue;
                    openedKeys.add(k); frags++;
                    return c;
                }
            }
            return null;
        }
        /** База ветки (прошлое чтение дерева) даёт другой процент, чем плитка обзора, — или базы нет. */
        private boolean treeWanted(int branch, int pct) {
            LabTreeReader.Table tb = LabTreeReader.table(ctx);
            LabTreeReader.Branch br = tb == null ? null : tb.byName(LabReader.BRANCHES[branch]);
            if (br == null || pct == 0) return false; // 0% — все узлы нули, заходить незачем (как закрытая)
            JSONObject b = labBase == null ? null : labBase.optJSONObject(br.name);
            return LabTreeReader.basePct(br, b == null ? null : b.optJSONObject("levels")) != pct;
        }
        /** Уровни реликвий: прошлое чтение, поверх — этот заход. */
        private java.util.Map<String, Integer> relLevels() {
            java.util.Map<String, Integer> lv = new java.util.TreeMap<>(relBaseLv);
            for (RelicReader.GalleryAcc g : relGal.values())
                for (java.util.Map.Entry<Integer, Integer> e : g.levels.entrySet()) if (!g.conflict.contains(e.getKey())) lv.put(g.dict[e.getKey()], e.getValue());
            return lv;
        }
        private boolean relWanted(String name, int level) {
            RelicBonus rb = RelicBonus.get(ctx);
            if (rb == null || relFragRead.contains(name)) return false;
            java.util.Map<String, Integer> lv = relLevels(); lv.put(name, level);
            return rb.wantWindow(name, level, lv, relFrag, relOv.conflict.isEmpty() ? relOv.bonus : null);
        }
        private void relBase(JSONObject rs) {
            JSONObject r = rs.optJSONObject("relics");
            for (String q : new String[]{"ur", "ssr", "sr"}) {
                JSONObject g = r == null ? null : r.optJSONObject(q), lv = g == null ? null : g.optJSONObject("levels");
                if (lv != null) for (java.util.Iterator<String> it = lv.keys(); it.hasNext(); ) { String k = it.next(); relBaseLv.put(k, lv.optInt(k)); }
            }
            JSONObject f = rs.optJSONObject("relic_frag"), fr = f == null ? null : f.optJSONObject("frags");
            if (fr != null) for (java.util.Iterator<String> it = fr.keys(); it.hasNext(); ) {
                String k = it.next(); JSONArray v = fr.optJSONArray(k);
                if (v != null && v.length() >= 2) relFrag.put(k, new int[]{v.optInt(0), v.optInt(1)});
            }
        }
        /**
         * Открыть нераспознанное (одно за раз): нажать, прочитать открывшееся окно (заголовок ветки; имя и «Уровень:»
         * реликвии), закрыть стрелкой или крестиком, убедиться, что вернулись в то же окно с той же картинкой, — и
         * дальше then. Ничего не открылось — сразу then; вернуться не вышло — снимок и закрыть всё (как потерю окна).
         * Кнопки окна («Получить», «Исследовать») не нажимаются.
         */
        private void openUnread(final Analysis a, final Runnable then) {
            final Object it = pickUnread(a);
            if (it == null) { then.run(); return; }
            final LabReader.Tile tile = it instanceof LabReader.Tile ? (LabReader.Tile) it : null;
            final RelicReader.Card card = it instanceof RelicReader.Card ? (RelicReader.Card) it : null;
            final String tabNow = a.relicTab;
            final float px0 = tile != null ? tile.cx : card.cx, py0 = tile != null ? tile.cy : card.cy;
            final int n = ++opens; final int[] before = a.grid;
            setStatus(name + ": открываю нераспознанное · " + n);
            note(String.format(Locale.ROOT, "%s open unread %d at %.0f,%.0f", key, n, px0, py0));
            tapThen(px0 / a.w, py0 / a.h, () -> look((bm, b) -> {
                if (b.exitDialog || city(b)) { skip(bm, "u" + n + "_lost", "open_lost"); return; }
                boolean opened = !same(b) || HelperScript.gridDiff(before, b.grid) >= 2.5;
                if (!opened) { bm.recycle(); note(key + " open " + n + ": ничего не открылось"); then.run(); return; }
                save(bm, base + "_u" + n);
                float[] c = tile != null ? b.arrow : b.cross;
                if (c == null && tile != null) { skip(bm, "u" + n + "_noarrow", "open_noclose"); return; }
                int br = readOpened(bm, b, tile, card, tabNow, n);
                // подсказка реликвии без ✕ (видео 16.12, кадр перед окном «Панацея»): нажатие по затемнению под ней
                final float fx = c != null ? c[0] / b.w : 0.5f, fy = c != null ? c[1] / b.h : 0.96f;
                if (c == null) note(key + " open " + n + ": крестика нет — нажатие по затемнению внизу");
                final Runnable close = () -> closeOpened(a, then, before, fx, fy, n);
                LabTreeReader.Table tb = tile != null && br >= 0 ? LabTreeReader.table(ctx) : null;
                LabTreeReader.Branch lb = tb == null ? null : tb.byName(LabReader.BRANCHES[br]);
                if (lb != null && "pct".equals(tile.state) && tile.pct >= 0 && trees < TREE_MAX && treeWanted(br, tile.pct)) {
                    trees++; openedKeys.add("t" + br);
                    treeWalk = new LabTreeReader.Walk(lb); treeName = lb.name; treePct = tile.pct; treeShots = 0;
                    note(key + " open " + n + ": ветка «" + lb.name + "» " + tile.pct + "% не сходится с базой — читаю узлы");
                    treeStep(bm, b, n, close);
                    return;
                }
                bm.recycle();
                close.run();
            }), wait);
        }
        /**
         * Дерево ветки: решение по кадру — LabTreeReader.Walk (проверен в HelperScriptTest); здесь только медленные
         * свайпы в промежутке между колонками. «Исследовать» не нажимается: касаний, кроме свайпов, нет.
         */
        private void treeStep(Bitmap bm, Analysis a, final int n, final Runnable after) {
            int w = bm.getWidth(), h = bm.getHeight();
            int[] px = new int[w * h];
            bm.getPixels(px, 0, w, 0, 0, w, h);
            LabTreeReader.Page p = LabTreeReader.page(bm, px, a.arrow);
            LabTreeReader.Walk.Act act = treeWalk.next(p, w, h);
            note(key + " tree " + n + " " + p);
            if (act.kind != LabTreeReader.Walk.DRAG) { bm.recycle(); treeFlush(n, act.why); after.run(); return; }
            if (treeShots++ > 0) save(bm, base + "_u" + n + "_t" + treeShots);
            bm.recycle();
            float[] s0 = frac(act.x / a.w, act.y / a.h), s1 = frac(act.x / a.w, act.y1 / a.h);
            setStatus(name + ": ветка «" + treeName + "», " + act.why);
            touch(s0[0], s0[1], s1[0], s1[1], 900, 350, () -> post(() -> look((bm2, a2) -> {
                if (a2.exitDialog || city(a2) || a2.arrow == null) { treeFlush(n, "окно ветки пропало"); skip(bm2, "u" + n + "_tlost", "tree_lost"); return; }
                treeStep(bm2, a2, n, after);
            }), 700)); // медленно и с задержкой — без инерции
        }
        private void treeFlush(int n, String why) {
            if (treeWalk == null) return;
            LabTreeReader.Result r = treeWalk.res;
            note(key + " tree " + n + " «" + treeName + "»: " + why + "; " + (r == null ? "не прочитано " + treeWalk.acc.why : r.toString())
                + ", свайпов " + treeWalk.drags + (treeWalk.acc.breaks > 0 ? ", разрывов " + treeWalk.acc.breaks : ""));
            if (r != null) try {
                JSONObject v = r.json().put("pct_tile", treePct);
                if (r.complete()) v.put("pct_ok", r.pct() == treePct);
                treeRes.put(treeName, v);
            } catch (JSONException ignored) { }
            treeWalk = null;
        }
        /** Закрыть открытое окно стрелкой или крестиком и вернуться к тому же кадру списка (или повторить прокрутку). */
        private void closeOpened(final Analysis a, final Runnable then, final int[] before, float fx, float fy, final int n) {
            setStatus(name + ": закрываю открытое · " + n);
            final int t = tab, sc = scrolled;
            tapThen(fx, fy, () -> look((bm2, b2) -> {
                if (same(b2) && HelperScript.gridDiff(before, b2.grid) < 2.5) {
                    prev = b2.grid; bm2.recycle();
                    openUnread(a, then); // кадр тот же (сверено) — следующая нераспознанная в нём же, потом дальше
                    return;
                }
                if (!same(b2) || b2.exitDialog || city(b2)) { skip(bm2, "u" + n + "_back", "open_back"); return; }
                if (sc == 0) {
                    // отчёт 1.0.73 (17.12 13:59): то же окно, но поверх плиток всплыло «Получен сундук… от участника
                    // альянса» — кадр «не тот», и Лаборатория бросалась после второй ветки (11 из 18 не открыты, прокрутки
                    // не было). Список и так в начале — свежий кадр читается, и дальше с него.
                    note(key + " open " + n + ": кадр списка изменился (всплывающая строка?) — читаю заново");
                    prev = b2.grid; bldFeed(b2); bm2.recycle();
                    openUnread(b2, then);
                    return;
                }
                // Отчёт 1.0.71: после «←» из окна ветки игра показывает Лабораторию с начала списка — те же
                // проводки ещё раз, свежий кадр (читается заново) и дальше с него.
                bm2.recycle();
                note(key + " open " + n + ": список вернулся к началу — повторяю прокрутку " + sc);
                replay(t, sc, () -> look((bm3, b3) -> {
                    if (!same(b3) || b3.exitDialog || city(b3)) { skip(bm3, "u" + n + "_replay", "open_back"); return; }
                    prev = b3.grid; bldFeed(b3); bm3.recycle();
                    openUnread(b3, then);
                }));
            }), BACK_SETTLE_MS);
        }
        /** Числа открытого окна — в накопитель (ветка: название; реликвия: номер, уровень и фрагменты). Ветка — номер в BRANCHES (−1 — не ветка или не узнана). */
        private int readOpened(Bitmap bm, Analysis b, LabReader.Tile tile, RelicReader.Card card, String tab, int n) {
            RuTextOcrCnn ocr;
            try { ocr = RuTextOcrCnn.get(ctx); } catch (Exception e) { note(key + " open " + n + ": ocr " + e); return -1; }
            int w = bm.getWidth(), h = bm.getHeight();
            int[] px = new int[w * h];
            bm.getPixels(px, 0, w, 0, 0, w, h);
            StringBuilder dbg = new StringBuilder();
            if (tile != null && labAcc != null) {
                int br = tile.branch >= 0 ? LabReader.branchTitle(bm, px, b.arrow, ocr, -9, -9, dbg) : LabReader.branchTitle(bm, px, b.arrow, ocr, tile.ctxLo, tile.ctxHi, dbg);
                if (br >= 0 && tile.branch < 0) labAcc.put(br, tile);
                if (br >= 0 && tile.branch >= 0 && br != tile.branch) { note(key + " open " + n + " branch '" + dbg + "' ≠ плитка " + LabReader.BRANCHES[tile.branch]); return -1; }
                // отчёт 1.0.73 (17.12): заголовок «Полное развитие» прочитан как «плла иия» — ветка не читалась, хотя
                // нажата узнанная плитка. Не прочитан (а не другой) — ветка по плитке; дерево всё равно должно лечь на её таблицу
                if (br < 0 && tile.branch >= 0) { note(key + " open " + n + " branch '" + dbg + "' не прочитан — по плитке " + LabReader.BRANCHES[tile.branch]); return tile.branch; }
                note(key + " open " + n + " branch '" + dbg + "' → " + (br < 0 ? "?" : LabReader.BRANCHES[br]));
                return br;
            } else if (card != null && tab != null && relGal.get(tab) != null) {
                RelicReader.GalleryAcc g = relGal.get(tab);
                int[] r = RelicReader.window(bm, px, b.cross, ocr, g.dict, card.idx >= 0 ? card.idx - 1 : card.ctxLo, card.idx >= 0 ? card.idx + 1 : card.ctxHi, dbg);
                int idx = r[0]; // известное имя карточки должно совпасть с окном (кандидат один — она сама)
                int lv = r[1] >= 0 ? r[1] : card.level; // тёмная карточка (0): в окне «Уровень» может не быть
                if (idx >= 0 && lv >= 0) g.put(idx, lv);
                note(key + " open " + n + " relic '" + dbg + "' → " + (idx < 0 ? "?" : g.dict[idx]) + " lv " + lv);
                RelicBonus rb = idx >= 0 && lv > 0 ? RelicBonus.get(ctx) : null;
                RelicBonus.Relic rel = rb == null ? null : rb.byName.get(g.dict[idx]);
                int tc = rel == null ? 0 : rel.parts(lv);
                if (tc > 0) {
                    // фрагменты уровня «N/M» и строки бонусов окна: берутся, только если таблица игры даёт ровно эти строки
                    StringBuilder fd = new StringBuilder(), bd = new StringBuilder();
                    int[] f = RelicReader.fragments(bm, px, b.cross, ocr, tc, fd);
                    java.util.Map<String, String> shown = RelicReader.cardBonus(bm, px, b.cross, ocr, bd);
                    boolean ok = f != null && rb.matchesWindow(rel, lv, f[0], shown);
                    if (ok) { relFrag.put(rel.name, new int[]{lv, f[0]}); relFragRead.add(rel.name); }
                    note(key + " open " + n + " relic parts " + (f == null ? "?" : f[0] + "/" + f[1]) + " " + shown + (ok ? " — сходится с таблицей" : " — не принято") + " |" + fd);
                }
            }
            return -1;
        }

        /**
         * Резиденция (игрок 16.12): «Обзор» — каждое число «Характеристик выжившего», «Отправить» — уровни всех построек.
         * Кадры вкладки склеиваются ResidenceReader.Acc; в профиль (account_route.residence.overview|send) — в конце
         * вкладки и при потере окна (что успели склеить, с числом разрывов).
         */
        private void resBegin(int t) {
            resEnd();
            JSONArray tk = cur.optJSONArray("tab_keys");
            String k = "survivors".equals(title) && tk != null ? tk.optString(t, "") : "";
            if ("overview".equals(k)) resOv = ResidenceReader.overviewAcc();
            else if ("send".equals(k)) resSnd = ResidenceReader.sendAcc();
            else return;
            resKey = k; residenceTab = k;
        }
        private void resFeed(Analysis a) {
            if (resOv != null && a.resOverview != null) resOv.add(a.resOverview);
            if (resSnd != null && a.resSend != null) resSnd.add(a.resSend);
        }
        private void resEnd() {
            residenceTab = null;
            if (resKey == null) return;
            try {
                JSONObject v = resOv != null ? ResidenceReader.overviewJson(resOv) : ResidenceReader.sendJson(resSnd);
                int n = v.optInt(resOv != null ? "rows" : "levels", 0);
                note(key + " " + resKey + ": " + n + " чисел, не прочитано " + v.optInt("unread") + ", разрывов " + v.optInt("gaps"));
                if (n > 0) storeResidence(resKey, v);
            } catch (Exception e) { note(key + " " + resKey + ": " + e); }
            resOv = null; resSnd = null; resKey = null;
        }

        /**
         * Резиденция в профиль с дозаписью: здания прошлого чтения, которых в этом нет (не попали в кадр, окно
         * потеряно на середине), остаются ("old": 1, счёт — "kept"). Отчёт 1.0.72: шесть чисел затёрли 53.
         */
        private void storeResidence(final String tabKey, final JSONObject v) {
            final long now = System.currentTimeMillis();
            String change = ProfileDb.get(ctx).editRoot(root -> {
                JSONObject route = root.optJSONObject("account_route"), sec = route == null ? null : route.optJSONObject("residence");
                ResidenceReader.mergeKept(sec == null ? null : sec.optJSONObject(tabKey), v);
                return RouteReader.apply(root, "residence", tabKey, v, now);
            });
            if (change != null) { routeReads++; note("route residence/" + tabKey); }
        }

        /** Ключ вкладки, строки которой раскрываются (open.expand + tab_keys battle/economy); null — обычная прокрутка. */
        private String expandKey(int t) {
            JSONArray ex = cur.optJSONArray("expand"), tk = cur.optJSONArray("tab_keys");
            if (ex == null || tk == null || !"boost".equals(title)) return null;
            for (int i = 0; i < ex.length(); i++) if (ex.optInt(i, -1) == t) return BoostReader.list(tk.optString(t)) == null ? null : tk.optString(t);
            return null;
        }

        /**
         * «Усиление» → «Битва»/«Экономика» (игрок 16.12: «заходить, раскрывать списки и прокручивать и считывать данные»).
         * Что делать по снимку, решает BoostReader.Walk (проверен симуляцией в HelperScriptTest); здесь — только жесты.
         * Нажимается лишь синяя кнопка строки, узнанной по списку этой вкладки; ничего другого в окне не нажимается.
         */
        private final class Expand {
            final BoostReader.Walk walk; final int t; final Runnable then; int shots;
            Expand(String key, int t, Runnable then) { walk = new BoostReader.Walk(key).prior(stored(key)).vip(vipLevel()); this.t = t; this.then = then; }
            /** Уровень VIP из базы (account_route.vip — значок города, шаг profile в начале обхода); -1 — не прочитан. */
            private int vipLevel() {
                try {
                    JSONObject r = ProfileDb.get(ctx).routeSummary(), v = r == null ? null : r.optJSONObject("vip");
                    // VIP не действует (окно: «Активировать», или время по базе вышло) — доля VIP в строках не предсказывается
                    return v == null || !VipWindow.active(v, System.currentTimeMillis()) ? -1 : v.optInt("level", -1);
                } catch (RuntimeException e) { return -1; }
            }
            /** Прошлый обход вкладки из базы: строки с тем же значением не раскрываются (игрок 16.12). */
            private JSONObject stored(String key) {
                try {
                    JSONObject r = ProfileDb.get(ctx).routeSummary(), b = r == null ? null : r.optJSONObject("boost");
                    return b == null ? null : b.optJSONObject(key);
                } catch (RuntimeException e) { return null; }
            }

            void step() {
                if (stopped) return;
                boostTab = walk.key;
                look((bm, a) -> {
                    boostTab = null;
                    if (!same(a)) { flush(); skip(bm, "t" + (t + 1) + "_x_lost", "expand_lost"); return; }
                    BoostReader.Walk.Act act = walk.next(a.boost, a.w / 720f);
                    String tag = base + "_t" + (t + 1);
                    if (act.shot != null && shots < 12) { shots++; save(bm, tag + "_" + act.shot); }
                    bm.recycle();
                    float k = a.w / 720f;
                    switch (act.kind) {
                        case BoostReader.Walk.RETRY: post(this::step, RETRY_MS); return;
                        case BoostReader.Walk.TAP: {
                            float fx = (a.cross[0] + BoostReader.BTN_TAP_X * k) / a.w, fy = act.y / (float) a.h;
                            setStatus(name + ": " + act.why);
                            tapThen(fx, fy, this::step, GESTURE_SETTLE_MS);
                            return;
                        }
                        case BoostReader.Walk.TAP2: { // свернуть строку и, когда панель ушла, раскрыть следующую
                            final float fx = (a.cross[0] + BoostReader.BTN_TAP_X * k) / a.w, fy0 = act.y / (float) a.h, fy1 = act.y1 / (float) a.h;
                            setStatus(name + ": " + act.why);
                            tapThen(fx, fy0, () -> tapThen(fx, fy1, this::step, GESTURE_SETTLE_MS), COLLAPSE_SETTLE_MS);
                            return;
                        }
                        case BoostReader.Walk.DRAG: {
                            float x = (a.cross[0] - 330 * k) / a.w;
                            float[] s0 = frac(x, act.y / (float) a.h), s1 = frac(x, act.y1 / (float) a.h);
                            setStatus(name + ": прокрутка списка");
                            touch(s0[0], s0[1], s1[0], s1[1], 900, 350, () -> post(this::step, 700)); // медленно и с задержкой — без инерции
                            return;
                        }
                        default: finish();
                    }
                });
            }
            private void flush() {
                JSONObject v = walk.result();
                if (v != null) storeRoute("boost", walk.key, v);
            }
            private void finish() {
                note(Visit.this.key + " expand " + walk.key + ": " + walk.summary());
                flush();
                then.run();
            }
        }
        /** То же окно: крестик/стрелка на месте и тот же заголовок (вкладки и прокрутки окно не меняют). */
        private boolean same(Analysis a) {
            if (a.exitDialog || "CITY".equals(a.scene)) return false;
            float[] p = anchorCross ? a.cross : a.arrow;
            if (p == null) return false;
            float k = a.w / 720f;
            if (Math.abs(p[0] - anchor[0]) > 24 * k || Math.abs(p[1] - anchor[1]) > 24 * k) return false;
            return title.isEmpty() || title.equals(a.title) || (btabPhase && a.cross == null);
        }

        // ---------- закрыть ----------
        private void closeAll(final Runnable then) {
            look((bm, a) -> {
                if (city(a)) { bm.recycle(); then.run(); return; }
                if (banner(a) && banners++ < BANNER_MAX) { // город, а рамку аватара закрыла бегущая строка — ждать, не нажимать
                    bm.recycle(); setStatus(name + ": жду, пока пройдёт бегущая строка"); post(() -> closeAll(then), BANNER_WAIT_MS); return;
                }
                if (++closes > CLOSE_MAX) { save(bm, base + "_stuck"); bm.recycle(); stop(false, name + ": окна не закрылись — остановлено, снимок сохранён"); return; }
                if (a.exitDialog) { bm.recycle(); note(key + " exit dialog → «Назад»"); back(() -> post(() -> closeAll(then), BACK_SETTLE_MS)); return; }
                float fx, fy; String what;
                if (a.cross != null) { fx = a.cross[0] / a.w; fy = a.cross[1] / a.h; what = "крестиком"; }
                else if (a.arrow != null) { fx = a.arrow[0] / a.w; fy = a.arrow[1] / a.h; what = "стрелкой «←»"; }
                else if (a.ring && a.emptySpot != null) { fx = a.emptySpot[0]; fy = a.emptySpot[1]; what = "пустым местом (кольцо)"; }
                else if (a.ticker && a.avatarTop >= 0 && tickerWaits < TICKER_WAITS) { // город под бегущей строкой (1.0.70)
                    tickerWaits++; closes--; bm.recycle(); setStatus(name + ": жду, пока пройдёт бегущая строка"); post(() -> closeAll(then), TICKER_WAIT_MS); return;
                }
                else { unknown(bm, "stuck"); return; }
                bm.recycle();
                setStatus(name + ": закрываю " + what);
                tapThen(fx, fy, () -> closeAll(then), BACK_SETTLE_MS);
            });
        }
        private void unknown(Bitmap bm, String tag) {
            save(bm, base + "_" + tag); bm.recycle();
            note(key + " " + tag);
            stop(false, name + ": экран не узнан — остановлено, снимок сохранён");
        }

        // ---------- служебное ----------
        private int lastW = 1, lastH = 1;
        private boolean city(Analysis a) { return "CITY".equals(a.scene) && a.avatarTop >= 0 && !a.exitDialog; }
        /** Город с интерфейсом, но рамка аватара не найдена (бегущая строка поверх неё) и ничего не открыто. */
        private boolean banner(Analysis a) { return "CITY".equals(a.scene) && a.avatarTop < 0 && !a.exitDialog && a.cross == null && a.arrow == null && !a.ring; }
        private void tapThen(float fx, float fy, final Runnable then, long settle) {
            float[] px = frac(fx, fy);
            touch(px[0], px[1], px[0], px[1], 60, 0, () -> post(then, settle));
        }
        private void look(final Looked done) {
            frame(bm -> analyze(bm, false, true, a -> { lastW = a.w; lastH = a.h; done.got(bm, a); }));
        }
    }

    /** После шага scene: кадр обязан оставаться той же сценой. Иначе — диагностический снимок и стоп. */
    private boolean sceneAllowed(Analysis a, Bitmap bm, String what) {
        if (stopped) { bm.recycle(); return false; }
        if (expectScene.isEmpty() || expectScene.equals(a.scene)) return true;
        note("lost " + what + " scene=" + a.scene);
        save(bm, cur.id + "_unexpected");
        bm.recycle();
        stop(false, "Экран сменился (" + sceneName(a.scene) + " вместо «" + sceneName(expectScene) + "») — остановлено, снимок сохранён");
        return false;
    }

    // ---------- кадр и анализ ----------

    private static final class Analysis {
        String scene = "UNKNOWN"; float[] destination; int[] grid; boolean exitDialog;
        float[] emptySpot; // ровный снег для закрытия кольца, доли кадра; null — нет
        List<BuildingPlates.Target> plates = new ArrayList<>();
        boolean[] noTap; // по подписи/картинке — сбор ресурсов или ворота отряда; null — модель зданий не загрузилась
        int[] types;     // тип здания для каждой подписи (BuildingId, 0 — не узнано)
        // ui (шаг profile): верх рамки аватара (-1 — интерфейса города нет), крестик окна в пикселях,
        // число уверенно прочитанных строк «Подробностей мощи» (0 — это не то окно)
        int avatarTop = -1; float[] cross, arrow; boolean ring; int powerRows; String powerErr;
        String vipNote; int vip = -1; // уровень со значка «VIP 11» под аватаром (только когда шаг profile попросил, wantVip), -1 — не прочитан
        boolean ticker; // бегущая строка сверху (золотые рамки полосы; отчёт 1.0.70 — и на 16:9)
        // 16.12 (шаг visit): заголовок окна из HelperScript.TITLE_NAMES ("" — не узнан), белая «›» справа,
        // центры кнопок кольца слева направо (пикселы кадра), камера на карте города (null — не искалась/нет эталона)
        String title = ""; float[] chevron; List<float[]> ringCenters = new ArrayList<>(); CityLocator.Fix fix;
        // 16.12 (RouteReader): уровни наставников вкладки Зала чести (пишет Visit — он знает вкладку); что записано в профиль
        Integer[] mentors; String routeStored; String statue; // statue — какая статуя Храма (warrior/ranger/warlock) или null
        BoostReader.Page boost; // список вкладки «Усиления» (только пока Visit раскрывает строки)
        // Резиденция (игрок 16.12): строки «Обзора» / плитки «Отправить» этого кадра (только пока Visit на этой вкладке)
        List<ResidenceReader.Item> resOverview; List<ResidenceReader.Slot> resSend;
        // Статуя лорда (16.12): кнопка «Навык специализации» в «Зале специализации» {x, y, корреляция}; кадр дерева
        float[] button; LordReader.Page lord;
        // Зал реликвий / Лаборатория (игрок 16.12, «прочитать весь профиль»): вкладка по пикселям и числа кадра
        String relicTab; RelicReader.Overview relicOv; RelicReader.Gallery relicGal; LabReader.Page labPage; CrowReader.Page crowPage;
        int w = 1, h = 1; // размер кадра: cross/arrow — в пикселях кадра, emptySpot — в долях
    }
    private interface FrameDone { void got(Bitmap bm); }
    private interface AnalysisDone { void got(Analysis a); }

    private final Object hideLock = new Object();
    private Object activeHide;

    private void frame(final FrameDone done) {
        if (!safe()) return;
        final Object owner;
        synchronized (hideLock) {
            if (stopped || activeHide != null) { stop(false, "Не удалось скрыть окно для снимка"); return; }
            Object o = new Object();
            if (!cb.onOverlayHide(o)) { stop(false, "Не удалось скрыть окно для снимка"); return; }
            activeHide = o; owner = o;
        }
        post(() -> grab(0, owner, done), HIDE_DELAY_MS);
    }
    private void endHide(Object owner) {
        synchronized (hideLock) { if (activeHide == owner) activeHide = null; cb.onOverlayRestore(owner); }
    }
    private void grab(final int attempt, final Object owner, final FrameDone done) {
        if (stopped) { endHide(owner); return; }
        boolean asked = CaptureService.grabTimedFrame((bm, at) -> {
            if (stopped) { if (bm != null) bm.recycle(); endHide(owner); return; }
            if (bm == null || HeroInspectorRunner.unusableFrame(bm)) {
                if (bm != null) bm.recycle();
                if (attempt < 3 && CaptureService.isReady() && !CaptureService.isVideoMode()) { post(() -> grab(attempt + 1, owner, done), 220); return; }
                endHide(owner); stop(false, "Кадр экрана не получен — остановлено"); return;
            }
            endHide(owner);
            done.got(bm);
        });
        if (!asked) { endHide(owner); stop(false, "Служба захвата экрана недоступна — остановлено"); }
    }
    /** Сцена + сетка яркости в рабочем потоке; результат и тот же кадр — снова в главном. */
    private void analyze(final Bitmap bm, final AnalysisDone done) { analyze(bm, false, done); }
    private void analyze(final Bitmap bm, final boolean plates, final AnalysisDone done) { analyze(bm, plates, false, done); }
    private void analyze(final Bitmap bm, final boolean plates, final boolean ui, final AnalysisDone done) { analyze(bm, plates, ui, false, done); }
    private void analyze(final Bitmap bm, final boolean plates, final boolean ui, final boolean locate, final AnalysisDone done) {
        Handler w = worker;
        boolean posted = w != null && w.post(() -> {
            final Analysis a = new Analysis();
            try {
                a.scene = SceneUiCnn.confirmedMainHudScene(bm);
                a.destination = SceneUiCnn.destinationTapPoint(bm);
                int bw = bm.getWidth(), bh = bm.getHeight();
                a.w = bw; a.h = bh;
                int[] px = new int[bw * bh];
                bm.getPixels(px, 0, bw, 0, 0, bw, bh);
                a.grid = HelperScript.lumaGrid(px, bw, bh);
                a.exitDialog = HelperScript.exitDialog(px, bw, bh);
                float[] spot = a.exitDialog ? null : HelperScript.emptySpot(px, bw, bh);
                if (spot != null) a.emptySpot = new float[]{spot[0] / bw, spot[1] / bh};
                if (plates) {
                    a.plates = BuildingPlates.plan(px, bw, bh);
                    a.types = new int[a.plates.size()];
                    try { a.noTap = BuildingId.get(ctx).noTap(px, bw, bh, a.plates, a.types); } catch (Exception e) { a.noTap = null; }
                }
                if (ui) {
                    a.avatarTop = HelperScript.avatarTop(px, bw, bh);
                    a.ticker = HeroScreen.hasScrollingTopBanner(bm);
                    a.cross = a.exitDialog ? null : HelperScript.closeCross(px, bw, bh);
                    a.arrow = a.exitDialog || a.cross != null ? null : HelperScript.backArrow(px, bw, bh);
                    if (a.avatarTop < 0 && a.cross == null && a.arrow == null && !a.exitDialog) a.ringCenters = HelperScript.ringButtonCenters(px, bw, bh);
                    a.ring = a.ringCenters.size() >= 2;
                    a.title = HelperScript.titleName(px, bw, bh, a.arrow, a.cross);
                    if (a.arrow != null) a.chevron = HelperScript.nextChevron(px, bw, bh);
                    if ("lord".equals(a.title)) a.button = HelperScript.findButton(px, bw, bh, "lord_skill");
                    if ("lord_tree".equals(a.title)) a.lord = LordReader.page(bm, px, bw, bh);
                    if (wantVip && "CITY".equals(a.scene) && a.avatarTop >= 0 && !a.exitDialog) {
                        try { VipBadge.Read vr = VipBadge.readFull(px, bw, bh, a.avatarTop, RuTextOcrCnn.get(ctx)); a.vip = vr.level; a.vipNote = vr.toString(); } catch (Exception e) { a.vip = -1; }
                    }
                    if (locate && "CITY".equals(a.scene) && a.avatarTop >= 0 && !a.exitDialog) {
                        try { a.fix = CityLocator.get(ctx).locate(px, bw, bh, CityLocator.uiTop(a.avatarTop, bw)); } catch (Exception e) { a.fix = null; }
                    }
                    if (a.cross != null && !"boost".equals(a.title)) {
                        // «Подробности мощи»: строки сверяются со словарём и суммой части — заодно пополняют профиль мощи
                        // Телефон 16.12 (1.0.72): строки прочитаны (13), но сбой записи в профиль обнулял их число — окно
                        // считалось «не опознанным» и обход мощи бросался. Сбой записи теперь отдельно, в журнал.
                        List<PowerDetailsReader.Item> rows = null;
                        try { rows = PowerDetailsReader.readPage(bm, RuTextOcrCnn.get(ctx)); } catch (Exception e) { a.powerErr = "read " + e; }
                        a.powerRows = rows == null ? 0 : rows.size();
                        if (a.powerRows > 0) try { PowerDetailsReader.store(ProfileDb.get(ctx), rows, System.currentTimeMillis()); } catch (Exception e) { a.powerErr = "store " + e; }
                    }
                    readRoute(bm, px, a); // после «Подробностей мощи»: их окно тоже с крестиком, профиль по нему не читается
                }
            } catch (Throwable e) { a.scene = "UNKNOWN"; a.plates = new ArrayList<>(); a.noTap = null; }
            if (!main.post(() -> {
                if (stopped) { bm.recycle(); return; }
                if (journal != null) journal.look(System.currentTimeMillis(), StepJournal.seen(a.scene, a.exitDialog, a.avatarTop, a.ticker,
                        a.cross != null, a.arrow != null, a.ringCenters.size(), a.title), bm);
                done.got(a);
            })) bm.recycle();
        });
        if (!posted) { bm.recycle(); stop(false, "Рабочий поток скрипта остановлен"); }
    }
    /**
     * Числа окон маршрута → профиль сразу (16.12, RouteReader): статуи, «Обзор» выживших, профиль командира. Наставники
     * только разбираются здесь, а пишет их Visit (вкладка известна ему). Сомнительное RouteReader не возвращает.
     */
    private void readRoute(Bitmap bm, int[] px, Analysis a) {
        try {
            if (a.exitDialog || "CITY".equals(a.scene)) return;
            RuTextOcrCnn ocr;
            try { ocr = RuTextOcrCnn.get(ctx); } catch (Exception e) { ocr = null; }
            JSONObject v = null; String section = null, sub = null;
            if ("temple".equals(a.title)) { a.statue = RouteReader.statueKind(px, a.w, a.h, a.arrow); v = RouteReader.statue(bm, px, a.arrow, ocr); section = "statues"; if (v != null) { sub = v.optString("statue"); v.remove("statue"); } }
            else if ("survivors".equals(a.title)) {
                String rt = residenceTab;
                if ("send".equals(rt)) a.resSend = ResidenceReader.send(bm, px, a.arrow, ocr);
                else { // лента мощи/числа выживших — сверху «Обзора»; строки «Характеристик» — пока Visit листает «Обзор»
                    v = RouteReader.survivors(bm, a.arrow, ocr); section = "survivors";
                    if ("overview".equals(rt)) a.resOverview = ResidenceReader.overview(bm, px, a.arrow, ocr);
                }
            }
            else if ("hall".equals(a.title)) a.mentors = RouteReader.mentors(bm, a.arrow);
            else if ("relics".equals(a.title) && "relics".equals(buildingRead)) {
                a.relicTab = RelicReader.screen(px, a.w, a.h, a.arrow);
                if ("overview".equals(a.relicTab)) a.relicOv = RelicReader.overview(bm, px, a.arrow, ocr);
                else if (a.relicTab != null) a.relicGal = RelicReader.gallery(bm, px, a.arrow, ocr, a.relicTab);
            }
            else if ("lab".equals(a.title) && "lab".equals(buildingRead)) a.labPage = LabReader.page(bm, px, a.arrow, ocr);
            else if ("crow".equals(buildingRead) && ("crow".equals(a.title) || a.title.isEmpty() && a.cross == null)) a.crowPage = CrowReader.page(bm, px, ocr); // «Чертёж эпиграфа» — свой заголовок (не «crow»): узнаётся по полосе вкладок и этапам
            else if ("boost".equals(a.title)) { String tab = boostTab; if (tab != null) a.boost = BoostReader.page(bm, px, a.cross, ocr, tab); }
            else if (a.cross != null && a.title.isEmpty() && a.powerRows == 0) { v = RouteReader.profile(bm, px, a.cross, ocr); section = "profile"; }
            if (v != null) a.routeStored = storeRoute(section, sub, v);
        } catch (Exception e) { a.routeStored = null; }
    }
    private String storeRoute(final String section, final String sub, final JSONObject v) {
        final long now = System.currentTimeMillis();
        String change = ProfileDb.get(ctx).editRoot(root -> RouteReader.apply(root, section, sub, v, now));
        if (change != null) { routeReads++; note("route " + section + (sub == null ? "" : "/" + sub)); }
        return change;
    }
    private int routeReads;
    /** Шаг profile читает значок VIP на кадрах города (16.12); в остальных шагах не тратит время. */
    private volatile boolean wantVip;
    /** Вкладка «Усиления», список которой сейчас раскрывает Visit (battle/economy); null — списки не читаются. */
    private volatile String boostTab;
    /** Вкладка Резиденции, которую сейчас листает Visit (overview/send — tab_keys); null — плитки не читаются. */
    private volatile String residenceTab;
    /** Здание, числа которого сейчас читает Visit (relics/lab/crow); null — кадры этих окон не разбираются. */
    private volatile String buildingRead;
    /**
     * В профиль с дозаписью: значения поля field, которых в этом чтении нет (плитка не попала в кадр), берутся из
     * прошлого чтения — проценты веток и уровни реликвий только растут, прошлое значение — нижняя граница. Сколько
     * взято — "kept".
     */
    private String storeMerged(final String section, final String sub, final JSONObject v, final String field) {
        final long now = System.currentTimeMillis();
        String change = ProfileDb.get(ctx).editRoot(root -> {
            JSONObject route = root.optJSONObject("account_route"), prev = null;
            if (route != null) { JSONObject sec = route.optJSONObject(section); prev = sec == null ? null : sub == null ? sec : sec.optJSONObject(sub); }
            RouteReader.mergeKept(prev, v, field);
            return RouteReader.apply(root, section, sub, v, now);
        });
        if (change != null) { routeReads++; note("route " + section + (sub == null ? "" : "/" + sub)); }
        return change;
    }

    /** Гнездо ворона → account_route.crow; поля, которых нет в этом чтении (вкладка не прочиталась), — из прошлого. */
    private String storeCrow(final JSONObject v) {
        final long now = System.currentTimeMillis();
        String change = ProfileDb.get(ctx).editRoot(root -> {
            JSONObject route = root.optJSONObject("account_route");
            CrowReader.mergePrev(route == null ? null : route.optJSONObject("crow"), v);
            return RouteReader.apply(root, "crow", null, v, now);
        });
        if (change != null) { routeReads++; note("route crow"); }
        return change;
    }

    private void save(Bitmap bm, String key) {
        pendingSaves++;
        final StepJournal.Event je = journal == null ? null : journal.shot(System.currentTimeMillis(), key, journalJpeg(bm), bm);
        boolean queued = CaptureService.saveVerifiedFrame(bm, key, saved -> {
            pendingSaves--;
            if (saved) shots++; else saveFailures++;
            StepJournal.saved(je, saved);
            maybeFinish();
        });
        if (!queued) { pendingSaves--; saveFailures++; StepJournal.saved(je, false); }
    }
    /** Уменьшенная (½) копия снимка для отчёта по шагам; null — не удалось. */
    private static byte[] journalJpeg(Bitmap bm) {
        Bitmap sm = null;
        try {
            if (bm == null || bm.isRecycled()) return null;
            sm = Bitmap.createScaledBitmap(bm, Math.max(1, bm.getWidth() / 2), Math.max(1, bm.getHeight() / 2), true);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(48 * 1024);
            return sm.compress(Bitmap.CompressFormat.JPEG, 70, out) ? out.toByteArray() : null;
        } catch (RuntimeException | OutOfMemoryError e) { return null; }
        finally { if (sm != null && sm != bm) sm.recycle(); }
    }

    // ---------- жесты ----------

    /** Жест отменён касанием экрана: во время жеста панель не ловит нажатия, «Стоп» уходит в игру и отменяет жест. */
    static final String USER_TOUCH_STOP = "Остановлено тобой: касание экрана во время жеста (кнопка «Стоп» в этот момент отменяет жест)";
    /** Журнал шагов в записи «Скрипт …» (до 1.0.73 — 1500 знаков: конец обхода в отчёт не попадал). */
    static final int LOG_MAX = 8000;
    private final Object touchLock = new Object();
    private Object activeTouch;

    private void touch(final float x0, final float y0, final float x1, final float y1, final long ms, final long hold, final Runnable then) {
        if (journal != null && !stopped) {
            DisplayMetrics dm = metrics(); long now = System.currentTimeMillis();
            if (Math.abs(x1 - x0) < 8 && Math.abs(y1 - y0) < 8) journal.tap(now, x0, y0, dm.widthPixels, dm.heightPixels);
            else journal.swipe(now, x0, y0, x1, y1, ms, hold, dm.widthPixels, dm.heightPixels);
        }
        gestureGuarded(done -> AutoTapService.swipeHold(x0, y0, x1, y1, ms, hold, done), then);
    }
    private void pinchGesture(final float[][] s, final long ms, final Runnable then) {
        if (journal != null && !stopped) journal.pinch(System.currentTimeMillis(),
                Math.hypot(s[0][2] - s[1][2], s[0][3] - s[1][3]) < Math.hypot(s[0][0] - s[1][0], s[0][1] - s[1][1]));
        gestureGuarded(done -> AutoTapService.pinch(s[0], s[1], ms, done), then);
    }
    private interface Sender { boolean send(AutoTapService.Done done); }
    private void gestureGuarded(final Sender sender, final Runnable then) {
        if (!safe()) return;
        final Object owner = new Object();
        synchronized (touchLock) { if (stopped) return; activeTouch = owner; OverlayService.passTouches(true, owner); }
        post(() -> {
            if (stopped || !safe()) { endTouch(owner); return; }
            gestures++;
            boolean sent = sender.send(ok -> {
                endTouch(owner);
                if (stopped) return;
                if (!ok) {
                    // Игрок 17.12 (отчёт 1.0.73): «Я нажал стоп». Пока идёт жест, панель Помощника пропускает касания в
                    // игру (passTouches) — нажатие «Стоп» попадает в игру и отменяет жест. Это остановка игроком, а не сбой.
                    stop(false, USER_TOUCH_STOP); return;
                }
                then.run();
            });
            if (!sent) { endTouch(owner); stop(false, "Не удалось отправить жест в игру"); }
        }, 60);
    }
    private void endTouch(Object owner) {
        synchronized (touchLock) { if (activeTouch == owner) activeTouch = null; OverlayService.passTouches(false, owner); }
    }
    private void back(final Runnable then) {
        if (!safe()) return;
        gestures++;
        if (journal != null) journal.back(System.currentTimeMillis());
        if (!AutoTapService.back()) { stop(false, "Не удалось нажать «Назад»"); return; }
        then.run();
    }

    // ---------- служебное ----------

    private boolean safe() {
        if (stopped) return false;
        if (!AutoTapService.enabled()) { stop(false, "Служба спецвозможностей выключена — остановлено"); return false; }
        if (!CaptureService.isReady() || CaptureService.isVideoMode()) { stop(false, "Захват экрана недоступен или идёт запись видео — остановлено"); return false; }
        String fg = AutoTapService.foreground();
        if (fg == null || fg.isEmpty()) { stop(false, "Не понятно, какое приложение на экране — остановлено без действий"); return false; }
        if (!AutoRoute.GAME.equals(fg)) { stop(false, "Игра ушла с экрана (" + fg + ") — остановлено"); return false; }
        return true;
    }
    private DisplayMetrics metrics() { DisplayMetrics dm = new DisplayMetrics(); wm.getDefaultDisplay().getRealMetrics(dm); return dm; }
    private float[] frac(double fx, double fy) { DisplayMetrics dm = metrics(); return new float[]{(float) (fx * dm.widthPixels), (float) (fy * dm.heightPixels)}; }
    private void post(Runnable r, long delay) { if (!stopped && !main.postDelayed(r, delay)) stop(false, "Не удалось запланировать шаг скрипта"); }
    private void setStatus(String s) { status = s; if (journal != null) journal.step(System.currentTimeMillis(), s); main.post(() -> cb.onStatusChanged(s)); }
    private void note(String s) {
        if (log.length() < LOG_MAX) log.append(log.length() == 0 ? "" : "; ").append(s);
        if (journal != null) journal.note(System.currentTimeMillis(), s);
    }
    static String sceneName(String scene) {
        if ("CITY".equals(scene)) return "город";
        if ("WORLD_MAP".equals(scene)) return "карта мира";
        return "окно игры";
    }

    private boolean finalClean; private String finalMessage;
    private void stop(boolean clean, String msg) {
        if (journal != null && !stopped) journal.step(System.currentTimeMillis(), "Остановка: " + msg);
        synchronized (hideLock) {
            if (stopped) return;
            stopped = true;
            Object owner = activeHide; activeHide = null;
            if (owner != null) cb.onOverlayRestore(owner);
        }
        synchronized (touchLock) { Object o = activeTouch; activeTouch = null; if (o != null) OverlayService.passTouches(false, o); }
        status = msg; finalClean = clean; finalMessage = msg; finishing = true;
        main.post(() -> cb.onStatusChanged(msg));
        // Give queued JPEG writes a moment so the reported count and auto-send include them.
        main.postDelayed(() -> { pendingSaves = 0; maybeFinish(); }, 4000);
        maybeFinish();
    }
    private boolean delivered;
    private void maybeFinish() {
        if (!finishing || delivered || pendingSaves > 0) return;
        delivered = true;
        HandlerThread wt = workerThread; worker = null; workerThread = null;
        if (wt != null) wt.quitSafely();
        String summary = String.format(Locale.ROOT, "Скрипт %s v%d (%s): %s; снимков %d%s, жестов %d, в профиль записано %d; %s",
            script.id, script.version, script.source, finalMessage, shots, saveFailures == 0 ? "" : ", не сохранено " + saveFailures, gestures, routeReads, log);
        try { ProfileDb.get(ctx).addChange(summary); } catch (RuntimeException ignored) { }
        final String msg = finalMessage + (saveFailures == 0 ? "" : " · не сохранено снимков: " + saveFailures);
        final StepJournal j = journal;
        if (j == null) { main.post(() -> cb.onFinished(finalClean && saveFailures == 0, msg, shots)); return; }
        j.end(System.currentTimeMillis(), msg, finalClean && saveFailures == 0);
        final String head = String.format(Locale.ROOT, "Итог: %s. Снимков сохранено %d, жестов %d, в профиль записано %d.", msg, shots, gestures, routeReads);
        // Отчёт по шагам — файл steps_<скрипт>_… в папке снимков: уходит в архив вместе с ними (и в «Экспорт»)
        new Thread(() -> {
            boolean wrote = writeSteps(j, head);
            main.post(() -> cb.onFinished(finalClean && saveFailures == 0, msg, shots + (wrote ? 1 : 0)));
        }, "helper-steps-report").start();
    }
    private boolean writeSteps(StepJournal j, String head) {
        java.io.File tmp = null;
        try {
            java.io.File dir = ctx.getExternalFilesDir("scan");
            if (dir == null) return false;
            String id = script.id.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
            java.io.File out = new java.io.File(dir, "steps_" + id + "_" + System.currentTimeMillis() + "_" + java.util.UUID.randomUUID().toString().substring(0, 8) + ".html");
            tmp = new java.io.File(dir, out.getName() + ".tmp");
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(tmp)) { o.write(j.htmlBytes(head, java.util.TimeZone.getDefault())); }
            return tmp.renameTo(out);
        } catch (Exception | OutOfMemoryError e) { return false; }
        finally { if (tmp != null && tmp.exists()) tmp.delete(); }
    }
}
