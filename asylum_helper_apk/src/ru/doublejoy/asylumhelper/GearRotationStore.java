package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

/**
 * Хранилище настроек и состояния операции переодевания (запрос 19.12).
 *
 * Общий файл «script_settings» — тот же, что у наборов скриптов и источника обхода города:
 * его читает и плашка, и MainActivity (мост AndroidHost), поэтому настройки двух пятёрок,
 * снимок и журнал операции общие для интерфейса и исполнителя.
 */
final class GearRotationStore {
    static final String PREF = "script_settings";
    static final String KEY = "gear_rotation";

    private GearRotationStore() {}

    static JSONObject load(Context ctx) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            String raw = p.getString(KEY, "");
            if (raw.isEmpty()) return null;
            return new JSONObject(raw);
        } catch (Exception e) {
            return null;
        }
    }

    static boolean save(Context ctx, JSONObject state) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            return p.edit().putString(KEY, state.toString()).commit();
        } catch (Exception e) {
            return false;
        }
    }

    /** Быстрое обновление поля (phase/op/reason/journal) с сохранением всего состояния. */
    static JSONObject update(Context ctx, String phase, String op, String reason) {
        JSONObject st = load(ctx);
        if (st == null) return null;
        try {
            if (phase != null) st.put("phase", phase);
            if (op != null) st.put("op", op);
            if (reason != null) st.put("reason", reason);
            st.put("updated", System.currentTimeMillis());
            save(ctx, st);
        } catch (Exception ignored) {}
        return st;
    }

    /** Дописать запись журнала (после подтверждённого действия или останова). */
    static void appendJournal(Context ctx, JSONObject entry) {
        JSONObject st = load(ctx);
        if (st == null) return;
        try {
            org.json.JSONArray j = st.optJSONArray("journal");
            if (j == null) j = new org.json.JSONArray();
            j.put(entry);
            st.put("journal", j);
            st.put("updated", System.currentTimeMillis());
            save(ctx, st);
        } catch (Exception ignored) {}
    }
}
