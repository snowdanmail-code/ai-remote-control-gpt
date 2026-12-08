package com.example.airemote

/**
 * Interprets a seated, operator-approved screen session. The identities
 * below are local to this capture; they do not designate platform records.
 */
internal class ScreenPokerTurnSource {
    private data class Evidence(
        val ticket: OcrFrameTicket, val fingerprint: String, val seconds: Long,
        val activeOpponents: Set<Int>?
    )
    private var prior: Evidence? = null
    private val equityCache = ScreenRangeEquityCache()
    private var warmPrior: Pair<OcrFrameTicket, ScreenEquityScope>? = null
    private var lastClosed: OcrFrameTicket? = null
    private var closedFrames = 0
    private var serial = 0L
    private var currentFingerprint: String? = null
    private var lastHand: Long? = null
    private var lastBoard: List<String>? = null
    private var lastHole: List<String>? = null
    var waitingReason = "ожидаем новый кадр"
        private set

    private fun waiting(reason: String): AutonomousObservation? {
        waitingReason = reason
        return null
    }

    fun reset() {
        warmPrior = null
        equityCache.reset()
        prior = null
        lastClosed = null
        closedFrames = 0
        serial = 0
        currentFingerprint = null
        lastHand = null
        lastBoard = null
        lastHole = null
        waitingReason = "ожидаем новый кадр"
    }

    fun pause() {
        warmPrior = null
        equityCache.reset()
        prior = null
        lastClosed = null
        closedFrames = 0
    }

    fun settled() {
        warmPrior = null
        equityCache.reset()
        prior = null
        lastClosed = null
        closedFrames = 0
        currentFingerprint = null
        serial++
    }

