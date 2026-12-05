package com.example.airemote

import android.content.Context

/**
 * Requests exactly one GPT decision for each authenticated turn identity.
 * Never infers a turn from OCR, a visible card, or an Android package name.
 * A later independently verified frame must still consume the proposal through
 * the normal action loop; the cloud callback NEVER sends a gesture.
 */
object OnDeviceVerifiedGptTurnRequests {
    private data class TurnKey(
        val tableId: String, val handId: String, val turnId: String,
        val captureEpoch: Long, val windowGeneration: Long
    )

    private var requested: TurnKey? = null
    private var equityWaitKey: TurnKey? = null
    private var equityWaitStartedAt = 0L
    @Volatile private var requestSerial = 0L
    @Volatile private var lastReason = "GPT: ожидание подтверждённого хода"
    @Volatile private var opponentStatus = "накапливаем наблюдения"

    @Synchronized fun reset() {
        requestSerial++
        requested = null
        equityWaitKey = null
        equityWaitStartedAt = 0L
        lastReason = "GPT: сеанс остановлен"
        opponentStatus = "накапливаем наблюдения"
    }

    fun status(): String = lastReason
    fun opponentStatus(): String = opponentStatus

    @Synchronized fun schedule(
        context: Context,
        observation: AutonomousObservation,
        cards: StableCardReading?
    ): Boolean {
        if (cards == null || CaptureObservationMode.isSpectator() ||
            OperatorStopStore.isStopped(context) || !ChatGptCloudBridge.planUsageAuthorized(context) ||
            !observation.tableHandIndependentlyVerified ||
            !observation.windowIndependentlyVerified) return false
        // A captured window is not the identity of a table. Bind and
        // recheck using an independently verified tableId before cloud
        // advice may reference local opponent profiles. On first binding
        // the old pre-verification sweep is purged and scanned again.
        if (!observation.screenDerived &&
            (!OnDeviceOneWinPostSeatStudy.acceptVerifiedTableIdentity(context, observation) ||
                OnDeviceOneWinPostSeatStudy.status().phase != OneWinPostSeatStudyPhase.COMPLETE)) {
            lastReason = "GPT: проверяем tableId и изучаем соперников текущего стола"
            return false
        }
        val key = TurnKey(observation.tableId, observation.handId,
            observation.turnId, observation.view.captureEpoch, observation.windowGeneration)
        if (key == requested) return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (equityWaitKey != key) {
            equityWaitKey = key
            equityWaitStartedAt = now
        }
        val hasEstimate = observation.equityEvidence?.matches(observation) == true
        val equityMode = if (observation.screenDerived) OptionalEquityRequestPolicy.decide(
            hasEstimate, observation.screenActiveOpponents, now - equityWaitStartedAt,
            observation.timerRemainingMs?.minus(now - observation.view.capturedAtMs))
            else if (hasEstimate) OptionalEquityRequestPolicy.Result.SEND_ESTIMATE
            else OptionalEquityRequestPolicy.Result.SEND_UNAVAILABLE
        if (equityMode == OptionalEquityRequestPolicy.Result.WAIT) {
            lastReason = "GPT: краткое ожидание equity"
            return false
        }
        val equityNote = if (hasEstimate) "equity=model_estimate"
            else "equity=unavailable: " + observation.screenEquityReason
        OnDeviceAnalysisReport.event(context,"equity",equityNote)
        val profiles = if (observation.screenDerived) emptyList()
            else OnDeviceOpponentAwareness.verifiedProfilesForTurn()
        // Session popup metrics are read-only and never a verified identity
        // or proof of a permitted wager.
        val sessionStats = OnDeviceOneWinPostSeatStudy.advisoryFor(observation)
        val handSeats = OnDeviceOneWinPostSeatStudy.verifiedHandSeatSummary(observation)
        val verifiedActorSeatRefs =
            OnDeviceOneWinPostSeatStudy.verifiedOpponentSeatBindings(observation)
        val observedSeatActions = FrameStore.lastSeatRound?.takeIf {
            it.frameSequence == observation.view.frameSequence &&
                it.hasCurrentMeasurements &&
                FrameStore.captureEpoch == observation.view.captureEpoch &&
                FrameStore.latest?.windowGeneration == observation.windowGeneration
        }?.actionBadges.orEmpty()
        val screenProfiles = if (observation.screenDerived)
            OnDeviceScreenOpponentHistory.ledger.summaries(
                T046TableSession(observation.foregroundPackage, observation.view.captureEpoch,
                    observation.windowGeneration), observation.view.frameSequence)
            else emptyList()
        opponentStatus = if (!observation.screenDerived) {
            "подтверждённых профилей: ${profiles.size}"
        } else if (screenProfiles.isEmpty()) {
            "накапливаем наблюдения"
        } else {
            val classified = screenProfiles.count { it.style != ScreenOpponentStyle.UNKNOWN }
            "наблюдаемых мест: ${screenProfiles.size}, с оценкой стиля: $classified"
        }
        requested = key
        val serial = ++requestSerial
        lastReason = "GPT: анализ подтверждённого хода · $equityNote"
        val started = ChatGptCloudBridge.askVerifiedTurnDecision(
            context.applicationContext, observation, cards, profiles,
            sessionStats, handSeats, verifiedActorSeatRefs,
            observedSeatActions = observedSeatActions,
            screenOpponents = screenProfiles,
            stillNeeded = { requestSerial == serial && !OperatorStopStore.isStopped(context) },
            proposalAdmission = { proposal ->
                synchronized(this) {
                    requestSerial == serial && requested == key &&
                        OnDeviceAutonomousRuntime.offerFrameBoundModelAdvice(context.applicationContext, proposal)
                }
            }
        ) { result ->
            synchronized(this) {
                if (requestSerial == serial && requested == key)
                    lastReason = if (result.accepted)
                        "GPT: кандидат сохранён; ожидается новый проверенный кадр · $equityNote"
                    else "GPT: ${result.reason} · $equityNote"
            }
        }
        // A refused start has no network request. Another verified frame can
        // try once the bridge is free or the prompt can use a fresh frame.
        if (!started) requested = null
        return started
    }
}
