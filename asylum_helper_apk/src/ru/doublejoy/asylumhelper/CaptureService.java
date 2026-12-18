package ru.doublejoy.asylumhelper;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaMetadataRetriever;
import android.os.SystemClock;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;

/**
 * Одна сессия MediaProjection. Кадры, JPEG и освобождение ресурсов — в одном рабочем потоке.
 * Быстрый путь как в решалке: виртуальный экран сразу уменьшен до CAP_MAX_W по ширине,
 * пиксели копируются одним copyPixelsFromBuffer, снимок пишется JPEG (≈130 КБ вместо ≈1,2 МБ PNG).
 * Видео: один Surface/MediaCodec на сессию; MediaMuxer меняется на ключевых кадрах.
 * Никакого автоматического stop/start рекордера и скрытых межчастевых пауз.
 */
public class CaptureService extends Service {
    /** 720 px по ширине: уровни x/5, цифры статов и подписи читаются; кадр в 9 раз легче PNG 1080. */
    static final int CAP_MAX_W = 720;
    private static final int JPEG_QUALITY = 85;
    private static final int FIRST_GRAB_MS = 150, RETRY_MS = 80, MAX_TRIES = 12;
    /** До 24 частей с ротацией контейнера без перезапуска кодера. */
    static final int VIDEO_MAX_PARTS = 24;
    /** Уроки (lesson_*) длиннее: до 60 частей. Длительность зависит от реального битрейта. */
    static final int LESSON_MAX_PARTS = 60;
    private int maxParts() { return videoCategory.startsWith("lesson_") ? LESSON_MAX_PARTS : VIDEO_MAX_PARTS; }
    private static volatile CaptureService instance;
    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread captureThread;
    private Handler worker;
    /** 16.12 (BlueStacks): слив старого куска — до 6 с конца потока + до 26 с codec.stop(). На своём потоке:
     *  поток захвата свободен, «Стоп» исполняется сразу. drainsPending трогается только на потоке захвата. */
    private HandlerThread drainThread;
    private Handler drain;
    private int drainsPending;
    /** «Стоп» нажат: плашка сразу показывает «останавливаю», даже если поток захвата ещё занят. */
    private static volatile boolean stopRequested;
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private int density, width, height, tries;
    private String category = "scan";
    private volatile boolean ready;
    private volatile boolean closing, capturing;
    private volatile SurfaceVideoRecorder video;
    private volatile int videoPart;
    private volatile boolean videoMode;
    private final java.util.List<File> savedParts = java.util.Collections.synchronizedList(new java.util.ArrayList<>()); // части добавляет и поток слива
    private static volatile long videoStartedElapsed;
    private String videoCategory = "scan";
    /** Попытки «кодер|режим» этой записи и текущий номер (смена молчащего кодера, 14.12). */
    private java.util.List<String> videoCodecs = new java.util.ArrayList<>();
    private int videoCodecIndex;
    /** Режим буфера: последний кадр экрана в YUV, время последней подачи и начало отсчёта PTS. */
    private YuvFrames videoYuv;
    private boolean videoYuvReady;
    private long videoFeedMs, videoFeedOrigin;
    /** Режим коротких кусков: сколько кусков подряд закрылись пустыми. */
    private int videoEmptySegments;
    private int videoW, videoH;
    private static volatile boolean recording;
    private static volatile long videoStartedMs;

