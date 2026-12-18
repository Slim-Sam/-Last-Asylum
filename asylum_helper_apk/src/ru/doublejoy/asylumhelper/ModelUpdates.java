package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Обученные сети по кнопке из GitHub без нового APK (14.12).
 *
 * helper_models/manifest.json в приватном репозитории: {"schema":1,"models":[{"file":"scene_ui_cnn.bin",
 * "version":2,"sha256":"…","note":"…"}]} и рядом сами .bin. Принимаются только три известные сети (те же
 * устройство и формат весов, что во встроенных — другая архитектура не разберётся). Порядок:
 * SHA-256 файла = манифест → разбор весов → экзамен {@link ModelChecks} на эталонных кадрах из APK → установка
 * в filesDir/models с записью контрольной суммы. Откат «↩ Встроенные» удаляет все загруженные сети.
 */
final class ModelUpdates {
    static final String DIR = "helper_models";
    private static final String PREFS = "helper_models";
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    interface Listener { void done(boolean ok, String message); }

    private ModelUpdates() {}

    static boolean isRunning() { return RUNNING.get(); }

    static File dir(Context c) { return new File(c.getApplicationContext().getFilesDir(), "models"); }

    /** Вызывается при старте приложения: сети читают установленные копии отсюда. */
    static void init(Context c) { CnnOps.setModelOverrideDir(dir(c)); }

