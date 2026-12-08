import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
SRC = ROOT / "android/app/src/main/java/com/example/airemote"


class VisibleCardOverlaySourceTests(unittest.TestCase):
    def test_cards_are_shown_inside_the_app_only(self):
        service = (SRC / "LiveGestureAccessibilityService.kt").read_text()
        self.assertNotIn("VisibleCardOverlayController", service)
        self.assertNotIn("cardOverlay.show(", service)
        ui = (SRC / "MainActivity.kt").read_text()
        self.assertIn("FrameStore.cardConsensus.current(", ui)
        self.assertIn('val overview = live.overview + "\\n" + cardsLine', ui)
        self.assertIn("VisibleCardOverlayText::readable", ui)
        self.assertIn("journal.addView(operatorOverview)", ui)

    def test_cards_display_model_cannot_perform_game_actions(self):
        source = (SRC / "VisibleCardOverlayText.kt").read_text()
        for forbidden in ("dispatchGesture(", "requestVerifiedAction(",
                          "ChatGptCloudBridge.askPrompt("):
            self.assertNotIn(forbidden, source)


if __name__ == "__main__":
    unittest.main()
