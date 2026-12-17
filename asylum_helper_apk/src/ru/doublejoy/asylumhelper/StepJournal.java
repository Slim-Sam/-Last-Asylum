package ru.doublejoy.asylumhelper;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Простой отчёт по шагам для игрока (17.12, после отчёта 1.0.73): «увидел то-то — сделал то-то — почему», снимок
 * шага прямо под текстом. Один файл HTML, снимки вложены внутрь (base64), открывается в любом браузере телефона/ПК.
 * Каждый кадр, который Помощник снимал для проверки экрана, тоже записан — даже если файла снимка нет (такие кадры
 * не сохраняются) или он не сохранился. Чистая Java без Android: картинку (уменьшенный JPEG) даёт ScriptRunner.
 */
final class StepJournal {
    static final int MAX_EVENTS = 3000;
    static final long MAX_IMAGE_BYTES = 9L * 1024 * 1024;

    static final int STEP = 0, LOOK = 1, TAP = 2, SWIPE = 3, BACK = 4, PINCH = 5, SHOT = 6, NOTE = 7, END = 8;

    static final class Event {
        final long t; final int kind; String text; String key; byte[] jpeg; int saved = -1; String why;
        Event(long t, int kind, String text) { this.t = t; this.kind = kind; this.text = text; }
    }

    final List<Event> events = new ArrayList<>();
    private long imageBytes; private int dropped, imagesDropped;
    private Event lastLook; private Object lastLookFrame;
    private String lastStep = "";
    private final String title; private final long startedAt;

    StepJournal(String title, long startedAt) { this.title = title; this.startedAt = startedAt; }

    private Event add(long t, int kind, String text) {
        if (events.size() >= MAX_EVENTS) { dropped++; return null; }
        Event e = new Event(t, kind, text); events.add(e); return e;
    }

    /** Новая строка состояния Помощника — начало шага (то, что он сейчас делает и зачем). */
    synchronized void step(long t, String status) {
        if (status == null || status.equals(lastStep)) return;
        lastStep = status; add(t, STEP, status);
    }
    /** Кадр экрана для проверки («что вижу»). frame — тот же объект кадра, что может уйти в {@link #shot}. */
    synchronized void look(long t, String seen, Object frame) {
        Event e = add(t, LOOK, seen); if (e != null) { lastLook = e; lastLookFrame = frame; }
    }
    synchronized void tap(long t, float x, float y, int w, int h) {
        Event e = add(t, TAP, "Нажатие: " + where(x, y, w, h) + " (" + Math.round(x) + ", " + Math.round(y) + ")");
        if (e != null) e.why = lastStep;
    }
    synchronized void swipe(long t, float x0, float y0, float x1, float y1, long ms, long hold, int w, int h) {
        float dx = x1 - x0, dy = y1 - y0; String dir;
        if (Math.abs(dy) >= Math.abs(dx)) dir = dy < 0 ? "снизу вверх (список/карта едет вверх)" : "сверху вниз (список/карта едет вниз)";
        else dir = dx < 0 ? "справа налево" : "слева направо";
        Event e = add(t, SWIPE, "Свайп " + dir + ": (" + Math.round(x0) + ", " + Math.round(y0) + ") → (" + Math.round(x1) + ", " + Math.round(y1) + "), "
                + ms + " мс" + (hold > 0 ? ", удержание " + hold + " мс" : ""));
        if (e != null) e.why = lastStep;
    }
    synchronized void back(long t) { Event e = add(t, BACK, "Кнопка «Назад» телефона"); if (e != null) e.why = lastStep; }
    synchronized void pinch(long t, boolean out) { Event e = add(t, PINCH, out ? "Щипок двумя пальцами — отдаление" : "Раздвигание двумя пальцами — приближение"); if (e != null) e.why = lastStep; }
    /**
     * Снимок сохраняется в архив под именем key. Если это тот же кадр, что последний «что вижу», — картинка ложится
     * в тот же пункт; иначе — отдельный пункт. jpeg — уменьшенная копия для отчёта (null — не удалось сжать).
     */
    synchronized Event shot(long t, String key, byte[] jpeg, Object frame) {
        Event e = frame != null && frame == lastLookFrame && lastLook != null && lastLook.key == null ? lastLook : add(t, SHOT, "Снимок экрана");
        if (e == null) return null;
        e.key = key;
        if (jpeg != null) {
            if (imageBytes + jpeg.length <= MAX_IMAGE_BYTES) { e.jpeg = jpeg; imageBytes += jpeg.length; } else imagesDropped++;
        }
        return e;
    }
    static void saved(Event e, boolean ok) { if (e != null) synchronized (e) { e.saved = ok ? 1 : 0; } }
    synchronized void note(long t, String raw) { String h = human(raw); if (h != null) add(t, NOTE, h); }
    synchronized void end(long t, String message, boolean clean) { add(t, END, (clean ? "✅ " : "⛔ ") + message); }

