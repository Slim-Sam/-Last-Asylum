#!/usr/bin/env python3
"""Regression: accepted mini write must report a subsequent storage failure.

Uses actual extracted CaptureService methods with deterministic worker/bitmap doubles.
The test injects missing storage; it does not establish Android reachability or durability.
"""
from pathlib import Path
import subprocess, sys, tempfile
root=Path(__file__).resolve().parents[2]
runner=(root/'scripts/test_after_frame_reuse.py').read_text()
test=(root/'scripts/tests/CaptureMethodsTest.java').read_text()
needle='        worker.reject=true;Bitmap rejected=new Bitmap(720,1280);int n=Bitmap.all.size();'
addition='''        c.dir=null;Bitmap noStorage=new Bitmap(720,1280);java.util.List<Boolean> completion=new java.util.ArrayList<>();
        boolean accepted=CaptureService.saveMini(noStorage,"queued-but-not-written.jpg",completion::add);noStorage.recycle();
        ok(accepted&&completion.isEmpty(),"accepted is not yet a completed write");worker.one();c.dir=dir;
        ok(completion.equals(java.util.Arrays.asList(false))&&!new File(dir,"queued-but-not-written.jpg").exists(),"failed publication must report failure");
        System.out.println("PASS: accepted mini write reports missing storage");
'''
assert test.count(needle)==1
test=test.replace(needle,addition+needle)
needle="REPO = Path(__file__).resolve().parents[1]"
assert runner.count(needle)==1
runner=runner.replace(needle,f'REPO = Path({str(root)!r})')
with tempfile.TemporaryDirectory(prefix='mini-failure-probe-') as tmp:
 p=Path(tmp); fixture=p/'CaptureMethodsTest.java';fixture.write_text(test)
 needle="(REPO / 'scripts/tests/CaptureMethodsTest.java').read_text()"
 assert runner.count(needle)==1
 runner=runner.replace(needle,f'Path({str(fixture)!r}).read_text()')
 script=p/'runner.py';script.write_text(runner)
 sys.exit(subprocess.run([sys.executable,str(script),*sys.argv[1:]]).returncode)
