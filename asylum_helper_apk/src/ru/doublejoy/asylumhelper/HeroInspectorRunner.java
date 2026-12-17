package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Android-исполнитель 11-шагового нейрообхода (HeroInspectorEngine).
 * Перед каждым захватом скрывает оверлей Помощника, пишет шаг «ДО» в DecisionReportStore
 * и протокол решений ProfileDb (+ мини-снимок CaptureService.saveMini), проверяет активный пакет игры,
 * выполняет действие через AutoTapService, подтверждает кадр «ПОСЛЕ» и сохраняет только
 * верифицированные профили героев в ProfileDb.
 */
final class HeroInspectorRunner {
    interface Callback {
        boolean onOverlayHide(Object owner);
        void onOverlayRestore(Object owner);
        void onStatusChanged(String status);
        void onFinished(boolean cleanFinish, String message, int heroesSaved);
    }

    private static final long HIDE_DELAY_MS = 240L;
    private static final long ACTION_SETTLE_MS = 720L;
    private static final int REPORT_ROLLOVER_STEPS = 450;
    private static final int REPORT_JPEG_MAX_W = 640;

    private final Context ctx;
    private final Callback cb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WindowManager wm;
    private HandlerThread workerThread;
    private Handler worker;

    private HeroInspectorEngine engine;
    private DecisionReportStore reportStore;
    private volatile String reportFailureReason = "";
    private String currentSessionId;
    private int currentSessionSteps = 0;
    private final String captureRunId = java.util.UUID.randomUUID().toString();
    private long capturedFrameNumber = 0; // Allocated at capture delivery, never at reuse/analysis.
    private long currentFrameId, currentFrameAcquiredAt;
    private boolean currentFrameReused;
    // A fresh capture can also be the previous action's result. It must
    // never serve as an independent proof for deleting that same evidence.
    private boolean currentFrameSharesPreviousOutcome;
    private volatile DeferredNextCapture deferredNextCapture;
    private static final class DeferredNextCapture {
        final int step; final HeroInspectorEngine.PlannedAction plan;
        DeferredNextCapture(int step,HeroInspectorEngine.PlannedAction plan) {this.step=step;this.plan=plan;}
    }
    private volatile int inFlightStepNum = -1;
    private int totalLoggedSteps = 0;

    private boolean cleanupSuccessfulScreens = true;
    private String inFlightMiniName;
    private PendingCleanup pendingCleanup;
    private HeroInspectorEngine.ScreenshotExpectation inFlightExpectation;
    // Current run only. No old reports or unrelated scan files are candidates.
    private final List<PendingCleanup> acceptedCleanup = new ArrayList<>();
    /** Находка 40: ВСЕ шаги текущего героя (и навигации до него) — подтверждённые, неподтверждённые
     * («captured») и мини-снимки ожиданий. Становятся кандидатами на очистку только когда этот же герой
     * целиком прочитан и записан в базу; ошибка чтения, пропуск без записи или стоп оставляют их в отчёте. */
    private final List<PendingCleanup> heroSegment = new ArrayList<>();
    private String lastQueuedMiniName;
    private final List<String> runReportSessions = new ArrayList<>();
    /** Находка 41: очистка по ходу обхода. Счётчик подтверждений новых героев, уже увиденный исполнителем,
     * и ошибки удаления мини-снимков по ходу (добавляются к итоговому сообщению). */
    private int seenHeroIdentityConfirmations = 0;
    private final java.util.concurrent.atomic.AtomicInteger liveCleanupFailures = new java.util.concurrent.atomic.AtomicInteger();

    private static final class PendingCleanup {
        final String session, mini;
        final int step;
        final HeroInspectorEngine.ScreenshotExpectation expected;
        final boolean verified;
        /** Основание очистки и герой; задаются один раз при принятии кандидата. */
        String reason, hero;
        PendingCleanup(String session, int step, String mini, HeroInspectorEngine.ScreenshotExpectation expected) {
            this(session, step, mini, expected, true);
        }
        PendingCleanup(String session, int step, String mini, HeroInspectorEngine.ScreenshotExpectation expected, boolean verified) {
            this.session = session; this.step = step; this.mini = mini; this.expected = expected; this.verified = verified;
        }
        /** Мини-снимок ожидания: шага отчёта у него нет. */
        static PendingCleanup miniOnly(String mini) { return new PendingCleanup(null, -1, mini, null, false); }
        boolean miniOnly() { return session == null; }
    }

    private void acceptCleanup(PendingCleanup item, String reason, String hero) {
        if (item.reason != null) return; // already accepted (e.g. by an independent next frame)
        item.reason = reason; item.hero = hero;
        acceptedCleanup.add(item);
    }

    /** The same hero was fully inspected AND written to the profile: every recorded step of its segment
     * is a successful step, whether or not its own after-frame could be checked. */
    private void acceptCompletedHeroSegment(JSONObject record) {
        String hero = record.optString("name", "");
        if (hero.isEmpty()) hero = record.optString("hero_code", "");
        if (hero.isEmpty()) hero = "?";
        for (PendingCleanup item : heroSegment) {
            if (item.miniOnly()) acceptCleanup(item, "completed_hero_segment", hero);
            else acceptCleanup(item, item.verified ? "completed_hero_verified" : "completed_hero_segment", hero);
        }
        heroSegment.clear();
    }

    /** Находка 43 (14.12): шаг, подтверждённый следующим кадром, но принадлежащий герою, который ещё не
     * записан (текущий сегмент), не удаляется: при стопе на этом герое должны остаться все его кадры
     * (на Шэдоу стоп оставил все снимки, кроме вкладки «Звёзды»). Он удаляется вместе с сегментом, если
     * герой будет записан. */
    private boolean heldByUnfinishedHero(PendingCleanup item) {
        return "expected_next_step_observed".equals(item.reason) && heroSegment.contains(item);
    }

    private int failedRetries(List<PendingCleanup> retry) {
        int n = 0;
        for (PendingCleanup item : retry) if (!heldByUnfinishedHero(item)) n++;
        return n;
    }

    /** Report JPEGs of one accepted candidate (a WAIT candidate has only a mini). Idempotent. */
    private static void pruneReportImages(DecisionReportStore store, PendingCleanup item) throws IOException {
        if (item.miniOnly()) return; // Wait frame: no report step, only its mini.
        if ("completed_hero_segment".equals(item.reason)) store.pruneCompletedHeroSegment(item.session, item.step, item.hero);
        else store.pruneConfirmedImages(item.session, item.step, item.expected.scene, item.reason, item.hero);
    }

