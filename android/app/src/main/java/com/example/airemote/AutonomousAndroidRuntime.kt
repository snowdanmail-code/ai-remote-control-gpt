package com.example.airemote

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Android adapter: the only transport is the existing verified Accessibility dispatcher. */
private class VerifiedAndroidTransport(private val context: Context) : AutonomousTransport {
    private val main = Handler(Looper.getMainLooper())

    override fun submit(id: String, action: LiveAction, view: VerifiedLiveView,
                        tap: VerifiedTapArea, nowMs: Long): LiveCommandStatus =
        submitWithVerifiedAmount(id, action, view, tap, nowMs, null, nowMs)

    override fun submitWithVerifiedAmount(id: String, action: LiveAction, view: VerifiedLiveView,
                                         tap: VerifiedTapArea, nowMs: Long,
                                         amountChips: Long?, turnDeadlineMs: Long): LiveCommandStatus {
        val seat = OneWinPortraitHeroSeat.inferBottomSeat(OnDeviceRealFrameRegions.activeProfile())
        val debit = if (action == LiveAction.BET || action == LiveAction.RAISE)
            view.screenWager?.additional ?: amountChips else amountChips
        OnDeviceOneWinVisualEffects.observer.submit(id, action, view, tap, nowMs,
            seat, FrameStore.lastSeatRound, debit)
        val result = LiveInputCoordinator.requestVerifiedAction(context, id, action, view, tap, nowMs,
            amountChips, turnDeadlineMs) { accepted ->
            // Android accepting a gesture is separate from the game's result.
            if (!accepted) OnDeviceAutonomousRuntime.stop("Android отклонил жест")
        }
        OnDeviceLiveActionControl.guard.pendingResultDeadline(id)?.let { deadline ->
            main.postDelayed({
                OnDeviceAutonomousRuntime.expireResult(id, SystemClock.elapsedRealtime())
            }, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        }
        return result
    }
    override fun observe(view: VerifiedLiveView, nowMs: Long): LiveCommandStatus =
        OnDeviceLiveActionControl.guard.observe(view, nowMs)
    override fun stop() { OnDeviceLiveActionControl.stop() }
}

/**
 * Installed strategy can be replaced only while stopped. There is no built-in
 * ChatGPT credential, and no assumption that ChatGPT Plus enables API access.
 * No producer of independently verified table/hand observations is currently connected.
 */
object OnDeviceAutonomousRuntime {
    @Volatile private var controller: AutonomousActionLoop? = null
    private val stopGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private var strategy: AutonomousStrategy? = null
    private val modelProposals = TurnScopedProposalMailbox()
    private val screenSource = ScreenPokerTurnSource()
    private val manualSeatSource = ScreenPokerTurnSource()
    @Volatile private var screenArmed = false
    private var screenPause: ScreenTablePause? = null
    private var screenRecoveryFrame: OcrFrameTicket? = null

    internal fun screenModeActive(): Boolean = screenArmed
    @Volatile private var pendingTurnObservation: AutonomousObservation? = null
    @Volatile private var lastStatus = AutonomousLoopResult(AutoLoopState.STOPPED, "AUTO выключен")
    @Volatile private var lastDiagnostic: String = "Фоновое OCR ещё не поступало"
    // Independent, read-only turn lifecycle: diagnostic visibility is not a legal move.
    private val turnTimeline = VerifiedTurnLifecycle()
    @Volatile private var identityBinding: VerifiedTurnBinding? = null

    /** No production verifier is installed until a genuinely independent provider exists. */
    @Synchronized fun installExternalIdentityVerifier(verifier: ExternalAttestationVerifier) {
        controller?.stop("Смена проверяющего источника")
        controller = null
        identityBinding = VerifiedTurnBinding(verifier)
        turnTimeline.reset("Смена проверяющего источника")
    }
    @Volatile private var latestTurnCycle = TurnCycleReport(
        TurnCyclePhase.UNKNOWN, 0L, -1L, "Ждём подтверждённых кадров")