    private final MediaProjection.Callback callback = new MediaProjection.Callback() {
        @Override public void onStop() {
            toast("Захват экрана остановлен системой");
            stopService(new Intent(CaptureService.this, OverlayService.class));
            cleanup();
            stopSelf();
        }
        @Override public void onCapturedContentResize(int w, int h) {
            // Во время записи поверхность принадлежит кодеру: размер не меняем, игра в портрете.
            if (closing || recording || w <= 0 || h <= 0 || display == null) return;
            int[] wh = scaled(w, h);
            w = wh[0];
            h = wh[1];
            if (w == width && h == height) return;
            ImageReader next = null;
            try {
                next = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
                display.resize(w, h, density);
                display.setSurface(next.getSurface());
                ImageReader old = reader;
                reader = next;
                next = null;
                width = w;
                height = h;
                if (old != null) old.close();
            } catch (Exception e) {
                if (next != null) next.close();
                toast("Не удалось изменить размер захвата: " + e.getMessage());
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        captureThread = new HandlerThread("helper-capture");
        captureThread.start();
        worker = new Handler(captureThread.getLooper());
        drainThread = new HandlerThread("helper-video-drain");
        drainThread.start();
        drain = new Handler(drainThread.getLooper());
    }

    public static boolean isReady() {
        CaptureService s = instance;
        return s != null && s.ready;
    }
    /** Вызывается только после согласия Android. */
    public static void begin(Activity a, int result, Intent permission) {
        Intent i = new Intent(a, CaptureService.class);
        i.putExtra("result", result);
        i.putExtra("permission", permission);
        if (Build.VERSION.SDK_INT >= 26) a.startForegroundService(i); else a.startService(i);
    }
    public static boolean takeScreenshot(String key) {
        return takeScreenshot(key, null);
    }
    /** Автопроход: сообщение о результате снимка (сохранён / нет) после возврата окна. */
    public interface ShotDone { void done(boolean saved); }
    private static final class ShotRequest {
        final ShotDone listener;
        final java.util.concurrent.atomic.AtomicBoolean delivered = new java.util.concurrent.atomic.AtomicBoolean();
        ShotRequest(ShotDone listener) { this.listener = listener; }
        void complete(Handler main, boolean saved) {
            if (delivered.compareAndSet(false, true) && listener != null) main.post(() -> listener.done(saved));
        }
    }
    // Обычно меняется в потоке захвата; при отказе очереди завершается на UI.
    // Начало/завершение синхронизированы и у запроса свой получатель результата.
    private volatile ShotRequest activeShot;
    public static boolean takeScreenshot(String key, ShotDone listener) {
        CaptureService s = instance;
        if (s == null || !s.ready) return false;
        ShotRequest shot = new ShotRequest(listener);
        return s.worker.post(() -> s.requestFrame(key, shot));
    }
    /** Сохраняет именно проверенный кадр; независимая копия безопасна при остановке обхода. */
    public static boolean saveVerifiedFrame(Bitmap frame, String key, ShotDone listener) {
        CaptureService s = instance;
        if (s == null || !s.ready || frame == null || frame.isRecycled() || key == null || !key.matches("[a-z0-9_]{1,60}")) return false;
        final Bitmap copy;
        try { copy = frame.copy(Bitmap.Config.ARGB_8888, false); } catch (OutOfMemoryError e) { return false; }
        if (copy == null) return false;
        boolean posted = s.worker.post(() -> {
            boolean saved = false; File tmp = null; File file = null;
            try {
                File dir = s.getExternalFilesDir("scan");
                if (dir == null) throw new IllegalStateException("Хранилище недоступно");
                file = new File(dir, key + "_" + System.currentTimeMillis() + "_" + java.util.UUID.randomUUID().toString().substring(0,8) + ".jpg");
                tmp = new File(dir, file.getName() + ".tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    if (!copy.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) throw new IllegalStateException("Ошибка JPEG");
                }
                if (!tmp.renameTo(file)) throw new IllegalStateException("Не удалось сохранить кадр");
                saved = true;
            } catch (Exception | OutOfMemoryError ignored) {
            } finally {
                if (tmp != null && tmp.exists()) tmp.delete();
                copy.recycle();
                final boolean ok = saved; final File result = file;
                s.main.post(() -> {
                    if (ok) { MainActivity a = MainActivity.get(); if (a != null) a.notifyScanDone(key, result.getName()); }
                    listener.done(ok);
                });
            }
        });
        if (!posted) copy.recycle();
        return posted;
    }
    /** Автопроход: эскиз экрана THUMB_W×THUMB_H (яркость 0–255) для сверки «тот же ли это экран». */
    public interface ThumbDone { void done(byte[] thumb); }
    static final int THUMB_W = 18, THUMB_H = 36;
    private byte[] lastThumb;
    private long lastThumbAt = -1L;
    private static final long MAX_THUMB_AGE_MS = 1500L;
    public static boolean grabThumb(ThumbDone cb) {
        // Overlay creation and frame requests are serialized on the UI thread.
        if (Looper.myLooper() != Looper.getMainLooper()) return false;
        CaptureService s = instance;
        if (s == null || !s.ready) return false;
        Object task = new Object();
        CaptureVisibilityGuard.begin(task);
        boolean posted = false;
        try {
            posted = s.worker.post(() -> { try { s.thumb(cb); } finally { CaptureVisibilityGuard.end(task); } });
            return posted;
        } finally { if (!posted) CaptureVisibilityGuard.end(task); }
    }
    /** Reuse a recent static-screen thumbnail only while capture is healthy. */
    private void thumb(ThumbDone cb) {
        byte[] result = null;
        if (!closing && ready && reader != null && !recording && !capturing) {
            Image img = null;
            Bitmap bitmap = null;
            try {
                img = reader.acquireLatestImage();
                if (img != null) {
                    long acquiredAt = android.os.SystemClock.elapsedRealtime();
                    bitmap = toBitmap(img);
                    img.close();
                    img = null;
                    result = lastThumb = thumbOf(bitmap);
                    lastThumbAt = acquiredAt;
                } else {
                    long age = android.os.SystemClock.elapsedRealtime() - lastThumbAt;
                    if (lastThumbAt >= 0 && age >= 0 && age <= MAX_THUMB_AGE_MS) result = lastThumb;
                }
            } catch (Throwable ignored) {
                lastThumb = null; lastThumbAt = -1L;
            } finally {
                if (bitmap != null) bitmap.recycle();
                if (img != null) img.close();
            }
        } else {
            lastThumb = null; lastThumbAt = -1L;
        }
        final byte[] out = result;
        final long outAt = lastThumbAt;
        main.post(() -> {
            long age = android.os.SystemClock.elapsedRealtime() - outAt;
            cb.done(out != null && instance == this && ready && !closing && !recording && !capturing
                && outAt >= 0 && age >= 0 && age <= MAX_THUMB_AGE_MS ? out : null);
        });
    }
    /** Обход героев: полный кадр (копия) для распознавания; потребитель обязан вызвать bitmap.recycle(). */
    public interface FrameDone { void done(android.graphics.Bitmap frame); }
    public static boolean grabFrame(FrameDone cb) {
        return grabTimedFrame((bitmap, acquiredAt) -> cb.done(bitmap));
    }
    /** Manual reports may time out while this task is still queued; never cache their frame. */
    static boolean grabReportFrame(FrameDone cb) {
        return postFrame((bitmap, acquiredAt) -> cb.done(bitmap), false);
    }
    /** Monotonic acquisition time travels WITH the bitmap, including main-queue delays. */
    public interface TimedFrameDone { void done(android.graphics.Bitmap frame, long acquiredAt); }
    public static boolean grabTimedFrame(TimedFrameDone cb) { return postFrame(cb, true); }
    private static boolean postFrame(TimedFrameDone cb, boolean cacheThumb) {
        if (Looper.myLooper() != Looper.getMainLooper()) return false;
        CaptureService s = instance;
        if (s == null || !s.ready) return false;
        Object task = new Object();
        CaptureVisibilityGuard.begin(task);
        boolean posted = false;
        try {
            posted = s.worker.post(() -> { try { s.frame(cb, cacheThumb); } finally { CaptureVisibilityGuard.end(task); } });
            return posted;
        } finally { if (!posted) CaptureVisibilityGuard.end(task); }
    }

    /** Мини-скрин шага (протокол решений, запрос 58): уменьшенный JPEG текущего кадра в scan-папку.
     *  Масштабированная копия создаётся синхронно ДО возврата из saveMini, чтобы вызывающий поток
     *  мог безопасно вызвать src.recycle() без гонки с нативным Skia в потоке helper-capture. */
    public interface MiniDone { void done(boolean saved); }
    /** The boolean means only queue acceptance; MiniDone reports actual publication. */
    public static boolean saveMini(android.graphics.Bitmap src, String name) {
        return saveMini(src, name, null);
    }
    public static boolean saveMini(android.graphics.Bitmap src, String name, MiniDone done) {
        CaptureService s = instance;
        // A mini name is a single local JPEG basename, never a caller-supplied path.
        if (s == null || !s.ready || name == null || !name.matches("[A-Za-z0-9_-]{1,120}\\.jpg")
                || src == null || src.isRecycled() || src.getWidth() <= 0 || src.getHeight() <= 0) return false;
        final android.graphics.Bitmap ownedSmall;
        try {
            int w = 360, h = Math.max(1, Math.round(src.getHeight() * (360f / src.getWidth())));
            android.graphics.Bitmap scaled = android.graphics.Bitmap.createScaledBitmap(src, w, h, true);
            if (scaled == null) return false;
            if (scaled == src) {
                ownedSmall = src.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                if (ownedSmall == null) return false;
            } else {
                ownedSmall = scaled;
            }
        } catch (Throwable ignored) {
            return false;
        }
        boolean posted = s.worker.post(() -> {
            boolean saved = false;
            try {
                java.io.File dir = s.getExternalFilesDir("scan");
                if (dir != null) {
                    java.io.File dst = new java.io.File(dir, name);
                    java.io.File tmp = new java.io.File(dir, name + ".tmp");
                    boolean ownsTmp = false;
                    try {
                        // A duplicate final name or interrupted/foreign temporary file is
                        // evidence to preserve, not permission to overwrite it.
                        if (!dst.exists() && (ownsTmp = tmp.createNewFile())) {
                            boolean ok;
                            try (java.io.FileOutputStream f = new java.io.FileOutputStream(tmp)) {
                                ok = ownedSmall.compress(android.graphics.Bitmap.CompressFormat.JPEG, 42, f);
                            }
                            saved = ok && !dst.exists() && tmp.renameTo(dst);
                        }
                    } finally {
                        if (ownsTmp && tmp.exists()) tmp.delete();
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                try { ownedSmall.recycle(); }
                finally { if (done != null) try { done.done(saved); } catch (Throwable ignored) { } }
            }
        });
        if (!posted) ownedSmall.recycle();
        return posted;
    }
    static boolean deleteConfirmedCnnMini(String name, Runnable onDeleted) {
        CaptureService s = instance;
        if (s == null || s.worker == null || name == null || !name.matches("cnn_step_[0-9]+_[0-9]+(-[0-9a-f]{32})?\\.jpg")) return false;
        return s.worker.post(() -> {
            try {
                java.io.File dir = s.getExternalFilesDir("scan");
                if (dir == null) return;
                java.io.File file = new java.io.File(dir, name);
                if ((!file.exists() || file.delete()) && onDeleted != null) onDeleted.run();
            } catch (Exception ignored) {}
        });
    }

    /** One queued task is both the mini cleanup AND its completion barrier.
     * If posting fails, no mini has been scheduled for deletion. */
    static boolean deleteConfirmedCnnMinis(java.util.List<String> names,
            java.util.function.Consumer<String> onDeleted,
            java.util.function.Consumer<String> onError, Runnable done) {
        CaptureService s = instance;
        if (s == null || s.worker == null || names == null || done == null) return false;
        final java.util.List<String> copy = new java.util.ArrayList<>(names);
        for (String name : copy)
            if (name == null || !name.matches("cnn_step_[0-9]+_[0-9]+(-[0-9a-f]{32})?\\.jpg")) return false;
        return s.worker.post(() -> {
            try {
                for (String name : copy) {
                    try {
                        java.io.File dir = s.getExternalFilesDir("scan");
                        java.io.File file = dir == null ? null : new java.io.File(dir, name);
                        if (file != null && (!file.exists() || file.delete())) {
                            if (onDeleted != null) onDeleted.accept(name);
                        } else if (onError != null) onError.accept(name);
                    } catch (Exception e) { if (onError != null) onError.accept(name); }
                }
            } finally { done.run(); }
        });
    }

    /** Как thumb(), но отдаёт весь кадр; новых кадров нет, пока экран не меняется, — отдаётся последний. */
    private void frame(TimedFrameDone cb) { frame(cb, true); }
    private void frame(TimedFrameDone cb, boolean cacheThumb) {
        final long acquiredAt = android.os.SystemClock.elapsedRealtime();
        Bitmap result = null;
        if (!closing && reader != null && !recording && !capturing) {
            Image img = null;
            try {
                img = reader.acquireLatestImage();
                if (img != null) {
                    Bitmap bitmap = toBitmap(img);
                    img.close();
                    img = null;
                    result = bitmap;
                    if (cacheThumb) try { lastThumb = thumbOf(bitmap); lastThumbAt = acquiredAt; } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {
            } finally {
                if (img != null) img.close();
            }
        }
        final Bitmap out = result;
        if (!main.post(() -> cb.done(out, acquiredAt)) && out != null) out.recycle();
    }
    private static Bitmap toBitmap(Image img) {
        int w = img.getWidth(), h = img.getHeight();
        Image.Plane p = img.getPlanes()[0];
        int pixel = p.getPixelStride(), row = p.getRowStride();
        if (pixel != 4) throw new IllegalStateException("Неподдерживаемый формат кадра");
        Bitmap padded = Bitmap.createBitmap(row / pixel, h, Bitmap.Config.ARGB_8888);
        ByteBuffer src = p.getBuffer();
        if (src.remaining() < row * h) {
            ByteBuffer full = ByteBuffer.allocate(row * h);
            full.put(src);
            full.rewind();
            src = full;
        }
        padded.copyPixelsFromBuffer(src);
        if (padded.getWidth() == w) return padded;
        Bitmap b = Bitmap.createBitmap(padded, 0, 0, w, h);
        padded.recycle();
        return b;
    }
    /** Средняя яркость по клеткам сетки THUMB_W×THUMB_H (каждый второй пиксель — быстро и достаточно). */
    static byte[] thumbOf(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] line = new int[w];
        long[] sum = new long[THUMB_W * THUMB_H];
        int[] cnt = new int[THUMB_W * THUMB_H];
        for (int y = 0; y < h; y += 2) {
            b.getPixels(line, 0, w, 0, y, w, 1);
            int cy = Math.min(THUMB_H - 1, y * THUMB_H / h);
            for (int x = 0; x < w; x += 2) {
                int c = line[x], cell = cy * THUMB_W + Math.min(THUMB_W - 1, x * THUMB_W / w);
                sum[cell] += (((c >> 16) & 255) * 3 + ((c >> 8) & 255) * 6 + (c & 255)) / 10;
                cnt[cell]++;
            }
        }
        byte[] r = new byte[THUMB_W * THUMB_H];
        for (int i = 0; i < r.length; i++) r[i] = (byte) (cnt[i] == 0 ? 0 : sum[i] / cnt[i]);
        return r;
    }
    public static boolean isRecording() { return recording; }
    /** true, пока идёт серия частей (включая короткую паузу автопродолжения) — плашка таймера не мигает. */
    public static boolean isVideoMode() { CaptureService s = instance; return s != null && s.videoMode; }
    public static long recordingStartedMs() { return videoStartedMs; }
    /** Номер текущей части записи (1, 2, …) — для плашки таймера. */
    public static int videoPartNumber() { CaptureService s = instance; return s == null ? 0 : s.videoPart; }
    /** Начать запись видео подборки key (тот же ключ, что у снимков: heroes_<герой>_<вкладка> и т. д.). */
    public static boolean startVideo(String key) {
        CaptureService s = instance;
        return s != null && s.ready && s.worker.post(() -> s.beginVideo(key));
    }
    public static boolean stopVideo() {
        CaptureService s = instance;
        if (s == null) return false;
        stopRequested = true;
        OverlayService.refresh();
        // All state transitions are serialized. No delayed restart can outlive Stop.
        return s.worker.post(() -> s.endVideo(false));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            if (intent == null) { stopSelf(); return START_NOT_STICKY; }
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel("helper_capture", "Захват экрана", NotificationManager.IMPORTANCE_LOW));
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "helper_capture") : new Notification.Builder(this);
            Notification n = b.setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("Помощник: захват экрана")
                    .setContentText("Завершится при закрытии плавающего окна").build();
            if (Build.VERSION.SDK_INT >= 29) startForeground(52, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION); else startForeground(52, n);
            DisplayMetrics dm = new DisplayMetrics();
            ((android.view.WindowManager) getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
            worker.post(() -> initialize(intent, dm));
        } catch (Exception e) { fail(e); }
        return START_NOT_STICKY;
    }

    private void initialize(Intent intent, DisplayMetrics dm) {
        if (closing || projection != null) return;
        try {
            Intent permission = intent.getParcelableExtra("permission");
            int result = intent.getIntExtra("result", Activity.RESULT_CANCELED);
            if (permission == null || result != Activity.RESULT_OK) throw new IllegalStateException("Разрешение не получено");
            MediaProjectionManager pm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            projection = pm.getMediaProjection(result, permission);
            if (projection == null) throw new IllegalStateException("Разрешение не получено");
            projection.registerCallback(callback, worker);
            density = dm.densityDpi;
            int[] wh = scaled(dm.widthPixels, dm.heightPixels);
            width = wh[0];
            height = wh[1];
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
            display = projection.createVirtualDisplay("asylum-scan", width, height, density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, worker);
            if (display == null) throw new IllegalStateException("Экран недоступен");
            ready = true;
            instance = this;
        } catch (Exception e) { fail(e); }
    }
    /** Размер захвата: ширина не больше CAP_MAX_W, пропорции экрана сохраняются, стороны чётные. */
    static int[] scaled(int w, int h) {
        double k = w > CAP_MAX_W ? (double) CAP_MAX_W / w : 1.0;
        int sw = Math.max(2, ((int) Math.round(w * k) / 2) * 2);
        int sh = Math.max(2, ((int) Math.round(h * k) / 2) * 2);
        return new int[]{sw, sh};
    }
    private void fail(Exception e) {
        toast("Ошибка захвата: " + e.getMessage());
        stopService(new Intent(this, OverlayService.class));
        // Даже при ошибке запуска освобождаем reader/display только в их рабочем потоке.
        worker.post(() -> { cleanup(); stopSelf(); });
    }
    private synchronized void requestFrame(String key, ShotRequest shot) {
        if (closing || !ready || reader == null) { shot.complete(main, false); return; }
        if (capturing) { toast("Снимок уже создаётся"); shot.complete(main, false); return; }
        if (recording) { toast("Идёт запись видео — сначала нажми «■ Стоп»"); shot.complete(main, false); return; }
        capturing = true;
        activeShot = shot;
        CaptureVisibilityGuard.begin(shot);
        tries = 0;
        category = key != null && key.matches("[a-z0-9_]{1,60}") ? key : "scan";
        // Окно скрывается на UI-потоке ДО отсчёта задержки нового кадра.
        if (!main.post(() -> {
            if (!ready) {
                finishShot(shot, false);
                return;
            }
            if (!OverlayService.hideForCapture(shot)) {
                finishShot(shot, false);
                return;
            }
            // cleanup мог завершиться одновременно с проверкой ready и поставить restore раньше hide.
            if (!ready) {
                // cleanup may already have finished the shot before this hide.
                OverlayService.restore(shot);
                finishShot(shot, false);
                return;
            }
            if (!worker.post(() -> discardAndGrab(shot))) finishShot(shot, false);
        })) finishShot(shot, false);
    }
    /** Устаревшая операция не завершает новую; при отказе worker вызывается и из UI. */
    private synchronized void finishShot(ShotRequest shot, boolean saved) {
        if (!capturing || activeShot != shot) return;
        capturing = false;
        activeShot = null;
        CaptureVisibilityGuard.end(shot);
        OverlayService.restore(shot);
        shot.complete(main, saved);
    }
    private void discardAndGrab(ShotRequest shot) {
        if (!capturing || activeShot != shot) return;
        if (closing || !ready || reader == null) { finishShot(shot, false); return; }
        try { Image old = reader.acquireLatestImage(); if (old != null) old.close(); } catch (Exception ignored) {}
        if (!worker.postDelayed(() -> grab(shot), FIRST_GRAB_MS)) finishShot(shot, false);
    }
    private void grab(ShotRequest shot) {
        Object inFlight = new Object();
        CaptureVisibilityGuard.begin(inFlight);
        try { grabShot(shot); } finally { CaptureVisibilityGuard.end(inFlight); }
    }
    private void grabShot(ShotRequest shot) {
        if (!capturing || activeShot != shot) return;
        if (closing || !ready || reader == null) { finishShot(shot, false); return; }
        Image img = null;
        Bitmap bitmap = null;
        boolean retry = false, saved = false;
        try {
            img = reader.acquireLatestImage();
            if (img == null) {
                if (++tries < MAX_TRIES && worker.postDelayed(() -> grab(shot), RETRY_MS)) { retry = true; return; }
                throw new IllegalStateException("Кадр не получен");
            }
            long thumbAcquiredAt = android.os.SystemClock.elapsedRealtime();
            int w = img.getWidth(), h = img.getHeight();
            Image.Plane p = img.getPlanes()[0];
            int pixel = p.getPixelStride(), row = p.getRowStride();
            if (pixel != 4) throw new IllegalStateException("Неподдерживаемый формат кадра");
            // RGBA_8888 кадра совпадает с раскладкой ARGB_8888 Bitmap в памяти: одно нативное копирование.
            Bitmap padded = Bitmap.createBitmap(row / pixel, h, Bitmap.Config.ARGB_8888);
            ByteBuffer src = p.getBuffer();
            if (src.remaining() < row * h) {
                // На части устройств у последней строки нет хвостового выравнивания — дополняем нулями.
                ByteBuffer full = ByteBuffer.allocate(row * h);
                full.put(src);
                full.rewind();
                src = full;
            }
            padded.copyPixelsFromBuffer(src);
            img.close();
            img = null;
            if (padded.getWidth() == w) bitmap = padded;
            else { bitmap = Bitmap.createBitmap(padded, 0, 0, w, h); padded.recycle(); }
            File dir = getExternalFilesDir("scan");
            if (dir == null) throw new IllegalStateException("Хранилище недоступно");
            File file = new File(dir, category + "_" + System.currentTimeMillis() + "_" + java.util.UUID.randomUUID().toString().substring(0, 8) + ".jpg");
            File tmp = new File(dir, file.getName() + ".tmp");
            try {
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) throw new IllegalStateException("Ошибка записи JPEG");
                }
                byte[] newThumb = null;
                try { newThumb = thumbOf(bitmap); } catch (Throwable ignored) {}
                // Cancellation and publication must choose one winner. Do not let an
                // in-flight frame publish after cleanup already reported failure.
                synchronized (this) {
                    if (!capturing || activeShot != shot || !ready || closing) return;
                    if (!tmp.renameTo(file)) throw new IllegalStateException("Не удалось завершить запись снимка");
                    saved = true;
                    if (newThumb != null) { lastThumb = newThumb; lastThumbAt = thumbAcquiredAt; }
                    finishShot(shot, true);
                }
            } finally { tmp.delete(); }
            // Ручной снимок окна «Подробности мощи» сразу пополняет профиль; другие экраны ничего не меняют.
            final boolean powerRead = PowerDetailsReader.readAndStore(this, bitmap);
            toast(powerRead ? "Снимок сохранён, мощь аккаунта обновлена" : "Снимок сохранён: " + category);
            final String savedCategory = category;
            main.post(() -> {
                MainActivity a = MainActivity.get();
                if (a != null) {
                    a.notifyScanDone(savedCategory, file.getName());
                    if (powerRead) a.notifyAccountUpdated();
                }
            });
        } catch (OutOfMemoryError e) {
            toast("Недостаточно памяти для снимка. Уменьши разрешение экрана и повтори попытку.");
        } catch (Exception e) {
            toast("Не удалось сохранить снимок: " + e.getMessage());
        } finally {
            if (bitmap != null) bitmap.recycle();
            if (img != null) img.close();
            if (!retry) finishShot(shot, saved);
        }
    }
    private void beginVideo(String key) {
        if (closing || display == null || reader == null) { OverlayService.refresh(); return; }
        if (videoMode || recording) { toast("Запись уже идёт"); return; }
        if (capturing) { toast("Снимок ещё создаётся — повтори через секунду"); return; }
        if (drainsPending > 0) { toast("Сохраняю прошлую запись — повтори через несколько секунд"); OverlayService.refresh(); return; }
        stopRequested = false;
        videoCategory = key != null && key.matches("[a-z0-9_]{1,60}") ? key : "scan";
        videoW = Math.max(16, (width / 16) * 16);
        videoH = Math.max(16, (height / 16) * 16);
        File dir = getExternalFilesDir("scan");
        if (dir == null) { toast("Хранилище недоступно"); OverlayService.refresh(); return; }
        videoMode = true;
        savedParts.clear(); videoPart = 1;
        java.util.List<String> surfaceEnc = new java.util.ArrayList<>(), bufferEnc = new java.util.ArrayList<>();
        avcEncoders(surfaceEnc, bufferEnc);
        videoCodecs = VideoCodecs.attempts(surfaceEnc, bufferEnc, silentCodecs());
        videoCodecIndex = 0;
        VideoDiagnostics.event(this, "start", "encoders", videoCodecs.toString());
        videoStartedMs = System.currentTimeMillis();
        videoStartedElapsed = SystemClock.elapsedRealtime();
        startRecorder(dir);
    }
    /** Запуск кодера номер videoCodecIndex на виртуальном экране. Не вышло создать — следующий; кончились — стоп. */
    private void startRecorder(File dir) {
        String attempt = videoCodecIndex < videoCodecs.size() ? videoCodecs.get(videoCodecIndex) : "|" + VideoCodecs.SURFACE;
        String name = VideoCodecs.codec(attempt);
        boolean buffer = VideoCodecs.buffer(attempt);
        boolean segment = VideoCodecs.segment(attempt);
        try {
            final SurfaceVideoRecorder current = newRecorder(dir, name, buffer);
            if (segment) current.segmentMode();
            video = current;
            videoEmptySegments = 0;
            if (buffer) {
                // Экран остаётся на ImageReader: снимки/миниатюры во время записи и так запрещены (recording).
                // После попытки с поверхностью — новый ImageReader: на BlueStacks повторно подключённый
                // старый давал чёрный экран игры (видео 15.12), а свежий — как при первом снимке.
                if (videoCodecIndex > 0) attachFreshReader();
                else {
                    if (videoW != width || videoH != height) display.resize(width, height, density);
                    display.setSurface(reader.getSurface());
                }
                if (videoYuv == null || videoYuv.w != videoW || videoYuv.h != videoH) videoYuv = new YuvFrames(videoW, videoH);
                videoYuvReady = false; videoFeedMs = 0; videoFeedOrigin = SystemClock.elapsedRealtime();
            } else {
                if (videoW != width || videoH != height) display.resize(videoW, videoH, density);
                display.setSurface(current.surface());
            }
            current.start();
            boolean first = !recording; // смена молчащего кодера идёт при recording=true — без повторного тоста
            recording = true;
            scheduleVideoPump(current);
            if (first && recording) toast("Видео: непрерывная запись. В конце нажми «Стоп».");
        } catch (Exception e) {
            VideoDiagnostics.event(this, "start", "start_failed", attempt + " " + e);
            SurfaceVideoRecorder broken = video; video = null;
            if (broken != null) broken.abandon("start_failed");
            if (VideoCodecs.hasNext(videoCodecs, videoCodecIndex)) { videoCodecIndex++; startRecorder(dir); return; }
            endVideo(false);
            toast("Не удалось начать запись: " + e.getMessage());
        } finally { OverlayService.refresh(); }
    }
    /** Кодер записи; часть MP4 сразу попадает в savedParts (и в режиме коротких кусков — каждый кусок). */
    private SurfaceVideoRecorder newRecorder(File dir, String name, boolean buffer) throws Exception {
        return new SurfaceVideoRecorder(this, dir, videoCategory,
                videoW, videoH, maxParts(), name, buffer, (file, part) -> {
            savedParts.add(file); videoPart = Math.max(part, savedParts.size());
            final String cat = videoCategory;
            main.post(() -> { MainActivity a = MainActivity.get();
                if (a != null) a.notifyScanDone(cat, file.getName()); });
            // Decoder work is not done inside codec's output-buffer loop.
            final SurfaceVideoRecorder owner = video;
            worker.post(() -> { if (VideoTimeline.belongs(video, owner, recording)) checkPartForPlate(file); });
        });
    }
    /**
     * Короткие куски (BlueStacks, 15.12): новый кодер того же имени сразу получает экран, старый получает конец
     * потока и сливается — только тогда OMX.google отдаёт кадры. Два пустых куска подряд — режим молчит:
     * следующая попытка (буфер) или стоп. Предел частей — как у обычной записи.
     */
    private void rotateSegment(SurfaceVideoRecorder owner) {
        File dir = getExternalFilesDir("scan");
        if (dir == null) { endVideo(false); toast("Хранилище недоступно"); return; }
        String name = owner.codecName();
        SurfaceVideoRecorder next = null;
        try {
            next = newRecorder(dir, name.isEmpty() ? null : name, false);
            next.segmentMode();
            display.setSurface(next.surface());
            next.start();
        } catch (Exception e) {
            if (next != null) next.abandon("segment_start_failed");
            next = null;
            owner.event("segment_overlap_failed", e.toString());
        }
        video = next; // старый кусок больше не владеет записью: его поздние pump'ы ничего не делают
        if (next == null) {
            // Два кодера сразу не поднялись — без перекрытия: сначала слить старый (здесь же), потом новый.
            int before = savedParts.size();
            owner.finish("segment");
            try {
                next = newRecorder(dir, name.isEmpty() ? null : name, false);
                next.segmentMode();
                display.setSurface(next.surface());
                next.start();
                video = next;
            } catch (Exception e) {
                if (next != null) next.abandon("segment_start_failed");
                VideoDiagnostics.event(this, "start", "segment_start_failed", e.toString());
                video = owner; // endVideo закрывает уже закрытый кусок без повторного слива
                endVideo(false);
                toast("Запись остановлена: не удалось запустить следующий кусок. Готовые части сохранены.");
                return;
            }
            segmentDrained(next, savedParts.size() > before);
            if (video == next && recording) { videoPart = savedParts.size() + 1; scheduleVideoPump(next); }
            return;
        }
        // 16.12: старый кусок сливается на потоке слива — поток захвата сразу свободен (и для «Стоп»).
        drainsPending++;
        final SurfaceVideoRecorder current = next;
        if (!drain.post(() -> {
            boolean got = false;
            try { owner.finish("segment"); got = owner.frames() > 0; }
            finally {
                final boolean produced = got;
                worker.post(() -> { drainsPending--; segmentDrained(current, produced); });
            }
        })) { drainsPending--; owner.finish("segment"); segmentDrained(current, owner.frames() > 0); }
        videoPart = savedParts.size() + 1;
        scheduleVideoPump(next);
    }
    /** Итог слива куска (поток захвата): пустые куски подряд → режим молчит; предел частей → стоп. */
    private void segmentDrained(SurfaceVideoRecorder current, boolean produced) {
        videoEmptySegments = produced ? 0 : videoEmptySegments + 1;
        if (!VideoTimeline.belongs(video, current, recording)) return; // запись уже остановлена или сменился кодер
        if (videoEmptySegments >= VideoCodecs.SEGMENT_EMPTY_LIMIT && savedParts.isEmpty()) {
            if (VideoCodecs.hasNext(videoCodecs, videoCodecIndex)) { switchSilentCodec(current); return; }
            endVideo(false);
            toast("Запись остановлена: кодер не выдаёт кадры даже по кускам. Диагностика добавлена в отчёт.");
            return;
        }
        // Кусок — SEGMENT_MS, обычная часть — до 10 МБ: кусков разрешаем вчетверо больше.
        int limit = maxParts() * 4;
        if (savedParts.size() >= limit) {
            endVideo(false);
            toast("Запись остановлена: достигнут предел частей (" + limit + "). Всё снятое сохранено.");
            return;
        }
        videoPart = savedParts.size() + 1;
        OverlayService.refresh();
    }
    /** Кодер молчит с самого начала: запомнить его как плохой для этого устройства и перейти к следующему. */
    private void switchSilentCodec(SurfaceVideoRecorder owner) {
        String bad = videoCodecs.get(videoCodecIndex);
        markSilentCodec(bad);
        try { display.setSurface(null); } catch (Exception ignored) { }
        owner.abandon("silent " + VideoCodecs.FIRST_OUTPUT_MS + " ms → next");
        video = null;
        videoCodecIndex++;
        File dir = getExternalFilesDir("scan");
        if (dir == null) { endVideo(false); toast("Хранилище недоступно"); return; }
        toast("Видео: " + bad + " не выдаёт кадры — пробую " + videoCodecs.get(videoCodecIndex));
        startRecorder(dir);
    }
    private static final String CODEC_PREFS = "video_codecs_v1";
    private java.util.Set<String> silentCodecs() {
        return new java.util.HashSet<>(getSharedPreferences(CODEC_PREFS, 0).getStringSet("silent", new java.util.HashSet<>()));
    }
    private void markSilentCodec(String name) {
        if (name == null || name.isEmpty()) return;
        java.util.Set<String> set = silentCodecs(); set.add(name);
        getSharedPreferences(CODEC_PREFS, 0).edit().putStringSet("silent", set).apply();
        VideoDiagnostics.event(this, "start", "codec_silent", name);
    }
    /** Кодеры H.264: surface — умеют вход с поверхности; buffer — принимают YUV 4:2:0 буферами. */
    private static void avcEncoders(java.util.List<String> surface, java.util.List<String> buffer) {
        try {
            for (android.media.MediaCodecInfo info : new android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (!info.isEncoder()) continue;
                boolean avc = false;
                for (String t : info.getSupportedTypes()) if ("video/avc".equalsIgnoreCase(t)) avc = true;
                if (!avc) continue;
                try {
                    int[] formats = info.getCapabilitiesForType("video/avc").colorFormats;
                    for (int f : formats)
                        if (f == android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) { surface.add(info.getName()); break; }
                    if (YuvFrames.pickColorFormat(formats) != 0) buffer.add(info.getName());
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
    }
    /** Режим буфера: каждые 1000/BUFFER_FPS мс — новый кадр из ImageReader или повтор последнего (статичный экран). */
    private void feedBufferFrame(SurfaceVideoRecorder owner) {
        long now = SystemClock.elapsedRealtime();
        if (videoFeedMs != 0 && now - videoFeedMs < 1000 / VideoCodecs.BUFFER_FPS) return;
        Image img = null;
        try {
            img = reader == null ? null : reader.acquireLatestImage();
            if (img != null) {
                Image.Plane p = img.getPlanes()[0];
                if (img.getWidth() >= videoYuv.w && img.getHeight() >= videoYuv.h) {
                    videoYuv.fromRgba(p.getBuffer(), p.getRowStride(), p.getPixelStride());
                    videoYuvReady = true;
                }
            }
        } finally { if (img != null) img.close(); }
        if (videoYuvReady && owner.queueFrame(videoYuv, (now - videoFeedOrigin) * 1000L)) videoFeedMs = now;
    }
    private void scheduleVideoPump(final SurfaceVideoRecorder owner) {
        if (!worker.postDelayed(() -> {
            if (!VideoTimeline.belongs(video, owner, recording)) return;
            try {
                if (owner.silentSinceStart(SystemClock.elapsedRealtime()) && VideoCodecs.hasNext(videoCodecs, videoCodecIndex)) {
                    switchSilentCodec(owner); return; // следующая попытка сама планирует свой pump или завершает запись
                }
                // Пока прошлый кусок ещё сливается — текущий пишет дальше (не больше двух кодеров сразу).
                if (owner.segmented() && drainsPending == 0 && SystemClock.elapsedRealtime() - owner.startedAtMs() >= VideoCodecs.SEGMENT_MS) {
                    rotateSegment(owner); return; // следующий кусок сам планирует свой pump или завершает запись
                }
                if (owner.buffered()) feedBufferFrame(owner);
                owner.pump();
                videoPart = owner.segmented() ? savedParts.size() + 1 : owner.part();
                scheduleVideoPump(owner);
            } catch (Exception e) {
                owner.event("error", e.toString());
                endVideo(false);
                toast("Запись остановлена: " + e.getMessage() + ". Готовые части сохранены, причина добавлена в отчёт.");
            }
        }, 10) && VideoTimeline.belongs(video, owner, recording)) {
            // Called on the capture worker: a rejected queue cannot keep draining the codec.
            owner.event("error", "Не удалось запланировать обработку видеокадров");
            endVideo(false);
            toast("Запись остановлена: очередь захвата недоступна. Готовые части сохранены, причина добавлена в отчёт.");
        }
    }
    /** Возвращает виртуальный экран на ImageReader только по завершении всей записи. */
    private void restoreReaderSurface() {
        if (display == null || reader == null) return;
        try { attachFreshReader(); }
        catch (Exception e) { toast("Не удалось вернуть режим снимков: " + e.getMessage()); }
    }
    /** Экран — на НОВЫЙ ImageReader того же размера (старый закрывается). BlueStacks 15.12: повторно подключённый
     *  после кодера старый ImageReader получал только оверлей, игра — чёрная. Не вышло создать — старый. */
    private void attachFreshReader() {
        if (videoW != width || videoH != height) display.resize(width, height, density);
        ImageReader next = null;
        try {
            next = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
            display.setSurface(next.getSurface());
            ImageReader old = reader;
            reader = next;
            next = null;
            if (old != null) old.close();
        } catch (Exception e) {
            if (next != null) next.close();
            display.setSurface(reader.getSurface());
        }
    }
    public static long recordingElapsedSeconds() {
        return Math.max(0, (SystemClock.elapsedRealtime() - videoStartedElapsed) / 1000);
    }
    public static String videoStatus() {
        CaptureService s = instance;
        SurfaceVideoRecorder current = s == null ? null : s.video;
        if (stopRequested) return "останавливаю";
        if (current != null && current.segmented()) return s.savedParts.isEmpty() ? "запуск" : "запись";
        return current == null || current.frames() == 0 ? "запуск"
                : current.waitingForFrames() ? "ожидание кадров" : "запись";
    }

    /** Запрос 49 (04.12): модальная плашка игры («Уведомление», «Отключено при входе [1019]», ошибки)
     *  блокирует игру — записывать дальше бессмысленно. Живых кадров во время записи нет (поверхность
     *  у кодера), поэтому последний кадр берём из ЗАКРЫТОЙ части mp4 (MediaMetadataRetriever):
     *  плашка статична и попадает в последний кадр части, закрывшейся после её появления.
     *  Детектор ничего не нажимает — запись останавливается штатно, всё снятое сохранено. */
    private void checkPartForPlate(java.io.File part) {
        if (!recording || part == null || !part.exists() || part.length() <= 0) return;
        android.media.MediaMetadataRetriever mmr = new android.media.MediaMetadataRetriever();
        try {
            mmr.setDataSource(part.getAbsolutePath());
            String dur = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
            long us = -1;
            if (dur != null) try { us = (long) (Float.parseFloat(dur) * 1000f) - 100000L; } catch (Exception ignored) {}
            android.graphics.Bitmap f = mmr.getFrameAtTime(us > 0 ? us : 0, android.media.MediaMetadataRetriever.OPTION_CLOSEST);
            if (f != null) {
                boolean plate = ErrorPlate.detect(f);
                f.recycle();
                if (plate) {
                    toast("Плашка ошибки игры — запись остановлена, снятое сохранено. Закрой плашку и нажми «Отправить».");
                    endVideo(false);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try { mmr.release(); } catch (Throwable ignored) {}
        }
    }
    private void endVideo(boolean unused) {
        if (!videoMode && video == null) return;
        recording = false; videoMode = false;
        SurfaceVideoRecorder current = video;
        video = null; // queued pumps and part callbacks no longer own the session
        final long seconds = recordingElapsedSeconds();
        // 16.12: экран — сразу обратно на ImageReader, ДО конца потока. Кусок, у которого экран забрали, отдаёт
        // кадры (как при смене куска); кусок, ещё подключённый к экрану, на «Стоп» не отдал ни одного (−32 с).
        if (!closing) restoreReaderSurface();
        OverlayService.refresh();
        if (closing || drain == null) { finishVideo(current, seconds); return; }
        // Последний кусок сливается после всех прежних (поток слива последовательный); поток захвата свободен.
        drainsPending++;
        if (current != null) toast("Запись остановлена — сохраняю последний кусок…");
        if (!drain.post(() -> {
            final boolean ok = current == null || current.finish("stop");
            worker.post(() -> { drainsPending--; summarizeVideo(ok, seconds); });
        })) { drainsPending--; finishVideo(current, seconds); }
    }
    private void finishVideo(SurfaceVideoRecorder current, long seconds) {
        boolean finalized = current == null || current.finish(closing ? "service_closing" : "stop");
        summarizeVideo(finalized, seconds);
    }
    private void summarizeVideo(boolean finalized, long seconds) {
        stopRequested = false;
        if (!savedParts.isEmpty()) {
            toast("Видео сохранено: " + videoCategory + ", частей: " + savedParts.size());
            checkRecordedLength(seconds);
        } else toast("Завершённого MP4 нет. Диагностика записи добавлена в отчёт.");
        if (!finalized) toast("Последняя часть завершена с ошибкой. Готовые части не тронуты; подробности в отчёте.");
        OverlayService.refresh();
    }
    /** 03.12 (BlueStacks): в файлах урока было по 30 с при записи 1:07 и 2:51 — остальное пропало.
     *  Сверяем длительность сохранённых частей с таймером и честно предупреждаем игрока. */
    private void checkRecordedLength(long seconds) {
        if (seconds < 20) return;
        long ms = 0;
        for (File f : new java.util.ArrayList<>(savedParts)) {
            MediaMetadataRetriever m = new MediaMetadataRetriever();
            try {
                m.setDataSource(f.getAbsolutePath());
                String d = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (d != null) ms += Long.parseLong(d);
            } catch (Exception ignored) {
            } finally {
                try { m.release(); } catch (Exception ignored) {}
            }
        }
        long got = ms / 1000;
        VideoDiagnostics.event(this, "summary", "duration", "elapsed_s=" + seconds + " recorded_ms=" + ms + " parts=" + savedParts.size());
        if (got * 10 < seconds * 8)
            toast("Внимание: в видео записалось только " + got + " с из " + seconds + " с. Обнаружен разрыв записи; причина требует проверки, диагностика добавлена в отчёт.");
    }
    private void cleanup() {
        synchronized (this) {
            if (closing) return;
            closing = true;
            ready = false;
            if (activeShot != null) finishShot(activeShot, false);
        }
        if (videoMode || video != null) endVideo(false);
        if (instance == this) instance = null;
        if (display != null) { try { display.release(); } catch (Exception ignored) {} display = null; }
        if (reader != null) { try { reader.close(); } catch (Exception ignored) {} reader = null; }
        if (projection != null) {
            try { projection.unregisterCallback(callback); projection.stop(); } catch (Exception ignored) {}
            projection = null;
        }
        OverlayService.refresh();
        stopForeground(true);
    }
    private void toast(String message) { main.post(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show()); }
    @Override public void onDestroy() {
        synchronized (this) {
            ready = false;
            if (activeShot != null) finishShot(activeShot, false);
        }
        if (instance == this) instance = null;
        worker.post(() -> { cleanup(); captureThread.quitSafely(); if (drainThread != null) drainThread.quitSafely(); });
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent i) { return null; }
}
