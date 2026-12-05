#!/usr/bin/env python3
"""Compile and exercise equipment observations with local org.json; not Android."""
from pathlib import Path
import subprocess
import sys
import tempfile

repo = Path(__file__).resolve().parents[1]
if len(sys.argv) != 2:
    raise SystemExit('Передайте путь к org.json jar')
jar = Path(sys.argv[1]).resolve()
with tempfile.TemporaryDirectory(prefix='equipment-observations-test-') as temp:
    root = Path(temp)
    classes = root / 'classes'
    classes.mkdir()
    subprocess.run(['javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8',
                    '-cp', str(jar), '-d', str(classes),
                    str(repo / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper/EquipmentObservationStore.java'),
                    str(repo / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper/EquipmentStorageSelfTest.java'),
                    str(repo / 'scripts/tests/EquipmentObservationStoreTest.java')], check=True)
    subprocess.run(['java', '-cp', f'{classes}:{jar}',
                    'ru.doublejoy.asylumhelper.EquipmentObservationStoreTest', str(root)], check=True)