    @Synchronized fun installStrategy(verifiedSource: AutonomousStrategy) {
        controller?.stop("Смена стратегии")
        controller = null
        turnTimeline.reset("Смена стратегии")
        identityBinding?.reset()
        OnDeviceVerifiedDispatchAdmission.clear()
        latestTurnCycle = turnTimeline.snapshot(SystemClock.elapsedRealtime())
        modelProposals.clear()
        strategy = verifiedSource
        lastStatus = AutonomousLoopResult(AutoLoopState.STOPPED,
            "Стратегия подключена; ожидается ARM и проверенный источник игровых данных")
    }

    /** Install local AI once; it never disables external permission/STOP checks. */
    @Synchronized fun ensureLocalStrategy() {
        if (strategy == null && controller == null) strategy = ValidatedPlayerStrategy(
            local = VerifiedLocalPokerStrategy(), proposals = modelProposals,
            nowMs = { SystemClock.elapsedRealtime() })
    }

    /**
     * GPT remains primary. A separately authorized chip session may use
     * the conservative reserve only near the deadline. No bet/raise fallback.
     */
    @Synchronized fun ensureGptOnlyStrategy() {
        if (strategy == null && controller == null) strategy = ValidatedPlayerStrategy(
            local = DeadlineConservativeFallback(
                nowMs = { SystemClock.elapsedRealtime() },
                allowed = { obs -> obs.screenDerived &&
                    LiveGamePermissionGate.permitsVirtualChipActions(
                        obs.foregroundPackage, obs.view.captureEpoch) }),
            proposals = modelProposals, nowMs = { SystemClock.elapsedRealtime() })
    }

    /** Queue model advice for a later independently verified observation. */
    fun offerFrameBoundModelAdvice(context: Context, candidate: PlayerModelProposal): Boolean {
        if (CaptureObservationMode.isSpectator() || OperatorStopStore.isStopped(context) ||
            !FrameStore.isCapturing || !LiveGamePermissionGate.permitted() ||
            (identityBinding == null && !screenArmed)) return false
        return modelProposals.offer(candidate)
    }

    /** Called by a trusted feed after its signed turn matches the current capture. */
    @Synchronized fun continueAfterAutoSeat(context: Context, proof: ExternalTurnAttestation) {
        if (controller != null || OperatorStopStore.isStopped(context) ||
            !ChatGptCloudBridge.planUsageAuthorized(context)) return
        if (OnDeviceCashLobbySelection.consumeAutoContinuation(proof)) {
            startIfAuthorized(context)
        }
    }

    @Synchronized fun startIfAuthorized(context: Context): Boolean {
        val generationAtStart = stopGeneration.get()
        if (CaptureObservationMode.isSpectator() ||
            OperatorStopStore.isStopped(context) || !FrameStore.isCapturing ||
            !LiveGamePermissionGate.permitted() || !LiveForegroundProbe.connected() ||
            strategy == null) return false
        if (controller != null) return true
        if (!ChatGptCloudBridge.planUsageAuthorized(context)) return false
        val route = TrustedPlayerInputPolicy.route(
            OnDeviceAuthorizedPlayerCycle.providerConnected(),
            OnDeviceAuthorizedPlayerFeed.available())
        val screen = route == TrustedPlayerInputRoute.NONE && identityBinding == null &&
            FrameStore.windowOrigin?.let { OnDeviceOneWinPreSeatScanner.verifiedSeatedIn(it) } == true &&
            OnDeviceRealFrameRegions.configured()
        if (route == TrustedPlayerInputRoute.CONFLICT ||
            (!screen && (route == TrustedPlayerInputRoute.NONE || identityBinding == null))) {
            lastStatus = AutonomousLoopResult(AutoLoopState.BLOCKED_CONTEXT,
                if (route == TrustedPlayerInputRoute.CONFLICT)
                    "Конфликт двух источников игры; отключите их и подключите только один"
                else "Нет проверенного источника полного состояния: карты, суммы и действия")
            return false
        }
        // STOP revokes result authority. Do not arm a verified multi-action
        // player while post-action confirmation has no authenticated verifier.
        if (!screen && !OnDeviceEffectAuthority.configured()) {
            lastStatus = AutonomousLoopResult(AutoLoopState.BLOCKED_CONTEXT,
                "Нет проверенного источника подтверждения результатов; повторный ARM запрещён")
            return false
        }
        val app = context.applicationContext
        val loop = AutonomousActionLoop(strategy!!, VerifiedAndroidTransport(app),
            diagnosticSink = { e ->
                OnDeviceIncidentRecorder.record(app, e.code, e.severity,
                    e.captureEpoch, e.frameSequence, e.latencyMs, e.action,
                    e.stage, e.potChips, e.callChips, e.timerRemainingMs, e.legalActions)
            },
            liveClockMs = { SystemClock.elapsedRealtime() })
        if (!loop.arm(operatorConsented = true, externalAutomationAllowed = true)) return false
        turnTimeline.reset("Новый автономный сеанс")
        identityBinding?.reset()
        OnDeviceVerifiedDispatchAdmission.clear()
        latestTurnCycle = turnTimeline.snapshot(SystemClock.elapsedRealtime())
        screenSource.reset()
        manualSeatSource.reset()
        screenPause = null
        screenRecoveryFrame = null
        screenArmed = screen
        controller = loop
        if (stopGeneration.get() != generationAtStart ||
            OperatorStopStore.isStopped(context) || !LiveGamePermissionGate.permitted()) {
            loop.requestAbort()
            if (controller === loop) controller = null
            screenArmed = false
            lastStatus = AutonomousLoopResult(AutoLoopState.STOPPED, "STOP во время запуска")
            return false
        }
        lastStatus = loop.status()
        return true
    }

