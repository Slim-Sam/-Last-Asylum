package ru.doublejoy.asylumhelper;
import android.content.*;
import com.sun.net.httpserver.*;
import java.io.*;import java.net.*;import java.nio.charset.StandardCharsets;import java.nio.file.*;import java.security.*;import java.util.*;import java.util.concurrent.*;import org.json.*;
public class UploadTest {
 static class P implements SharedPreferences {Map<String,Object> m=new HashMap<>();public String getString(String k,String d){return (String)m.getOrDefault(k,d);} @SuppressWarnings("unchecked") public Set<String> getStringSet(String k,Set<String>d){return (Set<String>)m.getOrDefault(k,d);}public boolean getBoolean(String k,boolean d){return (boolean)m.getOrDefault(k,d);}public Editor edit(){return new E();}class E implements Editor{Map<String,Object> changes=new HashMap<>();Set<String> removals=new HashSet<>();public Editor putBoolean(String k,boolean v){changes.put(k,v);return this;}public Editor putString(String k,String v){changes.put(k,v);return this;}public Editor putStringSet(String k,Set<String> v){changes.put(k,new HashSet<>(v));return this;}public Editor remove(String k){removals.add(k);return this;}public boolean commit(){for(String k:removals)m.remove(k);m.putAll(changes);return true;}public void apply(){commit();}}}
 static class C extends Context {final File d;final Map<String,P> ps=new HashMap<>();C(File d){this.d=d;}public Context getApplicationContext(){return this;}public File getExternalFilesDir(String s){return d;}public File getFilesDir(){return d;}public SharedPreferences getSharedPreferences(String n,int m){return ps.computeIfAbsent(n,k->new P());}}
 static Map<String,String> archives=new HashMap<>();static Map<String,byte[]> archiveData=new HashMap<>();static int putCount=0,failAt=0,dropBeforeAt=0;static boolean privateRepo=true,failLog=false,failRecovery=false;static int logs=0,reports=0,publicReads=0,privateChecks=0,privateUntil=Integer.MAX_VALUE;static File mutate=null;static int accessCode=200;static String lastAuth="";static volatile String lastReport="";
 static String sha(byte[] b)throws Exception{MessageDigest d=MessageDigest.getInstance("SHA-1");d.update(("blob "+b.length+"\0").getBytes(StandardCharsets.UTF_8));byte[] h=d.digest(b);StringBuilder x=new StringBuilder();for(byte v:h)x.append(String.format("%02x",v&255));return x.toString();}
 static void respond(HttpExchange e,int code,String s)throws Exception{byte[] b=s.getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(code,b.length);try(OutputStream o=e.getResponseBody()){o.write(b);}}
 static void handler(HttpExchange e){try{String path=e.getRequestURI().getPath();lastAuth=e.getRequestHeaders().getFirst("Authorization");if(path.startsWith("/repos/Slim-Sam/Double-joy"))publicReads++;if(path.contains("/contents/helper_data/") && !path.startsWith("/repos/Slim-Sam/-Last-Asylum/"))throw new AssertionError("all helper uploads must be private");if(path.contains("/contents/helper_data/reports/")){lastReport=new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);reports++;respond(e,201,"{}");return;}if(path.contains("/contents/helper_data/logs/")){check(path.startsWith("/repos/Slim-Sam/-Last-Asylum/"),"journal must be private");logs++;JSONObject req=new JSONObject(new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));JSONObject log=new JSONObject(new String(java.util.Base64.getDecoder().decode(req.getString("content")),StandardCharsets.UTF_8));check(log.getJSONObject("profile").has("steps"),"profile data");respond(e,failLog?403:201,"{}");return;}if(!path.contains("/contents/")){if(path.equals("/repos/Slim-Sam/-Last-Asylum"))privateChecks++;if(accessCode!=200){respond(e,accessCode,"{}");return;}respond(e,200,"{\"private\":"+(privateRepo && privateChecks<=privateUntil)+",\"permissions\":{\"push\":true}}");return;}String name=path.substring(path.lastIndexOf('/')+1);if(e.getRequestMethod().equals("GET")){if(failRecovery){respond(e,503,"{}");return;}String hash=archives.get(name);respond(e,hash==null?404:200,hash==null?"{}":new JSONObject().put("sha",hash).toString());return;}JSONObject req=new JSONObject(new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));byte[] zip=java.util.Base64.getDecoder().decode(req.getString("content"));String hash=sha(zip);putCount++;if(putCount==dropBeforeAt){respond(e,503,"{}");return;}archives.put(name,hash);archiveData.put(name,zip);if(mutate!=null){try(FileOutputStream f=new FileOutputStream(mutate)){f.write(new byte[]{1,2,3,4,5,6,7});}mutate=null;}if(putCount==failAt){respond(e,503,"{}");return;}respond(e,201,new JSONObject().put("content",new JSONObject().put("sha",hash)).toString());}catch(Exception x){x.printStackTrace();try{respond(e,500,"{}");}catch(Exception ignored){}}}
 static void check(boolean x,String m){if(!x)throw new AssertionError(m);}
 static boolean archived(byte[] expected)throws Exception{for(byte[] zip:archiveData.values())try(java.util.zip.ZipInputStream z=new java.util.zip.ZipInputStream(new ByteArrayInputStream(zip))){java.util.zip.ZipEntry e;while((e=z.getNextEntry())!=null)if(e.getName().startsWith("screens/")&&Arrays.equals(z.readAllBytes(),expected))return true;}return false;}

 static boolean archivedReport(byte[] expected)throws Exception{for(byte[] zip:archiveData.values())try(java.util.zip.ZipInputStream z=new java.util.zip.ZipInputStream(new ByteArrayInputStream(zip))){java.util.zip.ZipEntry e;while((e=z.getNextEntry())!=null)if(e.getName().equals("raw/recovered.bin")&&Arrays.equals(z.readAllBytes(),expected))return true;}return false;}
 static void file(File d,String n,int bytes)throws Exception{try(OutputStream o=new FileOutputStream(new File(d,n))){byte[] b=new byte[8192];for(int i=0;i<bytes;){int k=Math.min(b.length,bytes-i);o.write(b,0,k);i+=k;}}}
 static class Result implements ProfileUploader.Callback{boolean ok;String text;List<String> progress=new ArrayList<>();CountDownLatch latch=new CountDownLatch(1);public void progress(int n,int total,String s){progress.add(n+"/"+total+" "+s);}public void done(boolean success,String msg){ok=success;text=msg;latch.countDown();}}
 static Result run(C c)throws Exception{Result r=new Result();check(ProfileUploader.start(c,r),"already running");check(r.latch.await(60,TimeUnit.SECONDS),"timeout");return r;}
 public static void main(String[]args)throws Exception{
  HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",19148),0);server.createContext("/",UploadTest::handler);server.start();
  try{
   File d=Files.createTempDirectory("uploadtest").toFile();C c=new C(d);
   // Finding 25: an OutOfMemoryError while building a large archive must end the upload with done(false)
   // and release the running flag, not escape the worker thread (which killed the app without a result).
   File oomDir=Files.createTempDirectory("upload-oom").toFile();
   C oomCtx=new C(oomDir){int calls;public File getExternalFilesDir(String s){if(++calls==1)throw new OutOfMemoryError("test");return super.getExternalFilesDir(s);}};
   Result oom=run(oomCtx);
   check(!oom.ok && oom.text.contains("памяти") && !ProfileUploader.isRunning(),"OOM ends upload with done(false) and frees the flag: "+oom.text);
   // Simulate process death after an uploaded path was moved to a cleanup quarantine.
   File restartDir=Files.createTempDirectory("upload-cleanup-restart").toFile();C restartCtx=new C(restartDir);
   File stage=new File(restartDir,".upload-cleanup-0123456789abcdef0123456789abcdef");check(stage.mkdir(),"quarantine directory");
   byte[] isolated={9,8,7},replacement={6,5,4};Files.write(new File(stage,"heroes_race.jpg").toPath(),isolated);Files.write(new File(restartDir,"heroes_race.jpg").toPath(),replacement);
   check(ProfileUploader.pendingCount(restartCtx,null)==2 && ProfileUploader.pendingNames(restartCtx).length()==2,"isolated file and replacement both visible in pending queue");
   Result recoveredStage=run(restartCtx);
   check(recoveredStage.ok && ProfileUploader.pendingCount(restartCtx,null)==0,"interrupted cleanup recovered and sent");
   check(archived(isolated)&&archived(replacement),"both distinct byte sequences archived without overwriting");
   check(!stage.exists(),"empty quarantine removed only after recovery");
   File namedStage=new File(restartDir,".upload-cleanup-33333333333333333333333333333333");check(namedStage.mkdir(),"named stage");
   Files.write(new File(namedStage,"heroes_marlena_awaken_12345678_abcdef12.jpg").toPath(),new byte[]{5});
   check(ProfileUploader.beginManualExport(restartDir),"recover named stage");ProfileUploader.endManualExport();
   File[] restored=restartDir.listFiles((dir,name)->name.endsWith(".jpg"));
   check(restored.length==1&&ProfileUploader.pathFor(restored[0].getName()).equals("heroes_marlena_awaken"),"recovered file retains collection path");
   restored[0].delete(); // test fixture only
   archives.clear();archiveData.clear();putCount=0;privateChecks=0;logs=0;

   // Manual export first recovers interrupted cleanup and excludes concurrent upload.
   File exportDir=Files.createTempDirectory("upload-cleanup-export").toFile();C exportCtx=new C(exportDir);
   File exportStage=new File(exportDir,".upload-cleanup-11111111111111111111111111111111");check(exportStage.mkdir(),"export stage");
   Files.write(new File(exportStage,"heroes_export.jpg").toPath(),new byte[]{2,4,6});
   check(ProfileUploader.beginManualExport(exportDir),"manual export acquires scan ownership");
   check(!exportStage.exists()&&ProfileUploader.pendingCount(exportCtx,null)==1,"manual export recovers staged file before listing");
   check(!ProfileUploader.start(exportCtx,new Result()),"upload blocked while manual export owns scan files");
   ProfileUploader.endManualExport();Result exportRetry=run(exportCtx);check(exportRetry.ok&&archived(new byte[]{2,4,6}),"upload works after export releases ownership");
   archives.clear();archiveData.clear();putCount=0;privateChecks=0;logs=0;
   File errorDir=Files.createTempDirectory("upload-cleanup-unknown").toFile();C errorCtx=new C(errorDir);
   File badStage=new File(errorDir,".upload-cleanup-22222222222222222222222222222222");check(badStage.mkdir(),"bad stage");
   File unknown=new File(badStage,"unknown.bin");Files.write(unknown.toPath(),new byte[]{3,1,4});
   check(ProfileUploader.pendingCount(errorCtx,null)>0,"unknown quarantine data does not appear empty");
   boolean recoveryFailed=false;try{ProfileUploader.beginManualExport(errorDir);}catch(Exception ex){recoveryFailed=true;}
   check(recoveryFailed&&unknown.exists(),"unexpected quarantine data is preserved and blocks export");
   check(!ProfileUploader.isRunning(),"failed recovery releases export lock");
   Result badResult=run(errorCtx);check(!badResult.ok&&unknown.exists(),"unexpected quarantine data blocks upload without deletion");
   // Staged report cleanup is never assumed safe just from its directory name.
   File reportRestartDir=Files.createTempDirectory("report-cleanup-restart").toFile();C reportRestartCtx=new C(reportRestartDir);DecisionReportStore reportRestartStore=new DecisionReportStore(reportRestartDir);
   String reportId=reportRestartStore.createSession();DecisionReportStore.UploadSnapshot priorReport=reportRestartStore.uploadSnapshot(reportId);File reportDir=new File(reportRestartDir,"decision_reports/"+reportId),reportStage=new File(reportRestartDir,"decision_reports/.uploaded-"+reportId+"_"+priorReport.fingerprint);
   check(reportDir.renameTo(reportStage),"stage report before restart");byte[] recoveredBytes={8,6,4,2};Files.write(new File(reportStage,"recovered.bin").toPath(),recoveredBytes);
   check(ProfileUploader.pendingCount(reportRestartCtx,null)==1&&ProfileUploader.pendingNames(reportRestartCtx).length()==1,"staged report listed as pending");
   Result recoveredReport=run(reportRestartCtx);check(recoveredReport.ok&&archivedReport(recoveredBytes)&&ProfileUploader.pendingCount(reportRestartCtx,null)==0,"modified staged report re-archived before cleanup: "+recoveredReport.text);
   File partialReportDir=Files.createTempDirectory("report-cleanup-partial").toFile();C partialCtx=new C(partialReportDir);DecisionReportStore partialStore=new DecisionReportStore(partialReportDir);String partialId=partialStore.createSession();DecisionReportStore.UploadSnapshot partialSnapshot=partialStore.uploadSnapshot(partialId);File partialOriginal=new File(partialReportDir,"decision_reports/"+partialId),partialStage=new File(partialReportDir,"decision_reports/.uploaded-"+partialId+"_"+partialSnapshot.fingerprint);
   check(partialOriginal.renameTo(partialStage),"stage partial report");Files.delete(new File(partialStage,"session.json").toPath());File remaining=new File(partialStage,"remaining.bin");Files.write(remaining.toPath(),new byte[]{1,9,1});
   check(ProfileUploader.pendingCount(partialCtx,null)==1&&ProfileUploader.pendingNames(partialCtx).length()==1,"unrecoverable partial stage shown as pending");Result partialResult=run(partialCtx);
   check(!partialResult.ok&&partialResult.text.contains("требуется восстановление")&&remaining.isFile()&&ProfileUploader.pendingCount(partialCtx,null)==1,"partial stage preserved and reported, never silently cleared");
   archives.clear();archiveData.clear();putCount=0;privateChecks=0;logs=0;

   // Malformed deadlines must never enable an old automated task indefinitely.
   Duty deadlineDuty=new Duty(c,new Duty.Host(){public boolean runRoute(JSONObject r,Duty.Done cb){return false;}public void changed(){}});
   java.lang.reflect.Field dutyTask=Duty.class.getDeclaredField("task");dutyTask.setAccessible(true);
   java.lang.reflect.Method expired=Duty.class.getDeclaredMethod("expired");expired.setAccessible(true);
   for(String bad:new String[]{"broken","2026-02-30T10:00:00Z","2026-01-01T00:00:00Zgarbage"}){
    dutyTask.set(deadlineDuty,new JSONObject().put("until",bad));check((boolean)expired.invoke(deadlineDuty),"invalid deadline must block task: "+bad);
   }
   dutyTask.set(deadlineDuty,new JSONObject());check(!(boolean)expired.invoke(deadlineDuty),"missing deadline remains indefinite");
   dutyTask.set(deadlineDuty,new JSONObject().put("until","2000-01-01T00:00:00Z"));check((boolean)expired.invoke(deadlineDuty),"past deadline expired");
   for(String future:new String[]{"2099-01-01T00:00:00Z","2099-01-01T00:00:00+0000","2099-01-01T00:00:00+00:00"}){
    dutyTask.set(deadlineDuty,new JSONObject().put("until",future));check(!(boolean)expired.invoke(deadlineDuty),"valid future deadline: "+future);
   }
   c.getSharedPreferences("helper_upload_settings",0).edit().putString("token","legacy-token").commit();
   check("test-token".equals(ProfileUploader.token(c)),"legacy token must not silently override");
   file(d,"heroes_404.png",10);accessCode=404;Result noAccess=run(c);
   check(!noAccess.ok&&noAccess.text.contains("HTTP 404")&&new File(d,"heroes_404.png").exists()&&ProfileUploader.pendingCount(c,null)==1,"404 keeps pending file");
   accessCode=200;ProfileUploader.checkWritable("fresh-token");check("Bearer fresh-token".equals(lastAuth),"candidate verified on device");
   check(ProfileUploader.saveToken(c,"fresh-token")&&"fresh-token".equals(ProfileUploader.token(c)),"override selected");
   Result withOverride=run(c);check(withOverride.ok&&"Bearer fresh-token".equals(lastAuth),"upload uses override");
   check(ProfileUploader.clearToken(c)&&"test-token".equals(ProfileUploader.token(c)),"fallback restored");
   // Privacy may change after a confirmed first archive: the second must remain local.
   File flipDir=Files.createTempDirectory("upload-privacy-batches").toFile();C flipCtx=new C(flipDir);
   file(flipDir,"a_first.jpg",9*1024*1024);file(flipDir,"b_second.jpg",9*1024*1024);
   int beforeBatchFlip=putCount;privateUntil=privateChecks+2;
   Result batchFlip=run(flipCtx);
   check(!batchFlip.ok && putCount==beforeBatchFlip+1,"privacy flip must block second batch PUT: "+batchFlip.text);
   check(!new File(flipDir,"a_first.jpg").exists() && new File(flipDir,"b_second.jpg").exists(),"only confirmed private first batch removed");
   privateUntil=Integer.MAX_VALUE;Result batchRetry=run(flipCtx);
   check(batchRetry.ok && putCount==beforeBatchFlip+2 && !new File(flipDir,"b_second.jpg").exists(),"private retry sends retained batch once");
   File flipVideoDir=Files.createTempDirectory("upload-privacy-video").toFile();C flipVideoCtx=new C(flipVideoDir);
   file(flipVideoDir,"a_screen.jpg",10);file(flipVideoDir,"b_video.mp4",10);
   int beforeVideoFlip=putCount;privateUntil=privateChecks+2;Result videoFlip=run(flipVideoCtx);
   check(!videoFlip.ok && putCount==beforeVideoFlip+1 && !new File(flipVideoDir,"a_screen.jpg").exists() && new File(flipVideoDir,"b_video.mp4").exists(),"privacy flip blocks video, preserves local video");
   privateUntil=Integer.MAX_VALUE;Result videoFlipRetry=run(flipVideoCtx);
   check(videoFlipRetry.ok && putCount==beforeVideoFlip+2 && !new File(flipVideoDir,"b_video.mp4").exists(),"video retry after private access restored");
   archives.clear();putCount=0;logs=0;privateChecks=0;
   file(d,"heroes_1.png",9*1024*1024);file(d,"heroes_2.png",9*1024*1024);file(d,"research_3.jpg",10);
   file(d,"heroes_partial.png.tmp",10);
   check(ProfileUploader.pendingCount(c,null)==3,"initial count");failAt=2;Result a=run(c);
   check(!a.ok,"expected ambiguous error");check(putCount==2,"two batches");
   check(!new File(d,"heroes_1.png").exists(),"confirmed batch deleted");check(new File(d,"heroes_2.png").exists(),"ambiguous file retained");check(ProfileUploader.pendingCount(c,null)==2,"two pending before reconcile");
   failAt=0;Result b=run(c);check(b.ok,"retry must recover: "+b.text);check(putCount==2,"must not duplicate already stored archive");check(ProfileUploader.pendingCount(c,null)==0,"count zero");check(!new File(d,"heroes_2.png").exists()&&!new File(d,"research_3.jpg").exists(),"reconciled files removed");check(new File(d,"heroes_partial.png.tmp").exists(),"partial ignored");
   file(d,"heroes_big.png",16*1024*1024+1);file(d,"heroes_small.png",5);Result x=run(c);check(!x.ok&&new File(d,"heroes_big.png").exists()&&!new File(d,"heroes_small.png").exists(),"oversized skipped but other sent");check(ProfileUploader.pendingCount(c,null)==1,"oversized remains");
   new File(d,"heroes_big.png").delete();file(d,"heroes_change.png",5);mutate=new File(d,"heroes_change.png");Result changed=run(c);check(!changed.ok&&new File(d,"heroes_change.png").length()==7&&ProfileUploader.pendingCount(c,null)==1,"changed file must never be deleted");Result changedRetry=run(c);check(changedRetry.ok&&!new File(d,"heroes_change.png").exists(),"changed file must be resent");
   file(d,"heroes_drop.png",5);dropBeforeAt=putCount+1;Result drop=run(c);check(!drop.ok&&new File(d,"heroes_drop.png").exists(),"request rejected before storage");dropBeforeAt=0;Result dropRetry=run(c);check(dropRetry.ok&&!new File(d,"heroes_drop.png").exists(),"404 recovery must resend");
   privateRepo=false;file(d,"heroes_private.png",10);int prev=putCount;Result y=run(c);check(!y.ok&&putCount==prev&&new File(d,"heroes_private.png").exists(),"public repo must not upload/delete");
   check(logs>0 && publicReads==0,"only private repo is used for screenshot and journal");
   privateRepo=true;new File(d,"heroes_private.png").delete();file(d,"heroes_partial_success.png",10);failLog=true;
   Result partial=run(c);check(!partial.ok && partial.text.contains("HTTP 403") && partial.text.contains("Отправлено файлов: 1 из 1"),"partial success visible: "+partial.text);
   check(!new File(d,"heroes_partial_success.png").exists(),"confirmed snapshot cleanup");
   int before=logs;failLog=false;Result logRetry=run(c);check(logRetry.ok && logs==before+1 && logRetry.text.contains("Журнал отправлен"),"log retry without screenshot");
   file(d,"heroes_privacy_flip.png",10);privateUntil=privateChecks+2;before=logs;
   Result flip=run(c);check(!flip.ok && flip.text.contains("не является приватным") && logs==before,"privacy rechecked before journal PUT");
   check(!new File(d,"heroes_privacy_flip.png").exists(),"confirmed file after privacy flip");
   privateUntil=Integer.MAX_VALUE;Result flipRetry=run(c);check(flipRetry.ok && logs==before+1,"retry after privacy restored");
   file(d,"heroes_video.mp4",10);before=logs;dropBeforeAt=putCount+1;
   Result videoFail=run(c);check(!videoFail.ok && videoFail.text.contains("Видео не отправлено полностью") && videoFail.text.contains("Журнал отправлен") && logs==before+1 && new File(d,"heroes_video.mp4").exists(),"video failure must not block journal: "+videoFail.text);
   dropBeforeAt=0;failRecovery=true;before=logs;Result recoveryFail=run(c);
   check(!recoveryFail.ok && recoveryFail.text.contains("Не удалось проверить прежнюю отправку") && recoveryFail.text.contains("Журнал отправлен") && logs==before+1 && new File(d,"heroes_video.mp4").exists(),"failed recovery must not block journal or delete video: "+recoveryFail.text);
   failRecovery=false;Result video=run(c);check(video.ok && !new File(d,"heroes_video.mp4").exists() && publicReads==0,"video uses private destination");
   file(d,"heroes_old.png",3);c.getSharedPreferences("helper_uploaded_files",0).edit().putStringSet("files",new HashSet<>(Arrays.asList("heroes_old.png"))).commit();
   check(ProfileUploader.pendingCount(c,null)==1,"legacy file is pending without hash");dropBeforeAt=putCount+1;Result legacyFail=run(c);
   check(!legacyFail.ok && new File(d,"heroes_old.png").exists(),"legacy filename alone must not delete file");
   dropBeforeAt=0;Result legacyRetry=run(c);check(legacyRetry.ok && !new File(d,"heroes_old.png").exists(),"legacy file sent and verified before cleanup");
   File migrationDir=Files.createTempDirectory("upload-migrate").toFile();C migrated=new C(migrationDir);file(migrationDir,"old_video.mp4",5);file(migrationDir,"old_screen.png",5);
   migrated.getSharedPreferences("helper_uploaded_files",0).edit().putString("verified",new JSONObject().put("old_screen.png","old-hash").toString())
      .putString("inflight",new JSONObject().put("repo","Slim-Sam/Double-joy").put("dir","helper_data/videos").put("name","old.zip").put("sha","old").put("files",new JSONArray().put(new JSONObject().put("name","old_video.mp4").put("sha256","old"))).toString()).commit();
   check(ProfileUploader.pendingCount(migrated,null)==2,"old unscoped marks cannot hide files");int oldPublic=publicReads;Result migration=run(migrated);
   check(migration.ok && publicReads==oldPublic && !new File(migrationDir,"old_video.mp4").exists() && !new File(migrationDir,"old_screen.png").exists(),"old public state must be resent privately: "+migration.text);
   // Full reports are independent of media/journal summaries, and removed only after all part receipts.
   DecisionReportStore store=new DecisionReportStore(d);byte[] jpeg={(byte)255,(byte)216,(byte)255,1};
   String active=store.createActiveSession();store.begin(active,jpeg,360,640,"unknown","stop","none","none");
   check(ProfileUploader.pendingCount(c,null)==0,"Active report is not a pending archived report");
   Result during=run(c);check(during.ok&&new File(d,"decision_reports/"+active).exists(),"Uploading journal must not delete current run");
   store.closeSession(active);check(ProfileUploader.pendingCount(c,null)==1,"Closed report appears in send queue");
   failAt=putCount+1;before=putCount;Result ambiguousReport=run(c);
   check(!ambiguousReport.ok && new File(d,"decision_reports/"+active).exists(),"Lost full-report response preserves all raw local evidence");
   failAt=0;Result resumeReport=run(c);
   check(resumeReport.ok&&putCount==before+1&&!new File(d,"decision_reports/"+active).exists(),"Remote SHA reconciliation removes local report without duplicate PUT");
   byte[] fullArchive=archiveData.get(archiveData.keySet().stream().filter(k->k.startsWith("report_"+active)).findFirst().get());
   Set<String> reportEntries=new HashSet<>();try(java.util.zip.ZipInputStream z=new java.util.zip.ZipInputStream(new ByteArrayInputStream(fullArchive))){java.util.zip.ZipEntry en;while((en=z.getNextEntry())!=null)reportEntries.add(en.getName());}
   check(reportEntries.contains("raw/session.json")&&reportEntries.contains("raw/000001/before.jpg")&&reportEntries.contains("raw/000001/step.json"),"Private archive contains full pending report and screenshot");
   String changedId=store.createSession();store.begin(changedId,jpeg,360,640,"unknown","stop","none","none");
   mutate=new File(d,"decision_reports/"+changedId+"/000001/before.jpg");Result changedReport=run(c);
   check(!changedReport.ok&&new File(d,"decision_reports/"+changedId).exists(),"Report changed after upload must not be erased");
   Result changedReportRetry=run(c);check(changedReportRetry.ok&&!new File(d,"decision_reports/"+changedId).exists(),"New full snapshot sent before changed report removed");
   String bigId=store.createSession();store.begin(bigId,jpeg,360,640,"unknown","stop","none","none");File bigDir=new File(d,"decision_reports/"+bigId);
   file(bigDir,"large1.bin",7*1024*1024);file(bigDir,"large2.bin",7*1024*1024);
   failAt=putCount+2;before=putCount;Result incompleteReport=run(c);
   check(!incompleteReport.ok&&bigDir.exists(),"Incomplete multipart archive preserves whole report");
   failAt=0;Result completeReport=run(c);
   check(completeReport.ok&&!bigDir.exists()&&putCount==before+2,"Multipart resume retains part1 acknowledgement; no duplicate parts");
   String noWrite=store.createSession();store.begin(noWrite,jpeg,360,640,"unknown","stop","none","none");accessCode=403;before=putCount;
   Result inaccessible=run(c);check(!inaccessible.ok&&putCount==before&&new File(d,"decision_reports/"+noWrite).exists(),"403 cannot delete full report");
   accessCode=200;Result allowed=run(c);check(allowed.ok&&!new File(d,"decision_reports/"+noWrite).exists(),"Retry after access restored uploads then clears report");
   check(ProfileUploader.pendingCount(c,null)==0&&store.sessions().length()==0,"Sent report list empty, no local history retained");
   check("{}".equals(c.getSharedPreferences("helper_uploaded_files",0).getString("reports_verified","{}")),"No old snapshot acknowledgements accumulate after normal cleanup");
   final CountDownLatch reportDone=new CountDownLatch(1);Duty duty=new Duty(c,new Duty.Host(){public boolean runRoute(JSONObject r,Duty.Done done){return false;}public void changed(){reportDone.countDown();}});
   int oldReports=reports;privateRepo=false;duty.sendReport("test");check(reportDone.await(10,TimeUnit.SECONDS),"report result timeout");check(reports==oldReports,"report must not be sent to public repo");
   final CountDownLatch reportDone2=new CountDownLatch(1);Duty duty2=new Duty(c,new Duty.Host(){public boolean runRoute(JSONObject r,Duty.Done done){return false;}public void changed(){reportDone2.countDown();}});
   privateRepo=true;duty2.sendReport("test");check(reportDone2.await(10,TimeUnit.SECONDS),"report result timeout");check(reports==oldReports+1 && publicReads==0,"report goes only to private repo");
   // The report carries a snapshot of the duty journal: an event appended while the report is in flight
   // is neither serialized concurrently nor lost afterwards.
   Duty duty3=new Duty(c,new Duty.Host(){public boolean runRoute(JSONObject r,Duty.Done d){return false;}public void changed(){}});
   java.lang.reflect.Method dutyEvent=Duty.class.getDeclaredMethod("event",String.class,String.class);dutyEvent.setAccessible(true);
   java.lang.reflect.Field dutyReporting=Duty.class.getDeclaredField("reporting");dutyReporting.setAccessible(true);
   java.lang.reflect.Field dutyLog=Duty.class.getDeclaredField("log");dutyLog.setAccessible(true);
   int before3=reports;dutyEvent.invoke(duty3,"test","before-snapshot");duty3.sendReport("snapshot");dutyEvent.invoke(duty3,"test","after-snapshot");
   long until3=System.currentTimeMillis()+10000;while((boolean)dutyReporting.get(duty3)&&System.currentTimeMillis()<until3)Thread.sleep(5);
   check(reports==before3+1,"snapshot report sent");
   String sentReport=new String(java.util.Base64.getDecoder().decode(new JSONObject(lastReport).getString("content")),StandardCharsets.UTF_8);
   check(sentReport.contains("before-snapshot")&&!sentReport.contains("after-snapshot"),"report journal is the snapshot taken when the report was built: "+sentReport.length());
   String left=dutyLog.get(duty3).toString();
   check(left.contains("after-snapshot")&&!left.contains("before-snapshot"),"sent entries dropped, the later entry kept for the next report: "+left);
   System.out.println("OK batches, progress, cleanup, resume after lost/ambiguous response without duplicate, oversized, privacy, incomplete file, changed file, missing archive recovery");System.out.println("first: "+a.text);System.out.println("progress: "+a.progress);System.out.println("retry: "+b.text);System.out.println("oversize: "+x.text);
  }finally{server.stop(0);}
 }
}
