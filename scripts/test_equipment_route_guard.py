#!/usr/bin/env python3
"""Regression checks for the temporary fail-closed legacy equipment path.

These checks inspect source only. They do not establish screen recognition,
Android runtime behaviour, nor safety of earlier navigation/hero matching.
"""
from pathlib import Path
import unittest

SOURCE = (Path(__file__).resolve().parents[1] / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper/AutoRoute.java').read_text(encoding='utf-8')


class GuardTest(unittest.TestCase):
    def test_no_old_call_to_slot_analysis(self):
        # Declaration only; the previous heroDirty branch must not call it.
        self.assertEqual(SOURCE.count('analyzeSlots()'), 1)

    def test_slot_scanner_stops_without_tapping(self):
        body = SOURCE.split('private void scanNext() {', 1)[1].split('private int slotIndex(', 1)[0]
        self.assertIn('stop(', body)
        self.assertNotIn('tap(', body)
        self.assertNotIn('CaptureService', body)

    def test_hero_candidate_stops_before_any_profile_update_or_slots(self):
        after = SOURCE.split('hero = db.heroByFp(avFp, nameCols);', 1)[1].split('private static String delta(', 1)[0]
        self.assertIn('stop(', after)
        for forbidden in ('updateStats(', 'setSquad(', 'nextHero(', 'analyzeSlots(', 'tap('):
            self.assertNotIn(forbidden, after)



if __name__ == '__main__':
    unittest.main()
