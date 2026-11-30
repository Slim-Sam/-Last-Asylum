package ru.doublejoy.asylumhelper;

import android.app.Service;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;

/** Плавающий пузырь поверх игры: тап → открыть Помощник. */
public class OverlayService extends Service {

    public static volatile boolean running = false;
    private WindowManager wm;
    private View bubble;

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        ImageView iv = new ImageView(this);
        iv.setImageResource(R.drawable.ic_launcher);
        iv.setAlpha(0.85f);

        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 40; lp.y = 220;

        final int[] down = new int[]{0, 0};
        final int[] start = new int[]{0, 0};
        final boolean[] moved = new boolean[]{false};

        iv.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = (int) ev.getRawX(); down[1] = (int) ev.getRawY();
                    start[0] = lp.x; start[1] = lp.y;
                    moved[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int dx = (int) ev.getRawX() - down[0], dy = (int) ev.getRawY() - down[1];
                    if (Math.abs(dx) + Math.abs(dy) > 12) moved[0] = true;
                    lp.x = start[0] + dx; lp.y = start[1] + dy;
                    wm.updateViewLayout(iv, lp);
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved[0]) openMain();
                    return true;
            }
            return false;
        });

        bubble = iv;
        wm.addView(iv, lp);
    }

    private void openMain() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
    }

    @Override
    public void onDestroy() {
        running = false;
        if (bubble != null && wm != null) {
            try { wm.removeView(bubble); } catch (Exception ignored) {}
        }
        super.onDestroy();
    }

    @Override
    public int onStartCommand(Intent i, int f, int id) { return START_STICKY; }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