    static String where(float x, float y, int w, int h) {
        if (w <= 0 || h <= 0) return "точка";
        String v = y < h * 0.2f ? "вверху" : y > h * 0.8f ? "внизу" : "в середине";
        String g = x < w * 0.33f ? "слева" : x > w * 0.67f ? "справа" : "по центру";
        return v + " " + g;
    }

    private static final String[][] TITLES = {
            {"temple", "Храм (статуи)"}, {"hall", "Зал чести (наставники)"}, {"survivors", "Резиденция (выжившие)"},
            {"boost", "Усиление (Святилище)"}, {"lord", "Зал специализации (Статуя лорда)"}, {"lord_tree", "Дерево навыков лорда"},
            {"relics", "Зал реликвий"}, {"lab", "Лаборатория"}, {"crow", "Гнездо ворона"}};
    static String titleRu(String t) { for (String[] p : TITLES) if (p[0].equals(t)) return p[1]; return t; }

    /** Что видно на кадре — простыми словами (поля как у ScriptRunner.Analysis). */
    static String seen(String scene, boolean exitDialog, int avatarTop, boolean ticker, boolean cross, boolean arrow, int ring, String title) {
        if (exitDialog) return "окно игры «Выйти из игры?»";
        StringBuilder s = new StringBuilder();
        if (title != null && !title.isEmpty()) s.append("окно «").append(titleRu(title)).append("»");
        else if (ring >= 2) s.append("кольцо кнопок вокруг здания (").append(ring).append(")");
        else if (cross) s.append("окно с крестиком (заголовок не узнан)");
        else if (arrow) s.append("окно со стрелкой «←» (заголовок не узнан)");
        else if ("CITY".equals(scene)) s.append(avatarTop >= 0 ? "город" : "город (аватар не виден)");
        else if ("WORLD_MAP".equals(scene)) s.append("карта мира");
        else s.append("экран не узнан");
        if (ticker) s.append(", сверху бегущая строка");
        return s.toString();
    }

    private static final Pattern SCROLL_END = Pattern.compile("^(\\w+) scroll end t(\\d+)=(\\d+)$");
    private static final Pattern SCROLL_STILL = Pattern.compile("^(\\w+) scroll still t(\\d+)=(\\d+).*");
    private static final Pattern CAM = Pattern.compile("^(\\w+) cam (-?\\d+),(-?\\d+) s([0-9.]+)$");
    private static final Pattern DRAG = Pattern.compile("^(\\w+) drag(\\d+) cam (-?\\d+),(-?\\d+)$");
    private static final Pattern FIX = Pattern.compile("^(\\w+) fix (\\S+)$");
    private static final Pattern SCENE = Pattern.compile("^scene#(\\d+)=(\\w+)$");
    private static final Pattern VISIT = Pattern.compile("^visit (\\w+): (.*)$");
    private static final Pattern ROUTE = Pattern.compile("^route (\\S+)$");
    private static final java.util.Map<String, String> SUBS = new java.util.HashMap<>();
    static {
        String[] p = {"statue", "статуи", "mentors", "наставники", "surv", "выжившие", "boost", "усиление", "tree", "дерево навыков лорда",
                "hall", "реликвии", "nest", "ворон", "research", "исследования"};
        for (int i = 0; i < p.length; i += 2) SUBS.put(p[i], p[i + 1]);
    }
    private static final Pattern PAGES = Pattern.compile("^(\\w+) pages end (\\d+)(.*)$");

