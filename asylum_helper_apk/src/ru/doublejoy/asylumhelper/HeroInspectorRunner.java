package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Locale;

/**
 * Android-исполнитель 11-шагового нейрообхода (HeroInspectorEngine).
 * Перед каждым захватом скрывает оверлей Помощника, пишет шаг «ДО» в DecisionReportStore,
 * проверяет активный пакет игры, выполняет действие через AutoTapService, подтверждает кадр «ПОСЛЕ»
 * и сохраняет только верифицированные профили героев в ProfileDb.
 */
final class HeroInspectorRunner {
    interface Callback {
        void onOverlayHide();
        void onOverlayRestore();
        void onStatusChanged(String status);
        void onFinished(boolean cleanFinish, String message, int heroesSaved);
    }

    private static final long HIDE_DELAY_MS = 240L;
    private static final long ACTION_SETTLE_MS = 720L;
    private static final int REPORT_ROLLOVER_STEPS = 92;

    private final Context ctx;
    private final Callback cb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WindowManager wm;

    private HeroInspectorEngine engine;
    private DecisionReportStore reportStore;
    private String currentSessionId;
    private int currentSessionSteps = 0;

    private volatile boolean stopped = false;
    private String lastStatus = "Инициализация нейромоделей…";
    private int heroesSaved = 0;

    HeroInspectorRunner(Context ctx, Callback cb) {
        this.ctx = ctx.getApplicationContext();
        this.cb = cb;
        this.wm = (WindowManager) this.ctx.getSystemService(Context.WINDOW_SERVICE);
    }

    String status() {
        return lastStatus;
    }

