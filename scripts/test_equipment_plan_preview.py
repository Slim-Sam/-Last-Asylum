#!/usr/bin/env python3
"""Compile/run offline plan-preview tests; no Android build or game interaction."""
from pathlib import Path
import subprocess
import tempfile

repo = Path(__file__).resolve().parents[1]
src = repo / "asylum_helper_apk/src/ru/doublejoy/asylumhelper"
with tempfile.TemporaryDirectory(prefix="equipment-preview-test-") as tmp:
    subprocess.run([
        "javac", "-encoding", "UTF-8", "-d", tmp,
        str(src / "EquipmentTransferPlan.java"),
        str(src / "EquipmentOpPlan.java"),
        str(src / "EquipmentPlanPreview.java"),
        str(repo / "scripts/tests/EquipmentPlanPreviewTest.java"),
    ], check=True)
    subprocess.run([
        "java", "-cp", tmp, "ru.doublejoy.asylumhelper.EquipmentPlanPreviewTest"
    ], check=True)
