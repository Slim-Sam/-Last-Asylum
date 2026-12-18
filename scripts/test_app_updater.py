#!/usr/bin/env python3
"""Изолированный JVM-тест самообновления APK (AppUpdater + UpdateInstallReceiver) с локальным HTTP-сервером."""
from pathlib import Path
import subprocess
import sys
import tempfile

if len(sys.argv) != 2:
    raise SystemExit("Передайте путь к org.json jar")

repo = Path(__file__).resolve().parents[1]
jar = Path(sys.argv[1]).resolve()

STUBS = {
    "android/os/Build.java": "package android.os; public class Build { public static class VERSION { public static int SDK_INT = 34; } }\n",
    "android/os/Looper.java": "package android.os; public class Looper { public static Looper getMainLooper(){ return new Looper(); } }\n",
    "android/os/Handler.java": "package android.os; public class Handler { public Handler(Looper l){} public boolean post(Runnable r){ r.run(); return true; } }\n",
    "android/net/Uri.java": "package android.net; public class Uri { private final String s; private Uri(String s){this.s=s;} public static Uri parse(String s){return new Uri(s);} public String toString(){return s;} }\n",
    "android/provider/Settings.java": "package android.provider; public class Settings { public static final String ACTION_MANAGE_UNKNOWN_APP_SOURCES = \"android.settings.MANAGE_UNKNOWN_APP_SOURCES\"; }\n",
    "android/widget/Toast.java": "package android.widget; import android.content.Context; public class Toast { public static final int LENGTH_SHORT=0, LENGTH_LONG=1; public static java.util.List<String> LOG = new java.util.ArrayList<String>(); public static Toast makeText(Context c, String s, int d){ LOG.add(s); return new Toast(); } public void show(){} }\n",
    "android/app/Activity.java": "package android.app; import android.content.*; public class Activity extends Context { public boolean isFinishing(){return false;} public boolean isDestroyed(){return false;} public boolean hasWindowFocus(){return true;} }\n",
    "android/content/BroadcastReceiver.java": "package android.content; public abstract class BroadcastReceiver { public abstract void onReceive(Context c, Intent i); }\n",
    "android/content/IntentSender.java": "package android.content; public class IntentSender {}\n",
    "android/app/PendingIntent.java": "package android.app; import android.content.*; public class PendingIntent { public static final int FLAG_UPDATE_CURRENT=1<<27, FLAG_MUTABLE=1<<25; public Intent intent; public int flags; public static PendingIntent LAST; public static final java.util.Map<String,PendingIntent> CACHE=new java.util.HashMap<>(); public static PendingIntent getBroadcast(Context c, int code, Intent i, int f){ String key=code+':'+i.clsName+':'+i.action;PendingIntent p=CACHE.get(key);if(p==null){p=new PendingIntent();CACHE.put(key,p);} p.intent = i; p.flags = f; LAST = p; return p; } public IntentSender getIntentSender(){ return new IntentSender(); } }\n",
    "android/content/Intent.java": """package android.content;
import android.net.Uri;
import java.util.*;
public class Intent {
    public static final int FLAG_ACTIVITY_NEW_TASK = 1<<28;
    public static final String EXTRA_INTENT = "android.intent.extra.INTENT";
    public String action, pkg, clsName; public Uri data; public int flags;
    public final Map<String, Object> extras = new HashMap<String, Object>();
    public Intent() {}
    public Intent(String a, Uri u) { action = a; data = u; }
    public Intent(String a) { action = a; }
    public Intent(Context c, Class<?> cls) { clsName = cls.getName(); }
    public Intent setPackage(String p) { pkg = p; return this; }
    public Intent setAction(String a) { action = a; return this; }
    public Intent addFlags(int f) { flags |= f; return this; }
    public Intent putExtra(String k, String v) { extras.put(k,v); return this; }
    public int getIntExtra(String k, int d) { return extras.containsKey(k) ? ((Integer)extras.get(k)).intValue() : d; }
    public String getStringExtra(String k) { return (String) extras.get(k); }
    @SuppressWarnings("unchecked")
    public <T> T getParcelableExtra(String k) { return (T) extras.get(k); }
}
""",
    "android/content/pm/PackageInfo.java": "package android.content.pm; public class PackageInfo { public String packageName; public String versionName; public int versionCode; public long longCode; public long getLongVersionCode(){ return longCode > 0 ? longCode : versionCode; } }\n",
    "android/content/pm/PackageInstaller.java": """package android.content.pm;
import android.content.IntentSender;
import java.io.*;
import java.util.*;
public class PackageInstaller {
    public static final String EXTRA_STATUS = "status", EXTRA_STATUS_MESSAGE = "msg", EXTRA_SESSION_ID = "session";
    public static final int STATUS_PENDING_USER_ACTION = -1, STATUS_SUCCESS = 0, STATUS_FAILURE = 1, STATUS_FAILURE_ABORTED = 3;
    public byte[] committedBytes;
    public String committedName;
    public int commitCount = 0;
    public static class SessionParams {
        public static final int MODE_FULL_INSTALL = 1;
        public SessionParams(int mode) {}
        public void setAppPackageName(String p) {}
        public void setSize(long s) {}
    }
    public static class SessionInfo { public int getSessionId(){ return 1; } }
    public List<SessionInfo> getMySessions() { return Collections.emptyList(); }
    public void abandonSession(int id) {}
    public int createSession(SessionParams p) { return 42; }
    public Session openSession(int id) { return new Session(this); }
    public static class Session {
        private final PackageInstaller owner;
        private final ByteArrayOutputStream bos = new ByteArrayOutputStream();
        private String entry;
        public Session(PackageInstaller o) { owner = o; }
        public OutputStream openWrite(String name, long off, long len) { entry = name; return bos; }
        public void fsync(OutputStream out) {}
        public void commit(IntentSender sender) { owner.committedBytes = bos.toByteArray(); owner.committedName = entry; owner.commitCount++; }
        public void abandon() {}
        public void close() {}
    }
}
""",
    "android/content/pm/PackageManager.java": """package android.content.pm;
public class PackageManager {
    public boolean allowInstalls = true;
    public String installedVersionName = "1.0.27";
    public long installedVersionCode = 27L;
    public String archivePackage = "ru.doublejoy.asylumhelper";
    public long archiveVersionCode = 28L;
    public final PackageInstaller installer = new PackageInstaller();
    public boolean canRequestPackageInstalls() { return allowInstalls; }
    public PackageInstaller getPackageInstaller() { return installer; }
    public PackageInfo getPackageInfo(String pkg, int flags) {
        PackageInfo p = new PackageInfo();
        p.packageName = pkg; p.versionName = installedVersionName; p.longCode = installedVersionCode; p.versionCode = (int)installedVersionCode;
        return p;
    }
    public PackageInfo getPackageArchiveInfo(String path, int flags) {
        PackageInfo p = new PackageInfo();
        p.packageName = archivePackage; p.longCode = archiveVersionCode; p.versionCode = (int)archiveVersionCode;
        return p;
    }
}
""",
    "android/content/Context.java": """package android.content;
import android.content.pm.PackageManager;
import java.io.File;
import java.util.*;
public class Context {
    public final PackageManager pm = new PackageManager();
    public final List<Intent> started = new ArrayList<Intent>();
    public boolean failStart;
    public File cacheDir;
    public Context getApplicationContext() { return this; }
    public String getPackageName() { return "ru.doublejoy.asylumhelper"; }
    public PackageManager getPackageManager() { return pm; }
    public File getCacheDir() { return cacheDir; }
    public void startActivity(Intent i) { if(failStart)throw new RuntimeException("fake start failure");started.add(i); }
}
""",
    "ru/doublejoy/asylumhelper/ProfileUploader.java": """package ru.doublejoy.asylumhelper;
import android.content.Context;
public class ProfileUploader {
    static final String REPO = "Slim-Sam/-Last-Asylum";
    static String token(Context c) { return "secret-gh-token"; }
}
""",
    "ru/doublejoy/asylumhelper/ProfileDb.java": """package ru.doublejoy.asylumhelper;
import android.content.Context;
import java.util.*;
public class ProfileDb {
    public static final List<String> CHANGES = new ArrayList<String>();
    private static final ProfileDb INST = new ProfileDb();
    public static ProfileDb get(Context c) { return INST; }
    public void addChange(String s) { CHANGES.add(s); }
}
""",
    "ru/doublejoy/asylumhelper/MainActivity.java": """package ru.doublejoy.asylumhelper;
import android.app.Activity;
public class MainActivity extends Activity {
    public static MainActivity get() { return null; }
    public void notifyUpdateStatus(String t, boolean b, boolean e) {}
}
""",
    "ru/doublejoy/asylumhelper/OverlayService.java": """package ru.doublejoy.asylumhelper;
public class OverlayService {
    public static boolean hidden,reject;static final java.util.Set<String> owners=new java.util.HashSet<>();
    public static int hideInstallVisibility(String id) { if(id==null||reject)return 0;if(!owners.add(id))return 2;hidden=true;return 1; }
    public static void releaseInstallVisibility(String id) { owners.remove(id);hidden=!owners.isEmpty(); }
}
""",
    "ru/doublejoy/asylumhelper/AppUpdaterTest.java": """package ru.doublejoy.asylumhelper;
import android.app.PendingIntent;
import android.content.*;
import android.content.pm.PackageInstaller;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class AppUpdaterTest {
    static volatile String tag = "helper-v1.0.27";
    static volatile boolean repoPrivate = true;
    static volatile boolean prerelease = false;
    static volatile String digestOverride = null;
    static volatile boolean leakedAuthToCdn = false;
    static volatile String redirectMode = "none";
    static volatile boolean reachedUnapproved = false;

    static String sha256(byte[] b) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : d) sb.append(String.format(Locale.US, "%02x", x & 255));
        return sb.toString();
    }

    static void runSync(Context ctx, List<String> statuses) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        boolean ok = AppUpdater.start(ctx, new AppUpdater.Listener() {
            public void onStatus(String m, boolean busy, boolean err) {
                statuses.add(m);
                if (!busy || m.startsWith("📦")) done.countDown();
            }
        });
        if (!ok) throw new AssertionError("AppUpdater.start returned false");
        if (!done.await(10, TimeUnit.SECONDS)) throw new AssertionError("Timed out: " + statuses);
        while (AppUpdater.isRunning()) Thread.sleep(10);
    }

    public static void main(String[] args) throws Exception {
        final byte[] fakeApk = new byte[80000];
        fakeApk[0] = 'P'; fakeApk[1] = 'K'; fakeApk[2] = 3; fakeApk[3] = 4;
        for (int i = 4; i < fakeApk.length; i++) fakeApk[i] = (byte) ((i * 31 + 7) & 0xff);
        final String validSha = sha256(fakeApk);

        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 19149), 0);
        srv.createContext("/repos/Slim-Sam/-Last-Asylum", ex -> {
            String path = ex.getRequestURI().getPath();
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (!"Bearer secret-gh-token".equals(auth)) { ex.sendResponseHeaders(401, -1); ex.close(); return; }
            if (path.equals("/repos/Slim-Sam/-Last-Asylum")) {
                byte[] b = ("{\\"private\\":" + repoPrivate + "}").getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close(); return;
            }
            if (path.equals("/repos/Slim-Sam/-Last-Asylum/releases")) {
                String dg = digestOverride != null ? digestOverride : ("sha256:" + validSha);
                String j = "[{\\"tag_name\\":\\"" + tag + "\\",\\"draft\\":false,\\"prerelease\\":" + prerelease + ",\\"assets\\":[{\\"name\\":\\"Asylum_Helper_1.0.28.apk\\",\\"size\\":" + fakeApk.length + ",\\"digest\\":\\"" + dg + "\\",\\"url\\":\\"http://127.0.0.1:19149/repos/Slim-Sam/-Last-Asylum/releases/assets/999\\"}]}]";
                byte[] b = j.getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close(); return;
            }
            if (path.equals("/repos/Slim-Sam/-Last-Asylum/releases/assets/999")) {
                if (!"application/octet-stream".equals(ex.getRequestHeaders().getFirst("Accept"))) {
                    ex.sendResponseHeaders(406, -1); ex.close(); return;
                }
                ex.getResponseHeaders().add("Location", "http://127.0.0.1:19149/cdn/Asylum_Helper_1.0.28.apk");
                ex.sendResponseHeaders(302, -1); ex.close(); return;
            }
            ex.sendResponseHeaders(404, -1); ex.close();
        });
        srv.createContext("/cdn/Asylum_Helper_1.0.28.apk", ex -> {
            if (!redirectMode.equals("none")) {
                String target = redirectMode.equals("unapproved") ? "http://localhost:19149/unapproved"
                    : redirectMode.equals("loop") ? "/cdn/Asylum_Helper_1.0.28.apk" : "/cdn/next";
                ex.getResponseHeaders().add("Location",target); ex.sendResponseHeaders(302,-1);ex.close();return;
            }
            if (ex.getRequestHeaders().getFirst("Authorization") != null) {
                leakedAuthToCdn = true;
                ex.sendResponseHeaders(400, -1); ex.close(); return;
            }
            ex.sendResponseHeaders(200, fakeApk.length);
            ex.getResponseBody().write(fakeApk);
            ex.close();
        });
        srv.createContext("/unapproved", ex -> {reachedUnapproved=true;ex.sendResponseHeaders(200,fakeApk.length);ex.getResponseBody().write(fakeApk);ex.close();});
        srv.createContext("/cdn/next", ex -> {
            if(ex.getRequestHeaders().getFirst("Authorization")!=null) leakedAuthToCdn=true;
            ex.sendResponseHeaders(200,fakeApk.length);ex.getResponseBody().write(fakeApk);ex.close();
        });
        srv.start();
        try {
            Context ctx = new Context();
            ctx.cacheDir = new File(args[0]);

            // 1) Already up to date (1.0.27 == helper-v1.0.27)
            List<String> st = new ArrayList<String>();
            runSync(ctx, st);
            if (ctx.pm.installer.commitCount != 0 || !st.get(st.size() - 1).contains("последняя версия"))
                throw new AssertionError("Expected up-to-date, got: " + st);

            // 1b) A newer PRERELEASE is a test build and is never offered.
            tag = "helper-v1.0.28"; prerelease = true;
            st.clear();
            runSync(ctx, st);
            if (ctx.pm.installer.commitCount != 0 || !ctx.started.isEmpty() || !st.get(st.size() - 1).contains("не найдены"))
                throw new AssertionError("Prerelease must be skipped, got: " + st);
            prerelease = false;

            // 2) Newer release available (1.0.28), but install permission not granted yet -> opens Settings, then auto-resumes!
            tag = "helper-v1.0.28";
            ctx.pm.allowInstalls = false;
            st.clear();
            runSync(ctx, st);
            if (ctx.started.size() != 1 || !"android.settings.MANAGE_UNKNOWN_APP_SOURCES".equals(ctx.started.get(0).action))
                throw new AssertionError("Expected unknown sources settings intent");

            // 3) Bad SHA-256 digest -> rejected before PackageInstaller.commit!
            ctx.pm.allowInstalls = true;
            digestOverride = "sha256:0000000000000000000000000000000000000000000000000000000000000000";
            st.clear();
            runSync(ctx, st);
            if (ctx.pm.installer.commitCount != 0 || !st.get(st.size() - 1).contains("SHA-256"))
                throw new AssertionError("Expected SHA-256 rejection, got: " + st);

            // 4) Non-private repo -> blocked!
            digestOverride = null;
            repoPrivate = false;
            st.clear();
            runSync(ctx, st);
            if (ctx.pm.installer.commitCount != 0 || !st.get(st.size() - 1).contains("приватным"))
                throw new AssertionError("Expected private repo guard, got: " + st);

            // Every redirect must be checked, not only the first CDN hop.
            repoPrivate=true;redirectMode="unapproved";st.clear();runSync(ctx,st);
            if(reachedUnapproved || ctx.pm.installer.commitCount!=0)throw new AssertionError("Unapproved subsequent redirect followed: "+st);
            redirectMode="loop";st.clear();runSync(ctx,st);
            if(ctx.pm.installer.commitCount!=0 || !st.get(st.size()-1).contains("перенаправ"))throw new AssertionError("redirect loop not safely bounded: "+st);
            redirectMode="none";
            for(String bad:new String[]{"", "sha256:bad", "sha1:123"}) {
                digestOverride=bad;st.clear();runSync(ctx,st);
                if(ctx.pm.installer.commitCount!=0 || !st.get(st.size()-1).contains("SHA-256"))throw new AssertionError("missing/malformed digest accepted: "+bad+" "+st);
            }
            digestOverride=null;
            // 5) Full happy path: 302 redirect WITHOUT leaking Authorization -> SHA-256 verified -> PackageInstaller committed -> Receiver launches system confirm dialog!
            // A relative second hop on an allowed CDN is supported.
            redirectMode="allowed";
            repoPrivate = true;
            st.clear();
            runSync(ctx, st);
            if (leakedAuthToCdn) throw new AssertionError("Authorization header leaked to CDN!");
            if (ctx.pm.installer.commitCount != 1 || !Arrays.equals(fakeApk, ctx.pm.installer.committedBytes))
                throw new AssertionError("APK was not committed to PackageInstaller");
            if (PendingIntent.LAST == null || (PendingIntent.LAST.flags & PendingIntent.FLAG_MUTABLE) == 0
                || !"ru.doublejoy.asylumhelper.UpdateInstallReceiver".equals(PendingIntent.LAST.intent.clsName))
                throw new AssertionError("PendingIntent must be explicit + FLAG_MUTABLE on Android 14");

            if(PendingIntent.LAST.intent.getStringExtra(UpdateInstallReceiver.VISIBILITY_ID_EXTRA)==null)
                throw new AssertionError("installer callback missing unique visibility id");
            PendingIntent firstPi=PendingIntent.LAST;String firstId=firstPi.intent.getStringExtra(UpdateInstallReceiver.VISIBILITY_ID_EXTRA);
            st.clear();runSync(ctx,st);PendingIntent secondPi=PendingIntent.LAST;
            if(firstPi==secondPi||!firstId.equals(firstPi.intent.getStringExtra(UpdateInstallReceiver.VISIBILITY_ID_EXTRA)))
                throw new AssertionError("reused installer session id overwrites earlier callback identity");

            Intent cb = new Intent();
            cb.extras.put(UpdateInstallReceiver.VISIBILITY_ID_EXTRA,"happy");
            cb.extras.put(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION);
            cb.extras.put(Intent.EXTRA_INTENT, new Intent("android.content.pm.action.CONFIRM_INSTALL"));
            int before = ctx.started.size();
            new UpdateInstallReceiver().onReceive(ctx, cb);
            if (ctx.started.size() != before + 1 || !"android.content.pm.action.CONFIRM_INSTALL".equals(ctx.started.get(before).action))
                throw new AssertionError("UpdateInstallReceiver did not launch system confirm dialog");

            cb.extras.put(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_SUCCESS);new UpdateInstallReceiver().onReceive(ctx,cb);
            Intent pending1=new Intent(),pending2=new Intent(),finished1=new Intent();
            pending1.extras.put(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_PENDING_USER_ACTION);
            pending2.extras.put(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_PENDING_USER_ACTION);
            pending1.extras.put(UpdateInstallReceiver.VISIBILITY_ID_EXTRA, "first");pending2.extras.put(UpdateInstallReceiver.VISIBILITY_ID_EXTRA, "second");finished1.extras.put(UpdateInstallReceiver.VISIBILITY_ID_EXTRA, "first");
            pending1.extras.put(Intent.EXTRA_INTENT,new Intent("confirm"));pending2.extras.put(Intent.EXTRA_INTENT,new Intent("confirm"));
            finished1.extras.put(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE_ABORTED);
            UpdateInstallReceiver receiver=new UpdateInstallReceiver();receiver.onReceive(ctx,pending1);int afterFirst=ctx.started.size();receiver.onReceive(ctx,pending1);if(ctx.started.size()!=afterFirst)throw new AssertionError("duplicate pending reopened installer");receiver.onReceive(ctx,pending2);receiver.onReceive(ctx,finished1);
            OverlayService.reject=true;receiver.onReceive(ctx,pending2);OverlayService.reject=false;
            if(!OverlayService.hidden||!OverlayService.owners.contains("request:second"))throw new AssertionError("refused duplicate must not release previously acquired installer owner");
            if(!OverlayService.hidden)throw new AssertionError("old installer result restored newer installer visibility");
            Intent finished2=new Intent();finished2.extras.put(UpdateInstallReceiver.VISIBILITY_ID_EXTRA,"second");finished2.extras.put(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE_ABORTED);receiver.onReceive(ctx,finished2);
            if(OverlayService.hidden)throw new AssertionError("last installer result did not release its visibility");
            Intent legacy=new Intent();legacy.extras.put(PackageInstaller.EXTRA_SESSION_ID,42);legacy.extras.put(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_PENDING_USER_ACTION);legacy.extras.put(Intent.EXTRA_INTENT,new Intent("confirm"));receiver.onReceive(ctx,legacy);
            if(!OverlayService.hidden)throw new AssertionError("older session-id-only callback cannot hide");legacy.extras.put(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_SUCCESS);receiver.onReceive(ctx,legacy);
            if(OverlayService.hidden)throw new AssertionError("older session-id-only callback cannot release");
            Intent unknown=new Intent();unknown.extras.put(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_PENDING_USER_ACTION);unknown.extras.put(Intent.EXTRA_INTENT,new Intent("confirm"));int beforeUnknown=ctx.started.size();receiver.onReceive(ctx,unknown);
            if(ctx.started.size()!=beforeUnknown||OverlayService.hidden)throw new AssertionError("unknown installer identity must fail closed");
            receiver.onReceive(ctx,pending2);ctx.failStart=true;receiver.onReceive(ctx,pending1);ctx.failStart=false;
            if(!OverlayService.hidden||!OverlayService.owners.contains("request:second")||OverlayService.owners.contains("request:first"))throw new AssertionError("failed launch must release only its own visibility");receiver.onReceive(ctx,finished2);
            OverlayService.reject=true;beforeUnknown=ctx.started.size();receiver.onReceive(ctx,pending1);OverlayService.reject=false;
            if(ctx.started.size()!=beforeUnknown||OverlayService.hidden)throw new AssertionError("hide refusal must not open installer");

            System.out.println("OK AppUpdater: up-to-date, permission gate, bounded allowlisted redirects, CDN auth-strip, mandatory SHA-256 & privacy guards, Android 14 PackageInstaller commit & receiver (JVM)");
        } finally {
            srv.stop(0);
        }
    }
}
""",
}

