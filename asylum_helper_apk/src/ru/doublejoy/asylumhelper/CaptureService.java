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
 */
public class CaptureService extends Service {
    /** 720 px по ширине: уровни x/5, цифры статов и подписи читаются; кадр в 9 раз легче PNG 1080. */
    static final int CAP_MAX_W = 720;
    private static final int JPEG_QUALITY = 85;
    private static final int FIRST_GRAB_MS = 150, RETRY_MS = 80, MAX_TRIES = 12;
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

    private final MediaProjection.Callback callback = new MediaProjection.Callback() {
        @Override public void onStop() {
            toast("Захват экрана остановлен системой");
            stopService(new Intent(CaptureService.this, OverlayService.class));
            cleanup();
            stopSelf();
        }
        @Override public void onCapturedContentResize(int w, int h) {
            if (closing || w <= 0 || h <= 0 || display == null) return;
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
        boolean retry = false;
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
            } finally { tmp.delete(); }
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
            if (!retry) { capturing = false; OverlayService.restore(); }
        }
    }
    private void cleanup() {
        if (closing) return;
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
