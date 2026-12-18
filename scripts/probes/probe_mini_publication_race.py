#!/usr/bin/env python3
"""Known unresolved mini-publication race; inject a replacement after the destination check.

Runs the real extracted saveMini method on JVM doubles. A foreign writer is
artificially scheduled immediately before renameTo; reachability on Android is
not established. Exit 1 means its unconfirmed bytes were replaced. Uses only
independent temporary fixtures and does not access device or production data.
"""
from pathlib import Path
import subprocess,sys,tempfile
root=Path(__file__).resolve().parents[2]
runner=(root/'scripts/test_after_frame_reuse.py').read_text()
runner=runner.replace("REPO = Path(__file__).resolve().parents[1]",f"REPO = Path({str(root)!r})")
needle="cap = (SRC / 'CaptureService.java').read_text()"
insert='''\nneedle = 'saved = ok && !dst.exists() && tmp.renameTo(dst);'\nassert cap.count(needle)==1\ncap = cap.replace(needle, 'saved = ok && !dst.exists() && CaptureMethodsTest.injectAfterCheck(dst) && tmp.renameTo(dst);')\n'''
assert runner.count(needle)==1
runner=runner.replace(needle,needle+insert)
test=(root/'scripts/tests/CaptureMethodsTest.java').read_text()
needle='    static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}'
addition='''\n    static boolean armed;
    static boolean injectAfterCheck(File f)throws Exception {
        if(armed && f.getName().equals("race_mini.jpg")) { armed=false; java.nio.file.Files.write(f.toPath(),new byte[]{9,8,7}); }
        return true;
    }
'''
assert test.count(needle)==1
test=test.replace(needle,needle+addition)
needle='        Looper worker=c.worker.l, main=Looper.getMainLooper();'
addition='''\n        Bitmap race=new Bitmap(720,1280);java.util.List<Boolean> raceResult=new java.util.ArrayList<>();armed=true;
        ok(CaptureService.saveMini(race,"race_mini.jpg",raceResult::add),"queue race test");race.recycle();worker.one();
        File dest=new File(dir,"race_mini.jpg");
        ok(java.util.Arrays.equals(java.nio.file.Files.readAllBytes(dest.toPath()),new byte[]{9,8,7}),"unconfirmed bytes introduced after existence check must survive");
'''
assert test.count(needle)==1
test=test.replace(needle,needle+addition)
with tempfile.TemporaryDirectory(prefix='mini-publish-race-') as t:
    p=Path(t);testfile=p/'CaptureMethodsTest.java';testfile.write_text(test)
    needle="(REPO / 'scripts/tests/CaptureMethodsTest.java').read_text()"
    assert runner.count(needle)==1
    runner=runner.replace(needle,f"Path({str(testfile)!r}).read_text()")
    run=p/'run.py';run.write_text(runner)
    sys.exit(subprocess.run([sys.executable,str(run),*sys.argv[1:]],cwd=root).returncode)
