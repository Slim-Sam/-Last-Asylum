package ru.doublejoy.asylumhelper;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;

public class DecisionReportStoreTest {
    interface Call { void run() throws Exception; }
    static void fail(Call c) throws Exception {try {c.run();throw new AssertionError("Expected IOException");}catch(java.io.IOException expected){}}
    static void ok(boolean b,String msg){if(!b)throw new AssertionError(msg);}
    static long treeBytes(File f){if(!f.isDirectory())return f.length();long t=0;for(File c:f.listFiles())t+=treeBytes(c);return t;}
    public static void main(String[] args)throws Exception {
        File files=new File(args[0]); DecisionReportStore r=new DecisionReportStore(files);
        // Storage validates JPEG signature and hash; the source must supply an actual bitmap.
        byte[] before={(byte)0xff,(byte)0xd8,(byte)0xff,1,2}, after={(byte)0xff,(byte)0xd8,(byte)0xff,3,4};
        String id=r.createSession();
        int n=r.begin(id,before,720,1280,"экран неизвестен","распознавания нет","none","нет цели");
        ok(n==1,"step number");
        DecisionReportStore reopened=new DecisionReportStore(files);
        JSONArray steps=reopened.steps(id);
        ok(steps.length()==1 && steps.getJSONObject(0).getBoolean("pending"),"unfinished step missing");
        java.io.ByteArrayOutputStream incompleteZip=new java.io.ByteArrayOutputStream(); reopened.exportZip(id,incompleteZip);
        try(java.util.zip.ZipInputStream zin=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(incompleteZip.toByteArray()))) {
          ok(zin.getNextEntry().getName().equals("report.txt"),"missing pending report");
          java.io.ByteArrayOutputStream text=new java.io.ByteArrayOutputStream();byte[] buf=new byte[1024];int len;while((len=zin.read(buf))!=-1)text.write(buf,0,len);
          ok(text.toString("UTF-8").contains("шаг не завершён"),"pending outcome falsely reported");
        }

