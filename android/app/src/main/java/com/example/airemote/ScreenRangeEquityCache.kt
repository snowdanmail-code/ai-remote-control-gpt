package com.example.airemote

import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** A full visual roster is required; absence of a measurement is not a fold. */
internal fun completeScreenOpponentSet(hero: Int?, backs: Map<Int, Boolean>,
                                       badges: Map<Int, SeatCueAction>): Set<Int>? {
    if (hero == null || hero !in 0..9) return null
    val others = backs.filterKeys { it != hero }
    if (others.size != 5 || others.keys.any { it !in 0..9 } ||
        badges.any { (seat, action) ->
            seat != hero && ((action == SeatCueAction.FOLD && others[seat] == true) ||
                action == SeatCueAction.ALL_IN)
        }) return null
    return others.filterValues { it }.keys.toSet().takeIf { it.isNotEmpty() }
}

/** Pure mathematical scope; the pot and current action number are bound only
 * when a new verified observation consumes the estimate. */
internal data class ScreenEquityScope(val table: String, val hand: String,
    val epoch: Long, val window: Long, val source: String,
    val cards: VerifiedDecisionCards, val hero: Int, val opponents: Set<Int>)

/** Single bounded worker, no gestures/network/authorization. */
internal class ScreenRangeEquityCache(
    private val worker: Executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "read-only-equity").apply { isDaemon = true }
    },
    private val compute: (ScreenEquityScope, RangeEquityFrameKey) -> RangeEquityEstimate = { scope, frame ->
        RangeMonteCarloEquity.compute(frame, scope.cards.hole.map(PokerCard::parse),
            scope.cards.board.map(PokerCard::parse), List(scope.opponents.size) { null },
            samples = 400, seed = scope.hashCode(), budgetMs = 180L)
    }
) {
    private data class Entry(val scope: ScreenEquityScope, val result: RangeEquityEstimate?)
    private var generation = 0L
    private var busy = false
    private var wanted: ScreenEquityScope? = null
    private var cached: Entry? = null

    @Synchronized fun reset() {
        generation++
        wanted = null
        cached = null
    }

    private fun valid(scope: ScreenEquityScope): Boolean = try {
        val hole = scope.cards.hole.map(PokerCard::parse)
        val board = scope.cards.board.map(PokerCard::parse)
        scope.epoch > 0 && scope.window >= 0 && scope.table.isNotBlank() &&
            scope.hand.isNotBlank() && scope.source.isNotBlank() &&
            hole.size == 2 && board.size in setOf(0,3,4,5) &&
            (hole+board).distinct().size == hole.size+board.size &&
            scope.hero in 0..9 && scope.opponents.size in 1..5 &&
            scope.hero !in scope.opponents && scope.opponents.all { it in 0..9 }
    } catch (_: IllegalArgumentException) { false }

    @Synchronized fun warm(scope: ScreenEquityScope, frame: Long) {
        if (frame <= 0 || !valid(scope)) { reset(); return }
        if (wanted != scope) {
            generation++
            wanted = scope
            cached = null
        }
        if (cached?.scope == scope || busy) return
        val token = generation
        busy = true
        val frameKey = RangeEquityFrameKey(scope.hand,"precompute",scope.epoch,frame)
        try {
            worker.execute {
                val result = runCatching { compute(scope,frameKey) }.getOrNull()
                synchronized(this) {
                    if (generation == token && wanted == scope) cached = Entry(scope,result)
                    busy = false
                }
            }
        } catch (_: RuntimeException) { busy = false }
    }

    @Synchronized fun offer(obs: AutonomousObservation, opponents: Set<Int>): FrameBoundEquity? {
        val cards = obs.independentlyMatchedCards ?: return null
        val hero = obs.screenHeroSeat ?: return null
        val pot = obs.potChips ?: return null
        if (pot < 0 || !obs.tableHandIndependentlyVerified || !obs.windowIndependentlyVerified)
            return null
        val scope = ScreenEquityScope(obs.tableId,obs.handId,obs.view.captureEpoch,
            obs.windowGeneration,obs.foregroundPackage,cards,hero,opponents.toSet())
        warm(scope,obs.view.frameSequence)
        val frameKey = RangeEquityFrameKey(obs.handId,obs.turnId,obs.view.captureEpoch,obs.view.frameSequence)
        return cached?.takeIf { it.scope == scope }?.result
            ?.copy(key=frameKey)?.bindModelEstimate(obs)
    }
}
