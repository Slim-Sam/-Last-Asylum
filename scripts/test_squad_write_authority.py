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

    def test_observation_and_report_are_not_silently_accepted(self):
        runner = (JAVA / 'HeroInspectorRunner.java').read_text()
        self.assertIn('boolean applied = db.updateSquadFromHeroInspection', runner)
        self.assertIn('observed && !applied', runner)
        save = runner.split('private void saveVerifiedHeroToProfile',1)[1].split('private void logStepToProfileDb',1)[0]
        self.assertNotIn('catch (Exception ignored)', save)
        self.assertIn('throw new IllegalStateException', save)
        self.assertIn('engine.screenshotExpectationObserved(inFlightExpectation, afterBm, plan)', runner)
        self.assertIn('verified ? "confirmed" : "captured"', runner)
        # Finding 40: every finished step joins the hero segment, but only a confirmed one with a known
        # expectation can become an independent next-frame cleanup candidate.
        finish = runner.split('private synchronized boolean finishReportCaptured(',1)[1].split('private void finishReportNotDispatched',1)[0]
        self.assertIn('if (cleanupSuccessfulScreens && !stopped)', finish)
        self.assertIn('verified && inFlightExpectation != null', finish)
        self.assertIn('if (item.verified) pendingCleanup = item;', finish)
        self.assertIn('readSquadWhite', (JAVA / 'DigitOcr.java').read_text())
        ocr = (JAVA / 'RuTextOcrCnn.java').read_text()
        for field in ['mask_rows','input_width','candidate','margin','reason']:
            self.assertIn('"'+field+'"', ocr)

    def test_ui_uses_database_not_snapshot_assignments(self):
        html = (ROOT / 'asylum_helper_apk/assets/helper.html').read_text()
        current = html.split('function renderSquadView(){', 1)[1].split("document.querySelectorAll('#squad-tabs", 1)[0]
        self.assertIn("h.squad_source === 'hero_inspector'", current)
        self.assertNotIn('SQUADS_DATA[', current)
        index = html.split('function squadIndexOfHero(name){',1)[1].split('function makeAccordionEl',1)[0]
        self.assertNotIn('SQUADS_DATA', index)
        self.assertIn('findDbHero(name)', index)

if __name__ == '__main__':
    unittest.main(verbosity=2)
