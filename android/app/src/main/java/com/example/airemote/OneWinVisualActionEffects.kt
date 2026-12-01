package com.example.airemote

/** Locally observed evidence. This record cannot create a game command or authorize another tap. */
internal data class OneWinVisualEffect(
    val commandId: String,
    val action: LiveAction,
    val frameSequence: Long,
    val contributionChange: Long,
    val potChange: Long
)

internal class OneWinVisualEffectObserver {
    private data class Before(
        val commandId: String,
        val action: LiveAction,
        val captureEpoch: Long,
        val window: Long,
        val packageName: String,
        val sentAtMs: Long,
        val frameSequence: Long,
        val seat: Int,
        val contribution: Long?,
        val stack: Long?,
        val pot: Long,
        val expectedIncrease: Long?,
        val previousBadge: SeatCueAction?
    )

    private var before: Before? = null
    private var previous: Pair<OcrFrameTicket, OneWinVisualEffect>? = null
    private var latest: OneWinVisualEffect? = null
    private var confirmedFrame: OcrFrameTicket? = null

    @Synchronized fun clear() {
        before = null
        previous = null
        latest = null
        confirmedFrame = null
    }

    @Synchronized fun submit(
        id: String, action: LiveAction, view: VerifiedLiveView, tap: VerifiedTapArea,
        sentAtMs: Long, heroSeat: Int?, reading: T048Reading?, amount: Long?
    ) {
        clear()
        if (heroSeat == null || reading == null || view.frameSequence != reading.frameSequence ||
            reading.status != T048ReadingStatus.OBSERVED) return
        val pot = reading.potMinor ?: return
        val contribution = reading.seatContributionsMinor[heroSeat]?.takeIf { it >= 0 }
        val stack = reading.seatStacksMinor[heroSeat]?.takeIf { it >= 0 }
        if (pot < 0 || (contribution == null && stack == null) || sentAtMs < view.capturedAtMs) return
        if (action in setOf(LiveAction.CALL, LiveAction.BET, LiveAction.RAISE) &&
            (amount == null || amount <= 0)) return
        before = Before(id, action, view.captureEpoch, tap.windowGeneration, tap.foregroundPackage,
            sentAtMs, view.frameSequence, heroSeat, contribution, stack, pot, amount,
            reading.actionBadges[heroSeat])
    }

    @Synchronized fun observe(
        pendingId: String?, ticket: OcrFrameTicket, nowMs: Long,
        reading: T048Reading, turn: ConfirmedTurnDisplay?
    ): OneWinVisualEffect? {
        val seed = before ?: return null
        if (pendingId != seed.commandId || ticket.captureEpoch != seed.captureEpoch ||
            ticket.windowGeneration != seed.window || ticket.sourcePackage != seed.packageName) {
            before = null
            previous = null
            return null
        }
        if (ticket.frameSequence <= seed.frameSequence || ticket.frameSequence != reading.frameSequence ||
            ticket.capturedAtMs <= seed.sentAtMs || nowMs - ticket.capturedAtMs !in 0L..1_500L ||
            turn == null || turn.state !in setOf(TurnDisplayState.WAITING, TurnDisplayState.PREACTION) ||
            turn.captureEpoch != seed.captureEpoch || turn.capturedAtMs <= seed.sentAtMs ||
            ticket.capturedAtMs - turn.capturedAtMs !in 0L..500L ||
            reading.status != T048ReadingStatus.OBSERVED) return null

        val pot = reading.potMinor ?: return null
        val contribution = reading.seatContributionsMinor[seed.seat]?.takeIf { it >= 0 }
        val stack = reading.seatStacksMinor[seed.seat]?.takeIf { it >= 0 }
        val contributionDelta = if (contribution != null && seed.contribution != null)
            contribution - seed.contribution else null
        val stackDelta = if (stack != null && seed.stack != null) seed.stack - stack else null
        // When the table hides an empty contribution, use the measured
        // change in the player's stack. Missing text is never a zero.
        if (contributionDelta != null && stackDelta != null && contributionDelta != stackDelta) {
            previous = null
            return null
        }
        val delta = stackDelta ?: contributionDelta ?: return null
        val potDelta = pot - seed.pot
        val badge = reading.actionBadges[seed.seat]
        val matches = when (seed.action) {
            LiveAction.FOLD -> delta == 0L && badge == SeatCueAction.FOLD &&
                seed.previousBadge != badge && reading.seatCardBacks[seed.seat] == false
            LiveAction.CHECK -> delta == 0L && badge == SeatCueAction.CHECK &&
                seed.previousBadge != badge
            LiveAction.CALL, LiveAction.BET, LiveAction.RAISE ->
                delta > 0L && delta == seed.expectedIncrease && potDelta >= delta
        }
        if (!matches || potDelta < 0L) {
            previous = null
            return null
        }
        val result = OneWinVisualEffect(seed.commandId, seed.action, ticket.frameSequence, delta, potDelta)
        val earlier = previous
        if (earlier != null && (earlier.first.frameSequence >= ticket.frameSequence ||
                earlier.first.capturedAtMs >= ticket.capturedAtMs)) return null
        previous = ticket to result
        if (earlier == null || ticket.capturedAtMs - earlier.first.capturedAtMs > 2_200L ||
            earlier.second.contributionChange != delta || earlier.second.potChange != potDelta) return null
        latest = result
        confirmedFrame = ticket
        before = null
        previous = null
        return result
    }

