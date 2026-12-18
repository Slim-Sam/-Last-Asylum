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
    /** Saved route coordinates are screen fractions; missing/NaN/outside [0,1] is corruption. */
    static boolean normalizedPoint(JSONObject st) {
        for (String k : new String[]{"x0", "y0", "x1", "y1"}) {
            double v = st.optDouble(k, Double.NaN);
            if (Double.isNaN(v) || Double.isInfinite(v) || v < 0 || v > 1) return false;
        }
        return true;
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
        private boolean busy, panelTop = true, finished, touchDown;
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
                    touchDown = false;
                    if (busy) return true;
                    if (!gameForeground()) { gameUnavailable(); return true; }
                    touchDown = true;
                    downX = e.getRawX(); downY = e.getRawY(); downAt = System.currentTimeMillis(); downThumb = null;
                    final int token = ++downToken;
                    CaptureService.grabThumb(t -> { if (token == downToken) downThumb = t; });
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!touchDown) return true;
                    touchDown = false;
                    if (busy || steps.length() >= MAX_STEPS) { if (steps.length() >= MAX_STEPS) toast(c, "Предел " + MAX_STEPS + " шагов — сохрани маршрут"); return true; }
                    if (!gameForeground()) { ++downToken; downThumb = null; gameUnavailable(); return true; }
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
                        withThumb(st, downToken, 0, () -> forward(st));
                    } catch (Exception ex) { busy = false; update(); }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (touchDown) { touchDown = false; ++downToken; downThumb = null; }
                    return true;
                default:
                    return true;
            }
        }
        private boolean gameForeground() { return GAME.equals(AutoTapService.foreground()); }
        private void gameUnavailable() { toast(c, "Игра не на экране — действие обучения отменено"); }
        /** Эскиз приходит из потока захвата через ~10–50 мс; ждём до 0,5 с. */
        private boolean active(int token) { return !finished && busy && token == downToken; }
        private void withThumb(JSONObject st, int token, int tries, Runnable then) {
            if (!active(token)) return;
            if (downThumb != null) {
                try { st.put("thumb", enc(downThumb)); }
                catch (Exception e) { toast(c, "Эскиз экрана не записан — действие отменено, повтори"); release(); return; }
                then.run();
                return;
            }
            if (tries >= 10) {
                // A step without a thumbnail can never be replayed (Player stops on it),
                // so do not forward the action or record a route that fails later.
                toast(c, "Эскиз экрана не получен — действие не записано и не передано в игру, повтори");
                release();
                return;
            }
            if (!main.postDelayed(() -> withThumb(st, token, tries + 1, then), 50)) {
                toast(c, "Не удалось дождаться эскиза — действие отменено");
                release();
            }
        }
        private boolean touchable(boolean on) {
            int previous = lp.flags;
            if (on) lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE; else lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            try { wm.updateViewLayout(layer, lp); return true; }
            catch (Exception e) { lp.flags = previous; return false; }
        }
        private void abortTouchLayer() {
            toast(c, "Не удалось изменить слой касаний — обучение отменено");
            finish(false);
        }
        /** Слой на время касания становится «прозрачным для пальца», касание уходит в игру, потом слой снова ловит. */
        private void forward(JSONObject st) {
            final int token = downToken;
            if (!active(token)) return;
            if (!gameForeground()) { gameUnavailable(); release(); return; }
            if (!touchable(false)) { abortTouchLayer(); return; }
            if (!main.postDelayed(() -> {
                if (!active(token)) return;
                if (!gameForeground()) { gameUnavailable(); release(); return; }
                float x0 = (float) st.optDouble("x0") * dm.widthPixels, y0 = (float) st.optDouble("y0") * dm.heightPixels;
                float x1 = (float) st.optDouble("x1") * dm.widthPixels, y1 = (float) st.optDouble("y1") * dm.heightPixels;
                final boolean[] completed = {false}; // callbacks are delivered on the UI thread
                boolean sent = AutoTapService.gesture(x0, y0, x1, y1, st.optLong("ms", 60), ok -> {
                    if (!active(token) || completed[0]) return;
                    completed[0] = true;
                    if (ok) steps.put(st); else toast(c, "Касание не дошло до игры — шаг не записан, повтори");
                    if (!main.postDelayed(() -> { if (active(token)) release(); }, 250)) release();
                });
                if (!sent && active(token)) { toast(c, "Служба автопрохода выключена — включи её в Спецвозможностях"); release(); }
            }, 60)) { toast(c, "Не удалось запланировать касание — действие отменено"); release(); }
        }
        private void release() {
            if (finished) return;
            ++downToken;
            if (!touchable(true)) { abortTouchLayer(); return; }
            lastEnd = System.currentTimeMillis(); busy = false; update();
        }
        private void shot() {
            if (busy || finished) return;
            if (!gameForeground()) { gameUnavailable(); return; }
            touchDown = false;
            busy = true; update();
            downThumb = null;
            final int token = ++downToken;
            CaptureService.grabThumb(t -> { if (active(token)) downThumb = t; });
            try {
                JSONObject st = new JSONObject();
                st.put("type", "shot");
                st.put("key", String.format(Locale.ROOT, "%s_s%02d", category, shots + 1));
                st.put("wait", Math.max(MIN_WAIT, Math.min(MAX_WAIT, System.currentTimeMillis() - lastEnd)));
                withThumb(st, token, 0, () -> {
                    panel.setVisibility(View.INVISIBLE); layer.setBackground(null);
                    if (!main.postDelayed(() -> {
                        if (!active(token)) return;
                        if (!gameForeground()) { panel.setVisibility(View.VISIBLE); layer.setBackground(frame); gameUnavailable(); release(); return; }
                        boolean started = CaptureService.takeScreenshot(st.optString("key"), saved -> {
                            if (!active(token)) return;
                            panel.setVisibility(View.VISIBLE); layer.setBackground(frame);
                            if (saved) { steps.put(st); shots++; }
                            release();
                        });
                        if (!started && active(token)) { panel.setVisibility(View.VISIBLE); layer.setBackground(frame); toast(c, "Захват экрана выключен: нажми «В игру» в Помощнике"); release(); }
                    }, 80)) { panel.setVisibility(View.VISIBLE); layer.setBackground(frame); toast(c, "Не удалось запланировать снимок — действие отменено"); release(); }
                });
            } catch (Exception e) { release(); }
        }
        private void back() {
            if (busy || finished) return;
            if (!gameForeground()) { gameUnavailable(); return; }
            touchDown = false;
            busy = true; update();
            downThumb = null;
            final int token = ++downToken;
            CaptureService.grabThumb(t -> { if (active(token)) downThumb = t; });
            try {
                JSONObject st = new JSONObject();
                st.put("type", "back");
                st.put("wait", Math.max(MIN_WAIT, Math.min(MAX_WAIT, System.currentTimeMillis() - lastEnd)));
                withThumb(st, token, 0, () -> {
                    if (!gameForeground()) { gameUnavailable(); release(); return; }
                    if (AutoTapService.back()) steps.put(st); else toast(c, "Служба автопрохода выключена");
                    if (!main.postDelayed(() -> { if (active(token)) release(); }, 300)) release();
                });
            } catch (Exception e) { release(); }
        }
        void finish(boolean keep) {
            if (finished) return;
            if (keep && busy) { toast(c, "Дождись завершения действия перед сохранением маршрута"); return; }
            if (keep && shots == 0) { toast(c, "Отметь хотя бы один «📷 Снимок» — иначе маршрут ничего не соберёт"); return; }
            finished = true;
            ++downToken; // invalidate queued work and late callbacks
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
        private Object activeTouchOwner;
        private void releaseTouch(Object owner) {
            if (owner == null) return;
            if (activeTouchOwner == owner) activeTouchOwner = null;
            OverlayService.passTouches(false, owner);
        }

        Player(Context c, JSONArray routes, Listener l) {
            this.c = c; this.wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE); this.queue = routes; this.listener = l;
            for (int i = 0; i < routes.length(); i++) { JSONObject r = routes.optJSONObject(i); if (r != null) total += count(r, null); }
        }
        String status() { return "шаг " + Math.min(total, doneSteps + 1) + "/" + total + " · снимков " + shots; }
        boolean running() { return !stopped; }
        boolean start() {
            if (main.postDelayed(this::next, 1200)) return true;
            // The host reports startup failure itself; do not invoke its callback
            // synchronously before Duty has recorded whether the run started.
            stopped = true;
            return false;
        }
        private void schedule(Runnable task, long delay) {
            if (!main.postDelayed(task, delay)) stop("Не удалось запланировать шаг маршрута — остановлено");
        }
        void stop(String why) {
            if (stopped) return;
            stopped = true; token++;
            releaseTouch(activeTouchOwner);
            listener.ended(why, shots);
        }
        private void next() {
            if (stopped) return;
            JSONObject r = queue.optJSONObject(route);
            if (r == null) { stop("Автопроход завершён"); return; }
            JSONArray s = r.optJSONArray("steps");
            if (s == null || step >= s.length()) { route++; step = 0; schedule(this::next, 1000); return; }
            JSONObject st = s.optJSONObject(step);
            tries = 0;
            listener.changed();
            schedule(() -> verify(st), step == 0 ? 300 : st.optLong("wait", 1000));
        }
        private void verify(JSONObject st) {
            if (stopped) return;
            if (!AutoTapService.enabled()) { stop("Служба автопрохода выключена — остановлено"); return; }
            String fg = AutoTapService.foreground();
            if (!GAME.equals(fg)) { stop("Игра не на экране" + (fg.isEmpty() ? "" : " (" + fg + ")") + " — остановлено, ничего не нажато"); return; }
            final byte[] want = dec(st.optString("thumb", ""));
            if (want == null || want.length != CaptureService.THUMB_W * CaptureService.THUMB_H) {
                stop("У шага нет корректного эскиза экрана — переобучи маршрут; ничего не нажато");
                return;
            }
            final int t = token;
            boolean asked = CaptureService.grabThumb(got -> {
                if (stopped || t != token) return;
                if (same(want, got)) { act(st); return; }
                if (++tries < VERIFY_TRIES) { schedule(() -> verify(st), VERIFY_RETRY_MS); return; }
                stop("Экран не совпал с маршрутом (маршрут «" + queue.optJSONObject(route).optString("name") + "», шаг " + (step + 1) + ") — остановлено, ничего не нажато");
            });
            if (!asked) stop("Захват экрана выключен — остановлено");
        }
        private void advance() { step++; doneSteps++; next(); }
        private void act(JSONObject st) {
            if (stopped) return;
            // The asynchronous thumbnail may have arrived after the player left
            // the game. Do not use its earlier foreground check for this action.
            if (!AutoTapService.enabled() || !GAME.equals(AutoTapService.foreground())) {
                stop("Игра или служба автопрохода недоступна — остановлено без действий"); return;
            }
            String type = st.optString("type");
            final int t = token;
            if ("shot".equals(type)) {
                final int my = ++token;
                boolean started = CaptureService.takeScreenshot(st.optString("key", "auto"), saved -> {
                    if (stopped || my != token) return;
                    token++;
                    if (!saved) { stop("Снимок не сохранён — остановлено"); return; }
                    shots++;
                    advance();
                });
                if (!started) { stop("Захват экрана выключен — остановлено"); return; }
                if (!main.postDelayed(() -> { if (!stopped && my == token) stop("Снимок не получен — остановлено"); }, SHOT_TIMEOUT_MS)
                        && !stopped && my == token) stop("Не удалось запланировать контроль снимка — остановлено");
            } else if ("back".equals(type)) {
                if (!AutoTapService.back()) { stop("Служба автопрохода выключена — остановлено"); return; }
                advance();
            } else if ("tap".equals(type) || "swipe".equals(type)) {
                if (!normalizedPoint(st)) { stop("Повреждённые координаты шага маршрута — переобучи маршрут; ничего не нажато"); return; }
                DisplayMetrics dm = real(wm);
                float x0 = (float) st.optDouble("x0") * dm.widthPixels, y0 = (float) st.optDouble("y0") * dm.heightPixels;
                float x1 = (float) st.optDouble("x1") * dm.widthPixels, y1 = (float) st.optDouble("y1") * dm.heightPixels;
                final Object touchOwner = new Object();
                activeTouchOwner = touchOwner;
                OverlayService.passTouches(true, touchOwner);
                boolean scheduled = main.postDelayed(() -> {
                    if (stopped || t != token) { releaseTouch(touchOwner); return; }
                    if (!AutoTapService.enabled() || !GAME.equals(AutoTapService.foreground())) {
                        releaseTouch(touchOwner);
                        stop("Игра или служба автопрохода недоступна — остановлено без касания"); return;
                    }
                    boolean sent = AutoTapService.gesture(x0, y0, x1, y1, st.optLong("ms", 60), ok -> {
                        releaseTouch(touchOwner);
                        if (stopped || t != token) return;
                        if (ok) advance(); else stop("Касание отклонено системой — остановлено");
                    });
                    if (!sent) { releaseTouch(touchOwner); stop("Служба автопрохода выключена — остановлено"); }
                }, 60);
                if (!scheduled) { releaseTouch(touchOwner); stop("Не удалось запланировать касание — остановлено"); }
            } else stop("Неизвестный шаг маршрута — остановлено");
        }
    }

    // ---------- обход героев со сверкой по базе ----------
    /**
     * Устаревший обход: навигация и распознавание на эвристиках не являются
     * новой моделью. До проверки личности по OCR/изображению и безопасного
     * осмотра он останавливается до изменения данных героя или нажатия слотов.
     * Ранние переходы старого обхода также ещё не проверены на устройстве.
     */
    static final class HeroSweep {
        interface Listener { void changed(); void ended(String message); }
        /** Слоты карточки: доли экрана (720×1280), снято с записей 03.12. */
        private static final float[][] SLOTS = { // {x0,y0,size, tapX, tapY, fpStep}
            {0.050f, 0.2047f, 0.1500f, 0.1250f, 0.2470f, 4f},   // TL оружие
            {0.050f, 0.3680f, 0.1500f, 0.1250f, 0.4100f, 4f},   // BL перчатки
            {0.8083f, 0.2047f, 0.1500f, 0.8830f, 0.2470f, 4f},  // TR броня
            {0.8083f, 0.3680f, 0.1500f, 0.8830f, 0.4100f, 4f},  // BR сапоги
            {0.4125f, 0.3406f, 0.1833f, 0.5040f, 0.3920f, 5f},  // C эксклюзив
        };
        private static final String[] SLOT_NAMES = {"tl", "bl", "tr", "br", "ex"};
        private static final int MAX_HEROES = 40;
        private static final long TIMEOUT_MS = 25 * 60 * 1000, SETTLE_MS = 400, TAP_WAIT = 1600;
        /** Посадка (05.12, по правке игрока): обход сам заходит в героев с главного экрана.
         *  Оба города (Святилище и Мастерские) — одинаковая нижняя панель, кнопка «Герои» с золотой иконкой карточек
         *  слева (центр иконки 0,083; 0,915 от экрана). Маркер города — золотые пиксели этой иконки в нижнем левом углу
         *  (≥800; на остальных экранах ≤496). Дальше — список героев, первая карточка — тап (0,174; 0,26). */
        private static final float HEROES_BTN_X = 0.083f, HEROES_BTN_Y = 0.915f;
        private static final float FIRST_CARD_X = 0.174f, FIRST_CARD_Y = 0.26f;

        private final Context c;
        private final Listener listener;
        private final ProfileDb db;
        private int token;
        private boolean stopped;
        private final Object hideLock = new Object();
        private Object activeHide;
        private Object beginFrameHide() {
            synchronized (hideLock) {
                if (stopped || activeHide != null) return null;
                Object owner = new Object();
                if (!OverlayService.hideForCapture(owner)) return null;
                activeHide = owner;
                return owner;
            }
        }
        private void endFrameHide(Object owner) {
            if (owner == null) return;
            synchronized (hideLock) {
                if (activeHide == owner) activeHide = null;
                OverlayService.restore(owner);
            }
        }
        private int scanned, updated, gearAdded;
        private long startedAt;
        private android.graphics.Bitmap frame;
        private float[] rejectBuf = new float[1];
        private String power, atk, hp, def, lead;
        private int[] avFp;
        private int nameCols;
        private JSONObject hero;
        private boolean heroDirty;           // герой новый или БМ изменился — нужен полный проход
        private int slotIndex = -1;          // состояние вкладок: SLOTS.length — «Звезды», +1 — «Навык»
        private int tries, settleTries;
        private String settleKey;
        /** Посадка: 0 — ищем золотую кнопку «Герои» (город), 1 — ждём список героев, 2 — ждём первую карточку. */
        private int landingState;
        private int navTries;
        /** 07.12: панель «Характеристики героя» ПОМНИТ прокрутку между героями — при входе в карточку
         *  делаем один свайп вниз (показать верх панели), иначе статы частично скрыты и чтение мусорит. */
        private boolean needPanelTop;
        /** 07.12 (запрос 55): если статы не нашлись — ОБЯЗАТЕЛЬНАЯ попытка: свайп панели и повторное
         *  чтение (один раз на героя). Молчаливый провал чтения панели породил «?» вместо героя. */
        private boolean statsTried;
        private String previousPower;
        private int[] previousNameFp;
        private boolean waitingForNext;

        HeroSweep(Context c, Listener l) {
            this.c = c;
            this.listener = l;
            db = ProfileDb.get(c);
        }

        String status() { return "обойдено " + scanned + " · правок " + updated + " · вещей +" + gearAdded; }
        boolean running() { return !stopped; }

        boolean start() {
            if (CaptureService.isRecording()) return false;
            startedAt = System.currentTimeMillis();
            landingState = 0;
            if (!main.postDelayed(this::grab, 1000)) { stopped = true; return false; }
            return true;
        }

        void stop(String why) {
            synchronized (hideLock) {
                if (stopped) return;
                stopped = true;
                Object owner = activeHide;
                activeHide = null;
                if (owner != null) OverlayService.restore(owner);
            }
            token++;
            recycleFrame();
            db.addChange("Обход героев остановлен: " + why + " (" + status() + ")");
            listener.ended(why);
        }

        private boolean exiting;
        /** Завершение обхода: выходим из списка героев системным «Назад» в город, затем сообщаем об окончании.
         *  04.12: после обхода список героев не уходил — останавливался, но оставался на экране.
         *  Первый «Назад»: с карточки → список, со списка → город. Потом проверяем кадр:
         *  если уже город — окончание; если всё ещё список — второй «Назад» в город. */
        private void finish(String why) {
            if (stopped) return;
            if (exiting) return;
            exiting = true;
            db.addChange("Обход героев завершён: " + why + " — выход из списка героев");
            if (!AutoTapService.enabled() || !GAME.equals(AutoTapService.foreground())) { exiting = false; stop(why); return; }
            if (!AutoTapService.back()) { exiting = false; stop(why); return; }
            if (!main.postDelayed(() -> {
                if (stopped) return;
                if (!GAME.equals(AutoTapService.foreground())) { exiting = false; stop(why); return; }
                final int t = token;
                final boolean[] answered = {false}; // frame callbacks are delivered on the UI thread
                boolean asked = CaptureService.grabFrame(bm -> {
                    if (stopped || t != token || !exiting || answered[0]) { if (bm != null) bm.recycle(); return; }
                    answered[0] = true;
                    boolean stillList = bm != null && listScreen(bm);
                    if (bm != null) bm.recycle();
                    if (stillList && GAME.equals(AutoTapService.foreground())) {
                        // Only an identified list, not an arbitrary non-city frame, justifies Back.
                        if (!AutoTapService.back()) { exiting = false; stop(why); return; }
                        if (!main.postDelayed(() -> { exiting = false; stop(why); }, TAP_WAIT)) { exiting = false; stop(why); }
                    } else { exiting = false; stop(why); }
                });
                if (!asked && !answered[0] && !stopped) { exiting = false; stop(why); }
            }, TAP_WAIT)) { exiting = false; stop(why); }
        }

        private boolean expired() { return System.currentTimeMillis() - startedAt > TIMEOUT_MS; }

        private void recycleFrame() { if (frame != null) { frame.recycle(); frame = null; } }

        private void grab() {
            if (stopped) return;
            if (!AutoTapService.enabled()) { stop("Служба автопрохода выключена — остановлено"); return; }
            if (!GAME.equals(AutoTapService.foreground())) { stop("Игра не на экране — остановлено, ничего не нажато"); return; }
            if (expired()) { finish("Предел времени — остановлено"); return; }
            recycleFrame();
            final int t = token;
            // Плашка закрывает имя. Прячем её на время кадра, затем возвращаем кнопку «Стоп».
            final Object hideOwner = beginFrameHide();
            if (hideOwner == null) { stop("Не удалось скрыть окно для захвата — остановлено"); return; }
            if (!main.postDelayed(() -> {
                if (stopped || t != token) { endFrameHide(hideOwner); return; }
                boolean asked = CaptureService.grabFrame(bm -> {
                    endFrameHide(hideOwner);
                    if (stopped || t != token) { if (bm != null) bm.recycle(); return; }
                    if (bm == null || HeroScreen.helperOverlay(bm)) {
                        if (bm != null) bm.recycle();
                        if (++tries > 4) stop("Не удалось получить кадр без плашки — остановлено");
                        else main.postDelayed(this::grab, 900);
                        return;
                    }
                    frame = bm;
                    if (ErrorPlate.detect(bm)) { stop("Плашка ошибки игры на экране — обход остановлен, ничего не нажато"); return; }
                    if (landingState < 2) { land(); return; }
                    int[][] tabs = HeroScreen.tabs(bm);
                    if (tabs != null && tabs.length == 2) {
                        stop("Обнаружена карточка с двумя вкладками (возможно, закрытый герой) — обход остановлен без касания");
                        return;
                    }
                    if (tabs == null || (tabs.length != 3 && tabs.length != 4) || HeroScreen.active(bm, tabs) != 0) {
                        if (++tries > 4) stop("Не подтверждена открытая карточка героя — остановлено без касания");
                        else main.postDelayed(this::grab, 900);
                        return;
                    }
                    if (needPanelTop) { needPanelTop = false; panelTop(); return; }
                    settle();
                });
                if (!asked) { endFrameHide(hideOwner); stop("Захват экрана выключен — остановлено"); }
            }, 300)) { endFrameHide(hideOwner); stop("Не удалось запланировать захват — остановлено"); }
        }

        // ---------- посадка: сам заходим в героев ----------
        /** Золотая иконка кнопки «Герои» в нижнем левом углу — маркер главного экрана (оба города одинаковы). */
        private static int goldBtn(android.graphics.Bitmap bm) {
            int X1 = Math.round(0.25f * bm.getWidth()), Y0 = Math.round(0.85f * bm.getHeight());
            int w = X1, h = bm.getHeight() - Y0;
            if (w <= 0 || h <= 0) return 0;
            int[] buf = new int[w * h];
            bm.getPixels(buf, 0, w, 0, Y0, w, h);
            int n = 0;
            for (int c : buf) {
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                if (r > 180 && g > 130 && b < 120 && r >= g) n++;
            }
            return n;
        }

        /** Опознание стартового экрана (замеры 05.12, 17 кадров): город — goldBtn ≥800 (на карточке
         *  ≤37, в списке 0); карточка — масса имени ≥40 И протяжённость ≤300px (город: масса ~85, но
         *  вся полоса насыщена, ext ~500; список: масса 0–25 или ext 336 у полуосевшего кадра);
         *  список — синяя кнопка «Получить героя» (listScreen). Порядок проверок важен: карточка
         *  ДО списка (у телефона в окне списка попадают синие вкладки карточки, 548 px на 720×1552). */
        private static final int START_MASS_MIN = 30, START_EXT_MAX = 300;
        /** Центр первой вкладки «Все» списка: x ≈ 0.138W на обоих форматах (замер 05.12). */
        private static final float ALL_TAB_X = 0.137f;

        private void land() {
            if (stopped) return;
            if (landingState == 0) { // где мы? город / список / карточка героя
                if (goldBtn(frame) >= 800) {
                    navTries = 0;
                    landingState = 1;
                    db.addChange("Обход: старт с главного экрана — захожу в героев");
                    logStep("золотая иконка «Герои»: " + goldBtn(frame) + " px", "это главный экран города", "тап «Герои» " + HEROES_BTN_X + "/" + HEROES_BTN_Y, true);
                    tap(HEROES_BTN_X, HEROES_BTN_Y, () -> main.postDelayed(this::grab, TAP_WAIT));
                    return;
                }
                int[] nf = nameFp(frame, extTmp);
                int mass = fpMass(nf), ext = extTmp[0] >= 0 ? extTmp[1] - extTmp[0] : -1;
                if (mass >= START_MASS_MIN && ext >= 0 && ext <= START_EXT_MAX) { // карточка героя → назад к списку (запрос 53)
                    navTries = 0;
                    landingState = 1;
                    db.addChange("Обход: старт с карточки героя — выхожу к списку системным «Назад»");
                    int[] nf0 = nameFp(frame, extTmp);
                    logStep("имя героя: масса " + fpMass(nf0) + ", протяжённость " + (extTmp[1] - extTmp[0]), "это карточка героя — со середины не сканирую", "системный «Назад»", true);
                    backToList();
                    return;
                }
                if (listScreen(frame) || selTab(frame) != null) {   // телефон: синей кнопки в списке может не быть
                    navTries = 0;
                    landingState = 1;
                    db.addChange("Обход: старт со списка героев — проверяю вкладку «Все»");
                    logStep(listScreen(frame) ? "синяя кнопка «Получить героя»" : "светлая плашка вкладки", "это список героев", "проверка вкладки «Все» (без тапа)", true);
                    main.postDelayed(this::grab, 400);
                    return;
                }
                if (++navTries == 3) { logStep("маркеров не нашёл: город=" + goldBtn(frame) + ", имя м=" + fpMass(nameFp(frame, extTmp)), "возможно карточка со всплывахой", "системный «Назад» (закрыть всплываху)", true); backToList(); return; }
                if (navTries > 5) { stop("Не опознал стартовый экран — запусти в городе, списке героев или на карточке героя"); return; }
                main.postDelayed(this::grab, 1200);   // возможно, анимация перехода — смотрим ещё раз
                return;
            }
            if (landingState == 1) { // список: подтверждение + вкладка «Все» + первая карточка
                if (goldBtn(frame) >= 800) {   // город ещё не сменился (анимация после «Герои»)
                    if (++navTries > 6) { stop("Список героев не открылся — остановлено"); return; }
                    main.postDelayed(this::grab, 1000);
                    return;
                }
                int[] nf = nameFp(frame, extTmp);
                int mass = fpMass(nf), ext = extTmp[0] >= 0 ? extTmp[1] - extTmp[0] : -1;
                if (mass >= START_MASS_MIN && ext >= 0 && ext <= START_EXT_MAX) { // всё ещё карточка — «Назад» ещё раз
                    if (++navTries <= 3) { backToList(); return; }
                    stop("Не вышел из карточки к списку — остановлено");
                    return;
                }
                float[] t = selTab(frame);   // светлая плашка выбранной вкладки
                boolean listOk = listScreen(frame) || t != null;
                if (!listOk) {
                    if (++navTries > 6) { stop("Список героев не открылся — остановлено"); return; }
                    main.postDelayed(this::grab, 1000);
                    return;
                }
                if (t == null) { if (++navTries > 6) { stop("Вкладки списка не нашёл — остановлено"); return; } main.postDelayed(this::grab, 800); return; }
                if (t[0] > 0.235f) {   // выбрана НЕ «Все» (войны/рейнджеры/колдуны) — жмём «Все»
                    if (++navTries > 4) { stop("Не удалось включить вкладку «Все» — остановлено"); return; }
                    tap(ALL_TAB_X, t[1], () -> main.postDelayed(this::grab, TAP_WAIT));
                    return;
                }
                navTries = 0;
                landingState = 2;
                needPanelTop = true;   // 07.12 (запрос 55): панель помнит прокрутку — свайп ПЕРЕД чтением каждого героя
                statsTried = false;
                settleKey = null; settleTries = 0; tries = 0;
                tap(FIRST_CARD_X, FIRST_CARD_Y, () -> main.postDelayed(this::grab, TAP_WAIT));
                return;
            }
            navTries = 0;
            needPanelTop = true;
            statsTried = false;
            settleKey = null; settleTries = 0; tries = 0;
            tap(FIRST_CARD_X, FIRST_CARD_Y, () -> main.postDelayed(this::grab, TAP_WAIT));
        }

        /** Светлая плашка ВЫБРАННОЙ вкладки списка: строка несёт 0.10–0.30W нейтрально-светлых
         *  пикселей (замеры 05.12: плашка ~0.19–0.28W; шапка «← Герой» выше 0.065H и её прогон
         *  ≤0.09W; сетка карточек даёт ≥0.9W). Плашка прерывается иконкой вкладки, поэтому считаем
         *  СУММУ светлых пикселей строки, а группу строк держим по x-центру первой (±0.07W).
         *  Возвращает центр плашки {x,y} (доли) или null. У «Все» центр x ≈ 0.138W на обоих
         *  форматах, у остальных вкладок ≥0.30W — по этому решаем, нажата ли уже «Все». */
        private float[] selTab(android.graphics.Bitmap bm) {
            int W = bm.getWidth(), H = bm.getHeight();
            int Y0 = Math.round(0.065f * H), Y1 = Math.round(0.18f * H);
            int need = Math.round(0.10f * W), maxW = Math.round(0.30f * W), minH = Math.round(0.02f * H);
            int[] line = new int[W];
            int gY0 = -1, gY1 = -1, gX0 = -1, gX1 = -1;
            float anchor = -1;
            for (int y = Y0; y < Y1; y++) {
                bm.getPixels(line, 0, W, 0, y, W, 1);
                int cnt = 0, x0 = -1, x1 = -1;
                for (int x = 2; x < W - 2; x += 2) {
                    int c = line[x];
                    int r = (c >> 16) & 255, g = (c >> 8) & 255, bl = c & 255;
                    int mn = Math.min(r, Math.min(g, bl)), mx = Math.max(r, Math.max(g, bl));
                    if (r >= 175 && g >= 175 && bl >= 175 && mx - mn <= 45) {
                        cnt += 2;
                        if (x0 < 0) x0 = x;
                        x1 = x;
                    }
                }
                boolean plate = cnt >= need && cnt <= maxW;
                if (!plate) continue;
                float cx = (x0 + x1) / (2f * W);
                if (gY0 < 0) { gY0 = y; anchor = cx; gX0 = x0; gX1 = x1; }
                else if (Math.abs(cx - anchor) <= 0.07f) { gY1 = y; if (x0 < gX0) gX0 = x0; if (x1 > gX1) gX1 = x1; }
                else if (gY1 - gY0 >= minH) break;   // группа достаточной высоты кончилась — дальше чужие светлые зоны
                else { gY0 = y; anchor = cx; gX0 = x0; gX1 = x1; }   // группа была мелкой (текст шапки) — начинаем заново
            }
            if (gY0 < 0 || gY1 - gY0 < minH) return null;
            return new float[]{(gX0 + gX1) / (2f * W), (gY0 + gY1) / (2f * H)};
        }

        /** 07.12 (запрос 53): выход из карточки системным «Назад» — надёжнее тапа по «←»:
         *  кнопка узкая (68px), арт героя может залезать в зону поиска, а открытая всплываха
         *  закрывает стрелку целиком; «Назад» и карточку закрывает, и всплываху, без координат. */
        private void backToList() {
            if (stopped) return;
            db.addTap("Назад (выход из карточки)" + phase());
            if (!AutoTapService.back()) { stop("Служба автопрохода выключена — остановлено"); return; }
            main.postDelayed(this::grab, TAP_WAIT);
        }

        /** Синяя кнопка «Получить героя» внизу по центру — маркер списка героев (на карточке и городе её нет). */
        private static boolean listScreen(android.graphics.Bitmap bm) {
            int W = bm.getWidth(), H = bm.getHeight();
            int X0 = Math.round(0.30f * W), X1 = Math.round(0.70f * W);
            int Y0 = Math.round(0.88f * H), Y1 = Math.round(0.97f * H);
            int w = X1 - X0, h = Y1 - Y0;
            if (w <= 0 || h <= 0) return false;
            int[] buf = new int[w * h];
            bm.getPixels(buf, 0, w, X0, Y0, w, h);
            int n = 0;
            for (int c : buf) {
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                if (b > 170 && b - r > 50 && g > 120 && g < 200) n++;
            }
            return n >= w * h / 20;
        }

        /** Ждём осадки карточки: БМ совпал в двух чтениях подряд, а имя героя — резкое (масса
         *  насыщенных пикселей ≥ NAME_MASS_MIN) и не двигается (протяжённость ±8px между чтениями).
         *  САМ ГЕРОЙ анимируется всегда (замер 05.12: 24% пикселей карточки меняются каждые ~4 с),
         *  поэтому кадр целиком никогда не «замрёт» — проверяем только статичные зоны (запрос 50). */
        private void settle() {
            if (stopped) return;
            String bm = findBm();
            boolean ok = !bm.isEmpty() && rejectBuf[0] <= DigitOcr.GOLD_REJECT && bm.equals(settleKey);
            int[] nf = nameFp(frame, extTmp);
            boolean nameOk = fpMass(nf) >= NAME_MASS_MIN && lastExt != null
                    && Math.abs(extTmp[0] - lastExt[0]) <= 8 && Math.abs(extTmp[1] - lastExt[1]) <= 8;
            if (ok && nameOk) { identify(); return; }
            settleKey = bm;
            lastExt = new int[]{extTmp[0], extTmp[1]};
            if (++settleTries > 6) { stop("Имя героя не читается (карточка не оседает?) — остановлено"); return; }
            main.postDelayed(this::grab, SETTLE_MS);
        }
        private final int[] extTmp = new int[2];
        private int[] lastExt;

        // ---------- адаптивная геометрия (06.12: телефон 720×1552 и эмулятор 720×1280) ----------
        /** Доли экрана не годятся: у телефона карточка ниже (БМ 0,63 против 0,55, статы 0,79 против 0,74).
         *  Поэтому БМ, строка статов и слоты ищутся по содержимому: цвета чернил, полосы и кластеры. */
        private interface Ink { boolean at(int c); }
        private static final Ink GOLD = c -> { int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; return r >= 200 && g >= 145 && b <= g - 55 && r >= g; };
        private static final Ink WHITE = c -> { int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; return r >= 185 && g >= 185 && b >= 185 && Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) <= 45; };
        private static final Ink XMARK = c -> { int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; return r >= 210 && g >= 220 && b >= 225; };

        /** Полосы строк: пары {y0,y1}, где в строке ≥ minInk чернильных пикселей (шаг x = 2). */
        private static java.util.ArrayList<int[]> rowBands(android.graphics.Bitmap bm, int y0, int y1, Ink ink, int minInk) {
            java.util.ArrayList<int[]> out = new java.util.ArrayList<>();
            int W = bm.getWidth();
            if (y1 <= y0 || W <= 0) return out;
            int[] row = new int[W];
            int s = -1;
            for (int y = Math.max(0, y0); y < Math.min(bm.getHeight(), y1); y++) {
                bm.getPixels(row, 0, W, 0, y, W, 1);
                int n = 0;
                for (int x = 0; x < W; x += 2) if (ink.at(row[x])) n++;
                boolean on = n >= minInk;
                if (on && s < 0) s = y;
                if (!on && s >= 0) { if (y - s >= 4) out.add(new int[]{s, y}); s = -1; }
            }
            if (s >= 0) out.add(new int[]{s, Math.min(bm.getHeight(), y1)});
            return out;
        }

        /** Кластеры-столбцы чернил в полосе [y0,y1): пары {x0,x1}, столбец жив, если в нём ≥ 2 чернил. */
        private static java.util.ArrayList<int[]> colClusters(android.graphics.Bitmap bm, int x0, int x1, int y0, int y1, Ink ink) {
            java.util.ArrayList<int[]> out = new java.util.ArrayList<>();
            int W = bm.getWidth(), H = bm.getHeight();
            int a = Math.max(0, x0), b = Math.min(W, x1), t = Math.max(0, y0), bt = Math.min(H, y1);
            if (b <= a || bt <= t) return out;
            int[] col = new int[bt - t];
            int s = -1;
            for (int x = a; x < b; x++) {
                bm.getPixels(col, 0, 1, x, t, 1, bt - t);
                int n = 0;
                for (int y = 0; y < col.length; y++) if (ink.at(col[y])) n++;
                boolean on = n >= 2;
                if (on && s < 0) s = x;
                if (!on && s >= 0) { if (x - s > 3) out.add(new int[]{s, x}); s = -1; }
            }
            if (s >= 0 && b - s > 3) out.add(new int[]{s, b});
            return out;
        }

        /** Окно числа БМ: первая широкая золотая полоса в 0,50–0,72 высоты; цифры = кластеры ≤ 2 медианы ширины
         *  (медаль перед числом шире — отбрасывается). {x0,y0,x1,y1} или null. */
        private int[] findBmBox() {
            int W = frame.getWidth(), H = frame.getHeight();
            for (int[] b : rowBands(frame, Math.round(0.50f * H), Math.round(0.72f * H), GOLD, 10)) {
                if (b[1] - b[0] < 8) continue;
                java.util.ArrayList<int[]> cs = colClusters(frame, 0, W, b[0] - 4, b[1] + 4, GOLD);
                if (cs.isEmpty()) continue;
                int[] ws = new int[cs.size()];
                for (int i = 0; i < ws.length; i++) ws[i] = cs.get(i)[1] - cs.get(i)[0];
                java.util.Arrays.sort(ws);
                int med = ws[ws.length / 2];
                int x0 = -1, x1 = -1;
                for (int[] c : cs) if (c[1] - c[0] <= med * 2) { if (x0 < 0) x0 = c[0]; x1 = c[1]; }
                if (x0 < 0) continue;
                // Эмблема слева от БМ не является цифрой; в изученных кадрах число начинается правее 0.40W.
                int left = Math.max(Math.round(.40f * W), x0 - 6);
                if (left >= x1 + 6) continue;
                return new int[]{left, Math.max(0, b[0] - 6), Math.min(W, x1 + 6), Math.min(H, b[1] + 6)};
            }
            return null;
        }

        /** Число БМ на текущем кадре (адаптивно; при неудаче — прежнее окно 1280). */
        private String findBm() {
            int[] b = findBmBox();
            if (b == null) return DigitOcr.read(frame, 0.40f, 0.544f, 0.75f, 0.578f, 0, rejectBuf);
            float W = frame.getWidth(), H = frame.getHeight();
            return DigitOcr.read(frame, b[0] / W, b[1] / H, b[2] / W, b[3] / H, 0, rejectBuf);
        }

        /** Строка статов: последняя белая полоса ≥1,5% высоты с 4 группами чисел после БМ (ниже 0,86 высоты —
         *  «Уровень максимален» и вкладки отсекаются). {y0,y1} + 4 пары {x0,x1} или null. */
        private int[][] findStats() {
            int W = frame.getWidth(), H = frame.getHeight();
            int[] bm = findBmBox();
            int from = (bm != null ? bm[3] : Math.round(0.63f * H)) + Math.round(0.01f * H);
            int to = Math.min(H, from + Math.round(0.42f * H));
            java.util.ArrayList<int[]> bands = rowBands(frame, from, to, WHITE, 8);
            for (int i = bands.size() - 1; i >= 0; i--) {
                int[] b = bands.get(i);
                // 07.12 (телефон 1560): стата-полоса 23–25px, порог 1.5%H=23 ловил на границе —
                // одна строка прокрутки отбрасывала полосу → мусорный фолбэк → «?» вместо героя
                if (b[1] - b[0] < Math.round(0.011f * H) || b[1] > Math.round(0.86f * H)) continue;
                java.util.ArrayList<int[]> cs = colClusters(frame, 0, W, b[0], b[1], WHITE);
                java.util.ArrayList<int[]> groups = new java.util.ArrayList<>();
                int gs = -1, ge = -1;
                for (int[] c : cs) {
                    if (gs < 0) { gs = c[0]; ge = c[1]; continue; }
                    if (c[0] - ge > Math.round(0.035f * W)) { groups.add(new int[]{gs, ge}); gs = c[0]; }
                    ge = c[1];
                }
                if (gs >= 0) groups.add(new int[]{gs, ge});
                if (groups.size() != 4) continue;
                int[][] out = new int[5][];
                out[0] = b;
                for (int k = 0; k < 4; k++) out[k + 1] = groups.get(k);
                return out;
            }
            return null;
        }

        /** Полосы рамок слотов в колонке: строки, где прогон цвета рамки ≥10% ширины. Список {y, x, run}. */
        private static java.util.ArrayList<int[]> slotRows(android.graphics.Bitmap bm, float cx0, float cx1) {
            int W = bm.getWidth(), H = bm.getHeight();
            int a = Math.round(cx0 * W), b = Math.round(cx1 * W);
            java.util.ArrayList<int[]> rows = new java.util.ArrayList<>();
            if (b <= a) return rows;
            int[] line = new int[b - a];
            for (int y = Math.round(0.15f * H); y < Math.round(0.80f * H); y++) {
                bm.getPixels(line, 0, b - a, a, y, b - a, 1);
                int run = 0, best = 0, bx = 0;
                for (int x = 0; x < b - a; x++) {
                    int c = line[x], r = (c >> 16) & 255, g = (c >> 8) & 255, bl = c & 255;
                    boolean fr = (r > 170 && g > 95 && g < 175 && bl < 110)          // UR
                            || (r > 110 && r < 205 && bl > 145 && g < 125)           // SSR
                            || (r > 195 && g > 135 && bl < 120);                     // EX
                    if (fr) { run++; if (run > best) { best = run; bx = x - run + 1; } } else run = 0;
                }
                if (best > Math.round(0.10f * W)) rows.add(new int[]{y, bx + a, best});
            }
            return rows;
        }

        /** Проверить «подпись бейджа» слота: под верхней рамкой тёмная плашка «Lv.N» с белыми цифрами
         *  (у ложной пары «низ верхнего + верх нижнего» там фон — белых цифр нет). */
        private static boolean hasBadge(android.graphics.Bitmap bm, int x, int top, int size) {
            int W = bm.getWidth(), H = bm.getHeight();
            int x0 = Math.max(0, x + Math.round(0.15f * size)), x1 = Math.min(W, x + Math.round(0.75f * size));
            int y0 = Math.max(0, top + Math.round(0.06f * size)), y1 = Math.min(H, top + Math.round(0.30f * size));
            if (x1 <= x0 || y1 <= y0) return false;
            int[] buf = new int[(x1 - x0) * (y1 - y0)];
            bm.getPixels(buf, 0, x1 - x0, x0, y0, x1 - x0, y1 - y0);
            int white = 0;
            for (int c : buf) {
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                if (r >= 210 && g >= 220 && b >= 225) white++;
            }
            return white * 33 >= buf.length;   // ≥3% белых цифр
        }

        /** Слоты колонки: пары рамок с шагом 11–15,5% ширины, выровненные по x, с бейджем; по одной на слот. */
        private static java.util.ArrayList<int[]> slotRects(android.graphics.Bitmap bm, float cx0, float cx1) {
            java.util.ArrayList<int[]> rows = slotRows(bm, cx0, cx1);
            java.util.ArrayList<int[]> out = new java.util.ArrayList<>();
            int W = bm.getWidth();
            int minD = Math.round(0.11f * W), maxD = Math.round(0.155f * W);
            for (int i = 0; i < rows.size(); i++) {
                int[] p = rows.get(i);
                for (int j = i + 1; j < rows.size(); j++) {
                    int[] q = rows.get(j);
                    int d = q[0] - p[0];
                    if (d > maxD) break;
                    if (d < minD || Math.abs(q[1] - p[1]) >= Math.round(0.06f * W)) continue;
                    if (hasBadge(bm, p[1], p[0], d)) { out.add(new int[]{p[1], p[0], d}); break; }
                }
            }
            return out;
        }

        /** Фактические слоты карточки (формат SLOTS: {x0,y0,size,tapX,tapY,fpStep}); пересчитываются на каждом герое. */
        private float[][] curSlots = SLOTS;

        private static void sortRects(java.util.ArrayList<int[]> v) {
            java.util.Collections.sort(v, (p, q) -> p[1] - q[1]);
        }

        private static float[][] slotToRect(int[] p, int W, int H, float fpStep) {
            float size = p[2] / (float) W;
            return new float[][]{{p[0] / (float) W, p[1] / (float) H, size,
                    (p[0] + p[2] / 2f) / W, (p[1] + p[2] / 2f) / H, fpStep}};
        }

        /** Верхний слот колонки: первая пара-рамка с бейджем. */
        private static int[] firstRect(java.util.ArrayList<int[]> pairs) {
            if (pairs.isEmpty()) return null;
            sortRects(pairs);
            return pairs.get(0);
        }

        /** Нижний слот колонки: первая пара ниже верхнего слота (дубли и «мост» между слотами отсечены
         *  на этапе slotRects — они без бейджа). */
        private static int[] secondRect(java.util.ArrayList<int[]> pairs, int[] first) {
            if (first == null) return null;
            sortRects(pairs);
            for (int[] p : pairs) if (p[1] >= first[1] + first[2]) return p;
            return null;
        }

        /** Пересчитать слоты по рамкам; если колонки не нашлись — прежние константы (геометрия 1280). */
        private void locateSlots() {
            int[] tl = firstRect(slotRects(frame, 0.02f, 0.26f));
            int[] tr = firstRect(slotRects(frame, 0.75f, 0.99f));
            int[] bl = secondRect(slotRects(frame, 0.02f, 0.26f), tl);
            int[] br = secondRect(slotRects(frame, 0.75f, 0.99f), tr);
            if (tl == null || tr == null || bl == null || br == null) return;
            int W = frame.getWidth(), H = frame.getHeight();
            java.util.ArrayList<float[]> all = new java.util.ArrayList<>();
            all.addAll(java.util.Arrays.asList(slotToRect(tl, W, H, 4f)));         // TL оружие
            all.addAll(java.util.Arrays.asList(slotToRect(bl, W, H, 4f)));         // BL перчатки
            all.addAll(java.util.Arrays.asList(slotToRect(tr, W, H, 4f)));         // TR броня
            all.addAll(java.util.Arrays.asList(slotToRect(br, W, H, 4f)));         // BR сапоги
            java.util.ArrayList<int[]> C = slotRects(frame, 0.36f, 0.66f);         // эксклюзив, если есть
            if (!C.isEmpty()) all.add(slotToRect(firstRect(C), W, H, 5f)[0]);
            curSlots = all.toArray(new float[0][]);
        }

        /** Уровень вещи с бейджа «Lv.N» (белые цифры в верхней части слота); null — не распознан. */
        private String slotLevel(int i) {
            if (i >= curSlots.length) return null;
            float[] s = curSlots[i];
            int W = frame.getWidth(), H = frame.getHeight();
            int size = Math.round(s[2] * W);
            float x0 = (Math.round(s[0] * W) + Math.round(0.50f * size)) / (float) W;
            float x1 = (Math.round(s[0] * W) + Math.round(0.80f * size)) / (float) W;
            float y0 = (Math.round(s[1] * H) + Math.round(0.05f * size)) / (float) H;
            float y1 = (Math.round(s[1] * H) + Math.round(0.25f * size)) / (float) H;
            String v = DigitOcr.read(frame, x0, y0, x1, y1, 1, rejectBuf);
            if (v.isEmpty() || v.length() > 2 || rejectBuf[0] > 30) return null;
            return v;
        }

        /** Имя героя для имён снимков. */
        private String who() {
            return HeroScreen.safeName(hero.optString("name", "?"));
        }

        /** Уровень пробуждения «Lv.N» на открытой панели (золотые цифры правее «Lv.»);
         *  декоративная стрелка слева отсечена окном, длинные/странные ответы → null. */
        private static String awakenLevel(android.graphics.Bitmap frame) {
            float[] rej = new float[1];
            String v = DigitOcr.read(frame, 0.506f, 0.658f, 0.615f, 0.688f, 0, rej);
            if (v.isEmpty() || v.length() > 3 || rej[0] > 22) return null;
            return v;
        }

        // ---------- отряд героя: цифра в тёмной плашке правого верхнего угла карточки ----------
        /** Плашка отряда: тёмный rounded-rect в правом верхе; белая цифра внутри читается DigitOcr.
         *  Проверено на 5 карточках двух форматов: Даскал 1 / Синтия 2 / Анни 3 / Артур 1 / Эш 2.
         *  Нет плашки с цифрой → герой не в отряде. */
        private static final Ink WHITE195 = c -> {
            int r = (c >> 16) & 255, g = (c >> 8) & 255, bl = c & 255;
            return r >= 195 && g >= 195 && bl >= 195;
        };

        private static String squadNumber(android.graphics.Bitmap frame) {
            int W = frame.getWidth(), H = frame.getHeight();
            // 07.12 (запрос 56): реальная плашка на 1560 y 0.067–0.093H (цифра y 111–138), на 1280
            // y 0.030–0.042H; старый диапазон 0.10–0.16H на телефоне МИМАЛ плашку — отряд не читался
            java.util.ArrayList<int[]> bands = rowBands(frame, Math.round(0.03f * H), Math.round(0.11f * H), WHITE195, 3);
            if (bands.isEmpty()) return null;
            int[] band = bands.get(0);
            // x-зона 0.60–1.0W: в этой полосе слева СТРЕЛКА «←» (x 0.03–0.13W) — без ограничения
            // «левый кластер» = стрелка, а не цифра отряда (замер: стрелка y 97–149 на 1560)
            java.util.ArrayList<int[]> cs = colClusters(frame, Math.round(0.60f * W), W, band[0], band[1], WHITE195);
            if (cs.isEmpty()) return null;
            int[] g0 = cs.get(0);   // самый левый кластер — цифра; правее гистограмма статистики
            float[] rej = new float[1];
            String v = DigitOcr.read(frame, (g0[0] - 5) / (float) W, (band[0] - 5) / (float) H,
                    (g0[1] + 5) / (float) W, (band[1] + 5) / (float) H, 1, rej);
            if (v.isEmpty() || v.length() > 1 || rej[0] > 22) return null;
            return v;
        }

        /** «✕» всплывашки: компактный белый крест в правой верхней части; {fx,fy} или null. */
        private static float[] xmark(android.graphics.Bitmap frame) {
            int W = frame.getWidth(), H = frame.getHeight();
            int x0 = Math.round(0.70f * W), y0 = Math.round(0.05f * H), y1 = Math.round(0.32f * H);
            int minX = W, maxX = 0, minY = H, maxY = 0, n = 0;
            int[] buf = new int[W - x0];
            for (int y = y0; y < y1; y++) {
                frame.getPixels(buf, 0, W - x0, x0, y, W - x0, 1);
                for (int x = 0; x < W - x0; x++) if (XMARK.at(buf[x])) {
                    n++;
                    int ax = x0 + x;
                    if (ax < minX) minX = ax;
                    if (ax > maxX) maxX = ax;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
            if (n < 120 || maxX - minX > Math.round(0.10f * W) || maxY - minY > Math.round(0.06f * H)) return null;
            return new float[]{(minX + maxX) / (2f * W), (minY + maxY) / (2f * H)};
        }

        // ---------- распознавание карточки ----------
        /** Отпечаток героя: профиль насыщенных пикселей полосы ИМЕНИ (x 0.15–0.85W, y 0.040–0.095H).
         *  Портрет не годится: герой анимируется (~24% пикселей карточки), имя статично (0,1%).
         *  Формат: [fx,fx,fx, lx,lx,lx, профиль...] — триплеты дают протяжённости имени вес ×3.
         *  Валидация на 13 осевших кадрах 11 героев (05.12): тот же герой между сессиями ≤38,
         *  разные ≥100 → порог 55. Масса (сумма профиля): осевшие ≥45, переход/размытие 0–5. */
        private static final int NAME_MASS_MIN = 20, NAME_FP_REPEAT_MAX = 55;

        private static int[] nameFp(android.graphics.Bitmap bm, int[] extOut) {
            int W = bm.getWidth(), H = bm.getHeight();
            int X0 = Math.round(0.15f * W), X1 = Math.round(0.85f * W);
            int Y0 = Math.round(0.040f * H), Y1 = Math.round(0.095f * H);
            int step = Math.max(2, Math.round(W / 180f));
            int cols = (X1 - X0) / step + 1;
            int[] fp = new int[6 + cols];
            int[] line = new int[Y1 - Y0];
            int k = 6, first = -1, last = -1;
            for (int x = X0; x < X1; x += step) {
                bm.getPixels(line, 0, 1, x, Y0, 1, Y1 - Y0);
                int c = 0;
                for (int y = 0; y < Y1 - Y0; y += 2) {
                    int p = line[y];
                    int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
                    int mn = Math.min(r, Math.min(g, b)), mx = Math.max(r, Math.max(g, b));
                    if (mx - mn > 60 && mx > 140) c++;
                }
                int v = Math.min(6, c / 4);
                fp[k++] = v;
                if (c > 2) { if (first < 0) first = x; last = x; }
            }
            extOut[0] = first; extOut[1] = last;
            fp[0] = fp[1] = fp[2] = first;
            fp[3] = fp[4] = fp[5] = last;
            return java.util.Arrays.copyOf(fp, k);
        }

        /** Масса имени (сумма профиля): резкое имя ≥45, размытое/в переходе 0–5. */
        private static int fpMass(int[] fp) {
            int s = 0;
            for (int i = 6; i < fp.length; i++) s += fp[i];
            return s;
        }

        /** Ширина имени в столбцах цветных пикселей: помогает различить героев с похожими портретами. */
        private static int nameCols(android.graphics.Bitmap bm) {
            int X0 = Math.round(0.20f * bm.getWidth()), X1 = Math.round(0.80f * bm.getWidth());
            // 07.12 (запрос 56): имя на 1560 в y 0.064–0.087H — старая зона 0.008–0.048H мимо (nameCols=0)
            int Y0 = Math.round(0.040f * bm.getHeight()), Y1 = Math.round(0.095f * bm.getHeight());
            int[] buf = new int[(X1 - X0) * (Y1 - Y0)];
            bm.getPixels(buf, 0, X1 - X0, X0, Y0, X1 - X0, Y1 - Y0);
            int cols = 0;
            for (int x = 0; x < X1 - X0; x++) {
                int n = 0;
                for (int y = 0; y < Y1 - Y0 && n < 2; y++) {
                    int c = buf[y * (X1 - X0) + x];
                    int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                    int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b));
                    if ((mx - mn > 60 || mx > 200) && ++n == 2) cols++;
                }
            }
            return cols;
        }

        private String readStat(float x0, float y0, float x1, float y1) {
            float[] reject = new float[1];
            String value = DigitOcr.read(frame, x0, y0, x1, y1, 1, reject);
            return reject[0] <= DigitOcr.WHITE_REJECT ? value : "";
        }

        private void identify() {
            if (stopped) return;
            power = findBm();
            if (power.isEmpty() || rejectBuf[0] > DigitOcr.GOLD_REJECT || power.length() < 5) {
                // запасной вариант — прежние окна (720×1280); на телефоне (720×1552) они читают подписи
                power = DigitOcr.read(frame, 0.40f, 0.544f, 0.75f, 0.578f, 0, rejectBuf);
            }
            if (power.isEmpty() || rejectBuf[0] > DigitOcr.GOLD_REJECT || power.length() < 5) {
                if (goldBtn(frame) >= 800) { landingState = 0; navTries = 0; land(); return; }        // нас выкинуло в город — зайти заново
                if (listScreen(frame)) { landingState = 1; navTries = 0; land(); return; }            // список без карточки — тапнуть первую
                if (++tries > 3) { stop("БМ не распознан на карточке — это карточка героя? — остановлено"); return; }
                settleKey = null; settleTries = 0;
                main.postDelayed(this::grab, SETTLE_MS);
                return;
            }
            atk = hp = def = lead = "";
            int[][] st = findStats();
            if (st == null && !statsTried) {   // 07.12 (запрос 55): панель прокручена — свайп и перечитать
                statsTried = true;
                needPanelTop = true;
                main.postDelayed(this::grab, 400);
                return;
            }
            float W = frame.getWidth(), H = frame.getHeight();
            if (st != null) {
                atk = readStat( st[1][0] / W, (st[0][0] - 4) / H, st[1][1] / W, (st[0][1] + 4) / H);
                hp = readStat( st[2][0] / W, (st[0][0] - 4) / H, st[2][1] / W, (st[0][1] + 4) / H);
                def = readStat( st[3][0] / W, (st[0][0] - 4) / H, st[3][1] / W, (st[0][1] + 4) / H);
                lead = readStat( st[4][0] / W, (st[0][0] - 4) / H, st[4][1] / W, (st[0][1] + 4) / H);
            } else if (H <= 1450) {
                // фикс-окна годятся только эмулятору 720×1280; на телефоне (1552+) они читают
                // подписи — там лучше НЕ иметь статов вовсе (миграция сойдёт без них, 07.12)
                atk = readStat( 0.03f, 0.733f, 0.27f, 0.760f);
                hp = readStat( 0.27f, 0.733f, 0.50f, 0.760f);
                def = readStat( 0.50f, 0.733f, 0.73f, 0.760f);
                lead = readStat( 0.73f, 0.733f, 0.97f, 0.760f);
            }
            // превью закрытого героя: статы у всех одинаковые (15971 / 2236301 / 15971 / 350) — конец списка
            if ("15971".equals(atk) && "2236301".equals(hp) && "15971".equals(def) && "350".equals(lead)) {
                finish("Закрытый герой (превью «Получить») — обойдены все открытые");
                return;
            }
            avFp = nameFp(frame, extTmp);
            nameCols = nameCols(frame);
            if (waitingForNext && previousPower != null && previousPower.equals(power) && previousNameFp != null && previousNameFp.length == avFp.length) {
                long diff = 0; for (int i=0;i<avFp.length;i++) diff += Math.abs(avFp[i]-previousNameFp[i]);
                if (diff <= NAME_FP_REPEAT_MAX) { stop("После перехода осталась та же карточка — обход остановлен"); return; }
            }
            waitingForNext = false; previousPower = power; previousNameFp = avFp.clone();
            tries = 0; settleTries = 0;
            String squad = squadNumber(frame);
            hero = db.heroByFp(avFp, nameCols);
            // Отпечаток имени — не OCR. Если запись отсутствует или неоднозначна, нельзя
            // угадывать миграцию по БМ, удалять «?» или обновлять чужого героя.
            if (hero == null || hero.optString("name", "").trim().isEmpty()
                    || "?".equals(hero.optString("name", "").trim())) {
                stop("Герой не опознан однозначно — данные героя не изменены");
                return;
            }
            // Единственный кандидат по отпечатку имени ещё не доказывает личность.
            // Пока нет проверенного OCR/распознавания, не обновляем героя и не
            // переходим к ненадёжному пропуску или открытию вещей.
            stop("Личность героя и осмотр снаряжения ещё не подтверждены — данные не обновлены, слоты не нажаты");
        }

        private static String delta(String old, String cur) {
            try {
                long a = Long.parseLong(old.replaceAll("[^0-9]", "")), b = Long.parseLong(cur.replaceAll("[^0-9]", ""));
                return (b >= a ? " (+" : " (−") + Math.abs(b - a) + ")";
            } catch (Exception e) { return ""; }
        }

        // ---------- вещи и вкладки ----------
        private org.json.JSONArray pending;

        /** Старые вызовы отключены: этот путь не доказывает идентичность и состояние вещи. */
        private void analyzeSlots() {
            stop("Безопасный осмотр снаряжения ещё не реализован — остановлено");
        }

        /** Защитная заглушка: старые запасные координаты закрытия окна удалены. */
        private void scanNext() {
            stop("Безопасный осмотр снаряжения ещё не реализован — остановлено");
        }

        private int slotIndex(String slot) {
            for (int i = 0; i < SLOT_NAMES.length; i++) if (SLOT_NAMES[i].equals(slot)) return i;
            return 0;
        }

        /** Не касаемся вкладок по запасным координатам: сначала распознаём геометрию,
         * после касания проверяем свежий кадр, прежде чем фотографировать или идти дальше. */
        private void verifiedTab(int index, String shotKey, Runnable next) {
            if (stopped) return;
            int[][] tabs = HeroScreen.tabs(frame);
            if (tabs == null || (tabs.length != 3 && tabs.length != 4) || index < 0 || index >= tabs.length) {
                stop("Не удалось уверенно определить вкладки героя — остановлено"); return;
            }
            float x = (tabs[index][0] + tabs[index][1]) / (2f * frame.getWidth());
            tap(x, .975f, () -> main.postDelayed(() -> {
                if (stopped) return;
                final Object hideOwner = beginFrameHide();
                if (hideOwner == null) { stop("Не удалось скрыть окно для захвата — остановлено"); return; }
                if (!main.postDelayed(() -> {
                    if (stopped) { endFrameHide(hideOwner); return; }
                    boolean asked = CaptureService.grabFrame(bm -> {
                        endFrameHide(hideOwner);
                        if (stopped) { if (bm != null) bm.recycle(); return; }
                        int[][] current = HeroScreen.tabs(bm);
                        int active = HeroScreen.active(bm, current);
                        boolean valid = GAME.equals(AutoTapService.foreground()) && bm != null && !HeroScreen.helperOverlay(bm)
                                && current != null && current.length == tabs.length && active == index;
                        if (!valid) { if (bm != null) bm.recycle(); stop("Не удалось подтвердить открытую вкладку героя — остановлено"); return; }
                        recycleFrame(); frame = bm;
                        if (shotKey == null) { next.run(); return; }
                        boolean saving = CaptureService.saveVerifiedFrame(frame, shotKey, saved -> {
                            if (stopped) return;
                            if (!saved) stop("Не удалось сохранить проверенный кадр — остановлено"); else next.run();
                        });
                        if (!saving) stop("Не удалось сохранить проверенный кадр — остановлено");
                    });
                    if (!asked) { endFrameHide(hideOwner); stop("Захват экрана выключен — остановлено"); }
                }, 300)) { endFrameHide(hideOwner); stop("Не удалось запланировать захват — остановлено"); }
            }, 1200));
        }

        private void tabs() {
            if (stopped) return;
            if (!heroDirty) { nextHero(); return; }
            slotIndex = SLOTS.length;
            logStep("проверка вкладок карточки", "снимок только после подтверждения активной вкладки", "открыть «Звезды»", false);
            verifiedTab(1, "heroes_sweep_stars_" + who(), this::tabSkill);
        }

        private void tabSkill() {
            if (stopped) return;
            verifiedTab(2, "heroes_sweep_skill_" + who(), this::tabAwaken);
        }

        private void tabAwaken() {
            if (stopped) return;
            int[][] tb = HeroScreen.tabs(frame);
            if (tb == null || (tb.length != 3 && tb.length != 4)) { stop("Вкладки героя не распознаны — остановлено"); return; }
            if (tb.length == 3) { tabBack(); return; }
            verifiedTab(3, "heroes_sweep_awaken_" + who(), this::awakenShot);
        }

        private void awakenShot() {
            if (stopped) return;
            // Используем тот же кадр, для которого подтверждена вкладка.
            String lvl = frame != null ? awakenLevel(frame) : null;
            if (lvl != null && hero != null) db.setAwaken(hero, lvl);
            tabBack();
        }

        private void tabBack() {
            if (stopped) return;
            verifiedTab(0, null, this::nextHero);
        }

        /** Кнопка «›» следующий герой: компактный светлый кластер у правого края. Замер 05.12 по
         *  3 героям 1560: x 0.906–0.949W, y 0.465–0.494H (центр 0.927/0.479); старый фикс
         *  0.9375/0.4625 попадал НАД кнопкой — обход не листал героев (Марлена застряла). Арт
         *  светлых героев доходит до 0.90W — зона отсечена по 0.895W; кластер ограничен по размеру. */
        private void nextHero() {
            if (stopped) return;
            if (scanned >= MAX_HEROES) { finish("Предел " + MAX_HEROES + " героев — остановлено"); return; }
            if (expired()) { finish("Предел времени — остановлено"); return; }
            float[] nb = frame != null ? HeroScreen.nextButton(frame) : null;
            if (nb == null) { stop("Кнопка следующего героя не найдена — обход остановлен без касания"); return; }
            logStep("кнопка «›» найдена на кадре",
                    "этот герой разобран — иду к следующему", "тап «›» " + String.format(java.util.Locale.ROOT, "%.3f", nb[0]) + "/" + String.format(java.util.Locale.ROOT, "%.3f", nb[1]), false);
            tap(nb[0], nb[1], () -> main.postDelayed(() -> {    // «›» следующий герой
                needPanelTop = true;
                statsTried = false; curSlots = SLOTS; slotIndex = -1; waitingForNext = true;
                settleKey = null; lastExt = null; settleTries = 0; tries = 0;
                grab();
            }, TAP_WAIT));
        }

        // ---------- касания и снимки (как в Player: только с игры) ----------
        /** Свайп ВНИЗ по панели характеристик (палец от 0.62H к 0.92H на x 0.30 — зона без кнопок-трат;
         *  scroll-жест не нажимает кнопки): показывает верх панели. Из ЗНАНИЙ 03.12: свайп панели x≈0.3. */
        private void panelTop() {
            if (stopped) return;
            android.util.DisplayMetrics dm = real((WindowManager) c.getSystemService(Context.WINDOW_SERVICE));
            final Object touchOwner = new Object();
            OverlayService.passTouches(true, touchOwner);
            db.addTap("свайп панели 0.30W 0.62H→0.92H" + phase());
            boolean sent = AutoTapService.gesture(0.30f * dm.widthPixels, 0.62f * dm.heightPixels,
                    0.30f * dm.widthPixels, 0.92f * dm.heightPixels, 400, ok -> {
                        OverlayService.passTouches(false, touchOwner);
                        if (stopped) return;
                        main.postDelayed(this::grab, 900);
                    });
            if (!sent) { OverlayService.passTouches(false, touchOwner); stop("Служба автопрохода выключена — остановлено"); }
        }

        private void tap(float fx, float fy, Runnable then) {
            if (stopped) return;
            if (!GAME.equals(AutoTapService.foreground())) { stop("Игра не на экране — остановлено без касания"); return; }
            android.util.DisplayMetrics dm = real((WindowManager) c.getSystemService(Context.WINDOW_SERVICE));
            final Object touchOwner = new Object();
            OverlayService.passTouches(true, touchOwner);
            boolean scheduled = main.postDelayed(() -> {
                if (stopped) { OverlayService.passTouches(false, touchOwner); return; }
                if (!GAME.equals(AutoTapService.foreground())) { OverlayService.passTouches(false, touchOwner); stop("Игра не на экране — остановлено без касания"); return; }
                boolean sent = AutoTapService.gesture(fx * dm.widthPixels, fy * dm.heightPixels, fx * dm.widthPixels, fy * dm.heightPixels, 60, ok -> {
                    OverlayService.passTouches(false, touchOwner);
                    if (stopped) return;
                    if (ok) { db.addTap("тап " + String.format(java.util.Locale.ROOT, "%.3f/%.3f", fx, fy) + phase()); then.run(); }
                    else stop("Касание отклонено системой — остановлено");
                });
                if (!sent) { OverlayService.passTouches(false, touchOwner); stop("Служба автопрохода выключена — остановлено"); }
            }, 60);
            if (!scheduled) { OverlayService.passTouches(false, touchOwner); stop("Не удалось запланировать касание — остановлено"); }
        }

        /** Контекст для телеметрии: где мы и у какого героя. */
        private String phase() {
            if (landingState < 2) return " [посадка" + landingState + "]";
            if (hero == null) return " [карточка]";
            String n = hero.optString("name", "?");
            return " [" + ("?".equals(n) ? "unknown" : n) + (slotIndex >= 0 ? " таб" + slotIndex : "") + "]";
        }

        /** Протокол решений (запрос 58): каждый шаг — мини-скрин текущего кадра + «что нашёл /
         *  вывод / действие / куда нажать». Шаги уходят в manifest посылки снимков (profile.steps). */
        private int stepNo;
        private final String miniRunId = java.util.UUID.randomUUID().toString().replace("-", "");
        private String miniName(long time, int step) { return "step_" + time + "_" + step + "-" + miniRunId + ".jpg"; }
        private void logStep(String found, String verdict, String tap, boolean screen) {
            JSONObject o = new JSONObject();
            try {
                o.put("t", new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date()));
                o.put("phase", landingState < 2 ? "посадка" + landingState : hero == null ? "карточка" : who());
                o.put("found", found);
                o.put("verdict", verdict);
                o.put("tap", tap);
                if (screen && frame != null && !frame.isRecycled()) {
                    String name = miniName(System.currentTimeMillis(), ++stepNo);
                    o.put("screen_pending", name);
                    db.addStep(o);
                    boolean queued = false;
                    try { queued = CaptureService.saveMini(frame, name, saved -> db.finishMiniStep(o, name, saved)); }
                    catch (Throwable ignored) { }
                    if (!queued) db.finishMiniStep(o, name, false);
                    return;
                }
            } catch (Exception ignored) {}
            db.addStep(o);
        }

        private void shot(String key, Runnable then) {
            if (stopped) return;
            boolean started = CaptureService.takeScreenshot(key, saved -> { if (stopped) return; if (!saved) stop("Снимок не получен — остановлено"); else then.run(); });
            if (!started) stop("Захват экрана выключен — остановлено");
        }

        // ---------- разбор слота на кадре ----------
        private int[] slotPx(float[] s) {
            return new int[]{Math.round(s[0] * frame.getWidth()), Math.round(s[1] * frame.getHeight()), Math.round(s[2] * frame.getWidth())};
        }

        /** Редкость рамки: UR оранж/красн, SSR фиолет, эксклюзив — золото; пусто — не вещь. */
        private String rarityOf(float[] s) {
            int[] p = slotPx(s);
            int size = p[2];
            if (p[0] + size > frame.getWidth() || p[1] + size > frame.getHeight()) return "";
            int[] buf = new int[size * size];
            frame.getPixels(buf, 0, size, p[0], p[1], size, size);
            long r = 0, g = 0, b = 0; int n = 0;
            for (int y = 1; y < 4; y++) for (int x = 16; x < size - 16; x++) { int c = buf[y * size + x]; r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; n++; }
            for (int y = size - 4; y < size - 1; y++) for (int x = 16; x < size - 16; x++) { int c = buf[y * size + x]; r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; n++; }
            if (n == 0) return "";
            r /= n; g /= n; b /= n;
            if (r > 195 && g > 135 && b < 120 && size > 0.165f * frame.getWidth()) return "EX";
            if (r > 170 && g > 95 && g < 175 && b < 110) return "UR";
            if (r > 170 && g < 90 && b < 90) return "UR";      // UR на пределе: красная рамка
            if (r > 110 && r < 205 && b > 145 && g < 125) return "SSR";
            return "";
        }

        /** Звёзды слота: золотые клетки полосы гнёзд (5) или красные у эксклюзива (7). */
        private int starsOf(float[] s) {
            int[] p = slotPx(s);
            int size = p[2];
            int Y0 = p[1] + Math.round(0.74f * size), Y1 = p[1] + Math.round(0.96f * size);
            int[] buf = new int[size * (Y1 - Y0)];
            frame.getPixels(buf, 0, size, p[0], Y0, size, Y1 - Y0);
            boolean ex = "EX".equals(rarityOf(s));
            int cells = ex ? 7 : 5, x0 = ex ? Math.round(0.15f * size) : Math.round(0.04f * size), x1 = ex ? Math.round(0.88f * size) : Math.round(0.92f * size);
            int cw = (x1 - x0) / cells, filled = 0;
            for (int i = 0; i < cells; i++) {
                int cnt = 0;
                for (int y = 0; y < Y1 - Y0; y++) for (int x = x0 + i * cw; x < x0 + (i + 1) * cw && x < size; x++) {
                    int c = buf[y * size + x];
                    int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                    if (ex ? (r > 165 && g < 95 && b < 95) : (r > 205 && g > 160 && b < 135)) cnt++;
                }
                if (cnt >= (ex ? 10 : 12)) filled++;
            }
            return filled;
        }

        /** Отпечаток иконки вещи: сетка средних цветов внутри слота. */
        private int[] gearFp(float[] s) {
            int[] p = slotPx(s);
            int size = p[2];
            int m = Math.round(0.11f * size), M = size - m, step = (int) s[5];
            int[] fp = new int[((M - m) / step + 1) * ((M - m) / step + 1) * 3];
            int[] buf = new int[size * size];
            frame.getPixels(buf, 0, size, p[0], p[1], size, size);
            int k = 0;
            for (int y = m; y < M; y += step) for (int x = m; x < M; x += step) {
                int c = buf[y * size + x];
                fp[k++] = ((c >> 16) & 255) / 32;
                fp[k++] = ((c >> 8) & 255) / 32;
                fp[k++] = (c & 255) / 32;
            }
            return java.util.Arrays.copyOf(fp, k);
        }
    }
}
