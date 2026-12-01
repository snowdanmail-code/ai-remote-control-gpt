"""Regression checks for the compact operator console and isolated lab UI."""
import unittest
from pathlib import Path

BASE = Path(__file__).resolve().parents[1]
KOTLIN = BASE / "android/app/src/main/java/com/example/airemote"

class Code103ConsoleTests(unittest.TestCase):
    def setUp(self):
        self.lab = (KOTLIN / "T051ActionLabActivity.kt").read_text()
        self.main = (KOTLIN / "MainActivity.kt").read_text()

    def test_only_single_lab_run_control(self):
        self.assertEqual(self.lab.count('button("Запустить диагностику")'), 1)
        for label in ('button("ТЕСТ 1', 'button("ТЕСТ 2', 'button("ТЕСТ 3',
                      'button("НАЗАД К ЖУРНАЛУ'):
            self.assertNotIn(label, self.lab)
        self.assertEqual(self.lab.count('button("Сохранить отчёт (JSON)")'), 1)
        self.assertIn('button("STOP — остановить")', self.lab)

    def test_target_precedes_variable_status(self):
        self.assertLess(self.lab.index("root.addView(checkTarget"),
                        self.lab.index("status = TextView"))
        self.assertIn("checkTarget.getLocationOnScreen(location)", self.lab)
        self.assertIn("checkTarget.getLocalVisibleRect(local)", self.lab)
        self.assertIn("T051LabSession.register(ticket, rect)", self.lab)
        self.assertIn("service.dispatchT051LabGesture(ticket, rect.centerX(), rect.centerY())", self.lab)

    def test_no_fake_receipt_and_stop_gates_preserved(self):
        self.assertIn("T051LabSession.receiveTargetTouch(applicationContext, event)", self.lab)
        session = (KOTLIN / "T051LabSession.kt").read_text()
        self.assertIn("event.downTime == receivedDownTime", session)
        self.assertIn("MotionEvent.ACTION_UP", session)
        self.assertNotIn("checkTarget.performClick()", self.lab)
        self.assertIn("OperatorStopStore.isStopped(this)", self.lab)
        self.assertIn("FrameStore.isCapturing", self.lab)
        self.assertIn('finishBatch("STOPPED")', self.lab)
        self.assertIn('finishBatch("FAILED")', self.lab)

    def test_only_one_settings_section_open(self):
        self.assertIn("sectionBodies.forEach { (key, other) ->", self.main)
        self.assertIn("val opened = show && key == name", self.main)
        self.assertIn("root.addView(status, 2", self.main)
        self.assertIn('diagnostics.text = "Запустить диагностику"', self.main)

if __name__ == "__main__":
    unittest.main()
