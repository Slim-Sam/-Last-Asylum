#!/usr/bin/env python3
"""JVM-тест CrashDiagnostics: запись last_crash.json при непойманном исключении и чтение ApplicationExitInfo."""
from pathlib import Path
import subprocess
import sys
import tempfile

if len(sys.argv) != 2:
    raise SystemExit("Передайте путь к org.json jar")

repo = Path(__file__).resolve().parents[1]
jar = Path(sys.argv[1]).resolve()

with tempfile.TemporaryDirectory(prefix="helper-crash-diag-") as tmp:
    root = Path(tmp)
    src = root / "src"
    cls = root / "classes"
    cls.mkdir()
    stubs = {
        "android/app/ActivityManager.java": """package android.app;
import java.util.*;
public class ActivityManager {
    public static class FakeExit {
        public int getPid() { return 4321; }
        public int getReason() { return 5; }
        public int getStatus() { return 11; }
        public int getImportance() { return 125; }
        public long getPss() { return 184320L; }
        public long getRss() { return 245760L; }
        public long getTimestamp() { return 1765049000000L; }
        public String getDescription() { return "signal 11 (SIGSEGV)"; }
    }
    public List<Object> getHistoricalProcessExitReasons(String pkg, int pid, int max) {
        return Collections.<Object>singletonList(new FakeExit());
    }
}
""",
        "android/content/Context.java": """package android.content;
import java.io.File;
import java.util.*;
public class Context {
    public static final String ACTIVITY_SERVICE = "activity";
    private final File filesDir;
    private final Map<String, Long> longs = new HashMap<String, Long>();
    private final Map<String, String> strings = new HashMap<String, String>();
    public Context(File dir) { this.filesDir = dir; }
    public Context getApplicationContext() { return this; }
    public File getFilesDir() { return filesDir; }
    public String getPackageName() { return "ru.doublejoy.asylumhelper"; }
    public Object getSystemService(String s) { return new android.app.ActivityManager(); }
    public SharedPreferences getSharedPreferences(String k, int m) {
        return new SharedPreferences() {
            public long getLong(String key, long d) { return longs.containsKey(key) ? longs.get(key) : d; }
            public String getString(String key, String d) { return strings.containsKey(k+key) ? strings.get(k+key) : d; }
            public Editor edit() {
                return new Editor() {
                    public Editor putLong(String key, long v) { longs.put(key, v); return this; }
                    public Editor putString(String key, String v) { strings.put(k+key, v); return this; }
                    public void apply() {}
                };
            }
        };
    }
}
""",
        "android/content/SharedPreferences.java": """package android.content;
public interface SharedPreferences {
    long getLong(String k, long d);
    String getString(String k, String d);
    Editor edit();
    interface Editor { Editor putLong(String k, long v); Editor putString(String k, String v); void apply(); }
}
""",
        "android/os/SystemClock.java": "package android.os; public class SystemClock { public static long elapsedRealtime(){return System.nanoTime()/1000000L;} }",
        "android/os/Build.java": """package android.os;
public class Build { public static class VERSION { public static int SDK_INT = 34; } }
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
        "ru/doublejoy/asylumhelper/CrashDiagTest.java": """package ru.doublejoy.asylumhelper;
import android.content.Context;
import java.io.File;
import org.json.*;
public class CrashDiagTest {
    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        Context ctx = new Context(dir);
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread t, Throwable e) {}
        });
        CrashDiagnostics.install(ctx);
        Thread.getDefaultUncaughtExceptionHandler().uncaughtException(
            new Thread("helper-cnn-worker"), new IllegalStateException("synthetic boom")
        );
        for (int i=0;i<125;i++) VideoDiagnostics.event(ctx,"session","frame",Integer.toString(i));
        JSONObject j = CrashDiagnostics.readJson(ctx);
        JSONArray video = j.getJSONArray("video_recording");
        if (video.length()!=120 || !"5".equals(video.getJSONObject(0).getString("detail"))
            || !"124".equals(video.getJSONObject(119).getString("detail")))
            throw new AssertionError("video diagnostics ring/export broken: "+video.length());
        if (!video.getJSONObject(119).has("version") || !video.getJSONObject(119).has("elapsed_ms"))
            throw new AssertionError("video diagnostics metadata missing");
        if (!j.has("last_uncaught_crash")) throw new AssertionError("missing last_uncaught_crash");
        if (!"synthetic boom".equals(j.getJSONObject("last_uncaught_crash").getString("message")))
            throw new AssertionError("wrong message");
        JSONArray exits = j.getJSONArray("process_exit_reasons");
        if (exits.length() != 1 || !"CRASH_NATIVE".equals(exits.getJSONObject(0).getString("reason_name")))
            throw new AssertionError("missing CRASH_NATIVE exit reason");
        if (ProfileDb.CHANGES.isEmpty() || !ProfileDb.CHANGES.get(0).contains("CRASH_NATIVE"))
            throw new AssertionError("ProfileDb change not logged: " + ProfileDb.CHANGES);
        if (CrashDiagnostics.isAbnormalExit("PACKAGE_UPDATED") || CrashDiagnostics.isAbnormalExit("USER_REQUESTED")
                || !CrashDiagnostics.isAbnormalExit("CRASH") || !CrashDiagnostics.isAbnormalExit("LOW_MEMORY"))
            throw new AssertionError("self-update must not be logged as an abnormal exit");
        JSONArray upd = new JSONArray()
            .put(new JSONObject().put("reason_name","OTHER").put("timestamp_ms",1797103244755L)
                .put("description","killedByAm=true;No entry in mProcessNames;pendingStart=false;"))
            .put(new JSONObject().put("reason_name","USER_REQUESTED").put("timestamp_ms",1797103244073L)
                .put("description","stop ru.doublejoy.asylumhelper due to installPackageLI"));
        if (CrashDiagnostics.isAbnormalExit(upd.getJSONObject(0), upd))
            throw new AssertionError("OTHER next to installPackageLI is the device self-update, not a failure");
        JSONObject iso = new JSONObject().put("reason_name","OTHER").put("timestamp_ms",1796995048144L).put("description","isolated not needed");
        if (CrashDiagnostics.isAbnormalExit(iso, new JSONArray().put(iso)))
            throw new AssertionError("isolated process teardown is not a failure");
        JSONObject lateOther = new JSONObject().put("reason_name","OTHER").put("timestamp_ms",1797103244755L+60000L).put("description","killedByAm=true");
        JSONArray late = new JSONArray().put(lateOther).put(upd.getJSONObject(1));
        if (!CrashDiagnostics.isAbnormalExit(lateOther, late))
            throw new AssertionError("an OTHER kill a minute after the update must still be logged");
        JSONObject nat = new JSONObject().put("reason_name","CRASH_NATIVE").put("timestamp_ms",1L).put("description","signal 11");
        if (!CrashDiagnostics.isAbnormalExit(nat, new JSONArray().put(nat))) throw new AssertionError("native crash must be logged");
        System.out.println("OK CrashDiagnostics: uncaught crash persisted + ApplicationExitInfo CRASH_NATIVE parsed (JVM)");
    }
}
"""
    }
    for rel, content in stubs.items():
        p = src / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(content, encoding="utf-8")
    diag_src = repo / "asylum_helper_apk/src/ru/doublejoy/asylumhelper/CrashDiagnostics.java"
    (src / "ru/doublejoy/asylumhelper/CrashDiagnostics.java").write_text(
        diag_src.read_text(encoding="utf-8"), encoding="utf-8"
    )
    (src / "ru/doublejoy/asylumhelper/VideoDiagnostics.java").write_text(
        (repo / "asylum_helper_apk/src/ru/doublejoy/asylumhelper/VideoDiagnostics.java").read_text(), encoding="utf-8")
    java_files = sorted(str(p) for p in src.rglob("*.java"))
    subprocess.run(
        ["javac", "-encoding", "UTF-8", "-source", "8", "-target", "8", "-cp", str(jar), "-d", str(cls), *java_files],
        check=True,
    )
    files_dir = root / "files"
    files_dir.mkdir()
    subprocess.run(["java", "-cp", f"{cls}:{jar}", "ru.doublejoy.asylumhelper.CrashDiagTest", str(files_dir)], check=True)
