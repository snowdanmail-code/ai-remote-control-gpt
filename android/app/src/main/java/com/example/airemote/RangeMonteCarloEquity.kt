package com.example.airemote

import kotlin.random.Random

/** A weighted two-card hypothesis, never a claim about a hidden hand. */
data class WeightedHoleCombo(val first: PokerCard, val second: PokerCard, val weight: Double = 1.0) {
    init { require(first != second && weight.isFinite() && weight > 0.0 && weight <= 1e6) }
}

/** Scope of a read-only mathematical estimate; no source or action authority. */
data class RangeEquityFrameKey(val handId: String, val turnId: String,
    val captureEpoch: Long, val frameSequence: Long) {
    init { require(handId.isNotBlank() && turnId.isNotBlank() && captureEpoch > 0 && frameSequence > 0) }
}

enum class RangeEquityStop { COMPLETE, TIME_BUDGET, ATTEMPT_LIMIT, NO_LEGAL_RANGE, CLOCK_INVALID }

data class RangeEquityEstimate(val key: RangeEquityFrameKey, val seed: Int,
    val result: PokerMath.EquityResult?, val attempts: Int, val elapsedNanos: Long,
    val stop: RangeEquityStop, val opponents: Int,
    val cards: VerifiedDecisionCards? = null,
    val rangeSource: EquityRangeSource? = null,
    val rangeFingerprint: String? = null) {
    /** Only bind a computed result when the current input facts agree. */
    fun bindModelEstimate(observation: AutonomousObservation): FrameBoundEquity? {
        if (stop !in setOf(RangeEquityStop.COMPLETE, RangeEquityStop.TIME_BUDGET)) return null
        val knownCards = cards ?: return null
        val source = rangeSource ?: return null
        val fingerprint = rangeFingerprint ?: return null
        val pot = observation.potChips ?: return null
        val estimate = asDiagnosticFrameBoundEquity()?.copy(
            modelInputs = EquityModelInputs(knownCards, pot, source, fingerprint, opponents))
        return estimate?.takeIf { it.matches(observation) }
    }

    /** Local simulation is not externally attested equity. Never forge this flag. */
    fun asDiagnosticFrameBoundEquity(): FrameBoundEquity? = result?.let {
        FrameBoundEquity(key.handId, key.turnId, key.captureEpoch, key.frameSequence,
            it.potShareEquity, it.runouts, externallyVerified = false,
            exactEnumeration = false, provenance = "LOCAL_RANGE_MONTE_CARLO")
    }
}

/**
 * Offline/read-only NLHE equity against uniform unknown hands (null range)
 * or explicit weighted combinations, including multiway and split ties.
 * Draw independently from each opponent prior, reject the ENTIRE joint draw
 * on collisions. Sequentially renormalizing after earlier opponents would
 * bias the joint range. Board completion is uniform conditional on the draw.
 * A deadline is checked between deals; at most one scoring operation may
 * overrun it. Time-limited samples are not guaranteed reproducible.
 */
object RangeMonteCarloEquity {
    private val deck = (2..14).flatMap { rank -> "cdhs".map { PokerCard(rank, it) } }

