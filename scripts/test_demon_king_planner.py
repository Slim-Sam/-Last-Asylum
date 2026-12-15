#!/usr/bin/env python3
"""DemonKingPlanner.java против эталона scripts/demon_king_planner_ref.py. Без телефона и игры.

Эталон пересобирать после правки модели или demon_kit:
    python3 scripts/demon_king_planner_ref.py --expected   (~40 с)
"""
import json
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAR = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/helper-env/json.jar')
FIX = ROOT / 'scripts/fixtures/demon_king'
DATA = ROOT / 'asylum_helper_apk/assets/helper_data.json'


def main():
    data = json.loads(DATA.read_text(encoding='utf-8'))
    assert 'demon_kit' in data, 'нет demon_kit — запустить asylum_helper_apk/build_demon_kit.py'
    missing = set(data['hero_skills']) - set(data['demon_kit']['heroes'])
    assert not missing, f'нет demon_kit для {missing}'
    # demon_kit — только механика героев, без данных аккаунта (правило 1.0.64)
    kit_text = json.dumps(data['demon_kit'], ensure_ascii=False)
    for word in ('squad', 'attack', 'power', 'level"'):
        assert word not in kit_text, word
    # Планировщик только считает: никаких жестов, ни в нём, ни в кнопке плана на плашке.
    src = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
    planner = (src / 'DemonKingPlanner.java').read_text(encoding='utf-8')
    for bad in ('AutoTapService', 'swipe', 'tap(', 'gesture', 'ProfileDb'):
        assert bad not in planner, f'DemonKingPlanner: {bad}'
    overlay = (src / 'OverlayService.java').read_text(encoding='utf-8')
    plan_ui = overlay[overlay.index('private void computeDemonPlan'):overlay.index('static final String DEMON_PLAN_PREFS')]
    assert 'AutoTapService' not in plan_ui and 'new Thread(' in plan_ui, 'план считается в фоне и ничего не нажимает'
    assert 'computeDemonPlan();' in overlay[overlay.index('private void scriptList'):overlay.index('private void modelsMenu')]
    uploader = (src / 'ProfileUploader.java').read_text(encoding='utf-8')
    assert 'pr.put("demon_king_plan"' in uploader, 'план попадает в журнал'
    with tempfile.TemporaryDirectory(prefix='demon-king-') as tmp:
        subprocess.run(['javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-nowarn', '-cp', str(JAR), '-d', tmp,
                        str(ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper/DemonKingPlanner.java'),
                        str(ROOT / 'scripts/tests/DemonKingPlannerTest.java')], check=True)
        subprocess.run(['java', '-Dfile.encoding=UTF-8', '-cp', f'{tmp}:{JAR}', 'ru.doublejoy.asylumhelper.DemonKingPlannerTest',
                        str(DATA), str(FIX / 'profile_20261215.json'), str(FIX / 'expected_plan.json')], check=True)


if __name__ == '__main__':
    main()
