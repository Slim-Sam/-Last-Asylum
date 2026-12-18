package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Наборы скриптов (17.12): скрипт-набор ({@code schema: 6}) с шагами {@code run} — выполняет другие скрипты
 * из пула по порядку. Наборы создаёт игрок в «Настройках скриптов» и хранятся локально (SharedPreferences),
 * а не в GitHub: это его личные комбинации. Набор — данные: APK выполняет только известные шаги.
 */
final class ScriptSets {
    private static final String PREF = "script_settings";
    private static final String KEY = "sets";

    private ScriptSets() {}

    /** Все сохранённые наборы (парсятся полностью; битый набор пропускается, не роняет список). */
    static List<HelperScript> load(Context c) {
        List<HelperScript> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(c.getSharedPreferences(PREF, 0).getString(KEY, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                try { out.add(HelperScript.parse(o.optString("text", ""), "набор")); }
                catch (IllegalArgumentException ignored) { /* отбрасываем сломанный набор */ }
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** Сохранить список наборов (полная запись: старые стираются). */
    static void save(Context c, List<HelperScript> sets) {
        try {
            JSONArray arr = new JSONArray();
            for (HelperScript s : sets) {
                arr.put(new JSONObject().put("id", s.id).put("title", s.title).put("text", s.json));
            }
            c.getSharedPreferences(PREF, 0).edit().putString(KEY, arr.toString()).apply();
        } catch (JSONException e) {
            // Данные наборов controlled (id/title/json — строки); бросок JSONException — баг, не терпимый.
            throw new RuntimeException("Не удалось сохранить наборы скриптов", e);
        }
    }

    /** Создать набор: упорядоченный список id скриптов → схема 6 с шагами run. Ид уникальный. */
    static HelperScript create(String title, List<String> scriptIds) {
        try {
            String id = "set_" + Long.toString(System.currentTimeMillis(), 36);
            JSONArray steps = new JSONArray();
            for (String sid : scriptIds) steps.put(new JSONObject().put("op", "run").put("id", sid));
            JSONObject o = new JSONObject()
                .put("schema", 6)
                .put("id", id)
                .put("title", title.length() > 60 ? title.substring(0, 60) : title)
                .put("version", 1)
                .put("steps", steps);
            return HelperScript.parse(o.toString(), "набор");
        } catch (JSONException e) {
            throw new RuntimeException("Не удалось создать набор скриптов", e);
        }
    }

    static void remove(Context c, String id) {
        List<HelperScript> kept = new ArrayList<>();
        for (HelperScript s : load(c)) if (!s.id.equals(id)) kept.add(s);
        save(c, kept);
    }

    /** Подпись источника обхода города: «Авто» или название набора. */
    static String sourceLabel(Context c, String source) {
        if (source == null || "auto".equals(source)) return "Авто";
        for (HelperScript s : load(c)) if (s.id.equals(source)) return s.title;
        return "Авто";
    }
}