    /**
     * Capture/OCR stream is now connected to the controller in read-only mode.
     * An OCR result has NO authenticated table, hand or turn identity, so the loop
     * receives null, never a fabricated verified observation. Future authenticated
     * producers must use acceptVerifiedObservation separately.
     */
    @Synchronized fun acceptAutomaticDiagnostic(context: Context, evidence: AutomaticOcrEvidence) {
        lastDiagnostic = evidence.summary()
        // IMPORTANT: this is only a visual hint. Forwarding null to the action loop
        // could falsely fail an already dispatched command awaiting game confirmation.
        // Only acceptVerifiedObservation can confirm or refute a live action.
    }

    /** A stopped or replaced command cannot affect the next controller. */
    @Synchronized fun expireResult(commandId: String, nowMs: Long) {
        val loop = controller ?: return
        if (!OnDeviceLiveActionControl.guard.expireUnconfirmedResult(commandId, nowMs)) return
        val terminal = loop.onResultTimeout(commandId, nowMs)
        if (controller === loop) publishLoopResult(terminal, nowMs)
    }

    /** Called only by an independently authenticated, frame-bound game state producer. */
    @Synchronized fun acceptVerifiedObservation(context: Context, obs: AutonomousObservation?,
                                                sourceProof: ExternalTurnAttestation? = null): AutonomousLoopResult {
        if (CaptureObservationMode.isSpectator()) {
            stop("Режим наблюдателя: любые игровые действия запрещены")
            return lastStatus
        }
        if (screenArmed) return lastStatus
        val loop = controller ?: return lastStatus
        val frame = FrameStore.latest
        val origin = FrameStore.windowOrigin
        val foreground = LiveForegroundProbe.snapshot()
        val now = SystemClock.elapsedRealtime()
        val tiedToCurrent = obs != null && frame != null && origin != null && foreground != null &&
            origin.safeForLocalDiagnostics && obs.view.captureEpoch == frame.captureEpoch &&
            obs.view.frameSequence == frame.seq && obs.view.capturedAtMs == frame.capturedAtMs &&
            obs.foregroundPackage == frame.sourcePackage &&
            obs.windowGeneration == frame.windowGeneration &&
            obs.windowGeneration == origin.windowGeneration &&
            obs.windowGeneration == foreground.windowGeneration &&
            foreground.packageName == obs.foregroundPackage &&
            obs.foregroundPackage == LiveGamePermissionGate.packageName() &&
            obs.view.handKey == obs.handId &&
            obs.availableTaps.values.all { it.foregroundPackage == obs.foregroundPackage &&
                it.windowGeneration == obs.windowGeneration }
        // The following observations must agree on the SAME JPEG and hand source.
        // A stable OCR label does not itself verify the identity of a player's turn.
        val turnVisual = FrameStore.confirmedTurnVisual
        val actionStrip = FrameStore.lastActionStrip
        val screenTurn = obs?.let { observation ->
            OnDeviceOneWinVisualEffects.currentTurn(observation.view.captureEpoch,
                observation.windowGeneration, observation.foregroundPackage, now)
                ?.takeIf { it.frame.frameSequence == observation.view.frameSequence &&
                    it.frame.capturedAtMs == observation.view.capturedAtMs }
        }
        val screenConflict = screenTurn != null && obs != null &&
            (screenTurn.potMinor != obs.potChips ||
                screenTurn.actions.map { it.name }.toSet() != obs.view.legalActions.map { it.name }.toSet())
        val stableControlStrip = !screenConflict && tiedToCurrent && obs != null && actionStrip != null &&
            actionStrip.status == ActionStripStatus.STABLE_DIAGNOSTIC &&
            actionStrip.frameSequence == obs.view.frameSequence &&
            actionStrip.stable.isNotEmpty() &&
            obs.view.legalActions.isNotEmpty() &&
            obs.view.legalActions.all { action ->
                actionStrip.stable.any { it.action.name == action.name }
            }
        // This remains a VISUAL state only: TurnVisualSignal.sourceVerified
        // is intentionally false for pixels. The separate authenticated
        // provider MUST still pass VerifiedTurnBinding before any action.
        val visualState = if (turnVisual != null && obs != null &&
            turnVisual.captureEpoch == obs.view.captureEpoch &&
            turnVisual.capturedAtMs <= obs.view.capturedAtMs &&
            obs.view.capturedAtMs - turnVisual.capturedAtMs <= 1_500L
        ) turnVisual.state else TurnDisplayState.UNKNOWN
        if (obs != null && tiedToCurrent) {
            latestTurnCycle = turnTimeline.observe(TurnCycleFrame(
                tableId = obs.tableId, handId = obs.handId,
                independentlyVerifiedIdentity = obs.tableHandIndependentlyVerified,
                foregroundVerified = obs.windowIndependentlyVerified && obs.view.foregroundVerified,
                captureEpoch = obs.view.captureEpoch,
                windowGeneration = obs.windowGeneration,
                frameSequence = obs.view.frameSequence,
                capturedAtMs = obs.view.capturedAtMs,
                inspectedAtMs = now,
                stopped = OperatorStopStore.isStopped(context),
                visual = visualState,
                actionLabelsStable = stableControlStrip,
                actionLabelsConsistent = !screenConflict && actionStrip?.status != ActionStripStatus.REJECTED
            ))
        }
        val awaitingEffect = loop.status().state == AutoLoopState.WAITING_FOR_RESULT
        val sourceBinding = identityBinding?.inspect(sourceProof, obs?.view, foreground?.packageName,
            foreground?.windowGeneration, latestTurnCycle, now,
            OperatorStopStore.isStopped(context), awaitingEffect)
        val independentlyBound = sourceBinding?.status == TurnBindingStatus.CONSISTENT_READ_ONLY &&
            obs != null && sourceBinding.handId == obs.handId &&
            sourceBinding.tableId == obs.tableId && sourceBinding.turnId == obs.turnId
        // Observations during WAITING_FOR_RESULT verify effects after a gesture;
        // buttons may already be gone, so they do not require a fresh READY strip.
        val permittedByTurn = awaitingEffect ||
            (latestTurnCycle.phase == TurnCyclePhase.VISIBLE_DIAGNOSTIC &&
                stableControlStrip && obs?.view?.turnVerified == true &&
                obs.view.exactLabelsVerified)
        if (obs != null && (!tiedToCurrent || !permittedByTurn)) {
            OnDeviceIncidentRecorder.record(context, IncidentCode.OBSERVATION_UNVERIFIED,
                IncidentSeverity.WARNING, obs.view.captureEpoch, obs.view.frameSequence)
        }
        // Visual flags supplied by the caller never substitute for attested source proof.
        val readyForNewDecision = loop.status().state != AutoLoopState.WAITING_FOR_RESULT
        OnDeviceVerifiedDispatchAdmission.clear()
        if (readyForNewDecision && tiedToCurrent && independentlyBound && permittedByTurn && obs != null) {
            OnDeviceVerifiedDispatchAdmission.gate.admit(obs.view, obs.foregroundPackage,
                obs.windowGeneration, now, trustedExternalBinding = true,
                stopped = OperatorStopStore.isStopped(context))
        }
        val result = loop.onVerifiedObservation(if (tiedToCurrent && independentlyBound && permittedByTurn) obs else null, now,
            operatorStopped = OperatorStopStore.isStopped(context),
            captureActive = FrameStore.isCapturing,
            externalAutomationAllowed = LiveGamePermissionGate.permitted())
        // STOP can occur without waiting for this synchronized method to finish.
        if (controller === loop) {
            if (!awaitingEffect && result.state == AutoLoopState.WAITING_FOR_RESULT)
                pendingTurnObservation = obs
            publishLoopResult(result, now)
        }
        return lastStatus
    }

