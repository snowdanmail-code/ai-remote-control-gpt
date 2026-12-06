package com.example.airemote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import kotlin.math.abs

/**
 * The REAL Android gesture transport. It does not call 1win/private APIs and never
 * dispatches merely because the action strip looks colorful. LiveInputCoordinator
 * must supply fully verified identity, card/turn stage, actual button bounds/label,
 * operator ARM, and platform permission. No screen content leaves the phone.
 */
class LiveGestureAccessibilityService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var manager: WindowManager? = null
    private var stopOverlay: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private val diagnosticOverlay by lazy { OperatorLiveOverlayController(this) }
    // Root identity is sampled periodically, not inferred from AccessibilityEvent.packageName.
    private val rootSampler = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val root = rootInActiveWindow
            LiveForegroundProbe.recordRoot(root, now)
            val foreground = LiveForegroundProbe.snapshot()
            if (!CaptureObservationMode.isSpectator() &&
                !OperatorStopStore.isStopped(applicationContext) &&
                FrameStore.isCapturing &&
                root != null && foreground != null &&
                foreground.packageName != packageName &&
                foreground.packageName == FrameStore.windowOrigin?.observedPackage &&
                FrameStore.windowOrigin?.safeForLocalDiagnostics == true) {
                sampleNativeActions(root, foreground, now)
            } else OnDevicePlayerNativeControls.clear()
            // Full-display MediaProjection does not prove that an accessibility
            // overlay is excluded. Do not put the diagnostic view into OCR pixels.
            // The opt-in factual view is rendered in the operator's app instead.
            diagnosticOverlay.hide()
            main.postDelayed(this, 350L)
        }
    }

    /** Independent Android Accessibility UI-node scan: factual bounds and
     * exact labels only. Some games provide zero nodes (Canvas/WebGL). Never
     * infer missing controls or grant play permission from this scan. */
    private fun sampleNativeActions(root: AccessibilityNodeInfo,
                                    foreground: ForegroundPackageEvidence,
                                    now: Long) {
        try {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            val buttons = mutableListOf<NativeActionButton>()
            var seen = 0
            while (queue.isNotEmpty() && seen < PlayerNativeControlEvidence.MAX_SCANNED_NODES) {
                val node = queue.removeFirst()
                seen++
                val words = node.text?.toString() ?: node.contentDescription?.toString()
                val action = words?.let(PlayerNativeControlEvidence::classifyExactLabel)
                if (action != null && node.isVisibleToUser && node.isEnabled) {
                    val clickable = if (node.isClickable) node else node.parent
                    if (clickable?.isClickable == true && clickable.isEnabled &&
                        clickable.isVisibleToUser) {
                        val rect = Rect()
                        clickable.getBoundsInScreen(rect)
                        buttons.add(NativeActionButton(action, words!!.trim(),
                            rect.left, rect.top, rect.right, rect.bottom,
                            foreground.packageName, foreground.windowGeneration, now))
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let(queue::addLast)
                }
            }
            val snapshot = NativeControlSnapshot(foreground.packageName,
                foreground.windowGeneration, now, buttons,
                seen, queue.isNotEmpty())
            // Always replace, including empty: no historical stale buttons.
            OnDevicePlayerNativeControls.publish(snapshot)
            // Deliberately restricted pilot: only a free CHECK, no CALL/FOLD/BET/
            // RAISE and no cloud decisions. Requires explicit existing operator
            // authorization plus both native UI scans and fresh player cards.
            val origin = FrameStore.windowOrigin
            if (LocalPlayerCheckPilot.isActive() &&
                !OperatorStopStore.isStopped(applicationContext) &&
                LiveGamePermissionGate.permitted() &&
                LiveGamePermissionGate.packageName() == foreground.packageName &&
                origin?.windowGeneration == foreground.windowGeneration &&
                origin.safeForLocalDiagnostics) {
                val ticket = LocalPlayerCheckPilot.observe(
                    FrameStore.cardConsensus.current(now), snapshot,
                    foreground.packageName, foreground.windowGeneration,
                    FrameStore.captureEpoch, now,
                    resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
                if (ticket != null) dispatchScopedLocalCheck(ticket)
            }
        } catch (_: Exception) { OnDevicePlayerNativeControls.clear() }
    }

    /**
     * Narrow production transport for zero-chip CHECK only. Independent from
     * external authenticated-hand dispatch and NEVER available for paid actions.
     * An OS callback is not proof the poker game accepted the move.
     */
    private fun gameGestureSurfaceAllowed(): Boolean = runCatching {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != LiveGamePermissionGate.packageName()) return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        repeat(256) {
            if (queue.isEmpty()) return true
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val surface = listOfNotNull(node.text, node.contentDescription, node.viewIdResourceName)
                    .firstNotNullOfOrNull(FinancialSurface::detect)
                if (surface != null) {
                    OnDeviceAnalysisReport.event(applicationContext, "gesture_blocked", surface.name)
                    return false
                }
            }
            if (node.childCount > 256 - queue.size) return false
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::addLast)
        }
        queue.isEmpty()
    }.getOrDefault(false)

    private fun dispatchGameGesture(gesture: GestureDescription, callback: GestureResultCallback,
                                    handler: Handler): Boolean =
        gameGestureSurfaceAllowed() && dispatchGesture(gesture, callback, handler)

    private fun dispatchScopedLocalCheck(ticket: LocalCheckTicket) {
        val now = SystemClock.elapsedRealtime()
        val currentPackage = rootInActiveWindow?.packageName?.toString()
        val foreground = LiveForegroundProbe.snapshot()
        val origin = FrameStore.windowOrigin
        val cards = FrameStore.cardConsensus.current(now)
        val native = OnDevicePlayerNativeControls.current(now, currentPackage,
            ticket.windowGeneration, resources.displayMetrics.widthPixels,
            resources.displayMetrics.heightPixels)
        val b = ticket.button
        val tap = VerifiedTapArea(b.left, b.top, b.right, b.bottom,
            (b.left + b.right) / 2, (b.top + b.bottom) / 2,
            resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels,
            LiveAction.CHECK, b.label, ticket.packageName, ticket.windowGeneration)
        val command = LiveCommand("local-check-${ticket.commandSequence}",
            "local-visual-only", LiveAction.CHECK,
            ticket.captureEpoch, ticket.cardSequence,
            "unverified-visual-pilot", now, now, ticket.windowGeneration)
        val stop = params
        val occludedByStop = stop != null && stopOverlay != null &&
            tap.centerX >= stop.x && tap.centerX < stop.x + stop.width &&
            tap.centerY >= stop.y && tap.centerY < stop.y + stop.height
        // Local pilot has NO authority for hand/turn IDs and MUST NEVER be
        // promoted to the paid-action VerifiedDispatchAdmission by this code.
        if (CaptureObservationMode.isSpectator() ||
            OperatorStopStore.isStopped(applicationContext) ||
            !LiveGamePermissionGate.permitted() ||
            !FrameStore.isCapturing || FrameStore.captureEpoch != ticket.captureEpoch ||
            currentPackage != ticket.packageName ||
            LiveGamePermissionGate.packageName() != ticket.packageName ||
            foreground?.windowGeneration != ticket.windowGeneration ||
            origin?.windowGeneration != ticket.windowGeneration ||
            origin?.safeForLocalDiagnostics != true ||
            cards?.captureEpoch != ticket.captureEpoch ||
            // Card readings continue while asynchronous JPEG OCR runs.
            // They have their own sequence; a MORE RECENT card scan with
            // the same exact cards is safe to compare, an older or changed
            // one is not. Never compare card sequence with JPEG sequence.
            cards.frameSequence < ticket.cardSequence ||
            cards.hole != ticket.hole || cards.community != ticket.board ||
            !when (ticket.source) {
                LocalCheckSource.ANDROID_NATIVE ->
                    native != null && native.buttons.singleOrNull {
                        it.action == LiveAction.CHECK && it.left == b.left &&
                            it.top == b.top && it.right == b.right && it.bottom == b.bottom
                    } != null && native.buttons.none { it.action == LiveAction.CALL }
                LocalCheckSource.VISUAL_OCR_CALIBRATED -> {
                    val ocr = FrameStore.lastAutomaticOcr
                    ocr != null && ocr.ticket.captureEpoch == ticket.captureEpoch &&
                        ocr.ticket.sourcePackage == ticket.packageName &&
                        ocr.ticket.windowGeneration == ticket.windowGeneration &&
                        ocr.agreement.status == OcrDiagnosticStatus.CONSISTENT_DIAGNOSTIC_ONLY &&
                        ocr.turnDisplay == TurnDisplayState.READY &&
                        ocr.interpretation.actions.count {
                            it.action == ExactActionCandidate.CHECK
                        } == 1 &&
                        ocr.interpretation.actions.none {
                            it.action == ExactActionCandidate.CALL
                        } &&
                        b.left == 184 * tap.screenWidth / 540 &&
                        b.right == 352 * tap.screenWidth / 540 &&
                        b.top == 1108 * tap.screenHeight / 1170 &&
                        b.bottom == 1138 * tap.screenHeight / 1170
                }
            } ||
            b.top < (tap.screenHeight * 0.74).toInt() ||
            occludedByStop ||
            LiveTapSafety.verify(tap, command, currentPackage,
                foreground.atMs, now, tap.screenWidth, tap.screenHeight,
                LiveGamePermissionGate.packageName()) != TapSafetyResult.VALID) {
            LocalPlayerCheckPilot.rejected()
            return
        }
        if (!LocalPlayerCheckPilot.claim(ticket, now) ||
            OperatorStopStore.isStopped(applicationContext)) return
        // No race with STOP touch dispatch on main Looper before this call.
        val path = Path().apply {
            moveTo(tap.centerX.toFloat(), tap.centerY.toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 65L)).build()
        val sent = dispatchGameGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                // NEVER record success of the poker move on an OS callback.
                OnDeviceIncidentRecorder.record(applicationContext,
                    IncidentCode.GESTURE_COMPLETED_OS, captureEpoch = ticket.captureEpoch,
                    frameSequence = ticket.cardSequence, action = "CHECK")
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                LocalPlayerCheckPilot.rejected()
                OnDeviceIncidentRecorder.record(applicationContext,
                    IncidentCode.COMMAND_REJECTED, IncidentSeverity.WARNING,
                    ticket.captureEpoch, ticket.cardSequence, action = "CHECK")
            }
        }, main)
        if (!sent) LocalPlayerCheckPilot.rejected()
        OnDeviceIncidentRecorder.record(applicationContext,
            if (sent) IncidentCode.COMMAND_DISPATCHED else IncidentCode.COMMAND_REJECTED,
            if (sent) IncidentSeverity.INFO else IncidentSeverity.WARNING,
            ticket.captureEpoch, ticket.cardSequence, action = "CHECK")
    }

    /** Called only after a new, valid, distinct Canvas OCR frame. */
    internal fun offerScopedVisualCheck(ticket: LocalCheckTicket) {
        if (ticket.source != LocalCheckSource.VISUAL_OCR_CALIBRATED) return
        main.post { dispatchScopedLocalCheck(ticket) }
    }

    /**
     * T051 isolated laboratory gesture. NEVER accepts a model or game-action
     * ticket: it can touch only the fresh CHECK test control inside the
     * non-exported own Activity, with global STOP ON and capture OFF.
     */
    internal fun dispatchT051LabGesture(
        ticket: Long, x: Int, y: Int, result: (Boolean) -> Unit
    ) {
        main.post {
            val refusal = T051LabSession.denyReason(
                applicationContext, ticket, x, y,
                rootInActiveWindow?.packageName?.toString())
            if (refusal != null) {
                T051LabSession.machine.reject(ticket, refusal)
                return@post
            }
            // The persistent STOP overlay must not intercept the lab target.
            val overlay = stopOverlay
            val overlayLocation = IntArray(2)
            overlay?.getLocationOnScreen(overlayLocation)
            if (overlay?.isShown == true &&
                x in overlayLocation[0] until (overlayLocation[0] + overlay.width) &&
                y in overlayLocation[1] until (overlayLocation[1] + overlay.height)) {
                T051LabSession.machine.reject(ticket, "INVALID_TARGET")
                return@post
            }
            val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 75L)).build()
            T051LabSession.markPlatformDispatch(ticket)
            val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    result(true) // Test button still must produce its own receipt.
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    result(false)
                }
            }, main)
            if (!accepted)
                T051LabSession.machine.reject(ticket, "DISPATCH_RETURNED_FALSE")
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        LiveForegroundProbe.attach(this)
        main.post(rootSampler)
        installMovableStop()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            // The STOP overlay and other non-active windows also emit these
            // notifications. Re-read the active root before changing its identity.
            val root = rootInActiveWindow
            val previous = LiveForegroundProbe.snapshot()?.windowGeneration
            val activeStateChanged = e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                root != null && e.windowId == root.windowId
            LiveForegroundProbe.recordRoot(root, SystemClock.elapsedRealtime(), activeStateChanged)
            if (previous != LiveForegroundProbe.snapshot()?.windowGeneration)
                OnDeviceIncidentRecorder.record(applicationContext, IncidentCode.FOREGROUND_CHANGED)
        }
    }

    override fun onInterrupt() {
        diagnosticOverlay.hide()
        main.removeCallbacks(rootSampler)
        OnDevicePlayerNativeControls.clear()
        // An interrupted accessibility source must never retain armed gestures.
        LiveForegroundProbe.invalidate()
        OnDeviceAutonomousRuntime.stop("Accessibility прервана")
        OnDeviceLiveActionControl.stop()
    }

    private var betEditor: OneWinBetEditorContinuation? = null

    internal fun offerVerifiedBetEditor(snapshot: OneWinRecordedUiSnapshot) {
        main.post {
            val editor = betEditor ?: return@post
            val command = editor.command
            val now = SystemClock.elapsedRealtime()
            val pending = OnDeviceLiveActionControl.guard.pendingCommandForEffect()
            val deadline = OnDeviceLiveActionControl.guard.pendingResultDeadline(command.id) ?: return@post
            if (OnDeviceOneWinRecordedTableUi.current(now) != snapshot) return@post
            val origin = FrameStore.windowOrigin ?: return@post
            val rootNode = rootInActiveWindow
            val rootPackage = rootNode?.packageName?.toString()
            LiveForegroundProbe.recordRoot(rootNode, now)
            val root = LiveForegroundProbe.snapshot()
            if (OperatorStopStore.isStopped(applicationContext) || !FrameStore.isCapturing ||
                FrameStore.captureEpoch != command.captureEpoch || !LiveGamePermissionGate.permitted() ||
                LiveGamePermissionGate.packageName() != editor.packageName ||
                rootPackage != editor.packageName || root?.packageName != editor.packageName ||
                root.windowGeneration != command.expectedWindowGeneration ||
                origin.observedPackage != editor.packageName || origin.captureEpoch != command.captureEpoch ||
                origin.windowGeneration != command.expectedWindowGeneration || !origin.safeForLocalDiagnostics)
                return@post
            val metrics = resources.displayMetrics
            if (metrics.widthPixels != editor.displayWidth || metrics.heightPixels != editor.displayHeight)
                return@post
            val confirmation = editor.consume(snapshot, pending?.id, now, deadline)
            if (editor.presetMismatch) {
                if (gameGestureSurfaceAllowed()) OnDeviceAnalysisReport.editorFailure(applicationContext, snapshot)
                betEditor = null
                return@post
            }
            val target = confirmation ?: editor.choosePreset(snapshot, pending?.id, now, deadline) ?: return@post
            if (confirmation != null) betEditor = null
            val x = (target.centerX().toLong() * editor.displayWidth / 1000L).toFloat()
            val y = (target.centerY().toLong() * editor.displayHeight / 1000L).toFloat()
            val overlay = params
            if (overlay != null && stopOverlay != null &&
                x >= overlay.x && x < overlay.x + overlay.width &&
                y >= overlay.y && y < overlay.y + overlay.height) return@post
            if (OperatorStopStore.isStopped(applicationContext) || !LiveGamePermissionGate.permitted() ||
                FrameStore.captureEpoch != command.captureEpoch ||
                OnDeviceLiveActionControl.guard.pendingCommandForEffect()?.id != command.id ||
                rootInActiveWindow?.packageName?.toString() != editor.packageName) return@post

            val path = Path().apply { moveTo(x, y) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 65L)).build()
            val submitted = dispatchGameGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (confirmation == null && betEditor === editor)
                        editor.presetCompleted(SystemClock.elapsedRealtime())
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    betEditor = null
                    OnDeviceAutonomousRuntime.stop("Android отменил действие в редакторе ставки")
                }
            }, main)
            if (!submitted) {
                betEditor = null
                OnDeviceAutonomousRuntime.stop("Android отклонил действие в редакторе ставки")
            }
        }
    }

    private fun screenFrameStillCurrent(command: LiveCommand): Boolean =
        !command.screenTurn || FrameStore.latest?.let {
            it.seq == command.basedOnFrame && it.capturedAtMs == command.sourceCapturedAtMs &&
                FrameStore.lastActionStrip?.frameSequence == it.seq
        } == true

    internal fun dispatchVerifiedTap(command: LiveCommand, area: VerifiedTapArea, onAccepted: (Boolean) -> Unit) {
        main.post {
            val now = SystemClock.elapsedRealtime()
            // An old window event alone is insufficient; re-read the actual active root.
            val rootNode = rootInActiveWindow
            val rootPackage = rootNode?.packageName?.toString()
            // Never trust a previous window event if the current active root is missing.
            LiveForegroundProbe.recordRoot(rootNode, now)
            val dispatchCheck = LiveDispatchFreshness.verify(command, now,
                FrameStore.captureEpoch, FrameStore.isCapturing,
                rootPackage, LiveGamePermissionGate.packageName(),
                LiveForegroundProbe.snapshot()?.windowGeneration)
            // STOP overlay must not be the target of a gesture intended for the game.
            val overlay = params
            val stopOccludesTarget = overlay != null && stopOverlay != null &&
                area.centerX >= overlay.x && area.centerX < overlay.x + overlay.width &&
                area.centerY >= overlay.y && area.centerY < overlay.y + overlay.height
            if (dispatchCheck != LiveDispatchCheck.VALID || !screenFrameStillCurrent(command) ||
                // A table with an unseated player must never be promoted to
                // gameplay merely because lower controls are visible.
                OnDeviceOneWinPreSeatScanner.active() ||
                area.windowGeneration != command.expectedWindowGeneration ||
                area.windowGeneration < 0L || stopOccludesTarget) {
                OnDeviceLiveActionControl.stop()
                OnDeviceIncidentRecorder.record(applicationContext, IncidentCode.COMMAND_REJECTED,
                    IncidentSeverity.WARNING, command.captureEpoch, command.basedOnFrame,
                    action = command.action.name)
                onAccepted(false)
                return@post
            }
            val foreground = LiveForegroundProbe.snapshot()
            val metrics = resources.displayMetrics
            val safe = LiveTapSafety.verify(area, command, foreground?.packageName, foreground?.atMs ?: -1L,
                now, metrics.widthPixels, metrics.heightPixels, LiveGamePermissionGate.packageName())
            // Double-check durable STOP *immediately* before the OS gesture call.
            if (safe != TapSafetyResult.VALID || !LiveGamePermissionGate.permitted() ||
                OperatorStopStore.isStopped(applicationContext) ||
                !OnDeviceLiveActionControl.guard.claimDispatch(command.id)) {
                onAccepted(false)
                return@post
            }
            // STOP can occur between the first check and claiming the ticket.
            // Recheck immediately before calling Android's gesture transport.
            if (OperatorStopStore.isStopped(applicationContext) ||
                !LiveGamePermissionGate.permitted()) {
                OnDeviceLiveActionControl.guard.stop()
                onAccepted(false)
                return@post
            }
            // A stop, capture restart, or delayed UI thread invalidates the ticket.
            val finalCheck = LiveDispatchFreshness.verify(command, SystemClock.elapsedRealtime(),
                FrameStore.captureEpoch, FrameStore.isCapturing,
                rootInActiveWindow?.packageName?.toString(), LiveGamePermissionGate.packageName(),
                LiveForegroundProbe.snapshot()?.windowGeneration)
            if (finalCheck != LiveDispatchCheck.VALID || !screenFrameStillCurrent(command) ||
                OperatorStopStore.isStopped(applicationContext)) {
                OnDeviceLiveActionControl.stop()
                onAccepted(false)
                return@post
            }
            val path = Path().apply { moveTo(area.centerX.toFloat(), area.centerY.toFloat()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 65L)).build()
            val dispatchAt = SystemClock.elapsedRealtime()
            val submitted = dispatchGameGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (command.verifiedWagerChips != null &&
                        OnDeviceLiveActionControl.guard.pendingCommandForEffect()?.id == command.id) {
                        betEditor = OneWinBetEditorContinuation(
                            command, area.foregroundPackage, area.screenWidth, area.screenHeight,
                            SystemClock.elapsedRealtime())
                    }
                    // OS dispatch completion != action accepted by the game.
                    // Wait for a separate fresh, verified game-state observation.
                    OnDeviceIncidentRecorder.record(applicationContext,
                        IncidentCode.GESTURE_COMPLETED_OS, captureEpoch = command.captureEpoch,
                        frameSequence = command.basedOnFrame, action = command.action.name)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    OnDeviceLiveActionControl.guard.stop()
                    OnDeviceIncidentRecorder.record(applicationContext,
                        IncidentCode.COMMAND_REJECTED, IncidentSeverity.ERROR,
                        command.captureEpoch, command.basedOnFrame, action = command.action.name)
                }
            }, main)
            OnDeviceIncidentRecorder.record(applicationContext,
                if (submitted) IncidentCode.COMMAND_DISPATCHED else IncidentCode.COMMAND_REJECTED,
                if (submitted) IncidentSeverity.INFO else IncidentSeverity.ERROR,
                command.captureEpoch, command.basedOnFrame, action = command.action.name)
            if (submitted) OnDeviceTurnTiming.ledger.dispatch(command.captureEpoch, command.basedOnFrame, dispatchAt)
            onAccepted(submitted)
            if (!submitted) OnDeviceLiveActionControl.guard.stop()
        }
    }

    /**
     * Bounded non-betting UI navigation for a measured opponent avatar or
     * an empty TABLE region used to dismiss its statistics panel.
     *
     * This path intentionally cannot accept arbitrary coordinates, card
     * actions, a model proposal, or a claimed game result.
     */
    internal fun offerOpponentProfileNavigationTap(
        ticket: OpponentProfileTapTicket, onSubmitted: (Boolean) -> Unit
    ) {
        main.post {
            fun reject() { onSubmitted(false) }
            val now = SystemClock.elapsedRealtime()
            val profile = OnDeviceRealFrameRegions.activeProfile() ?: run { reject(); return@post }
            val role = if (ticket.purpose == OpponentProfileNavPurpose.OPEN_AVATAR)
                RealFieldRole.SEAT_AVATAR else RealFieldRole.PROFILE_DISMISS
            val exact = profile.zones.singleOrNull { zone ->
                zone.role == role &&
                    (role != RealFieldRole.SEAT_AVATAR || zone.seatIndex == ticket.seatIndex)
            }
            if (!profile.valid() || exact?.box != ticket.area ||
                profile.expectedPackage != ticket.expectedPackage ||
                profile.frameWidth != ticket.frameWidth ||
                profile.frameHeight != ticket.frameHeight ||
                now < ticket.capturedAtMs || now - ticket.capturedAtMs > 900L ||
                ticket.captureEpoch != FrameStore.captureEpoch ||
                !FrameStore.isCapturing ||
                OperatorStopStore.isStopped(applicationContext) ||
                !LiveGamePermissionGate.permitted() ||
                LiveGamePermissionGate.packageName() != ticket.expectedPackage ||
                OnDeviceLiveActionControl.guard.hasUnconfirmedAction() ||
                LocalPlayerCheckPilot.isActive() ||
                OnDeviceAutonomousRuntime.status().state == AutoLoopState.WAITING_FOR_RESULT) {
                reject(); return@post
            }
            val rootNode = rootInActiveWindow
            val rootPackage = rootNode?.packageName?.toString()
            LiveForegroundProbe.recordRoot(rootNode, now)
            val foreground = LiveForegroundProbe.snapshot()
            val origin = FrameStore.windowOrigin
            if (rootPackage != ticket.expectedPackage ||
                origin?.observedPackage != ticket.expectedPackage ||
                origin.status != WindowOriginStatus.EXTERNAL_PACKAGE_STABLE ||
                foreground?.packageName != ticket.expectedPackage ||
                origin.windowGeneration != ticket.windowGeneration ||
                foreground.windowGeneration != ticket.windowGeneration ||
                now - foreground.atMs > 700L) {
                reject(); return@post
            }
            val box = ticket.area
            val xN = box.centerX()
            val yN = box.centerY()
            val surfaceBound = OnDeviceOpponentProfileSweep.navigationSurfaceMatches(ticket, now)
            val safeRegion = surfaceBound && when (ticket.purpose) {
                OpponentProfileNavPurpose.OPEN_AVATAR ->
                    xN in 35..950 && yN in 100..820 &&
                        FrameStore.turnConsensus.current(now)?.state in
                            setOf(TurnDisplayState.WAITING, TurnDisplayState.PREACTION)
                OpponentProfileNavPurpose.DISMISS_ON_TABLE ->
                    xN in 30..285 && yN in 170..820
            }
            val metrics = resources.displayMetrics
            if (!safeRegion || metrics.widthPixels != ticket.frameWidth ||
                metrics.heightPixels != ticket.frameHeight) {
                reject(); return@post
            }
            val x = (xN.toLong() * metrics.widthPixels / 1000L).toInt()
            val y = (yN.toLong() * metrics.heightPixels / 1000L).toInt()
            val stop = params
            if (stop != null && stopOverlay != null &&
                x >= stop.x && x < stop.x + stop.width &&
                y >= stop.y && y < stop.y + stop.height) {
                reject(); return@post
            }
            // Recheck STOP immediately before the one-shot Android gesture.
            if (OperatorStopStore.isStopped(applicationContext) ||
                rootInActiveWindow?.packageName?.toString() != ticket.expectedPackage ||
                FrameStore.captureEpoch != ticket.captureEpoch) {
                reject(); return@post
            }
            val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 65L)).build()
            val submitted = dispatchGameGesture(gesture, object : GestureResultCallback() {
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    // Never resubmit blindly after a canceled/ambiguous gesture.
                    OnDeviceOpponentProfileSweep.reset("Навигационный жест отменён Android")
                }
            }, main)
            onSubmitted(submitted)
        }
    }

    /**
     * One navigation-only touch on the *observed* cash-game lobby BUY-IN row.
     * The OCR text anchor must still be confirmed by two matching frames,
     * independent Android root/package, current epoch, per-session upper
     * financial limits and operator ARM. Never confirms the actual buy-in.
     */
    /**
     * One guarded non-wager lobby gesture. The screen has already been
     * identified through two OCR frames. Opening the menu uses the relative
     * toolbar position visible in the user's supplied 1win screenshots;
     * choosing a sort option uses its ACTUAL recognized text rectangle.
     *
     * Only scrolls the lobby list; never the table during an active hand.
     */
    /**
     * Navigation ONLY: open measured hamburger, choose twice-verified
     * 'Покинуть игру', then twice-verify the exact confirmation dialog
     * before tapping the recognized right-side 'Да'. No blind retry.
     */
    internal fun offerOneWinTableExitNavigation(
        ticket: OneWinTableExitTicket, finished: (Boolean) -> Unit
    ) {
        main.post {
            fun reject() { finished(false) }
            val now = SystemClock.elapsedRealtime()
            if (!OnDeviceOneWinTableAutoExit.ticketMatches(ticket, now) ||
                OperatorStopStore.isStopped(applicationContext) ||
                !FrameStore.isCapturing || CaptureObservationMode.isSpectator() ||
                !LiveGamePermissionGate.permitted() ||
                LiveGamePermissionGate.packageName() != ticket.sourcePackage ||
                OnDeviceLiveActionControl.guard.hasUnconfirmedAction() ||
                LocalPlayerCheckPilot.isActive() ||
                OnDeviceAutonomousRuntime.status().state == AutoLoopState.WAITING_FOR_RESULT ||
                FrameStore.captureEpoch != ticket.epoch) {
                reject(); return@post
            }
            val rootNode = rootInActiveWindow
            val rootPackage = rootNode?.packageName?.toString()
            LiveForegroundProbe.recordRoot(rootNode, now)
            val root = LiveForegroundProbe.snapshot()
            val origin = FrameStore.windowOrigin
            if (rootPackage != ticket.sourcePackage ||
                root?.packageName != ticket.sourcePackage ||
                root.windowGeneration != ticket.window ||
                now - root.atMs !in 0..700L ||
                origin?.status != WindowOriginStatus.EXTERNAL_PACKAGE_STABLE ||
                origin.observedPackage != ticket.sourcePackage ||
                origin.windowGeneration != ticket.window ||
                origin.captureEpoch != ticket.epoch) {
                reject(); return@post
            }
            val m = resources.displayMetrics
            if (m.widthPixels !in 320..5000 || m.heightPixels !in 640..9000 ||
                m.widthPixels.toDouble() / m.heightPixels !in 0.44..0.50) {
                reject(); return@post
            }
            // User's 354x768 original: menu icon approx (16,54), or (45,70) / 1000.
            // No guesswork for the second touch: it uses actual OCR bounds.
            val target = when (ticket.action) {
                OneWinTableExitTap.OPEN_MENU -> NormalizedTextBox(28, 51, 63, 88)
                OneWinTableExitTap.LEAVE_GAME ->
                    ticket.target?.takeIf {
                        it.valid() && it.centerX() in 35..490 &&
                            it.centerY() in 95..280
                    } ?: run { reject(); return@post }
                OneWinTableExitTap.CONFIRM_YES ->
                    ticket.target?.takeIf {
                        // Only the text box of the right-side Yes control
                        // from the twice-confirmed, exact exit question.
                        it.valid() && it.centerX() in 510..940 &&
                            it.centerY() in 525..650 &&
                            it.right - it.left in 8..240
                    } ?: run { reject(); return@post }
            }
            val x = (target.centerX().toLong() * m.widthPixels / 1000L).toInt()
            val y = (target.centerY().toLong() * m.heightPixels / 1000L).toInt()
            val overlay = params
            if (overlay != null && stopOverlay != null &&
                x >= overlay.x && x < overlay.x + overlay.width &&
                y >= overlay.y && y < overlay.y + overlay.height) {
                reject(); return@post
            }
            if (OperatorStopStore.isStopped(applicationContext) ||
                rootInActiveWindow?.packageName?.toString() != ticket.sourcePackage ||
                FrameStore.captureEpoch != ticket.epoch ||
                !OnDeviceOneWinTableAutoExit.ticketMatches(ticket, SystemClock.elapsedRealtime())) {
                reject(); return@post
            }
            val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 70L)).build()
            var done = false
            fun finishOnce(ok: Boolean) {
                if (!done) { done = true; finished(ok) }
            }
            val accepted = dispatchGameGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    finishOnce(!OperatorStopStore.isStopped(applicationContext))
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    finishOnce(false)
                }
            }, main)
            if (!accepted) finishOnce(false)
        }
    }

    internal fun offerOneWinCashLobbyNavigation(
        ticket: OneWinCashLobbyNavTicket, finished: (Boolean) -> Unit
    ) {
        main.post {
            fun reject() { finished(false) }
            val now = SystemClock.elapsedRealtime()
            if (!OnDeviceCashLobbySelection.latestNavigationTicketMatches(ticket, now) ||
                OperatorStopStore.isStopped(applicationContext) ||
                !LiveGamePermissionGate.permitted() ||
                CaptureObservationMode.isSpectator() ||
                !FrameStore.isCapturing ||
                FrameStore.captureEpoch != ticket.captureEpoch ||
                OnDeviceLiveActionControl.guard.hasUnconfirmedAction() ||
                LocalPlayerCheckPilot.isActive() ||
                OnDeviceAutonomousRuntime.status().state == AutoLoopState.WAITING_FOR_RESULT ||
                LiveGamePermissionGate.packageName() != ticket.sourcePackage) {
                reject(); return@post
            }
            val rootNode = rootInActiveWindow
            val actualPackage = rootNode?.packageName?.toString()
            LiveForegroundProbe.recordRoot(rootNode, now)
            val root = LiveForegroundProbe.snapshot()
            val origin = FrameStore.windowOrigin
            if (actualPackage != ticket.sourcePackage ||
                origin?.status != WindowOriginStatus.EXTERNAL_PACKAGE_STABLE ||
                origin.observedPackage != ticket.sourcePackage ||
                origin.windowGeneration != ticket.windowGeneration ||
                root?.packageName != ticket.sourcePackage ||
                root.windowGeneration != ticket.windowGeneration ||
                now - root.atMs !in 0..700L) {
                reject(); return@post
            }
            val m = resources.displayMetrics
            if (m.widthPixels < 320 || m.heightPixels < 640 ||
                m.widthPixels.toDouble() / m.heightPixels !in 0.44..0.50) {
                reject(); return@post
            }
            fun pxX(x: Int) = (x.toLong() * m.widthPixels / 1000).toInt().toFloat()
            fun pxY(y: Int) = (y.toLong() * m.heightPixels / 1000).toInt().toFloat()
            val gesturePath = Path()
            val duration = when (ticket.action) {
                OneWinCashLobbyNavAction.OPEN_SORT -> {
                    // Sort icon in the upper-left game lobby toolbar:
                    // 354x768 screenshot, approximately 23px/96px.
                    gesturePath.moveTo(pxX(67), pxY(125))
                    70L
                }
                OneWinCashLobbyNavAction.CHOOSE_STAKES_ASC -> {
                    val menu = OnDeviceOneWinCashLobby.latestSortMenu()
                    val correct = menu?.options?.get(OneWinLobbySort.STAKES_ASC)
                    if (correct == null || correct != ticket.optionBox ||
                        !correct.valid() ||
                        correct.centerX() !in 60..450 ||
                        correct.centerY() !in 165..445) {
                        reject(); return@post
                    }
                    gesturePath.moveTo(pxX(correct.centerX()), pxY(correct.centerY()))
                    70L
                }
                OneWinCashLobbyNavAction.SWIPE_UP, OneWinCashLobbyNavAction.SWIPE_DOWN -> {
                    // Both vertical gestures are supported. For a list,
                    // finger UP exposes lower rows; finger DOWN returns to
                    // earlier rows. Both avoid the blue BUY-IN controls.
                    val upwards = ticket.action == OneWinCashLobbyNavAction.SWIPE_UP
                    gesturePath.moveTo(pxX(545), pxY(if (upwards) 820 else 345))
                    gesturePath.lineTo(pxX(545), pxY(if (upwards) 345 else 820))
                    430L
                }
            }
            val x = if (ticket.action == OneWinCashLobbyNavAction.OPEN_SORT) pxX(67)
                else if (ticket.action in setOf(OneWinCashLobbyNavAction.SWIPE_UP, OneWinCashLobbyNavAction.SWIPE_DOWN)) pxX(545)
                else pxX(requireNotNull(ticket.optionBox).centerX())
            val y = if (ticket.action == OneWinCashLobbyNavAction.OPEN_SORT) pxY(125)
                else if (ticket.action in setOf(OneWinCashLobbyNavAction.SWIPE_UP, OneWinCashLobbyNavAction.SWIPE_DOWN)) pxY(if (ticket.action == OneWinCashLobbyNavAction.SWIPE_UP) 820 else 345)
                else pxY(requireNotNull(ticket.optionBox).centerY())
            val overlay = params
            if (overlay != null && stopOverlay != null &&
                x >= overlay.x && x <= overlay.x + overlay.width &&
                y >= overlay.y && y <= overlay.y + overlay.height) {
                reject(); return@post
            }
            if (OperatorStopStore.isStopped(applicationContext) ||
                FrameStore.captureEpoch != ticket.captureEpoch ||
                rootInActiveWindow?.packageName?.toString() != ticket.sourcePackage ||
                !OnDeviceCashLobbySelection.latestNavigationTicketMatches(ticket,
                    SystemClock.elapsedRealtime())) {
                reject(); return@post
            }
            var completed = false
            fun finishOnce(success: Boolean) {
                if (!completed) {
                    completed = true
                    finished(success)
                }
            }
            val gesture = GestureDescription.Builder().addStroke(
                GestureDescription.StrokeDescription(gesturePath, 0L, duration)
            ).build()
            val sent = dispatchGameGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    finishOnce(!OperatorStopStore.isStopped(applicationContext))
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    finishOnce(false)
                }
            }, main)
            if (!sent) finishOnce(false)
        }
    }

    /**
     * One non-financial navigation gesture to a verified empty-seat arrow.
     * The icon was first observed on a table-like screen in TWO capture
     * frames and matched the geometric seat map. This tap can ONLY open
     * the buy-in dialog. It never enters a price, presses OK or places bets.
     */
    /**
     * The only two buy-in UI actions: choose table minimum, then
     * confirm the same minimum after two fresh matching OCR frames.
     * Never touches Max, balance, auto-rebuy/auto-buy-in or gameplay.
     */
    internal fun offerOneWinBuyInNavigation(
        ticket: OneWinBuyInTapTicket, finished: (Boolean) -> Unit
    ) {
        main.post {
            fun reject() { finished(false) }
            val now = SystemClock.elapsedRealtime()
            if ((ticket.purpose == OneWinBuyInTapPurpose.CONFIRM_OK &&
                    !LiveGamePermissionGate.permitsVirtualChipActions(
                        ticket.sourcePackage, ticket.captureEpoch)) ||
                !OnDeviceOneWinPreSeatScanner.buyInTicketMatches(ticket, now) ||
                !FrameStore.isCapturing ||
                OperatorStopStore.isStopped(applicationContext) ||
                CaptureObservationMode.isSpectator() ||
                !LiveGamePermissionGate.permitted() ||
                LiveGamePermissionGate.packageName() != ticket.sourcePackage ||
                FrameStore.captureEpoch != ticket.captureEpoch ||
                OnDeviceLiveActionControl.guard.hasUnconfirmedAction() ||
                LocalPlayerCheckPilot.isActive() ||
                OnDeviceAutonomousRuntime.status().state ==
                    AutoLoopState.WAITING_FOR_RESULT) {
                reject(); return@post
            }
            val rootNode = rootInActiveWindow
            val rootPackage = rootNode?.packageName?.toString()
            LiveForegroundProbe.recordRoot(rootNode, now)
            val root = LiveForegroundProbe.snapshot()
            val origin = FrameStore.windowOrigin
            if (rootPackage != ticket.sourcePackage ||
                root?.packageName != ticket.sourcePackage ||
                root.windowGeneration != ticket.windowGeneration ||
                now - root.atMs !in 0L..700L ||
                origin?.status != WindowOriginStatus.EXTERNAL_PACKAGE_STABLE ||
                origin.observedPackage != ticket.sourcePackage ||
                origin.captureEpoch != ticket.captureEpoch ||
                origin.windowGeneration != ticket.windowGeneration) {
                reject(); return@post
            }
            val box = ticket.target
            if (!box.valid() || ticket.minimumCents <= 0L ||
                (ticket.purpose == OneWinBuyInTapPurpose.CHOOSE_MIN &&
                    (box.centerX() !in 30..340 || box.centerY() !in 277..389 ||
                        box != ticket.expected.minButtonBox)) ||
                (ticket.purpose == OneWinBuyInTapPurpose.CONFIRM_OK &&
                    (box.centerX() !in 350..680 || box.centerY() !in 916..991 ||
                        box != ticket.expected.okBox ||
                        ticket.expected.minimumCents != ticket.minimumCents ||
                        ticket.expected.debitCents != ticket.minimumCents ||
                        ticket.expected.inputCents != ticket.minimumCents))) {
                reject(); return@post
            }
            val m = resources.displayMetrics
            if (ticket.frameWidth !in 320..5000 ||
                ticket.frameHeight !in 640..9000 ||
                m.widthPixels !in 320..5000 || m.heightPixels !in 640..9000 ||
                kotlin.math.abs(m.widthPixels - ticket.frameWidth) >
                    ticket.frameWidth / 50 ||
                kotlin.math.abs(m.heightPixels - ticket.frameHeight) >
                    ticket.frameHeight / 50 ||
                m.widthPixels.toDouble() / m.heightPixels !in 0.44..0.50) {
                reject(); return@post
            }
            val x = (box.centerX().toLong() * ticket.frameWidth / 1000L).toInt()
            val y = (box.centerY().toLong() * ticket.frameHeight / 1000L).toInt()
            val overlay = params
            if (overlay != null && stopOverlay != null &&
                x >= overlay.x && x < overlay.x + overlay.width &&
                y >= overlay.y && y < overlay.y + overlay.height) {
                reject(); return@post
            }
            if (OperatorStopStore.isStopped(applicationContext) ||
                !OnDeviceOneWinPreSeatScanner.buyInTicketMatches(
                    ticket, SystemClock.elapsedRealtime()) ||
                rootInActiveWindow?.packageName?.toString() != ticket.sourcePackage ||
                FrameStore.captureEpoch != ticket.captureEpoch) {
                reject(); return@post
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(
                    Path().apply { moveTo(x.toFloat(), y.toFloat()) },
                    0L, 75L)).build()
            var completed = false
            fun finishOnce(ok: Boolean) {
                if (!completed) {
                    completed = true
                    finished(ok)
                }
            }
            val submitted = dispatchGameGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    finishOnce(!OperatorStopStore.isStopped(applicationContext))
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    finishOnce(false)
                }
            }, main)
            if (!submitted) finishOnce(false)
        }
    }

    internal fun checkOneWinWaitBigBlind(
        ticket: OcrFrameTicket, allowClick: Boolean,
        report: (OneWinWaitBigBlindResult) -> Unit
    ) {
        main.post {
            fun availableContext(): Boolean {
                val origin = FrameStore.windowOrigin ?: return false
                return !OperatorStopStore.isStopped(applicationContext) &&
                    !CaptureObservationMode.isSpectator() && FrameStore.isCapturing &&
                    FrameStore.captureEpoch == ticket.captureEpoch &&
                    LiveGamePermissionGate.permitsVirtualChipActions(ticket.sourcePackage, ticket.captureEpoch) &&
                    origin.safeForLocalDiagnostics && origin.observedPackage == ticket.sourcePackage &&
                    origin.windowGeneration == ticket.windowGeneration &&
                    SystemClock.elapsedRealtime() - ticket.capturedAtMs in 0L..6_000L
            }

            fun inspect(): OneWinWaitBigBlindResult {
                if (!availableContext()) return OneWinWaitBigBlindResult.UNAVAILABLE
                val root = rootInActiveWindow ?: return OneWinWaitBigBlindResult.UNAVAILABLE
                LiveForegroundProbe.recordRoot(root, SystemClock.elapsedRealtime())
                val foreground = LiveForegroundProbe.snapshot()
                if (root.packageName?.toString() != ticket.sourcePackage ||
                    foreground?.packageName != ticket.sourcePackage ||
                    foreground.windowGeneration != ticket.windowGeneration)
                    return OneWinWaitBigBlindResult.UNAVAILABLE

                val queue = ArrayDeque<AccessibilityNodeInfo>()
                queue.add(root)
                var found: AccessibilityNodeInfo? = null
                var seen = 0
                while (queue.isNotEmpty() && seen++ < PlayerNativeControlEvidence.MAX_SCANNED_NODES) {
                    val node = queue.removeFirst()
                    if (node.isVisibleToUser && node.isEnabled && node.isCheckable &&
                        node.packageName?.toString() == ticket.sourcePackage &&
                        (OneWinWaitBigBlindControl.matches(node.text) ||
                            OneWinWaitBigBlindControl.matches(node.contentDescription))) {
                        if (found != null) return OneWinWaitBigBlindResult.UNAVAILABLE
                        found = node
                    }
                    for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
                }
                val checkbox = found ?: return OneWinWaitBigBlindResult.UNAVAILABLE
                if (queue.isNotEmpty() || !availableContext()) return OneWinWaitBigBlindResult.UNAVAILABLE
                if (!checkbox.isChecked) return OneWinWaitBigBlindResult.ALREADY_OFF
                if (!allowClick || !checkbox.isClickable ||
                    !OnDeviceOneWinPreSeatScanner.mayDisableWaitBigBlind(ticket) ||
                    OnDeviceLiveActionControl.guard.hasUnconfirmedAction() ||
                    LocalPlayerCheckPilot.isActive() || !availableContext())
                    return OneWinWaitBigBlindResult.STILL_ON

                // Consume the single click even if Android cannot report a result.
                // The next frame must independently read the unchecked state.
                runCatching { checkbox.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                return OneWinWaitBigBlindResult.CLICK_SENT
            }
            report(runCatching { inspect() }.getOrDefault(OneWinWaitBigBlindResult.UNAVAILABLE))
        }
    }

    internal fun offerOneWinVacantSeatEntry(
        ticket: OneWinVacantSeatTapTicket, finished: (Boolean) -> Unit
    ) {
        main.post {
            fun reject() { finished(false) }
            val now = SystemClock.elapsedRealtime()
            if (!OnDeviceOneWinPreSeatScanner.seatTicketMatches(ticket, now) ||
                !FrameStore.isCapturing ||
                OperatorStopStore.isStopped(applicationContext) ||
                CaptureObservationMode.isSpectator() ||
                !LiveGamePermissionGate.permitted() ||
                LiveGamePermissionGate.packageName() != ticket.sourcePackage ||
                FrameStore.captureEpoch != ticket.captureEpoch ||
                OnDeviceLiveActionControl.guard.hasUnconfirmedAction() ||
                LocalPlayerCheckPilot.isActive() ||
                OnDeviceAutonomousRuntime.status().state == AutoLoopState.WAITING_FOR_RESULT)
            { reject(); return@post }

            val rootNode = rootInActiveWindow
            val actualPackage = rootNode?.packageName?.toString()
            LiveForegroundProbe.recordRoot(rootNode, now)
            val root = LiveForegroundProbe.snapshot()
            val origin = FrameStore.windowOrigin
            if (actualPackage != ticket.sourcePackage ||
                root?.packageName != ticket.sourcePackage ||
                root.windowGeneration != ticket.windowGeneration ||
                now - root.atMs !in 0L..700L ||
                origin?.status != WindowOriginStatus.EXTERNAL_PACKAGE_STABLE ||
                origin.captureEpoch != ticket.captureEpoch ||
                origin.observedPackage != ticket.sourcePackage ||
                origin.windowGeneration != ticket.windowGeneration) {
                reject(); return@post
            }

            val marker = ticket.selected.marker
            if (OneWinVacantSeatGeometry.slotFor(marker) != ticket.selected.slot ||
                !marker.bounds.valid() ||
                marker.bounds.right - marker.bounds.left !in 18..145 ||
                marker.bounds.bottom - marker.bounds.top !in 18..150) {
                reject(); return@post
            }
            val m = resources.displayMetrics
            // Screenshot coordinates must correspond to the actual display,
            // not to a downscaled preview, letterbox or rotated viewport.
            if (m.widthPixels !in 320..5000 || m.heightPixels !in 640..9000 ||
                m.widthPixels.toDouble() / m.heightPixels !in 0.44..0.50 ||
                ticket.frameWidth !in 320..5000 ||
                ticket.frameHeight !in 640..9000 ||
                abs(m.widthPixels - ticket.frameWidth) > ticket.frameWidth / 50 ||
                abs(m.heightPixels - ticket.frameHeight) > ticket.frameHeight / 50) {
                reject(); return@post
            }
            val x = (marker.bounds.centerX().toLong() * ticket.frameWidth / 1000L).toInt()
            val y = (marker.bounds.centerY().toLong() * ticket.frameHeight / 1000L).toInt()
            val overlay = params
            if (overlay != null && stopOverlay != null &&
                x >= overlay.x && x < overlay.x + overlay.width &&
                y >= overlay.y && y < overlay.y + overlay.height) {
                reject(); return@post
            }
            // A fresh foreground snapshot and the *same* single pending
            // ticket are mandatory at the exact moment before dispatch.
            if (OperatorStopStore.isStopped(applicationContext) ||
                !OnDeviceOneWinPreSeatScanner.seatTicketMatches(
                    ticket, SystemClock.elapsedRealtime()) ||
                rootInActiveWindow?.packageName?.toString() != ticket.sourcePackage ||
                FrameStore.captureEpoch != ticket.captureEpoch) {
                reject(); return@post
            }
            val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 75L)).build()
            var completed = false
            fun finishOnce(result: Boolean) {
                if (!completed) {
                    completed = true
                    finished(result)
                }
            }
            val sent = dispatchGameGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    finishOnce(!OperatorStopStore.isStopped(applicationContext))
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    finishOnce(false)
                }
            }, main)
            if (!sent) finishOnce(false)
        }
    }

    internal fun offerOneWinCashLobbyEntry(
        ticket: OneWinCashLobbyEntryTicket, onSubmitted: (CashLobbyEntrySubmission) -> Unit
    ) {
        main.post {
            fun reject() { onSubmitted(CashLobbyEntrySubmission.BLOCKED) }
            val now = SystemClock.elapsedRealtime()
            val lobby = OnDeviceOneWinCashLobby.latest()
            val limits = OneWinCashLobbyLimitsStore.read(applicationContext)
            if (lobby == null || limits?.valid() != true ||
                !OnDeviceCashLobbySelection.latestTicketMatches(ticket, now) ||
                OperatorStopStore.isStopped(applicationContext) ||
                !LiveGamePermissionGate.permitted() ||
                LiveGamePermissionGate.packageName() != ticket.sourcePackage ||
                CaptureObservationMode.isSpectator() ||
                !FrameStore.isCapturing || FrameStore.captureEpoch != ticket.captureEpoch ||
                OnDeviceLiveActionControl.guard.hasUnconfirmedAction() ||
                LocalPlayerCheckPilot.isActive()) {
                reject(); return@post
            }
            val matching = lobby.tables.singleOrNull {
                it.stableKey() == ticket.key &&
                    it.buyInOcrBox == ticket.anchor &&
                    it.label == ticket.tableName
            } ?: run { reject(); return@post }
            if (OneWinCashLobbySelector.navigationScore(matching).score == null ||
                ticket.permittedBuyInCapCents != minOf(limits.maxBuyInCents,matching.maxBuyInCents)) {
                reject(); return@post
            }
            val origin = FrameStore.windowOrigin
            val rootNode = rootInActiveWindow
            val actual = rootNode?.packageName?.toString()
            LiveForegroundProbe.recordRoot(rootNode, now)
            val root = LiveForegroundProbe.snapshot()
            if (origin?.status != WindowOriginStatus.EXTERNAL_PACKAGE_STABLE ||
                origin.observedPackage != ticket.sourcePackage ||
                origin.windowGeneration != ticket.windowGeneration ||
                actual != ticket.sourcePackage ||
                root?.packageName != ticket.sourcePackage ||
                root.windowGeneration != ticket.windowGeneration ||
                now - root.atMs > 700L) {
                reject(); return@post
            }
            val b = ticket.anchor
            if (!b.valid() || b.centerX() !in 690..970 ||
                b.centerY() !in 185..945 ||
                b.right - b.left !in 20..295 ||
                b.bottom - b.top !in 8..90) {
                reject(); return@post
            }
            val m = resources.displayMetrics
            if (m.widthPixels < 320 || m.heightPixels < 640 ||
                m.widthPixels.toDouble() / m.heightPixels !in 0.44..0.50) {
                reject(); return@post
            }
            val x = (b.centerX().toLong() * m.widthPixels / 1000L).toInt()
            val y = (b.centerY().toLong() * m.heightPixels / 1000L).toInt()
            val overlay = params
            if (overlay != null && stopOverlay != null &&
                x >= overlay.x && x < overlay.x + overlay.width &&
                y >= overlay.y && y < overlay.y + overlay.height) {
                reject(); return@post
            }
            // Exact final STOP/root/consent check before dispatchGesture.
            if (OperatorStopStore.isStopped(applicationContext) ||
                !LiveGamePermissionGate.permitted() ||
                rootInActiveWindow?.packageName?.toString() != ticket.sourcePackage ||
                FrameStore.captureEpoch != ticket.captureEpoch) {
                reject(); return@post
            }
            val gesturePath = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val description = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(gesturePath, 0, 65L)).build()
            if (!gameGestureSurfaceAllowed()) { reject(); return@post }
            val submitted = dispatchGesture(description, object : GestureResultCallback() {
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    // A cancellation is NOT permission for an automatic retry.
                    OnDeviceCashLobbySelection.reset("Вход в стол отменён Android")
                }
            }, main)
            onSubmitted(if (submitted) CashLobbyEntrySubmission.SUBMITTED
                else CashLobbyEntrySubmission.NOT_DISPATCHED)
        }
    }

    private fun stopFromFloatingControl() {
        OperatorStopStore.stop(applicationContext)
        stopService(Intent(this, CaptureService::class.java))
        LiveForegroundProbe.invalidate()
    }

    private fun installMovableStop() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        val size = (55 * density).toInt()
        val margin = (10 * density).toInt()
        val top = (34 * density).toInt().coerceAtMost((h - size).coerceAtLeast(0))
        val maxX = (w - size - margin).coerceAtLeast(0)
        val maxY = (h - size - margin).coerceAtLeast(top)
        val prefs = getSharedPreferences("operator_stop_overlay", Context.MODE_PRIVATE)
        val layout = WindowManager.LayoutParams(size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (prefs.getFloat("x_fraction", 1f).coerceIn(0f, 1f) * maxX).toInt()
            y = top + (prefs.getFloat("y_fraction", 0f).coerceIn(0f, 1f) * (maxY - top)).toInt()
            title = "AI Remote Control STOP"
        }
        val view = TextView(this).apply {
            text = "STOP"
            textSize = 13f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.snowden_stop)
            contentDescription = "Аварийный STOP. Нажмите для остановки. Удерживайте для перемещения."
            setOnClickListener { stopFromFloatingControl() }
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var downAt = 0L
        var dragged = false
        var mayDrag = true
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = layout.x; startY = layout.y
                    downAt = SystemClock.uptimeMillis()
                    dragged = false
                    mayDrag = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val moved = abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop
                    if (moved && !dragged) {
                        if (SystemClock.uptimeMillis() - downAt < android.view.ViewConfiguration.getLongPressTimeout()) {
                            mayDrag = false
                        } else if (mayDrag) dragged = true
                    }
                    if (dragged) {
                        layout.x = (startX + event.rawX - downX).toInt().coerceIn(0, maxX)
                        layout.y = (startY + event.rawY - downY).toInt().coerceIn(top, maxY)
                        try { wm.updateViewLayout(view, layout) } catch (_: Exception) { }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragged) {
                        prefs.edit().putFloat("x_fraction", layout.x.toFloat() / maxX.coerceAtLeast(1))
                            .putFloat("y_fraction", (layout.y - top).toFloat() / (maxY - top).coerceAtLeast(1))
                            .apply()
                    } else view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragged) {
                        layout.x = startX; layout.y = startY
                        try { wm.updateViewLayout(view, layout) } catch (_: Exception) { }
                    }
                    true
                }
                else -> true
            }
        }
        try {
            wm.addView(view, layout)
            manager = wm; params = layout; stopOverlay = view
        } catch (_: Exception) {
            // Notification STOP and in-app STOP remain available on restricted devices.
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        stopOverlay?.let { view ->
            try { manager?.removeView(view) } catch (_: Exception) { }
        }
        stopOverlay = null
        params = null
        installMovableStop()
    }

    override fun onDestroy() {
        diagnosticOverlay.dispose()
        main.removeCallbacks(rootSampler)
        OnDevicePlayerNativeControls.clear()
        OnDeviceAutonomousRuntime.stop("Служба доступности отключена")
        OnDeviceLiveActionControl.stop()
        LiveForegroundProbe.detach(this)
        stopOverlay?.let { view -> try { manager?.removeView(view) } catch (_: Exception) {} }
        stopOverlay = null
        super.onDestroy()
    }
}

