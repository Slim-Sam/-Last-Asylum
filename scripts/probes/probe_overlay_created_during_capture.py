#!/usr/bin/env python3
"""Regression for a window appearing during a capture; JVM doubles, not Android.

The original negative probe bypassed Service.onCreate and therefore cannot
exercise the startup gate. Run actual extracted startup/teardown and capture
methods instead, including a queued shot, cancellation during an in-flight grab,
queued full-frame and thumbnail requests, and rejection of background requests.
Android lifecycle, compositor timing and a hung process still require testing.
"""
from pathlib import Path
import subprocess,sys
root=Path(__file__).resolve().parents[2]
for name in ('test_overlay_capture_start_guard.py','test_capture_shot_callbacks.py',
             'test_capture_thumb_freshness.py','test_after_frame_reuse.py'):
    result=subprocess.run([sys.executable,str(root/'scripts'/name)],cwd=root)
    if result.returncode: sys.exit(result.returncode)
print('PASS capture/overlay startup gate regression (JVM doubles; not Android)')
