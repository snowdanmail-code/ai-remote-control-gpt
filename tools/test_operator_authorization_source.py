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

    def test_buy_in_confirmation_requires_the_approved_capture(self):
        service = (BASE / 'LiveGestureAccessibilityService.kt').read_text()
        buy_in = service.split('internal fun offerOneWinBuyInNavigation(', 1)[1]
        buy_in = buy_in.split('internal fun checkOneWinWaitBigBlind(', 1)[0]
        guard = buy_in.index('!LiveGamePermissionGate.permitsVirtualChipActions(')
        rejection = buy_in.index('reject("Касание бай-ина отклонено:', guard)
        self.assertLess(guard, rejection)
        self.assertLess(buy_in.index('return@post', rejection),
                        buy_in.index('dispatchGameGesture(gesture'))
        self.assertIn('hasAuthorizedGameRoot() && dispatchGesture(gesture, callback, handler)', service)

    def test_unattested_buy_in_does_not_block_observing_manual_seating(self):
        scanner = (BASE / 'OnDeviceOneWinPreSeatScanner.kt').read_text()
        button_path = scanner.split('when (decision.step) {')[-1]
        confirm_path = button_path.split('OneWinMinBuyInStep.PRESS_OK -> {', 1)[1]
        confirm_path = confirm_path.split('OneWinMinBuyInStep.PRESS_MIN ->', 1)[0]
        self.assertIn('autoConfirmMinimum = false', confirm_path)
        self.assertLess(confirm_path.index('permitsVirtualChipActions('),
                        confirm_path.index('dispatchMinimumBuyInDecision('))
        self.assertIn('(!autoConfirmMinimum || (okTapAttempted && okTapCompletedAtMs != null))', scanner)
        self.assertIn('postBuyInHero.observe(evidence', scanner)

    def test_capture_passes_only_the_currently_approved_lobby_target(self):
        ui = (BASE / 'MainActivity.kt').read_text()
        handoff = ui.split('if (!guided && requestCode != projectionRequest) return', 1)[1]
        handoff = handoff.split('startForegroundService(request)', 1)[0]
        self.assertIn('!CaptureObservationMode.isSpectator() && LiveGamePermissionGate.permitted()', handoff)
        self.assertIn('putExtra(CaptureService.EXTRA_APPROVED_LOBBY_PACKAGE, LiveGamePermissionGate.packageName())',
                      handoff)
        self.assertLess(handoff.index('resultCode != RESULT_OK'),
                        handoff.index('grantForVerifiedEnvironment('))
        self.assertLess(handoff.index('launch.stopRevision != OperatorStopStore.revision()'),
                        handoff.index('grantForVerifiedEnvironment('))
        service = (BASE / 'CaptureService.kt').read_text()
        capture_start = service.split('private fun startCapture(intent: Intent)', 1)[1]
        # The first call now belongs to verified return-to-lobby, not capture startup.
        initial_handoff = capture_start.index('val approvedLobbyPackage = intent.getStringExtra')
        lobby = capture_start.index('OnDeviceCashLobbySelection.start(applicationContext)', initial_handoff)
        rotation = capture_start[:initial_handoff]
        self.assertLess(rotation.index('takeConfirmedReturn(applicationContext, origin)'),
                        rotation.index('OnDeviceCashLobbySelection.start(applicationContext)'))
        self.assertLess(rotation.index('prepareForTableChange(applicationContext)'),
                        rotation.index('OnDeviceCashLobbySelection.start(applicationContext)'))
        self.assertLess(capture_start.index('FrameStore.beginActive(requestedEpoch)'), lobby)
        self.assertLess(capture_start.index('LiveGamePermissionGate.packageName() == approvedLobbyPackage'), lobby)
        self.assertLess(capture_start.index('bindVirtualChipCapture(approvedLobbyPackage, requestedEpoch)'), lobby)
        self.assertNotIn('grantForVerifiedEnvironment', capture_start)

    def test_automatic_handoff_consumes_only_verified_seating(self):
        selector = (BASE / 'OnDeviceCashLobbySelection.kt').read_text()
        handoff = selector.split('fun consumeAutoContinuation(', 1)[1]
        handoff = handoff.split('fun onCaptureTick(', 1)[0]
        self.assertIn('proof.windowGeneration != origin.windowGeneration', handoff)
        self.assertLess(handoff.index('verifiedSeatedIn(origin)'), handoff.index('pendingAutoContinuation = false'))
        runtime = (BASE / 'AutonomousAndroidRuntime.kt').read_text()
        continuation = runtime.split('fun continueAfterAutoSeat(', 1)[1].split('fun startIfAuthorized', 1)[0]
        self.assertIn('OperatorStopStore.isStopped(context)', continuation)
        self.assertIn('ChatGptCloudBridge.planUsageAuthorized(context)', continuation)
        for path in ('OnDeviceAuthorizedPlayerCycle.kt', 'OnDeviceAuthorizedPlayerFeed.kt'):
            feed = (BASE / path).read_text()
            self.assertLess(feed.index('if (!result.accepted)'), feed.index('continueAfterAutoSeat(context, proof)'))
        self.assertNotIn('continueAfterAutoSeat(', (BASE / 'OnDeviceAutomaticOcr.kt').read_text())

    def test_authorization_requires_recent_non_system_app(self):
        src = (BASE / 'OperatorAutomationAuthorization.kt').read_text()
        self.assertIn('MAX_RECENT_PACKAGE_AGE_MS: Long = 20_000L', src)
        self.assertIn('target == request.ownPackage', src)
        self.assertIn('operatorConfirmedPlatformAllowsAutomation', src)

if __name__ == '__main__': unittest.main()