    boolean start() {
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
                this.currentSessionId = this.reportStore.createSession();
                this.currentSessionSteps = 0;
            } catch (IOException ignored) {
                // Если лимит 100 локальных отчётов уже заполнен игроком, не удаляем старые, а продолжаем с телеметрией ProfileDb
                this.reportStore = null;
            }
        } catch (Exception e) {
            stopInternal(false, "Не удалось загрузить нейромодели обхода: " + e.getMessage());
            return false;
        }
        updateStatus("Нейрообход запущен");
        requestNextCycle(120L);
        return true;
    }

    void stopByUser() {
        stopInternal(false, "Нейрообход остановлен игроком");
    }

    private void requestNextCycle(long delayMs) {
        if (stopped) return;
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (stopped) return;
                if (!checkEnvironmentSafe()) return;
                cb.onOverlayHide();
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        grabAndStep(0);
                    }
                }, HIDE_DELAY_MS);
            }
        }, delayMs);
    }

    private void grabAndStep(final int attempt) {
        if (stopped) {
            cb.onOverlayRestore();
            return;
        }
        boolean asked = CaptureService.grabFrame(new CaptureService.FrameCallback() {
            @Override
            public void onFrame(final Bitmap bitmap) {
                if (stopped) {
                    if (bitmap != null) bitmap.recycle();
                    cb.onOverlayRestore();
                    return;
                }
                if (bitmap == null) {
                    if (attempt < 3 && CaptureService.isReady() && !CaptureService.isVideoMode()) {
                        main.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                grabAndStep(attempt + 1);
                            }
                        }, 220L);
                        return;
                    }
                    cb.onOverlayRestore();
                    stopInternal(false, "Кадр экрана не получен — нейрообход остановлен");
                    return;
                }
                cb.onOverlayRestore();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        processCapturedFrame(bitmap);
                    }
                }, "helper-cnn-step").start();
            }
        });
        if (!asked) {
            cb.onOverlayRestore();
            stopInternal(false, "Служба захвата экрана недоступна — нейрообход остановлен");
        }
    }

    private void processCapturedFrame(Bitmap beforeBm) {
        try {
            if (stopped) return;
            final int w = beforeBm.getWidth();
            final int h = beforeBm.getHeight();
            final byte[] beforeJpeg = compressJpeg(beforeBm);
            String srcRef = currentSessionId != null
                ? ("decision_report:" + currentSessionId + ":" + (currentSessionSteps + 1))
                : ("cnn_live:" + System.currentTimeMillis());

            final HeroInspectorEngine.PlannedAction plan = engine.step(beforeBm, srcRef);
            if (plan.completedHeroRecord != null) {
                saveVerifiedHeroToProfile(plan.completedHeroRecord);
            }

            if (HeroInspectorEngine.ACT_STOP.equals(plan.kind)) {
                recordTerminalStep(beforeJpeg, w, h, plan.seenSummary, plan.decisionReason);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        stopInternal(false, plan.decisionReason);
                    }
                });
                return;
            }

            if (HeroInspectorEngine.ACT_FINISH.equals(plan.kind)) {
                recordTerminalStep(beforeJpeg, w, h, plan.seenSummary, plan.decisionReason);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        stopInternal(true, plan.decisionReason);
                    }
                });
                return;
            }

            if (HeroInspectorEngine.ACT_WAIT.equals(plan.kind)) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        updateStatus(plan.decisionReason);
                        requestNextCycle(plan.durationMs);
                    }
                });
                return;
            }

            // Действие tap / swipe / back: сначала записываем «ДО» в DecisionReportStore
            final int stepNum = beginReportStep(beforeJpeg, w, h, plan);
            main.post(new Runnable() {
                @Override
                public void run() {
                    dispatchActionOnMain(plan, stepNum);
                }
            });
        } catch (final Exception | OutOfMemoryError e) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    stopInternal(false, "Внутренняя ошибка нейрообхода: " + e.getMessage());
                }
            });
        } finally {
            beforeBm.recycle();
        }
    }

    private void dispatchActionOnMain(final HeroInspectorEngine.PlannedAction plan, final int stepNum) {
        if (stopped) return;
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
            confirmAfterFrame(stepNum, plan);
            return;
        }

        final float px0 = plan.x0 * dm.widthPixels;
        final float py0 = plan.y0 * dm.heightPixels;
        final float px1 = plan.x1 * dm.widthPixels;
        final float py1 = plan.y1 * dm.heightPixels;
        ProfileDb.get(ctx).addTap(String.format(Locale.ROOT, "CNN %s (%.3f, %.3f) · %s",
            plan.kind.toUpperCase(Locale.ROOT), plan.x0, plan.y0, plan.targetLabel));

        boolean sent = AutoTapService.gesture(px0, py0, px1, py1, plan.durationMs, new AutoTapService.Done() {
            @Override
            public void done(boolean ok) {
                if (!ok) {
                    finishReportNotDispatched(stepNum, "Жест отменён системой Android");
                    stopInternal(false, "Жест автопрохода был отменён системой");
                    return;
                }
                confirmAfterFrame(stepNum, plan);
            }
        });
        if (!sent) {
            finishReportNotDispatched(stepNum, "AutoTapService отклонил отправку жеста");
            stopInternal(false, "Не удалось отправить жест в игру");
        }
    }

    private void confirmAfterFrame(final int stepNum, final HeroInspectorEngine.PlannedAction plan) {
        if (stopped) return;
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (stopped) return;
                cb.onOverlayHide();
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        CaptureService.grabFrame(new CaptureService.FrameCallback() {
                            @Override
                            public void onFrame(final Bitmap afterBm) {
                                cb.onOverlayRestore();
                                if (afterBm == null) {
                                    finishReportFailed(stepNum, null, "Не получен кадр «после» действия");
                                    stopInternal(false, "Не удалось подтвердить экран после действия");
                                    return;
                                }
                                new Thread(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            byte[] afterJpeg = compressJpeg(afterBm);
                                            finishReportConfirmed(stepNum, afterJpeg, "Переход выполнен: " + plan.targetLabel);
                                        } catch (Exception ignored) {
                                        } finally {
                                            afterBm.recycle();
                                        }
                                        main.post(new Runnable() {
                                            @Override
                                            public void run() {
                                                requestNextCycle(80L);
                                            }
                                        });
                                    }
                                }, "helper-cnn-confirm").start();
                            }
                        });
                    }
                }, HIDE_DELAY_MS);
            }
        }, ACTION_SETTLE_MS);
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
        if (fg != null && !fg.isEmpty() && !AutoRoute.GAME.equals(fg)) {
            stopInternal(false, "Игра ушла с переднего плана (" + fg + ") — автопроход немедленно остановлен");
            return false;
        }
        return true;
    }

    private void saveVerifiedHeroToProfile(JSONObject rec) {
        try {
            ProfileDb db = ProfileDb.get(ctx);
            JSONObject updated = db.upsertVerifiedHeroByName(
                rec.optString("hero_code", ""),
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
            if (updated != null) {
                heroesSaved++;
            }
        } catch (Exception ignored) {
        }
    }

    private int beginReportStep(byte[] beforeJpeg, int w, int h, HeroInspectorEngine.PlannedAction plan) {
        if (reportStore == null || beforeJpeg == null) return -1;
        try {
            if (currentSessionSteps >= REPORT_ROLLOVER_STEPS) {
                currentSessionId = reportStore.createSession();
                currentSessionSteps = 0;
            }
            int num = reportStore.begin(
                currentSessionId, beforeJpeg, w, h,
                plan.seenSummary, plan.decisionReason, plan.kind, plan.targetLabel
            );
            currentSessionSteps = num;
            return num;
        } catch (IOException e) {
            reportStore = null;
            return -1;
        }
    }

    private void recordTerminalStep(byte[] beforeJpeg, int w, int h, String seen, String reason) {
        if (reportStore == null || beforeJpeg == null) return;
        try {
            if (currentSessionSteps >= REPORT_ROLLOVER_STEPS) {
                currentSessionId = reportStore.createSession();
                currentSessionSteps = 0;
            }
            int num = reportStore.begin(currentSessionId, beforeJpeg, w, h, seen, reason, "none", "Нет действия");
            reportStore.finish(currentSessionId, num, "none", null, "not_applicable", reason);
            currentSessionSteps = num;
        } catch (IOException ignored) {
        }
    }

    private void finishReportConfirmed(int stepNum, byte[] afterJpeg, String note) {
        if (reportStore == null || stepNum <= 0 || afterJpeg == null) return;
        try {
            reportStore.finish(currentSessionId, stepNum, "executed", afterJpeg, "confirmed", note);
        } catch (IOException ignored) {
            reportStore = null;
        }
    }

    private void finishReportNotDispatched(final int stepNum, final String note) {
        if (reportStore == null || stepNum <= 0) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    reportStore.finish(currentSessionId, stepNum, "not_dispatched", null, "not_applicable", note);
                } catch (IOException ignored) {
                }
            }
        }, "helper-cnn-abort").start();
    }

    private void finishReportFailed(int stepNum, byte[] afterJpeg, String note) {
        if (reportStore == null || stepNum <= 0) return;
        try {
            reportStore.finish(currentSessionId, stepNum, "executed", afterJpeg, "failed", note);
        } catch (IOException ignored) {
            reportStore = null;
        }
    }

    private static byte[] compressJpeg(Bitmap bm) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (!bm.compress(Bitmap.CompressFormat.JPEG, 82, bos)) {
            throw new IOException("Не удалось сжать JPEG кадра");
        }
        return bos.toByteArray();
    }

    private void updateStatus(String s) {
        lastStatus = s;
        cb.onStatusChanged(s);
    }

    private void stopInternal(boolean clean, String msg) {
        if (stopped) return;
        stopped = true;
        lastStatus = msg;
        cb.onFinished(clean, msg, heroesSaved);
    }
}
