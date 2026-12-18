#!/usr/bin/env python3
"""Compile/run offline transfer-plan tests; no Android build or game interaction."""
from pathlib import Path
import subprocess
import tempfile

repo = Path(__file__).resolve().parents[1]
with tempfile.TemporaryDirectory(prefix="equipment-transfer-test-") as tmp:
    subprocess.run([
        "javac", "-encoding", "UTF-8", "-d", tmp,
        str(repo / "asylum_helper_apk/src/ru/doublejoy/asylumhelper/EquipmentTransferPlan.java"),
        str(repo / "scripts/tests/EquipmentTransferPlanTest.java"),
    ], check=True)
    subprocess.run([
        "java", "-cp", tmp, "ru.doublejoy.asylumhelper.EquipmentTransferPlanTest"
    ], check=True)