/** Foreground package evidence only; active-root reads, never event package guesses. */
data class ForegroundPackageEvidence(
    val packageName: String, val atMs: Long, val windowGeneration: Long
)
object LiveForegroundProbe {
    @Volatile private var active: LiveGestureAccessibilityService? = null
    @Volatile private var evidence: ForegroundPackageEvidence? = null
    @Volatile private var lastExternal: ForegroundPackageEvidence? = null
    private val identity = ActiveRootIdentity()
    @Synchronized fun attach(service: LiveGestureAccessibilityService) {
        active = service; evidence = null; lastExternal = null; identity.clear()
    }
    @Synchronized fun detach(service: LiveGestureAccessibilityService) {
        if (active === service) { active = null; invalidate() }
    }
    @Synchronized fun recordRoot(root: android.view.accessibility.AccessibilityNodeInfo?,
                                 nowMs: Long, activeStateChanged: Boolean = false) {
        if (active == null || root == null) { invalidate(); return }
        val name = root.packageName?.toString()
        val generation = identity.sample(name, root.windowId, activeStateChanged)
        if (generation == null || name == null) {
            evidence = null
            return
        }
        evidence = ForegroundPackageEvidence(name, nowMs, generation)
        if (name != active?.packageName && name != "com.android.systemui" &&
            !name.contains("permissioncontroller", ignoreCase = true))
            lastExternal = evidence
    }
    fun snapshot(): ForegroundPackageEvidence? = evidence
    /** Local diagnostic only: not a confirmed 1win/table identifier. */
    fun lastExternalPackage(): ForegroundPackageEvidence? = lastExternal
    fun activeService(): LiveGestureAccessibilityService? = active
    fun connected(): Boolean = active != null
    @Synchronized fun invalidate() { identity.clear(); evidence = null }
}

