package capturetest;
import java.io.*;
import android.os.*;
import android.graphics.Bitmap;

/** Exact CaptureService method excerpts, with fake Android queues and bitmap encoding. */
public class CaptureMethodsTest {
    static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}
    public static void main(String[] args)throws Exception {
        File dir=new File(args[0]);ok(dir.mkdir(),"temporary scan dir");
        CaptureService c=new CaptureService(dir);
        Looper worker=c.worker.l, main=Looper.getMainLooper();
        for(int width:new int[]{240,360,720,1080}) {
            Bitmap src=new Bitmap(width,width*16/9);
            int count=Bitmap.all.size();
            String name="case_"+width+".jpg";
            ok(CaptureService.saveMini(src,name),"save queued");
            Bitmap owned=Bitmap.all.get(count);
            ok(owned!=src,"independent ownership even when no resize");
            int want=360;
            ok(owned.w==want&&owned.h==Math.round(src.h*(float)want/width),"legacy mini resolution/aspect ratio");
            src.recycle();worker.one();
            ok(owned.quality==42&&owned.recycles==1,"quality and release after encoding");
            ok(new File(dir,name).isFile()&&!new File(dir,name+".tmp").exists(),"atomic final file publication");
        }
        final java.util.List<Boolean> miniResults=new java.util.ArrayList<>();
        Bitmap savedWithCallback=new Bitmap(720,1280);
        ok(CaptureService.saveMini(savedWithCallback,"mini_saved.jpg",miniResults::add),"callback mini accepted");savedWithCallback.recycle();
        ok(miniResults.isEmpty(),"queued is not saved yet");worker.one();
        ok(miniResults.equals(java.util.Arrays.asList(true))&&new File(dir,"mini_saved.jpg").isFile(),"success callback follows final publication");
        miniResults.clear();Bitmap missingDir=new Bitmap(720,1280);c.dir=null;
        ok(CaptureService.saveMini(missingDir,"mini_failed.jpg",miniResults::add),"unwritable mini initially queued");missingDir.recycle();worker.one();c.dir=dir;
        ok(miniResults.equals(java.util.Arrays.asList(false))&&!new File(dir,"mini_failed.jpg").exists(),"failed write reports failure exactly once");
        miniResults.clear();File blocked=new File(dir,"mini_blocked.jpg");ok(blocked.mkdir(),"block final rename");
        try(FileOutputStream out=new FileOutputStream(new File(blocked,"occupied"))){out.write(1);}
        Bitmap blockedBitmap=new Bitmap(720,1280);ok(CaptureService.saveMini(blockedBitmap,"mini_blocked.jpg",miniResults::add),"blocked rename queued");blockedBitmap.recycle();worker.one();
        ok(miniResults.equals(java.util.Arrays.asList(false))&&!new File(dir,"mini_blocked.jpg.tmp").exists(),"failed rename is reported and tmp cleaned");
        // Artificial malformed names and pre-existing data: these callers are internal;
        // the test checks the real writer, not Android filesystem behavior.
        String miniCase=System.getenv("MINI_CASE");
        if(miniCase==null||miniCase.equals("path")) {
            Bitmap bad=new Bitmap(720,1280);int before=Bitmap.all.size();miniResults.clear();
            ok(!CaptureService.saveMini(bad,"../outside.jpg",miniResults::add),"path traversal must be rejected before queueing");
            ok(Bitmap.all.size()==before&&miniResults.isEmpty(),"invalid path allocates no copy and sends no callback");bad.recycle();
            Bitmap nul=new Bitmap(720,1280);ok(!CaptureService.saveMini(nul,null),"null filename rejected before queueing");nul.recycle();
        }
        if(miniCase==null||miniCase.equals("destination")) {
            File existing=new File(dir,"existing.jpg");java.nio.file.Files.write(existing.toPath(),new byte[]{9,8,7});
            Bitmap candidate=new Bitmap(720,1280);miniResults.clear();ok(CaptureService.saveMini(candidate,"existing.jpg",miniResults::add),"existing destination request accepted for worker check");candidate.recycle();worker.one();
            ok(miniResults.equals(java.util.Arrays.asList(false))&&java.util.Arrays.equals(java.nio.file.Files.readAllBytes(existing.toPath()),new byte[]{9,8,7}),"existing final mini must not be replaced");
        }
        if(miniCase==null||miniCase.equals("temporary")) {
            File existingTmp=new File(dir,"orphan.jpg.tmp");java.nio.file.Files.write(existingTmp.toPath(),new byte[]{7,6,5});
            Bitmap candidate=new Bitmap(720,1280);miniResults.clear();ok(CaptureService.saveMini(candidate,"orphan.jpg",miniResults::add),"orphan tmp request accepted for worker check");candidate.recycle();worker.one();
            ok(miniResults.equals(java.util.Arrays.asList(false))&&java.util.Arrays.equals(java.nio.file.Files.readAllBytes(existingTmp.toPath()),new byte[]{7,6,5})&&!new File(dir,"orphan.jpg").exists(),"pre-existing temporary file must be preserved");
        }
        Bitmap firstMini=new Bitmap(720,1280),secondMini=new Bitmap(720,1280);
        String repeated="step_123_1-0123456789abcdef0123456789abcdef.jpg";
        java.util.List<Boolean> firstResults=new java.util.ArrayList<>(),secondResults=new java.util.ArrayList<>();
        ok(CaptureService.saveMini(firstMini,repeated,firstResults::add)&&CaptureService.saveMini(secondMini,repeated,secondResults::add),"both duplicate requests enter queue");firstMini.recycle();secondMini.recycle();
        worker.one();byte[] original=java.nio.file.Files.readAllBytes(new File(dir,repeated).toPath());worker.one();
        ok(firstResults.equals(java.util.Arrays.asList(true))&&secondResults.equals(java.util.Arrays.asList(false))&&java.util.Arrays.equals(original,java.nio.file.Files.readAllBytes(new File(dir,repeated).toPath())),"duplicate queued writer reports failure without replacing first mini");
        worker.reject=true;ok(!CaptureService.grabTimedFrame((b,t)->{}),"rejected frame post reported");ok(!CaptureVisibilityGuard.busy(),"rejected frame post releases overlay gate");worker.reject=false;
        worker.reject=true;Bitmap rejected=new Bitmap(720,1280);int n=Bitmap.all.size();
        miniResults.clear();ok(!CaptureService.saveMini(rejected,"rejected.jpg",miniResults::add),"rejected write reported");
        ok(miniResults.isEmpty()&&Bitmap.all.get(n).recycles==1&&!rejected.isRecycled(),"rejected post does not callback and releases only owned copy");rejected.recycle();worker.reject=false;
        // Writes, narrowly scoped deletion and barrier run FIFO on the REAL capture method bodies.
        Bitmap toDelete=new Bitmap(720,1280);String mini="cnn_step_123_1.jpg";
        final boolean[] deleted={false},barrier={false};
        ok(CaptureService.saveMini(toDelete,mini),"mini write queued");toDelete.recycle();
        ok(!CaptureService.deleteConfirmedCnnMinis(java.util.Arrays.asList("../other.jpg"),item->{},item->{},()->{}),"path traversal rejected");
        ok(CaptureService.deleteConfirmedCnnMinis(java.util.Arrays.asList(mini),item->deleted[0]=true,item->{throw new AssertionError("delete failed");},()->barrier[0]=true),"mini cleanup and barrier queued as one task");
        worker.one();ok(new File(dir,mini).isFile()&&!deleted[0]&&!barrier[0],"write precedes delete");
        worker.one();ok(!new File(dir,mini).exists()&&deleted[0]&&barrier[0],"deletion precedes completion in same task");
        String runA="cnn_step_123_1-0123456789abcdef0123456789abcdef.jpg";
        String runB="cnn_step_123_1-fedcba9876543210fedcba9876543210.jpg";
        try(FileOutputStream out=new FileOutputStream(new File(dir,runA))){out.write(1);}
        try(FileOutputStream out=new FileOutputStream(new File(dir,runB))){out.write(2);}
        ok(CaptureService.deleteConfirmedCnnMinis(java.util.Arrays.asList(runA),item->{},item->{throw new AssertionError("delete failed");},()->{}),"new run-specific mini name accepted");
        worker.one();ok(!new File(dir,runA).exists()&&new File(dir,runB).exists(),"old run cleanup leaves next run's mini");
        ok(!CaptureService.deleteConfirmedCnnMinis(java.util.Arrays.asList("cnn_step_123_1-notauuid.jpg"),item->{},item->{},()->{}),"malformed run id rejected");
        worker.reject=true;ok(!CaptureService.deleteConfirmedCnnMinis(java.util.Arrays.asList(mini),item->{},item->{},()->{}),"rejected task queues no deletion");worker.reject=false;
        final boolean[] deletionError={false},doneAfterError={false};c.dir=null;
        ok(CaptureService.deleteConfirmedCnnMinis(java.util.Arrays.asList(mini),item->{throw new AssertionError("invalid dir deleted");},item->deletionError[0]=true,()->doneAfterError[0]=true),"failed deletion task queued");
        worker.one();ok(deletionError[0]&&doneAfterError[0],"cleanup failure reported and report-release callback still runs");c.dir=dir;
        Looper.onMain=false;ok(!CaptureService.grabTimedFrame((b,t)->{}),"background full-frame request rejected");ok(!CaptureVisibilityGuard.busy(),"background rejection does not retain gate");Looper.onMain=true;
        Bitmap captured=new Bitmap(720,1280);c.reader.image=new Image(captured);SystemClock.now=123;
        final long[] result={-1};
        ok(CaptureService.grabTimedFrame((b,t)->{ok(b==captured,"original RGB bitmap");result[0]=t;b.recycle();}),"timed capture queued");
        ok(CaptureVisibilityGuard.busy(),"queued frame blocks new overlay");worker.one();ok(!CaptureVisibilityGuard.busy(),"frame completion releases overlay gate");SystemClock.now=9000;main.one();
        ok(result[0]==123,"timestamp is acquisition, not delayed main callback time");
        Bitmap legacy=new Bitmap(720,1280);c.reader.image=new Image(legacy);
        ok(CaptureService.grabFrame(b->{ok(b==legacy,"old FrameDone API preserved");b.recycle();}),"legacy capture queued");worker.one();main.one();
        // A report callback can arrive after its visibility timeout: it must not publish
        // a thumbnail that a different operation could reuse as evidence.
        long thumbBeforeReport=c.lastThumbAt;SystemClock.now=10000;Bitmap report=new Bitmap(720,1280);c.reader.image=new Image(report);
        ok(CaptureService.grabReportFrame(b->{b.recycle();}),"report frame queued");worker.one();main.one();
        ok(c.lastThumbAt==thumbBeforeReport,"report frame must not update shared thumbnail cache");
        Bitmap discarded=new Bitmap(720,1280);c.reader.image=new Image(discarded);main.reject=true;
        ok(CaptureService.grabTimedFrame((b,t)->{throw new AssertionError("rejected main callback ran");}),"capture queued before callback rejection");worker.one();
        ok(discarded.recycles==1,"main callback rejection releases captured bitmap");main.reject=false;
        for(Bitmap b:Bitmap.all)ok(b.recycles==1,"no retained/double-recycled bitmap");
        System.out.println("OK actual capture method excerpts: independent copies, legacy mini360/JPEG42 from 240/360/720/1080 inputs, rejected writes, acquisition timestamp and legacy callback");
    }
}
