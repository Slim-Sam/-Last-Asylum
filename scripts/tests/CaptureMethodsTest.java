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
        worker.reject=true;Bitmap rejected=new Bitmap(720,1280);int n=Bitmap.all.size();
        ok(!CaptureService.saveMini(rejected,"rejected.jpg"),"rejected write reported");
        ok(Bitmap.all.get(n).recycles==1&&!rejected.isRecycled(),"rejected post releases only owned copy");rejected.recycle();worker.reject=false;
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
        Bitmap captured=new Bitmap(720,1280);c.reader.image=new Image(captured);SystemClock.now=123;
        final long[] result={-1};
        ok(CaptureService.grabTimedFrame((b,t)->{ok(b==captured,"original RGB bitmap");result[0]=t;b.recycle();}),"timed capture queued");
        worker.one();SystemClock.now=9000;main.one();
        ok(result[0]==123,"timestamp is acquisition, not delayed main callback time");
        Bitmap legacy=new Bitmap(720,1280);c.reader.image=new Image(legacy);
        ok(CaptureService.grabFrame(b->{ok(b==legacy,"old FrameDone API preserved");b.recycle();}),"legacy capture queued");worker.one();main.one();
        Bitmap discarded=new Bitmap(720,1280);c.reader.image=new Image(discarded);main.reject=true;
        ok(CaptureService.grabTimedFrame((b,t)->{throw new AssertionError("rejected main callback ran");}),"capture queued before callback rejection");worker.one();
        ok(discarded.recycles==1,"main callback rejection releases captured bitmap");main.reject=false;
        for(Bitmap b:Bitmap.all)ok(b.recycles==1,"no retained/double-recycled bitmap");
        System.out.println("OK actual capture method excerpts: independent copies, legacy mini360/JPEG42 from 240/360/720/1080 inputs, rejected writes, acquisition timestamp and legacy callback");
    }
}