    @Synchronized fun consume(
        command: LiveCommand, frame: OcrFrameTicket, view: VerifiedLiveView, nowMs: Long
    ): Boolean {
        val evidence = latest ?: return false
        if (confirmedFrame != frame || command.id != evidence.commandId ||
            command.action != evidence.action || command.captureEpoch != frame.captureEpoch ||
            frame.frameSequence != view.frameSequence || frame.capturedAtMs != view.capturedAtMs ||
            frame.capturedAtMs <= command.createdMs ||
            nowMs - frame.capturedAtMs !in 0L..1_200L) return false
        confirmedFrame = null
        return true
    }

    @Synchronized fun status(): String = latest?.let {
        "На экране обнаружен результат ${it.action.name}"
    } ?: "Нет подтверждённого экранного результата"
}

internal data class OneWinScreenTurn(
    val frame: OcrFrameTicket,
    val actions: Set<ExactActionCandidate>,
    val potMinor: Long
)

internal object OnDeviceOneWinVisualEffects {
    private const val MAX_SCREEN_AGE_MS = 1_500L
    val observer = OneWinVisualEffectObserver()
    @Volatile private var visibleTurn: OneWinScreenTurn? = null

    fun publishTurn(
        ticket: OcrFrameTicket, nowMs: Long, reading: T048Reading?,
        display: ConfirmedTurnDisplay?, actions: Set<ExactActionCandidate>
    ) {
        val pot = reading?.potMinor
        visibleTurn = if (reading?.status == T048ReadingStatus.OBSERVED &&
            reading.frameSequence == ticket.frameSequence && pot != null && pot >= 0L &&
            nowMs - ticket.capturedAtMs in 0L..MAX_SCREEN_AGE_MS &&
            display?.state == TurnDisplayState.READY &&
            display.captureEpoch == ticket.captureEpoch &&
            ticket.capturedAtMs - display.capturedAtMs in 0L..500L &&
            actions.isNotEmpty() && ExactActionCandidate.CONFIRM !in actions
        ) OneWinScreenTurn(ticket, actions, pot) else null
    }

    fun currentTurn(epoch: Long, window: Long?, sourcePackage: String?, nowMs: Long): OneWinScreenTurn? =
        visibleTurn?.takeIf { turn ->
            turn.frame.captureEpoch == epoch && turn.frame.windowGeneration == window &&
                turn.frame.sourcePackage == sourcePackage &&
                nowMs - turn.frame.capturedAtMs in 0L..MAX_SCREEN_AGE_MS
        }
}
