package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Автопроход (03.12.2026, по просьбе игрока). Игрок один раз проходит путь сам в режиме «Научить»:
 * каждое его касание запоминается вместе с эскизом экрана ДО касания и передаётся в игру, кнопка «Снимок»
 * отмечает, где снимать. «▶» повторяет ровно эти касания (других нет) и делает снимки, потом сам отправляет их.
 * Защита: перед каждым шагом экран сверяется с эскизом; не совпал за VERIFY_TRIES попыток, игра ушла с переднего
 * плана (например, окно оплаты Google Play), служба выключена — проход останавливается, ничего не нажав.
 * Риск правил игры (автоматизация действий) игрок принял сам, выбрав этот режим.
 */
final class AutoRoute {
    static final String GAME = "com.phs.global";
    private static final String PREFS = "helper_routes";
    static final int MAX_ROUTES = 12, MAX_STEPS = 300;
    /** Клетка эскиза «другая», если яркость отличается больше CELL_DIFF; экран «другой», если таких клеток больше SCREEN_DIFF. */
    private static final int CELL_DIFF = 40;
    private static final double SCREEN_DIFF = 0.30;
    private static final int VERIFY_TRIES = 6, VERIFY_RETRY_MS = 700, SHOT_TIMEOUT_MS = 8000;
    private static final long MIN_WAIT = 800, MAX_WAIT = 6000;
    private static final Handler main = new Handler(Looper.getMainLooper());

    private AutoRoute() {}