    /** Заметка журнала → фраза для игрока; служебные мелочи — null (в отчёт не идут), неизвестное — как есть. */
    static String human(String n) {
        if (n == null || n.isEmpty()) return null;
        Matcher m;
        if (n.startsWith("start ")) return null;
        if ((m = SCENE.matcher(n)).matches()) return "Определил экран: " + ("CITY".equals(m.group(2)) ? "город" : "WORLD_MAP".equals(m.group(2)) ? "карта мира" : "не город и не карта (окно поверх)");
        if ((m = SCROLL_END.matcher(n)).matches()) return "Конец списка на вкладке " + m.group(2) + ": после прокрутки " + m.group(3) + " картинка больше не меняется";
        if ((m = SCROLL_STILL.matcher(n)).matches()) return "Прокрутка " + m.group(3) + " на вкладке " + m.group(2) + " почти не сдвинула список — пробую ещё раз, прежде чем решить, что это конец";
        if ((m = CAM.matcher(n)).matches()) return "Узнал место на карте города (сходство " + m.group(4) + ") — здание в удобной точке, нажимаю";
        if ((m = DRAG.matcher(n)).matches()) return "Здание далеко от середины экрана — веду камеру к нему";
        if ((m = FIX.matcher(n)).matches()) return "Сверка с картой города: " + ("null".equals(m.group(2)) ? "место не узнано" : "сходство " + m.group(2));
        if ((m = VISIT.matcher(n)).matches()) {
            StringBuilder r = new StringBuilder("Здание пройдено:");
            for (String part : m.group(2).split(",")) {
                String[] kv = part.split("=", 2); String what = SUBS.containsKey(kv[0]) ? SUBS.get(kv[0]) : kv[0], how = kv.length < 2 ? "" : kv[1];
                r.append(' ').append(what).append(" — ").append("ok".equals(how) ? "прочитано" : "max".equals(how) ? "не заходил: по прошлому чтению всё на максимуме (перепроверка раз в неделю)" : how).append(';');
            }
            return r.substring(0, r.length() - 1);
        }
        if ((m = ROUTE.matcher(n)).matches()) return "Записал в профиль: " + m.group(1);
        if ((m = PAGES.matcher(n)).matches()) return "Страницы закончились на " + m.group(2) + m.group(3);
        if (n.startsWith("exit dialog")) return "Игра показала «Выйти из игры?» — нажал «Назад» (это «Отмена»)";
        if (n.equals("profile ok")) return "Профиль прочитан";
        if (n.startsWith("power cross=")) return "«Подробности мощи»: прочитано строк " + n.replaceAll(".*rows=(\\d+).*", "$1");
        return n;
    }

