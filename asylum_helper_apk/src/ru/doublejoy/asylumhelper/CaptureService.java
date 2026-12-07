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
import android.media.MediaRecorder;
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
 * Видео (02.12.2026): тот же виртуальный экран временно переключается на поверхность MediaRecorder
 * (H.264, ширина 720). Каждая часть не больше VIDEO_MAX_BYTES, чтобы ушла одной порцией отправки
 * (ProfileUploader.MAX_TOTAL 16 МБ); при заполнении части запись продолжается автоматически
 * следующей частью (на BlueStacks setNextOutputFile не работает — делаем явный перезапуск)
 * (setNextOutputFile), до VIDEO_MAX_PARTS частей. Кадры для разбора ассистент вырезает сам по паузам.
 * Ловушка 1.0.8: кодер с поверхности получает ≈50 кадр/с независимо от setVideoFrameRate и тратит
 * битрейт/заявленные кадры на каждый реальный кадр: 1,5 Мбит при 15 кадр/с дали 5,3 Мбит/с и 15 МБ за 23 с.
 */
public class CaptureService extends Service {
    /** 720 px по ширине: уровни x/5, цифры статов и подписи читаются; кадр в 9 раз легче PNG 1080. */
    static final int CAP_MAX_W = 720;
    private static final int JPEG_QUALITY = 85;
    private static final int FIRST_GRAB_MS = 150, RETRY_MS = 80, MAX_TRIES = 12;
    /** Заявленные значения; реально ≈50 кадр/с и ≈3,4 Мбит/с — часть 15 МБ примерно за 35–40 с. */
    static final int VIDEO_FPS = 30, VIDEO_BITRATE = 2_000_000;
    /** Запас до 16 МБ на manifest и ZIP-заголовки. */
    static final long VIDEO_MAX_BYTES = 15L * 1024 * 1024;
    /** До 24 частей: на телефоне ≈10–12 мин (реальный битрейт в ~2,5 раза выше заявленного —
     *  телефон, как и BlueStacks, не соблюдает setVideoEncodingBitRate). Части после заполнения
     *  продолжаются автоматически, игроку можно не трогать кнопку. */
    static final int VIDEO_MAX_PARTS = 24;
    /** Уроки (lesson_*) длиннее: до 60 частей ≈ 20–30 мин записи (05.12: 20 мин = 40–48 частей). */
    static final int LESSON_MAX_PARTS = 60;
    private int maxParts() { return videoCategory.startsWith("lesson_") ? LESSON_MAX_PARTS : VIDEO_MAX_PARTS; }
    private static volatile CaptureService instance;
    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread captureThread;
    private Handler worker;
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private int density, width, height, tries;
    private String category = "scan";
    private volatile boolean ready;
    private boolean closing, capturing;
    private MediaRecorder recorder;
    private File videoFile, videoTmp, nextFile, nextTmp;
    private int videoPart;
    /** Режим записи включён (даже в паузе между частями) — плашка «■ Стоп» не мигает меню. */
    private volatile boolean videoMode;
    /** Сохранённые части текущей записи — для сверки длительности с таймером после «■ Стоп». */
    private final java.util.List<File> savedParts = new java.util.ArrayList<>();
    /** Сторож записи: если текущая часть не растёт 10 с — рекордер умер тихо; конец серии и автопродолжение. */
    private long lastWatchSize = -1;
    private int staleTicks;
    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (!recording || videoTmp == null) return;
            long sz = videoTmp.length();
            if (sz == lastWatchSize) {
                if (++staleTicks >= 2) {
                    staleTicks = 0;
                    toast("Запись остановилась сама — сохраняю часть и продолжаю автоматически");
                    endVideo(true);   // limitReached → salvage части + continueNextPart
                    return;
                }
            } else staleTicks = 0;
            lastWatchSize = sz;
            worker.postDelayed(watch, 5000);
        }
    };
    private String videoCategory = "scan";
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
            // Во время записи поверхность принадлежит MediaRecorder: размер не меняем, игра в портрете.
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
        CaptureService s = instance;
        return s != null && s.ready && s.worker.post(() -> s.requestFrame(key));
    }
    /** Автопроход: сообщение о результате снимка (сохранён / нет) после возврата окна. */
    public interface ShotDone { void done(boolean saved); }
    private static volatile ShotDone shotListener;
    public static boolean takeScreenshot(String key, ShotDone listener) {
        shotListener = listener;
        boolean ok = takeScreenshot(key);
        if (!ok) shotListener = null;
        return ok;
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
                try { s.lastThumb = thumbOf(copy); } catch (Throwable ignored) {}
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
    public static boolean grabThumb(ThumbDone cb) {
        CaptureService s = instance;
        return s != null && s.ready && s.worker.post(() -> s.thumb(cb));
    }
    /** Новых кадров нет, пока экран не меняется, — тогда годится эскиз последнего полученного кадра. */
    private void thumb(ThumbDone cb) {
        byte[] result = lastThumb;
        if (!closing && reader != null && !recording && !capturing) {
            Image img = null;
            Bitmap bitmap = null;
            try {
                img = reader.acquireLatestImage();
                if (img != null) {
                    bitmap = toBitmap(img);
                    img.close();
                    img = null;
                    result = lastThumb = thumbOf(bitmap);
                }
            } catch (Throwable ignored) {
            } finally {
                if (bitmap != null) bitmap.recycle();
                if (img != null) img.close();
            }
        }
        final byte[] out = result;
        main.post(() -> cb.done(out));
    }
    /** Обход героев: полный кадр (копия) для распознавания; потребитель обязан вызвать bitmap.recycle(). */
    public interface FrameDone { void done(android.graphics.Bitmap frame); }
    public static boolean grabFrame(FrameDone cb) {
        CaptureService s = instance;
        return s != null && s.ready && s.worker.post(() -> s.frame(cb));
    }

    /** Мини-скрин шага (протокол решений, запрос 58): уменьшенный JPEG текущего кадра в scan-папку.
     *  Масштабированная копия создаётся синхронно ДО возврата из saveMini, чтобы вызывающий поток
     *  мог безопасно вызвать src.recycle() без гонки с нативным Skia в потоке helper-capture. */
    public static boolean saveMini(android.graphics.Bitmap src, String name) {
        CaptureService s = instance;
        if (s == null || !s.ready || src == null || src.isRecycled() || src.getWidth() <= 0 || src.getHeight() <= 0) return false;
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
            try {
                java.io.File dir = s.getExternalFilesDir("scan");
                if (dir == null) return;
                java.io.File dst = new java.io.File(dir, name);
                java.io.File tmp = new java.io.File(dir, name + ".tmp");
                try {
                    boolean ok;
                    try (java.io.FileOutputStream f = new java.io.FileOutputStream(tmp)) {
                        ok = ownedSmall.compress(android.graphics.Bitmap.CompressFormat.JPEG, 42, f);
                    }
                    if (ok) tmp.renameTo(dst);
                } finally {
                    if (tmp.exists()) tmp.delete();
                }
            } catch (Throwable ignored) {
            } finally {
                ownedSmall.recycle();
            }
        });
        if (!posted) ownedSmall.recycle();
        return posted;
    }
    static boolean deleteConfirmedCnnMini(String name, Runnable onDeleted) {
        CaptureService s = instance;
        if (s == null || s.worker == null || name == null || !name.matches("cnn_step_[0-9]+_[0-9]+\\.jpg")) return false;
        return s.worker.post(() -> {
            try {
                java.io.File dir = s.getExternalFilesDir("scan");
                if (dir == null) return;
                java.io.File file = new java.io.File(dir, name);
                if ((!file.exists() || file.delete()) && onDeleted != null) onDeleted.run();
            } catch (Exception ignored) {}
        });
    }

    /** Как thumb(), но отдаёт весь кадр; новых кадров нет, пока экран не меняется, — отдаётся последний. */
    private void frame(FrameDone cb) {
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
                    try { lastThumb = thumbOf(bitmap); } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {
            } finally {
                if (img != null) img.close();
            }
        }
        final Bitmap out = result;
        main.post(() -> cb.done(out));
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
        // Пауза автопродолжения: recording=false — отменяем серию, чтобы плашка ушла.
        if (!s.recording && s.videoMode) { s.videoMode = false; s.main.post(() -> OverlayService.restore()); return true; }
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
    private void requestFrame(String key) {
        if (closing || reader == null) { OverlayService.restore(); return; }
        if (capturing) { toast("Снимок уже создаётся"); return; }
        if (recording) { toast("Идёт запись видео — сначала нажми «■ Стоп»"); OverlayService.restore(); return; }
        capturing = true;
        tries = 0;
        category = key != null && key.matches("[a-z0-9_]{1,60}") ? key : "scan";
        // Окно скрывается на UI-потоке ДО отсчёта задержки нового кадра.
        main.post(() -> {
            if (!ready) return;
            OverlayService.hideForCapture();
            worker.post(this::discardAndGrab);
        });
    }
    private void discardAndGrab() {
        if (closing || reader == null) { capturing = false; OverlayService.restore(); return; }
        try { Image old = reader.acquireLatestImage(); if (old != null) old.close(); } catch (Exception ignored) {}
        worker.postDelayed(this::grab, FIRST_GRAB_MS);
    }
    private void grab() {
        if (closing || reader == null) { capturing = false; OverlayService.restore(); return; }
        Image img = null;
        Bitmap bitmap = null;
        boolean retry = false, saved = false;
        try {
            img = reader.acquireLatestImage();
            if (img == null) {
                if (++tries < MAX_TRIES) { retry = true; worker.postDelayed(this::grab, RETRY_MS); return; }
                throw new IllegalStateException("Кадр не получен");
            }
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
                if (!tmp.renameTo(file)) throw new IllegalStateException("Не удалось завершить запись снимка");
                saved = true;
            } finally { tmp.delete(); }
            try { lastThumb = thumbOf(bitmap); } catch (Throwable ignored) {}
            toast("Снимок сохранён: " + category);
            final String savedCategory = category;
            main.post(() -> {
                MainActivity a = MainActivity.get();
                if (a != null) a.notifyScanDone(savedCategory, file.getName());
            });
        } catch (OutOfMemoryError e) {
            toast("Недостаточно памяти для снимка. Уменьши разрешение экрана и повтори попытку.");
        } catch (Exception e) {
            toast("Не удалось сохранить снимок: " + e.getMessage());
        } finally {
            if (bitmap != null) bitmap.recycle();
            if (img != null) img.close();
            if (!retry) {
                capturing = false;
                OverlayService.restore();
                ShotDone l = shotListener;
                shotListener = null;
                final boolean ok = saved;
                if (l != null) main.post(() -> l.done(ok));
            }
        }
    }
    private void beginVideo(String key) {
        if (closing || display == null || reader == null) { OverlayService.restore(); return; }
        if (recording) { toast("Запись уже идёт"); return; }
        if (capturing) { toast("Снимок ещё создаётся — повтори через секунду"); return; }
        videoMode = true;
        videoCategory = key != null && key.matches("[a-z0-9_]{1,60}") ? key : "scan";
        // Кодеры H.264 надёжно принимают стороны, кратные 16; искажение пропорций меньше 1%.
        videoW = Math.max(16, (width / 16) * 16);
        videoH = Math.max(16, (height / 16) * 16);
        File dir = getExternalFilesDir("scan");
        if (dir == null) { toast("Хранилище недоступно"); OverlayService.restore(); return; }
        File file = new File(dir, videoCategory + "_" + System.currentTimeMillis() + "_" + java.util.UUID.randomUUID().toString().substring(0, 8) + ".mp4");
        File tmp = new File(dir, file.getName() + ".tmp");
        MediaRecorder r = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
        boolean switched = false;
        try {
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            r.setOutputFile(tmp.getAbsolutePath());
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            r.setVideoSize(videoW, videoH);
            r.setVideoFrameRate(VIDEO_FPS);
            r.setVideoEncodingBitRate(VIDEO_BITRATE);
            r.setMaxFileSize(VIDEO_MAX_BYTES);
            r.setOnInfoListener((mr, what, extra) -> {
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) worker.post(() -> endVideo(true));
                else if (Build.VERSION.SDK_INT >= 26 && what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING) worker.post(this::prepareNextPart);
                else if (Build.VERSION.SDK_INT >= 26 && what == MediaRecorder.MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED) worker.post(this::finishPart);
            });
            r.setOnErrorListener((mr, what, extra) -> worker.post(() -> { toast("Ошибка записи видео (" + what + ")"); endVideo(false); }));
            r.prepare();
            if (videoW != width || videoH != height) display.resize(videoW, videoH, density);
            display.setSurface(r.getSurface());
            switched = true;
            r.start();
            recorder = r;
            videoFile = file;
            videoTmp = tmp;
            nextFile = nextTmp = null;
            videoPart = 1;
            savedParts.clear();
            videoStartedMs = System.currentTimeMillis();
            recording = true;
            lastWatchSize = -1; staleTicks = 0;
            worker.postDelayed(watch, 5000);
            toast("Запись видео: " + videoCategory + ". Листай медленно, на каждом экране задержись на секунду.");
        } catch (Exception e) {
            try { r.reset(); } catch (Exception ignored) {}
            r.release();
            tmp.delete();
            if (switched || videoW != width || videoH != height) restoreReaderSurface();
            toast("Не удалось начать запись: " + e.getMessage());
        } finally {
            OverlayService.restore();
        }
    }
    /** Возвращает виртуальный экран на ImageReader снимков. */
    private void restoreReaderSurface() {
        if (display == null || reader == null) return;
        try {
            if (videoW != width || videoH != height) display.resize(width, height, density);
            display.setSurface(reader.getSurface());
        } catch (Exception e) { toast("Не удалось вернуть режим снимков: " + e.getMessage()); }
    }
    private File newVideoFile(File dir) {
        return new File(dir, videoCategory + "_" + System.currentTimeMillis() + "_" + java.util.UUID.randomUUID().toString().substring(0, 8) + ".mp4");
    }
    /** Android 8+: часть почти заполнена — назначаем следующий файл, запись продолжится без паузы. */
    private void prepareNextPart() {
        if (!recording || recorder == null || nextTmp != null || videoPart >= maxParts() || Build.VERSION.SDK_INT < 26) return;
        File dir = getExternalFilesDir("scan");
        if (dir == null) return;
        File file = newVideoFile(dir), tmp = new File(dir, file.getName() + ".tmp");
        try {
            recorder.setNextOutputFile(tmp);
            nextFile = file;
            nextTmp = tmp;
        } catch (Exception e) { tmp.delete(); } // не вышло — на пределе запись просто остановится
    }
    /** Рекордер перешёл в следующий файл: предыдущая часть закрыта и готова к отправке. */
    private void finishPart() {
        if (!recording || nextTmp == null) return;
        final java.io.File closedFile = videoFile;
        boolean saved = saveVideoPart(videoTmp, videoFile);
        videoFile = nextFile;
        videoTmp = nextTmp;
        nextFile = nextTmp = null;
        videoPart++;
        toast(saved ? "Часть " + (videoPart - 1) + " видео сохранена, запись продолжается" : "Часть " + (videoPart - 1) + " не сохранилась, запись продолжается");
        if (videoPart >= maxParts()) toast("Это последняя часть: на пределе запись остановится");
        if (saved) checkPartForPlate(closedFile);   // запрос 49: плашка ошибки = немедленный стоп
    }

    /** Запрос 49 (04.12): модальная плашка игры («Уведомление», «Отключено при входе [1019]», ошибки)
     *  блокирует игру — записывать дальше бессмысленно. Живых кадров во время записи нет (поверхность
     *  у MediaRecorder), поэтому последний кадр берём из ЗАКРЫТОЙ части mp4 (MediaMetadataRetriever):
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
    private boolean saveVideoPart(File tmp, File file) {
        if (tmp == null || file == null) return false;
        if (tmp.length() <= 0 || !tmp.renameTo(file)) { tmp.delete(); return false; }
        savedParts.add(file);
        final String cat = videoCategory, name = file.getName();
        main.post(() -> {
            MainActivity a = MainActivity.get();
            if (a != null) a.notifyScanDone(cat, name);
        });
        return true;
    }
    private void endVideo(boolean limitReached) {
        if (!recording || recorder == null) return;
        recording = false;
        // Автопродолжение оставит videoMode включённым; без него — гасим (плашка уйдёт).
        if (!(limitReached && videoPart < maxParts())) videoMode = false;
        MediaRecorder r = recorder;
        recorder = null;
        long seconds = Math.max(0, (System.currentTimeMillis() - videoStartedMs) / 1000);
        boolean stopped = true;
        try { r.stop(); }
        catch (RuntimeException e) { stopped = false; } // рекордер мог тихо умереть ещё на пределе части — данные в tmp
        try { r.reset(); } catch (Exception ignored) {}
        r.release();
        if (!closing) restoreReaderSurface();
        int parts = videoPart;
        // 05.12 (телефон игрока): рекордер иногда останавливается сам на 15 МБ без события, приложение
        // продолжает «запись», а при «■ Стоп» stop() бросает исключение — и раньше здесь tmp СТИРАЛСЯ,
        // теряя всё снятое. Теперь снятое не удаляем никогда: сохраняем даже при сбойном stop().
        boolean saved = videoTmp != null && videoTmp.length() > 0 && saveVideoPart(videoTmp, videoFile);
        if (!saved && videoTmp != null && videoTmp.exists()) {
            toast("Последняя часть не сохранилась (" + videoTmp.length() + " байт) — снятое ранее не тронуто");
        }
        // Переход в следующую часть мог случиться прямо перед остановкой: хвост тоже сохраняем.
        if (nextTmp != null) { if (nextTmp.length() > 0 && saveVideoPart(nextTmp, nextFile)) { parts++; saved = true; } else nextTmp.delete(); }
        nextFile = nextTmp = null;
        if (saved) toast("Видео сохранено: " + videoCategory + ", " + seconds + " с" + (parts > 1 ? ", частей: " + parts : "")
                + (!stopped ? " (рекордер остановился сам — часть восстановлена)" : "")
                + (limitReached && videoPart >= maxParts() ? ". Предел частей — отправь снятое и начни новое видео." : ""));
        else if (parts <= 1) toast("Видео не сохранено: запись даже не началась писать");
        if (saved) checkRecordedLength(seconds);
        worker.removeCallbacks(watch);
        // 05.12 (BlueStacks): предел 15 МБ при реальном битрейте 5+ Мбит/с — это всего ~25 с записи.
        // Раньше на этом запись заканчивалась, и игрок, не заметив, продолжал «показывать урок» в пустоту.
        // Теперь сама продолжаем следующей частью, пока части не кончатся; игроку можно не трогать кнопку.
        if (limitReached && saved && videoPart < maxParts()) { worker.postDelayed(() -> continueNextPart(), 300); return; }
        OverlayService.restore();
    }
    /** Автопродолжение после заполнения части: новый MediaRecorder, тот же ключ и счётчик частей. */
    private void continueNextPart() {
        if (closing || display == null || reader == null) { videoMode = false; OverlayService.restore(); return; }
        if (recording) return;
        videoPart++;
        File dir = getExternalFilesDir("scan");
        if (dir == null) { OverlayService.restore(); return; }
        File file = newVideoFile(dir), tmp = new File(dir, file.getName() + ".tmp");
        MediaRecorder r = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
        boolean switched = false;
        try {
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            r.setOutputFile(tmp.getAbsolutePath());
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            r.setVideoSize(videoW, videoH);
            r.setVideoFrameRate(VIDEO_FPS);
            r.setVideoEncodingBitRate(VIDEO_BITRATE);
            r.setMaxFileSize(VIDEO_MAX_BYTES);
            r.setOnInfoListener((mr, what, extra) -> {
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) worker.post(() -> endVideo(true));
                else if (Build.VERSION.SDK_INT >= 26 && what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING) worker.post(this::prepareNextPart);
                else if (Build.VERSION.SDK_INT >= 26 && what == MediaRecorder.MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED) worker.post(this::finishPart);
            });
            r.setOnErrorListener((mr, what, extra) -> worker.post(() -> { toast("Ошибка записи видео (" + what + ")"); endVideo(false); }));
            r.prepare();
            if (videoW != width || videoH != height) display.resize(videoW, videoH, density);
            display.setSurface(r.getSurface());
            switched = true;
            r.start();
            recorder = r;
            videoFile = file;
            videoTmp = tmp;
            nextFile = nextTmp = null;
            recording = true;
            lastWatchSize = -1; staleTicks = 0;
            worker.postDelayed(watch, 5000);
        } catch (Exception e) {
            try { r.reset(); } catch (Exception ignored) {}
            r.release();
            tmp.delete();
            if (switched || videoW != width || videoH != height) restoreReaderSurface();
            videoMode = false;
            toast("Автопродолжение не удалось (" + e.getMessage() + ") — запись завершена, снятые части сохранены");
            OverlayService.restore();
            return;
        } finally {
            if (!recording) OverlayService.restore();
        }
    }
    /** 03.12 (BlueStacks): в файлах урока было по 30 с при записи 1:07 и 2:51 — остальное пропало.
     *  Сверяем длительность сохранённых частей с таймером и честно предупреждаем игрока. */
    private void checkRecordedLength(long seconds) {
        if (seconds < 20) return;
        long ms = 0;
        for (File f : savedParts) {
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
        if (got * 10 < seconds * 8)
            toast("Внимание: в видео записалось только " + got + " с из " + seconds + " с. Остальное устройство потеряло — лучше повторить запись короткими кусками по 25–30 с.");
    }
    private void cleanup() {
        if (closing) return;
        if (recording) endVideo(false);
        closing = true;
        ready = false;
        if (instance == this) instance = null;
        if (display != null) { try { display.release(); } catch (Exception ignored) {} display = null; }
        if (reader != null) { try { reader.close(); } catch (Exception ignored) {} reader = null; }
        if (projection != null) {
            try { projection.unregisterCallback(callback); projection.stop(); } catch (Exception ignored) {}
            projection = null;
        }
        OverlayService.restore();
        stopForeground(true);
    }
    private void toast(String message) { main.post(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show()); }
    @Override public void onDestroy() {
        ready = false;
        if (instance == this) instance = null;
        worker.post(() -> { cleanup(); captureThread.quitSafely(); });
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent i) { return null; }
}
