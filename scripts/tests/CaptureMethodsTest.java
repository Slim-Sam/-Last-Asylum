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
