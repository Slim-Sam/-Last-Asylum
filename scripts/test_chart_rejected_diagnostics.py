#!/usr/bin/env python3
"""Real 11.12 chart pages verify fully; a refused percent section keeps diagnostics but shows no rows."""
import subprocess, sys, tempfile
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]; SRC=ROOT/'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR=Path(sys.argv[1] if len(sys.argv)>1 else '/tmp/helper-env/json.jar')
import ast
wanted={'android/graphics/Bitmap.java','android/content/res/AssetManager.java','android/content/Context.java','android/util/AtomicFile.java'}; stubs={}
for n in ast.walk(ast.parse((ROOT/'scripts/test_cnn_vision_and_route.py').read_text())):
    if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr=='write_text' and n.args:
        d=n.func.value
        if isinstance(d,ast.BinOp) and isinstance(d.right,ast.Constant) and d.right.value in wanted:stubs[d.right.value]=ast.literal_eval(n.args[0])
assert set(stubs)==wanted
with tempfile.TemporaryDirectory(prefix='chart-rejected-') as tmp:
    work=Path(tmp)
    for name,text in stubs.items():
        p=work/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(text)
    classes=work/'classes';classes.mkdir()
    files=[str(p) for p in work.rglob('*.java')]+[str(SRC/(n+'.java')) for n in ('ErrorPlate','HeroScreen','DigitOcr','CnnOps','HeroIdCnn','SceneUiCnn','RuTextOcrCnn','EquipmentObservationStore','VerifiedEquipmentCache','EquipmentTable','HeroInspectorEngine','ProfileDb')]+[str(ROOT/'scripts/tests/ChartRejectedDiagnosticsTest.java')]
    subprocess.run(['javac','-nowarn','-encoding','UTF-8','-source','8','-target','8','-cp',str(JAR),'-d',str(classes),*files],check=True)
    subprocess.run(['java','-cp',f'{classes}:{JAR}','ru.doublejoy.asylumhelper.ChartRejectedDiagnosticsTest',str(ROOT/'scripts/fixtures/skill_geometry57/grenwald_chart_pages.json')],check=True)
