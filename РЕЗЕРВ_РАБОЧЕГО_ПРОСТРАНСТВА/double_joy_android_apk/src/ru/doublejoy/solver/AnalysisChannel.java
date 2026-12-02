package ru.doublejoy.solver;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Двусторонний канал «оверлей ↔ внешний анализ» через GitHub Contents API:
 *   1) APK кладёт  analysis/req_<id>.json  — снапшот состояния уровня;
 *   2) внешний анализатор (PlanSolver) считает план и кладёт analysis/resp_<id>.json;
 *   3) APK опрашивает resp и подставляет план в st.lastPlan → AR-метки на поле.
 *
 * Настройки по умолчанию совпадают с GH_* в solver.html (встроенный PAT).
 * PAT передаётся только в Authorization-заголовке, в логи/файлы не пишется.
 */
public final class AnalysisChannel {
    private static final String TAG = "AnalysisChannel";
    /** Подставляется из .builtin_pat при сборке (build_apk.sh), как GH_BUILTIN_PAT в solver.html. */
    private static final String PAT = "__BUILTIN_PAT__";
    private static final String REPO = "Slim-Sam/Double-joy";
    private static final String BRANCH = "master";
    private static final String DIR = "analysis";

    /** Максимальное время ожидания ответа (мс). После — оставляем локальный план. */
    public static final long TIMEOUT_MS = 75_000L;
    private static final long POLL_INTERVAL_MS = 2500L;

    public interface SendCallback {
        void onSent(String id);
        void onFail(String id, String error);
    }

    public interface PollCallback {
        void onResponse(String id, JSONObject resp);
        void onMissing();
        void onError(String error);
    }

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static volatile String pendingId = null;
    private static volatile long sentAtMs = 0L;

    private AnalysisChannel() {}

    public static synchronized boolean isPending() {
        return pendingId != null && (System.currentTimeMillis() - sentAtMs) < TIMEOUT_MS;
    }

    public static synchronized String pendingId() { return pendingId; }

    public static synchronized long sentAt() { return sentAtMs; }

    public static long pollIntervalMs() { return POLL_INTERVAL_MS; }

    public static synchronized void cancel() {
        pendingId = null;
        sentAtMs = 0L;
    }

