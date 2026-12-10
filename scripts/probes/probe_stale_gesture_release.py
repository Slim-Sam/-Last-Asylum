#!/usr/bin/env python3
"""Historical race reproduction, now part of recorded-route regression.

Before ownership was added, an old Player's deferred task disabled passthrough
for a new operation. The regression runs actual Player with a simulated new
owner. It does not establish Android device reachability or gesture delivery.
"""
from pathlib import Path
import subprocess,sys
root=Path(__file__).resolve().parents[2]
sys.exit(subprocess.run([sys.executable,str(root/'scripts/test_recorded_route_safety.py')]).returncode)