    @Synchronized internal fun acceptScreenTurn(
        context: Context, frame: FrameInfo, ticket: OcrFrameTicket, handNumber: String?,
        pause: ScreenTablePause?
    ) {
        val origin = FrameStore.windowOrigin ?: return
        val foreground = LiveForegroundProbe.snapshot() ?: return
        val now = SystemClock.elapsedRealtime()
        if (CaptureObservationMode.isSpectator() || OperatorStopStore.isStopped(context) ||
            !LiveGamePermissionGate.permitted() || !FrameStore.isCapturing || FrameStore.latest !== frame ||
            LiveGamePermissionGate.packageName() != ticket.sourcePackage ||
            foreground.packageName != ticket.sourcePackage ||
            foreground.windowGeneration != ticket.windowGeneration ||
            now - foreground.atMs !in 0L..LiveTapSafety.MAX_FOREGROUND_AGE_MS ||
            !origin.safeForLocalDiagnostics ||
            origin.observedPackage != ticket.sourcePackage ||
            origin.windowGeneration != ticket.windowGeneration ||
            origin.captureEpoch != ticket.captureEpoch) return
        if (OnDeviceOneWinTableAutoExit.transitionInProgress()) return
        if (!OnDeviceOneWinPreSeatScanner.verifiedSeatedIn(origin)) {
            // The manual-seat observation path cannot act, choose a seat or
            // confirm a buy-in. The normal dispatch admission remains mandatory.
            if (controller != null || pause != null ||
                OnDeviceOneWinPreSeatScanner.current().phase != OneWinPreSeatPhase.OFF ||
                OnDeviceLiveActionControl.guard.hasUnconfirmedAction() ||
                LocalPlayerCheckPilot.isActive() ||
                !LiveGamePermissionGate.permitsVirtualChipActions(ticket.sourcePackage,ticket.captureEpoch) ||
                !OnDeviceRealFrameRegions.configured() ||
                !ChatGptCloudBridge.planUsageAuthorized(context)) {
                manualSeatSource.reset()
                return
            }
            val metrics = context.resources.displayMetrics
            val viewport = CaptureViewport(frame.width,frame.height,metrics.widthPixels,
                metrics.heightPixels,0,0,metrics.widthPixels,metrics.heightPixels)
            val hero = OneWinPortraitHeroSeat.inferBottomSeat(OnDeviceRealFrameRegions.activeProfile())
            val measured = FrameStore.lastSeatRound?.takeIf {
                it.hasCurrentMeasurements && it.frameSequence == ticket.frameSequence
            }
            val stack = hero?.let { measured?.seatStacksMinor?.get(it) }
            val obs = manualSeatSource.observe(ticket,now,frame,FrameStore.confirmedTurnVisual,
                FrameStore.lastActionStrip,FrameStore.lastRealFrameRegions,measured,
                viewport,hero,handNumber) ?: return
            val panel = OnDeviceOneWinRecordedTableUi.current(now)
            if (!ManualSeatedProof.matches(obs,panel,stack,now) ||
                FrameStore.latest !== frame ||
                !OnDeviceCashLobbySelection.retireForManualSeat() ||
                !OnDeviceOneWinPreSeatScanner.acceptManualSeat(context,origin,obs,panel,stack,now)) return
            manualSeatSource.reset()
        }
        if (controller == null && (OnDeviceCashLobbySelection.canContinueScreenAuto() ||
                OnDeviceOneWinPreSeatScanner.verifiedManualSeatedIn(origin))) {
            val blocker = when {
                !OnDeviceRealFrameRegions.configured() -> "нет калибровки игрового экрана"
                !ChatGptCloudBridge.planUsageAuthorized(context) -> "ChatGPT не авторизован"
                !startIfAuthorized(context) -> "условия запуска автоигры не выполнены"
                else -> null
            }
            if (blocker != null) {
                lastStatus = AutonomousLoopResult(AutoLoopState.WAITING_FOR_PROOF,
                    "Посадка подтверждена; $blocker")
                return
            }
            OnDeviceCashLobbySelection.markScreenAutoStarted()
        }
        if (!screenArmed) return
        val loop = controller ?: return
        if (pause != null) {
            if (screenPause == null) {
                screenSource.settled()
                modelProposals.clear()
                OnDeviceVerifiedGptTurnRequests.reset()
                OnDeviceVerifiedDispatchAdmission.clear()
            }
            screenPause = pause
            screenRecoveryFrame = null
            if (loop.status().state !in setOf(AutoLoopState.WAITING_FOR_RESULT,
                    AutoLoopState.BLOCKED_UNCERTAIN, AutoLoopState.BLOCKED_CONTEXT))
                lastStatus = AutonomousLoopResult(AutoLoopState.WAITING_FOR_PROOF, "Пауза стола: ${pause.name}")
            return
        }
        if (screenPause != null) {
            // Recovery must be a pair of fresh observations, not one missing OCR label.
            val prior = screenRecoveryFrame
            screenRecoveryFrame = ticket
            if (prior == null || prior.captureEpoch != ticket.captureEpoch ||
                prior.windowGeneration != ticket.windowGeneration || prior.sourcePackage != ticket.sourcePackage ||
                ticket.frameSequence <= prior.frameSequence ||
                ticket.capturedAtMs - prior.capturedAtMs !in 100L..2_800L) return
            screenRecoveryFrame = null
            screenPause = null
            screenSource.pause()
        }
        if (loop.status().state in setOf(AutoLoopState.WAITING_FOR_RESULT,
                AutoLoopState.BLOCKED_UNCERTAIN, AutoLoopState.BLOCKED_CONTEXT)) return
        if (OnDeviceOpponentProfileSweep.status().phase !in setOf(OpponentProfileSweepPhase.OFF,
                OpponentProfileSweepPhase.COMPLETE, OpponentProfileSweepPhase.BLOCKED,
                OpponentProfileSweepPhase.WAITING_TABLE)) return
        val metrics = context.resources.displayMetrics
        val viewport = CaptureViewport(frame.width, frame.height, metrics.widthPixels,
            metrics.heightPixels, 0, 0, metrics.widthPixels, metrics.heightPixels)
        val obs = screenSource.observe(ticket, now, frame, FrameStore.confirmedTurnVisual,
            FrameStore.lastActionStrip, FrameStore.lastRealFrameRegions, FrameStore.lastSeatRound,
            viewport, OneWinPortraitHeroSeat.inferBottomSeat(OnDeviceRealFrameRegions.activeProfile()),
            handNumber)
        if (obs == null) {
            if (loop.status().state == AutoLoopState.WAITING_FOR_PROOF)
                lastStatus = AutonomousLoopResult(AutoLoopState.WAITING_FOR_PROOF, screenSource.waitingReason)
            return
        }
        if (FrameStore.latest !== frame || !OnDeviceVerifiedDispatchAdmission.gate.admitScreenTurn(
                obs, now, OperatorStopStore.isStopped(context))) return
        OnDeviceTurnTiming.verified(obs, now)
        val result = loop.onVerifiedObservation(obs, now,
            operatorStopped = OperatorStopStore.isStopped(context), captureActive = FrameStore.isCapturing,
            externalAutomationAllowed = LiveGamePermissionGate.permitted())
        if (controller !== loop) return
        if (result.state == AutoLoopState.WAITING_FOR_RESULT) pendingTurnObservation = obs
        publishLoopResult(result, now)
        if (result.state == AutoLoopState.WAITING_FOR_DECISION)
            OnDeviceVerifiedGptTurnRequests.schedule(context, obs, frame.playerCardsAtCapture)
    }

