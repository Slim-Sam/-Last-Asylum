package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Скрипты по кнопке из GitHub (запрос 14.12): без нового APK на каждый скрипт.
 *
 * Источник — только приватный репозиторий Помощника (тот же токен, что у отправки снимков и обновления),
 * папка helper_scripts/ через contents API. Каждый файл: имя [a-z0-9_].json, ≤64 КБ, git-sha совпадает
 * с содержимым, проходит полную проверку {@link HelperScript#parse}. Скрипт — данные, не код:
 * исполняются только известные APK шаги. Встроенные скрипты лежат в assets/scripts и работают без сети.
 */
final class RemoteScripts {
    static final String DIR = "helper_scripts";
    /** Рабочая ветка ассистента первой (итерации без слияния), затем master; по id берётся старшая version. */
    static final String[] REFS = {"arena/28e24731-last-asylum", ProfileUploader.BRANCH};
    private static final String STORE = "helper_scripts.json";
    private static final int MAX_FILES = 12;
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    interface Listener { void done(boolean ok, String message); }

    private RemoteScripts() {}

    static boolean isRunning() { return RUNNING.get(); }

    /** Встроенные + загруженные; при совпадении id — старшая version (при равной — загруженная). */
    static List<HelperScript> available(Context c) {
        Map<String, HelperScript> byId = new LinkedHashMap<>();
        try {
            String[] names = c.getAssets().list("scripts");
            if (names != null) for (String n : names) {
                if (!HelperScript.validFileName(n)) continue;
                try (InputStream in = c.getAssets().open("scripts/" + n)) {
                    HelperScript s = HelperScript.parse(new String(readAll(in, HelperScript.MAX_BYTES + 1), StandardCharsets.UTF_8), "встроенный");
                    pick(byId, s);
                } catch (Exception ignored) { /* a broken built-in is a test failure, not a crash */ }
            }
        } catch (Exception ignored) { }
        try {
            JSONArray arr = new JSONObject(readStore(c)).optJSONArray("scripts");
            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                try { pick(byId, HelperScript.parse(o.optString("text"), o.optString("source"))); } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        return new ArrayList<>(byId.values());
    }
    private static void pick(Map<String, HelperScript> byId, HelperScript s) {
        HelperScript old = byId.get(s.id);
        if (old == null || s.version >= old.version) byId.put(s.id, s);
    }

    static boolean fetch(final Context context, final Listener listener) {
        if (!RUNNING.compareAndSet(false, true)) return false;
        final Context app = context.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        Thread t = new Thread(() -> {
            boolean ok = false; String message;
            try {
                message = fetchBlocking(app);
                ok = true;
            } catch (Exception e) {
                message = "Скрипты не загружены: " + e.getMessage();
            } finally {
                RUNNING.set(false);
            }
            final boolean fOk = ok; final String fMsg = message;
            main.post(() -> listener.done(fOk, fMsg));
        }, "helper-scripts-fetch");
        t.start();
        return true;
    }

    private static String fetchBlocking(Context c) throws Exception {
        String token = ProfileUploader.token(c);
        if (token.isEmpty()) throw new Exception("нет токена GitHub (настройки отправки)");
        ProfileUploader.checkPrivate(token);
        Map<String, JSONObject> best = new LinkedHashMap<>();
        Map<String, Integer> bestVersion = new LinkedHashMap<>();
        List<String> rejected = new ArrayList<>();
        int refsSeen = 0;
        for (String ref : REFS) {
            ProfileUploader.Response list = ProfileUploader.call("GET",
                "https://api.github.com/repos/" + ProfileUploader.REPO + "/contents/" + DIR + "?ref=" + ref, token, null);
            if (list.code == 404) continue; // no folder on this ref (or the ref is gone)
            if (list.code != 200) throw new Exception("список скриптов: HTTP " + list.code);
            refsSeen++;
            JSONArray entries = new JSONArray(list.body);
            int files = 0;
            for (int i = 0; i < entries.length() && files < MAX_FILES; i++) {
                JSONObject e = entries.optJSONObject(i);
                if (e == null || !"file".equals(e.optString("type"))) continue;
                String name = e.optString("name");
                if (!name.endsWith(".json")) continue;
                files++;
                if (!HelperScript.validFileName(name)) { rejected.add(name + ": имя"); continue; }
                if (e.optInt("size", 0) > HelperScript.MAX_BYTES) { rejected.add(name + ": больше 64 КБ"); continue; }
                ProfileUploader.Response f = ProfileUploader.call("GET",
                    "https://api.github.com/repos/" + ProfileUploader.REPO + "/contents/" + DIR + "/" + name + "?ref=" + ref, token, null);
                if (f.code != 200) { rejected.add(name + ": HTTP " + f.code); continue; }
                JSONObject meta = new JSONObject(f.body);
                byte[] data = Base64.decode(meta.optString("content", ""), Base64.DEFAULT);
                String sha = meta.optString("sha", "");
                if (sha.isEmpty() || !sha.equals(HelperScript.gitBlobSha(data))) { rejected.add(name + ": контрольная сумма"); continue; }
                String text = new String(data, StandardCharsets.UTF_8);
                try {
                    HelperScript s = HelperScript.parse(text, (ProfileUploader.BRANCH.equals(ref) ? "GitHub" : "GitHub, рабочая ветка"));
                    Integer had = bestVersion.get(s.id);
                    if (had == null || s.version > had) {
                        bestVersion.put(s.id, s.version);
                        best.put(s.id, new JSONObject().put("source", s.source).put("text", text).put("sha", sha));
                    }
                } catch (IllegalArgumentException ex) { rejected.add(name + ": " + ex.getMessage()); }
            }
        }
        if (refsSeen == 0) throw new Exception("в репозитории нет папки " + DIR);
        JSONArray arr = new JSONArray();
        for (JSONObject o : best.values()) arr.put(o);
        writeStore(c, new JSONObject().put("fetched_at", System.currentTimeMillis()).put("scripts", arr).toString());
        StringBuilder b = new StringBuilder("Скрипты из GitHub: " + arr.length());
        for (String id : bestVersion.keySet()) b.append(" · ").append(id).append(" v").append(bestVersion.get(id));
        if (!rejected.isEmpty()) b.append(". Отклонено: ").append(android.text.TextUtils.join("; ", rejected));
        return b.toString();
    }

    private static String readStore(Context c) throws Exception {
        File f = new File(c.getFilesDir(), STORE);
        if (!f.isFile()) return "{}";
        try (InputStream in = new FileInputStream(f)) { return new String(readAll(in, 2 * 1024 * 1024), StandardCharsets.UTF_8); }
    }
    private static void writeStore(Context c, String text) throws Exception {
        File f = new File(c.getFilesDir(), STORE), tmp = new File(c.getFilesDir(), STORE + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(text.getBytes(StandardCharsets.UTF_8)); out.getFD().sync(); }
        if (!tmp.renameTo(f)) { tmp.delete(); throw new Exception("не удалось сохранить скрипты"); }
    }
    private static byte[] readAll(InputStream in, int max) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[8192]; int n;
        while ((n = in.read(b)) != -1) { out.write(b, 0, n); if (out.size() > max) throw new Exception("файл слишком большой"); }
        return out.toByteArray();
    }
}
