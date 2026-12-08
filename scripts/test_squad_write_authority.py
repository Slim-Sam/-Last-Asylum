#!/usr/bin/env python3
"""Architectural guard: only the current CNN runner can invoke the assignment writer."""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'

class SquadWriteAuthorityTest(unittest.TestCase):
    def test_only_inspector_calls_assignment_writer(self):
        callers = []
        for path in JAVA.glob('*.java'):
            if path.name != 'ProfileDb.java' and re.search(r'\bupdateSquadFromHeroInspection\s*\(', path.read_text()):
                callers.append(path.name)
            self.assertNotRegex(path.read_text(), r'\bsetSquad\s*\(')
        self.assertEqual(callers, ['HeroInspectorRunner.java'])
        runner = (JAVA / 'HeroInspectorRunner.java').read_text()
        self.assertIn('rec.optBoolean("squad_observed", false)', runner)

    def test_ui_uses_database_not_snapshot_assignments(self):
        html = (ROOT / 'asylum_helper_apk/assets/helper.html').read_text()
        current = html.split('function renderSquadView(){', 1)[1].split('function renderSquadSnapshotView(){', 1)[0]
        self.assertIn("h.squad_source === 'hero_inspector'", current)
        self.assertNotIn('SQUADS_DATA[', current)
        index = html.split('function squadIndexOfHero(name){',1)[1].split('function buildBaselinePctSections',1)[0]
        self.assertNotIn('SQUADS_DATA', index)
        self.assertIn('findDbHero(name)', index)

if __name__ == '__main__':
    unittest.main(verbosity=2)
