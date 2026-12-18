#!/usr/bin/env python3
"""Decision report storage tests on JVM, not an Android or game test."""
from pathlib import Path
import subprocess,sys,tempfile
repo=Path(__file__).resolve().parents[1]
if len(sys.argv)!=2: raise SystemExit('Передайте путь к org.json jar')
with tempfile.TemporaryDirectory(prefix='helper-decision-test-') as temp:
    root=Path(temp); classes=root/'classes'; classes.mkdir()
    jar=Path(sys.argv[1]).resolve()
    subprocess.run(['javac','-encoding','UTF-8','-source','8','-target','8','-cp',str(jar),'-d',str(classes),
      str(repo/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/DecisionReportStore.java'),str(repo/'scripts/tests/DecisionReportStoreTest.java')],check=True)
    subprocess.run(['java','-cp',f'{classes}:{jar}','ru.doublejoy.asylumhelper.DecisionReportStoreTest',str(root)],check=True)
