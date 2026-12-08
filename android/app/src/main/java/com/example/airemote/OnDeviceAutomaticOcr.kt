package com.example.airemote

import android.content.Context
import android.os.SystemClock

/**
 * Runs ML Kit from live, committed capture frames; at most one job is in flight.
 * This is observation only: it NEVER constructs an AutonomousObservation or gesture.
 * Final publication is guarded by the same FrameStore lock as STOP and clear().
 */
object OnDeviceAutomaticOcr {
    private val assembler = AutomaticOcrEvidenceAssembler()
    private const val INTERVAL_MS = 1_500L
    private var inFlight = false
    private var lastStartedAt = -INTERVAL_MS
    private var lastEpoch = -1L

    @Synchronized fun reset() {
        // The in-flight ML Kit operation may finish later; provenance will reject it.
        assembler.reset()
        OnDeviceSeatVisualDiagnostics.reset()
        OnDeviceSeatRoundVisualDiagnostics.reset()
        OnDeviceRealFrameRegions.resetSession()
        lastStartedAt = -INTERVAL_MS
        lastEpoch = -1L
    }

    @Synchronized private fun acquire(epoch: Long, now: Long): Boolean {
        if (lastEpoch != epoch) { assembler.reset(); lastEpoch = epoch; lastStartedAt = -INTERVAL_MS }
        val interval = if (OnDeviceAutonomousRuntime.screenModeActive()) 550L else INTERVAL_MS
        if (inFlight || now < lastStartedAt || now - lastStartedAt < interval) return false
        inFlight = true
        lastStartedAt = now
        return true
    }

    @Synchronized private fun finish() { inFlight = false }

