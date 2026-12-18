#!/usr/bin/env python3
"""Offline tests for equipment operations: plan, gate, journal, restore, runner.

No Android build, no game interaction: a fake game is used by EquipmentOpPlanTest.
"""
from pathlib import Path
import subprocess
import tempfile

repo = Path(__file__).resolve().parents[1]
src = repo / "asylum_helper_apk/src/ru/doublejoy/asylumhelper"
files = [
    src / "EquipmentTransferPlan.java",
    src / "EquipmentOpPlan.java",
    src / "EquipmentJournal.java",
    src / "EquipmentRunner.java",
    repo / "scripts/tests/EquipmentOpPlanTest.java",
]
with tempfile.TemporaryDirectory(prefix="equipment-op-test-") as tmp:
    subprocess.run(["javac", "-encoding", "UTF-8", "-source", "8", "-target", "8", "-nowarn",
                    "-d", tmp, *map(str, files)], check=True)
    subprocess.run(["java", "-Dfile.encoding=UTF-8", "-cp", tmp,
                    "ru.doublejoy.asylumhelper.EquipmentOpPlanTest"], check=True)