    /** Находка 41: снимки удаляются по ходу обхода, как только на карточке подтверждён следующий новый
     * герой (портрет/имя, не повтор). К этому моменту предыдущий герой записан в базу и переход к
     * следующему состоялся. Только worker-поток (как запись отчёта); сессии отчёта остаются арендованы
     * до конца обхода, поэтому выгрузка не может застать отчёт посреди очистки. Неудачный кандидат
     * остаётся в списке и повторяется в конце обхода; ошибка удаления мини учитывается в итоге. */
    private void pruneAcceptedDuringRun() {
        if (!cleanupSuccessfulScreens || stopped || reportStore == null || acceptedCleanup.isEmpty()) return;
        final List<String> minis = new ArrayList<>();
        final List<PendingCleanup> retry = new ArrayList<>();
        int done = 0;
        String hero = null;
        for (PendingCleanup item : acceptedCleanup) {
            if (heldByUnfinishedHero(item)) { retry.add(item); continue; } // not a failure: waits for its hero
            try {
                pruneReportImages(reportStore, item);
                if (item.mini != null) minis.add(item.mini);
                done++;
                if (item.hero != null) hero = item.hero;
            } catch (Exception e) {
                retry.add(item); // finalizeRun retries it and counts a persistent failure
            }
        }
        acceptedCleanup.clear();
        acceptedCleanup.addAll(retry);
        if (!minis.isEmpty()) {
            boolean queued = CaptureService.deleteConfirmedCnnMinis(minis,
                name -> ProfileDb.get(ctx).markCnnScreenPruned(name),
                name -> {
                    liveCleanupFailures.incrementAndGet();
                    logCleanupProblem("Не удалось удалить мини-снимок: " + name);
                }, () -> { });
            if (!queued) {
                liveCleanupFailures.incrementAndGet();
                logCleanupProblem("Мини-снимки успешных шагов не удалены по ходу обхода: служба захвата недоступна");
            }
        }
        if (done > 0) journal("Очистка по ходу обхода: удалены снимки " + done + " успешных шагов"
            + (hero == null ? "" : " (последний записанный герой «" + hero + "»)")
            + (failedRetries(retry) == 0 ? "" : "; повтор в конце обхода: " + failedRetries(retry)));
    }

    private volatile boolean stopped = false;
    private final Object hideLock = new Object();
    private Object activeHide;
    private Object beginFrameHide() {
        synchronized (hideLock) {
            if (stopped || activeHide != null) return null;
            Object owner = new Object();
            if (!cb.onOverlayHide(owner)) return null;
            activeHide = owner;
            return owner;
        }
    }
    private void endFrameHide(Object owner) {
        if (owner == null) return;
        synchronized (hideLock) {
            if (activeHide == owner) activeHide = null;
            cb.onOverlayRestore(owner);
        }
    }
    private final Object touchLock = new Object();
    private Object activeTouchOwner;

    private boolean beginTouch(Object owner) {
        synchronized (touchLock) {
            if (stopped) return false;
            activeTouchOwner = owner;
            OverlayService.passTouches(true, owner);
            return true;
        }
    }
    private void endTouch(Object owner) {
        synchronized (touchLock) {
            if (activeTouchOwner == owner) activeTouchOwner = null;
            OverlayService.passTouches(false, owner);
        }
    }
    private void endActiveTouch() {
        synchronized (touchLock) {
            Object owner = activeTouchOwner;
            activeTouchOwner = null;
            if (owner != null) OverlayService.passTouches(false, owner);
        }
    }

    private String lastStatus = "Инициализация нейромоделей…";
    private int heroesSaved = 0;
    private final Set<String> countedHeroCodes = new HashSet<String>();

    HeroInspectorRunner(Context ctx, Callback cb) {
        this.ctx = ctx.getApplicationContext();
        this.cb = cb;
        this.wm = (WindowManager) this.ctx.getSystemService(Context.WINDOW_SERVICE);
    }

    String status() {
        return lastStatus;
    }

    boolean running() {
        return !stopped;
    }

    boolean start() {
        cleanupSuccessfulScreens = ctx.getSharedPreferences("script_settings", 0)
            .getBoolean("heroes_cleanup_success", true);
        try {
            SceneUiCnn sceneCnn = SceneUiCnn.get(ctx);
            HeroIdCnn heroCnn = HeroIdCnn.get(ctx);
            RuTextOcrCnn ocrCnn = RuTextOcrCnn.get(ctx);
            File eqDir = new File(ctx.getFilesDir(), "equipment_observations");
            EquipmentObservationStore eqStore = new EquipmentObservationStore(eqDir);
            VerifiedEquipmentCache eqCache = new VerifiedEquipmentCache(ctx.getFilesDir());
            this.engine = new HeroInspectorEngine(sceneCnn, heroCnn, ocrCnn, eqStore, eqCache);
            try {
                this.reportStore = new DecisionReportStore(ctx.getFilesDir());
            } catch (IOException e) {
                throw new IOException("Хранилище отчётов недоступно: " + e.getMessage(), e);
            }
            this.workerThread = new HandlerThread("helper-cnn-worker");
            this.workerThread.start();
            this.worker = new Handler(this.workerThread.getLooper());
        } catch (Throwable e) {
            String message = "Не удалось запустить нейрообход: " + e.getMessage();
            if (worker == null) {
                // Nothing has been dispatched or queued yet; report the real startup
                // failure instead of claiming that post-run cleanup failed.
                stopped = true;
                main.post(() -> cb.onFinished(false, message, heroesSaved));
            } else {
                stopInternal(false, message);
            }
            return false;
        }
        try {
            ProfileDb.get(ctx).addChange("Нейрообход CNN запущен; авторазрешение 96x128 → 144x192 → 192x256 при неуверенности; "
                + (cleanupSuccessfulScreens ? "снимки записанных героев удаляются по ходу обхода" : "очистка снимков выключена — сохраняются все снимки"));
        } catch (RuntimeException e) {
            // Verified heroes could not be saved either: refuse before the first gesture.
            stopInternal(false, "Профиль Помощника не сохраняется (" + e.getMessage()
                + ") — обход не запущен; освободи место на телефоне");
            return false;
        }
        updateStatus("Нейрообход запущен");
        requestNextCycle(120L);
        return true;
    }

    private boolean postWorker(Runnable task) {
        Handler w = this.worker;
        return w != null && w.post(task);
    }

    void stopByUser() {
        stopInternal(false, "Нейрообход остановлен игроком");
    }

