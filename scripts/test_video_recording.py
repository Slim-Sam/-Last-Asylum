#!/usr/bin/env python3
"""Execute real recorder/policy on deterministic Android doubles. Not an on-device codec test."""
from pathlib import Path
import os, shutil, subprocess, tempfile, unittest
ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
STUBS = {
'android/content/Context.java': 'package android.content; public class Context {}',
'android/os/SystemClock.java': 'package android.os; public class SystemClock {public static long now; public static long elapsedRealtime(){return now++;}}',
'android/os/Bundle.java': 'package android.os; public class Bundle {public void putInt(String k,int v){}}',
'android/view/Surface.java': 'package android.view; public class Surface {public void release(){}}',
'android/media/MediaFormat.java': '''package android.media; public class MediaFormat {
 public static final String KEY_COLOR_FORMAT="color",KEY_BIT_RATE="bitrate",KEY_FRAME_RATE="fps",KEY_I_FRAME_INTERVAL="iframe";
 public static MediaFormat createVideoFormat(String m,int w,int h){return new MediaFormat();}
 public void setInteger(String k,int v){} public void setLong(String k,long v){} }''',
'android/media/MediaCodecInfo.java': '''package android.media; public class MediaCodecInfo {
 public static class CodecCapabilities {public static final int COLOR_FormatSurface=1;}}''',
'android/media/MediaCodec.java': '''package android.media;
import java.nio.ByteBuffer; import java.util.*; import android.view.Surface; import android.os.Bundle;
public class MediaCodec {
 public static final int CONFIGURE_FLAG_ENCODE=1,BUFFER_FLAG_KEY_FRAME=1,BUFFER_FLAG_CODEC_CONFIG=2,BUFFER_FLAG_END_OF_STREAM=4,
 INFO_TRY_AGAIN_LATER=-1,INFO_OUTPUT_FORMAT_CHANGED=-2;
 public static final String PARAMETER_KEY_REQUEST_SYNC_FRAME="sync";
 public static MediaCodec last; public static int created; public int releases,starts,sync; boolean format,eos;
 public static class BufferInfo { public int offset,size,flags; public long presentationTimeUs;
 public void set(int o,int s,long p,int f){offset=o;size=s;presentationTimeUs=p;flags=f;} }
 Queue<BufferInfo> q=new ArrayDeque<>(); ByteBuffer data=ByteBuffer.allocate(15*1024*1024);
 public void sample(int size,long pts,int flags){BufferInfo b=new BufferInfo();b.set(0,size,pts,flags);q.add(b);}
 public static MediaCodec createEncoderByType(String s){created++; return last=new MediaCodec();}
 public String getName(){return "fake-codec";} public void configure(MediaFormat f,Object a,Object b,int x){}
 public Surface createInputSurface(){return new Surface();} public void start(){starts++;}
 public void stop(){} public void release(){releases++;} public void setParameters(Bundle b){sync++;}
 public MediaFormat getOutputFormat(){return new MediaFormat();} public ByteBuffer getOutputBuffer(int i){return data;}
 public void releaseOutputBuffer(int i,boolean r){}
 public void signalEndOfInputStream(){eos=true;}
 public int dequeueOutputBuffer(BufferInfo out,long wait){
 if(!format){format=true;return INFO_OUTPUT_FORMAT_CHANGED;}
 BufferInfo b=q.poll(); if(b!=null){out.set(b.offset,b.size,b.presentationTimeUs,b.flags);return 0;}
 if(eos){eos=false;out.set(0,0,0,BUFFER_FLAG_END_OF_STREAM);return 0;}return INFO_TRY_AGAIN_LATER;}
}''',
'android/media/MediaMuxer.java': '''package android.media;
import java.io.*;import java.nio.ByteBuffer;import java.util.*;
public class MediaMuxer {
 public static class OutputFormat {public static final int MUXER_OUTPUT_MPEG_4=0;}
 public static boolean failStop; public static int released; public static List<List<Long>> pts=new ArrayList<>();
 List<Long> mine=new ArrayList<>();String path;
 public MediaMuxer(String p,int f)throws Exception {path=p;new FileOutputStream(p).close();pts.add(mine);}
 public int addTrack(MediaFormat f){return 0;} public void start(){}
 public void writeSampleData(int t,ByteBuffer b,MediaCodec.BufferInfo i)throws Exception{
 if(!mine.isEmpty()&&i.presentationTimeUs<=mine.get(mine.size()-1))throw new RuntimeException("PTS backwards");
 mine.add(i.presentationTimeUs);try(FileOutputStream out=new FileOutputStream(path,true)){out.write(1);}}
 public void stop(){if(failStop)throw new RuntimeException("fake finalize failure");}public void release(){released++;}}
''',
'ru/doublejoy/asylumhelper/VideoDiagnostics.java': '''package ru.doublejoy.asylumhelper;
import android.content.Context;import java.util.*;
class VideoDiagnostics {static List<String> events=new ArrayList<>();static void event(Context c,String s,String e,String d){events.add(e);}}
''',
'ru/doublejoy/asylumhelper/VideoTest.java': '''package ru.doublejoy.asylumhelper;
import android.content.Context;import android.os.SystemClock;import android.media.*;import java.io.*;import java.util.*;
public class VideoTest {
 static void ok(boolean b,String why){if(!b)throw new AssertionError(why);}
 public static void main(String[] args)throws Exception{
 VideoTimeline t=new VideoTimeline(0);
 ok(t.timestamp(100,1)==0,"origin");ok(t.timestamp(90,2)==1,"backwards PTS");ok(t.timestamp(100,3)==2,"duplicate PTS");
 ok(!t.stalled(6002)&&t.stalled(6003),"stall boundary");
 Object old=new Object(),active=new Object();ok(!VideoTimeline.belongs(active,old,true),"stale pump");
 ok(!VideoTimeline.belongs(active,active,false),"stop invalidation");
 File dir=new File(args[0]);List<File> saved=new ArrayList<>();
 SurfaceVideoRecorder r=new SurfaceVideoRecorder(new Context(),dir,"test",720,1280,24,(f,p)->saved.add(f));r.start();
 MediaCodec c=MediaCodec.last;
 c.sample(100,1000,0);r.pump();ok(saved.isEmpty(),"wait initial keyframe");
 c.sample(100,2000,1);c.sample((int)VideoTimeline.ROTATE_BYTES,3000,0);r.pump();
 c.sample(100,4000,1);r.pump();ok(saved.size()==1,"first part closed at keyframe");
 ok(c.starts==1&&MediaCodec.created==1,"no encoder restart on rotation");
 ok(MediaMuxer.pts.get(0).get(0)==0&&MediaMuxer.pts.get(1).get(0)==0,"part-local PTS");
 r.finish("user_stop");r.finish("duplicate_stop");ok(saved.size()==2&&c.releases==1,"stop finalizes once");
 int before=MediaCodec.created;ok(!VideoTimeline.belongs(null,r,false)&&MediaCodec.created==before,"no resurrection");
 SurfaceVideoRecorder stalled=new SurfaceVideoRecorder(new Context(),dir,"stall",720,1280,24,(f,p)->{});stalled.start();
 SystemClock.now+=6001;boolean caught=false;try{stalled.pump();}catch(IllegalStateException e){caught=true;}
 ok(caught,"no silent recording after stall");stalled.finish("error");
 SurfaceVideoRecorder longRun=new SurfaceVideoRecorder(new Context(),dir,"long",720,1280,24,(f,p)->{});longRun.start();
 MediaCodec longCodec=MediaCodec.last;
 for(int i=0;i<120;i++){SystemClock.now+=1000;longCodec.sample(100,(long)i*1_000_000, i%30==0?1:0);longRun.pump();}
 ok(longRun.frames()==120&&longCodec.starts==1,"120 seconds without encoder restart");longRun.finish("stop");
 SurfaceVideoRecorder noKey=new SurfaceVideoRecorder(new Context(),dir,"no_key",720,1280,24,(f,p)->{});noKey.start();
 caught=false;for(int i=0;i<7;i++){SystemClock.now+=1000;MediaCodec.last.sample(100,i*1_000_000L,0);try{noKey.pump();}catch(IllegalStateException e){caught=true;break;}}
 ok(caught,"cannot display endless recording without first keyframe");noKey.finish("error");
 int savedBefore=saved.size();
 SurfaceVideoRecorder broken=new SurfaceVideoRecorder(new Context(),dir,"broken",720,1280,24,(f,p)->saved.add(f));broken.start();
 MediaCodec.last.sample(100,0,1);broken.pump();MediaMuxer.failStop=true;ok(!broken.finish("stop"),"finalize failure returned");
 ok(saved.size()==savedBefore,"invalid part not published");
 ok(Arrays.stream(dir.list()).anyMatch(n->n.endsWith(".tmp")),"failed part retained");
 ok(VideoDiagnostics.events.contains("part_finalize_failed"),"failure recorded");MediaMuxer.failStop=false;
 SurfaceVideoRecorder limited=new SurfaceVideoRecorder(new Context(),dir,"limit",720,1280,1,(f,p)->{});limited.start();
 MediaCodec.last.sample((int)VideoTimeline.ROTATE_BYTES,0,1);limited.pump();MediaCodec.last.sample(100,1000,1);
 caught=false;try{limited.pump();}catch(IllegalStateException e){caught=true;}ok(caught,"part limit");limited.finish("limit");
 System.out.println("PASS: PTS, stall, keyframe rotation, single encoder, stale owner, stop, finalize failure, part limit");
 }}'''
}
class VideoRecordingTests(unittest.TestCase):
    def test_real_recorder_on_doubles(self):
        java = os.environ.get('JAVA_HOME', '/tmp/helper-env')
        javac = str(Path(java)/'bin/javac') if (Path(java)/'bin/javac').exists() else shutil.which('javac')
        runjava = str(Path(java)/'bin/java') if (Path(java)/'bin/java').exists() else shutil.which('java')
        self.assertTrue(javac and runjava, 'JDK required')
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)
            for name,content in STUBS.items():
                f=p/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(content)
            for name in ['SurfaceVideoRecorder.java','VideoTimeline.java']:
                shutil.copyfile(SRC/name,p/'ru/doublejoy/asylumhelper'/name)
            subprocess.run([javac,'-d',d]+[str(f) for f in p.rglob('*.java')],check=True,capture_output=True)
            out=p/'files';out.mkdir()
            result=subprocess.run([runjava,'-cp',d,'ru.doublejoy.asylumhelper.VideoTest',str(out)],check=True,capture_output=True,text=True)
            print(result.stdout)
    def test_service_does_not_restart_or_accept_stale_pumps(self):
        s=(SRC/'CaptureService.java').read_text()
        self.assertNotIn('MediaRecorder',s)
        self.assertNotIn('continueNextPart',s)
        self.assertIn('VideoTimeline.belongs(video, owner, recording)',s)
        self.assertIn('video = null; // queued pumps',s)
        self.assertNotIn('устройство потеряло',s)
    def test_diagnostics_exported(self):
        self.assertIn('VideoDiagnostics.read(context)',(SRC/'CrashDiagnostics.java').read_text())
        self.assertIn('old.length() - 119',(SRC/'VideoDiagnostics.java').read_text())
if __name__=='__main__': unittest.main()
