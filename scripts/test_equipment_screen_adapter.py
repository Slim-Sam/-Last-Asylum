#!/usr/bin/env python3
"""Compile/run offline screen-adapter contract tests; no Android build or game interaction."""
from pathlib import Path
import subprocess
import tempfile

repo = Path(__file__).resolve().parents[1]
src = repo / "asylum_helper_apk/src/ru/doublejoy/asylumhelper"
with tempfile.TemporaryDirectory(prefix="equipment-adapter-test-") as tmp:
    subprocess.run([
        "javac", "-encoding", "UTF-8", "-d", tmp,
        str(src / "EquipmentTransferPlan.java"),
        str(src / "EquipmentScreenAdapter.java"),
        str(repo / "scripts/tests/EquipmentScreenAdapterTest.java"),
    ], check=True)
    subprocess.run([
        "java", "-cp", tmp, "ru.doublejoy.asylumhelper.EquipmentScreenAdapterTest"
    ], check=True)
