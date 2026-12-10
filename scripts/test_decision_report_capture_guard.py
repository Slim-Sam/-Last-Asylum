#!/usr/bin/env python3
"""Static regression guards; not proof of Android behaviour or image recognition."""
from pathlib import Path
import unittest
src=(Path(__file__).resolve().parents[1]/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/OverlayService.java').read_text(encoding='utf8')
block=src.split('private void captureReport() {',1)[1].split('/** Teacher completion',1)[0]
class CaptureGuard(unittest.TestCase):
    def test_manual_capture_has_no_game_action_or_uploader(self):
        for forbidden in ('AutoTapService.', 'ProfileUploader.', 'startActivity(', '.tap(', '.back('):
            self.assertNotIn(forbidden,block)
        self.assertIn('CaptureService.grabReportFrame',block)
    def test_unknown_screen_and_no_action_are_explicit(self):
        self.assertIn('Экран не подтверждён',block)
        self.assertIn('ExperimentalIconDetector.load',block)
        self.assertIn('Нажатие запрещено',block)
        self.assertIn('"none",null,"not_applicable"',block)
        self.assertIn('bitmap.recycle()',block)
    def test_capture_rejected_while_recording(self):
        self.assertIn('CaptureService.isVideoMode()',block)
if __name__=='__main__': unittest.main()
