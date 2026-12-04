from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1] / "android/app/src/main/java/com/example/airemote"

class TableRotationAndLatency(unittest.TestCase):
    def test_confirmed_return_restarts_lobby(self):
        exit_code = (ROOT / "OnDeviceOneWinTableAutoExit.kt").read_text()
        self.assertIn("phase != OneWinTableExitPhase.RETURNED || returnedConsumed", exit_code)
        self.assertIn("origin.windowGeneration != lobbyCandidateWindow", exit_code)
        capture = (ROOT / "CaptureService.kt").read_text()
        transition = capture.split("takeConfirmedReturn(applicationContext, origin)", 1)[1].split("val seatedSerial", 1)[0]
        self.assertLess(transition.index("prepareForTableChange"), transition.index("OnDeviceCashLobbySelection.start"))
        self.assertLess(transition.index("OnDeviceOneWinPreSeatScanner.stop"), transition.index("OnDeviceCashLobbySelection.start"))
        self.assertIn("lastExitArmSeatSerial", capture)
    def test_table_switch_preserves_authorization(self):
        runtime = (ROOT / "AutonomousAndroidRuntime.kt").read_text()
        part = runtime.split("fun prepareForTableChange", 1)[1].split("fun stop(", 1)[0]
        self.assertIn("hasUnconfirmedAction()", part)
        self.assertIn("retireSettledTable()", part)
        self.assertIn("OnDeviceVerifiedGptTurnRequests.reset()", part)
        self.assertNotIn("LiveGamePermissionGate.revoke()", part)
    def test_model_cache_and_stale_result(self):
        cloud = (ROOT / "ChatGptCloudBridge.kt").read_text()
        self.assertIn("it.generation == generation && it.bearerDigest == bearerDigest", cloud)
        self.assertIn("tokenReadyAt - it.atMs in 0L..60_000L", cloud)
        self.assertIn("reuseTurnModel = true", cloud)
        self.assertIn("if (reuseTurnModel) turnModelCache = null", cloud)
        self.assertIn("stillNeeded() && proposalAdmission(review.proposal)", cloud)
        ui = (ROOT / "OnDeviceOneWinRecordedTableUi.kt").read_text()
        self.assertIn("screenModeActive()) 650L", ui)
if __name__ == "__main__":
    unittest.main()