/**
 * The only entry point for future strategy decisions. It currently has no live
 * producer of VerifiedLiveView or verified button geometry, so no taps are sent.
 */
object LiveInputCoordinator {
    @Synchronized fun requestVerifiedAction(
        context: Context,
        id: String,
        desired: LiveAction,
        view: VerifiedLiveView,
        tap: VerifiedTapArea,
        nowMs: Long,
        verifiedAmountChips: Long? = null,
        turnDeadlineMs: Long? = null,
        acknowledgement: (Boolean) -> Unit
    ): LiveCommandStatus {
        val service = LiveForegroundProbe.activeService() ?: return LiveCommandStatus.REFUSED
        val sizedAction = desired == LiveAction.BET || desired == LiveAction.RAISE
        if (sizedAction && (verifiedAmountChips == null || verifiedAmountChips <= 0L ||
                turnDeadlineMs == null || turnDeadlineMs - nowMs < 160L))
            return LiveCommandStatus.REFUSED
        if (!LiveGamePermissionGate.permitted() ||
            OperatorStopStore.isStopped(context) ||
            OnDeviceOneWinPreSeatScanner.active())
            return LiveCommandStatus.REFUSED
        val evidence = LiveForegroundProbe.snapshot() ?: return LiveCommandStatus.REFUSED
        if (evidence.packageName != LiveGamePermissionGate.packageName() ||
            tap.windowGeneration < 0L || tap.windowGeneration != evidence.windowGeneration ||
            nowMs < evidence.atMs || nowMs - evidence.atMs > LiveTapSafety.MAX_FOREGROUND_AGE_MS)
            return LiveCommandStatus.REFUSED
        // Avoid consuming a command ID before target geometry/label has passed validation.
        if (LiveTapSafety.verify(tap,
                LiveCommand(id, view.handKey, desired, view.captureEpoch,
                    view.frameSequence, view.stateFingerprint, nowMs, view.capturedAtMs,
                    evidence.windowGeneration),
                evidence.packageName, evidence.atMs, nowMs, tap.screenWidth,
                tap.screenHeight, LiveGamePermissionGate.packageName()) != TapSafetyResult.VALID)
            return LiveCommandStatus.REFUSED
        // A call to this coordinator is NOT proof of a verified turn.
        // Only runtime may issue one frame-scoped admission after authenticating
        // external table/hand/turn evidence. This eliminates direct-API bypass.
        if (!OnDeviceVerifiedDispatchAdmission.gate.claim(view, tap, desired, nowMs,
                stopped = OperatorStopStore.isStopped(context))) {
            OnDeviceIncidentRecorder.record(context, IncidentCode.COMMAND_REJECTED,
                IncidentSeverity.WARNING, view.captureEpoch, view.frameSequence,
                action = desired.name)
            return LiveCommandStatus.REFUSED
        }
        // The authoritative legal-action list and exact labels are independent of color OCR.
        val initial = OnDeviceLiveActionControl.guard.begin(
            id, desired, view, nowMs, platformAutomationAuthorized = LiveGamePermissionGate.permitted())
        if (initial != LiveCommandStatus.READY_TO_DISPATCH) return initial
        val command = LiveCommand(id, view.handKey, desired, view.captureEpoch,
            view.frameSequence, view.stateFingerprint, nowMs, view.capturedAtMs,
            evidence.windowGeneration, verifiedAmountChips.takeIf { sizedAction },
            turnDeadlineMs, screenWager = view.screenWager.takeIf { sizedAction },
            screenTurn = view.screenTurn)
        service.dispatchVerifiedTap(command, tap, acknowledgement)
        return initial
    }
}
