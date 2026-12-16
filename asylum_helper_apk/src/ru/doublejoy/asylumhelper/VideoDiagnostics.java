package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;

/** Small persistent ring; no permissions, credentials or captured image contents. */
final class VideoDiagnostics {
    private static final String PREF = "video_diagnostics_v1";
    static synchronized void event(Context c, String session, String event, String detail) {
        try {
            JSONArray old = read(c), next = new JSONArray();
            for (int i = Math.max(0, old.length() - 119); i < old.length(); i++) next.put(old.get(i));
            JSONObject o = new JSONObject();
            o.put("wall_ms", System.currentTimeMillis()); o.put("elapsed_ms", SystemClock.elapsedRealtime());
            o.put("session", session); o.put("event", event); o.put("detail", detail);
            o.put("version", "1.0.72"); next.put(o);
            c.getSharedPreferences(PREF, 0).edit().putString("events", next.toString()).apply();
        } catch (Exception ignored) { }
    }
    static synchronized JSONArray read(Context c) {
        try { return new JSONArray(c.getSharedPreferences(PREF, 0).getString("events", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }
}