    private void requestNextCycle(long delayMs) {
        if (stopped) return;
        boolean scheduled=main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (stopped) return;
                if (!checkEnvironmentSafe()) return;
                final Object hideOwner = beginFrameHide();
                if (hideOwner == null) { stopInternal(false,"Не удалось скрыть окно для захвата — обход остановлен"); return; }
                boolean hiddenCaptureScheduled=main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        grabAndStep(0, hideOwner);
                    }
                }, HIDE_DELAY_MS);
                if(!hiddenCaptureScheduled) {
                    endFrameHide(hideOwner);
                    stopInternal(false,"Не удалось запланировать следующий захват — обход остановлен");
                }
            }
        }, delayMs);
        if(!scheduled)stopInternal(false,"Не удалось запланировать следующий захват — обход остановлен");
    }

    private void grabAndStep(final int attempt, final Object hideOwner) {
        if (stopped) {
            endFrameHide(hideOwner);
            return;
        }
        boolean asked = CaptureService.grabTimedFrame(new CaptureService.TimedFrameDone() {
            @Override
            public void done(final Bitmap bitmap, final long acquiredAt) {
                if (stopped) {
                    if (bitmap != null) bitmap.recycle();
                    endFrameHide(hideOwner);
                    return;
                }
                if (bitmap == null) {
                    if (attempt < 3 && CaptureService.isReady() && !CaptureService.isVideoMode()) {
                        if (!main.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                grabAndStep(attempt + 1, hideOwner);
                            }
                        }, 220L)) {
                            endFrameHide(hideOwner);
                            stopInternal(false, "Не удалось повторить захват — нейрообход остановлен");
                        }
                        return;
                    }
                    endFrameHide(hideOwner);
                    stopInternal(false, "Кадр экрана не получен — нейрообход остановлен");
                    return;
                }
                endFrameHide(hideOwner);
                final long frameId = ++capturedFrameNumber;
                boolean posted = postWorker(new Runnable() {
                    @Override
                    public void run() {
                        processCapturedFrame(bitmap, frameId, acquiredAt, false);
                    }
                });
                if (!posted) {
                    bitmap.recycle();
                    stopInternal(false, "Рабочий поток нейрообхода остановлен");
                }
            }
        });
        if (!asked) {
            endFrameHide(hideOwner);
            stopInternal(false, "Служба захвата экрана недоступна — нейрообход остановлен");
        }
    }

    /** Reject demonstrably blank captures before any model, verification or game action.
     * This is a veto, not evidence that a non-blank image is a safe game screen. */
    static boolean unusableFrame(Bitmap frame) {
        if (frame == null || frame.isRecycled() || frame.getWidth() < 64 || frame.getHeight() < 64) return true;
        int w = frame.getWidth(), h = frame.getHeight();
        int[] row = new int[w];
        int minR = 255, minG = 255, minB = 255, maxR = 0, maxG = 0, maxB = 0;
        for (int y = 0; y < h; y++) {
            frame.getPixels(row, 0, w, 0, y, w, 1);
            for (int c : row) {
                int r = (c >>> 16) & 255, g = (c >>> 8) & 255, b = c & 255;
                minR = Math.min(minR, r); maxR = Math.max(maxR, r);
                minG = Math.min(minG, g); maxG = Math.max(maxG, g);
                minB = Math.min(minB, b); maxB = Math.max(maxB, b);
                if (Math.max(maxR, Math.max(maxG, maxB)) > 8
                        && (maxR - minR > 2 || maxG - minG > 2 || maxB - minB > 2)) return false;
            }
        }
        return true;
    }

    private void processCapturedFrame(Bitmap beforeBm, long frameId, long acquiredAt, boolean reused) {
        try {
            if (stopped) return;
            final int w = beforeBm.getWidth();
            final int h = beforeBm.getHeight();
            currentFrameId = frameId;
            currentFrameAcquiredAt = acquiredAt;
            currentFrameReused = reused;
            currentFrameSharesPreviousOutcome = false;
            // A capture retains its identity when reused after a gesture, even if
            // the report step number or wall clock has changed in the meantime.
            String srcRef = "cnn_live:" + captureRunId + ":frame:" + frameId;

            boolean invalidFrame=unusableFrame(beforeBm);
            byte[] sharedJpeg=null;
            DeferredNextCapture deferred=deferredNextCapture;
            if(deferred!=null) {
                if(reused || deferred.step!=inFlightStepNum)throw new IllegalStateException("Потеряна связь снимка с предыдущим действием");
                // This is the next normal frame, not a second capture. Close the
                // previous report atomically BEFORE planning or dispatching more.
                boolean verified=!invalidFrame && engine.screenshotExpectationObserved(inFlightExpectation,beforeBm,deferred.plan);
                sharedJpeg=compressJpeg(beforeBm);
                if(!finishReportCaptured(deferred.step,sharedJpeg,verified,
                        verified?"Целевой экран подтверждён следующим обычным кадром: " + deferred.plan.targetLabel:
                            "Следующий обычный кадр сохранён; результат действия не подтверждён: " + deferred.plan.targetLabel)) {
                    logStepToProfileDb(beforeBm,-1,"Кадр после действия",reportFailureMessage(),
                        "СТОП: не удалось сохранить результат шага",true,false);
                    main.post(() -> stopInternal(false,reportFailureMessage()));
                    return;
                }
                deferredNextCapture=null;
                currentFrameSharesPreviousOutcome=true;
                if(stopped)return;
            }
            if (invalidFrame) {
                String reason = "Пустой или одноцветный кадр захвата — обход остановлен без действий";
                int sNum = recordTerminalStep(sharedJpeg!=null?sharedJpeg:compressJpeg(beforeBm), w, h, "Непригодный кадр, модель не запускалась", reason, false);
                logStepToProfileDb(beforeBm, sNum, "Непригодный кадр, модель не запускалась", reason,
                    "СТОП: нажатия запрещены", true, false);
                String message = sNum > 0 ? reason : reason + ". " + reportFailureMessage();
                main.post(() -> stopInternal(false, message));
                return;
            }

            final HeroInspectorEngine.PlannedAction plan = engine.step(beforeBm, srcRef);
            // JPEG is diagnostic output only; step() above always sees the uncompressed captured bitmap.
            final JSONObject statError=engine.currentStatReadDiagnostic();
            final byte[] beforeJpeg = HeroInspectorEngine.ACT_WAIT.equals(plan.kind) && statError==null
                ? null : (sharedJpeg!=null?sharedJpeg:compressJpeg(beforeBm));
            int statErrorStep=-1;
            if (statError!=null) {
                // Never transfer rejected hero evidence to the next hero.
                heroSegment.clear();
                statErrorStep=recordStatReadError(beforeJpeg,w,h,plan,statError);
                if (statErrorStep<=0) throw new IllegalStateException("Ошибка характеристик не сохранена в отчёте — продолжение запрещено");
            }

            // Transactional hero writes: never publish a partial observation before
            // later chart/popup verification can reject it. Keep old verified DB data.
            if (plan.completedHeroRecord != null) {
                saveVerifiedHeroToProfile(plan.completedHeroRecord);
            }
            // Находка 41: the engine has just confirmed a NEW (not repeated) hero on its card.
            final int identityConfirmations = engine.heroIdentityConfirmations();
            final boolean nextHeroConfirmed = identityConfirmations != seenHeroIdentityConfirmations;
            seenHeroIdentityConfirmations = identityConfirmations;

            if (HeroInspectorEngine.ACT_STOP.equals(plan.kind)) {
                int sNum = recordTerminalStep(beforeJpeg, w, h, plan.seenSummary, plan.decisionReason);
                logStepToProfileDb(beforeBm, sNum, plan.seenSummary, plan.decisionReason, "СТОП: нажатия запрещены", true);
                // Finding 40: the engine may save the finished hero and stop on the NEXT navigation (e.g. the
                // right arrow is not confirmed). That hero's steps are successful; the stop frame stays.
                if (sNum > 0 && cleanupSuccessfulScreens && plan.completedHeroRecord != null)
                    acceptCompletedHeroSegment(plan.completedHeroRecord);
                final String stopMessage = sNum > 0 ? plan.decisionReason
                    : plan.decisionReason + ". " + reportFailureMessage();
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        stopInternal(false, stopMessage);
                    }
                });
                return;
            }

            if (HeroInspectorEngine.ACT_FINISH.equals(plan.kind)) {
                int sNum = recordTerminalStep(beforeJpeg, w, h, plan.seenSummary, plan.decisionReason);
                logStepToProfileDb(beforeBm, sNum, plan.seenSummary, plan.decisionReason, "ЗАВЕРШЕНО: " + plan.targetLabel, true);
                if (sNum > 0) cleanupPreviousSuccessfulStep(beforeBm, plan);
                if (sNum > 0 && cleanupSuccessfulScreens && plan.completedHeroRecord != null)
                    acceptCompletedHeroSegment(plan.completedHeroRecord);
                final boolean reportComplete = sNum > 0;
                final String finishMessage = reportComplete ? plan.decisionReason : reportFailureMessage();
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        stopInternal(reportComplete, finishMessage);
                    }
                });
                return;
            }

            if (HeroInspectorEngine.ACT_WAIT.equals(plan.kind)) {
                lastQueuedMiniName = null;
                logStepToProfileDb(beforeBm, statErrorStep, plan.seenSummary, plan.decisionReason, "ожидание " + plan.durationMs + " мс", true);
                // A wait inside a hero that is later completed is part of that success; a stat-error frame is not.
                if (cleanupSuccessfulScreens && statErrorStep <= 0 && lastQueuedMiniName != null && !stopped)
                    heroSegment.add(PendingCleanup.miniOnly(lastQueuedMiniName));
                if (nextHeroConfirmed) pruneAcceptedDuringRun();
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        updateStatus(plan.decisionReason);
                        requestNextCycle(plan.durationMs);
                    }
                });
                return;
            }

            // Действие tap / swipe / back: сначала записываем «ДО» в DecisionReportStore и протокол ProfileDb
            inFlightExpectation = engine.screenshotExpectation(plan, beforeBm);
            inFlightMiniName = null;
            final int stepNum = beginReportStep(beforeJpeg, w, h, plan);
            if (stepNum <= 0) {
                logStepToProfileDb(beforeBm, -1, plan.seenSummary, plan.decisionReason,
                    "СТОП: не удалось сохранить шаг отчёта; действие не отправлено", true);
                main.post(() -> stopInternal(false, reportFailureMessage()));
                return;
            }
            String tapDesc = HeroInspectorEngine.ACT_BACK.equals(plan.kind)
                ? ("BACK · " + plan.targetLabel)
                : String.format(Locale.ROOT, "%s (%.3f, %.3f) · %s", plan.kind.toUpperCase(Locale.ROOT), plan.x0, plan.y0, plan.targetLabel);
            logStepToProfileDb(beforeBm, stepNum, plan.seenSummary, plan.decisionReason, tapDesc, true);
            // Keep the confirming current frame durable before deleting its predecessor.
            if (stepNum > 0) cleanupPreviousSuccessfulStep(beforeBm, plan);
            // A completed record is emitted only after the engine accepted the hero;
            // its DB write above must also have succeeded. A skipped/rejected hero
            // has no completed record and must never donate evidence to the next.
            if (cleanupSuccessfulScreens && plan.completedHeroRecord != null) {
                acceptCompletedHeroSegment(plan.completedHeroRecord);
            } else if ("Стрелка следующего героя «>»".equals(plan.targetLabel)) {
                // Skipped after an error or a repeated transition: nothing here is proven by a saved hero.
                heroSegment.clear();
            }
            // The current frame is durable as this step's before.jpg; only now delete earlier evidence.
            if (nextHeroConfirmed) pruneAcceptedDuringRun();

            main.post(new Runnable() {
                @Override
                public void run() {
                    dispatchActionOnMain(plan, stepNum);
                }
            });
        } catch (final Throwable e) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    stopInternal(false, "Внутренняя ошибка нейрообхода: " + e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : (": " + e.getMessage())));
                }
            });
        } finally {
            beforeBm.recycle();
        }
    }

    private void dispatchActionOnMain(final HeroInspectorEngine.PlannedAction plan, final int stepNum) {
        if (stopped) {
            finishReportNotDispatched(stepNum, "Обход остановлен до отправки жеста");
            return;
        }
        if (!checkEnvironmentSafe()) {
            finishReportNotDispatched(stepNum, "Среда изменилась до отправки жеста — действие отменено");
            return;
        }
        updateStatus(plan.decisionReason);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);

        if (HeroInspectorEngine.ACT_BACK.equals(plan.kind)) {
            ProfileDb.get(ctx).addTap("CNN BACK · " + plan.targetLabel);
            boolean ok = AutoTapService.back();
            if (!ok) {
                finishReportNotDispatched(stepNum, "Системное действие «Назад» не отправлено");
                stopInternal(false, "Не удалось выполнить «Назад»");
                return;
            }
            afterGestureCompleted(stepNum, plan);
            return;
        }

        if (!normalizedGesture(plan)) {
            finishReportNotDispatched(stepNum, "Координаты жеста вне экрана или не числа — жест не отправлен");
            stopInternal(false, "Недопустимые координаты жеста — остановлено без касания");
            return;
        }
        final float px0 = plan.x0 * dm.widthPixels;
        final float py0 = plan.y0 * dm.heightPixels;
        final float px1 = plan.x1 * dm.widthPixels;
        final float py1 = plan.y1 * dm.heightPixels;
        ProfileDb.get(ctx).addTap(String.format(Locale.ROOT, "CNN %s (%.3f, %.3f) · %s",
            plan.kind.toUpperCase(Locale.ROOT), plan.x0, plan.y0, plan.targetLabel));

        // Критично: включаем FLAG_NOT_TOUCHABLE у плавающего окна Помощника на время жеста,
        // чтобы касание гарантированно прошло в игру, даже если плашка перекрывает точку (x, y).
        final Object touchOwner = new Object();
        if (!beginTouch(touchOwner)) {
            finishReportNotDispatched(stepNum, "Обход остановлен до отправки жеста");
            return;
        }
        boolean scheduled = main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (stopped) {
                    endTouch(touchOwner);
                    finishReportNotDispatched(stepNum, "Обход остановлен перед отправкой жеста");
                    return;
                }
                if (!checkEnvironmentSafe()) {
                    endTouch(touchOwner);
                    finishReportNotDispatched(stepNum, "Среда изменилась перед отправкой жеста — действие отменено");
                    return;
                }
                boolean sent = AutoTapService.gesture(px0, py0, px1, py1, plan.durationMs, new AutoTapService.Done() {
                    @Override
                    public void done(boolean ok) {
                        endTouch(touchOwner);
                        if (!ok) {
                            // Пока идёт жест, панель пропускает касания в игру: «Стоп» игрока отменяет жест (17.12).
                            finishReportNotDispatched(stepNum, "Жест отменён касанием экрана (вероятно, «Стоп»)");
                            stopInternal(false, "Остановлено тобой: касание экрана во время жеста (кнопка «Стоп» в этот момент отменяет жест)");
                            return;
                        }
                        afterGestureCompleted(stepNum, plan);
                    }
                });
                if (!sent) {
                    endTouch(touchOwner);
                    finishReportNotDispatched(stepNum, "AutoTapService отклонил отправку жеста");
                    stopInternal(false, "Не удалось отправить жест в игру");
                }
            }
        }, 60L);
        if (!scheduled) {
            endTouch(touchOwner);
            finishReportNotDispatched(stepNum, "Не удалось запланировать жест");
            stopInternal(false, "Не удалось запланировать жест — обход остановлен");
        }
    }

    private void afterGestureCompleted(int stepNum,HeroInspectorEngine.PlannedAction plan) {
        if(stopped) {finishReportUnverified(stepNum,"Обход остановлен после жеста");return;}
        if(AfterFramePolicy.usesNextFrame(plan.kind,plan.targetLabel)) {
            if(deferredNextCapture!=null || stepNum<=0 || stepNum!=inFlightStepNum) {
                stopInternal(false,"Не удалось связать действие с последующим кадром");return;
            }
            deferredNextCapture=new DeferredNextCapture(stepNum,plan);
            requestNextCycle(AfterFramePolicy.settleDelayMs(plan.kind,plan.targetLabel,ACTION_SETTLE_MS));
        } else confirmAfterFrame(stepNum,plan);
    }

    private void confirmAfterFrame(final int stepNum, final HeroInspectorEngine.PlannedAction plan) {
        if (stopped) {
            finishReportUnverified(stepNum, "Обход остановлен до захвата кадра «после»");
            return;
        }
        if (!main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (stopped) {
                    finishReportUnverified(stepNum, "Обход остановлен во время ожидания оседания экрана");
                    return;
                }
                final Object hideOwner = beginFrameHide();
                if (hideOwner == null) {
                    finishReportUnverified(stepNum, "Не удалось скрыть окно для снимка «после»");
                    stopInternal(false, "Не удалось скрыть окно после действия");
                    return;
                }
                if (!main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (stopped) {
                            endFrameHide(hideOwner);
                            finishReportUnverified(stepNum, "Обход остановлен перед снимком «после»");
                            return;
                        }
                        boolean asked = CaptureService.grabTimedFrame(new CaptureService.TimedFrameDone() {
                            @Override
                            public void done(final Bitmap afterBm, final long acquiredAt) {
                                endFrameHide(hideOwner);
                                if (stopped) { if (afterBm != null) afterBm.recycle(); return; }
                                if (afterBm == null) {
                                    finishReportFailed(stepNum, null, "Не получен кадр «после» действия");
                                    stopInternal(false, "Не удалось подтвердить экран после действия");
                                    return;
                                }
                                final long frameId = ++capturedFrameNumber;
                                boolean posted = postWorker(new Runnable() {
                                    @Override
                                    public void run() {
                                        boolean transferred = false;
                                        try {
                                            if (stopped) return;
                                            if (unusableFrame(afterBm)) {
                                                String reason = "Пустой или одноцветный кадр после действия — обход остановлен без дальнейших действий";
                                                boolean saved = finishReportCaptured(stepNum, compressJpeg(afterBm), false, reason);
                                                currentFrameId = frameId;
                                                currentFrameAcquiredAt = acquiredAt;
                                                currentFrameReused = false;
                                                logStepToProfileDb(afterBm, -1, "Непригодный кадр после действия", reason,
                                                    "СТОП: экран не подтверждён", true, false);
                                                String message = saved ? reason : reason + ". " + reportFailureMessage();
                                                main.post(() -> stopInternal(false, message));
                                                return;
                                            }
                                            boolean verified = engine.screenshotExpectationObserved(inFlightExpectation, afterBm, plan);
                                            boolean retain = inFlightExpectation != null && inFlightExpectation.retainEvidence;
                                            byte[] afterJpeg = compressJpeg(afterBm);
                                            if (!finishReportCaptured(stepNum, afterJpeg, verified,
                                                verified ? "Целевой экран подтверждён: " + plan.targetLabel
                                                    : "Жест выполнен; кадр после сохранён, цель пока не подтверждена: " + plan.targetLabel)) {
                                                // Best-effort diagnostic copy of the unresolved after-frame;
                                                // it is not a cleanup candidate or a second observation.
                                                currentFrameId = frameId;
                                                currentFrameAcquiredAt = acquiredAt;
                                                currentFrameReused = false;
                                                logStepToProfileDb(afterBm, -1, "Кадр после действия", reportFailureMessage(),
                                                    "СТОП: не удалось сохранить результат шага", true);
                                                main.post(() -> stopInternal(false, reportFailureMessage()));
                                                return;
                                            }
                                            if (AfterFramePolicy.reusable(plan.kind, plan.targetLabel, verified, retain,
                                                    acquiredAt, android.os.SystemClock.elapsedRealtime())) {
                                                transferred = scheduleAfterFrameReuse(afterBm, frameId, acquiredAt);
                                            }
                                        } catch (Throwable e) {
                                            finishReportUnverifiedSync(stepNum, "Ошибка проверки/сохранения кадра «после»: " + e.getMessage());
                                            main.post(() -> stopInternal(false, "Ошибка проверки или сохранения кадра после действия; обход остановлен"));
                                            return;
                                        } finally {
                                            if (!transferred) afterBm.recycle();
                                        }
                                        if (!transferred) main.post(new Runnable() {
                                            @Override
                                            public void run() {
                                                requestNextCycle(80L);
                                            }
                                        });
                                    }
                                });
                                if (!posted) {
                                    afterBm.recycle();
                                    stopInternal(false, "Рабочий поток остановлен после действия");
                                }
                            }
                        });
                        if (!asked) {
                            endFrameHide(hideOwner);
                            finishReportUnverified(stepNum, "Захват экрана выключился до проверки кадра «после»");
                            stopInternal(false, "Захват экрана выключен после действия");
                        }
                    }
                }, HIDE_DELAY_MS)) {
                    endFrameHide(hideOwner);
                    finishReportUnverified(stepNum, "Не удалось запланировать кадр «после»");
                    stopInternal(false, "Не удалось запланировать захват после действия");
                }
            }
        }, AfterFramePolicy.settleDelayMs(plan.kind,plan.targetLabel,ACTION_SETTLE_MS))) {
            finishReportUnverified(stepNum, "Не удалось запланировать ожидание после действия");
            stopInternal(false, "Не удалось запланировать ожидание после действия");
        }
    }

    /** Ownership transfers only when post succeeds; no cached frame survives a WAIT or another action. */
    private boolean scheduleAfterFrameReuse(final Bitmap frame, final long frameId, final long acquiredAt) {
        return main.post(new Runnable() {
            @Override public void run() {
                if (stopped || !checkEnvironmentSafe()) { frame.recycle(); return; }
                if (!AfterFramePolicy.fresh(acquiredAt, android.os.SystemClock.elapsedRealtime())) {
                    frame.recycle(); requestNextCycle(80L); return;
                }
                boolean posted = postWorker(new Runnable() {
                    @Override public void run() {
                        if (stopped || !AfterFramePolicy.fresh(acquiredAt, android.os.SystemClock.elapsedRealtime())) {
                            frame.recycle();
                            if (!stopped) main.post(new Runnable() {
                                @Override public void run() { requestNextCycle(80L); }
                            });
                            return;
                        }
                        // Same capture id: never invent a second independent optical observation.
                        processCapturedFrame(frame, frameId, acquiredAt, true);
                    }
                });
                if (!posted) { frame.recycle(); stopInternal(false, "Рабочий поток нейрообхода остановлен"); }
            }
        });
    }

    private boolean checkEnvironmentSafe() {
        if (!AutoTapService.enabled()) {
            stopInternal(false, "Служба спецвозможностей выключена — автопроход остановлен");
            return false;
        }
        if (!CaptureService.isReady() || CaptureService.isVideoMode()) {
            stopInternal(false, "Захват кадров недоступен или включена запись видео — автопроход остановлен");
            return false;
        }
        String fg = AutoTapService.foreground();
        if (fg == null || fg.isEmpty()) {
            stopInternal(false, "Не удалось определить приложение на переднем плане — автопроход остановлен без действий");
            return false;
        }
        if (!AutoRoute.GAME.equals(fg)) {
            stopInternal(false, "Игра ушла с переднего плана (" + fg + ") — автопроход немедленно остановлен");
            return false;
        }
        return true;
    }

    private void saveVerifiedHeroToProfile(JSONObject rec) {
        if (!rec.optBoolean("inspection_complete",false))
            throw new IllegalStateException("Незавершённый герой не может быть записан в базу");
        try {
            String code = rec.optString("hero_code", "");
            ProfileDb db = ProfileDb.get(ctx);
            JSONObject updated = db.upsertVerifiedHeroByName(
                code,
                rec.optInt("hero_id", 0),
                rec.optString("name", ""),
                rec.optString("rarity", ""),
                rec.optString("level", ""),
                rec.optString("bm", ""),
                rec.optString("attack", ""),
                rec.optString("health", ""),
                rec.optString("defense", ""),
                rec.optString("leadership", ""),
                rec
            );
            if (updated == null) throw new IllegalStateException("Подтверждённый герой не сохранён в профиле");
            if (updated != null) {
                boolean observed = rec.optBoolean("squad_observed", false);
                boolean applied = db.updateSquadFromHeroInspection(code, rec.optString("name", ""),
                    observed && rec.has("squad") ? rec.optString("squad", "") : null,
                    rec.optJSONObject("squad_observation"));
                if (observed && !applied) throw new IllegalStateException("Не удалось сохранить подтверждение отряда: "
                    + rec.optString("name", "") + " (" + code + ")");
            }
            if (updated != null && !code.isEmpty() && countedHeroCodes.add(code)) {
                heroesSaved++;
            }
        } catch (Exception error) {
            throw new IllegalStateException("Сохранение героя не завершено",error);
        }
    }

    private String miniName(long timestamp, int step) {
        // Counter and wall clock can repeat between runs; distinguish the owner.
        return "cnn_step_" + timestamp + "_" + step + "-" + captureRunId.replace("-", "") + ".jpg";
    }

    private void logStepToProfileDb(Bitmap beforeBm, int reportStepNum, String seen, String verdict, String tap, boolean withMini) {
        logStepToProfileDb(beforeBm, reportStepNum, seen, verdict, tap, withMini, true);
    }

    private void logStepToProfileDb(Bitmap beforeBm, int reportStepNum, String seen, String verdict, String tap, boolean withMini, boolean analyzed) {
        try {
            totalLoggedSteps++;
            JSONObject o = new JSONObject();
            o.put("t", new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date()));
            o.put("phase", "cnn");
            o.put("scene_model_input", analyzed ? engine.currentSceneInputTrace() : "not_analyzed_invalid_capture");
            o.put("frame_capture_id", currentFrameId);
            o.put("frame_origin", currentFrameReused ? "after_reused" : "fresh_capture");
            if(currentFrameSharesPreviousOutcome)o.put("frame_shared_with_previous_outcome",true);
            o.put("frame_age_ms", Math.max(0L, android.os.SystemClock.elapsedRealtime() - currentFrameAcquiredAt));
            if (currentSessionId != null) o.put("report_session", currentSessionId);
            if (reportStepNum > 0) o.put("report_step", reportStepNum);
            o.put("found", seen);
            o.put("verdict", verdict);
            o.put("tap", tap);
            JSONObject diagnostic=analyzed ? engine.currentSkillDiagnostic() : null;
            if(diagnostic!=null)o.put("skill_diagnostic",diagnostic);
            JSONObject statError=analyzed ? engine.currentStatReadDiagnostic() : null;
            if(statError!=null)o.put("stat_read_error",statError);
            o.put("stat_read_error_count",engine.statReadErrorCount());
            o.put("stat_read_skipped_count",engine.statReadSkippedCount());
            ProfileDb profile = ProfileDb.get(ctx);
            if (withMini && beforeBm != null && !beforeBm.isRecycled()) {
                String miniName = miniName(System.currentTimeMillis(), totalLoggedSteps);
                o.put("screen_pending", miniName);
                // Register first: the capture worker may complete before saveMini returns.
                profile.addStep(o);
                boolean queued = false;
                try { queued = CaptureService.saveMini(beforeBm, miniName, saved -> profile.finishMiniStep(o, miniName, saved)); }
                catch (Throwable ignored) { }
                if (queued) {
                    lastQueuedMiniName = miniName;
                    if (reportStepNum > 0) inFlightMiniName = miniName;
                } else profile.finishMiniStep(o, miniName, false);
                return;
            }
            profile.addStep(o);
        } catch (Exception ignored) {
        }
    }

    private void cleanupPreviousSuccessfulStep(Bitmap current, HeroInspectorEngine.PlannedAction next) {
        PendingCleanup previous = pendingCleanup;
        if (!cleanupSuccessfulScreens || previous == null || stopped || reportStore == null || currentFrameReused || currentFrameSharesPreviousOutcome) return;
        // Reusing the confirming after-frame is NOT an independent next-frame cleanup proof.
        // WAIT is not proof of success. Keep the candidate until a stable accepted step.
        if (HeroInspectorEngine.ACT_WAIT.equals(next.kind)) return;
        pendingCleanup = null;
        // Sensitive chart/skill evidence is collected at outcome time and is
        // eligible only after this SAME hero is fully verified and saved.
        if (previous.expected.retainEvidence) return;
        if (!engine.screenshotExpectationObserved(previous.expected, current, next)) return;
        acceptCleanup(previous, "expected_next_step_observed", null); // deleted at the next confirmed new hero or at stop (finding 41)
    }

    private synchronized boolean ensureReportSession() throws IOException {
        if (reportStore == null) return false;
        if (currentSessionId == null || currentSessionSteps >= REPORT_ROLLOVER_STEPS) {
            // Every part of the current run remains leased until post-run cleanup.
            currentSessionId = reportStore.createActiveSession();
            runReportSessions.add(currentSessionId);
            currentSessionSteps = 0;
            inFlightStepNum = -1;
        }
        return true;
    }

    /** Last gate before a planned tap/swipe: every point is a finite screen fraction. */
    static boolean normalizedGesture(HeroInspectorEngine.PlannedAction plan) {
        if (plan == null) return false;
        for (float v : new float[]{plan.x0, plan.y0, plan.x1, plan.y1})
            if (Float.isNaN(v) || Float.isInfinite(v) || v < 0f || v > 1f) return false;
        return true;
    }

    private String reportFailureMessage() {
        String reason = reportFailureReason;
        return "Отчёт не удалось сохранить" + (reason.isEmpty() ? "" : ": " + reason)
            + ". Обход остановлен; отправь накопленные отчёты и проверь свободное место.";
    }

    private synchronized int beginReportStep(byte[] beforeJpeg, int w, int h, HeroInspectorEngine.PlannedAction plan) {
        if (reportStore == null || beforeJpeg == null) {
            reportFailureReason = "хранилище или кадр недоступны";
            return -1;
        }
        try {
            if (!ensureReportSession()) { reportFailureReason = "хранилище недоступно"; return -1; }
            int num = reportStore.begin(
                currentSessionId, beforeJpeg, w, h,
                plan.seenSummary + ", model_input=" + engine.currentSceneInputTrace(), plan.decisionReason, plan.kind, plan.targetLabel,
                null, DecisionReportStore.gestureGeometry(plan.kind, plan.x0, plan.y0, plan.x1, plan.y1, plan.durationMs)
            );
            currentSessionSteps = num;
            inFlightStepNum = num;
            return num;
        } catch (IOException e) {
            reportFailureReason = e.getMessage() == null ? "ошибка записи" : e.getMessage();
            journal("Сбой записи шага отчёта CNN: " + reportFailureReason);
            inFlightStepNum = -1;
            return -1;
        }
    }

    private synchronized int recordStatReadError(byte[] jpeg,int w,int h,HeroInspectorEngine.PlannedAction plan,JSONObject diagnostic) {
        if(reportStore==null || jpeg==null)return -1;
        try {
            if(!ensureReportSession())return -1;
            int num=reportStore.begin(currentSessionId,jpeg,w,h,plan.seenSummary,plan.decisionReason,
                "none","Ошибка чтения характеристик — герой без записи",diagnostic);
            reportStore.finish(currentSessionId,num,"none",null,"not_applicable","Данные отклонены; продолжение только по свежему безопасному кадру");
            currentSessionSteps=num;inFlightStepNum=-1;
            return num;
        } catch(IOException e) {
            journal("Не удалось сохранить ошибку характеристик: "+e.getMessage());
            return -1;
        }
    }

    private int recordTerminalStep(byte[] beforeJpeg, int w, int h, String seen, String reason) {
        return recordTerminalStep(beforeJpeg, w, h, seen, reason, true);
    }

    private synchronized int recordTerminalStep(byte[] beforeJpeg, int w, int h, String seen, String reason, boolean analyzed) {
        if (reportStore == null || beforeJpeg == null) {
            reportFailureReason = "хранилище или финальный кадр недоступны";
            return -1;
        }
        try {
            if (!ensureReportSession()) return -1;
            int num = reportStore.begin(currentSessionId, beforeJpeg, w, h, seen + ", model_input=" +
                (analyzed ? engine.currentSceneInputTrace() : "not_analyzed_invalid_capture"), reason, "none", "Нет действия");
            reportStore.finish(currentSessionId, num, "none", null, "not_applicable", reason);
            currentSessionSteps = num;
            inFlightStepNum = -1;
            return num;
        } catch (IOException e) {
            reportFailureReason = e.getMessage() == null ? "ошибка записи" : e.getMessage();
            journal("Сбой записи финального шага отчёта CNN: " + reportFailureReason);
            return -1;
        }
    }

    private synchronized boolean finishReportCaptured(int stepNum, byte[] afterJpeg, boolean verified, String note) {
        if (reportStore == null || stepNum <= 0 || afterJpeg == null) {
            reportFailureReason = "хранилище или кадр после действия недоступны";
            return false;
        }
        try {
            reportStore.finish(currentSessionId, stepNum, "executed", afterJpeg, verified ? "confirmed" : "captured", note);
            if (cleanupSuccessfulScreens && !stopped) {
                PendingCleanup item = new PendingCleanup(currentSessionId, stepNum, inFlightMiniName, inFlightExpectation,
                    verified && inFlightExpectation != null);
                heroSegment.add(item);
                if (item.verified) pendingCleanup = item;
            }
            if (inFlightStepNum == stepNum) inFlightStepNum = -1;
            return true;
        } catch (IOException e) {
            reportFailureReason = e.getMessage() == null ? "ошибка записи" : e.getMessage();
            journal("Сбой подтверждения шага отчёта CNN: " + reportFailureReason);
            // Keep the active lease and earlier accepted cleanup proofs until stop's
            // worker barrier. The unfinished step must never become a cleanup candidate.
            return false;
        }
    }

    private void finishReportNotDispatched(final int stepNum, final String note) {
        if (reportStore == null || stepNum <= 0) return;
        postWorker(new Runnable() {
            @Override
            public void run() {
                synchronized (HeroInspectorRunner.this) {
                    if (reportStore == null || stepNum <= 0) return;
                    try {
                        reportStore.finish(currentSessionId, stepNum, "not_dispatched", null, "not_applicable", note);
                    } catch (IOException ignored) {
                    } finally {
                        if (inFlightStepNum == stepNum) inFlightStepNum = -1;
                    }
                }
            }
        });
    }

    private synchronized void finishReportUnverifiedSync(int stepNum, String note) {
        if (reportStore == null || stepNum <= 0) return;
        try {
            reportStore.finish(currentSessionId, stepNum, "executed", null, "unverified", note);
        } catch (IOException ignored) {
        } finally {
            if (inFlightStepNum == stepNum) inFlightStepNum = -1;
        }
    }

    private void finishReportUnverified(final int stepNum, final String note) {
        if (reportStore == null || stepNum <= 0) return;
        postWorker(new Runnable() {
            @Override
            public void run() {
                finishReportUnverifiedSync(stepNum, note);
            }
        });
    }

    private void finishReportFailed(final int stepNum, final byte[] afterJpeg, final String note) {
        if (reportStore == null || stepNum <= 0) return;
        postWorker(new Runnable() {
            @Override
            public void run() {
                synchronized (HeroInspectorRunner.this) {
                    if (reportStore == null || stepNum <= 0) return;
                    try {
                        reportStore.finish(currentSessionId, stepNum, "executed", afterJpeg, "failed", note);
                    } catch (IOException e) {
                        logCleanupProblem("Не удалось сохранить неуспешный шаг отчёта: " + e.getMessage());
                    } finally {
                        if (inFlightStepNum == stepNum) inFlightStepNum = -1;
                    }
                }
            }
        });
    }

    private static byte[] compressJpeg(Bitmap bm) throws IOException {
        Bitmap target = bm;
        try {
            int w = bm.getWidth();
            int h = bm.getHeight();
            if (w > REPORT_JPEG_MAX_W && h > 0) {
                int sw = REPORT_JPEG_MAX_W;
                int sh = Math.max(1, Math.round(h * ((float) REPORT_JPEG_MAX_W / w)));
                Bitmap scaled = Bitmap.createScaledBitmap(bm, sw, sh, true);
                if (scaled != null) {
                    target = scaled;
                }
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            if (!target.compress(Bitmap.CompressFormat.JPEG, 60, bos)) {
                throw new IOException("Не удалось сжать JPEG кадра");
            }
            return bos.toByteArray();
        } finally {
            if (target != null && target != bm) {
                target.recycle();
            }
        }
    }

    private void updateStatus(String s) {
        lastStatus = s;
        cb.onStatusChanged(s);
    }

    private void logCleanupProblem(String message) { journal(message); }

    /** Profile journal is diagnostic only. ProfileDb.addChange saves the whole profile and throws
     * when storage is full — exactly when report writes fail. It must never escape a failure
     * handler or stopInternal (main thread: process crash, in-memory step log lost). */
    private void journal(String message) {
        try { ProfileDb.get(ctx).addChange(message); }
        catch (RuntimeException ignored) { /* the stop reason is still delivered via onFinished */ }
    }

    private void stopInternal(boolean clean, String msg) {
        synchronized (hideLock) {
            if (stopped) return;
            stopped = true;
            Object owner = activeHide;
            activeHide = null;
            if (owner != null) cb.onOverlayRestore(owner);
        }
        endActiveTouch();
        lastStatus = msg;
        // Redraw at once (running() is false now): the run bar must not wait for report cleanup.
        main.post(() -> cb.onStatusChanged(msg));
        final int pendingStep = inFlightStepNum;
        if (pendingStep > 0) {
            finishReportUnverified(pendingStep, "Остановлено: " + msg);
        }
        // Drain all already queued report writes first. Active leases stay held
        // through pruning AND the asynchronous mini deletion barrier.
        final DecisionReportStore closingStore=reportStore;
        final Runnable finalizeRun = new Runnable() {
            @Override public void run() {
                final List<String> minisToDelete = new ArrayList<>();
                final java.util.concurrent.atomic.AtomicInteger cleanupFailures = new java.util.concurrent.atomic.AtomicInteger();
                if (closingStore != null && cleanupSuccessfulScreens) {
                    for (final PendingCleanup item : acceptedCleanup) {
                        if (heldByUnfinishedHero(item)) continue; // the stopped hero keeps all its frames
                        try {
                            pruneReportImages(closingStore, item);
                            if (item.mini != null) minisToDelete.add(item.mini);
                        } catch (Exception e) {
                            cleanupFailures.incrementAndGet();
                            logCleanupProblem("Не удалось очистить снимок успешного шага: " + e.getMessage());
                        }
                    }
                }
                final Runnable release = new Runnable() {
                    @Override public void run() {
                        if (closingStore != null) for (String session : runReportSessions) try {
                            closingStore.closeSession(session);
                        } catch (IOException e) {
                            cleanupFailures.incrementAndGet();
                            logCleanupProblem("Не удалось закрыть отчёт для отправки");
                        }
                        main.post(new Runnable() {
                            @Override public void run() {
                                int errors = cleanupFailures.get() + liveCleanupFailures.get();
                                cb.onFinished(clean && errors == 0, msg + (errors == 0 ? "" :
                                    ". Не удалось очистить часть снимков или закрыть отчёт (ошибок: " + errors + "); проверь журнал"), heroesSaved);
                            }
                        });
                    }
                };
                boolean queued = CaptureService.deleteConfirmedCnnMinis(minisToDelete,
                    name -> ProfileDb.get(ctx).markCnnScreenPruned(name),
                    name -> {
                        cleanupFailures.incrementAndGet();
                        logCleanupProblem("Не удалось удалить мини-снимок: " + name);
                    }, release);
                if (!queued) {
                    if (!minisToDelete.isEmpty()) {
                        cleanupFailures.incrementAndGet();
                        logCleanupProblem("Снимки успешных шагов не удалены: служба захвата недоступна");
                    }
                    release.run(); // no deletion was queued, so no race with upload
                }
            }
        };
        if (!postWorker(finalizeRun)) {
            // A rejected queue does NOT prove a worker has finished an in-flight
            // write. Do not prune or release active report leases concurrently.
            // Process-local leases disappear on app restart; all evidence survives.
            logCleanupProblem("Очистка не выполнена: рабочий поток недоступен; перезапустите Помощник перед отправкой отчёта");
            main.post(new Runnable() {
                @Override public void run() { cb.onFinished(false,
                    msg + ". Очистка не выполнена; перезапустите Помощник перед отправкой отчёта", heroesSaved); }
            });
        }
        HandlerThread wt = this.workerThread;
        this.worker = null;
        this.workerThread = null;
        if (wt != null) wt.quitSafely();
        journal("Нейрообход CNN завершён (" + (clean ? "успех" : "стоп")
            + ", шагов " + totalLoggedSteps + ", героев " + heroesSaved + "): " + msg);
    }
}
