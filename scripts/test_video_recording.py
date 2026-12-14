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
 public static int[] formats={1,19,21,0x7F420888};
 public CodecCapabilities getCapabilitiesForType(String t){CodecCapabilities c=new CodecCapabilities();c.colorFormats=formats;return c;}
 public static class CodecCapabilities {public static final int COLOR_FormatSurface=1;public int[] colorFormats;}}''',
'android/media/Image.java': '''package android.media; import java.nio.ByteBuffer;
public class Image { public static class Plane {ByteBuffer b;int rs,ps;public Plane(ByteBuffer b,int rs,int ps){this.b=b;this.rs=rs;this.ps=ps;}
 public ByteBuffer getBuffer(){return b;}public int getRowStride(){return rs;}public int getPixelStride(){return ps;}}
 Plane[] p;public Image(Plane[] p){this.p=p;}public Plane[] getPlanes(){return p;}}''',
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
 public static MediaCodec createByCodecName(String s){created++; last=new MediaCodec(); last.name=s; return last;}
 String name="fake-codec"; public static boolean useImage; public List<Long> inputs=new ArrayList<>(); public int inputEos;
 public ByteBuffer in=ByteBuffer.allocate(720*1280*2); public Image image;
 public MediaCodecInfo getCodecInfo(){return new MediaCodecInfo();}
 public int dequeueInputBuffer(long t){return 0;}
 public Image getInputImage(int i){ if(!useImage) return null; int w=720,h=1280; image=new Image(new Image.Plane[]{
   new Image.Plane(ByteBuffer.allocate(w*h),w,1),new Image.Plane(ByteBuffer.allocate(w*h/2),w,2),new Image.Plane(ByteBuffer.allocate(w*h/2),w,2)}); return image;}
 public ByteBuffer getInputBuffer(int i){return in;}
 public void queueInputBuffer(int i,int off,int size,long pts,int flags){ if((flags&BUFFER_FLAG_END_OF_STREAM)!=0){inputEos++;eos=true;} else inputs.add(pts);}
 public String getName(){return name;} public void configure(MediaFormat f,Object a,Object b,int x){}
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
 // 14.12: silent encoder detection (BlueStacks OMX.google: format, then no frames).
 SurfaceVideoRecorder mute=new SurfaceVideoRecorder(new Context(),dir,"mute",720,1280,24,"OMX.google.h264.encoder",false,(f,p)->{});mute.start();
 ok(mute.codecName().equals("OMX.google.h264.encoder")&&!mute.buffered(),"named surface codec");
 ok(!mute.silentSinceStart(SystemClock.now+VideoCodecs.FIRST_OUTPUT_MS-10),"not silent before threshold");
 ok(mute.silentSinceStart(SystemClock.now+VideoCodecs.FIRST_OUTPUT_MS+10),"silent after threshold without frames");
 int rel=MediaCodec.last.releases;mute.abandon("silent");ok(MediaCodec.last.releases==rel+1&&VideoDiagnostics.events.contains("abandon"),"abandon releases codec");
 ok(mute.finish("stop"),"finish after abandon is a no-op");
 // Buffer input: frames from ImageReader converted to YUV, EOS through an empty input buffer.
 for(boolean image: new boolean[]{false,true}){
  MediaCodec.useImage=image;List<File> bufSaved=new ArrayList<>();
  SurfaceVideoRecorder buf=new SurfaceVideoRecorder(new Context(),dir,"buf",720,1280,24,"OMX.google.h264.encoder",true,(f,p)->bufSaved.add(f));
  ok(buf.buffered()&&buf.surface()==null,"buffer mode has no input surface");buf.start();MediaCodec bc=MediaCodec.last;
  YuvFrames y=new YuvFrames(720,1280);java.nio.ByteBuffer rgba=java.nio.ByteBuffer.allocate(720*1280*4);
  for(int i=0;i<rgba.capacity();i+=4){rgba.put(i,(byte)255);rgba.put(i+1,(byte)255);rgba.put(i+2,(byte)255);rgba.put(i+3,(byte)255);}
  y.fromRgba(rgba,720*4,4);
  ok(buf.queueFrame(y,0)&&buf.queueFrame(y,0)&&bc.inputs.get(1)==1,"queued with monotonic PTS "+bc.inputs);
  if(image){ok((bc.image.getPlanes()[0].getBuffer().get(5)&255)==235&&(bc.image.getPlanes()[1].getBuffer().get(2)&255)==128,"planes via getInputImage");}
  else ok((bc.in.get(0)&255)==235&&(bc.in.get(720*1280)&255)==128,"contiguous fallback buffer");
  bc.sample(100,0,1);bc.sample(100,100_000,0);buf.pump();
  ok(buf.frames()==2&&buf.inputFrames()==2,"buffer mode output flows");
  ok(buf.finish("stop")&&bc.inputEos==1&&bufSaved.size()==1,"EOS by empty input buffer, part saved");
  ok(!buf.queueFrame(y,500_000),"no input after finish");
 }
 MediaCodec.useImage=false;
 // 15.12 BlueStacks: кадры только по концу потока. Кусок не считается молчащим и не падает по «6 с без кадров»;
 // по концу потока все кадры попадают в часть.
 List<File> segSaved=new ArrayList<>();
 SurfaceVideoRecorder seg=new SurfaceVideoRecorder(new Context(),dir,"seg",720,1280,24,"OMX.google.h264.encoder",false,(f,p)->segSaved.add(f));
 seg.segmentMode();seg.start();MediaCodec sc=MediaCodec.last;ok(seg.segmented(),"segment flag");
 for(int i=0;i<8;i++){SystemClock.now+=1000;seg.pump();}
 ok(!seg.silentSinceStart(SystemClock.now)&&seg.frames()==0&&sc.sync==0,"segment: silence is normal, no sync spam");
 sc.sample(100,0,1);for(int i=1;i<50;i++)sc.sample(100,i*100_000L,0);
 ok(seg.finish("segment")&&segSaved.size()==1&&seg.frames()==50,"segment flushes all frames at EOS "+seg.frames());
 ok(VideoCodecs.SEGMENT_DRAIN_MS>=SurfaceVideoRecorder.EOS_DRAIN_MS&&SurfaceVideoRecorder.EOS_DRAIN_MS>=4000,"EOS drain long enough for OMX.google (1.47 s seen)");
 System.out.println("PASS: PTS, stall, keyframe rotation, single encoder, stale owner, stop, finalize failure, part limit, silent codec, buffer input, EOS-only segments");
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
            for name in ['SurfaceVideoRecorder.java','VideoTimeline.java','YuvFrames.java','VideoCodecs.java']:
                shutil.copyfile(SRC/name,p/'ru/doublejoy/asylumhelper'/name)
            build=subprocess.run([javac,'-encoding','UTF-8','-d',d]+[str(f) for f in p.rglob('*.java')],capture_output=True,text=True)
            self.assertEqual(build.returncode,0,build.stdout+build.stderr)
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
    def test_yuv_and_attempt_order(self):
        java = os.environ.get('JAVA_HOME', '/tmp/helper-env')
        javac = str(Path(java)/'bin/javac') if (Path(java)/'bin/javac').exists() else shutil.which('javac')
        runjava = str(Path(java)/'bin/java') if (Path(java)/'bin/java').exists() else shutil.which('java')
        test = '''package ru.doublejoy.asylumhelper;