    /** A visual result can settle an already authenticated and dispatched turn only. */
    @Synchronized internal fun acceptScreenEffect(
        context: Context, ticket: OcrFrameTicket, evidence: OneWinVisualEffect, handNumber: String?
    ) {
        val loop = controller ?: return
        val turn = pendingTurnObservation ?: return
        val command = OnDeviceLiveActionControl.guard.pendingCommandForEffect() ?: return
        val frame = FrameStore.latest ?: return
        val origin = FrameStore.windowOrigin ?: return
        val foreground = LiveForegroundProbe.snapshot() ?: return
        val now = SystemClock.elapsedRealtime()
        if (CaptureObservationMode.isSpectator() || OperatorStopStore.isStopped(context) ||
            !FrameStore.isCapturing || !LiveGamePermissionGate.permitted() ||
            LiveGamePermissionGate.packageName() != ticket.sourcePackage ||
            !origin.safeForLocalDiagnostics || origin.observedPackage != ticket.sourcePackage ||
            origin.captureEpoch != ticket.captureEpoch || origin.windowGeneration != ticket.windowGeneration ||
            foreground.packageName != ticket.sourcePackage ||
            foreground.windowGeneration != ticket.windowGeneration ||
            turn.foregroundPackage != ticket.sourcePackage || turn.windowGeneration != ticket.windowGeneration ||
            command.id != evidence.commandId || loop.status().commandId != command.id ||
            command.handKey != turn.handId || command.captureEpoch != ticket.captureEpoch ||
            turn.screenDerived && handNumber?.toLongOrNull()?.let { "${turn.tableId}-$it" } != turn.handId ||
            frame.captureEpoch != ticket.captureEpoch || frame.seq != ticket.frameSequence ||
            frame.capturedAtMs != ticket.capturedAtMs ||
            frame.sourcePackage != ticket.sourcePackage || frame.windowGeneration != ticket.windowGeneration ||
            now - ticket.capturedAtMs !in 0L..1_200L) return
        val view = turn.view.copy(frameSequence = ticket.frameSequence,
            capturedAtMs = ticket.capturedAtMs, turnVerified = false,
            exactLabelsVerified = false, legalActions = emptySet(), screenEffectFrame = ticket)
        val result = loop.onVerifiedObservation(turn.copy(view = view, availableTaps = emptyMap()),
            now, operatorStopped = OperatorStopStore.isStopped(context),
            captureActive = FrameStore.isCapturing,
            externalAutomationAllowed = LiveGamePermissionGate.permitted())
        if (controller === loop) {
            if (result.state == AutoLoopState.CONFIRMED)
                OnDeviceTurnTiming.ledger.mark(OnDeviceTurnTiming.key(turn), TurnTimingStage.EFFECT, now)
            publishLoopResult(result, now)
        }
    }

