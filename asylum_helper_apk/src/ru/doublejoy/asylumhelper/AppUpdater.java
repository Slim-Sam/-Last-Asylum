package ru.doublejoy.asylumhelper;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Встроенное самообновление APK Помощника из закрытого репозитория Slim-Sam/-Last-Asylum:
 * 1) проверяет приватность репозитория и свежий релиз helper-vX.Y.Z через встроенный токен;
 * 2) скачивает APK по API ассета (корректно обрабатывая 302-редирект на CDN без утечки заголовка Authorization);
 * 3) сверяет размер, ZIP-сигнатуру, SHA-256 (digest релиза), packageName и повышение versionCode;
 * 4) передаёт проверенный APK в системный PackageInstaller для обновления поверх текущей версии с сохранением данных.
 */
public final class AppUpdater {
    private static final String API_BASE = "https://api.github.com";
    private static final String TAG_PREFIX = "helper-v";
    private static final int MAX_APK_BYTES = 32 * 1024 * 1024;
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static volatile boolean awaitingInstallPermission;

    public interface Listener {
        void onStatus(String message, boolean busy, boolean error);
    }

    private AppUpdater() {}

    public static boolean isRunning() {
        return RUNNING.get();
    }

    /** Автоматически продолжает скачивание и установку после возврата из экрана разрешения установки APK. */
    public static void resumeIfPermitted(Context context) {
        if (!awaitingInstallPermission || context == null) return;
        if (Build.VERSION.SDK_INT >= 26 && !context.getPackageManager().canRequestPackageInstalls()) {
            return;
        }
        awaitingInstallPermission = false;
        start(context, null);
    }

