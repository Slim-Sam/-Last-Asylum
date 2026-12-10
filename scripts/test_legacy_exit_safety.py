#!/usr/bin/env python3
"""Exercise legacy HeroSweep exit method with artificial queue/foreground failures; not Android."""
from pathlib import Path
import shutil,subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/AutoRoute.java').read_text()
a=s.index('        private void finish(String why) {',s.index('    static final class HeroSweep'))
b=s.index('        private boolean expired()',a)
method=s[a:b]
code='''package ru.doublejoy.asylumhelper;
class Bitmap {boolean recycled;void recycle(){recycled=true;}}
class Handler {int calls,rejectAt;java.util.ArrayDeque<Runnable> q=new java.util.ArrayDeque<>();boolean postDelayed(Runnable r,long t){if(++calls==rejectAt)return false;q.add(r);return true;}void run(){while(!q.isEmpty())q.remove().run();}}
class AutoTapService {static String fg="game";static int backs;static boolean enabled(){return true;}static String foreground(){return fg;}static boolean back(){backs++;return true;}}
class CaptureService {interface Done{void done(Bitmap b);}static boolean reject;static Done pending;static boolean grabFrame(Done d){if(reject)return false;pending=d;return true;}}
class Db {void addChange(String s){}}
class Sweep {static final String GAME="game";static final long TAP_WAIT=1600;static Handler main;boolean stopped,exiting;int token;Db db=new Db();void stop(String s){stopped=true;token++;}static boolean isList=true;static boolean listScreen(Bitmap b){return isList;}static int goldBtn(Bitmap b){return 0;}void start(){finish("end");}
''' + method + '''}
class Test {static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}static Sweep start(){Sweep.main=new Handler();AutoTapService.fg="game";AutoTapService.backs=0;CaptureService.reject=false;CaptureService.pending=null;Sweep.isList=true;return new Sweep();}
 public static void main(String[]args){
 Sweep s=start();Sweep.main.rejectAt=1;s.start();ok(s.stopped&&AutoTapService.backs==1,"rejected exit delay stops");
 s=start();CaptureService.reject=true;s.start();Sweep.main.run();ok(s.stopped&&AutoTapService.backs==1,"rejected frame request stops");
 s=start();s.start();AutoTapService.fg="other";Sweep.main.run();if(CaptureService.pending!=null)CaptureService.pending.done(new Bitmap());ok(s.stopped&&AutoTapService.backs==1,"foreground change before frame prevents second back");
 s=start();s.start();Sweep.main.run();AutoTapService.fg="other";Bitmap foreign=new Bitmap();CaptureService.pending.done(foreign);ok(foreign.recycled&&s.stopped&&AutoTapService.backs==1,"foreground change after frame request prevents second back");
 s=start();s.start();Sweep.main.run();CaptureService.pending.done(null);ok(s.stopped&&AutoTapService.backs==1,"empty frame stops without second back");
 s=start();Sweep.isList=false;s.start();Sweep.main.run();CaptureService.pending.done(new Bitmap());ok(s.stopped&&AutoTapService.backs==1,"unrecognized dark screen cannot justify second back");
 s=start();s.start();Sweep.main.run();Sweep.main.rejectAt=2;CaptureService.pending.done(new Bitmap());ok(s.stopped&&AutoTapService.backs==2,"rejected second delay stops");
 s=start();s.start();Sweep.main.run();CaptureService.Done cb=CaptureService.pending;cb.done(new Bitmap());cb.done(new Bitmap());Sweep.main.run();ok(s.stopped&&AutoTapService.backs==2,"duplicate frame callback cannot send a third back");
 s=start();s.start();Sweep.main.run();cb=CaptureService.pending;s.stop("cancel");Bitmap late=new Bitmap();cb.done(late);ok(late.recycled&&AutoTapService.backs==1,"late frame after stop is recycled without input");
 System.out.println("PASS actual legacy HeroSweep exit: refusal, foreground, unrecognized frame and duplicate callback");}}
'''
with tempfile.TemporaryDirectory(prefix='legacy-exit-') as t:
 p=Path(t);f=p/'ru/doublejoy/asylumhelper/Test.java';f.parent.mkdir(parents=True);f.write_text(code)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),str(f)],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.Test'],check=True)
