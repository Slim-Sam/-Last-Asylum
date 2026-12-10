#!/usr/bin/env python3
"""Known-negative probe: an old caller can invoke restore AFTER a newer hide.

This uses actual overlay methods with artificial sequencing on JVM doubles.
No specific interleaving or consequences have been confirmed on Android.
Exit nonzero reproduces the unresolved ownership problem; do not treat it as
an ordinary passing test until visibility is owned by each operation.
"""
from pathlib import Path
import subprocess,sys,tempfile
root=Path(__file__).resolve().parents[2]
s=(root/'scripts/test_overlay_visibility_order.py').read_text()
s=s.replace('root=Path(__file__).resolve().parents[1]',f'root=Path({str(root)!r})')
needle=' OverlayService.hideForCapture();OverlayService.restore();s.root.flush();ok(s.root.visibility==View.VISIBLE,"current restore must show current overlay");'
replacement=''' OverlayService.hideForCapture(); // old operation hides
 OverlayService.hideForCapture(); // newer operation hides
 OverlayService.restore(); // old operation later calls the unowned restore
 s.root.flush();ok(s.root.visibility==View.INVISIBLE,"old operation must not restore a newer hide");'''
assert s.count(needle)==1
s=s.replace(needle,replacement)
with tempfile.TemporaryDirectory(prefix='overlay-late-probe-') as t:
 script=Path(t)/'run.py';script.write_text(s)
 sys.exit(subprocess.run([sys.executable,str(script)]).returncode)