    private fun publishLoopResult(result: AutonomousLoopResult, now: Long) {
        if (result.state != AutoLoopState.WAITING_FOR_RESULT) pendingTurnObservation = null
        if (result.state == AutoLoopState.CONFIRMED) {
            OnDeviceVerifiedGptTurnRequests.reset()
            if (screenArmed) screenSource.settled()
            identityBinding?.reset()
            turnTimeline.reset("Ход подтверждён; ожидание новых кадров")
            latestTurnCycle = turnTimeline.snapshot(now)
        }
        lastStatus = result
    }

    /** A table change preserves existing permission and capture, unlike STOP. */
    @Synchronized fun prepareForTableChange(context: Context): Boolean {
        if (OperatorStopStore.isStopped(context) || !FrameStore.isCapturing ||
            !LiveGamePermissionGate.permitted() || CaptureObservationMode.isSpectator() ||
            OnDeviceLiveActionControl.guard.hasUnconfirmedAction() ||
            controller?.retireSettledTable() == false) return false
        controller = null
        screenArmed = false
        screenPause = null
        screenRecoveryFrame = null
        pendingTurnObservation = null
        OnDeviceVerifiedGptTurnRequests.reset()
        modelProposals.clear()
        screenSource.reset()
        OnDeviceVerifiedDispatchAdmission.clear()
        OnDeviceOneWinVisualEffects.observer.clear()
        OnDeviceScreenOpponentHistory.ledger.clear()
        OnDeviceRoundReview.clearTable()
        OnDeviceOpponentPopupOcr.reset()
        OnDeviceOpponentProfileSweep.reset("Смена стола")
        OnDeviceOneWinPostSeatStudy.reset("Смена стола")
        OnDevicePlayerContextBuffer.memory.clear()
        turnTimeline.reset("Смена стола")
        identityBinding?.reset()
        latestTurnCycle = turnTimeline.snapshot(SystemClock.elapsedRealtime())
        lastStatus = AutonomousLoopResult(AutoLoopState.STOPPED, "Стол завершён; новый поиск")
        return !OperatorStopStore.isStopped(context) && LiveGamePermissionGate.permitted()
    }

