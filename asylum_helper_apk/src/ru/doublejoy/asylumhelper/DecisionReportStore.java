package ru.doublejoy.asylumhelper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Private local decision reports. Does not identify screens or perform actions. */
final class DecisionReportStore {
    private static final Object LOCK = new Object();
    private static final int MAX_IMAGE = 4 * 1024 * 1024, MAX_JSON = 128 * 1024;
    private static final long MAX_STORE = 256L * 1024 * 1024, RESERVE = 64L * 1024 * 1024;
    private static final int MAX_SESSIONS = 500, MAX_STEPS = 1000;
    private final File root;

    DecisionReportStore(File filesDir) throws IOException {
        if (filesDir == null || !filesDir.isDirectory()) throw new IOException("Хранилище приложения недоступно");
        root = new File(filesDir, "decision_reports");
        synchronized (LOCK) {
            if (!root.isDirectory() && !root.mkdir() && !root.isDirectory()) throw new IOException("Не удалось создать каталог отчётов");
        }
    }
    String createSession() throws IOException {
        synchronized (LOCK) {
            if (sessionIds().size() >= MAX_SESSIONS) throw new IOException("Достигнут предел отчётов; старые не удалены");
            capacity(1024);
            String id = UUID.randomUUID().toString();
            File stage = new File(root, ".session-" + id), target = new File(root, id);
            if (target.exists() || !stage.mkdir()) throw new IOException("Не удалось создать отчёт");
            try {
                JSONObject meta = new JSONObject().put("schema", 1).put("id", id).put("created_ms", System.currentTimeMillis());
                writeNew(new File(stage, "session.json"), meta.toString().getBytes(StandardCharsets.UTF_8));
            } catch (JSONException e) { throw new IOException("Не удалось создать отчёт", e); }
            if (target.exists() || !stage.renameTo(target)) throw new IOException("Не удалось сохранить отчёт");
            return id;
        }
    }
    /** Commit the before-frame and plan BEFORE any game action is dispatched. */
    int begin(String session, byte[] before, int width, int height, String seen, String decision,
              String action, String target) throws IOException {
        synchronized (LOCK) {
            File dir = sessionDir(session); verifyJpeg(before);
            if (width <= 0 || height <= 0 || width > 10000 || height > 10000) throw new IOException("Неверный размер кадра");
            requireText(seen); requireText(decision); requireText(action); requireText(target);
            List<Integer> numbers = stepNumbers(dir);
            if (!numbers.isEmpty()) {
                File previous = new File(dir, String.format(Locale.ROOT, "%06d", numbers.get(numbers.size()-1)));
                File previousOutcome = new File(previous, "outcome/outcome.json");
                if (!previousOutcome.isFile()) throw new IOException("Предыдущий шаг не завершён; продолжение запрещено");
                JSONObject outcome = readJson(previousOutcome);
                String state = outcome.optString("verification"), actual = outcome.optString("actual");
                boolean safeToContinue = (actual.equals("none") && state.equals("not_applicable"))
                        || (actual.equals("executed") && state.equals("confirmed"))
                        // Audit continuation after a received frame is NOT a claim that the
                        // gesture reached its goal. The engine gates every new action separately.
                        || (actual.equals("executed") && state.equals("captured")
                            && new File(previous,"outcome/after.jpg").isFile());
                if (!safeToContinue) throw new IOException("Предыдущий переход не подтверждён; продолжение запрещено");
            }
            int number = numbers.isEmpty() ? 1 : numbers.get(numbers.size()-1) + 1;
            if (number > MAX_STEPS) throw new IOException("Достигнут предел шагов; старые не удалены");
            capacity(before.length + MAX_JSON);
            String step = String.format(Locale.ROOT, "%06d", number);
            File stage = new File(dir, ".step-" + UUID.randomUUID()), dest = new File(dir, step);
            if (dest.exists() || !stage.mkdir()) throw new IOException("Не удалось создать шаг");
            try {
                JSONObject info = new JSONObject().put("number", number).put("created_ms", System.currentTimeMillis())
                    .put("width", width).put("height", height).put("seen", seen).put("decision", decision)
                    .put("planned_action", action).put("target", target).put("before_sha256", sha(before));
                writeNew(new File(stage, "before.jpg"), before);
                writeNew(new File(stage, "step.json"), info.toString().getBytes(StandardCharsets.UTF_8));
            } catch (JSONException e) { throw new IOException("Не удалось записать шаг", e); }
            if (dest.exists() || !stage.renameTo(dest)) throw new IOException("Не удалось сохранить шаг");
            return number;
        }
    }
    /** Commit actual outcome once. Unfinished steps remain visibly pending after a crash. */
    void finish(String session, int number, String actual, byte[] after, String verification, String explanation) throws IOException {
        synchronized (LOCK) {
            File dir = stepDir(session, number); JSONObject step = readStepInfo(dir);
            requireText(explanation); requireText(actual); requireText(verification);
            if (!actual.equals("none") && !actual.equals("executed") && !actual.equals("not_dispatched") && !actual.equals("unknown"))
                throw new IOException("Недопустимый результат действия");
            if (!verification.equals("not_applicable") && !verification.equals("confirmed") && !verification.equals("unverified") && !verification.equals("failed") && !verification.equals("captured"))
                throw new IOException("Недопустимая проверка");
            boolean noAction = "none".equals(step.optString("planned_action"));
            if ((noAction && (!actual.equals("none") || after != null || !verification.equals("not_applicable")))
                    || (!noAction && actual.equals("none"))) throw new IOException("Результат противоречит плану");
            if (!noAction && verification.equals("not_applicable") && !actual.equals("not_dispatched"))
                throw new IOException("Для действия нужна проверка или причина остановки");
            if ((verification.equals("confirmed") || verification.equals("captured")) && (!actual.equals("executed") || after == null))
                throw new IOException("Подтверждение требует действие и кадр после");
            if (after != null) verifyJpeg(after);
            capacity((after == null ? 0 : after.length) + MAX_JSON);
            File target = new File(dir, "outcome"), stage = new File(dir, ".outcome-" + UUID.randomUUID());
            if (target.exists() || !stage.mkdir()) throw new IOException("Результат уже записан или недоступен");
            try {
                JSONObject result = new JSONObject().put("actual", actual).put("verification", verification)
                    .put("explanation", explanation).put("completed_ms", System.currentTimeMillis());
                if (after != null) { writeNew(new File(stage, "after.jpg"), after); result.put("after_sha256", sha(after)); }
                writeNew(new File(stage, "outcome.json"), result.toString().getBytes(StandardCharsets.UTF_8));
            } catch (JSONException e) { throw new IOException("Не удалось записать результат", e); }
            if (target.exists() || !stage.renameTo(target)) throw new IOException("Не удалось сохранить результат");
        }
    }
    /** Current-run opt-in cleanup: JSON proof is durable before either JPEG is unlinked. */
    void pruneConfirmedImages(String session, int number, String expectedScene) throws IOException {
        synchronized (LOCK) {
            File dir = stepDir(session, number);
            JSONObject out = readJson(new File(dir, "outcome/outcome.json"));
            if (!"executed".equals(out.optString("actual")) || !"confirmed".equals(out.optString("verification")))
                throw new IOException("Неподтверждённый шаг нельзя очищать");
            requireText(expectedScene);
            File marker = new File(dir, "images_pruned.json");
            if (!marker.isFile()) {
                // Verify originals before recording the intentional removal (not silent corruption).
                JSONObject info = readStepInfo(dir);
                verifyImage(dir, "before.jpg", info.optString("before_sha256"));
                verifyImage(new File(dir, "outcome"), "after.jpg", out.optString("after_sha256"));
                File stage = new File(dir, ".prune-" + UUID.randomUUID());
                try {
                    JSONObject proof = new JSONObject().put("reason", "expected_next_step_observed")
                        .put("expected_scene", expectedScene).put("created_ms", System.currentTimeMillis());
                    writeNew(stage, proof.toString().getBytes(StandardCharsets.UTF_8));
                } catch (JSONException e) { throw new IOException("Не удалось записать очистку", e); }
                if (!stage.renameTo(marker)) throw new IOException("Не удалось сохранить отметку очистки");
            }
            if (!imagesPruned(dir)) throw new IOException("Не подтверждена отметка очистки");
            deleteImage(new File(dir, "before.jpg"));
            deleteImage(new File(dir, "outcome/after.jpg"));
        }
    }
    private static void deleteImage(File f) throws IOException {
        if (f.exists() && !f.delete()) throw new IOException("Не удалось удалить подтверждённый снимок");
    }
    private boolean imagesPruned(File dir) throws IOException {
        File marker = new File(dir, "images_pruned.json");
        if (!marker.isFile()) return false;
        JSONObject proof = readJson(marker);
        JSONObject out = readJson(new File(dir, "outcome/outcome.json"));
        if (!"expected_next_step_observed".equals(proof.optString("reason")) || proof.optString("expected_scene").isEmpty()
                || !"executed".equals(out.optString("actual")) || !"confirmed".equals(out.optString("verification")))
            throw new IOException("Неверная отметка очистки снимков");
        return true;
    }