    // ---------- хранение маршрутов ----------
    static JSONArray load(Context c) {
        try { return new JSONArray(c.getSharedPreferences(PREFS, 0).getString("routes", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }
    private static void save(Context c, JSONArray a) { c.getSharedPreferences(PREFS, 0).edit().putString("routes", a.toString()).apply(); }
    static void delete(Context c, int index) {
        JSONArray a = load(c), b = new JSONArray();
        for (int i = 0; i < a.length(); i++) if (i != index) b.put(a.opt(i));
        save(c, b);
    }
    static boolean autoSend(Context c) { return c.getSharedPreferences(PREFS, 0).getBoolean("send", true); }
    static void setAutoSend(Context c, boolean v) { c.getSharedPreferences(PREFS, 0).edit().putBoolean("send", v).apply(); }
    static int count(JSONObject route, String type) {
        JSONArray s = route.optJSONArray("steps");
        int n = 0;
        if (s != null) for (int i = 0; i < s.length(); i++) { JSONObject st = s.optJSONObject(i); if (st != null && (type == null || type.equals(st.optString("type")))) n++; }
        return n;
    }

    // ---------- общие мелочи ----------
    private static DisplayMetrics real(WindowManager wm) { DisplayMetrics dm = new DisplayMetrics(); wm.getDefaultDisplay().getRealMetrics(dm); return dm; }
    private static String enc(byte[] t) { return t == null ? "" : Base64.encodeToString(t, Base64.NO_WRAP); }
    private static byte[] dec(String s) { try { return s == null || s.isEmpty() ? null : Base64.decode(s, Base64.NO_WRAP); } catch (Exception e) { return null; } }
    /** true — это тот же экран (с поправкой на анимации и плавающее окно Помощника). */
    static boolean same(byte[] want, byte[] got) {
        if (want == null || got == null || want.length != got.length) return false;
        int bad = 0;
        for (int i = 0; i < want.length; i++) if (Math.abs((want[i] & 255) - (got[i] & 255)) > CELL_DIFF) bad++;
        return bad <= want.length * SCREEN_DIFF;
    }
    private static int overlayType() { return Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE; }
    private static void toast(Context c, String m) { main.post(() -> Toast.makeText(c, m, Toast.LENGTH_LONG).show()); }

    // ---------- обучение ----------
    /** Прозрачный слой во весь экран с оранжевой рамкой: ловит касание игрока, запоминает и тут же передаёт его игре. */
    static final class Teacher {
        private final Context c;
        private final WindowManager wm;
        private final Runnable onEnd;
        private final String name, category;
        private final JSONArray steps = new JSONArray();
        private FrameLayout layer;
        private LinearLayout panel;
        private TextView info;
        private WindowManager.LayoutParams lp;
        private DisplayMetrics dm;
        private GradientDrawable frame;
        private boolean busy, panelTop = true, finished;
        private long lastEnd, downAt;
        private float downX, downY;
        private byte[] downThumb;
        private int downToken, shots;

        Teacher(Context c, String name, String category, Runnable onEnd) {
            this.c = c;
            this.wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            this.name = name;
            this.category = category.length() > 52 ? category.substring(0, 52) : category;
            this.onEnd = onEnd;
        }
        private int dp(float x) { return (int) (x * c.getResources().getDisplayMetrics().density + .5f); }
        private Button button(String t, int fill, int border) {
            Button b = new Button(c);
            b.setText(t); b.setTextSize(11); b.setAllCaps(false); b.setTextColor(0xfff8fafc); b.setTypeface(Typeface.DEFAULT_BOLD);
            b.setMinWidth(0); b.setMinimumWidth(0); b.setMinHeight(0); b.setMinimumHeight(0); b.setPadding(dp(3), 0, dp(3), 0);
            GradientDrawable g = new GradientDrawable(); g.setColor(fill); g.setCornerRadius(dp(7)); g.setStroke(dp(1), border); b.setBackground(g);
            return b;
        }
        boolean start() {
            dm = real(wm);
            layer = new FrameLayout(c);
            frame = new GradientDrawable(); frame.setColor(0x00000000); frame.setStroke(dp(3), 0xfff59e0b);
            layer.setBackground(frame);
            panel = new LinearLayout(c); panel.setOrientation(LinearLayout.VERTICAL); panel.setClickable(true);
            GradientDrawable pb = new GradientDrawable(); pb.setColor(0xee0b1324); pb.setCornerRadius(dp(10)); pb.setStroke(dp(1), 0xfff59e0b);
            panel.setBackground(pb); panel.setPadding(dp(5), dp(4), dp(5), dp(5));
            info = new TextView(c); info.setTextSize(10); info.setTextColor(0xfffde68a); panel.addView(info);
            LinearLayout row = new LinearLayout(c);
            Button shot = button("📷 Снимок", 0xff0284c7, 0xff7dd3fc), back = button("◀ Назад", 0xff334155, 0xff94a3b8),
                    move = button("⇅", 0xff334155, 0xff94a3b8), ok = button("✔ Сохранить", 0xff059669, 0xff6ee7b7), cancel = button("✖", 0xff7f1d1d, 0xfff87171);
            add(row, shot, 1.2f); add(row, back, 1f); add(row, move, .45f); add(row, ok, 1.3f); add(row, cancel, .45f);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, dp(34)); rp.topMargin = dp(3); panel.addView(row, rp);
            shot.setOnClickListener(v -> shot());
            back.setOnClickListener(v -> back());
            move.setOnClickListener(v -> { panelTop = !panelTop; placePanel(); });
            ok.setOnClickListener(v -> finish(true));
            cancel.setOnClickListener(v -> finish(false));
            int pw = Math.min(dp(390), c.getResources().getDisplayMetrics().widthPixels - dp(16));
            layer.addView(panel, new FrameLayout.LayoutParams(pw, -2));
            placePanel();
            layer.setOnTouchListener((v, e) -> onTouch(e));
            lp = new WindowManager.LayoutParams(-1, -1, overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            if (Build.VERSION.SDK_INT >= 28) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            try { wm.addView(layer, lp); } catch (Exception e) { toast(c, "Не удалось открыть режим обучения: " + e.getMessage()); return false; }
            lastEnd = System.currentTimeMillis();
            update();
            toast(c, "Обучение: проходи путь в игре как обычно. В нужных местах жми «📷 Снимок», в конце — «✔ Сохранить».");
            return true;
        }
        private void add(LinearLayout row, View v, float w) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, w); p.leftMargin = dp(2); row.addView(v, p); }
        private void placePanel() {
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) panel.getLayoutParams();
            p.gravity = (panelTop ? Gravity.TOP : Gravity.BOTTOM) | Gravity.CENTER_HORIZONTAL;
            p.topMargin = p.bottomMargin = dp(28);
            panel.setLayoutParams(p);
        }
        private void update() {
            info.setText("ОБУЧЕНИЕ · " + name + "\nшагов " + steps.length() + " · снимков " + shots + (busy ? " · жду игру…" : ""));
        }
        private boolean onTouch(MotionEvent e) {
            if (finished) return true;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (busy) return true;
                    downX = e.getRawX(); downY = e.getRawY(); downAt = System.currentTimeMillis(); downThumb = null;
                    final int token = ++downToken;
                    CaptureService.grabThumb(t -> { if (token == downToken) downThumb = t; });
                    return true;
                case MotionEvent.ACTION_UP:
                    if (busy || steps.length() >= MAX_STEPS) { if (steps.length() >= MAX_STEPS) toast(c, "Предел " + MAX_STEPS + " шагов — сохрани маршрут"); return true; }
                    float ux = e.getRawX(), uy = e.getRawY();
                    long held = System.currentTimeMillis() - downAt;
                    boolean swipe = Math.hypot(ux - downX, uy - downY) > dp(12);
                    try {
                        JSONObject st = new JSONObject();
                        st.put("type", swipe ? "swipe" : "tap");
                        st.put("x0", downX / dm.widthPixels); st.put("y0", downY / dm.heightPixels);
                        st.put("x1", (swipe ? ux : downX) / dm.widthPixels); st.put("y1", (swipe ? uy : downY) / dm.heightPixels);
                        st.put("ms", swipe ? Math.max(150, Math.min(2000, held)) : Math.max(50, Math.min(1500, held)));
                        st.put("wait", Math.max(MIN_WAIT, Math.min(MAX_WAIT, downAt - lastEnd)));
                        busy = true; update();
                        withThumb(st, 0, () -> forward(st));
                    } catch (Exception ex) { busy = false; update(); }
                    return true;
                default:
                    return true;
            }
        }
        /** Эскиз приходит из потока захвата через ~10–50 мс; ждём до 0,5 с, без эскиза шаг сохраняется непроверяемым. */
        private void withThumb(JSONObject st, int tries, Runnable then) {
            if (downThumb != null || tries >= 10) {
                try { if (downThumb != null) st.put("thumb", enc(downThumb)); } catch (Exception ignored) {}
                then.run();
                return;
            }
            main.postDelayed(() -> withThumb(st, tries + 1, then), 50);
        }
        private void touchable(boolean on) {
            if (on) lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE; else lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            try { wm.updateViewLayout(layer, lp); } catch (Exception ignored) {}
        }
        /** Слой на время касания становится «прозрачным для пальца», касание уходит в игру, потом слой снова ловит. */
        private void forward(JSONObject st) {
            if (finished) return;
            touchable(false);
            main.postDelayed(() -> {
                if (finished) return;
                float x0 = (float) st.optDouble("x0") * dm.widthPixels, y0 = (float) st.optDouble("y0") * dm.heightPixels;
                float x1 = (float) st.optDouble("x1") * dm.widthPixels, y1 = (float) st.optDouble("y1") * dm.heightPixels;
                boolean sent = AutoTapService.gesture(x0, y0, x1, y1, st.optLong("ms", 60), ok -> {
                    if (ok) steps.put(st); else toast(c, "Касание не дошло до игры — шаг не записан, повтори");
                    main.postDelayed(this::release, 250);
                });
                if (!sent) { toast(c, "Служба автопрохода выключена — включи её в Спецвозможностях"); release(); }
            }, 60);
        }
        private void release() { if (finished) return; touchable(true); lastEnd = System.currentTimeMillis(); busy = false; update(); }
        private void shot() {
            if (busy || finished) return;
            busy = true; update();
            downThumb = null;
            final int token = ++downToken;
            CaptureService.grabThumb(t -> { if (token == downToken) downThumb = t; });
            try {
                JSONObject st = new JSONObject();
                st.put("type", "shot");
                st.put("key", String.format(Locale.ROOT, "%s_s%02d", category, shots + 1));
                st.put("wait", Math.max(MIN_WAIT, Math.min(MAX_WAIT, System.currentTimeMillis() - lastEnd)));
                withThumb(st, 0, () -> {
                    panel.setVisibility(View.INVISIBLE); layer.setBackground(null);
                    main.postDelayed(() -> {
                        boolean started = CaptureService.takeScreenshot(st.optString("key"), saved -> {
                            panel.setVisibility(View.VISIBLE); layer.setBackground(frame);
                            if (saved) { steps.put(st); shots++; }
                            release();
                        });
                        if (!started) { panel.setVisibility(View.VISIBLE); layer.setBackground(frame); toast(c, "Захват экрана выключен: нажми «В игру» в Помощнике"); release(); }
                    }, 80);
                });
            } catch (Exception e) { release(); }
        }
        private void back() {
            if (busy || finished) return;
            busy = true; update();
            downThumb = null;
            final int token = ++downToken;
            CaptureService.grabThumb(t -> { if (token == downToken) downThumb = t; });
            try {
                JSONObject st = new JSONObject();
                st.put("type", "back");
                st.put("wait", Math.max(MIN_WAIT, Math.min(MAX_WAIT, System.currentTimeMillis() - lastEnd)));
                withThumb(st, 0, () -> {
                    if (AutoTapService.back()) steps.put(st); else toast(c, "Служба автопрохода выключена");
                    main.postDelayed(this::release, 300);
                });
            } catch (Exception e) { release(); }
        }
        void finish(boolean keep) {
            if (finished) return;
            if (keep && shots == 0) { toast(c, "Отметь хотя бы один «📷 Снимок» — иначе маршрут ничего не соберёт"); return; }
            finished = true;
            try { wm.removeView(layer); } catch (Exception ignored) {}
            if (keep) {
                try {
                    JSONObject r = new JSONObject();
                    r.put("name", name);
                    r.put("category", category);
                    r.put("created", new SimpleDateFormat("dd.MM HH:mm", Locale.ROOT).format(new Date()));
                    r.put("steps", steps);
                    JSONArray all = load(c);
                    while (all.length() >= MAX_ROUTES) { JSONArray b = new JSONArray(); for (int i = 1; i < all.length(); i++) b.put(all.opt(i)); all = b; }
                    all.put(r);
                    save(c, all);
                    toast(c, "Маршрут сохранён: " + steps.length() + " шагов, " + shots + " снимков. Повтор — кнопкой «▶» в меню «Авто».");
                } catch (Exception e) { toast(c, "Маршрут не сохранён: " + e.getMessage()); }
            } else toast(c, "Обучение отменено, маршрут не сохранён" + (shots > 0 ? " (сделанные снимки остались в очереди)" : ""));
            onEnd.run();
        }
    }

    // ---------- повтор ----------
    static final class Player {
        interface Listener { void changed(); void ended(String message, int shots); }
        private final Context c;
        private final WindowManager wm;
        private final JSONArray queue;
        private final Listener listener;
        private int route, step, tries, shots, token, total, doneSteps;
        private boolean stopped;

        Player(Context c, JSONArray routes, Listener l) {
            this.c = c; this.wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE); this.queue = routes; this.listener = l;
            for (int i = 0; i < routes.length(); i++) { JSONObject r = routes.optJSONObject(i); if (r != null) total += count(r, null); }
        }
        String status() { return "шаг " + Math.min(total, doneSteps + 1) + "/" + total + " · снимков " + shots; }
        boolean running() { return !stopped; }
        void start() { main.postDelayed(this::next, 1200); }
        void stop(String why) {
            if (stopped) return;
            stopped = true; token++;
            listener.ended(why, shots);
        }
        private void next() {
            if (stopped) return;
            JSONObject r = queue.optJSONObject(route);
            if (r == null) { stop("Автопроход завершён"); return; }
            JSONArray s = r.optJSONArray("steps");
            if (s == null || step >= s.length()) { route++; step = 0; main.postDelayed(this::next, 1000); return; }
            JSONObject st = s.optJSONObject(step);
            tries = 0;
            listener.changed();
            main.postDelayed(() -> verify(st), step == 0 ? 300 : st.optLong("wait", 1000));
        }
        private void verify(JSONObject st) {
            if (stopped) return;
            if (!AutoTapService.enabled()) { stop("Служба автопрохода выключена — остановлено"); return; }
            String fg = AutoTapService.foreground();
            if (!GAME.equals(fg)) { stop("Игра не на экране" + (fg.isEmpty() ? "" : " (" + fg + ")") + " — остановлено, ничего не нажато"); return; }
            final byte[] want = dec(st.optString("thumb", ""));
            if (want == null) { act(st); return; }
            final int t = token;
            boolean asked = CaptureService.grabThumb(got -> {
                if (stopped || t != token) return;
                if (same(want, got)) { act(st); return; }
                if (++tries < VERIFY_TRIES) { main.postDelayed(() -> verify(st), VERIFY_RETRY_MS); return; }
                stop("Экран не совпал с маршрутом (маршрут «" + queue.optJSONObject(route).optString("name") + "», шаг " + (step + 1) + ") — остановлено, ничего не нажато");
            });
            if (!asked) stop("Захват экрана выключен — остановлено");
        }
        private void advance() { step++; doneSteps++; next(); }
        private void act(JSONObject st) {
            if (stopped) return;
            String type = st.optString("type");
            final int t = token;
            if ("shot".equals(type)) {
                final int my = ++token;
                boolean started = CaptureService.takeScreenshot(st.optString("key", "auto"), saved -> {
                    if (stopped || my != token) return;
                    token++;
                    if (saved) shots++;
                    advance();
                });
                if (!started) { stop("Захват экрана выключен — остановлено"); return; }
                main.postDelayed(() -> { if (!stopped && my == token) stop("Снимок не получен — остановлено"); }, SHOT_TIMEOUT_MS);
            } else if ("back".equals(type)) {
                if (!AutoTapService.back()) { stop("Служба автопрохода выключена — остановлено"); return; }
                advance();
            } else if ("tap".equals(type) || "swipe".equals(type)) {
                DisplayMetrics dm = real(wm);
                float x0 = (float) st.optDouble("x0") * dm.widthPixels, y0 = (float) st.optDouble("y0") * dm.heightPixels;
                float x1 = (float) st.optDouble("x1") * dm.widthPixels, y1 = (float) st.optDouble("y1") * dm.heightPixels;
                OverlayService.passTouches(true);
                main.postDelayed(() -> {
                    if (stopped || t != token) { OverlayService.passTouches(false); return; }
                    boolean sent = AutoTapService.gesture(x0, y0, x1, y1, st.optLong("ms", 60), ok -> {
                        OverlayService.passTouches(false);
                        if (stopped || t != token) return;
                        if (ok) advance(); else stop("Касание отклонено системой — остановлено");
                    });
                    if (!sent) { OverlayService.passTouches(false); stop("Служба автопрохода выключена — остановлено"); }
                }, 60);
            } else stop("Неизвестный шаг маршрута — остановлено");
        }
    }
}