import java.util.*;import java.nio.ByteBuffer;
public class YuvTest { static void ok(boolean b,String m){if(!b)throw new AssertionError(m);}
 public static void main(String[] a){
  YuvFrames f=new YuvFrames(4,2);ByteBuffer b=ByteBuffer.allocate(2*20);
  int[][] px={{255,0,0},{255,0,0},{0,0,255},{0,0,255},{255,0,0},{255,0,0},{0,0,255},{0,0,255}};
  for(int i=0;i<8;i++){int o=(i/4)*20+(i%4)*4;b.put(o,(byte)px[i][0]);b.put(o+1,(byte)px[i][1]);b.put(o+2,(byte)px[i][2]);}
  f.fromRgba(b,20,4);
  ok((f.y[0]&255)==82&&(f.y[2]&255)==41,"BT.601 luma red/blue "+(f.y[0]&255)+" "+(f.y[2]&255));
  ok((f.u[0]&255)==90&&(f.v[0]&255)==240&&(f.u[1]&255)==240&&(f.v[1]&255)==110,"chroma "+(f.u[0]&255)+","+(f.v[0]&255)+" "+(f.u[1]&255)+","+(f.v[1]&255));
  ByteBuffer nv=ByteBuffer.allocate(12);ok(f.writeContiguous(nv,YuvFrames.NV12)==12&&nv.get(8)==f.u[0]&&nv.get(9)==f.v[0],"NV12 interleave");
  ByteBuffer i420=ByteBuffer.allocate(12);f.writeContiguous(i420,YuvFrames.I420);ok(i420.get(8)==f.u[0]&&i420.get(10)==f.v[0],"I420 planes");
  ok(YuvFrames.pickColorFormat(new int[]{21,19})==19&&YuvFrames.pickColorFormat(new int[]{21})==21&&YuvFrames.pickColorFormat(new int[]{0x7F000789})==0,"color pick");
  List<String> enc=Arrays.asList("OMX.google.h264.encoder","c2.android.avc.encoder","OMX.qcom.video.encoder.avc");
  List<String> at=VideoCodecs.attempts(enc,enc,null);
  ok(at.get(0).equals("OMX.qcom.video.encoder.avc|surface")&&at.get(2).equals("OMX.google.h264.encoder|surface")&&at.get(3).equals("OMX.qcom.video.encoder.avc|segment")&&at.get(6).equals("OMX.qcom.video.encoder.avc|buffer")&&at.size()==9,"order "+at);
  at=VideoCodecs.attempts(Arrays.asList("OMX.google.h264.encoder"),Arrays.asList("OMX.google.h264.encoder"),new HashSet<>(Arrays.asList("OMX.google.h264.encoder|surface")));
  ok(at.equals(Arrays.asList("OMX.google.h264.encoder|segment","OMX.google.h264.encoder|buffer","OMX.google.h264.encoder|surface")),"silent last "+at);
  // BlueStacks после 1.0.66: молчали и поверхность, и буфер → следующая запись сразу кусками.
  at=VideoCodecs.attempts(Arrays.asList("OMX.google.h264.encoder"),Arrays.asList("OMX.google.h264.encoder"),new HashSet<>(Arrays.asList("OMX.google.h264.encoder|surface","OMX.google.h264.encoder|buffer")));
  ok(at.get(0).equals("OMX.google.h264.encoder|segment")&&at.size()==3,"bluestacks starts with segments "+at);
  ok(VideoCodecs.segment("x|segment")&&!VideoCodecs.buffer("x|segment")&&VideoCodecs.codec("x|segment").equals("x"),"segment parse");
  ok(VideoCodecs.attempts(new ArrayList<>(),new ArrayList<>(),null).equals(Arrays.asList("|surface"))&&VideoCodecs.codec("|surface")==null,"system default");
  ok(VideoCodecs.buffer("x|buffer")&&!VideoCodecs.buffer("x|surface")&&VideoCodecs.codec("x|buffer").equals("x"),"parse");
  System.out.println("PASS YUV BT.601, NV12/I420, colour pick, attempt order");
 }}'''
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)/'ru/doublejoy/asylumhelper';p.mkdir(parents=True)
            for name in ['YuvFrames.java','VideoCodecs.java']: shutil.copyfile(SRC/name,p/name)
            (p/'YuvTest.java').write_text(test)
            build=subprocess.run([javac,'-encoding','UTF-8','-d',d]+[str(f) for f in p.glob('*.java')],capture_output=True,text=True)
            self.assertEqual(build.returncode,0,build.stdout+build.stderr)
            r=subprocess.run([runjava,'-cp',d,'ru.doublejoy.asylumhelper.YuvTest'],capture_output=True,text=True)
            self.assertEqual(r.returncode,0,r.stdout+r.stderr); print(r.stdout)
    def test_diagnostics_exported(self):
        self.assertIn('VideoDiagnostics.read(context)',(SRC/'CrashDiagnostics.java').read_text())
        self.assertIn('old.length() - 119',(SRC/'VideoDiagnostics.java').read_text())
if __name__=='__main__': unittest.main()