    public static boolean start(Context context, final Listener listener) {
        if (context == null) return false;
        if (!RUNNING.compareAndSet(false, true)) {
            Toast.makeText(context.getApplicationContext(), "Проверка обновления уже выполняется…", Toast.LENGTH_SHORT).show();
            return false;
        }
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final Handler main = new Handler(Looper.getMainLooper());
        emit(main, listener, "⏳ Проверяю наличие новой версии…", true, false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    runUpdateFlow(app, main, listener);
                } catch (Throwable e) {
                    final String msg = "Обновление не выполнено: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                    emit(main, listener, msg, false, true);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(app, msg, Toast.LENGTH_LONG).show();
                        }
                    });
                } finally {
                    RUNNING.set(false);
                }
            }
        }, "helper-self-update").start();
        return true;
    }

    static void notifyUi(final String text, final boolean busy, final boolean error) {
        Handler main = new Handler(Looper.getMainLooper());
        main.post(new Runnable() {
            @Override
            public void run() {
                MainActivity a = MainActivity.get();
                if (a != null) {
                    a.notifyUpdateStatus(text, busy, error);
                }
            }
        });
    }

    private static void emit(Handler main, final Listener listener, final String text, final boolean busy, final boolean error) {
        main.post(new Runnable() {
            @Override
            public void run() {
                MainActivity a = MainActivity.get();
                if (a != null) {
                    a.notifyUpdateStatus(text, busy, error);
                }
                if (listener != null) {
                    listener.onStatus(text, busy, error);
                }
            }
        });
    }

    private static final class ReleaseCandidate {
        final String version;
        final int[] semver;
        final String assetName;
        final String assetApiUrl;
        final int sizeBytes;
        final String sha256Hex;

        ReleaseCandidate(String version, int[] semver, String assetName, String assetApiUrl, int sizeBytes, String sha256Hex) {
            this.version = version;
            this.semver = semver;
            this.assetName = assetName;
            this.assetApiUrl = assetApiUrl;
            this.sizeBytes = sizeBytes;
            this.sha256Hex = sha256Hex;
        }
    }

    private static void runUpdateFlow(final Context app, final Handler main, final Listener listener) throws Exception {
        String token = ProfileUploader.token(app);
        if (token == null || token.isEmpty()) {
            throw new Exception("нет токена GitHub — проверь настройки отправки");
        }
        // Гарантируем, что источник обновлений — наш закрытый репозиторий
        checkPrivateRepo(token);

        PackageManager pm = app.getPackageManager();
        PackageInfo currentInfo = pm.getPackageInfo(app.getPackageName(), 0);
        String localVer = currentInfo.versionName == null ? "0.0.0" : currentInfo.versionName.trim();
        long localCode = versionCodeOf(currentInfo);
        int[] localSemver = parseSemver(localVer);

        ReleaseCandidate best = fetchLatestHelperRelease(token);
        if (best == null) {
            throw new Exception("релизы Помощника не найдены в закрытом репозитории");
        }

        if (compareSemver(best.semver, localSemver) <= 0) {
            awaitingInstallPermission = false;
            final String msg = "✓ У тебя уже последняя версия Помощника (v" + localVer + ")";
            emit(main, listener, msg, false, false);
            main.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(app, msg, Toast.LENGTH_LONG).show();
                }
            });
            return;
        }

        if (Build.VERSION.SDK_INT >= 26 && !pm.canRequestPackageInstalls()) {
            awaitingInstallPermission = true;
            final String permMsg = "Найдена v" + best.version + "! Разреши установку из Помощника один раз — обновление продолжится само.";
            emit(main, listener, permMsg, false, false);
            main.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(app, permMsg, Toast.LENGTH_LONG).show();
                    openUnknownSourcesSettings(app);
                }
            });
            return;
        }
        awaitingInstallPermission = false;
        if (best.sha256Hex == null || !best.sha256Hex.matches("[0-9a-fA-F]{64}")) {
            throw new Exception("релиз не содержит корректной контрольной суммы SHA-256 — установка отменена");
        }

        emit(main, listener, "⬇ Скачиваю v" + best.version + "…", true, false);
        byte[] apkBytes = downloadAssetBytes(best.assetApiUrl, token, best.sizeBytes, best.version, main, listener);

        if (apkBytes.length < 65536 || apkBytes.length > MAX_APK_BYTES) {
            throw new Exception("некорректный размер скачанного APK (" + apkBytes.length + " байт)");
        }
        if (best.sizeBytes > 0 && apkBytes.length != best.sizeBytes) {
            throw new Exception("размер APK не совпал с релизом (" + apkBytes.length + " != " + best.sizeBytes + ")");
        }
        if ((apkBytes[0] & 255) != 'P' || (apkBytes[1] & 255) != 'K' || (apkBytes[2] & 255) != 3 || (apkBytes[3] & 255) != 4) {
            throw new Exception("скачанный файл не является архивом APK");
        }
        String actualSha = sha256Hex(apkBytes);
        if (!best.sha256Hex.equalsIgnoreCase(actualSha)) {
            throw new Exception("контрольная сумма SHA-256 не совпала — установка отменена");
        }

        File cacheDir = app.getCacheDir();
        if (cacheDir == null) throw new Exception("кэш приложения недоступен");
        File tmpApk = new File(cacheDir, "helper_update_verified.apk");
        try {
            try (FileOutputStream fos = new FileOutputStream(tmpApk)) {
                fos.write(apkBytes);
                fos.flush();
                fos.getFD().sync();
            }
            PackageInfo archiveInfo = pm.getPackageArchiveInfo(tmpApk.getAbsolutePath(), 0);
            if (archiveInfo == null || !app.getPackageName().equals(archiveInfo.packageName)) {
                throw new Exception("пакет скачанного APK не совпадает с Помощником");
            }
            long archiveCode = versionCodeOf(archiveInfo);
            if (archiveCode <= localCode) {
                final String sameMsg = "✓ Установленная сборка уже не старше релиза v" + best.version;
                emit(main, listener, sameMsg, false, false);
                return;
            }
        } finally {
            tmpApk.delete();
        }

        emit(main, listener, "📦 Открываю установку v" + best.version + "…", true, false);
        // Journal only: a full profile (no space) must not cancel an already verified update.
        try { ProfileDb.get(app).addChange("Обновление APK: скачана и проверена версия v" + best.version + " (" + (apkBytes.length / 1024) + " КБ)"); }
        catch (RuntimeException ignored) { }
        commitPackageInstallerSession(app, apkBytes, best.assetName);
    }

    private static void checkPrivateRepo(String token) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(API_BASE + "/repos/" + ProfileUploader.REPO).openConnection();
        try {
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(30000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            conn.setRequestProperty("User-Agent", "last-asylum-helper");
            int code = conn.getResponseCode();
            if (code == 401 || code == 403 || code == 404) {
                throw new Exception("доступ к GitHub закрыт (HTTP " + code + ") — проверь токен в настройках");
            }
            if (code != 200) {
                throw new Exception("ошибка проверки репозитория (HTTP " + code + ")");
            }
            JSONObject repo = new JSONObject(readText(conn.getInputStream(), 2 * 1024 * 1024));
            if (!repo.optBoolean("private", false)) {
                throw new Exception("репозиторий не является приватным — обновление заблокировано");
            }
        } finally {
            conn.disconnect();
        }
    }

    private static ReleaseCandidate fetchLatestHelperRelease(String token) throws Exception {
        String url = API_BASE + "/repos/" + ProfileUploader.REPO + "/releases?per_page=10";
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        String jsonText;
        try {
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(30000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            conn.setRequestProperty("User-Agent", "last-asylum-helper");
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new Exception("не удалось получить список релизов (HTTP " + code + ")");
            }
            jsonText = readText(conn.getInputStream(), 2 * 1024 * 1024);
        } finally {
            conn.disconnect();
        }

        JSONArray arr = new JSONArray(jsonText);
        ReleaseCandidate best = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject rel = arr.optJSONObject(i);
            // A prerelease is a test build: never offer it as an automatic update.
            if (rel == null || rel.optBoolean("draft", false) || rel.optBoolean("prerelease", false)) continue;
            String tag = rel.optString("tag_name", "").trim();
            if (!tag.startsWith(TAG_PREFIX)) continue;
            String ver = tag.substring(TAG_PREFIX.length());
            int[] sem = parseSemverStrict(ver);
            if (sem == null) continue;
            JSONArray assets = rel.optJSONArray("assets");
            if (assets == null) continue;
            for (int j = 0; j < assets.length(); j++) {
                JSONObject a = assets.optJSONObject(j);
                if (a == null) continue;
                String name = a.optString("name", "");
                String apiUrl = a.optString("url", "");
                int size = a.optInt("size", 0);
                if (!name.toLowerCase(Locale.US).endsWith(".apk") || apiUrl.isEmpty()) continue;
                if (!apiUrl.startsWith(API_BASE + "/repos/" + ProfileUploader.REPO + "/releases/assets/")) continue;
                String digest = a.optString("digest", "");
                String sha = digest.toLowerCase(Locale.US).startsWith("sha256:") ? digest.substring(7).trim() : "";
                if (best == null || compareSemver(sem, best.semver) > 0) {
                    best = new ReleaseCandidate(ver, sem, name, apiUrl, size, sha);
                }
                break;
            }
        }
        return best;
    }

    private static byte[] downloadAssetBytes(String assetApiUrl, String token, int expectedSize,
                                             String ver, Handler main, Listener listener) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(assetApiUrl).openConnection();
        String redirectUrl = null;
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(25000);
            conn.setReadTimeout(120000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Accept", "application/octet-stream");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            conn.setRequestProperty("User-Agent", "last-asylum-helper");
            int code = conn.getResponseCode();
            if (code == 200) {
                return readBinaryWithProgress(conn.getInputStream(), expectedSize, ver, main, listener);
            }
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                redirectUrl = conn.getHeaderField("Location");
            } else {
                throw new Exception("ошибка скачивания релиза (HTTP " + code + ")");
            }
        } finally {
            conn.disconnect();
        }

        // Resolve and validate EVERY hop. Never carry the API Authorization header
        // to a CDN, even if a later redirect returns to a GitHub host.
        URL base = new URL(assetApiUrl);
        for (int hop = 0; hop < 5; hop++) {
            if (redirectUrl == null || redirectUrl.trim().isEmpty())
                throw new Exception("недопустимый адрес перенаправления при скачивании APK");
            URL next = new URL(base, redirectUrl);
            if (!isAllowedRedirect(next.toExternalForm()))
                throw new Exception("недопустимый адрес перенаправления при скачивании APK");
            HttpURLConnection cdn = (HttpURLConnection) next.openConnection();
            try {
                cdn.setInstanceFollowRedirects(false);
                cdn.setConnectTimeout(25000);
                cdn.setReadTimeout(120000);
                cdn.setRequestMethod("GET");
                cdn.setRequestProperty("User-Agent", "last-asylum-helper");
                int code = cdn.getResponseCode();
                if (code == 200) return readBinaryWithProgress(cdn.getInputStream(), expectedSize, ver, main, listener);
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    base = next;
                    redirectUrl = cdn.getHeaderField("Location");
                } else {
                    throw new Exception("ошибка загрузки файла с сервера (HTTP " + code + ")");
                }
            } finally {
                cdn.disconnect();
            }
        }
        throw new Exception("слишком много перенаправлений при скачивании APK");
    }

    private static boolean isAllowedRedirect(String url) {
        if (API_BASE.startsWith("http://127.0.0.1:") && url.startsWith("http://127.0.0.1:")) {
            return true;
        }
        if (!url.startsWith("https://")) return false;
        try {
            String host = new URL(url).getHost().toLowerCase(Locale.US);
            return host.equals("github.com") || host.endsWith(".github.com") || host.endsWith(".githubusercontent.com");
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] readBinaryWithProgress(InputStream in, int expectedSize, String ver,
                                                 Handler main, Listener listener) throws Exception {
        if (in == null) throw new Exception("пустой поток загрузки APK");
        ByteArrayOutputStream out = new ByteArrayOutputStream(expectedSize > 0 ? Math.min(expectedSize, MAX_APK_BYTES) : 1024 * 1024);
        byte[] buf = new byte[16384];
        int n;
        int total = 0;
        long lastReportMs = 0L;
        try (InputStream stream = in) {
            while ((n = stream.read(buf)) != -1) {
                total += n;
                if (total > MAX_APK_BYTES) {
                    throw new Exception("файл обновления превышает допустимый лимит 32 МБ");
                }
                out.write(buf, 0, n);
                long now = System.currentTimeMillis();
                if (now - lastReportMs >= 250L) {
                    lastReportMs = now;
                    String msg = expectedSize > 0
                        ? ("⬇ v" + ver + ": " + Math.min(100, (int) ((total * 100L) / expectedSize)) + "% (" + (total / 1024) + " КБ)")
                        : ("⬇ v" + ver + ": " + (total / 1024) + " КБ");
                    emit(main, listener, msg, true, false);
                }
            }
        }
        return out.toByteArray();
    }

    private static void commitPackageInstallerSession(Context app, byte[] apkBytes, String assetName) throws Exception {
        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        cleanupOldSessions(installer);
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(app.getPackageName());
        params.setSize(apkBytes.length);

        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = null;
        boolean committed = false;
        try {
            session = installer.openSession(sessionId);
            String entryName = (assetName != null && assetName.matches("[A-Za-z0-9._-]{1,80}")) ? assetName : "Asylum_Helper_update.apk";
            try (OutputStream out = session.openWrite(entryName, 0, apkBytes.length)) {
                out.write(apkBytes);
                session.fsync(out);
            }
            Intent cbIntent = new Intent(app, UpdateInstallReceiver.class);
            cbIntent.setPackage(app.getPackageName());
            String visibilityId = java.util.UUID.randomUUID().toString();
            // PendingIntent identity ignores extras: keep callbacks distinct even if session IDs are reused.
            cbIntent.setAction(app.getPackageName() + ".INSTALL_RESULT." + visibilityId);
            cbIntent.putExtra(UpdateInstallReceiver.VISIBILITY_ID_EXTRA, visibilityId);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) {
                flags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent pi = PendingIntent.getBroadcast(app, sessionId & 0x7fffffff, cbIntent, flags);
            session.commit(pi.getIntentSender());
            committed = true;
        } finally {
            if (session != null) {
                if (!committed) {
                    try { session.abandon(); } catch (Throwable ignored) {}
                }
                try { session.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static void cleanupOldSessions(PackageInstaller installer) {
        try {
            List<PackageInstaller.SessionInfo> list = installer.getMySessions();
            if (list == null || list.size() < 4) return;
            for (int i = 0; i < list.size() - 2; i++) {
                PackageInstaller.SessionInfo info = list.get(i);
                if (info != null) {
                    try { installer.abandonSession(info.getSessionId()); } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void openUnknownSourcesSettings(Context app) {
        ActivityHostLauncher.openInstallSettings(app);
    }

    private static final class ActivityHostLauncher {
        static void openInstallSettings(Context app) {
            MainActivity fg = MainActivity.get();
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.getPackageName()));
            try {
                if (fg != null && !fg.isFinishing() && !fg.isDestroyed()) {
                    fg.startActivity(i);
                } else {
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    app.startActivity(i);
                }
                return;
            } catch (Throwable ignored) {
            }
            try {
                Intent fallback = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                app.startActivity(fallback);
            } catch (Throwable ignored) {
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static long versionCodeOf(PackageInfo pi) {
        if (pi == null) return 0L;
        if (Build.VERSION.SDK_INT >= 28) {
            return pi.getLongVersionCode();
        }
        return pi.versionCode;
    }

    static int[] parseSemver(String v) {
        int[] strict = parseSemverStrict(v);
        return strict != null ? strict : new int[]{0, 0, 0};
    }

    static int[] parseSemverStrict(String v) {
        if (v == null) return null;
        String clean = v.trim();
        if (clean.startsWith("v") || clean.startsWith("V")) clean = clean.substring(1);
        String[] parts = clean.split("\\.");
        if (parts.length != 3) return null;
        try {
            int a = Integer.parseInt(parts[0]);
            int b = Integer.parseInt(parts[1]);
            int c = Integer.parseInt(parts[2]);
            if (a < 0 || b < 0 || c < 0) return null;
            return new int[]{a, b, c};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static int compareSemver(int[] a, int[] b) {
        for (int i = 0; i < 3; i++) {
            if (a[i] != b[i]) return a[i] > b[i] ? 1 : -1;
        }
        return 0;
    }

    private static String readText(InputStream in, int limit) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        int total = 0;
        try (InputStream s = in) {
            while ((n = s.read(buf)) != -1) {
                total += n;
                if (total > limit) throw new Exception("ответ сервера слишком большой");
                out.write(buf, 0, n);
            }
        }
        return out.toString("UTF-8");
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (int i = 0; i < digest.length; i++) {
            sb.append(String.format(Locale.US, "%02x", digest[i] & 255));
        }
        return sb.toString();
    }
}