    // ---------- HTML ----------

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '<') b.append("&lt;"); else if (c == '>') b.append("&gt;"); else if (c == '&') b.append("&amp;"); else if (c == '"') b.append("&quot;"); else b.append(c);
        }
        return b.toString();
    }
    private static final String ICONS = "▶👁👆↕↩🤏📷📝🏁";

    synchronized String html(String summary, java.util.TimeZone tz) {
        SimpleDateFormat time = new SimpleDateFormat("HH:mm:ss", Locale.ROOT), day = new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT);
        if (tz != null) { time.setTimeZone(tz); day.setTimeZone(tz); }
        StringBuilder b = new StringBuilder(1 << 16);
        int looks = 0, shots = 0, savedOk = 0, gestures = 0, steps = 0;
        for (Event e : events) {
            if (e.kind == LOOK) looks++;
            if (e.key != null) { shots++; if (e.saved == 1) savedOk++; }
            if (e.kind == TAP || e.kind == SWIPE || e.kind == BACK || e.kind == PINCH) gestures++;
            if (e.kind == STEP) steps++;
        }
        b.append("<!DOCTYPE html><html lang=\"ru\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>").append(esc(title)).append(" — ").append(day.format(new Date(startedAt))).append("</title><style>")
                .append("body{font:15px/1.45 system-ui,-apple-system,Segoe UI,Roboto,sans-serif;margin:0;background:#f4f5f7;color:#1d2330}")
                .append("header{background:#24324a;color:#fff;padding:14px 16px}header h1{font-size:19px;margin:0 0 4px}")
                .append(".step{background:#fff;margin:10px;border-radius:10px;padding:10px 12px;box-shadow:0 1px 3px #0002}")
                .append(".step h2{font-size:15px;margin:0 0 6px;color:#24324a}.n{color:#8a94a6;font-weight:normal;margin-right:6px}")
                .append(".ev{margin:4px 0 4px 2px}.t{color:#8a94a6;font-size:12px;margin-right:6px}.why{color:#5b6578;font-size:13px;margin-left:22px}")
                .append(".shot{margin:6px 0 8px 22px}.shot img{max-width:min(100%,380px);border:1px solid #ccd;border-radius:6px;cursor:zoom-in}")
                .append(".shot img.big{max-width:100%;cursor:zoom-out}.cap{font-size:12px;color:#5b6578}.miss{font-size:13px;color:#a05a00;margin-left:22px}")
                .append(".note{color:#3c4a63}.end{font-weight:bold}</style></head><body><header><h1>")
                .append(esc(title)).append("</h1><div>").append(day.format(new Date(startedAt))).append(" · шагов ").append(steps)
                .append(" · кадров для проверки ").append(looks).append(" · снимков сохранено ").append(savedOk).append(" из ").append(shots)
                .append(" · жестов ").append(gestures).append("</div>");
        if (summary != null && !summary.isEmpty()) b.append("<div>").append(esc(summary)).append("</div>");
        b.append("<div style=\"font-size:12px;opacity:.8;margin-top:4px\">👁 — Помощник сделал снимок экрана, чтобы понять, что на нём; 📷 — снимок сохранён в архив (картинка под текстом); 👆 ↕ ↩ 🤏 — что нажал и зачем. Нажми на картинку, чтобы увеличить.</div></header>");
        int n = 0; boolean open = false;
        for (Event e : events) {
            if (e.kind == STEP || !open) {
                if (open) b.append("</div>");
                b.append("<div class=\"step\"><h2><span class=\"n\">").append(++n).append(".</span>")
                        .append(esc(e.kind == STEP ? e.text : "Начало")).append(" <span class=\"t\">").append(time.format(new Date(e.t))).append("</span></h2>");
                open = true;
                if (e.kind == STEP) continue;
            }
            String icon = e.kind == LOOK && e.key != null ? "📷" : String.valueOf(Character.toChars(ICONS.codePointAt(ICONS.offsetByCodePoints(0, e.kind))));
            b.append("<div class=\"ev").append(e.kind == NOTE ? " note" : e.kind == END ? " end" : "").append("\"><span class=\"t\">")
                    .append(time.format(new Date(e.t))).append("</span>").append(icon).append(' ');
            if (e.kind == LOOK) b.append(e.key != null ? "Снимок экрана — вижу: " : "Снимок экрана для проверки — вижу: ").append(esc(e.text));
            else b.append(esc(e.text));
            b.append("</div>");
            if (e.why != null && !e.why.isEmpty() && (e.kind == TAP || e.kind == SWIPE || e.kind == BACK || e.kind == PINCH))
                b.append("<div class=\"why\">зачем: ").append(esc(e.why)).append("</div>");
            if (e.kind == LOOK && e.key == null) b.append("<div class=\"miss\">снимок нужен был только для проверки — в архив не сохранялся</div>");
            if (e.key != null) {
                String st = e.saved == 1 ? "сохранён в архив" : e.saved == 0 ? "НЕ сохранился (ошибка записи)" : "сохранение не подтверждено";
                if (e.jpeg != null) b.append("<div class=\"shot\"><img loading=\"lazy\" onclick=\"this.classList.toggle('big')\" src=\"data:image/jpeg;base64,")
                        .append(b64(e.jpeg)).append("\"><div class=\"cap\">").append(esc(e.key)).append(" — ").append(st).append("</div></div>");
                else b.append("<div class=\"miss\">📷 снимок «").append(esc(e.key)).append("» — ").append(st).append("; картинки в этом файле нет")
                        .append(imageBytes >= MAX_IMAGE_BYTES ? " (предел размера отчёта)" : "").append("</div>");
            }
        }
        if (open) b.append("</div>");
        if (dropped > 0 || imagesDropped > 0) b.append("<div class=\"step\">Не вошло в отчёт: событий ").append(dropped).append(", картинок ").append(imagesDropped).append(" (предел размера).</div>");
        b.append("</body></html>");
        return b.toString();
    }
    /** base64 вручную: стандартного кодировщика Java нет до Android 8 (minSdk 24). */
    static String b64(byte[] d) {
        final String a = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder o = new StringBuilder((d.length + 2) / 3 * 4);
        for (int i = 0; i < d.length; i += 3) {
            int n = (d[i] & 255) << 16 | (i + 1 < d.length ? (d[i + 1] & 255) << 8 : 0) | (i + 2 < d.length ? d[i + 2] & 255 : 0);
            o.append(a.charAt(n >> 18 & 63)).append(a.charAt(n >> 12 & 63)).append(i + 1 < d.length ? a.charAt(n >> 6 & 63) : '=').append(i + 2 < d.length ? a.charAt(n & 63) : '=');
        }
        return o.toString();
    }
    byte[] htmlBytes(String summary, java.util.TimeZone tz) { return html(summary, tz).getBytes(StandardCharsets.UTF_8); }
}
