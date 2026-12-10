#!/usr/bin/env python3
"""Known-negative artificial ordering on extracted visibility methods and JVM doubles.

If a capture starts while no overlay service exists, hideForCapture currently
returns success without registering its owner. This probe then simulates a new
visible overlay instance; it is NOT an execution of Android Service.onCreate.
Exit 1 means the open risk was reproduced. Do not run as a passing regression.
"""
from pathlib import Path
import subprocess,sys,tempfile
root=Path(__file__).resolve().parents[2]
source=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/OverlayService.java').read_text()
assert 'root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);' in source
s=(root/'scripts/test_overlay_visibility_ownership.py').read_text()
s=s.replace('root=Path(__file__).resolve().parents[1]',f'root=Path({str(root)!r})')
needle=' public static void main(String[]a){OverlayService s=new OverlayService();OverlayService.instance=s;Object old=new Object(),next=new Object();'
replacement=''' public static void main(String[]a){Object pending=new Object();OverlayService.instance=null;ok(OverlayService.hideForCapture(pending),"capture allowed without overlay");OverlayService appeared=new OverlayService();OverlayService.instance=appeared;ok(hidden(appeared),"overlay created during an active capture must start hidden");OverlayService s=new OverlayService();OverlayService.instance=s;Object old=new Object(),next=new Object();'''
assert s.count(needle)==1
s=s.replace(needle,replacement)
with tempfile.TemporaryDirectory(prefix='overlay-appears-probe-') as t:
 script=Path(t)/'run.py';script.write_text(s)
 sys.exit(subprocess.run([sys.executable,str(script)]).returncode)
