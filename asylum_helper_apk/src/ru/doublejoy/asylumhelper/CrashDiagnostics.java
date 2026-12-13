package ru.doublejoy.asylumhelper;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Постоянная диагностика неожиданных завершений процесса Помощника:
 * 1) перехватывает непойманные исключения любых потоков и синхронно сохраняет стек в last_crash.json;
 * 2) на Android 11+ (API 30+) читает системные ApplicationExitInfo (SIGSEGV / LMKD / ANR / OOM / RSS/PSS)
 *    и фиксирует сводку как в журнале изменений ProfileDb, так и в выгружаемом journalJson.
 */
public final class CrashDiagnostics {
    private static final String CRASH_FILE = "last_crash.json";
    private static final String PREFS = "helper_crash_diag";
    private static volatile boolean installed;

    private CrashDiagnostics() {}

    public static synchronized void install(Context context) {
        if (context == null || installed) return;
        installed = true;
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable ex) {
                try {
                    persistUncaught(app, thread, ex);
                } catch (Throwable ignored) {
                }
                if (prev != null) {
                    prev.uncaughtException(thread, ex);
                }
            }
        });
        try {
            recordPreviousExitToProfileDb(app);
        } catch (Throwable ignored) {
        }
    }

    private static void persistUncaught(Context app, Thread thread, Throwable ex) {
        File dir = app.getFilesDir();
        if (dir == null) return;
        JSONObject obj = new JSONObject();
        try {
            long now = System.currentTimeMillis();
            obj.put("time_utc_ms", now);
            obj.put("time_local", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(now)));
            obj.put("thread", thread == null ? "?" : String.valueOf(thread.getName()));
            obj.put("exception", ex == null ? "null" : ex.getClass().getName());
            obj.put("message", ex == null || ex.getMessage() == null ? "" : ex.getMessage());
            obj.put("stack", formatStack(ex, 28));
            Throwable cause = ex == null ? null : ex.getCause();
            if (cause != null && cause != ex) {
                obj.put("cause", cause.getClass().getName() + ": " + (cause.getMessage() == null ? "" : cause.getMessage()));
                obj.put("cause_stack", formatStack(cause, 16));
            }
            byte[] bytes = obj.toString().getBytes(StandardCharsets.UTF_8);
            File tmp = new File(dir, CRASH_FILE + ".tmp");
            File dst = new File(dir, CRASH_FILE);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes);
                out.flush();
                out.getFD().sync();
            }
            if (!tmp.renameTo(dst)) {
                try (FileOutputStream out = new FileOutputStream(dst)) {
                    out.write(bytes);
                    out.flush();
                    out.getFD().sync();
                }
                tmp.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static JSONArray formatStack(Throwable t, int limit) {
        JSONArray arr = new JSONArray();
        if (t == null) return arr;
        StackTraceElement[] els = t.getStackTrace();
        if (els == null) return arr;
        int n = Math.min(limit, els.length);
        for (int i = 0; i < n; i++) {
            arr.put(String.valueOf(els[i]));
        }
        return arr;
    }

    private static void recordPreviousExitToProfileDb(Context app) {
        SharedPreferences prefs = app.getSharedPreferences(PREFS, 0);
        JSONObject lastCrash = readCrashFile(app);
        if (lastCrash != null) {
            long crashMs = lastCrash.optLong("time_utc_ms", 0L);
            if (crashMs > prefs.getLong("logged_crash_ms", 0L)) {
                prefs.edit().putLong("logged_crash_ms", crashMs).apply();
                ProfileDb.get(app).addChange("Перехвачен сбой потока " + lastCrash.optString("thread", "?")
                    + ": " + lastCrash.optString("exception", "?") + " (" + lastCrash.optString("message", "") + ")");
            }
        }
        JSONArray exits = collectExitReasons(app, 3);
        if (exits.length() > 0) {
            JSONObject latest = exits.optJSONObject(0);
            if (latest != null) {
                long ts = latest.optLong("timestamp_ms", 0L);
                String reason = latest.optString("reason_name", "");
                // Логируем только нетривиальные причины завершения (сбои, сигналы, нехватка памяти, ANR)
                boolean abnormal = isAbnormalExit(latest, exits);
                if (abnormal && ts > prefs.getLong("logged_exit_ms", 0L)) {
                    prefs.edit().putLong("logged_exit_ms", ts).apply();
                    ProfileDb.get(app).addChange("Прошлое завершение процесса: " + reason
                        + " (status=" + latest.optInt("status", 0)
                        + ", pss=" + (latest.optLong("pss_kb", 0L) / 1024L) + " МБ"
                        + ", desc=" + latest.optString("description", "") + ")");
                }
            }
        }
    }

    /** Device-observed self-update (13.12, 1.0.59→1.0.60): the main process ends USER_REQUESTED
     * «stop … due to installPackageLI» and, in the same second, a sibling process ends OTHER
     * «killedByAm=true;No entry in mProcessNames». «OTHER: isolated not needed» is the system
     * tearing down an isolated helper process. None of these is a failure worth a profile entry. */
    static boolean isAbnormalExit(JSONObject exit, JSONArray all) {
        if (exit == null) return false;
        String reason = exit.optString("reason_name", "");
        if (!isAbnormalExit(reason)) return false;
        String desc = exit.optString("description", "");
        if ("OTHER".equals(reason) && desc.contains("isolated not needed")) return false;
        long ts = exit.optLong("timestamp_ms", 0L);
        if (all != null && ts > 0) for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o == null || !o.optString("description", "").contains("installPackageLI")) continue;
            if (Math.abs(o.optLong("timestamp_ms", 0L) - ts) <= 10000L) return false;
        }
        return true;
    }

    /** Self-update (PACKAGE_UPDATED) and user/app-requested exits are expected, not failures. */
    static boolean isAbnormalExit(String reason) {
        return reason != null && !reason.isEmpty() && !"USER_REQUESTED".equals(reason)
            && !"EXIT_SELF".equals(reason) && !"PACKAGE_UPDATED".equals(reason);
    }

    public static JSONObject readJson(Context context) {
        JSONObject out = new JSONObject();
        if (context == null) return out;
        try {
            Runtime rt = Runtime.getRuntime();
            JSONObject mem = new JSONObject();
            mem.put("max_mb", rt.maxMemory() / (1024L * 1024L));
            mem.put("total_mb", rt.totalMemory() / (1024L * 1024L));
            mem.put("used_mb", (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L));
            out.put("jvm_heap", mem);
            out.put("video_recording", VideoDiagnostics.read(context));
        } catch (Throwable ignored) {
        }
        try {
            JSONObject crash = readCrashFile(context);
            if (crash != null) out.put("last_uncaught_crash", crash);
        } catch (Throwable ignored) {
        }
        try {
            JSONArray exits = collectExitReasons(context, 5);
            if (exits.length() > 0) out.put("process_exit_reasons", exits);
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static JSONObject readCrashFile(Context context) {
        try {
            File dir = context.getFilesDir();
            if (dir == null) return null;
            File f = new File(dir, CRASH_FILE);
            if (!f.isFile() || f.length() <= 0 || f.length() > 128 * 1024) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            }
            return new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static JSONArray collectExitReasons(Context context, int maxCount) {
        JSONArray arr = new JSONArray();
        if (Build.VERSION.SDK_INT < 30) return arr;
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return arr;
            Method m = am.getClass().getMethod("getHistoricalProcessExitReasons", String.class, int.class, int.class);
            Object raw = m.invoke(am, context.getPackageName(), 0, maxCount);
            if (!(raw instanceof List)) return arr;
            List<?> list = (List<?>) raw;
            for (int i = 0; i < list.size(); i++) {
                Object item = list.get(i);
                if (item == null) continue;
                Class<?> cls = item.getClass();
                int reason = intProp(cls, item, "getReason");
                JSONObject o = new JSONObject();
                o.put("pid", intProp(cls, item, "getPid"));
                o.put("reason_code", reason);
                o.put("reason_name", reasonName(reason));
                o.put("status", intProp(cls, item, "getStatus"));
                o.put("importance", intProp(cls, item, "getImportance"));
                o.put("pss_kb", longProp(cls, item, "getPss"));
                o.put("rss_kb", longProp(cls, item, "getRss"));
                long ts = longProp(cls, item, "getTimestamp");
                o.put("timestamp_ms", ts);
                if (ts > 0) {
                    o.put("timestamp_local", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(ts)));
                }
                Object desc = cls.getMethod("getDescription").invoke(item);
                o.put("description", desc == null ? "" : String.valueOf(desc));
                arr.put(o);
            }
        } catch (Throwable ignored) {
        }
        return arr;
    }

    private static int intProp(Class<?> cls, Object target, String method) {
        try {
            Object v = cls.getMethod(method).invoke(target);
            return v instanceof Number ? ((Number) v).intValue() : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static long longProp(Class<?> cls, Object target, String method) {
        try {
            Object v = cls.getMethod(method).invoke(target);
            return v instanceof Number ? ((Number) v).longValue() : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    static String reasonName(int reason) {
        switch (reason) {
            case 1: return "EXIT_SELF";
            case 2: return "SIGNALED";
            case 3: return "LOW_MEMORY";
            case 4: return "CRASH";
            case 5: return "CRASH_NATIVE";
            case 6: return "ANR";
            case 7: return "INITIALIZATION_FAILURE";
            case 8: return "PERMISSION_CHANGE";
            case 9: return "EXCESSIVE_RESOURCE_USAGE";
            case 10: return "USER_REQUESTED";
            case 11: return "USER_STOPPED";
            case 12: return "DEPENDENCY_DIED";
            case 13: return "OTHER";
            case 14: return "FREEZER";
            case 15: return "PACKAGE_STATE_CHANGE";
            case 16: return "PACKAGE_UPDATED";
            default: return "UNKNOWN_" + reason;
        }
    }
}
