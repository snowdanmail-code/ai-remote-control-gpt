"""Source-contract checks for the Android operator-only automation switch.

Not an Android runtime test. The Kotlin behavioral checks are in the companion
OperatorAutomationAuthorizationScenarios.kt file.
"""
from pathlib import Path
import unittest

BASE = Path(__file__).resolve().parents[1] / 'android/app/src/main/java/com/example/airemote'

class OperatorAuthorizationSourceTest(unittest.TestCase):
    def test_user_has_real_permission_switch(self):
        src = (BASE / 'MainActivity.kt').read_text()
        self.assertIn('РАЗРЕШИТЬ КАСАНИЯ ДЛЯ ПОДТВЕРЖДЁННОГО ПРИЛОЖЕНИЯ', src)
        self.assertIn('requestAutomationAuthorization()', src)
        self.assertIn('Разрешаю управление', src)
        self.assertIn('OperatorAutomationAuthorization.assess(request)', src)
        self.assertIn('LiveGamePermissionGate.grantForVerifiedEnvironment(', src)

    def test_stop_revokes_authorization(self):
        stop = (BASE / 'OperatorStopStore.kt').read_text()
        runtime = (BASE / 'AutonomousAndroidRuntime.kt').read_text()
        self.assertIn('LiveGamePermissionGate.revoke()', stop)
        self.assertIn('LiveGamePermissionGate.revoke()', runtime)

    def test_ocr_does_not_forge_verified_hand(self):
        src = (BASE / 'AutonomousAndroidRuntime.kt').read_text()
        self.assertIn('onVerifiedObservation(if (tiedToCurrent && independentlyBound && permittedByTurn) obs else null, now,', src)
        diagnostic_body = src.split('fun acceptAutomaticDiagnostic(', 1)[1].split('fun acceptVerifiedObservation(', 1)[0]
        self.assertNotIn('onVerifiedObservation(', diagnostic_body)
        self.assertIn('tableHandIndependentlyVerified', (BASE / 'AutonomousActionLoop.kt').read_text())

    def test_gesture_transport_still_checks_permission(self):
        src = (BASE / 'LiveGestureAccessibilityService.kt').read_text()
        self.assertIn('LiveGamePermissionGate.permitted()', src)
        self.assertIn('OperatorStopStore.isStopped(context)', src)

    def test_unverified_buy_in_cannot_dispatch_a_debit(self):
        service = (BASE / 'LiveGestureAccessibilityService.kt').read_text()
        buy_in = service.split('internal fun offerOneWinBuyInNavigation(', 1)[1]
        buy_in = buy_in.split('internal fun offerOneWinVacantSeatEntry(', 1)[0]
        guard = buy_in.index('if (ticket.purpose == OneWinBuyInTapPurpose.CONFIRM_OK ||')
        self.assertLess(guard, buy_in.index('reject(); return@post', guard))
        self.assertLess(buy_in.index('reject(); return@post', guard),
                        buy_in.index('dispatchGesture(gesture'))

    def test_unattested_buy_in_does_not_block_observing_manual_seating(self):
        scanner = (BASE / 'OnDeviceOneWinPreSeatScanner.kt').read_text()
        button_path = scanner.split('when (decision.step) {')[-1]
        confirm_path = button_path.split('OneWinMinBuyInStep.PRESS_OK -> {', 1)[1]
        confirm_path = confirm_path.split('OneWinMinBuyInStep.PRESS_MIN ->', 1)[0]
        self.assertIn('autoConfirmMinimum = false', confirm_path)
        self.assertNotIn('dispatchMinimumBuyInDecision', confirm_path)
        self.assertIn('(!autoConfirmMinimum || (okTapAttempted && okTapCompletedAtMs != null))', scanner)
        self.assertIn('postBuyInHero.observe(evidence', scanner)

    def test_authorization_requires_recent_non_system_app(self):
        src = (BASE / 'OperatorAutomationAuthorization.kt').read_text()
        self.assertIn('MAX_RECENT_PACKAGE_AGE_MS: Long = 20_000L', src)
        self.assertIn('target == request.ownPackage', src)
        self.assertIn('operatorConfirmedPlatformAllowsAutomation', src)

if __name__ == '__main__': unittest.main()
