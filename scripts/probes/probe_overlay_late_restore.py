#!/usr/bin/env python3
"""Regression for the former unowned late restore, on actual JVM-extracted methods.

Before ownership was introduced this artificial ordering showed the overlay.
Now the old and new operations use independent identity tokens; the old
release must leave the newer hide active. This is not an Android test.
"""
from pathlib import Path
import subprocess,sys,tempfile
root=Path(__file__).resolve().parents[2]
s=(root/'scripts/test_overlay_visibility_order.py').read_text()
s=s.replace('root=Path(__file__).resolve().parents[1]',f'root=Path({str(root)!r})')
needle=' OverlayService.hideForCapture(a);OverlayService.restore(a);s.root.flush();ok(s.root.visibility==View.VISIBLE,"current restore must show current overlay");'
replacement=''' OverlayService.hideForCapture(a); // old operation hides
 OverlayService.hideForCapture(b); // newer operation hides
 OverlayService.restore(a); // old operation completes after the newer hide
 s.root.flush();ok(s.root.visibility==View.INVISIBLE,"old owner must not restore a newer hide");
 OverlayService.restore(b);s.root.flush();ok(s.root.visibility==View.VISIBLE,"new owner can release its hide");'''
assert s.count(needle)==1
s=s.replace(needle,replacement)
with tempfile.TemporaryDirectory(prefix='overlay-late-probe-') as t:
 script=Path(t)/'run.py';script.write_text(s)
 sys.exit(subprocess.run([sys.executable,str(script)]).returncode)