    /** «Сети: встроенные» или «сеть экранов v2 · …» — только реально действующие копии. */
    static String status(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, 0);
        StringBuilder b = new StringBuilder();
        for (String m : ModelChecks.MODELS) {
            if (CnnOps.overrideModel(m) == null) continue;
            b.append(b.length() == 0 ? "" : " · ").append(ModelChecks.title(m)).append(" v").append(p.getInt(m, 0));
        }
        return b.length() == 0 ? "Сети: встроенные" : "Сети: " + b;
    }

    static boolean hasUpdates(Context c) {
        for (String m : ModelChecks.MODELS) if (CnnOps.overrideModel(m) != null) return true;
        return false;
    }

    /** Вернуть встроенные веса всех сетей. */
    static void rollback(Context c) {
        for (String m : ModelChecks.MODELS) CnnOps.rejectOverride(m);
        c.getSharedPreferences(PREFS, 0).edit().clear().commit();
        dropCaches();
        try { ProfileDb.get(c).addChange("Сети: возвращены встроенные"); } catch (RuntimeException ignored) { }
    }

    static boolean fetch(final Context context, final Listener listener) {
        if (!RUNNING.compareAndSet(false, true)) return false;
        final Context app = context.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        Thread t = new Thread(() -> {
            boolean ok = false; String message;
            try { message = fetchBlocking(app); ok = true; }
            catch (Throwable e) { message = "Сети не загружены: " + e.getMessage(); }
            finally { RUNNING.set(false); }
            final boolean fOk = ok; final String fMsg = message;
            main.post(() -> listener.done(fOk, fMsg));
        }, "helper-models-fetch");
        t.start();
        return true;
    }

    private static final class Candidate { String file, sha256, ref, note; int version; }

    private static String fetchBlocking(Context c) throws Exception {
        String token = ProfileUploader.token(c);
        if (token.isEmpty()) throw new Exception("нет токена GitHub (настройки отправки)");
        ProfileUploader.checkPrivate(token);
        SharedPreferences prefs = c.getSharedPreferences(PREFS, 0);
        Map<String, Candidate> best = new HashMap<>();
        List<String> notes = new ArrayList<>();
        int seen = 0;
        for (String ref : RemoteScripts.REFS) {
            ProfileUploader.Response r = ProfileUploader.call("GET", api(DIR + "/manifest.json", ref), token, null);
            if (r.code == 404) continue;
            if (r.code != 200) throw new Exception("манифест сетей: HTTP " + r.code);
            seen++;
            JSONObject meta = new JSONObject(r.body);
            byte[] data = android.util.Base64.decode(meta.optString("content", ""), android.util.Base64.DEFAULT);
            if (!meta.optString("sha", "").equals(HelperScript.gitBlobSha(data))) throw new Exception("манифест сетей повреждён");
            JSONObject man = new JSONObject(new String(data, java.nio.charset.StandardCharsets.UTF_8));
            if (man.optInt("schema", -1) != 1) { notes.add("манифест: схема " + man.opt("schema") + " — нужен новый APK"); continue; }
            JSONArray models = man.optJSONArray("models");
            if (models == null) continue;
            for (int i = 0; i < models.length() && i < 10; i++) {
                JSONObject m = models.optJSONObject(i);
                if (m == null) continue;
                Candidate k = new Candidate();
                k.file = m.optString("file"); k.sha256 = m.optString("sha256").toLowerCase(java.util.Locale.ROOT);
                k.version = m.optInt("version", 0); k.ref = ref; k.note = m.optString("note", "");
                if (!ModelChecks.known(k.file)) { notes.add(k.file + ": неизвестная сеть"); continue; }
                if (!k.sha256.matches("[0-9a-f]{64}") || k.version < 1) { notes.add(k.file + ": нет sha256/version"); continue; }
                Candidate had = best.get(k.file);
                if (had == null || k.version > had.version) best.put(k.file, k);
            }
        }
        if (seen == 0) return "В GitHub пока нет обновлённых сетей. " + status(c);
        Map<String, Bitmap> frames = null;
        int installed = 0;
        try {
            for (String model : ModelChecks.MODELS) {
                Candidate k = best.get(model);
                if (k == null) continue;
                int current = CnnOps.overrideModel(model) == null ? 0 : prefs.getInt(model, 0);
                if (k.version <= current) { notes.add(ModelChecks.title(model) + " v" + current + " — уже новейшая"); continue; }
                byte[] raw = download(api(DIR + "/" + model, k.ref), token, CnnOps.maxModelBytes());
                if (!CnnOps.sha256Hex(raw).equals(k.sha256)) { notes.add(ModelChecks.title(model) + ": контрольная сумма не совпала — отклонена"); continue; }
                if (frames == null) frames = loadFrames(c);
                String fail = ModelChecks.check(model, raw, frames);
                if (fail != null) { notes.add(ModelChecks.title(model) + " v" + k.version + " не сдала проверку (" + fail + ") — оставлена прежняя"); continue; }
                save(c, model, raw, k.sha256);
                prefs.edit().putInt(model, k.version).commit();
                installed++;
                notes.add("✓ " + ModelChecks.title(model) + " v" + k.version + (k.note.isEmpty() ? "" : " — " + k.note));
                try { ProfileDb.get(c).addChange("Сети: установлена " + model + " v" + k.version + " (" + k.sha256.substring(0, 12) + ")"); } catch (RuntimeException ignored) { }
            }
        } finally {
            if (frames != null) for (Bitmap b : frames.values()) b.recycle();
        }
        if (installed > 0) dropCaches();
        return (notes.isEmpty() ? "Новых сетей нет" : android.text.TextUtils.join("; ", notes)) + ". " + status(c);
    }

    private static String api(String path, String ref) {
        return "https://api.github.com/repos/" + ProfileUploader.REPO + "/contents/" + path + "?ref=" + ref;
    }

    /** Сырой файл через contents API (до 100 МБ у GitHub; лимит модели 4 МБ). Без перенаправлений. */
    private static byte[] download(String url, String token, int max) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(20000); conn.setReadTimeout(60000);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Accept", "application/vnd.github.raw");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            conn.setRequestProperty("User-Agent", "last-asylum-helper");
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("скачивание сети: HTTP " + code);
            try (InputStream in = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] b = new byte[16384]; int n;
                while ((n = in.read(b)) != -1) { out.write(b, 0, n); if (out.size() > max) throw new Exception("сеть больше " + (max >> 20) + " МБ"); }
                return out.toByteArray();
            }
        } finally { conn.disconnect(); }
    }

    private static Map<String, Bitmap> loadFrames(Context c) throws Exception {
        Map<String, Bitmap> out = new HashMap<>();
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.ARGB_8888; o.inScaled = false;
        for (String[] k : ModelChecks.CASES) {
            if (out.containsKey(k[0])) continue;
            try (InputStream in = c.getAssets().open(ModelChecks.ASSET_DIR + "/" + k[0])) {
                Bitmap b = BitmapFactory.decodeStream(in, null, o);
                if (b == null) throw new Exception("эталонный кадр " + k[0] + " не читается");
                out.put(k[0], b);
            }
        }
        return out;
    }

    private static void save(Context c, String model, byte[] raw, String sha) throws Exception {
        File d = dir(c);
        if (!d.isDirectory() && !d.mkdirs()) throw new Exception("нет папки для сетей");
        File tmp = new File(d, model + ".tmp"), shaTmp = new File(d, model + ".sha256.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(raw); out.getFD().sync(); }
        try (FileOutputStream out = new FileOutputStream(shaTmp)) { out.write(sha.getBytes(java.nio.charset.StandardCharsets.US_ASCII)); out.getFD().sync(); }
        // The checksum is written last: until both are in place the old copy (or the built-in model) stays active.
        new File(d, model + ".sha256").delete();
        if (!tmp.renameTo(new File(d, model)) || !shaTmp.renameTo(new File(d, model + ".sha256"))) {
            tmp.delete(); shaTmp.delete(); CnnOps.rejectOverride(model);
            throw new Exception("не удалось сохранить сеть");
        }
        if (CnnOps.overrideModel(model) == null) { CnnOps.rejectOverride(model); throw new Exception("сохранённая сеть не читается"); }
    }

    private static void dropCaches() {
        SceneUiCnn.dropCache();
        HeroIdCnn.dropCache();
        RuTextOcrCnn.dropCache();
    }
}
