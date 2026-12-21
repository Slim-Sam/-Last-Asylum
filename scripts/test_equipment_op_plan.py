#!/usr/bin/env python3
"""Compile/run offline equipment-op-plan tests; no Android build or game interaction."""
from pathlib import Path
import subprocess
import tempfile

repo = Path(__file__).resolve().parents[1]
src = repo / "asylum_helper_apk/src/ru/doublejoy/asylumhelper"
with tempfile.TemporaryDirectory(prefix="equipment-op-test-") as tmp:
    subprocess.run([
        "javac", "-encoding", "UTF-8", "-d", tmp,
        str(src / "EquipmentTransferPlan.java"),
        str(src / "EquipmentOpPlan.java"),
        str(src / "EquipmentJournal.java"),
        str(src / "EquipmentRunner.java"),
        str(repo / "scripts/tests/EquipmentOpPlanTest.java"),
    ], check=True)
    subprocess.run([
        "java", "-cp", tmp, "ru.doublejoy.asylumhelper.EquipmentOpPlanTest"
    ], check=True)
