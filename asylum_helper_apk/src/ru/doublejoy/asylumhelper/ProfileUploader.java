package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Все выгрузки Помощника — в приватный основной репозиторий. */
public final class ProfileUploader {
    static final String REPO="Slim-Sam/-Last-Asylum", BRANCH="master";
    private static final String DIR="helper_data/scans";
    private static final String REPORT_DIR="helper_data/decision_reports";
    private static final String VIDEO_DIR="helper_data/videos";
    private static final String LOG_DIR="helper_data/logs";
    private static final String SETTINGS="helper_upload_settings", SENT="helper_uploaded_files";
    private static final long MAX_TOTAL=16L*1024*1024;
    private static final String CLEANUP_PREFIX=".upload-cleanup-";
    private static final AtomicBoolean RUNNING=new AtomicBoolean(false);
    private ProfileUploader() {}
    public interface Callback { void progress(int sent,int total,String status); void done(boolean success,String text); }
    // Старые сохранённые настройки не выбираем автоматически: это может быть токен другого репозитория.
    static String token(Context c){String v=c.getSharedPreferences(SETTINGS,0).getString("verified_override","");return v.isEmpty()?BuiltinToken.value():v;}
    static boolean hasOverride(Context c){return !c.getSharedPreferences(SETTINGS,0).getString("verified_override","").isEmpty();}
    static boolean saveToken(Context c,String value){return c.getSharedPreferences(SETTINGS,0).edit().putString("verified_override",value.trim()).commit();}
    static boolean clearToken(Context c){return c.getSharedPreferences(SETTINGS,0).edit().remove("verified_override").commit();}
    public static boolean hasToken(Context c){return !token(c).isEmpty();}
    public static boolean isRunning(){return RUNNING.get();}
    private static boolean isScan(File f){String n=f.getName().toLowerCase(Locale.US);return f.isFile()&&(n.endsWith(".png")||n.endsWith(".jpg")||n.endsWith(".jpeg")||n.endsWith(".webp")||n.endsWith(".img")||n.endsWith(".mp4")||n.endsWith(".html"));} // .html — отчёт по шагам (StepJournal)
    private static boolean isVideo(File f){return isScan(f)&&f.getName().toLowerCase(Locale.US).endsWith(".mp4");}
    private static JSONObject verified(SharedPreferences p){try{return "private_v2".equals(p.getString("verified_route",""))?new JSONObject(p.getString("verified","{}")):new JSONObject();}catch(Exception e){return new JSONObject();}}
    private static Set<String> legacy(SharedPreferences p){return new HashSet<>(p.getStringSet("files",Collections.emptySet()));}
    /** Счётчик именно ожидающих отправки файлов; ранее отправленные копии не входят. */
    public static JSONArray pendingNames(Context c){
        SharedPreferences p=c.getSharedPreferences(SENT,0);JSONObject v=verified(p);
        File d=c.getExternalFilesDir("scan");File[] files=d==null?null:d.listFiles();if(files==null)throw new IllegalStateException("Папка снимков недоступна");JSONArray names=new JSONArray();
        if(files!=null)for(File f:files)if(isScan(f)&&!v.has(f.getName()))names.put(f.getName());
        addStagedPending(d,null,names);
        try {DecisionReportStore reports=reportStore(c);for(String id:reports.uploadableSessions())names.put("Отчёт "+id);
            for(int i=0;i<reports.pendingCleanupCount();i++)names.put("Отчёт: требуется восстановление после очистки");}
        catch(Exception e){throw new IllegalStateException("Отчёты недоступны",e);}
        return names;
    }
    public static int pendingCount(Context c,String category){
        SharedPreferences p=c.getSharedPreferences(SENT,0);JSONObject v=verified(p);
        File d=c.getExternalFilesDir("scan");File[] files=d==null?null:d.listFiles();int count=0;
        if(files!=null)for(File f:files)if(isScan(f)&&(category==null||f.getName().startsWith(category+"_"))&&!v.has(f.getName()))count++;
        JSONArray staged=new JSONArray();addStagedPending(d,category,staged);count+=staged.length();
        if(category==null)try {DecisionReportStore reports=reportStore(c);count+=reports.uploadableSessions().size()+reports.pendingCleanupCount();}
        catch(Exception e){return count+1;} // Unknown archive state must not look like an empty queue.
        return count;
    }
    private static void report(Handler h,Callback cb,int sent,int total,String text){h.post(()->cb.progress(sent,total,text));}
    /** Exclude upload cleanup while a manual ZIP lists and reads scan files. */
    static boolean beginManualExport(File dir)throws Exception{
        if(!RUNNING.compareAndSet(false,true))return false;
        try { if(dir==null||!dir.isDirectory())throw new Exception("папка снимков недоступна");recoverCleanupFiles(dir);return true; }
        catch(Exception|Error e){RUNNING.set(false);throw e;}
    }
    static void endManualExport(){RUNNING.set(false);}
    public static boolean start(Context ctx,Callback callback){
        if(!RUNNING.compareAndSet(false,true))return false;
        Context c=ctx.getApplicationContext();Handler h=new Handler(Looper.getMainLooper());
        new Thread(()->{
            boolean ok=false;String text;
            try{UploadResult result=upload(c,h,callback);text=result.message;ok=result.complete;}
            catch(Exception e){text="Отправка остановлена: "+(e.getMessage()==null?"ошибка сети":e.getMessage())+". Ожидает: "+pendingCount(c,null)+"; не подтверждённые снимки сохранены на устройстве.";}
            // A 16 MB video batch is held several times over (archive, Base64, JSON body). An
            // OutOfMemoryError here used to kill the whole app from this thread and never call done().
            catch(OutOfMemoryError e){text="Отправка остановлена: не хватило памяти телефона для архива. Файлы сохранены на устройстве; закрой другие приложения и повтори.";}
            finally{RUNNING.set(false);}
            final boolean result=ok;final String message=text;h.post(()->callback.done(result,message));
        },"helper-upload").start();return true;
    }
    private static final class UploadResult {
        final boolean complete; final String message;
        UploadResult(boolean complete,String message){this.complete=complete;this.message=message;}
    }
    private static UploadResult upload(Context c,Handler h,Callback cb)throws Exception{
        String token=token(c);if(token.isEmpty())throw new Exception("нет токена отправки: открой настройки GitHub");
        SharedPreferences p=c.getSharedPreferences(SENT,0);File dir=c.getExternalFilesDir("scan");
        if(dir==null||!dir.isDirectory())throw new Exception("папка снимков недоступна");
        recoverCleanupFiles(dir);
        report(h,cb,0,pendingCount(c,null),"Проверка доступа к репозиторию…");
        checkPrivate(token);
        // Старые подтверждения могли относиться к публичному репозиторию и не содержали назначения.
        // Безопаснее заново отправить оставшиеся копии в приватный, чем удалить их по старой отметке.
        if(!"private_v2".equals(p.getString("verified_route","")) &&
                !p.edit().putString("verified","{}").putString("reports_verified","{}").putString("verified_route","private_v2").commit())
            throw new Exception("не удалось обновить состояние очереди");
        // Журнал записывается ДО запроса, чтобы после обрыва выяснить результат по SHA архива.
        String journal=p.getString("inflight","");int recovered=0;String fileError="";
        if(!journal.isEmpty())try{
            JSONObject j=new JSONObject(journal);
            if(!REPO.equals(j.optString("repo",REPO))){
                // Старое видео могло попасть в публичный репозиторий: не удаляем копии,
                // а ставим их в очередь для повторной отправки в приватный.
                if(!p.edit().remove("inflight").commit())throw new Exception("не удалось обновить состояние очереди");
            }else{
                Response r=call("GET",contentsUrl(REPO,j.optString("dir",DIR),j.getString("name"))+"?ref="+BRANCH,token,null);
                if(r.code==200){if(!j.getString("sha").equals(new JSONObject(r.body).optString("sha")))throw new Exception("имя архива занято другим содержимым; файлы сохранены, проверь GitHub");recovered=j.getJSONArray("files").length();accept(p,j);}
                else if(r.code==404){if(!p.edit().remove("inflight").commit())throw new Exception("не удалось сохранить состояние очереди");}
                else throw new Exception("не удалось проверить прежнюю отправку (HTTP "+r.code+")");
            }
        }catch(Exception e){fileError="Не удалось проверить прежнюю отправку файлов: "+errorText(e);}
        cleanup(dir,p);JSONObject done=verified(p);
        File[] all=dir.listFiles();if(all==null)throw new Exception("не удалось прочитать папку снимков");
        List<File> candidates=new ArrayList<>();for(File f:all)if(isScan(f)&&!done.has(f.getName()))candidates.add(f);
        Collections.sort(candidates,(a,b)->a.getName().compareTo(b.getName()));
        int total=candidates.size(),large=0;int[] sent={0};
        for(File f:candidates)if(f.length()>MAX_TOTAL)large++;
        List<File> shots=new ArrayList<>(),vids=new ArrayList<>();for(File f:candidates){if(isVideo(f))vids.add(f);else shots.add(f);}
        if(fileError.isEmpty())try{
            sendBatch(c,h,cb,p,dir,shots,REPO,DIR,"screens","screens_","Снимки Помощника: ",sent,total,token);
        }catch(Exception e){fileError="Снимки не отправлены полностью: "+errorText(e);}
        // Пока результат предыдущего архива не выяснен, нельзя перезаписывать inflight.
        if(fileError.isEmpty())try{
            sendBatch(c,h,cb,p,dir,vids,REPO,VIDEO_DIR,"videos","videos_","Видео Помощника: ",sent,total,token);
        }catch(Exception e){fileError="Видео не отправлено полностью: "+errorText(e);}
        String reportError="";int reportsSent=0;
        if(fileError.isEmpty())try {reportsSent=sendDecisionReports(c,h,cb,p,token);}
        catch(Exception e){reportError="Полные отчёты не отправлены/очищены: "+errorText(e);}
        // Журнал — только в приватный репозиторий; ошибка не отменяет подтверждённые снимки.
        String logError="";
        try{
            checkPrivate(token);
            JSONObject logs=new JSONObject();logs.put("format",1);logs.put("description","Журнал Помощника: изменения, герои, координаты тапов, шаги решений");logs.put("created_utc_ms",System.currentTimeMillis());logs.put("profile",journalJson(c));
            String timestamp=new SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(new Date());
            String name="log_"+timestamp+"_"+UUID.randomUUID().toString().substring(0,8)+".json";
            JSONObject body=new JSONObject();body.put("message","Журнал Помощника");body.put("branch",BRANCH);body.put("content",Base64.encodeToString(logs.toString(2).getBytes(StandardCharsets.UTF_8),Base64.NO_WRAP));
            Response rl=call("PUT",contentsUrl(REPO,LOG_DIR,name),token,body.toString().getBytes(StandardCharsets.UTF_8));
            if(rl.code!=201)throw new Exception("HTTP "+rl.code);
        }catch(Exception e){logError=e.getMessage()==null?"ошибка сети":e.getMessage();}
        int cleanupFailed=cleanup(dir,p);int remains=pendingCount(c,null);
        String prefix=recovered>0?"Подтверждена прежняя порция: "+recovered+". ":"";
        String filesNote=total==0?"Новых файлов нет.":"Отправлено файлов: "+sent[0]+" из "+total+".";
        String issues=(fileError.isEmpty()?"":" "+fileError+".")
                +(reportError.isEmpty()?"":" "+reportError+".")
                +(large>0?" Слишком больших файлов: "+large+" (больше 16 МБ).":"")
                +(remains>0?" Ожидают отправки: "+remains+".":"")
                +(cleanupFailed>0?" Не удалось удалить подтверждённые копии: "+cleanupFailed+".":"");
        String logNote=logError.isEmpty()?" Журнал отправлен в приватный репозиторий.":" Журнал не отправлен: "+logError+". Повтори отправку для журнала.";
        boolean complete=fileError.isEmpty()&&reportError.isEmpty()&&large==0&&remains==0&&cleanupFailed==0&&logError.isEmpty();
        return new UploadResult(complete,prefix+filesNote+issues+logNote+(reportsSent>0?" Полных отчётов отправлено и удалено с устройства: "+reportsSent+".":"")+" Оригиналы в галерее не затронуты.");
    }
    private static DecisionReportStore reportStore(Context c)throws Exception {return new DecisionReportStore(c.getFilesDir());}
    private static JSONObject reportReceipts(SharedPreferences p)throws Exception {return new JSONObject(p.getString("reports_verified","{}"));}
    /** Full closed reports are archived in bounded parts. Summary/log upload NEVER authorizes deletion. */
    private static int sendDecisionReports(Context c,Handler h,Callback cb,SharedPreferences p,String token)throws Exception {
        DecisionReportStore store=reportStore(c);
        if(store.finishUploadedCleanup()>0)throw new Exception("Остались непроверенные файлы отчёта после очистки; они сохранены, требуется восстановление");
        int removed=0;
        for(String id:store.uploadableSessions()) {
            DecisionReportStore.UploadSnapshot snapshot=store.uploadSnapshot(id);
            for(int part=1;part<=snapshot.parts;part++) {
                String receipt=snapshot.receipt(part);
                if(reportReceipts(p).optString(receipt).matches("[0-9a-f]{64}"))continue;
                byte[] archive=store.uploadPart(snapshot,part);
                if(archive.length>MAX_TOTAL)throw new Exception("Порция отчёта слишком большая; оригинал сохранён");
                String name=receipt+".zip";
                MessageDigest git=MessageDigest.getInstance("SHA-1");git.update(("blob "+archive.length+"\0").getBytes(StandardCharsets.UTF_8));git.update(archive);
                JSONObject journal=new JSONObject().put("kind","report").put("repo",REPO).put("dir",REPORT_DIR)
                    .put("name",name).put("sha",hex(git.digest())).put("files",new JSONArray()
                        .put(new JSONObject().put("name",receipt).put("sha256",hex(MessageDigest.getInstance("SHA-256").digest(archive)))));
                if(!p.edit().putString("inflight",journal.toString()).commit())throw new Exception("Не удалось сохранить отправку отчёта");
                // Recheck privacy at every full-report archive, including retry after process death.
                checkPrivate(token);
                report(h,cb,0,snapshot.parts,"Отправляю полный отчёт: порция "+part+"/"+snapshot.parts);
                JSONObject body=new JSONObject().put("message","Полный отчёт Помощника: "+id+" "+part+"/"+snapshot.parts)
                    .put("branch",BRANCH).put("content",Base64.encodeToString(archive,Base64.NO_WRAP));
                Response response=call("PUT",contentsUrl(REPO,REPORT_DIR,name),token,body.toString().getBytes(StandardCharsets.UTF_8));
                JSONObject content=response.code==201?new JSONObject(response.body).optJSONObject("content"):null;
                if(content==null || !journal.getString("sha").equals(content.optString("sha")))
                    throw new Exception("GitHub не подтвердил архив отчёта; результат будет проверен при повторе");
                accept(p,journal);
            }
            if(!store.removeUploaded(snapshot,reportReceipts(p)))throw new Exception("Отчёт изменился или ещё используется; копия сохранена");
            removed++;
            JSONObject receipts=reportReceipts(p);List<String> obsolete=new ArrayList<>();
            java.util.Iterator<String> keys=receipts.keys();while(keys.hasNext()) {String key=keys.next();if(key.startsWith("report_"+id+"_"))obsolete.add(key);}
            for(String key:obsolete)receipts.remove(key);
            if(!p.edit().putString("reports_verified",receipts.toString()).commit())throw new Exception("Не удалось завершить очистку отметок отчёта");
        }
        return removed;
    }
    private static String errorText(Exception e){return e.getMessage()==null?"ошибка сети":e.getMessage();}
    /** Пакетная отправка одного типа файлов в один репозиторий/папку: архив + подтверждение по SHA. */
    private static void sendBatch(Context c,Handler h,Callback cb,SharedPreferences p,File dir,List<File> files,String repo,String zipDir,String entryPrefix,String archivePrefix,String messagePrefix,int[] sent,int total,String token)throws Exception{
        int index=0;
        while(index<files.size()){
            List<File> batch=new ArrayList<>();long size=0;
            while(index<files.size()){
                File f=files.get(index);long n=f.length();
                if(n>MAX_TOTAL){index++;continue;}
                if(!batch.isEmpty()&&size+n>MAX_TOTAL)break;
                batch.add(f);size+=n;index++;
            }
            if(batch.isEmpty())continue;
            report(h,cb,sent[0],total,"Создаётся архив: "+sent[0]+" из "+total+" отправлено");
            ByteArrayOutputStream raw=new ByteArrayOutputStream((int)Math.min(size+65536,MAX_TOTAL+65536));JSONArray entries=new JSONArray(),filesArr=new JSONArray();
            try(ZipOutputStream zip=new ZipOutputStream(raw)){zip.setLevel(java.util.zip.Deflater.BEST_SPEED); // JPEG/MP4 уже сжат: быстрый уровень, без лишней работы процессора

                for(File f:batch){
                    String name=f.getName();long beforeSize=f.length(),beforeTime=f.lastModified();MessageDigest digest=MessageDigest.getInstance("SHA-256");
                    JSONObject item=new JSONObject();item.put("file",entryPrefix+"/"+name);item.put("category_key",categoryFor(name));item.put("category_path",pathFor(name));item.put("file_modified_ms",beforeTime);if(name.startsWith("lesson_")){String t=lessonTitle(c,pathFor(name));if(!t.isEmpty())item.put("lesson_title",t);}entries.put(item);
                    zip.putNextEntry(new ZipEntry(entryPrefix+"/"+name));try(InputStream in=new FileInputStream(f)){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){zip.write(b,0,n);digest.update(b,0,n);}}zip.closeEntry();
                    if(!f.isFile()||f.length()!=beforeSize||f.lastModified()!=beforeTime)throw new Exception("файл изменился при создании архива: "+name);
                    JSONObject saved=new JSONObject();saved.put("name",name);saved.put("sha256",hex(digest.digest()));filesArr.put(saved);
                }
                JSONObject manifest=new JSONObject();manifest.put("format",1);manifest.put("description",entryPrefix.equals("screens")?"Снимки по выбранным категориям; проверять содержание вручную":"Видео Помощника; проверять содержание вручную");manifest.put("created_utc_ms",System.currentTimeMillis());manifest.put(entryPrefix,entries);
                if(entryPrefix.equals("screens")){
                    // 07.12 (запрос 56): журнал + сводка героев в каждой посылке снимков — отчёты дежурства до ассистента не доходили
                    try { manifest.put("profile",journalJson(c)); } catch (Exception ignored) {}
                }
                zip.putNextEntry(new ZipEntry("manifest.json"));zip.write(manifest.toString(2).getBytes(StandardCharsets.UTF_8));zip.closeEntry();
            }
            byte[] archive=raw.toByteArray();String timestamp=new SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(new Date());
            String name=archivePrefix+timestamp+"_"+UUID.randomUUID().toString().substring(0,8)+".zip";
            MessageDigest git=MessageDigest.getInstance("SHA-1");git.update(("blob "+archive.length+"\0").getBytes(StandardCharsets.UTF_8));git.update(archive);
            JSONObject j=new JSONObject();j.put("name",name);j.put("repo",repo);j.put("dir",zipDir);j.put("sha",hex(git.digest()));j.put("files",filesArr);
            if(!p.edit().putString("inflight",j.toString()).commit())throw new Exception("не удалось сохранить журнал отправки");
            // Настройки репозитория могли измениться с начала сеанса или после предыдущей порции.
            // Это сужает окно риска, но GET и PUT не являются атомарными на стороне GitHub.
            checkPrivate(token);
            report(h,cb,sent[0],total,"Отправка одним архивом: "+batch.size()+" ф., "+Math.max(1,archive.length/1024)+" КБ ("+sent[0]+" из "+total+" подтверждено)");
            JSONObject body=new JSONObject();body.put("message",messagePrefix+batch.size());body.put("branch",BRANCH);body.put("content",Base64.encodeToString(archive,Base64.NO_WRAP));
            Response r=call("PUT",contentsUrl(repo,zipDir,name),token,body.toString().getBytes(StandardCharsets.UTF_8));
            if(r.code!=201)throw new Exception("GitHub вернул HTTP "+r.code+"; при следующей попытке результат этой порции будет проверен");
            JSONObject content=new JSONObject(r.body).optJSONObject("content");
            if(content==null||!j.getString("sha").equals(content.optString("sha")))throw new Exception("GitHub не подтвердил содержимое архива; при следующей попытке оно будет проверено");
            accept(p,j);sent[0]+=batch.size();cleanup(dir,p);
            report(h,cb,sent[0],total,"Отправлено: "+sent[0]+" из "+total);
        }
    }
    /** Журнал + сводка героев (запрос 56): изменения, герои, координаты тапов, шаги решений и сессии отчётов. */
    private static JSONObject journalJson(Context c)throws Exception{
        JSONObject pr=new JSONObject();
        ProfileDb db=ProfileDb.get(c);
        pr.put("changes",db.recentChanges(30));pr.put("heroes",db.heroSummary());pr.put("taps",db.recentTaps());pr.put("steps",db.recentSteps());
        JSONArray cnnHeroes=null;
        try{
            JSONArray cnn=(JSONArray)db.getClass().getMethod("cnnVerifiedSummary").invoke(db);
            if(cnn!=null&&cnn.length()>0){pr.put("cnn_heroes",cnn);cnnHeroes=cnn;}
        }catch(Throwable ignored){}
        try{
            JSONObject route=(JSONObject)db.getClass().getMethod("routeSummary").invoke(db);
            if(route!=null&&route.length()>0){
                pr.put("route",route);
                JSONObject cs=CityStats.compute(route,cnnHeroes); // обучение, лечение, добыча, Святилище — то, что видит игрок
                if(cs!=null)pr.put("city_stats",cs);
            }
        }catch(Throwable ignored){}
        try{
            String plan=c.getSharedPreferences(OverlayService.DEMON_PLAN_PREFS,0).getString("last","");
            if(!plan.isEmpty())pr.put("demon_king_plan",new JSONObject(plan));
        }catch(Throwable ignored){}
        JSONArray dr=readDecisionReportsSummary(c);
        if(dr!=null&&dr.length()>0)pr.put("decision_reports",dr);
        try{
            Class<?> diagCls=Class.forName("ru.doublejoy.asylumhelper.CrashDiagnostics");
            JSONObject diag=(JSONObject)diagCls.getMethod("readJson",Context.class).invoke(null,c);
            if(diag!=null&&diag.length()>0)pr.put("diagnostics",diag);
        }catch(Throwable ignored){}
        return pr;
    }
    static JSONArray readDecisionReportsSummary(Context c){
        try{
            File filesDir=(File)c.getClass().getMethod("getFilesDir").invoke(c);
            if(filesDir==null)return null;
            Class<?> cls=Class.forName("ru.doublejoy.asylumhelper.DecisionReportStore");
            Object store=cls.getDeclaredConstructor(File.class).newInstance(filesDir);
            return (JSONArray)cls.getDeclaredMethod("recentSummaryJson",int.class).invoke(store,5);
        }catch(Throwable ignored){return null;}
    }
    private static JSONObject repository(String token)throws Exception{
        Response r=call("GET","https://api.github.com/repos/"+REPO,token,null);
        if(r.code==401||r.code==403||r.code==404)throw new Exception("доступ GitHub: HTTP "+r.code+"; проверь токен и его права на закрытый -Last-Asylum в настройках GitHub Помощника");
        if(r.code!=200)throw new Exception("проверка доступа GitHub: HTTP "+r.code);
        JSONObject repo=new JSONObject(r.body);
        if(!repo.optBoolean("private",false))throw new Exception("репозиторий не является приватным");
        return repo;
    }
    static void checkPrivate(String token)throws Exception{repository(token);}
    static void checkWritable(String token)throws Exception{
        JSONObject permissions=repository(token).optJSONObject("permissions");
        if(permissions==null||!permissions.optBoolean("push",false))throw new Exception("GitHub не подтвердил право записи в репозиторий");
    }
    private static String contentsUrl(String repo,String dir,String name){return "https://api.github.com/repos/"+repo+"/contents/"+dir+"/"+name;}
    /** Сначала надёжно фиксируем подтверждение, только затем разрешаем очистку. */
    private static void accept(SharedPreferences p,JSONObject j)throws Exception{
        boolean report="report".equals(j.optString("kind"));
        JSONObject v=report?reportReceipts(p):verified(p);JSONArray a=j.getJSONArray("files");for(int i=0;i<a.length();i++){JSONObject f=a.getJSONObject(i);v.put(f.getString("name"),f.getString("sha256"));}
        if(!p.edit().putString(report?"reports_verified":"verified",v.toString()).remove("inflight").commit())throw new Exception("архив подтверждён, но не удалось сохранить отметку; файлы не удалены");
    }
    private static int cleanup(File dir,SharedPreferences p)throws Exception{
        JSONObject v=verified(p);Set<String> old=legacy(p);int failed=0;
        List<String> keys=new ArrayList<>();java.util.Iterator<String> it=v.keys();while(it.hasNext())keys.add(it.next());
        for(String name:keys){
            if(!new File(name).getName().equals(name))throw new Exception("ошибка имени в журнале");
            File f=new File(dir,name);
            if(!f.exists()){v.remove(name);continue;}
            if(!f.isFile()||!v.getString(name).equals(hashFile(f))){v.remove(name);continue;} // изменённый файл остаётся в очереди
            // Isolate the path before the final hash. A concurrent publisher may
            // replace the original name, but cannot replace the isolated path.
            File stage=new File(dir,CLEANUP_PREFIX+UUID.randomUUID().toString().replace("-",""));
            if(!stage.mkdir()){failed++;continue;}
            File isolated=new File(stage,name);
            try {
                if(!f.renameTo(isolated)){failed++;continue;}
                if(!isolated.isFile()||!v.getString(name).equals(hashFile(isolated))){v.remove(name);continue;}
                if(isolated.delete())v.remove(name);else failed++;
            } finally {
                // A mismatch, failure, or interruption must never discard the file.
                // Recovery renames it to a fresh queue name without touching a replacement.
                recoverCleanupStage(dir,stage);
            }
        }
        // Старые отметки содержат только имена, без хеша. Не удалять по ним файлы:
        // повторно поставить существующие копии в очередь, даже если это создаст дубликат на GitHub.
        old.clear();
        if(!p.edit().putString("verified",v.toString()).putStringSet("files",old).commit())throw new Exception("не удалось сохранить состояние очистки");
        return failed;
    }
    private static boolean cleanupStage(File f){
        return f!=null && f.isDirectory() && f.getName().matches("\\.upload-cleanup-[0-9a-f]{32}");
    }
    /** Staged data is pending, not hidden just because the process stopped mid-cleanup. */
    private static void addStagedPending(File dir,String category,JSONArray names){
        File[] all=dir==null?null:dir.listFiles();if(all==null)return;
        for(File stage:all)if(cleanupStage(stage)){
            File[] children=stage.listFiles();
            if(children==null){if(category==null)names.put("Восстановление снимков недоступно");continue;}
            for(File f:children){
                if(isScan(f)&&(category==null||f.getName().startsWith(category+"_")))names.put("Восстановление: "+f.getName());
                else if(category==null)names.put("Неизвестный файл восстановления: "+f.getName());
            }
        }
    }
    private static void recoverCleanupFiles(File dir)throws Exception{
        File[] all=dir.listFiles();if(all==null)throw new Exception("папка снимков недоступна");
        for(File stage:all)if(cleanupStage(stage))recoverCleanupStage(dir,stage);
    }
    /** Preserve every staged file on restart, including one not confirmed as uploaded. */
    private static void recoverCleanupStage(File dir,File stage)throws Exception{
        File[] files=stage.listFiles();if(files==null)throw new Exception("не удалось прочитать папку восстановления; файлы сохранены");
        for(File src:files){
            if(!isScan(src))throw new Exception("неизвестный файл восстановления; файлы сохранены");
            String name=src.getName();int dot=name.lastIndexOf('.');
            if(dot<=0)throw new Exception("неверное имя файла восстановления");
            String stem=pathFor(name);
            if("other".equals(stem))stem=name.substring(0,dot);
            if(stem.length()>160)stem=stem.substring(0,160);
            File dst=null;
            for(int i=0;i<4;i++){
                File candidate=new File(dir,stem+"_"+System.currentTimeMillis()+"_"+UUID.randomUUID().toString().replace("-","")+name.substring(dot));
                if(!candidate.exists()){dst=candidate;break;}
            }
            if(dst==null||!src.renameTo(dst))throw new Exception("не удалось восстановить файл в очередь; оригинал сохранён");
        }
        if(!stage.delete()&&stage.exists())throw new Exception("не удалось завершить восстановление снимков");
    }
    private static String hashFile(File f)throws Exception{MessageDigest d=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(f)){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)d.update(b,0,n);}return hex(d.digest());}
    private static String hex(byte[] bytes){StringBuilder s=new StringBuilder(bytes.length*2);for(byte b:bytes)s.append(String.format(Locale.US,"%02x",b&255));return s.toString();}
    /** Полный путь подборки из имени файла: heroes_marlena_awaken_<время>_<id>.jpg → heroes_marlena_awaken. */
    static String pathFor(String name){String base=name.replaceFirst("\\.[A-Za-z0-9]+$","");int u=base.lastIndexOf('_');int t=u>0?base.lastIndexOf('_',u-1):-1;return t>0?base.substring(0,t):"other";}
    private static String categoryFor(String name){String[] keys={"lesson","heroes","buildings","troops","research","resources","gear","relics","crow_drone","era_lord","events","vip_alliance","shop"};for(String key:keys)if(name.startsWith(key+"_"))return key;return "other";}
    /** Уроки (03.12.2026): ключ lesson_<латиница>_<хеш> ↔ русское название, которое ввёл игрок; новые — первыми, до 40. */
    private static final String LESSONS="helper_lessons";
    static JSONArray lessons(Context c){try{return new JSONArray(c.getSharedPreferences(LESSONS,0).getString("list","[]"));}catch(Exception e){return new JSONArray();}}
    static void saveLesson(Context c,String key,String title){
        JSONArray old=lessons(c),list=new JSONArray();
        try{JSONObject o=new JSONObject();o.put("key",key);o.put("title",title);o.put("t",System.currentTimeMillis());list.put(o);}catch(Exception ignored){}
        for(int i=0;i<old.length()&&list.length()<40;i++){JSONObject o=old.optJSONObject(i);if(o!=null&&!key.equals(o.optString("key")))list.put(o);}
        c.getSharedPreferences(LESSONS,0).edit().putString("list",list.toString()).apply();
    }
    static String lessonTitle(Context c,String key){JSONArray a=lessons(c);for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null&&key.equals(o.optString("key")))return o.optString("title");}return "";}
    static final class Response{int code;String body;Response(int c,String b){code=c;body=b;}}
    static Response call(String method,String url,String token,byte[] body)throws Exception{
        HttpURLConnection conn=(HttpURLConnection)new URL(url).openConnection();
        try{conn.setConnectTimeout(30000);conn.setReadTimeout(120000);conn.setRequestMethod(method);conn.setRequestProperty("Authorization","Bearer "+token);conn.setRequestProperty("Accept","application/vnd.github+json");conn.setRequestProperty("X-GitHub-Api-Version","2022-11-28");conn.setRequestProperty("User-Agent","last-asylum-helper");
            if(body!=null){conn.setDoOutput(true);conn.setRequestProperty("Content-Type","application/json; charset=utf-8");conn.setFixedLengthStreamingMode(body.length);try(OutputStream out=conn.getOutputStream()){out.write(body);}}
            int code=conn.getResponseCode();InputStream in=code>=400?conn.getErrorStream():conn.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream();if(in!=null)try(InputStream i=in){byte[] b=new byte[4096];int n;while((n=i.read(b))!=-1&&out.size()<2*1024*1024)out.write(b,0,n);}
            return new Response(code,out.toString("UTF-8"));
        }finally{conn.disconnect();}
    }
}