    fun offer(context: Context, frame: FrameInfo,
              expectedOrigin: WindowOriginAssessment,
              rootStillMatches: () -> Boolean) {
        val ticket = OcrFrameProvenance.ticket(frame, expectedOrigin) ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - frame.capturedAtMs !in 0L..1_000L ||
            !acquire(frame.captureEpoch, now)) return
        val app = context.applicationContext
        try {
            OnDeviceTextRecognition.inspectStructured(frame.jpeg.copyOf()) { response ->
                try {
                    val finishedAt = SystemClock.elapsedRealtime()
                    val lines = response.getOrNull()?.lines.orEmpty()
                    val handNumber = RecordedPokerScreenLayout.handId(lines)
                    val fallbackProfile = if (!OnDeviceRealFrameRegions.configured() &&
                        !CaptureObservationMode.isSpectator() &&
                        LiveGamePermissionGate.permitsVirtualChipActions(ticket.sourcePackage, ticket.captureEpoch) &&
                        (OnDeviceOneWinPreSeatScanner.verifiedSeatedIn(expectedOrigin) ||
                            OnDeviceOneWinRecordedTableUi.current(finishedAt)?.let { panel ->
                                panel.sourcePackage == ticket.sourcePackage &&
                                    panel.captureEpoch == ticket.captureEpoch &&
                                    panel.windowGeneration == ticket.windowGeneration &&
                                    finishedAt - panel.latestCapturedAtMs in 0L..1_800L &&
                                    panel.reading.panel == OneWinRecordedTablePanel.HERO_TURN
                            } == true))
                        RecordedPokerScreenLayout.calibrated(frame, ticket, lines) else null
                    // All mutations and final provenance checks serialize with STOP.
                    val published = FrameStore.commitOcrIfCurrent(ticket, finishedAt, {
                        !OperatorStopStore.isStopped(app) && rootStillMatches() &&
                            OcrFrameProvenance.check(ticket, FrameStore.latest,
                                FrameStore.windowOrigin, FrameStore.captureEpoch,
                                finishedAt, false) == OcrFrameCheck.VALID_DIAGNOSTIC &&
                            finishedAt - ticket.capturedAtMs in 0L..1_500L
                    }) {
                        response.fold(onSuccess = { snapshot ->
                            val interpretation = FrameTextEvidence.parse(snapshot.lines)
                             // If flop opened before asynchronous OCR finishes, discard the hint.
                             val atCapture = frame.preflopRankHintAtCapture
                             val currentHint = FrameStore.lastPreflopRankHint
                             val samePreflop = atCapture?.allowed == true &&
                                 currentHint?.allowed == true &&
                                 atCapture.captureEpoch == ticket.captureEpoch &&
                                 currentHint.captureEpoch == ticket.captureEpoch &&
                                 currentHint.frameSequence >= atCapture.frameSequence
                             val ranks = PreflopBottomRankText.parse(snapshot.lines, samePreflop)
                             FrameStore.lastBottomRankHint =
                                 if (ranks != null && atCapture != null)
                                     atCapture.copy(bottomTextRanks=ranks) else null
                            // A stage hint must come from fresh cards in this capture epoch.
                            val cards = FrameStore.confirmedCards
                            val stageHint = if (cards != null &&
                                cards.captureEpoch == ticket.captureEpoch &&
                                cards.capturedAtMs in (ticket.capturedAtMs - 1_200L)..ticket.capturedAtMs)
                                OnDeviceStageBridge.lastAssessment else null
                            val result = assembler.inspect(ticket, interpretation,
                                stageHint, FrameStore.confirmedTurnVisual, finishedAt)
                            FrameStore.lastAutomaticOcr = result
                            if (fallbackProfile != null && !OnDeviceRealFrameRegions.configured())
                                OnDeviceRealFrameRegions.configure(fallbackProfile)
                            FrameStore.lastRealFrameRegions = OnDeviceRealFrameRegions.inspect(
                                ticket, frame.width, frame.height, finishedAt,
                                snapshot.lines, OperatorStopStore.isStopped(app))
                            FrameStore.lastActionStrip = OnDeviceActionStripDiagnostics.inspect(
                                ticket, frame.width, frame.height, finishedAt, snapshot.lines,
                                FrameStore.confirmedTurnVisual, OperatorStopStore.isStopped(app))
                            FrameStore.lastSeatVisual = OnDeviceSeatVisualDiagnostics.inspect(
                                ticket, snapshot.lines, frame.width, frame.height, finishedAt)
                            // Do not decode a full JPEG under FrameStore's
                            // STOP/commit monitor. Defer T048 pixel sampling
                            // until after this tiny atomic OCR publication.
                            FrameStore.lastSeatRound = null
                        }, onFailure = {
                            assembler.reset()
                            FrameStore.lastAutomaticOcr = null
                            FrameStore.lastSeatVisual = null
                            FrameStore.lastSeatRound = null
                            OnDeviceSeatRoundVisualDiagnostics.reset()
                            FrameStore.lastRealFrameRegions = null
                            FrameStore.lastActionStrip = null
                        })
                    }
                    if (published && response.isSuccess) {
                        val regions = FrameStore.lastRealFrameRegions?.takeIf {
                            it.frameSequence == ticket.frameSequence
                        }
                        val badges = FrameStore.lastSeatVisual?.takeIf {
                            it.frameSequence == ticket.frameSequence
                        }
                        val fused = OnDeviceSeatRoundVisualDiagnostics.inspect(
                            frame, ticket, finishedAt, regions, badges,
                            OperatorStopStore.isStopped(app))
                        val fusedAt = SystemClock.elapsedRealtime()
                        val fusedPublished = FrameStore.commitOcrIfCurrent(ticket, fusedAt, {
                            !OperatorStopStore.isStopped(app) && rootStillMatches() &&
                                OcrFrameProvenance.check(ticket, FrameStore.latest,
                                    FrameStore.windowOrigin, FrameStore.captureEpoch,
                                    fusedAt, false) == OcrFrameCheck.VALID_DIAGNOSTIC &&
                                fusedAt - ticket.capturedAtMs in 0L..1_500L
                        }) {
                            FrameStore.lastSeatRound = fused
                            val actions = FrameStore.lastActionStrip?.takeIf {
                                it.frameSequence == ticket.frameSequence &&
                                    it.status == ActionStripStatus.STABLE_DIAGNOSTIC
                            }?.stable?.map { it.action }?.toSet().orEmpty()
                            OnDeviceOneWinVisualEffects.publishTurn(ticket, fusedAt, fused,
                                FrameStore.confirmedTurnVisual, actions)
                        }
                        if (fusedPublished) {
                            OnDeviceTurnTiming.ledger.ocr(ticket.captureEpoch, ticket.frameSequence,
                                ticket.capturedAtMs, finishedAt)
                            val profile = OnDeviceRealFrameRegions.activeProfile()
                            val vacancies = if (profile != null &&
                                OnDeviceOneWinTableAutoExit.status().phase == OneWinTableExitPhase.WATCHING &&
                                OnDeviceOneWinPreSeatScanner.verifiedSeatedIn(expectedOrigin))
                                runCatching { OnDeviceOneWinTableAutoExit.vacancySeats(frame, profile) }.getOrDefault(emptySet())
                                else emptySet()
                            if (FrameStore.latest === frame && !OperatorStopStore.isStopped(app) &&
                                LiveGamePermissionGate.permitted() &&
                                OnDeviceOneWinPreSeatScanner.verifiedSeatedIn(expectedOrigin))
                                OnDeviceRoundReview.observeTable(ticket, handNumber, fused, lines)
                            else OnDeviceRoundReview.clearTable()
                            val pause = ScreenTablePause.detect(lines)
                            val resultCue = OnDeviceOneWinTableAutoExit.status().phase == OneWinTableExitPhase.WATCHING &&
                                (pause == null || pause == ScreenTablePause.BETWEEN_HANDS) &&
                                OneWinScreenRoundEndCue.positive(lines) &&
                                runCatching { OnDeviceOneWinTableAutoExit.resultPanelQuiet(frame) }.getOrDefault(false)
                            if (FrameStore.latest === frame && !OperatorStopStore.isStopped(app)) {
                                regions?.let { OnDeviceOneWinTableAutoExit.observeSeats(app, ticket, it,
                                    SystemClock.elapsedRealtime(), frame, vacancies, handNumber, resultCue) }
                            }
                            val hero = OneWinPortraitHeroSeat.inferBottomSeat(profile)
                            if (hero != null && !OperatorStopStore.isStopped(app) &&
                                LiveGamePermissionGate.permitted() &&
                                OnDeviceOneWinPreSeatScanner.verifiedSeatedIn(expectedOrigin)) {
                                val names = regions?.fields.orEmpty().filter { it.role == RealFieldRole.SEAT_NAME }
                                    .mapNotNull { field -> field.seatIndex?.let { it to field.text } }.toMap()
                                val board = frame.playerCardsAtCapture?.takeIf {
                                    it.captureEpoch == ticket.captureEpoch &&
                                        ticket.capturedAtMs - it.capturedAtMs in 0L..1_400L &&
                                        it.minimumSimilarity >= .78 && it.hole.size == 2
                                }?.community?.size
                                val visible = fused?.takeIf { it.hasCurrentMeasurements }
                                val contributions = visible?.seatContributionsMinor.orEmpty()
                                val highest = contributions.values.maxOrNull()
                                val actingSeat = regions?.fields.orEmpty().filter {
                                    it.role == RealFieldRole.SEAT_TURN &&
                                        it.text.trim().lowercase() in setOf("ход", "turn", "acting")
                                }.singleOrNull()?.seatIndex
                                val facingSeats = if (actingSeat != null) listOf(actingSeat)
                                    else if (board in listOf(3, 4, 5))
                                        visible?.seatCardBacks.orEmpty().filterValues { it }.keys
                                    else emptyList()
                                val added = if (highest == null) emptyMap() else
                                    facingSeats.mapNotNull { seat ->
                                        contributions[seat]?.takeIf { it < highest }?.let { seat to highest - it }
                                    }.toMap()
                                if (FrameStore.latest === frame)
                                    OnDeviceScreenOpponentHistory.ledger.observe(ticket, handNumber, board, hero, names,
                                        visible?.actionBadges.orEmpty(), added, vacancies)
                            } else OnDeviceScreenOpponentHistory.ledger.clear()
                            OnDeviceAuthorizedPlayerCycle.offerCapture(app, frame, ticket)
                            OnDeviceAutonomousRuntime.acceptScreenTurn(app, frame, ticket, handNumber, pause)
                        }
                        if (fusedPublished && fused != null && !OperatorStopStore.isStopped(app)) {
                            OnDeviceOneWinVisualEffects.observer.observe(
                                OnDeviceLiveActionControl.guard.pendingCommandForEffect()?.id,
                                ticket, fusedAt, fused, FrameStore.confirmedTurnVisual)?.let { effect ->
                                OnDeviceAutonomousRuntime.acceptScreenEffect(app, ticket, effect, handNumber)
                            }
                        }
                    }
                    if (!published) {
                        OnDeviceIncidentRecorder.record(app, IncidentCode.OCR_STALE,
                            IncidentSeverity.WARNING, ticket.captureEpoch, ticket.frameSequence,
                            finishedAt - ticket.capturedAtMs)
                    }
                    if (published && response.isFailure) {
                        OnDeviceIncidentRecorder.record(app, IncidentCode.OCR_ENGINE_ERROR,
                            IncidentSeverity.ERROR, ticket.captureEpoch, ticket.frameSequence)
                    }
                    if (published && PlayerOcrIncidentPolicy.conflictWorthLogging(
                            FrameStore.lastAutomaticOcr)) {
                        OnDeviceIncidentRecorder.record(app, IncidentCode.OCR_CONFLICT,
                            IncidentSeverity.WARNING, ticket.captureEpoch, ticket.frameSequence)
                    }
                    if (published && response.isSuccess &&
                        !CaptureObservationMode.isSpectator() &&
                        ticket.captureEpoch == FrameStore.captureEpoch &&
                        !OperatorStopStore.isStopped(app)) {
                        response.getOrNull()?.let { snapshot ->
                            PlayerVisionJournal.observeOcr(app,
                                FrameTextEvidence.parse(snapshot.lines), ticket.captureEpoch,
                                snapshot.lines)
                        }
                    }
                    // Source validation is complete. Only a strictly zero-chip
                    // CHECK may use the Canvas OCR+colour+cards pilot. No CALL,
                    // FOLD, BET, RAISE, inferred hand ID or remote GPT command.
                    if (published && response.isSuccess &&
                        LocalPlayerCheckPilot.isActive() &&
                        !CaptureObservationMode.isSpectator() &&
                        LiveGamePermissionGate.permitted() &&
                        !OperatorStopStore.isStopped(app) &&
                        ticket.captureEpoch == FrameStore.captureEpoch) {
                        val foreground = LiveForegroundProbe.snapshot()
                        val origin = FrameStore.windowOrigin
                        if (foreground != null && origin != null &&
                            foreground.packageName == ticket.sourcePackage &&
                            foreground.windowGeneration == ticket.windowGeneration &&
                            origin.windowGeneration == ticket.windowGeneration &&
                            LiveGamePermissionGate.packageName() == ticket.sourcePackage) {
                            // Use the card consensus snapshotted alongside
                            // THIS JPEG, not cards from an arbitrary newer raw
                            // frame after the asynchronous ML Kit callback.
                            val visualTicket = LocalPlayerCheckPilot.offerVisualOcr(
                                frame.playerCardsAtCapture,
                                FrameStore.lastAutomaticOcr, ticket.captureEpoch,
                                finishedAt, app.resources.displayMetrics.widthPixels,
                                app.resources.displayMetrics.heightPixels)
                            if (visualTicket != null)
                                LiveForegroundProbe.activeService()?.offerScopedVisualCheck(visualTicket)
                        }
                    }
                    // Bind a real capture frame to its asynchronous OCR result.
                    // Advisor input is read-only, not a game move or remote call.
                    if (published && response.isSuccess && !CaptureObservationMode.isSpectator()) {
                        synchronized(FrameStore) {
                            val current = FrameStore.latest
                            val ocr = FrameStore.lastAutomaticOcr
                            if (current === frame && ocr?.ticket == ticket &&
                                !OperatorStopStore.isStopped(app)) {
                                LivePlayerModelContextAssembler.fromFrame(
                                    frame, ocr, finishedAt, false)?.let { sample ->
                                    OnDevicePlayerContextBuffer.memory.offer(sample)
                                }
                            }
                        }
                    }
                    if (published) {
                        // Forward the read-only observation to the autonomy coordinator,
                        // but never manufacture table/hand/turn identity or action rights.
                        FrameStore.lastAutomaticOcr?.takeIf {
                            it.ticket == ticket && !it.automationReady
                        }?.let { OnDeviceAutonomousRuntime.acceptAutomaticDiagnostic(app, it) }
                    }
                } finally { finish() }
            }
        } catch (_: Exception) {
            finish()
            OnDeviceIncidentRecorder.record(app, IncidentCode.OCR_ENGINE_ERROR,
                IncidentSeverity.ERROR, ticket.captureEpoch, ticket.frameSequence)
        }
    }
}
