package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Дежурство (03.12.2026): связь «ассистент → Помощник → ассистент» через GitHub, без живого соединения.
 *
 * Задание — helper_data/tasks/current.json в репо (ассистент пушит в свою ветку arena/*; Помощник смотрит
 * master и все ветки arena/* и берёт задание с самым поздним "created"). Формат:
 * {"id":"t1","created":"2026-12-03T10:00:00Z","active":true,"until":"2026-12-04T06:00:00Z",
 *  "message":"текст для игрока","report_every_min":30,
 *  "jobs":[{"route":"имя маршрута","every_min":60,"times":0}]}
 *
 * Задание может только запускать маршруты, которые игрок сам записал в «Научить», и задавать расписание.
 * Координат касаний из сети Помощник не принимает. Отчёт — helper_data/reports/report_<время>.json в master:
 * задание, журнал запусков с результатами, список маршрутов. Снимки маршрутов и экран «как дела» идут обычной
 * отправкой (ProfileUploader).
 */
final class Duty {
    interface Host {
        /** Запустить маршрут; false — занято (идёт проход, обучение или видео). */
        boolean runRoute(JSONObject route, Done done);
        void changed();
    }
    interface Done { void done(String message, int shots); }

    private static final String PREFS = "helper_duty", TASK_PATH = "helper_data/tasks/current.json", REPORT_DIR = "helper_data/reports";
    private static final long TICK_MS = 30_000, POLL_MS = 3 * 60_000, NOT_IN_GAME_LOG_MS = 10 * 60_000;
    private static final int MAX_FAILS = 3, MAX_LOG = 200;
    private final Context c;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean on, polling, reporting, busy;
    private JSONObject task;
    private String taskRef = "";
    private long lastPoll, lastReport, lastNotInGame;
    private final Map<String, Long> lastRun = new HashMap<>();
    private final Map<String, Integer> runs = new HashMap<>(), fails = new HashMap<>();
    private JSONArray log = new JSONArray();
    private String lastError = "";

    Duty(Context c, Host host) {
        this.c = c.getApplicationContext();
        this.host = host;
        try { task = new JSONObject(this.c.getSharedPreferences(PREFS, 0).getString("task", "{}")); } catch (Exception e) { task = new JSONObject(); }
        if (this.c.getSharedPreferences(PREFS, 0).getBoolean("on", false)) setOn(true);
    }
    boolean isOn() { return on; }
    void setOn(boolean v) {
        if (on == v) return;
        on = v;
        c.getSharedPreferences(PREFS, 0).edit().putBoolean("on", v).apply();
        main.removeCallbacks(tick);
        event("duty", v ? "дежурство включено" : "дежурство выключено");
        if (v) { lastPoll = 0; lastReport = System.currentTimeMillis(); main.post(tick); }
        else sendReport("выключено игроком");
    }
    void destroy() { if (on) { event("duty", "плавающее окно закрыто — дежурство прервано"); sendReport("окно закрыто"); } on = false; main.removeCallbacks(tick); }

    String status() {
        if (!on) return "Дежурство выключено";
        String id = task.optString("id", "");
        if (id.isEmpty()) return "Дежурство: жду задание от ассистента" + (lastError.isEmpty() ? "" : " · " + lastError);
        long next = Math.max(0, (lastReport + reportEvery() - System.currentTimeMillis()) / 60000);
        return "Задание " + id + (task.optBoolean("active", true) && !expired() ? "" : " (на паузе)") + " · отчёт через " + next + " мин"
                + (task.optString("message").isEmpty() ? "" : "\n«" + task.optString("message") + "»") + (lastError.isEmpty() ? "" : "\n" + lastError);
    }

    private final Runnable tick = new Runnable() { public void run() {
        if (!on) return;
        long now = System.currentTimeMillis();
        if (!polling && now - lastPoll >= POLL_MS) poll();
        if (!busy) runDue(now);
        if (!reporting && now - lastReport >= reportEvery()) sendReport("по расписанию");
        main.postDelayed(this, TICK_MS);
    }};

    private long reportEvery() { return Math.max(10, Math.min(240, task.optInt("report_every_min", 30))) * 60_000L; }
    private boolean expired() {
        String until = task.optString("until", "");
        if (until.isEmpty()) return false; // no deadline was supplied
        // A malformed deadline must not enable an otherwise expired automation task.
        if (!until.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(Z|[+-][0-9]{2}:?[0-9]{2})")) return true;
        String normalized = until.endsWith("Z") ? until.substring(0, until.length() - 1) + "+0000" : until;
        if (normalized.length() == 25) normalized = normalized.substring(0, 22) + normalized.substring(23);
        SimpleDateFormat parser = iso();
        parser.setLenient(false);
        java.text.ParsePosition pos = new java.text.ParsePosition(0);
        Date deadline = parser.parse(normalized, pos);
        return deadline == null || pos.getIndex() != normalized.length() || System.currentTimeMillis() > deadline.getTime();
    }
    private static SimpleDateFormat iso() { SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.ROOT); f.setTimeZone(TimeZone.getTimeZone("UTC")); return f; }
    private static String nowIso() { return iso().format(new Date()).replace("+0000", "Z"); }

    private void event(String kind, String text) {
        try {
            JSONObject e = new JSONObject();
            e.put("t", nowIso()); e.put("kind", kind); e.put("text", text);
            log.put(e);
            if (log.length() > MAX_LOG) { JSONArray b = new JSONArray(); for (int i = log.length() - MAX_LOG; i < log.length(); i++) b.put(log.opt(i)); log = b; }
        } catch (Exception ignored) {}
        main.post(host::changed);
    }

    /** Самый поздний по "created" current.json среди master и веток arena/*. */
    private void poll() {
        polling = true;
        lastPoll = System.currentTimeMillis();
        new Thread(() -> {
            JSONObject best = null; String bestRef = ""; String err = "";
            try {
                String token = ProfileUploader.token(c);
                if (token.isEmpty()) throw new Exception("в сборке нет токена");
                ProfileUploader.Response br = ProfileUploader.call("GET", "https://api.github.com/repos/" + ProfileUploader.REPO + "/branches?per_page=100", token, null);
                if (br.code != 200) throw new Exception("список веток: HTTP " + br.code);
                JSONArray branches = new JSONArray(br.body);
                for (int i = 0; i < branches.length(); i++) {
                    String name = branches.getJSONObject(i).optString("name");
                    if (!name.equals(ProfileUploader.BRANCH) && !name.startsWith("arena/")) continue;
                    ProfileUploader.Response r = ProfileUploader.call("GET", "https://api.github.com/repos/" + ProfileUploader.REPO + "/contents/" + TASK_PATH + "?ref=" + URLEncoder.encode(name, "UTF-8"), token, null);
                    if (r.code != 200) continue;
                    String text = new String(Base64.decode(new JSONObject(r.body).optString("content", ""), Base64.DEFAULT), StandardCharsets.UTF_8);
                    JSONObject t;
                    try { t = new JSONObject(text); } catch (Exception e) { continue; }
                    if (best == null || t.optString("created").compareTo(best.optString("created")) > 0) { best = t; bestRef = name; }
                }
            } catch (Exception e) { err = "нет связи с GitHub: " + e.getMessage(); }
            final JSONObject found = best; final String ref = bestRef, error = err;
            main.post(() -> { polling = false; lastError = error; if (found != null) accept(found, ref); host.changed(); });
        }, "helper-duty-poll").start();
    }
    private void accept(JSONObject t, String ref) {
        String id = t.optString("id", "");
        if (id.isEmpty()) return;
        boolean fresh = !id.equals(task.optString("id")) || !t.optString("created").equals(task.optString("created"));
        task = t; taskRef = ref;
        if (!fresh) return;
        c.getSharedPreferences(PREFS, 0).edit().putString("task", t.toString()).apply();
        runs.clear(); fails.clear(); lastRun.clear();
        event("task", "получено задание " + id + " (" + ref + ")" + (t.optString("message").isEmpty() ? "" : ": " + t.optString("message")));
        sendReport("задание получено");
    }

    private JSONObject findRoute(String name) {
        JSONArray all = AutoRoute.load(c);
        for (int i = 0; i < all.length(); i++) { JSONObject r = all.optJSONObject(i); if (r != null && name.equals(r.optString("name"))) return r; }
        return null;
    }
    private void runDue(long now) {
        if (!task.optBoolean("active", true) || expired()) return;
        JSONArray jobs = task.optJSONArray("jobs");
        if (jobs == null) return;
        for (int i = 0; i < jobs.length(); i++) {
            JSONObject j = jobs.optJSONObject(i);
            if (j == null) continue;
            final String name = j.optString("route", "");
            int every = Math.max(5, j.optInt("every_min", 60)), times = Math.max(0, j.optInt("times", 0));
            Long last = lastRun.get(name);
            if (last != null && now - last < every * 60_000L) continue;
            if (times > 0 && get(runs, name) >= times) continue;
            if (get(fails, name) >= MAX_FAILS) continue;
            JSONObject route = findRoute(name);
            if (route == null) { lastRun.put(name, now); event("skip", "нет маршрута «" + name + "» — научи его в меню «Авто»"); continue; }
            if (!AutoTapService.enabled() || !CaptureService.isReady()) { lastError = "служба автопрохода или захват экрана выключены"; return; }
            if (!AutoRoute.GAME.equals(AutoTapService.foreground())) {
                if (now - lastNotInGame > NOT_IN_GAME_LOG_MS) { lastNotInGame = now; event("wait", "игра не на экране — жду"); }
                return;
            }
            lastError = "";
            if (!host.runRoute(route, (message, shots) -> {
                busy = false;
                boolean ok = message.startsWith("Автопроход завершён");
                runs.put(name, get(runs, name) + 1);
                if (ok) fails.put(name, 0); else fails.put(name, get(fails, name) + 1);
                event(ok ? "run" : "stop", "«" + name + "»: " + message + ", снимков " + shots
                        + (!ok && get(fails, name) >= MAX_FAILS ? " — " + MAX_FAILS + " сбоя подряд, маршрут отложен до нового задания" : ""));
            })) return;
            busy = true;
            lastRun.put(name, now);
            event("start", "запуск «" + name + "»");
            return;
        }
    }
    private String appVersion() { try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; } }
    private static int get(Map<String, Integer> m, String k) { Integer v = m.get(k); return v == null ? 0 : v; }

    /** Отчёт: снимок «как дела» (если игра на экране и Помощник свободен), затем JSON в helper_data/reports и отправка снимков. */
    void sendReport(String why) {
        if (reporting) return;
        reporting = true;
        lastReport = System.currentTimeMillis();
        boolean canShot = on && !busy && CaptureService.isReady() && !CaptureService.isRecording() && AutoRoute.GAME.equals(AutoTapService.foreground());
        final boolean[] once = {false};
        Runnable go = () -> { if (once[0]) return; once[0] = true; upload(why); };
        if (canShot && CaptureService.takeScreenshot("duty_status", saved -> go.run())) { main.postDelayed(go, 8000); return; } // снимок не вернулся — отчёт всё равно уходит
        go.run();
    }
    private void upload(String why) {
        final JSONObject rep = new JSONObject();
        // The background thread must never serialize the live journal while the main thread
        // appends to it. Snapshot now; afterwards drop exactly the sent entries (by identity),
        // even if MAX_LOG trimming shifted the journal meanwhile.
        final java.util.Set<Object> sentRefs = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());
        JSONArray logCopy = new JSONArray();
        for (int i = 0; i < log.length(); i++) { Object o = log.opt(i); sentRefs.add(o); logCopy.put(o); }
        try { logCopy = new JSONArray(logCopy.toString()); } catch (Exception e) { logCopy = new JSONArray(); sentRefs.clear(); }
        try {
            rep.put("time", nowIso()); rep.put("why", why); rep.put("duty", on);
            rep.put("app", appVersion()); rep.put("device", Build.MODEL + " / Android " + Build.VERSION.RELEASE);
            rep.put("task_id", task.optString("id")); rep.put("task_ref", taskRef); rep.put("task_paused", !task.optBoolean("active", true) || expired());
            rep.put("service", AutoTapService.enabled()); rep.put("capture", CaptureService.isReady()); rep.put("foreground", AutoTapService.foreground());
            JSONArray routes = new JSONArray(), all = AutoRoute.load(c);
            for (int i = 0; i < all.length(); i++) { JSONObject r = all.optJSONObject(i); if (r == null) continue; JSONObject o = new JSONObject();
                String n = r.optString("name"); o.put("name", n); o.put("steps", AutoRoute.count(r, null)); o.put("shots", AutoRoute.count(r, "shot"));
                o.put("runs", get(runs, n)); o.put("fails", get(fails, n)); routes.put(o); }
            rep.put("routes", routes);
            rep.put("pending_scans", ProfileUploader.pendingCount(c, null));
            rep.put("log", logCopy);
            ProfileDb db = ProfileDb.get(c);
            rep.put("recent_changes", db.recentChanges(20));
            rep.put("recent_taps", db.recentTaps());
            rep.put("recent_steps", db.recentSteps());
            JSONArray dr = ProfileUploader.readDecisionReportsSummary(c);
            if (dr != null && dr.length() > 0) rep.put("decision_reports", dr);
        } catch (Exception ignored) {}
        new Thread(() -> {
            String err = "";
            try {
                String token = ProfileUploader.token(c);
                if (token.isEmpty()) throw new Exception("в сборке нет токена");
                ProfileUploader.checkPrivate(token);
                String name = "report_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date()) + "_" + UUID.randomUUID().toString().substring(0, 6) + ".json";
                JSONObject body = new JSONObject();
                body.put("message", "Отчёт Помощника: " + why);
                body.put("branch", ProfileUploader.BRANCH);
                body.put("content", Base64.encodeToString(rep.toString(2).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
                ProfileUploader.Response r = ProfileUploader.call("PUT", "https://api.github.com/repos/" + ProfileUploader.REPO + "/contents/" + REPORT_DIR + "/" + name, token, body.toString().getBytes(StandardCharsets.UTF_8));
                if (r.code != 201) throw new Exception("HTTP " + r.code);
            } catch (Exception e) { err = "отчёт не отправлен: " + e.getMessage(); }
            final String error = err;
            main.post(() -> {
                reporting = false;
                if (error.isEmpty()) { JSONArray rest = new JSONArray(); for (int i = 0; i < log.length(); i++) if (!sentRefs.contains(log.opt(i))) rest.put(log.opt(i)); log = rest; lastError = ""; } // при ошибке журнал копится до следующего отчёта
                else lastError = error;
                if (ProfileUploader.pendingCount(c, null) > 0 && !ProfileUploader.isRunning())
                    ProfileUploader.start(c, new ProfileUploader.Callback() { public void progress(int s, int t, String x) {} public void done(boolean ok, String x) { if (!ok) lastError = x; host.changed(); } });
                host.changed();
            });
        }, "helper-duty-report").start();
    }
}
