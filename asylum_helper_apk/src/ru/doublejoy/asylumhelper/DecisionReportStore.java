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
    private static final int MAX_STEP_JSON = 4 * 1024 * 1024; // Complete multi-page stat failure evidence.
    private static final long MAX_STORE = 256L * 1024 * 1024, RESERVE = 64L * 1024 * 1024;
    private static final int MAX_SESSIONS = 500, MAX_STEPS = 1000;
    private final File root;
    private static final java.util.Set<String> ACTIVE = new java.util.HashSet<>();
    /** Находка 42: оценка занятого места по каталогу отчётов (ключ — путь каталога), под LOCK. Раньше каждая
     * запись шага обходила ВСЁ дерево отчётов (3 раза на шаг): к концу длинного обхода это тысячи обращений к
     * диску на шаг (1.0.62: запись шага 0.35 → 1.8 с, эмулятор подвисал). Теперь точный обход один раз, дальше
     * прибавляются байты своих записей. Все записи в каталог идут через writeNew, поэтому оценка не меньше
     * настоящего размера; перед отказом «нет места» размер всегда пересчитывается точно. */
    private static final java.util.Map<String, Long> SIZE_ESTIMATE = new java.util.HashMap<>();

    DecisionReportStore(File filesDir) throws IOException {
        if (filesDir == null || !filesDir.isDirectory()) throw new IOException("Хранилище приложения недоступно");
        root = new File(filesDir.getCanonicalFile(), "decision_reports");
        if(!root.getCanonicalFile().equals(root))throw new IOException("Ссылка вместо каталога отчётов запрещена");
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
    // Process-local leases: a killed process leaves reports eligible on restart.
    String createActiveSession() throws IOException {
        synchronized(LOCK) {String id=createSession();ACTIVE.add(new File(root,id).getCanonicalPath());return id;}
    }
    void closeSession(String id) throws IOException {
        synchronized(LOCK) {if(validId(id))ACTIVE.remove(new File(root,id).getCanonicalPath());}
    }
    List<String> uploadableSessions() throws IOException {
        synchronized(LOCK) {List<String> ids=sessionIds();
            java.util.Iterator<String> it=ids.iterator();while(it.hasNext())
                if(ACTIVE.contains(new File(root,it.next()).getCanonicalPath()))it.remove();
            return ids;}
    }

    /** Full raw archive, including pending/crashed steps and staged evidence, not a summary. */
    static final class UploadSnapshot {
        final String session,fingerprint;final JSONArray files;final int parts;
        UploadSnapshot(String session,String fingerprint,JSONArray files,int parts) {
            this.session=session;this.fingerprint=fingerprint;this.files=files;this.parts=parts;
        }
        String receipt(int part) {return "report_"+session+"_"+fingerprint+"_"+part;}
    }
    private static final int UPLOAD_PART_BYTES=12*1024*1024;
    UploadSnapshot uploadSnapshot(String id) throws IOException {
        synchronized(LOCK) {
            File dir=sessionDir(id);if(ACTIVE.contains(dir.getCanonicalPath()))throw new IOException("Отчёт ещё записывается");
            return snapshotDirectory(id,dir);
        }
    }
    private UploadSnapshot snapshotDirectory(String id,File dir) throws IOException {
        if(!dir.isDirectory() || !dir.getCanonicalFile().equals(dir.getAbsoluteFile()))throw new IOException("Каталог отчёта недоступен");
        JSONArray files=new JSONArray();collectUploadFiles(dir,dir,files);
        long bytes=0;int part=1;
        try {for(int i=0;i<files.length();i++) {JSONObject f=files.getJSONObject(i);long n=f.getLong("size");
            if(n>UPLOAD_PART_BYTES)throw new IOException("Файл отчёта превышает размер порции");
            if(bytes>0 && bytes+n>UPLOAD_PART_BYTES) {part++;bytes=0;}
            f.put("part",part);bytes+=n;
        }}catch(JSONException e){throw new IOException("Не удалось составить архив отчёта",e);}
        return new UploadSnapshot(id,sha(files.toString().getBytes(StandardCharsets.UTF_8)),files,part);
    }
    private static void collectUploadFiles(File base,File dir,JSONArray files) throws IOException {
        File[] children=dir.listFiles();if(children==null)throw new IOException("Файлы отчёта недоступны");
        java.util.Arrays.sort(children,(a,b)->a.getName().compareTo(b.getName()));
        for(File f:children) {
            if(!f.getCanonicalFile().equals(f.getAbsoluteFile()) || !f.getCanonicalPath().startsWith(base.getCanonicalPath()+File.separator))
                throw new IOException("Ссылка за пределы отчёта запрещена");
            if(f.isDirectory())collectUploadFiles(base,f,files);
            else if(f.isFile())try {
                long size=f.length();if(size>UPLOAD_PART_BYTES)throw new IOException("Файл отчёта слишком большой");
                byte[] b=read(f,UPLOAD_PART_BYTES);
                files.put(new JSONObject().put("path",base.toURI().relativize(f.toURI()).getPath())
                    .put("size",b.length).put("sha256",sha(b)));
            }catch(JSONException e){throw new IOException("Не удалось прочитать отчёт",e);}
            else throw new IOException("Необычный файл отчёта");
        }
    }
    byte[] uploadPart(UploadSnapshot snapshot,int part) throws IOException {
        synchronized(LOCK) {
            if(part<1 || part>snapshot.parts)throw new IOException("Неверная порция отчёта");
            File dir=sessionDir(snapshot.session);
            if(ACTIVE.contains(dir.getCanonicalPath()))throw new IOException("Отчёт ещё записывается");
            ByteArrayOutputStream raw=new ByteArrayOutputStream();
            try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(raw)) {
                zip.setLevel(java.util.zip.Deflater.BEST_SPEED);
                JSONObject manifest=new JSONObject().put("schema",1).put("session",snapshot.session)
                    .put("snapshot_sha256",snapshot.fingerprint).put("part",part).put("parts",snapshot.parts).put("files",snapshot.files);
                entry(zip,"manifest.json",manifest.toString().getBytes(StandardCharsets.UTF_8));
                for(int i=0;i<snapshot.files.length();i++) {
                    JSONObject f=snapshot.files.getJSONObject(i);if(f.getInt("part")!=part)continue;
                    File file=new File(dir,f.getString("path"));
                    if(!file.getCanonicalFile().equals(file.getAbsoluteFile()) || !file.getCanonicalPath().startsWith(dir.getCanonicalPath()+File.separator))
                        throw new IOException("Неверный путь отчёта");
                    byte[] b=read(file,UPLOAD_PART_BYTES);
                    if(b.length!=f.getLong("size") || !sha(b).equals(f.getString("sha256")))throw new IOException("Отчёт изменился при отправке");
                    entry(zip,"raw/"+f.getString("path"),b);
                }
            }catch(JSONException e){throw new IOException("Не удалось собрать порцию отчёта",e);}
            return raw.toByteArray();
        }
    }
    /** Caller supplies only durable private-upload receipts, one for EVERY part. */
    boolean removeUploaded(UploadSnapshot snapshot,JSONObject receipts) throws IOException {
        synchronized(LOCK) {
            for(int n=1;n<=snapshot.parts;n++)if(!receipts.optString(snapshot.receipt(n)).matches("[0-9a-f]{64}"))return false;
            File dir=sessionDir(snapshot.session);if(ACTIVE.contains(dir.getCanonicalPath()))return false;
            if(!uploadSnapshot(snapshot.session).fingerprint.equals(snapshot.fingerprint))return false;
            File tombstone=new File(root,".uploaded-"+snapshot.session+"_"+snapshot.fingerprint);
            if(tombstone.exists() || !dir.renameTo(tombstone))throw new IOException("Не удалось начать очистку отправленного отчёта");
            // The source may have been replaced after the first snapshot. Preserve
            // the quarantined tree if it no longer matches the confirmed archive.
            UploadSnapshot checked=snapshotDirectory(snapshot.session,tombstone);
            if(!checked.fingerprint.equals(snapshot.fingerprint))return false;
            java.util.Map<String,JSONObject> expected=new java.util.HashMap<>();
            try {for(int i=0;i<checked.files.length();i++) {JSONObject f=checked.files.getJSONObject(i);expected.put(f.getString("path"),f);}}
            catch(JSONException e){throw new IOException("Не удалось проверить состав отчёта",e);}
            SIZE_ESTIMATE.remove(root.getPath()); // large deletion: re-measure once on the next write
            deleteUploadedTree(tombstone,tombstone,expected);return true;
        }
    }
    /** Interrupted cleanup is not proof that every remaining byte was uploaded.
     * Restore readable sessions for re-check/re-upload; keep all other data in place. */
    int finishUploadedCleanup() throws IOException {
        synchronized(LOCK) {
            File[] dirs=root.listFiles();if(dirs==null)throw new IOException("Отчёты недоступны");
            int unresolved=0;
            for(File f:dirs)if(f.getName().startsWith(".uploaded-")) {
                String name=f.getName().substring(10);int split=name.indexOf('_');
                if(split<=0 || !validId(name.substring(0,split)) || !name.substring(split+1).matches("[0-9a-f]{64}")) {unresolved++;continue;}
                String id=name.substring(0,split);File dest=new File(root,id);
                try {
                    if(!f.isDirectory() || !f.getCanonicalFile().equals(f.getAbsoluteFile())
                            || !dest.getCanonicalFile().equals(dest.getAbsoluteFile()) || dest.exists()) {unresolved++;continue;}
                    File metadata=new File(f,"session.json");
                    if(!metadata.getCanonicalFile().equals(metadata.getAbsoluteFile())) {unresolved++;continue;}
                    JSONObject meta=readJson(metadata);
                    if(meta.optInt("schema")!=1 || !id.equals(meta.optString("id")) || !f.renameTo(dest))unresolved++;
                } catch(IOException e) {unresolved++;}
            }
            return unresolved;
        }
    }
    int pendingCleanupCount() throws IOException {
        synchronized(LOCK) {
            String[] names=root.list();if(names==null)throw new IOException("Отчёты недоступны");
            int count=0;for(String name:names)if(name.startsWith(".uploaded-"))count++;
            return count;
        }
    }
    private void deleteUploadedTree(File base,File file,java.util.Map<String,JSONObject> expected) throws IOException {
        if(!file.getCanonicalFile().equals(file.getAbsoluteFile()) || !file.getCanonicalPath().startsWith(root.getCanonicalPath()+File.separator))
            throw new IOException("Очистка за пределами отчётов запрещена");
        if(!file.exists())return;
        if(file.isDirectory()) {
            File[] children=file.listFiles();if(children==null)throw new IOException("Очистка недоступна");
            for(File child:children)deleteUploadedTree(base,child,expected);
        } else {
            if(!file.isFile())throw new IOException("Неизвестный файл отчёта сохранён");
            String path=base.toURI().relativize(file.toURI()).getPath();JSONObject original=expected.get(path);
            if(original==null)throw new IOException("Неподтверждённый файл отчёта сохранён");
            try {
                byte[] bytes=read(file,UPLOAD_PART_BYTES);
                if(bytes.length!=original.getLong("size") || !sha(bytes).equals(original.getString("sha256")))
                    throw new IOException("Изменённый файл отчёта сохранён");
            } catch(JSONException e) {throw new IOException("Не удалось проверить файл отчёта",e);}
        }
        if(!file.delete())throw new IOException("Не удалось удалить отправленный отчёт");
    }

    /** Commit the before-frame and plan BEFORE any game action is dispatched. */
    int begin(String session, byte[] before, int width, int height, String seen, String decision,
              String action, String target) throws IOException {
        return begin(session,before,width,height,seen,decision,action,target,null);
    }
    /** Diagnostic is committed atomically with BEFORE, before any recovery gesture. */
    int begin(String session, byte[] before, int width, int height, String seen, String decision,
              String action, String target, JSONObject statReadError) throws IOException {
        return begin(session,before,width,height,seen,decision,action,target,statReadError,null);
    }
    /** Planned gesture geometry in normalized screen coordinates, committed with BEFORE.
     * Without it an unexpected jump (card -> WORLD_MAP/CITY) cannot be attributed to a
     * mis-aimed tap versus a game-side reset. Only tap/swipe may carry geometry. */
    static JSONObject gestureGeometry(String action, float x0, float y0, float x1, float y1, long durationMs) {
        if(!"tap".equals(action) && !"swipe".equals(action))return null;
        float[] v={x0,y0,x1,y1};
        for(float f:v)if(Float.isNaN(f) || Float.isInfinite(f) || f<0f || f>1f)return null;
        if(durationMs<=0 || durationMs>60000L)return null;
        try {
            return new JSONObject().put("x0",round4(x0)).put("y0",round4(y0))
                .put("x1",round4(x1)).put("y1",round4(y1)).put("duration_ms",durationMs);
        } catch(JSONException e) { return null; }
    }
    private static double round4(float f) { return Math.round(f*10000.0)/10000.0; }
    int begin(String session, byte[] before, int width, int height, String seen, String decision,
              String action, String target, JSONObject statReadError, JSONObject gesture) throws IOException {
        synchronized (LOCK) {
            File dir = sessionDir(session); verifyJpeg(before);
            if (width <= 0 || height <= 0 || width > 10000 || height > 10000) throw new IOException("Неверный размер кадра");
            requireText(seen); requireText(decision); requireText(action); requireText(target);
            int last = lastStepNumber(dir);
            if (last > 0) {
                File previous = new File(dir, String.format(Locale.ROOT, "%06d", last));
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
            int number = last + 1;
            if (number > MAX_STEPS) throw new IOException("Достигнут предел шагов; старые не удалены");
            capacity(before.length + MAX_JSON);
            String step = String.format(Locale.ROOT, "%06d", number);
            File stage = new File(dir, ".step-" + UUID.randomUUID()), dest = new File(dir, step);
            if (dest.exists() || !stage.mkdir()) throw new IOException("Не удалось создать шаг");
            try {
                JSONObject info = new JSONObject().put("number", number).put("created_ms", System.currentTimeMillis())
                    .put("width", width).put("height", height).put("seen", seen).put("decision", decision)
                    .put("planned_action", action).put("target", target).put("before_sha256", sha(before));
                if (statReadError!=null) info.put("stat_read_error",new JSONObject(statReadError.toString()));
                if (gesture!=null) {
                    if(!"tap".equals(action) && !"swipe".equals(action))throw new IOException("Координаты жеста допустимы только для нажатия или свайпа");
                    for(String k:new String[]{"x0","y0","x1","y1"}) {
                        double c=gesture.optDouble(k,Double.NaN);
                        if(Double.isNaN(c) || c<0 || c>1)throw new IOException("Неверные координаты жеста");
                    }
                    info.put("gesture",new JSONObject(gesture.toString()));
                }
                byte[] json=info.toString().getBytes(StandardCharsets.UTF_8);
                if(json.length>MAX_STEP_JSON)throw new IOException("Диагностика шага превышает допустимый размер; продолжение запрещено");
                capacity(before.length+json.length);
                writeNew(new File(stage, "before.jpg"), before);
                writeNew(new File(stage, "step.json"), json);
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
        pruneConfirmedImages(session, number, expectedScene, "expected_next_step_observed");
    }
    void pruneConfirmedImages(String session, int number, String expectedScene, String reason) throws IOException {
        pruneConfirmedImages(session, number, expectedScene, reason, null);
    }
    void pruneConfirmedImages(String session, int number, String expectedScene, String reason, String hero) throws IOException {
        if (!"expected_next_step_observed".equals(reason) && !"completed_hero_verified".equals(reason))
            throw new IOException("Недопустимое основание очистки");
        requireText(expectedScene);
        pruneImages(session, number, reason, expectedScene, hero);
    }
    /** Находка 40: шаг героя, который целиком прочитан и записан в базу. Его собственный кадр «после»
     * мог остаться без проверки («captured») — успех доказан завершённым и сохранённым героем. */
    void pruneCompletedHeroSegment(String session, int number, String hero) throws IOException {
        requireText(hero);
        pruneImages(session, number, "completed_hero_segment", null, hero);
    }
    private void pruneImages(String session, int number, String reason, String expectedScene, String hero) throws IOException {
        synchronized (LOCK) {
            File dir = stepDir(session, number);
            JSONObject out = readJson(new File(dir, "outcome/outcome.json"));
            if (!prunableOutcome(reason, out))
                throw new IOException("Неподтверждённый шаг нельзя очищать");
            File marker = new File(dir, "images_pruned.json");
            if (!marker.isFile()) {
                // Verify originals before recording the intentional removal (not silent corruption).
                JSONObject info = readStepInfo(dir);
                verifyImage(dir, "before.jpg", info.optString("before_sha256"));
                verifyImage(new File(dir, "outcome"), "after.jpg", out.optString("after_sha256"));
                File stage = new File(dir, ".prune-" + UUID.randomUUID());
                try {
                    JSONObject proof = new JSONObject().put("reason", reason).put("created_ms", System.currentTimeMillis());
                    if (expectedScene != null) proof.put("expected_scene", expectedScene);
                    if (hero != null && !hero.isEmpty()) proof.put("hero", hero);
                    writeNew(stage, proof.toString().getBytes(StandardCharsets.UTF_8));
                } catch (JSONException e) { throw new IOException("Не удалось записать очистку", e); }
                if (!stage.renameTo(marker)) throw new IOException("Не удалось сохранить отметку очистки");
            }
            if (!imagesPruned(dir)) throw new IOException("Не подтверждена отметка очистки");
            // A marker may predate an interruption. Verify ALL remaining images
            // before deleting either one; missing files can be from an earlier pass.
            JSONObject info = readStepInfo(dir);
            File before = new File(dir, "before.jpg"), afterDir = new File(dir, "outcome");
            File after = new File(afterDir, "after.jpg");
            if (before.exists()) verifyImage(dir, "before.jpg", info.optString("before_sha256"));
            if (after.exists()) verifyImage(afterDir, "after.jpg", out.optString("after_sha256"));
            long removedBytes = (before.exists() ? before.length() : 0L) + (after.exists() ? after.length() : 0L);
            deleteImage(before);
            deleteImage(after);
            Long est = SIZE_ESTIMATE.get(root.getPath());
            if (est != null) SIZE_ESTIMATE.put(root.getPath(), Math.max(0L, est - removedBytes));
        }
    }
    /** Only an executed gesture with a saved after-frame. A next-frame proof needs "confirmed";
     * a completed hero also covers its unchecked ("captured") steps. Failed/pending steps never. */
    private static boolean prunableOutcome(String reason, JSONObject out) {
        if (!"executed".equals(out.optString("actual"))) return false;
        String v = out.optString("verification");
        if ("confirmed".equals(v)) return true;
        return "completed_hero_segment".equals(reason) && "captured".equals(v);
    }
    private static void deleteImage(File f) throws IOException {
        if (f.exists() && !f.delete()) throw new IOException("Не удалось удалить подтверждённый снимок");
    }
    private static void requirePrunedImagesAbsent(File dir) throws IOException {
        if (new File(dir,"before.jpg").exists() || new File(dir,"outcome/after.jpg").exists())
            throw new IOException("Очистка снимков не завершена; оставшиеся файлы сохранены");
    }
    private boolean imagesPruned(File dir) throws IOException {
        File marker = new File(dir, "images_pruned.json");
        if (!marker.isFile()) return false;
        JSONObject proof = readJson(marker);
        JSONObject out = readJson(new File(dir, "outcome/outcome.json"));
        String reason = proof.optString("reason");
        boolean proofOk;
        if ("completed_hero_segment".equals(reason)) proofOk = !proof.optString("hero").isEmpty();
        else proofOk = ("expected_next_step_observed".equals(reason) || "completed_hero_verified".equals(reason))
            && !proof.optString("expected_scene").isEmpty();
        if (!proofOk || !prunableOutcome(reason, out))
            throw new IOException("Неверная отметка очистки снимков");
        return true;
    }
    /** Reason recorded in a valid pruning marker, or null. */
    private String prunedReason(File dir) throws IOException {
        if (!imagesPruned(dir)) return null;
        return readJson(new File(dir, "images_pruned.json")).optString("reason");
    }
    static String prunedLabel(String reason) {
        if ("completed_hero_segment".equals(reason) || "completed_hero_verified".equals(reason))
            return "Удалён: герой целиком прочитан и записан в базу";
        return "Удалён: ожидаемый результат подтверждён на следующем шаге";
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
                String prunedReason = prunedReason(stepDir);
                boolean pruned = prunedReason != null;
                if (pruned) requirePrunedImagesAbsent(stepDir);
                else verifyImage(stepDir, "before.jpg", step.optString("before_sha256"));
                File outcome = new File(stepDir,"outcome");
                try {
                    if (outcome.isDirectory()) {
                        JSONObject result = readJson(new File(outcome,"outcome.json"));
                        if (!pruned && result.has("after_sha256")) verifyImage(outcome,"after.jpg",result.optString("after_sha256"));
                        step.put("outcome",result);
                    } else step.put("pending",true);
                    if (pruned) { step.put("images_pruned", true); step.put("images_pruned_reason", prunedReason); }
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
            if (imagesPruned(stepDir)) {
                requirePrunedImagesAbsent(stepDir);
                throw new IOException("Снимки успешного шага удалены по настройке скрипта");
            }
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
                    text.append("Шаг ").append(n).append("\nСнимок до: ").append(pruned ? prunedLabel(st.optString("images_pruned_reason")) : before)
                        .append("\nЧто увидено: ").append(st.optString("seen"))
                        .append("\nВывод: ").append(st.optString("decision"))
                        .append("\nПлан: ").append(actionLabel(st.optString("planned_action")))
                        .append("\nЦель: ").append(st.optString("target"));
                    JSONObject g=st.optJSONObject("gesture");
                    if(g!=null) text.append(String.format(Locale.ROOT,"\nЖест: (%.4f, %.4f) → (%.4f, %.4f), %d мс",
                        g.optDouble("x0"),g.optDouble("y0"),g.optDouble("x1"),g.optDouble("y1"),g.optLong("duration_ms")));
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
        File dir = new File(root,id);
        if(!dir.getCanonicalFile().equals(dir.getAbsoluteFile()))throw new IOException("Ссылка вместо отчёта запрещена");
        if (!dir.isDirectory()) throw new IOException("Отчёт не найден");
        JSONObject meta = readJson(new File(dir,"session.json"));
        if (meta.optInt("schema") != 1 || !id.equals(meta.optString("id"))) throw new IOException("Отчёт повреждён");
        return dir;
    }
    private File stepDir(String id,int n) throws IOException {
        if (n <= 0 || n > MAX_STEPS) throw new IOException("Неверный номер шага");
        File dir = new File(sessionDir(id),String.format(Locale.ROOT,"%06d",n));
        if (!dir.isDirectory()) throw new IOException("Шаг не найден"); return dir;
    }
    /** Highest step number with one directory listing (no stat per step); falls back to the full scan. */
    private int lastStepNumber(File dir) throws IOException {
        String[] names=dir.list(); if(names==null)throw new IOException("Шаги недоступны");
        int best=0; for(String n:names) if(n.length()==6 && n.matches("[0-9]{6}")) best=Math.max(best,Integer.parseInt(n));
        if(best>0 && !new File(dir,String.format(Locale.ROOT,"%06d",best)).isDirectory()) {
            List<Integer> ns=stepNumbers(dir); return ns.isEmpty()?0:ns.get(ns.size()-1);
        }
        return best;
    }
    private List<Integer> stepNumbers(File dir) throws IOException {
        String[] names=dir.list(); if(names==null)throw new IOException("Шаги недоступны");
        List<Integer> ns=new ArrayList<>(); for(String n:names) if(n.matches("[0-9]{6}") && new File(dir,n).isDirectory()) ns.add(Integer.parseInt(n));
        Collections.sort(ns); return ns;
    }
    private JSONObject readStepInfo(File dir) throws IOException {
        try {return new JSONObject(new String(read(new File(dir,"step.json"),MAX_STEP_JSON),StandardCharsets.UTF_8));}
        catch(JSONException e){throw new IOException("Не удалось прочитать шаг отчёта",e);}
    }
    private static JSONObject readJson(File f) throws IOException {
        try { return new JSONObject(new String(read(f,MAX_JSON),StandardCharsets.UTF_8)); }
        catch(JSONException e) { throw new IOException("Повреждён файл отчёта",e); }
    }
    private static void requireText(String s) throws IOException { if(s==null || s.trim().isEmpty() || s.length()>4000) throw new IOException("Отсутствует описание шага"); }
    private static void verifyJpeg(byte[] b) throws IOException { if(b==null || b.length<4 || b.length>MAX_IMAGE || (b[0]&255)!=255 || (b[1]&255)!=216 || (b[2]&255)!=255) throw new IOException("Недопустимый кадр JPEG"); }
    private static boolean validId(String s) { return s!=null && s.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"); }
    private void capacity(long additional) throws IOException {
        synchronized (LOCK) {
            String key = root.getPath();
            Long est = SIZE_ESTIMATE.get(key);
            // Exact walk only for the first write of the process or at the limit (the estimate may be high).
            if (est == null || est + additional > MAX_STORE) { est = size(root); SIZE_ESTIMATE.put(key, est); }
            if (est + additional > MAX_STORE || root.getUsableSpace() < RESERVE + additional) throw new IOException("Недостаточно места для отчёта; предыдущие не удалены");
        }
    }
    /** Counted BEFORE the write: a failed partial file can only make the estimate higher, never lower. */
    private void noteWrite(long bytes) {
        synchronized (LOCK) {
            Long est = SIZE_ESTIMATE.get(root.getPath());
            if (est != null) SIZE_ESTIMATE.put(root.getPath(), est + bytes);
        }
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
    private void writeNew(File f,byte[] data) throws IOException {
        if(!f.createNewFile())throw new IOException("Файл уже существует");
        noteWrite(data.length);
        try(FileOutputStream out=new FileOutputStream(f)) { out.write(data); out.flush(); out.getFD().sync(); }
    }
    private static byte[] read(File f,int limit) throws IOException {
        try(FileInputStream in=new FileInputStream(f);ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] b=new byte[8192]; int n,total=0; while((n=in.read(b))!=-1) { total+=n; if(total>limit)throw new IOException("Файл отчёта слишком большой"); out.write(b,0,n); } return out.toByteArray();
        }
    }
}