    fun observe(
        ticket: OcrFrameTicket, now: Long, frame: FrameInfo, display: ConfirmedTurnDisplay?,
        controls: ActionStripReport?, regions: RegionObservationReport?, reading: T048Reading?,
        viewport: CaptureViewport, heroSeat: Int?, recordedHandId: String?
    ): AutonomousObservation? {
        val old = prior
        prior = null
        if (frame.seq != ticket.frameSequence || frame.capturedAtMs != ticket.capturedAtMs ||
            now - ticket.capturedAtMs !in 0L..1_000L || display == null ||
            display.captureEpoch != ticket.captureEpoch ||
            ticket.capturedAtMs - display.capturedAtMs !in 0L..500L) {
            prior = null
            warmPrior = null
            lastClosed = null
            closedFrames = 0
            return waiting("нет свежего кадра с подтверждённым индикатором хода")
        }
        // Precompute from independently repeated card/roster observations;
        // this does not mark a turn verified and has no gesture authority.
        val warm = precomputeScope(ticket,frame,reading,heroSeat,recordedHandId)
        val beforeWarm = warmPrior
        warmPrior = warm?.let { ticket to it }
        if (warm != null && beforeWarm != null && beforeWarm.second == warm &&
            beforeWarm.first.sameWindow(ticket) &&
            ticket.frameSequence > beforeWarm.first.frameSequence &&
            ticket.capturedAtMs - beforeWarm.first.capturedAtMs in 100L..2_800L)
            equityCache.warm(warm,ticket.frameSequence)
        if (display.state == TurnDisplayState.WAITING || display.state == TurnDisplayState.PREACTION) {
            prior = null
            val last = lastClosed
            if (last != null && last.sameWindow(ticket) &&
                ticket.frameSequence > last.frameSequence &&
                ticket.capturedAtMs - last.capturedAtMs in 100L..2_800L) {
                closedFrames++
            } else {
                closedFrames = 1
            }
            lastClosed = ticket
            if (closedFrames == 2 && currentFingerprint != null) {
                currentFingerprint = null
                serial++
            }
            return waiting("ожидаем ход HERO")
        }
        lastClosed = null
        closedFrames = 0
        if (display.state != TurnDisplayState.READY)
            return waiting("индикатор хода HERO не подтверждён")
        if (controls?.status != ActionStripStatus.STABLE_DIAGNOSTIC ||
            controls.frameSequence != ticket.frameSequence)
            return waiting("игровые кнопки не подтверждены на текущем кадре")
        if (regions?.status != RegionObservationStatus.OBSERVED ||
            regions.frameSequence != ticket.frameSequence)
            return waiting("области калибровки не прочитаны на текущем кадре")
        if (reading == null || !reading.hasCurrentMeasurements || reading.frameSequence != ticket.frameSequence)
            return waiting("нет согласованных измерений стола")
        val cards = frame.playerCardsAtCapture?.takeIf {
            it.captureEpoch == ticket.captureEpoch &&
                ticket.capturedAtMs - it.capturedAtMs in 0L..1_400L &&
                it.minimumSimilarity >= .78 && it.hole.size == 2 &&
                (it.hole + it.community).distinct().size == it.hole.size + it.community.size
        } ?: return waiting("карты HERO не подтверждены")
        val stage = when (cards.community.size) {
            0 -> HandStage.PREFLOP
            3 -> HandStage.FLOP
            4 -> HandStage.TURN
            5 -> HandStage.RIVER
            else -> return null
        }
        val seconds = regions.fields.singleOrNull { it.role == RealFieldRole.TIMER }
            ?.numericValue?.takeIf { it in 3L..120L } ?: return waiting("таймер хода не прочитан или осталось меньше трёх секунд")
        val pot = reading.potMinor?.takeIf { it >= 0L } ?: return waiting("банк не подтверждён")
        val taps = controls.stable.mapNotNull { cue ->
            VerifiedScreenProjection.project(cue, viewport, ticket.sourcePackage, ticket.windowGeneration)
        }.associateBy { it.exactAction }.toMutableMap()
        val check = taps[LiveAction.CHECK]
        val call = taps[LiveAction.CALL]
        if (!viewport.valid() || taps[LiveAction.FOLD] == null ||
            (check == null) == (call == null)) return waiting("нет однозначных кнопок Fold и Check/Call")
        val cost = if (check != null) 0L else VirtualChipDisplayParser
            .parseActionAmount(requireNotNull(call).recognizedLabel, LiveAction.CALL)
            ?.takeIf { it > 0L } ?: return waiting("сумма Call не прочитана")
        val stack = heroSeat?.let { reading.seatStacksMinor[it] }
        if (cost > 0L && (stack == null || cost > stack)) return waiting("стек HERO для Call не подтверждён")
        val sized = listOfNotNull(taps[LiveAction.BET], taps[LiveAction.RAISE]).singleOrNull()
        val committed = heroSeat?.let { reading.seatContributionsMinor[it] }
            ?: 0L.takeIf { stage == HandStage.PREFLOP && cost == 0L &&
                controls.stable.none { it.action == ExactActionCandidate.RAISE } }
        val wager = sized?.let { ScreenWager.from(it.recognizedLabel, it.exactAction, committed, stack) }
        val amount = wager?.total
        if (wager == null) {
            taps.remove(LiveAction.BET)
            taps.remove(LiveAction.RAISE)
        }
        val handNumber = recordedHandId?.toLongOrNull() ?: return waiting("номер раздачи не прочитан")
        val previousHand = lastHand
        val previousBoard = lastBoard
        if (previousHand != null &&
            (handNumber < previousHand ||
                handNumber > previousHand && stage != HandStage.PREFLOP ||
                handNumber == previousHand && (cards.hole != lastHole ||
                    previousBoard != null && cards.community.take(previousBoard.size) != previousBoard)))
            return waiting("номер раздачи, карты или улица противоречат предыдущему кадру")
        val dealer = regions.fields.singleOrNull {
            it.role == RealFieldRole.SEAT_DEALER && it.text.trim().uppercase() == "D"
        }?.seatIndex
        val fingerprint = "${cards.hole}:${cards.community}:$pot:$cost:$wager:$dealer:${taps.keys.sortedBy { it.name }}"
        // Require a complete, consistent six-seat card-back map. Unknown seats,
        // ambiguous fold or all-in visuals must not be guessed as opponents.
        val active = completeScreenOpponentSet(heroSeat,reading.seatCardBacks,reading.actionBadges)
        val evidence = Evidence(ticket, "$handNumber:$fingerprint", seconds, active)
        prior = evidence
        if (old == null || !old.ticket.sameWindow(ticket) || old.fingerprint != evidence.fingerprint ||
            ticket.frameSequence <= old.ticket.frameSequence ||
            ticket.capturedAtMs - old.ticket.capturedAtMs !in 100L..2_800L ||
            seconds > old.seconds) return waiting("ожидаем второй согласованный кадр хода")
        waitingReason = ""
        val table = "screen-${ticket.captureEpoch}-${ticket.windowGeneration}"
        val hand = "$table-$handNumber"
        lastHand = handNumber
        lastBoard = cards.community.toList()
        lastHole = cards.hole.toList()
        if (currentFingerprint != null && currentFingerprint != evidence.fingerprint) serial++
        currentFingerprint = evidence.fingerprint
        val view = VerifiedLiveView(ticket.captureEpoch, ticket.frameSequence, ticket.capturedAtMs,
            hand, fingerprint, true, true, true, true, taps.keys.toSet(),
            screenWager = wager, screenTurn = true)
        // One second accounts for integer countdown rounding before dispatch.
        val observation = AutonomousObservation(view, table, hand, "$table-$serial", ticket.sourcePackage,
            ticket.windowGeneration, true, true, stage, (seconds - 1L) * 1_000L,
            pot, cost, taps, selectedBetChips = amount, minVerifiedBetChips = amount,
            maxVerifiedBetChips = amount, independentlyMatchedCards = VerifiedDecisionCards(cards.hole, cards.community),
            screenDerived = true, screenHeroSeat = heroSeat, screenDealerSeat = dealer)
        val opponents = active?.takeIf { it == old.activeOpponents }
            ?: return observation.copy(screenEquityReason = "INCOMPLETE_OR_UNSTABLE_ROSTER")
        val estimate = equityCache.offer(observation, opponents)
        return observation.copy(equityEvidence = estimate,
            screenActiveOpponents = opponents.size,
            screenEquityReason = if (estimate != null) "MODEL_ESTIMATE" else "ESTIMATE_PENDING_OR_UNAVAILABLE")
    }