    /** Nonblocking emergency cancellation: do not wait for a slow strategy. */
    fun stop(reason: String = "STOP"): AutonomousLoopResult {
        LocalPlayerCheckPilot.stop(reason)
        OnDeviceOneWinVisualEffects.observer.clear()
        OnDeviceScreenOpponentHistory.ledger.clear()
        OnDeviceRoundReview.clearTable()
        modelProposals.clear()
        OnDeviceVerifiedGptTurnRequests.reset()
        OnDeviceOpponentPopupOcr.reset()
        OnDeviceOpponentProfileSweep.reset(reason)
        OnDeviceOneWinPostSeatStudy.reset(reason)
        OnDeviceCashLobbySelection.reset(reason)
        OnDeviceOneWinCashLobby.reset()
        OnDevicePlayerContextBuffer.memory.clear()
        OnDeviceAuthorizedPlayerCycle.clear(reason)
        OnDeviceAuthorizedPlayerFeed.invalidateOnStop()
        stopGeneration.incrementAndGet()
        // The authorization is valid for ONE capture/autonomy session only;
        // do not reuse it after a crash, MediaProjection stop or interruption.
        LiveGamePermissionGate.revoke()
        OnDeviceVerifiedDispatchAdmission.clear()
        OnDeviceEffectAuthority.clear()
        lastDiagnostic = "Данные очищены после STOP/завершения захвата"
        turnTimeline.reset(reason)
        identityBinding?.reset()
        identityBinding = null
        latestTurnCycle = TurnCycleReport(TurnCyclePhase.UNKNOWN, 0L, -1L, reason)
        controller?.requestAbort()
        controller = null
        manualSeatSource.reset()
        screenArmed = false
        pendingTurnObservation = null
        lastStatus = AutonomousLoopResult(AutoLoopState.STOPPED, reason)
        return lastStatus
    }

