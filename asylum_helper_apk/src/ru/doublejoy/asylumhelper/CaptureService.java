package ru.doublejoy.asylumhelper;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Захват экрана через MediaProjection: один кадр → PNG в scan/. */
public class CaptureService extends Service {

    public static final String CH = "helper_capture";
    private static MediaProjection mp;
    private static VirtualDisplay vd;
    private static ImageReader reader;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile boolean armed = false;
    private static int grabTries = 0;

    private static Notification note;
    private static volatile String scanKey = "scan";

    public static void begin(Activity act, int resultCode, Intent data, String key) {
        scanKey = (key == null || key.length() == 0) ? "scan" : key;
        Context c = (act != null) ? act.getApplicationContext() : App.ctx();
        if (c == null) return; // защита: Application ещё не создан — не падаем
        try {
            note = new Notification.Builder(c, ensureChannel(c))
                    .setSmallIcon(android.R.drawable.ic_menu_camera)
                    .setContentTitle("Помощник: захват экрана")
                    .build();
        } catch (Exception e) { note = null; }
        try {
            c.startForegroundService(new Intent(c, CaptureService.class));
        } catch (Exception ignored) {}
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) c.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mp != null) { try { mp.stop(); } catch (Exception ignored) {} }
            mp = mpm.getMediaProjection(resultCode, data);
            if (mp == null) { toast("Разрешение не выдано"); stopSvc(); return; }
            DisplayMetrics dm = c.getResources().getDisplayMetrics();
            int w = dm.widthPixels, h = dm.heightPixels, d = dm.densityDpi;
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(r -> { /* кадры приходят фоном */ }, main);
            vd = mp.createVirtualDisplay("helper", w, h, d, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(), null, main);
            armed = true;
            grabTries = 0;
            main.postDelayed(CaptureService::grab, 800);
        } catch (Exception e) {
            toast("Захват не запущен: " + e.getMessage());
            stopSvc();
        }
    }

    private static void grab() {
        if (!armed) return;
        try {
            Image img = reader.acquireLatestImage();
            if (img == null) {
                if (++grabTries < 8) { main.postDelayed(CaptureService::grab, 300); return; }
                toast("Кадр не получен"); stopSvc(); return;
            }
            int w = img.getWidth(), h = img.getHeight();
            Image.Plane p = img.getPlanes()[0];
            ByteBuffer bb = p.getBuffer().duplicate();
            bb.order(ByteOrder.LITTLE_ENDIAN);
            int row = p.getRowStride(), pix = p.getPixelStride();
            int[] px = new int[w * h];
            byte[] line = new byte[row];
            for (int y = 0; y < h; y++) {
                bb.position(y * row);
                bb.get(line, 0, row);
                java.nio.IntBuffer ib = ByteBuffer.wrap(line).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
                for (int x = 0; x < w; x++) {
                    int rgba = ib.get(x);
                    int r = (rgba) & 0xFF, g = (rgba >> 8) & 0xFF, b = (rgba >> 16) & 0xFF;
                    px[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
            }
            img.close();
            Bitmap bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
            File f = save(bmp);
            toast(f != null ? "Скрин сохранён: " + scanKey : "Не сохранено");
            MainActivity m = MainActivity.get();
            if (m != null && f != null) {
                final String fname = f.getName();
                main.postDelayed(() -> m.runOnUiThread(() -> m.notifyScanDone(scanKey, fname)), 300);
            }
            stopSvc();
        } catch (Exception e) {
            toast("Ошибка захвата: " + e.getMessage());
            stopSvc();
        }
    }

    private static File save(Bitmap bmp) {
        try {
            File dir = App.ctx().getExternalFilesDir("scan");
            File f = new File(dir, scanKey + "_" + System.currentTimeMillis() + ".png");
            FileOutputStream fo = new FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.PNG, 95, fo);
            fo.close();
            return f;
        } catch (Exception e) { return null; }
    }

    private static void stopSvc() {
        armed = false;
        try { if (vd != null) vd.release(); } catch (Exception ignored) {}
        try { if (mp != null) mp.stop(); } catch (Exception ignored) {}
        vd = null; mp = null; reader = null;
        try { App.ctx().stopService(new Intent(App.ctx(), CaptureService.class)); } catch (Exception ignored) {}
    }

    private static String ensureChannel(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CH, "Захват экрана", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(ch);
        return CH;
    }

    private static void toast(String s) {
        Context c = App.ctx();
        if (c == null || s == null) return;
        main.post(() -> android.widget.Toast.makeText(c, s, android.widget.Toast.LENGTH_SHORT).show());
    }

    @Override
    public int onStartCommand(Intent i, int f, int id) {
        if (note != null) {
            try {
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    startForeground(52, note, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
                } else {
                    startForeground(52, note);
                }
            } catch (Exception ignored) {}
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent i) { return null; }
}
