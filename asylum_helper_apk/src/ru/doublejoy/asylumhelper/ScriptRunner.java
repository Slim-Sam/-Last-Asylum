package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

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
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WindowManager wm;
    private HandlerThread workerThread;
    private Handler worker;

    private volatile boolean stopped;
    private boolean finishing;
    private int stepIndex = -1, shots, pendingSaves, saveFailures, gestures, backs, probes;
    private String expectScene = "";
    private String status = "Запуск…";
    private long startedAt;
    private final StringBuilder log = new StringBuilder();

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
        note("start " + script.id + " v" + script.version + " (" + script.source + ")");
        setStatus("Запуск: " + script.title);
        if (!main.postDelayed(this::nextStep, 600)) { stop(false, "Не удалось запланировать скрипт"); return false; }
        return true;
    }

    void stopByUser() { stop(false, "Скрипт остановлен тобой"); }

    // ---------- шаги ----------

    private void nextStep() {
        if (stopped) return;
        if (System.currentTimeMillis() - startedAt > RUN_TIMEOUT_MS) { stop(false, "Скрипт идёт дольше 20 минут — остановлен"); return; }
        stepIndex++;
        if (stepIndex >= script.steps.length()) { stop(true, "«" + script.title + "» выполнен"); return; }
        final JSONObject st = script.steps.optJSONObject(stepIndex);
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
            default: stop(false, "Неизвестный шаг «" + op + "»"); // parse() already refuses these
        }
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
                save(bm, script.id + "_scene_fail");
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
            frame(bm -> analyze(bm, a -> { boolean ok = sceneAllowed(a, bm, script.id + "_pinch"); bm.recycle(); if (ok) pinchStep(st, done, a.grid); }));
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
                boolean ok = sceneAllowed(a, bm, script.id + "_pinch");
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
     * Нажимает ТОЛЬКО: аватар, число мощи и белый крестик окна. «Усиление!», лайки, правка имени, «Аккаунт»,
     * «Настройки» не нажимаются; список прокручивается проведением в левой половине окна, вдали от кнопок. Закрытие — крестиком (игрок 15.12); «Назад» —
     * только когда открыто окно без крестика (не на городе: там «Назад» спрашивает «Выйти из игры?»), окно выхода
     * закрывается одним «Назад» (= «Отмена»). Что-то пошло не так — снимок и переход к следующему шагу, если город
     * снова виден; иначе стоп.
     */
    private final class Profile {
        static final int CLOSE_MAX = 6, BACKS_MAX = 2;
        final JSONObject st; final String key; final int scrolls; final long wait;
        int closes, backsUsed, scrolled; int[] prev; float[] cross0;
        Profile(JSONObject st) { this.st = st; key = st.optString("key"); scrolls = st.optInt("scrolls", 4); wait = st.optLong("wait", 1800); }

        void begin() { find(0); }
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
                if (!"CITY".equals(a.scene) || a.avatarTop < 0) { save(bm, key + "_nopower"); bm.recycle(); finish("мощь под аватаром не видна"); return; }
                float[] p = HelperScript.powerTap(a.avatarTop, bm.getWidth());
                float fx = p[0] / bm.getWidth(), fy = p[1] / bm.getHeight(); bm.recycle();
                setStatus("Профиль: нажимаю общую мощь");
                tapThen(fx, fy, () -> onPower(0));
            });
        }
        private void onPower(final int retry) {
            look((bm, a) -> {
                note("power cross=" + (a.cross != null) + " rows=" + a.powerRows);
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
                if ("CITY".equals(a.scene) && a.avatarTop >= 0 && !a.exitDialog) { bm.recycle(); then.run(); return; }
                if (++closes > CLOSE_MAX) { save(bm, key + "_stuck"); bm.recycle(); stop(false, "Профиль: окна не закрылись — остановлено, снимок сохранён"); return; }
                if (a.exitDialog) { bm.recycle(); note("profile exit dialog → «Назад»"); back(() -> post(() -> closeAll(then), BACK_SETTLE_MS)); return; }
                if (a.cross != null || a.arrow != null) {
                    float[] p = a.cross != null ? a.cross : a.arrow;
                    float fx = p[0] / bm.getWidth(), fy = p[1] / bm.getHeight(); bm.recycle();
                    setStatus(a.cross != null ? "Профиль: закрываю окно крестиком" : "Профиль: закрываю окно стрелкой «←»");
                    tapThen(fx, fy, () -> closeAll(then), BACK_SETTLE_MS);
                    return;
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

    /** После шага scene: кадр обязан оставаться той же сценой. Иначе — диагностический снимок и стоп. */
    private boolean sceneAllowed(Analysis a, Bitmap bm, String what) {
        if (stopped) { bm.recycle(); return false; }
        if (expectScene.isEmpty() || expectScene.equals(a.scene)) return true;
        note("lost " + what + " scene=" + a.scene);
        save(bm, script.id + "_unexpected");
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
        int avatarTop = -1; float[] cross, arrow; boolean ring; int powerRows;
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
    private void analyze(final Bitmap bm, final boolean plates, final boolean ui, final AnalysisDone done) {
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
                    a.cross = a.exitDialog ? null : HelperScript.closeCross(px, bw, bh);
                    a.arrow = a.exitDialog || a.cross != null ? null : HelperScript.backArrow(px, bw, bh);
                    a.ring = a.avatarTop < 0 && a.cross == null && a.arrow == null && !a.exitDialog && HelperScript.ringButtons(px, bw, bh);
                    if (a.cross != null) {
                        // «Подробности мощи»: строки сверяются со словарём и суммой части — заодно пополняют профиль мощи
                        try {
                            List<PowerDetailsReader.Item> rows = PowerDetailsReader.readPage(bm, RuTextOcrCnn.get(ctx));
                            a.powerRows = rows.size();
                            if (!rows.isEmpty()) PowerDetailsReader.store(ProfileDb.get(ctx), rows, System.currentTimeMillis());
                        } catch (Exception e) { a.powerRows = 0; }
                    }
                }
            } catch (Throwable e) { a.scene = "UNKNOWN"; a.plates = new ArrayList<>(); a.noTap = null; }
            if (!main.post(() -> { if (stopped) { bm.recycle(); return; } done.got(a); })) bm.recycle();
        });
        if (!posted) { bm.recycle(); stop(false, "Рабочий поток скрипта остановлен"); }
    }
    private void save(Bitmap bm, String key) {
        pendingSaves++;
        boolean queued = CaptureService.saveVerifiedFrame(bm, key, saved -> {
            pendingSaves--;
            if (saved) shots++; else saveFailures++;
            maybeFinish();
        });
        if (!queued) { pendingSaves--; saveFailures++; }
    }

    // ---------- жесты ----------

    private final Object touchLock = new Object();
    private Object activeTouch;

    private void touch(final float x0, final float y0, final float x1, final float y1, final long ms, final long hold, final Runnable then) {
        gestureGuarded(done -> AutoTapService.swipeHold(x0, y0, x1, y1, ms, hold, done), then);
    }
    private void pinchGesture(final float[][] s, final long ms, final Runnable then) {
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
                if (!ok) { stop(false, "Жест отменён системой — остановлено"); return; }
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
    private void setStatus(String s) { status = s; main.post(() -> cb.onStatusChanged(s)); }
    private void note(String s) { if (log.length() < 1500) log.append(log.length() == 0 ? "" : "; ").append(s); }
    static String sceneName(String scene) {
        if ("CITY".equals(scene)) return "город";
        if ("WORLD_MAP".equals(scene)) return "карта мира";
        return "окно игры";
    }

    private boolean finalClean; private String finalMessage;
    private void stop(boolean clean, String msg) {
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
        String summary = String.format(Locale.ROOT, "Скрипт %s v%d (%s): %s; снимков %d%s, жестов %d; %s",
            script.id, script.version, script.source, finalMessage, shots, saveFailures == 0 ? "" : ", не сохранено " + saveFailures, gestures, log);
        try { ProfileDb.get(ctx).addChange(summary); } catch (RuntimeException ignored) { }
        final String msg = finalMessage + (saveFailures == 0 ? "" : " · не сохранено снимков: " + saveFailures);
        main.post(() -> cb.onFinished(finalClean && saveFailures == 0, msg, shots));
    }
}