    @Synchronized fun clearExternalIdentityVerifier() {
        stop("Проверенный источник отключён")
        identityBinding?.reset()
        identityBinding = null
    }

    fun verifiedSourceConfigured(): Boolean = identityBinding != null
    fun strategyInstalled(): Boolean = strategy != null

    fun readiness(context: Context): String = when {
        CaptureObservationMode.isSpectator() -> "Режим наблюдателя: игровые касания отключены"
        OperatorStopStore.isStopped(context) -> "Включён STOP: нужен ARM оператора"
        !FrameStore.isCapturing -> "Нет действующего захвата MediaProjection"
        !LiveForegroundProbe.connected() -> "AccessibilityService не подключена"
        !LiveGamePermissionGate.permitted() -> "Разрешите касания для недавно открытого 1win в панели оператора"
        strategy == null -> "Стратегия GPT не подключена"
        identityBinding != null &&
            TrustedPlayerInputPolicy.route(OnDeviceAuthorizedPlayerCycle.providerConnected(),
                OnDeviceAuthorizedPlayerFeed.available()) == TrustedPlayerInputRoute.CONFLICT ->
            "Два конфликтующих источника данных; игровые действия заблокированы"
        identityBinding != null &&
            TrustedPlayerInputPolicy.route(OnDeviceAuthorizedPlayerCycle.providerConnected(),
                OnDeviceAuthorizedPlayerFeed.available()) == TrustedPlayerInputRoute.NONE ->
            "Не подключён подтверждённый поток полного состояния игры; действия заблокированы"
        identityBinding != null && !OnDeviceEffectAuthority.configured() ->
            "После STOP требуется повторно подключить доверенное подтверждение результатов"
        identityBinding == null ->
            "Экранный режим ждёт подтверждённую посадку, калибровку, карты, таймер и кнопки"
        else -> "Касания разрешены; автоцикл ждёт независимое подтверждение стола, раздачи, хода и точных кнопок"
    }

    fun status(): AutonomousLoopResult = lastStatus
    fun turnCycleStatus(): TurnCycleReport = latestTurnCycle
    fun diagnostic(): String = lastDiagnostic
}