    JSONArray sessions() throws IOException {
        synchronized (LOCK) {
            JSONArray a = new JSONArray();
            for (String id : sessionIds()) a.put(readJson(new File(new File(root,id), "session.json")));
            return a;
        }
    }
    JSONArray steps(String session) throws IOException {
        synchronized (LOCK) {
            File dir = sessionDir(session); JSONArray steps = new JSONArray();
            for (int n : stepNumbers(dir)) {
                File stepDir = stepDir(session,n); JSONObject step = readStepInfo(stepDir);
                boolean pruned = imagesPruned(stepDir);
                if (!pruned) verifyImage(stepDir, "before.jpg", step.optString("before_sha256"));
                File outcome = new File(stepDir,"outcome");
                try {
                    if (outcome.isDirectory()) {
                        JSONObject result = readJson(new File(outcome,"outcome.json"));
                        if (!pruned && result.has("after_sha256")) verifyImage(outcome,"after.jpg",result.optString("after_sha256"));
                        step.put("outcome",result);
                    } else step.put("pending",true);
                    if (pruned) step.put("images_pruned", true);
                } catch (JSONException e) { throw new IOException("Не удалось прочитать шаг", e); }
                steps.put(step);
            }
            return steps;
        }
    }
    /** Компактная JSON-сводка последних сессий отчётов (без тяжёлых JPEG) для отправки в приватный журнал. */
    JSONArray recentSummaryJson(int maxSessions) throws IOException {
        synchronized (LOCK) {
            List<JSONObject> metaList = new ArrayList<>();
            for (String id : sessionIds()) {
                try { metaList.add(readJson(new File(new File(root, id), "session.json"))); }
                catch (IOException ignored) {}
            }
            Collections.sort(metaList, (a, b) -> Long.compare(b.optLong("created_ms"), a.optLong("created_ms")));
            JSONArray out = new JSONArray();
            int limit = Math.min(Math.max(1, maxSessions), metaList.size());
            for (int i = 0; i < limit; i++) {
                JSONObject m = metaList.get(i);
                String id = m.optString("id");
                try {
                    JSONObject item = new JSONObject();
                    item.put("id", id);
                    item.put("created_ms", m.optLong("created_ms"));
                    JSONArray st = steps(id);
                    item.put("step_count", st.length());
                    item.put("steps", st);
                    out.put(item);
                } catch (Exception e) {
                    try {
                        out.put(new JSONObject().put("id", id).put("created_ms", m.optLong("created_ms")).put("error", e.getMessage()));
                    } catch (JSONException ignored) {}
                }
            }
            return out;
        }
    }
    byte[] image(String session, int number, boolean after) throws IOException {
        synchronized (LOCK) {
            File stepDir = stepDir(session,number);
            JSONObject info = readStepInfo(stepDir);
            if (imagesPruned(stepDir)) throw new IOException("Снимки успешного шага удалены по настройке скрипта");
            if (!after) return verifyImage(stepDir, "before.jpg", info.optString("before_sha256"));
            File out = new File(stepDir,"outcome"); JSONObject o = readJson(new File(out,"outcome.json"));
            return verifyImage(out,"after.jpg",o.optString("after_sha256"));
        }
    }
    /** Write one chosen report as a ZIP. Does not touch scan queue or send data. */
    void exportZip(String session, java.io.OutputStream destination) throws IOException {
        synchronized (LOCK) {
            if (destination == null) throw new IOException("Нет файла назначения");
            JSONArray items = steps(session); // Validate every available frame before writing.
            if (items.length() == 0) throw new IOException("В отчёте нет шагов");
            JSONObject report;
            StringBuilder text=new StringBuilder("ОТЧЁТ ПО ШАГАМ\nРаспознавание и действия отражаются только если действительно записаны.\n\n");
            try {
                report=new JSONObject().put("schema",1).put("session",session).put("steps",items);
                for(int i=0;i<items.length();i++) {
                    JSONObject st=items.getJSONObject(i); int n=st.getInt("number");
                    String before=String.format(Locale.ROOT,"steps/%06d_before.jpg",n);
                    boolean pruned = st.optBoolean("images_pruned", false);
                    if (!pruned) st.put("before_file",before);
                    text.append("Шаг ").append(n).append("\nСнимок до: ").append(pruned ? "Удалён: ожидаемый результат подтверждён на следующем шаге" : before)
                        .append("\nЧто увидено: ").append(st.optString("seen"))
                        .append("\nВывод: ").append(st.optString("decision"))
                        .append("\nПлан: ").append(actionLabel(st.optString("planned_action")))
                        .append("\nЦель: ").append(st.optString("target"));
                    JSONObject out=st.optJSONObject("outcome");
                    if(out==null) text.append("\nРезультат: неизвестен, шаг не завершён");
                    else {
                        text.append("\nФактически: ").append(actualLabel(out.optString("actual")));
                        if(!pruned && out.has("after_sha256")) {
                            String after=String.format(Locale.ROOT,"steps/%06d_after.jpg",n);
                            st.put("after_file",after);text.append("\nСнимок после: ").append(after);
                        }
                        text.append("\nПроверка: ").append(verificationLabel(out.optString("verification")))
                            .append("\nПояснение: ").append(out.optString("explanation"));
                    }
                    text.append("\n\n");
                }
            } catch(JSONException e) { throw new IOException("Ошибка формирования отчёта",e); }
            try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(destination)) {
                entry(zip,"report.txt",text.toString().getBytes(StandardCharsets.UTF_8));
                entry(zip,"report.json",report.toString().getBytes(StandardCharsets.UTF_8));
                for(int i=0;i<items.length();i++) {
                    JSONObject st=items.optJSONObject(i);int n=st.optInt("number");
                    if(st.has("before_file")) entry(zip,st.optString("before_file"),image(session,n,false));
                    if(st.has("after_file")) entry(zip,st.optString("after_file"),image(session,n,true));
                }
            }
        }
    }
    private static String actionLabel(String value) { return "none".equals(value) ? "Нет действия" : value; }
    private static String actualLabel(String value) {
        if("none".equals(value))return "Действий в игре не было";
        if("executed".equals(value))return "Действие выполнено";
        if("not_dispatched".equals(value))return "Действие не отправлено";
        return "Неизвестно, было ли действие";
    }
    private static String verificationLabel(String value) {
        if("confirmed".equals(value))return "Переход подтверждён";
        if("unverified".equals(value))return "Не подтверждён";
        if("captured".equals(value))return "Кадр после сохранён; цель не подтверждена";
        if("failed".equals(value))return "Не удался";
        if("not_applicable".equals(value))return "Не требуется";
        return "Неизвестно";
    }
    private static void entry(java.util.zip.ZipOutputStream zip,String name,byte[] data) throws IOException {
        zip.putNextEntry(new java.util.zip.ZipEntry(name));zip.write(data);zip.closeEntry();
    }
    private List<String> sessionIds() throws IOException {
        String[] names = root.list(); if (names == null) throw new IOException("Каталог отчётов недоступен");
        List<String> result = new ArrayList<>();
        for (String n:names) if (validId(n) && new File(root,n).isDirectory()) result.add(n);
        Collections.sort(result); return result;
    }
    private File sessionDir(String id) throws IOException {
        if (!validId(id)) throw new IOException("Неверный отчёт");
        File dir = new File(root,id); if (!dir.isDirectory()) throw new IOException("Отчёт не найден");
        JSONObject meta = readJson(new File(dir,"session.json"));
        if (meta.optInt("schema") != 1 || !id.equals(meta.optString("id"))) throw new IOException("Отчёт повреждён");
        return dir;
    }
    private File stepDir(String id,int n) throws IOException {
        if (n <= 0 || n > MAX_STEPS) throw new IOException("Неверный номер шага");
        File dir = new File(sessionDir(id),String.format(Locale.ROOT,"%06d",n));
        if (!dir.isDirectory()) throw new IOException("Шаг не найден"); return dir;
    }
    private List<Integer> stepNumbers(File dir) throws IOException {
        String[] names=dir.list(); if(names==null)throw new IOException("Шаги недоступны");
        List<Integer> ns=new ArrayList<>(); for(String n:names) if(n.matches("[0-9]{6}") && new File(dir,n).isDirectory()) ns.add(Integer.parseInt(n));
        Collections.sort(ns); return ns;
    }
    private JSONObject readStepInfo(File dir) throws IOException { return readJson(new File(dir,"step.json")); }
    private static JSONObject readJson(File f) throws IOException {
        try { return new JSONObject(new String(read(f,MAX_JSON),StandardCharsets.UTF_8)); }
        catch(JSONException e) { throw new IOException("Повреждён файл отчёта",e); }
    }
    private static void requireText(String s) throws IOException { if(s==null || s.trim().isEmpty() || s.length()>4000) throw new IOException("Отсутствует описание шага"); }
    private static void verifyJpeg(byte[] b) throws IOException { if(b==null || b.length<4 || b.length>MAX_IMAGE || (b[0]&255)!=255 || (b[1]&255)!=216 || (b[2]&255)!=255) throw new IOException("Недопустимый кадр JPEG"); }
    private static boolean validId(String s) { return s!=null && s.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"); }
    private void capacity(long additional) throws IOException {
        if (size(root) + additional > MAX_STORE || root.getUsableSpace() < RESERVE + additional) throw new IOException("Недостаточно места для отчёта; предыдущие не удалены");
    }
    private static long size(File f) throws IOException {
        if (!f.isDirectory()) return f.length(); File[] list=f.listFiles(); if(list==null)throw new IOException("Нет доступа к отчётам");
        long total=0; for(File child:list) { total+=size(child); if(total>MAX_STORE)return total; } return total;
    }
    private static byte[] verifyImage(File dir,String name,String expected) throws IOException {
        byte[] b=read(new File(dir,name),MAX_IMAGE); verifyJpeg(b); if(expected.isEmpty() || !sha(b).equals(expected))throw new IOException("Снимок отчёта повреждён"); return b;
    }
    private static String sha(byte[] b) throws IOException {
        try { byte[] d=MessageDigest.getInstance("SHA-256").digest(b); StringBuilder s=new StringBuilder(); for(byte x:d)s.append(String.format(Locale.ROOT,"%02x",x&255)); return s.toString(); }
        catch(Exception e) { throw new IOException("SHA-256 недоступен",e); }
    }
    private static void writeNew(File f,byte[] data) throws IOException {
        if(!f.createNewFile())throw new IOException("Файл уже существует");
        try(FileOutputStream out=new FileOutputStream(f)) { out.write(data); out.flush(); out.getFD().sync(); }
    }
    private static byte[] read(File f,int limit) throws IOException {
        try(FileInputStream in=new FileInputStream(f);ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] b=new byte[8192]; int n,total=0; while((n=in.read(b))!=-1) { total+=n; if(total>limit)throw new IOException("Файл отчёта слишком большой"); out.write(b,0,n); } return out.toByteArray();
        }
    }
}
