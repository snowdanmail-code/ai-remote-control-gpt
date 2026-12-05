package com.example.airemote

import java.util.concurrent.Executors

/** One bounded background computation. No gestures, network or authorization.
 * Reuse only for unchanged observed cards, hand, turn, window, and opponent set.
 * The sample is rebound to the next verified frame, not promoted to hidden-card proof.
 */
internal class ScreenRangeEquityCache {
    private data class Key(val table: String, val hand: String, val turn: String,
        val epoch: Long, val window: Long, val source: String,
        val cards: VerifiedDecisionCards, val pot: Long, val opponents: Set<Int>)
    private data class Entry(val key: Key, val result: RangeEquityEstimate?)
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "read-only-equity").apply { isDaemon = true }
    }
    private var generation = 0L
    private var busy = false
    private var cached: Entry? = null

    @Synchronized fun reset() {
        generation++
        cached = null
        // An old task still occupies the only worker until it completes.
    }

    @Synchronized fun offer(obs: AutonomousObservation, opponents: Set<Int>): FrameBoundEquity? {
        val cards = obs.independentlyMatchedCards ?: return null
        val pot = obs.potChips ?: return null
        if (opponents.size !in 1..5 || obs.screenHeroSeat in opponents || pot < 0) return null
        val key = Key(obs.tableId, obs.handId, obs.turnId, obs.view.captureEpoch,
            obs.windowGeneration, obs.foregroundPackage, cards, pot, opponents.toSet())
        val frameKey = RangeEquityFrameKey(obs.handId, obs.turnId, obs.view.captureEpoch, obs.view.frameSequence)
        cached?.takeIf { it.key == key }?.let {
            return it.result?.copy(key = frameKey)?.bindModelEstimate(obs)
        }
        if (busy) return null
        val token = generation
        busy = true
        worker.execute {
            val result = runCatching {
                RangeMonteCarloEquity.compute(frameKey, cards.hole.map(PokerCard::parse),
                    cards.board.map(PokerCard::parse), List(opponents.size) { null },
                    samples = 400, seed = key.hashCode(), budgetMs = 180L)
            }.getOrNull()
            synchronized(this) {
                if (generation == token) cached = Entry(key, result)
                busy = false
            }
        }
        return null
    }
}