    fun compute(key: RangeEquityFrameKey, hero: List<PokerCard>, board: List<PokerCard>,
                opponentRanges: List<List<WeightedHoleCombo>?>,
                samples: Int = 400, seed: Int = 11, budgetMs: Long = 120,
                clockNanos: () -> Long = System::nanoTime): RangeEquityEstimate {
        require(hero.size == 2 && board.size in setOf(0, 3, 4, 5))
        require(opponentRanges.size in 1..5 && samples in 1..10_000 && budgetMs in 1L..2_000L)
        val fixed = (hero + board).toSet()
        require(fixed.size == hero.size + board.size)
        val available = deck.filterNot { it in fixed }
        val start = clockNanos()
        val budget = budgetMs * 1_000_000L
        data class Distribution(val combos: List<WeightedHoleCombo>, val cumulative: DoubleArray)
        val ranges = opponentRanges.map { range ->
            if (range == null) null else {
                require(range.size in 1..1326 && range.map { setOf(it.first, it.second) }.distinct().size == range.size)
                val legal = range.filterNot { it.first in fixed || it.second in fixed }
                val cumulative = DoubleArray(legal.size)
                var total = 0.0
                for (i in legal.indices) {
                    total += legal[i].weight
                    cumulative[i] = total
                }
                Distribution(legal, cumulative)
            }
        }
        val rangeSource = if (opponentRanges.all { it == null })
            EquityRangeSource.UNIFORM_UNKNOWN else EquityRangeSource.EXPLICIT_WEIGHTED_HYPOTHESIS
        val rangeText = opponentRanges.joinToString("|") { range ->
            range?.map { c -> listOf(c.first.toString(), c.second.toString()).sorted()
                .joinToString(":") + ":" + c.weight.toString() }?.sorted()?.joinToString(",") ?: "uniform"
        }
        val rangeFingerprint = java.security.MessageDigest.getInstance("SHA-256")
            .digest(rangeText.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
        val cards = VerifiedDecisionCards(hero.map(PokerCard::toString), board.map(PokerCard::toString))
        var attempts = 0
        var wins = 0
        var ties = 0
        var losses = 0
        var share = 0.0
        var elapsed = 0L
        fun finish(reason: RangeEquityStop): RangeEquityEstimate {
            val n = wins + ties + losses
            return RangeEquityEstimate(key, seed, if (n == 0) null else
                PokerMath.EquityResult(wins.toDouble()/n, ties.toDouble()/n,
                    losses.toDouble()/n, share/n, n, false),
                attempts, elapsed, reason, opponentRanges.size, cards, rangeSource, rangeFingerprint)
        }
        if (ranges.any { it != null && it.combos.isEmpty() }) return finish(RangeEquityStop.NO_LEGAL_RANGE)
        val rng = Random(seed)
        fun draw(range: Distribution?): Pair<PokerCard, PokerCard> {
            if (range == null) {
                val a = rng.nextInt(available.size)
                var b = rng.nextInt(available.size - 1)
                if (b >= a) b++
                return available[a] to available[b]
            }
            val x = rng.nextDouble() * range.cumulative.last()
            var lo = 0
            var hi = range.combos.lastIndex
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (x < range.cumulative[mid]) hi = mid else lo = mid + 1
            }
            val combo = range.combos[lo]
            return combo.first to combo.second
        }
        val maxAttempts = samples * 64
        while (wins + ties + losses < samples && attempts < maxAttempts) {
            val next = clockNanos() - start
            if (next < elapsed) return finish(RangeEquityStop.CLOCK_INVALID)
            elapsed = next
            if (elapsed >= budget) return finish(RangeEquityStop.TIME_BUDGET)
            attempts++
            val used = fixed.toMutableSet()
            val opponents = ArrayList<List<PokerCard>>(ranges.size)
            var collision = false
            for (range in ranges) {
                val (a,b) = draw(range)
                if (!used.add(a) || !used.add(b)) { collision = true; break }
                opponents.add(listOf(a,b))
            }
            if (collision) continue
            val remaining = deck.filterNot { it in used }.toMutableList()
            val missing = 5 - board.size
            for (i in 0 until missing) {
                val j = rng.nextInt(i, remaining.size)
                val old = remaining[i]; remaining[i] = remaining[j]; remaining[j] = old
            }
            val community = board + remaining.take(missing)
            val ours = PokerMath.evaluate(hero + community)
            val rivals = opponents.map { PokerMath.evaluate(it + community) }
            if (rivals.any { it > ours }) losses++ else {
                val tied = rivals.count { it == ours }
                if (tied == 0) wins++ else ties++
                share += 1.0 / (tied + 1)
            }
        }
        val end = clockNanos() - start
        if (end < elapsed) return finish(RangeEquityStop.CLOCK_INVALID)
        elapsed = end
        return finish(if (wins + ties + losses == samples) RangeEquityStop.COMPLETE
            else RangeEquityStop.ATTEMPT_LIMIT)
    }
}