    private fun precomputeScope(ticket: OcrFrameTicket, frame: FrameInfo,
        reading: T048Reading?, hero: Int?, handText: String?): ScreenEquityScope? {
        val measured = reading?.takeIf { it.hasCurrentMeasurements &&
            it.frameSequence == ticket.frameSequence } ?: return null
        val seats = completeScreenOpponentSet(hero,measured.seatCardBacks,measured.actionBadges) ?: return null
        val hand = handText?.toLongOrNull() ?: return null
        val cards = frame.playerCardsAtCapture?.takeIf {
            it.captureEpoch == ticket.captureEpoch &&
                ticket.capturedAtMs - it.capturedAtMs in 0L..1_400L &&
                it.minimumSimilarity >= .78 && it.hole.size == 2 &&
                it.community.size in setOf(0,3,4,5) &&
                (it.hole+it.community).distinct().size == it.hole.size+it.community.size
        } ?: return null
        val table = "screen-${ticket.captureEpoch}-${ticket.windowGeneration}"
        return ScreenEquityScope(table,"$table-$hand",ticket.captureEpoch,
            ticket.windowGeneration,ticket.sourcePackage,VerifiedDecisionCards(cards.hole.toList(),
                cards.community.toList()),requireNotNull(hero),seats)
    }

    private fun OcrFrameTicket.sameWindow(other: OcrFrameTicket): Boolean =
        sourcePackage == other.sourcePackage && captureEpoch == other.captureEpoch &&
            windowGeneration == other.windowGeneration
}
