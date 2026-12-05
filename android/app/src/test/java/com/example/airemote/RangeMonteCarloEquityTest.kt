package com.example.airemote

import org.junit.Assert.*
import org.junit.Test

class RangeMonteCarloEquityTest {
    private val key = RangeEquityFrameKey("hand-1", "turn-2", 3, 4)
    private fun cards(raw: String) = raw.split(" ").map(PokerCard::parse)
    private fun combo(raw: String, weight: Double = 1.0): WeightedHoleCombo =
        cards(raw).let { WeightedHoleCombo(it[0], it[1], weight) }

    @Test fun seededUniformAndRangeSamplingIsReproducible() {
        val ranges = listOf(null, listOf(combo("Kc Kd", 4.0), combo("Qc Qd")))
        fun run() = RangeMonteCarloEquity.compute(key, cards("As Ah"), cards("2c 3d 7s"),
            ranges, samples = 220, seed = 19, clockNanos = { 0L })
        val first = run()
        assertEquals(RangeEquityStop.COMPLETE, first.stop)
        assertEquals(first, run())
        assertEquals(220, first.result!!.runouts)
        assertEquals(1.0, first.result.winProbability + first.result.tieProbability +
            first.result.lossProbability, 1e-9)
        val frame = first.asDiagnosticFrameBoundEquity()!!
        assertEquals(key.handId, frame.handId)
        assertEquals(key.turnId, frame.turnId)
        assertEquals(key.captureEpoch, frame.captureEpoch)
        assertEquals(key.frameSequence, frame.frameSequence)
        assertFalse(frame.externallyVerified)
    }

    @Test fun royalBoardSharesThePotAmongAllSixHands() {
        val result = RangeMonteCarloEquity.compute(key, cards("2c 3d"),
            cards("As Ks Qs Js Ts"), List(5) { null }, samples = 220,
            clockNanos = { 0L }).result!!
        assertEquals(1.0, result.tieProbability, 1e-9)
        assertEquals(1.0/6.0, result.potShareEquity, 1e-9)
    }

    @Test fun blockersAndImpossibleJointRangesNeverInventHands() {
        val hero = cards("As Ah")
        val board = cards("2c 3d 7s")
        val blocked = RangeMonteCarloEquity.compute(key, hero, board,
            listOf(listOf(combo("As Kc"))), clockNanos = { 0L })
        assertEquals(RangeEquityStop.NO_LEGAL_RANGE, blocked.stop)
        assertNull(blocked.result)
        val same = listOf(combo("Kc Kd"))
        val impossible = RangeMonteCarloEquity.compute(key, hero, board,
            listOf(same, same), samples = 5, clockNanos = { 0L })
        assertEquals(RangeEquityStop.ATTEMPT_LIMIT, impossible.stop)
        assertNull(impossible.result)
    }

    @Test fun budgetReturnsNoMadeUpResult() {
        var t = 0L
        val out = RangeMonteCarloEquity.compute(key, cards("As Ah"), emptyList(),
            listOf(null), budgetMs = 1, clockNanos = { t += 1_000_000L; t })
        assertEquals(RangeEquityStop.TIME_BUDGET, out.stop)
        assertNull(out.result)
        assertNull(out.asDiagnosticFrameBoundEquity())
    }

    @Test fun fixedWinningAndLosingRanges() {
        val board = cards("2c 3d 7s 8h 9c")
        val hero = cards("As Ah")
        val win = RangeMonteCarloEquity.compute(key, hero, board,
            listOf(listOf(combo("Kc Kd"))), samples = 10, clockNanos = { 0L }).result!!
        val loss = RangeMonteCarloEquity.compute(key, hero, board,
            listOf(listOf(combo("Tc Jc"))), samples = 10, clockNanos = { 0L }).result!!
        assertEquals(1.0, win.potShareEquity, 1e-9)
        assertEquals(0.0, loss.potShareEquity, 1e-9)
    }
}