        fail(()->reopened.begin(id,before,720,1280,"x","y","none","нет"));
        fail(()->reopened.finish(id,n,"executed",after,"confirmed","ok"));
        reopened.finish(id,n,"none",null,"not_applicable","Остановлено: нет распознавания");
        fail(()->reopened.finish(id,n,"none",null,"not_applicable","Повтор"));
        JSONObject result=reopened.steps(id).getJSONObject(0).getJSONObject("outcome");
        ok(result.getString("actual").equals("none"),"no action mislabeled");
        ok(Arrays.equals(before,reopened.image(id,1,false)),"before image");
        fail(()->reopened.image(id,1,true));
        int second=reopened.begin(id,before,720,1280,"вкладка","нажать для проверки","tap","x=0.2 y=0.3");
        fail(()->reopened.finish(id,second,"executed",null,"confirmed","якобы открыт"));
        reopened.finish(id,second,"executed",after,"confirmed","окно подтверждено");
        ok(Arrays.equals(after,reopened.image(id,2,true)),"after image");
        java.io.ByteArrayOutputStream zipBytes=new java.io.ByteArrayOutputStream(); reopened.exportZip(id,zipBytes);
        java.util.HashSet<String> names=new java.util.HashSet<>(); String reportText="";
        try(java.util.zip.ZipInputStream zin=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zipBytes.toByteArray()))) {
          java.util.zip.ZipEntry entry; while((entry=zin.getNextEntry())!=null) {names.add(entry.getName());
            if(entry.getName().equals("report.txt")){java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();byte[] buf=new byte[1024];int len;while((len=zin.read(buf))!=-1)out.write(buf,0,len);reportText=out.toString("UTF-8");}
          }
        }
        ok(names.contains("report.json") && names.contains("steps/000001_before.jpg") && names.contains("steps/000002_after.jpg"),"zip missing files");
        ok(reportText.contains("Шаг 1") && reportText.contains("Остановлено") && reportText.contains("Шаг 2"),"zip text incomplete");
        int third=reopened.begin(id,before,720,1280,"?","пробный план","tap","x=0.4 y=0.5");
        reopened.finish(id,third,"executed",null,"unverified","кадр после отсутствует");
        fail(()->reopened.begin(id,before,720,1280,"x","y","tap","x"));
        String cancelled=reopened.createSession();
        int cancelledStep=reopened.begin(cancelled,before,720,1280,"?","попытаться открыть","tap","x=0.4 y=0.5");
        reopened.finish(cancelled,cancelledStep,"not_dispatched",null,"not_applicable","Не удалось отправить касание");
        fail(()->reopened.begin(cancelled,before,720,1280,"x","y","tap","x"));
        fail(()->reopened.steps("../outside"));
        fail(()->reopened.begin(id,new byte[]{1,2,3},720,1280,"x","y","none","нет"));
        String statSession=reopened.createSession();
        char[] chars=new char[180000];Arrays.fill(chars,'x');
        JSONObject diagnostic=new JSONObject().put("kind","hero_stat_read_error").put("name","bad")
            .put("observations",new JSONObject().put("all_pages",new String(chars))).put("database_write",false);
        int statStep=reopened.begin(statSession,before,720,1280,"stat popup","sum mismatch","none","skip after fresh frame",diagnostic);
        reopened.finish(statSession,statStep,"none",null,"not_applicable","error recorded, no hero write");
        diagnostic.put("name","mutated");
        JSONObject stored=new DecisionReportStore(files).steps(statSession).getJSONObject(0).getJSONObject("stat_read_error");
        ok(stored.getString("name").equals("bad")&&stored.getJSONObject("observations").getString("all_pages").length()==180000,"complete multi-page diagnostic persisted atomically, not truncated at128K");
        fail(()->reopened.pruneConfirmedImages(statSession,statStep,"HERO_CARD_STATS"));
        ok(Arrays.equals(before,reopened.image(statSession,statStep,false)),"error BEFORE must survive cleanup");
        java.io.ByteArrayOutputStream statZip=new java.io.ByteArrayOutputStream();reopened.exportZip(statSession,statZip);
        boolean hasDiagnostic=false;
        try(java.util.zip.ZipInputStream zin=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(statZip.toByteArray()))){
            java.util.zip.ZipEntry entry;while((entry=zin.getNextEntry())!=null)if(entry.getName().equals("report.json")){
                java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();byte[] b=new byte[8192];int len;while((len=zin.read(b))!=-1)out.write(b,0,len);
                hasDiagnostic=new JSONObject(out.toString("UTF-8")).getJSONArray("steps").getJSONObject(0).getJSONObject("stat_read_error").getString("name").equals("bad");
            }
        }
        ok(hasDiagnostic,"error diagnostic must reach exported full report");
        int continuation=reopened.begin(statSession,before,720,1280,"fresh card","safe next hero","none","test");
        reopened.finish(statSession,continuation,"none",null,"not_applicable","end");
        // Gesture geometry: real 10.12 reports jumped card->WORLD_MAP/CITY with no
        // coordinates, so a mis-aimed arrow tap could not be told from a game reset.
        String gestureSession=reopened.createSession();
        JSONObject g=DecisionReportStore.gestureGeometry("tap",.9375f,.4321f,.9375f,.4321f,65L);
        ok(g!=null && g.getDouble("x0")==.9375 && g.getLong("duration_ms")==65,"tap geometry normalized "+g);
        ok(DecisionReportStore.gestureGeometry("swipe",.5f,.7f,.5f,.4f,420L).getDouble("y1")==.4,"swipe geometry");
        ok(DecisionReportStore.gestureGeometry("stop",.5f,.5f,.5f,.5f,65L)==null,"no geometry for stop");
        ok(DecisionReportStore.gestureGeometry("wait",0f,0f,0f,0f,450L)==null,"no geometry for wait");
        ok(DecisionReportStore.gestureGeometry("tap",Float.NaN,.5f,.5f,.5f,65L)==null,"NaN rejected");
        ok(DecisionReportStore.gestureGeometry("tap",1.2f,.5f,1.2f,.5f,65L)==null,"off-screen rejected");
        ok(DecisionReportStore.gestureGeometry("tap",.5f,.5f,.5f,.5f,0L)==null,"zero duration rejected");
        int gs=reopened.begin(gestureSession,before,720,1560,"card","next hero","tap","Стрелка следующего героя «>»",null,g);
        fail(()->reopened.begin(gestureSession,before,720,1560,"x","y","none","нет",null,new JSONObject().put("x0",.5).put("y0",.5).put("x1",.5).put("y1",.5)));
        reopened.finish(gestureSession,gs,"executed",before,"captured","after saved");
        JSONObject gstep=new DecisionReportStore(files).steps(gestureSession).getJSONObject(0);
        ok(gstep.getJSONObject("gesture").getDouble("y0")==.4321,"gesture geometry persisted with BEFORE");
        java.io.ByteArrayOutputStream gZip=new java.io.ByteArrayOutputStream();reopened.exportZip(gestureSession,gZip);
        boolean gText=false;
        try(java.util.zip.ZipInputStream zin=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(gZip.toByteArray()))){
            java.util.zip.ZipEntry entry;while((entry=zin.getNextEntry())!=null)if(entry.getName().endsWith(".txt")){
                java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();byte[] b=new byte[8192];int len;while((len=zin.read(b))!=-1)out.write(b,0,len);
                gText|=out.toString("UTF-8").contains("Жест: (0.9375, 0.4321) → (0.9375, 0.4321), 65 мс");
            }
        }
        ok(gText,"gesture geometry readable in exported text report");
        Files.write(new File(files,"decision_reports/"+id+"/000001/before.jpg").toPath(),new byte[]{1,2});
        fail(()->reopened.steps(id));
        ok(reopened.sessions().length()==4,"session missing after additional stat-error and gesture reports");
        // Opt-in successful-step cleanup preserves JSON and export, not the two redundant JPEGs.
        String clean=r.createSession();
        int cleanStep=r.begin(clean,before,720,1280,"статы","открыть навыки","tap","Навык");
        fail(()->r.pruneConfirmedImages(clean,cleanStep,"HERO_CARD_SKILL")); // pending
        r.finish(clean,cleanStep,"executed",after,"confirmed","кадр получен");
        ok(Arrays.equals(before,r.image(clean,cleanStep,false)),"default store must retain images until explicit verified cleanup");
        r.pruneConfirmedImages(clean,cleanStep,"HERO_CARD_SKILL");
        r.pruneConfirmedImages(clean,cleanStep,"HERO_CARD_SKILL"); // safe retry after an interrupted deletion
        DecisionReportStore compact=new DecisionReportStore(files);
        JSONObject cleanJson=compact.steps(clean).getJSONObject(0);
        ok(cleanJson.getBoolean("images_pruned"),"intentional removal must be explicit");
        ok(cleanJson.has("before_sha256") && cleanJson.getJSONObject("outcome").has("after_sha256"),"audit hashes lost");
        ok(!new File(files,"decision_reports/"+clean+"/000001/before.jpg").exists(),"before not removed");
        ok(!new File(files,"decision_reports/"+clean+"/000001/outcome/after.jpg").exists(),"after not removed");
        fail(()->compact.image(clean,cleanStep,false));
        fail(()->compact.image(clean,cleanStep,true));
        java.io.ByteArrayOutputStream compactZip=new java.io.ByteArrayOutputStream();compact.exportZip(clean,compactZip);
        java.util.HashSet<String> compactNames=new java.util.HashSet<>();
        try(java.util.zip.ZipInputStream zin=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(compactZip.toByteArray()))) {
            java.util.zip.ZipEntry entry;while((entry=zin.getNextEntry())!=null)compactNames.add(entry.getName());
        }
        ok(compactNames.size()==2 && compactNames.contains("report.json") && compactNames.contains("report.txt"),"pruned export must not reference missing JPEGs");
        int finalStep=compact.begin(clean,before,720,1280,"ошибка","остановка","none","нет действия");
        compact.finish(clean,finalStep,"none",null,"not_applicable","стоп");
        fail(()->compact.pruneConfirmedImages(clean,finalStep,"HERO_CARD_SKILL"));
        ok(Arrays.equals(before,compact.image(clean,finalStep,false)),"terminal screenshot must survive");
        fail(()->compact.pruneConfirmedImages(id,third,"HERO_CARD_SKILL")); // unverified
        fail(()->compact.pruneConfirmedImages(cancelled,cancelledStep,"HERO_CARD_SKILL")); // cancelled
        String captured=r.createSession();
        int captureStep=r.begin(captured,before,720,1280,"список","прокрутить","swipe","список");
        fail(()->r.finish(captured,captureStep,"executed",null,"captured","нет кадра"));
        fail(()->r.finish(captured,captureStep,"not_dispatched",after,"captured","не отправлено"));
        r.finish(captured,captureStep,"executed",after,"captured","Кадр получен; движение не доказано");
        ok("captured".equals(r.steps(captured).getJSONObject(0).getJSONObject("outcome").optString("verification")),"Captured must not become confirmed");
        fail(()->r.pruneConfirmedImages(captured,captureStep,"HERO_LIST"));
        int nextCapture=r.begin(captured,before,720,1280,"список","движение не подтверждено — стоп","none","нет действия");
        r.finish(captured,nextCapture,"none",null,"not_applicable","стоп");
        java.io.ByteArrayOutputStream capturedZip=new java.io.ByteArrayOutputStream();r.exportZip(captured,capturedZip);
        try(java.util.zip.ZipInputStream zin=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(capturedZip.toByteArray()))){
            java.util.zip.ZipEntry e;String text="";while((e=zin.getNextEntry())!=null)if(e.getName().equals("report.txt")){
                java.io.ByteArrayOutputStream os=new java.io.ByteArrayOutputStream();byte[] buf=new byte[1024];int len;while((len=zin.read(buf))!=-1)os.write(buf,0,len);text=os.toString("UTF-8");}
            ok(text.contains("цель не подтверждена"),"Captured text must distinguish goal verification");}
        String failed=r.createSession();
        int failedStep=r.begin(failed,before,720,1280,"?","открыть","tap","Навык");
        r.finish(failed,failedStep,"executed",after,"failed","ошибка");
        fail(()->r.pruneConfirmedImages(failed,failedStep,"HERO_CARD_SKILL"));
        ok(Arrays.equals(before,r.image(failed,failedStep,false)),"failed before image must remain");
        ok(Arrays.equals(after,r.image(failed,failedStep,true)),"failed after image must remain");
        // Finding 40: a fully read AND saved hero also covers its unchecked ("captured") steps,
        // never failed, pending or terminal ones, and never without naming the hero.
        fail(()->r.pruneCompletedHeroSegment(captured,captureStep,""));
        fail(()->r.pruneCompletedHeroSegment(failed,failedStep,"Марлена"));
        fail(()->r.pruneCompletedHeroSegment(captured,nextCapture,"Марлена"));
        String pendingSeg=r.createSession();
        int pendingSegStep=r.begin(pendingSeg,before,720,1280,"карточка","навык","tap","Значок навыка 1");
        fail(()->r.pruneCompletedHeroSegment(pendingSeg,pendingSegStep,"Марлена"));
        ok(Arrays.equals(before,r.image(pendingSeg,pendingSegStep,false)),"pending step survives hero-segment pruning attempt");
        r.pruneCompletedHeroSegment(captured,captureStep,"Марлена");
        r.pruneCompletedHeroSegment(captured,captureStep,"Марлена"); // idempotent retry
        JSONObject segJson=new DecisionReportStore(files).steps(captured).getJSONObject(0);
        ok(segJson.getBoolean("images_pruned") && "completed_hero_segment".equals(segJson.getString("images_pruned_reason"))
            && "captured".equals(segJson.getJSONObject("outcome").getString("verification")),"hero-segment pruning is explicit and keeps verification");
        ok(!new File(files,"decision_reports/"+captured+"/000001/before.jpg").exists()
            && !new File(files,"decision_reports/"+captured+"/000001/outcome/after.jpg").exists(),"hero-segment images removed");
        ok(Arrays.equals(before,r.image(captured,nextCapture,false)),"terminal frame survives hero-segment pruning");
        java.io.ByteArrayOutputStream segZip=new java.io.ByteArrayOutputStream();r.exportZip(captured,segZip);
        try(java.util.zip.ZipInputStream zin=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(segZip.toByteArray()))){
            java.util.zip.ZipEntry e;String text="";java.util.HashSet<String> segNames=new java.util.HashSet<>();
            while((e=zin.getNextEntry())!=null){segNames.add(e.getName());if(e.getName().equals("report.txt")){
                java.io.ByteArrayOutputStream os=new java.io.ByteArrayOutputStream();byte[] buf=new byte[1024];int len;while((len=zin.read(buf))!=-1)os.write(buf,0,len);text=os.toString("UTF-8");}}
            ok(text.contains("Удалён: герой целиком прочитан и записан в базу"),"export explains hero-segment removal");
            ok(!segNames.contains(String.format("steps/%06d_before.jpg",captureStep)) && segNames.contains(String.format("steps/%06d_before.jpg",nextCapture)),"export lists only remaining JPEGs");
        }
        File segMarker=new File(files,"decision_reports/"+captured+"/000001/images_pruned.json");
        byte[] goodSegMarker=Files.readAllBytes(segMarker.toPath());
        ok(new JSONObject(new String(goodSegMarker,"UTF-8")).getString("hero").equals("Марлена"),"marker names the saved hero");
        Files.write(segMarker.toPath(),"{\"reason\":\"completed_hero_segment\",\"created_ms\":1}".getBytes("UTF-8"));
        fail(()->r.steps(captured)); // no hero named
        Files.write(segMarker.toPath(),"{\"reason\":\"expected_next_step_observed\",\"expected_scene\":\"HERO_LIST\",\"created_ms\":1}".getBytes("UTF-8"));
        fail(()->r.steps(captured)); // a next-frame proof never covers an unchecked step
        Files.write(segMarker.toPath(),goodSegMarker);
        ok(r.steps(captured).getJSONObject(0).getBoolean("images_pruned"),"valid hero marker restored");
        // Arbitrary file removal without our durable marker is still corruption, not successful cleanup.
        Files.write(new File(files,"decision_reports/"+clean+"/000001/images_pruned.json").toPath(),"{}".getBytes("UTF-8"));
        fail(()->r.steps(clean));
        fail(()->r.pruneConfirmedImages(clean,cleanStep,"HERO_CARD_SKILL"));
        // New post-upload policy: full raw snapshots, never summaries, active leases and race guards.
        String uploading=r.createActiveSession();
        r.begin(uploading,before,720,1280,"unknown","none","none","none");
        ok(!r.uploadableSessions().contains(uploading),"Active run must never be an upload/delete candidate");
        fail(()->r.uploadSnapshot(uploading));r.closeSession(uploading);
        ok(r.uploadableSessions().contains(uploading),"Closed/crashed unfinished report must be uploadable");
        File uploadDir=new File(files,"decision_reports/"+uploading);
        Files.write(new File(uploadDir,"extra_a.bin").toPath(),new byte[7*1024*1024]);
        Files.write(new File(uploadDir,"extra_b.bin").toPath(),new byte[7*1024*1024]);
        DecisionReportStore.UploadSnapshot snap=r.uploadSnapshot(uploading);
        ok(snap.parts==2,"Large reports must split into bounded parts");
        JSONObject receipts=new JSONObject();
        ok(!r.removeUploaded(snap,receipts)&&uploadDir.exists(),"No ack means no deletion");
        java.util.Set<String> archived=new java.util.HashSet<>();
        for(int part=1;part<=snap.parts;part++) {
            byte[] bytes=r.uploadPart(snap,part);ok(bytes.length<16*1024*1024,"Bounded upload archive");
            try(java.util.zip.ZipInputStream zip=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes))) {
                java.util.zip.ZipEntry entry;while((entry=zip.getNextEntry())!=null)archived.add(entry.getName());
            }
            if(part==1) {receipts.put(snap.receipt(part),new String(new char[64]).replace('\0','a'));
                ok(!r.removeUploaded(snap,receipts),"First confirmed part cannot delete whole report");}
            else receipts.put(snap.receipt(part),new String(new char[64]).replace('\0','b'));
        }
        ok(archived.contains("raw/session.json")&&archived.contains("raw/000001/before.jpg")&&archived.contains("raw/000001/step.json")&&archived.contains("raw/extra_a.bin")&&archived.contains("raw/extra_b.bin"),"Archive contains complete raw pending evidence, not just summary");
        File proof=new File(uploadDir,"000001/before.jpg");Files.write(proof.toPath(),new byte[]{1,2,3,4,5});
        ok(!r.removeUploaded(snap,receipts)&&uploadDir.exists(),"Same-size changed source cannot be deleted");
        Files.write(proof.toPath(),before);ok(r.removeUploaded(snap,receipts)&&!uploadDir.exists(),"Only complete identical acknowledged report removed");
        String symlink=r.createSession();File outside=new File(files,"hero_profile_keep.json");Files.write(outside.toPath(),before);
        java.nio.file.Path link=new File(files,"decision_reports/"+symlink+"/escape").toPath();
        Files.createSymbolicLink(link,outside.toPath());fail(()->r.uploadSnapshot(symlink));
        ok(outside.exists(),"Profile outside report root must remain untouched");
        Files.delete(link);
        // Simulate crash after atomic acknowledgement rename, before unlink completion.
        DecisionReportStore.UploadSnapshot leftovers=r.uploadSnapshot(symlink);
        File tombstone=new File(files,"decision_reports/.uploaded-"+symlink+"_"+leftovers.fingerprint);
        ok(new File(files,"decision_reports/"+symlink).renameTo(tombstone),"simulate committed deletion phase");
        ok(r.pendingCleanupCount()==1,"interrupted cleanup is visible");
        ok(r.finishUploadedCleanup()==0&&!tombstone.exists()&&outside.exists(),"intact staged report restored without deleting bytes");
        ok(r.uploadableSessions().contains(symlink),"restored report available for verification and upload");
        JSONObject oldReceipts=new JSONObject();for(int part=1;part<=leftovers.parts;part++)oldReceipts.put(leftovers.receipt(part),new String(new char[64]).replace('\0','a'));
        ok(r.removeUploaded(leftovers,oldReceipts),"intact restored report can be deleted only after receipts rechecked");
        // Finding 42: the store no longer walks the whole report tree for every write. Its size estimate must
        // track own writes and image deletions exactly, and an over-estimate is re-measured before refusing.
        {
            File sizeFiles=Files.createTempDirectory("report-size").toFile();
            DecisionReportStore sz=new DecisionReportStore(sizeFiles);
            java.lang.reflect.Field estField=DecisionReportStore.class.getDeclaredField("SIZE_ESTIMATE");estField.setAccessible(true);
            @SuppressWarnings("unchecked") java.util.Map<String,Long> est=(java.util.Map<String,Long>)estField.get(null);
            String key=new File(sizeFiles.getCanonicalFile(),"decision_reports").getPath();
            String sid=sz.createActiveSession();
            int last=0;
            for(int i=0;i<30;i++) {
                last=sz.begin(sid,before,720,1280,"сцена","решение","tap","цель "+i);
                sz.finish(sid,last,"executed",after,"confirmed","цель подтверждена");
            }
            ok(est.get(key)==treeBytes(new File(sizeFiles,"decision_reports")),"estimate equals real size after own writes: "+est.get(key));
            sz.pruneConfirmedImages(sid,3,"HERO_CARD_STATS");
            sz.pruneCompletedHeroSegment(sid,4,"Марлена");
            ok(est.get(key)==treeBytes(new File(sizeFiles,"decision_reports")),"estimate follows image deletion: "+est.get(key));
            // A stale over-estimate (e.g. after deletions it did not see) must not refuse a write that fits.
            est.put(key,256L*1024*1024);
            int more=sz.begin(sid,before,720,1280,"сцена","решение","none","нет");
            ok(more==last+1&&est.get(key)==treeBytes(new File(sizeFiles,"decision_reports")),"over-estimate re-measured exactly at the limit");
            sz.finish(sid,more,"none",null,"not_applicable","стоп");
            // The real quota still refuses (filler accounted for by an exact measurement).
            File filler=new File(sizeFiles,"decision_reports/filler.bin");
            try(java.io.RandomAccessFile f=new java.io.RandomAccessFile(filler,"rw")){f.setLength(256L*1024*1024);}
            // No full tree walk per write: a file written behind the store's back is not re-counted ...
            int unseen=sz.begin(sid,before,720,1280,"сцена","решение","none","нет");
            ok(unseen==more+1,"ordinary write does not re-walk the report tree");
            sz.finish(sid,unseen,"none",null,"not_applicable","стоп");
            // ... but an exact measurement (process start / quota edge) refuses as before.
            est.remove(key);
            fail(()->sz.begin(sid,before,720,1280,"сцена","решение","none","нет"));
            ok(filler.delete(),"filler removed");est.remove(key);
            ok(sz.begin(sid,before,720,1280,"сцена","решение","none","нет")==unseen+1,"step numbering continues after a refused write");
        }
        System.out.println("OK full raw archive multipart, all-acks delete, partial/no ack preserve, active guard, same-size race, symlink boundary, cleanup restart");
        System.out.println("OK opt-in cleanup, durable audit, retry, compact ZIP, terminal/failed/pending preservation");
        System.out.println("OK persistent reports; pending before dispatch; no action; verified/unverified outcome; corruption; fail closed (JVM)");
    }
}
