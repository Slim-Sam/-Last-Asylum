package ru.doublejoy.asylumhelper;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Служба спецвозможностей автопрохода (03.12.2026). Умеет: коснуться/провести по точкам маршрута (с 14.12 ещё
 * щипок двумя пальцами и свайп с удержанием для скриптов), нажать системное «Назад» и сказать, какое приложение на
 * переднем плане. Решений сама не принимает — их принимают AutoRoute и ScriptRunner.
 */
public class AutoTapService extends AccessibilityService {
    private static volatile AutoTapService instance;
    private static volatile String lastPackage = "";
    public interface Done { void done(boolean ok); }
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override protected void onServiceConnected() { lastPackage = ""; instance = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (instance != this || e == null || e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence p = e.getPackageName();
        // A helper/system/unknown window must invalidate a previous game event.
        lastPackage = p == null ? "" : p.toString();
    }
    @Override public void onInterrupt() {}
    @Override public boolean onUnbind(android.content.Intent intent) {
        if (instance == this) { instance = null; lastPackage = ""; }
        return super.onUnbind(intent);
    }
    @Override public void onDestroy() {
        if (instance == this) { instance = null; lastPackage = ""; }
        super.onDestroy();
    }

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
                // An active helper window is not evidence that the game is foreground.
                return p == null ? "" : p.toString();
            }
        } catch (Exception ignored) {}
        return lastPackage;
    }
    /** Касание (x0,y0 = x1,y1) или проведение, координаты экрана в пикселях. */
    public static boolean gesture(float x0, float y0, float x1, float y1, long ms, Done done) {
        AutoTapService s = instance;
        if (s == null || done == null) return false;
        // A bad coordinate is a bug or corrupted route, never permission to tap
        // the screen edge: Math.max(0, x) used to move -x to the left edge (back arrow).
        if (!validCoordinate(x0) || !validCoordinate(y0) || !validCoordinate(x1) || !validCoordinate(y1)) return false;
        try {
            Path path = new Path();
            path.moveTo(x0, y0);
            if (Math.abs(x1 - x0) > 1 || Math.abs(y1 - y0) > 1) path.lineTo(x1, y1);
            GestureDescription g = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(path, 0, Math.max(40, Math.min(3000, ms)))).build();
            return s.dispatchGesture(g, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription d) { s.main.post(() -> done.done(true)); }
                @Override public void onCancelled(GestureDescription d) { s.main.post(() -> done.done(false)); }
            }, null);
        } catch (Exception e) { return false; }
    }
    /**
     * Щипок (скрипты, 14.12): два пальца одновременно, штрихи {x0,y0,x1,y1} в пикселях экрана.
     * Пальцы сходятся — карта отдаляется; расходятся — приближается.
     */
    public static boolean pinch(float[] a, float[] b, long ms, Done done) {
        AutoTapService s = instance;
        if (s == null || done == null || a == null || b == null || a.length != 4 || b.length != 4) return false;
        for (int i = 0; i < 4; i++) if (!validCoordinate(a[i]) || !validCoordinate(b[i])) return false;
        try {
            long d = Math.max(100, Math.min(3000, ms));
            Path pa = new Path(); pa.moveTo(a[0], a[1]); pa.lineTo(a[2], a[3]);
            Path pb = new Path(); pb.moveTo(b[0], b[1]); pb.lineTo(b[2], b[3]);
            GestureDescription g = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(pa, 0, d))
                    .addStroke(new GestureDescription.StrokeDescription(pb, 0, d)).build();
            return s.dispatchGesture(g, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription x) { s.main.post(() -> done.done(true)); }
                @Override public void onCancelled(GestureDescription x) { s.main.post(() -> done.done(false)); }
            }, null);
        } catch (Exception e) { return false; }
    }
    /**
     * Проведение с остановкой пальца в конце на hold мс (Android 8+): игра не получает скорость отпускания
     * и не «докручивает» карту по инерции — шаг обхода предсказуем. На Android 7 или hold=0 — обычное проведение.
     */
    public static boolean swipeHold(float x0, float y0, float x1, float y1, long ms, long hold, Done done) {
        AutoTapService s = instance;
        if (s == null || done == null) return false;
        if (hold <= 0 || android.os.Build.VERSION.SDK_INT < 26) return gesture(x0, y0, x1, y1, ms, done);
        if (!validCoordinate(x0) || !validCoordinate(y0) || !validCoordinate(x1) || !validCoordinate(y1)) return false;
        try {
            Path path = new Path(); path.moveTo(x0, y0); path.lineTo(x1, y1);
            final GestureDescription.StrokeDescription move =
                    new GestureDescription.StrokeDescription(path, 0, Math.max(40, Math.min(3000, ms)), true);
            return s.dispatchGesture(new GestureDescription.Builder().addStroke(move).build(), new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription d) {
                    boolean sent = false;
                    try {
                        Path still = new Path(); still.moveTo(x1, y1);
                        GestureDescription.StrokeDescription rest = move.continueStroke(still, 0, Math.min(1000, hold), false);
                        sent = s.dispatchGesture(new GestureDescription.Builder().addStroke(rest).build(), new GestureResultCallback() {
                            @Override public void onCompleted(GestureDescription x) { s.main.post(() -> done.done(true)); }
                            @Override public void onCancelled(GestureDescription x) { s.main.post(() -> done.done(false)); }
                        }, null);
                    } catch (Exception ignored) {}
                    if (!sent) s.main.post(() -> done.done(false));
                }
                @Override public void onCancelled(GestureDescription d) { s.main.post(() -> done.done(false)); }
            }, null);
        } catch (Exception e) { return false; }
    }
    static boolean validCoordinate(float v) { return !Float.isNaN(v) && !Float.isInfinite(v) && v >= 0f; }
    public static boolean back() {
        AutoTapService s = instance;
        return s != null && s.performGlobalAction(GLOBAL_ACTION_BACK);
    }
}