    /** Асинхронно отправляет снапшот состояния (stateJson — уже готовый JSON). */
    public static synchronized void sendState(final String stateJson, final SendCallback cb) {
        if (pendingId != null) {
            // Застрявший запрос (перезапуск оверлея, потерянный опрос) — если он уже
            // превысил таймаут, сбрасываем и идём дальше, не блокируя новые запросы.
            if (System.currentTimeMillis() - sentAtMs > TIMEOUT_MS) {
                pendingId = null;
                sentAtMs = 0L;
            } else {
                // Уже летит запрос — ждём его ответа, не спамим в репозиторий.
                return;
            }
        }
        final String id = "req_" + System.currentTimeMillis();
        EXEC.execute(new Runnable() {
            @Override public void run() {
                try {
                    JSONObject payload = new JSONObject();
                    payload.put("id", id);
                    payload.put("ts", System.currentTimeMillis());
                    payload.put("state", new JSONObject(stateJson));
                    byte[] raw = payload.toString().getBytes(StandardCharsets.UTF_8);

                    JSONObject body = new JSONObject();
                    body.put("message", "АНАЛИЗ " + id + " — состояние уровня из оверлея");
                    body.put("content", Base64.encodeToString(raw, Base64.NO_WRAP));
                    body.put("branch", BRANCH);

                    String apiUrl = "https://api.github.com/repos/" + REPO + "/contents/" + DIR + "/" + id + ".json";
                    HttpURLConnection conn = (HttpURLConnection) new URL(apiUrl).openConnection();
                    try {
                        conn.setConnectTimeout(20000);
                        conn.setReadTimeout(60000);
                        conn.setRequestMethod("PUT");
                        conn.setDoOutput(true);
                        conn.setRequestProperty("Authorization", "Bearer " + PAT);
                        conn.setRequestProperty("Accept", "application/vnd.github+json");
                        conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
                        conn.setRequestProperty("User-Agent", "double-joy-analysis");
                        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                        byte[] bodyBytes = body.toString().getBytes(StandardCharsets.UTF_8);
                        conn.setFixedLengthStreamingMode(bodyBytes.length);
                        OutputStream os = conn.getOutputStream();
                        try { os.write(bodyBytes); os.flush(); } finally { os.close(); }

                        int code = conn.getResponseCode();
                        if (code >= 200 && code < 300) {
                            synchronized (AnalysisChannel.class) {
                                pendingId = id;
                                sentAtMs = System.currentTimeMillis();
                            }
                            cb.onSent(id);
                        } else {
                            String err = readLimited(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
                            String msg = "HTTP " + code;
                            try {
                                JSONObject r = new JSONObject(err);
                                String m = r.optString("message", "");
                                if (!m.isEmpty()) msg += ": " + m;
                            } catch (Exception ignored) {}
                            if (code == 401) msg += " (PAT)";
                            else if (code == 403) msg += " (права/rate limit)";
                            else if (code == 404) msg += " (репо/ветка)";
                            cb.onFail(id, msg);
                        }
                    } finally {
                        conn.disconnect();
                    }
                } catch (Exception e) {
                    Log.w(TAG, "sendState failed", e);
                    cb.onFail(id, e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                }
            }
        });
    }

    /** Один опрос resp_<id>.json. Колбэки вызываются из фонового потока. */
    public static void pollOnce(final PollCallback cb) {
        final String id = pendingId;
        if (id == null) { cb.onMissing(); return; }
        EXEC.execute(new Runnable() {
            @Override public void run() {
                try {
                    String apiUrl = "https://api.github.com/repos/" + REPO + "/contents/" + DIR
                            + "/resp_" + id + ".json?ref=" + BRANCH + "&ts=" + System.currentTimeMillis();
                    HttpURLConnection conn = (HttpURLConnection) new URL(apiUrl).openConnection();
                    try {
                        conn.setConnectTimeout(15000);
                        conn.setReadTimeout(30000);
                        conn.setRequestProperty("Authorization", "Bearer " + PAT);
                        conn.setRequestProperty("Accept", "application/vnd.github+json");
                        conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
                        conn.setRequestProperty("User-Agent", "double-joy-analysis");
                        int code = conn.getResponseCode();
                        if (code == 404) {
                            cb.onMissing();
                        } else if (code >= 200 && code < 300) {
                            String resp = readLimited(conn.getInputStream());
                            JSONObject root = new JSONObject(resp);
                            // GitHub Contents API: поле "content" — base64-строка (не объект).
                            String contentB64 = root.optString("content", "");
                            String json = new String(Base64.decode(contentB64, Base64.NO_WRAP), StandardCharsets.UTF_8);
                            JSONObject respJson = new JSONObject(json);
                            synchronized (AnalysisChannel.class) {
                                pendingId = null;
                                sentAtMs = 0L;
                            }
                            Log.i(TAG, "✅ Ответ по запросу " + id + " получен: status="
                                    + respJson.optString("status", "?")
                                    + ", шагов=" + (respJson.optJSONObject("plan") != null
                                    ? respJson.optJSONObject("plan").optJSONArray("steps").length() : 0));
                            cb.onResponse(id, respJson);
                        } else if (code == 401 || code == 403 || code == 404) {
                            cb.onError("HTTP " + code);
                        } else {
                            cb.onError("HTTP " + code);
                        }
                    } finally {
                        conn.disconnect();
                    }
                } catch (Exception e) {
                    cb.onError(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                }
            }
        });
    }

    /**
     * Разбирает resp-JSON в SolvePlan. Формат пишет внешний анализатор:
     *   {id, status:"ok"|"fail", note, plan:{ ...как solvePlansToJson plans[0]... }}
     * plan может отсутствовать при status=fail → возвращаем null.
     */
    public static SolverEngine.SolvePlan parsePlan(JSONObject resp) throws Exception {
        if (resp == null) return null;
        String status = resp.optString("status", "ok");
        if (!"ok".equals(status)) return null;
        JSONObject po = resp.optJSONObject("plan");
        if (po == null) return null;

        SolverEngine.SolvePlan p = new SolverEngine.SolvePlan();
        p.rank = po.optInt("rank", 1);
        p.evalScore = po.optDouble("evalScore", 0);
        p.isWin = po.optBoolean("isWin", false);
        p.finalScore = po.optInt("finalScore", 0);
        p.totalGainedScore = po.optInt("totalGainedScore", 0);
        p.totalComboBonus = po.optInt("totalComboBonus", 0);
        p.finalEmptyCells = po.optInt("finalEmptyCells", 0);
        p.mergeProbNextHand = po.optDouble("mergeProbNextHand", 0);
        p.burstProbNextHand = po.optDouble("burstProbNextHand", 0);
        p.recommendReroll = po.optBoolean("recommendReroll", false);
        p.partialBeforeReroll = po.optBoolean("partialBeforeReroll", false);
        p.deadlockStopAll = po.optBoolean("deadlockStopAll", false);
        p.rerollReason = po.optString("rerollReason", "");
        p.hammerCellId = po.optInt("hammerCellId", 0);
        p.hammerReasonRu = po.optString("hammerReasonRu", "");
        p.suggestedMode = po.optString("suggestedMode", "");
        p.suggestedModeTitleRu = po.optString("suggestedModeTitleRu", "");
        p.suggestedModeReasonRu = po.optString("suggestedModeReasonRu", "");
        p.suggestedModeUrgent = po.optBoolean("suggestedModeUrgent", false);
        p.predictedHandText = resp.optString("predictedHandText", po.optString("predictedHandText", ""));

        p.openColors = parseIntList(po.optJSONArray("openColors"));
        p.burstReadyColors = parseIntList(po.optJSONArray("burstReadyColors"));
        p.walledWarnings = parseStrList(po.optJSONArray("walledWarnings"));

        JSONArray stepsArr = po.optJSONArray("steps");
        if (stepsArr != null) {
            for (int i = 0; i < stepsArr.length(); i++) {
                JSONObject so = stepsArr.getJSONObject(i);
                SolverEngine.StepMove sm = new SolverEngine.StepMove();
                sm.stepNum = so.optInt("step", i + 1);
                sm.slotId = so.optInt("slotId", 0);
                sm.targetCellId = so.optInt("targetCellId", 0);
                sm.gainedScore = so.optInt("gainedScore", 0);
                sm.scoreAfter = so.optInt("scoreAfter", 0);
                sm.emptyAfter = so.optInt("emptyCellsAfter", 0);
                sm.cardLayers = parseLayers(so.optJSONArray("cardLayers"));
                sm.unlockedCells = parseIntList(so.optJSONArray("unlockedCells"));
                JSONObject ba = so.optJSONObject("boardAfter");
                if (ba != null) sm.boardAfter = parseBoardCells(ba);
                p.steps.add(sm);
            }
        }
        return p;
    }

    private static List<SolverEngine.Layer> parseLayers(JSONArray arr) {
        List<SolverEngine.Layer> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject lo = arr.optJSONObject(i);
            if (lo != null) out.add(new SolverEngine.Layer(lo.optInt("colour", 1), lo.optInt("count", 1)));
        }
        return out;
    }

    private static List<Integer> parseIntList(JSONArray arr) {
        List<Integer> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) out.add(arr.optInt(i, 0));
        return out;
    }

    private static List<String> parseStrList(JSONArray arr) {
        List<String> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "");
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    /** Обратный deserialize к SolverEngine.serializeBoardCellsJson. */
    private static SolverEngine.CellState[] parseBoardCells(JSONObject cellsJson) {
        SolverEngine.CellState[] board = new SolverEngine.CellState[SolverEngine.MAX_POS_COUNT + 1];
        for (int cid = 1; cid <= SolverEngine.MAX_POS_COUNT; cid++) {
            board[cid] = new SolverEngine.CellState(cid, 0);
        }
        Iterator<String> it = cellsJson.keys();
        while (it.hasNext()) {
            String k = it.next();
            int cid;
            try { cid = Integer.parseInt(k); } catch (NumberFormatException e) { continue; }
            if (cid < 1 || cid > SolverEngine.MAX_POS_COUNT) continue;
            JSONObject co = cellsJson.optJSONObject(k);
            if (co == null) continue;
            SolverEngine.CellState cs = new SolverEngine.CellState(cid, co.optInt("exist", 1));
            cs.lockScore = co.optInt("lockScore", 0);
            cs.lockCardScore = co.optInt("lockCardScore", 0);
            JSONArray la = co.optJSONArray("layers");
            if (la != null) {
                for (int i = 0; i < la.length(); i++) {
                    JSONObject lo = la.optJSONObject(i);
                    if (lo != null) cs.layers.add(new SolverEngine.Layer(lo.optInt("colour", 1), lo.optInt("count", 1)));
                }
            }
            cs.normalize();
            board[cid] = cs;
        }
        return board;
    }

    private static String readLimited(InputStream in) {
        if (in == null) return "";
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) > 0 && total < 262144) {
                int w = Math.min(n, 262144 - total);
                bos.write(buf, 0, w);
                total += w;
            }
            in.close();
            return bos.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