with tempfile.TemporaryDirectory(prefix="helper-updater-test-") as tmp:
    root = Path(tmp)
    src = root / "src"
    cls = root / "classes"
    cache = root / "cache"
    cls.mkdir()
    cache.mkdir()
    for rel, content in STUBS.items():
        p = src / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(content, encoding="utf-8")

    updater_src = (repo / "asylum_helper_apk/src/ru/doublejoy/asylumhelper/AppUpdater.java").read_text(encoding="utf-8")
    assert 'API_BASE = "https://api.github.com"' in updater_src
    (src / "ru/doublejoy/asylumhelper/AppUpdater.java").write_text(
        updater_src.replace("https://api.github.com", "http://127.0.0.1:19149"),
        encoding="utf-8",
    )
    recv_src = (repo / "asylum_helper_apk/src/ru/doublejoy/asylumhelper/UpdateInstallReceiver.java").read_text(encoding="utf-8")
    (src / "ru/doublejoy/asylumhelper/UpdateInstallReceiver.java").write_text(recv_src, encoding="utf-8")

    java_files = sorted(str(p) for p in src.rglob("*.java"))
    subprocess.run(
        ["javac", "-encoding", "UTF-8", "-source", "8", "-target", "8", "-cp", str(jar), "-d", str(cls), *java_files],
        check=True,
    )
    subprocess.run(["java", "-cp", f"{cls}:{jar}", "ru.doublejoy.asylumhelper.AppUpdaterTest", str(cache)], check=True)
