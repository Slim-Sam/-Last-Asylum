package ru.doublejoy.asylumhelper;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Служба спецвозможностей автопрохода (03.12.2026). Умеет ровно три вещи: коснуться/провести по точкам маршрута,
 * нажать системное «Назад» и сказать, какое приложение на переднем плане. Решений сама не принимает — их принимает AutoRoute.
 */
public class AutoTapService extends AccessibilityService {
    private static volatile AutoTapService instance;
    private static volatile String lastPackage = "";
    public interface Done { void done(boolean ok); }
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override protected void onServiceConnected() { instance = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null || e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || e.getPackageName() == null) return;
        String p = e.getPackageName().toString();
        if (!p.equals(getPackageName()) && !p.equals("com.android.systemui")) lastPackage = p;
    }
    @Override public void onInterrupt() {}
    @Override public boolean onUnbind(android.content.Intent intent) { instance = null; return super.onUnbind(intent); }
    @Override public void onDestroy() { instance = null; super.onDestroy(); }

    public static boolean enabled() { return instance != null; }
    /** Пакет активного окна; если окно не читается — последний пакет из событий смены окна. */
    public static String foreground() {
        AutoTapService s = instance;
        if (s == null) return "";
        try {
            AccessibilityNodeInfo n = s.getRootInActiveWindow();
            if (n != null) {
                CharSequence p = n.getPackageName();
                n.recycle();
                if (p != null && !p.toString().equals(s.getPackageName())) return p.toString();
            }
        } catch (Exception ignored) {}
        return lastPackage;
    }
    /** Касание (x0,y0 = x1,y1) или проведение, координаты экрана в пикселях. */
    public static boolean gesture(float x0, float y0, float x1, float y1, long ms, Done done) {
        AutoTapService s = instance;
        if (s == null) return false;
        try {
            Path path = new Path();
            path.moveTo(Math.max(0, x0), Math.max(0, y0));
            if (Math.abs(x1 - x0) > 1 || Math.abs(y1 - y0) > 1) path.lineTo(Math.max(0, x1), Math.max(0, y1));
            GestureDescription g = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(path, 0, Math.max(40, Math.min(3000, ms)))).build();
            return s.dispatchGesture(g, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription d) { s.main.post(() -> done.done(true)); }
                @Override public void onCancelled(GestureDescription d) { s.main.post(() -> done.done(false)); }
            }, null);
        } catch (Exception e) { return false; }
    }
    public static boolean back() {
        AutoTapService s = instance;
        return s != null && s.performGlobalAction(GLOBAL_ACTION_BACK);
    }
}
