"""Regression tests for minimal operator UI and fail-closed Android signing."""
import re
import unittest
from pathlib import Path

R = Path(__file__).resolve().parents[1]
MAIN = R/'android/app/src/main/java/com/example/airemote/MainActivity.kt'
BUILD = R/'android/app/build.gradle.kts'
WORKFLOW = R/'.github/workflows/android.yml'


class MinimalUiAndReleaseTest(unittest.TestCase):
    def test_single_operator_console(self):
        s = MAIN.read_text()
        self.assertNotIn('val primaryActions', s)
        self.assertNotIn('val advancedToggle', s)
        self.assertEqual(s.count('button("ВОЙТИ ЧЕРЕЗ CHATGPT")'), 1)
        self.assertEqual(s.count('button("НАЧАТЬ ЗАХВАТ ЭКРАНА")'), 1)
        self.assertIn('СТОП — ПРЕКРАТИТЬ ВСЕ ДЕЙСТВИЯ', s)
        self.assertIn('val pages = listOf(dashboard, journal, settings)', s)
        self.assertIn('diagnostics.text = "Запустить диагностику"', s)

    def test_advanced_is_actually_collapsed(self):
        s = MAIN.read_text()
        self.assertIn('val advanced = LinearLayout', s)
        self.assertIn('visibility = android.view.View.GONE', s)
        self.assertIn('sectionBodies.forEach { (key, other) ->', s)
        self.assertIn('val opened = show && key == name', s)
        self.assertIn('other.visibility = if (opened)', s)
        self.assertIn('content.addView(advanced)', s)
        self.assertIn('advanced.addView(arm', s)
        self.assertIn('advanced.addView(control)', s)
        self.assertIn('page.visibility = if (i == index)', s)
        self.assertIn('showPage(0)', s)

    def test_keystore_is_not_committed(self):
        s = BUILD.read_text()
        self.assertIn('AI_REMOTE_SIGNING_KEYSTORE_PATH', s)
        self.assertIn('signingConfig = signingConfigs.getByName("existingInstallation")', s)
        self.assertIn('applicationIdSuffix = ".dev"', s)
        self.assertIn('versionCode = 75', s)
        self.assertNotIn('storePassword = "android"', s)
        self.assertNotIn('keyPassword = "android"', s)

    def test_workflow_no_unverified_artifact(self):
        w = WORKFLOW.read_text()
        self.assertIn('secrets.EXISTING_APK_KEYSTORE_B64', w)
        self.assertIn('tools/reference_prior_apk_v2.14.41.json', w)
        self.assertIn('tools/verify_android_upgrade.py', w)
        self.assertIn('app:assembleDebug', w)
        self.assertIn('app:testDebugUnitTest', w)
        self.assertLess(w.index('verify_android_upgrade.py'), w.index('actions/upload-artifact@v4'))
        self.assertIn('BLOCKED: prior signing keystore missing', w)


if __name__ == '__main__':
    unittest.main()
