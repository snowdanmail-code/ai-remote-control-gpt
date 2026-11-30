package com.example.airemote

import org.junit.Assert.*
import org.junit.Test

class SnowdenTrainingRunTest {
    @Test fun tenThousandSyntheticRiverSpotsStayWithinTheTrainingContract() {
        repeat(10_000) { seed ->
            val hand = SnowdenTrainingHand(seed)
            val id = SnowdenTrainingRun.start()
            assertEquals(9, (hand.hero + hand.board + hand.opponent).toSet().size)
            val reply = """{"id":"$id","action":"CALL"}"""
            assertEquals(LiveAction.CALL, SnowdenTrainingRun.consume(id, reply, 2_500L))
            assertTrue(hand.resolve(LiveAction.CALL) in -hand.call..hand.pot)
            assertNull(SnowdenTrainingRun.consume(id, reply, 2_501L))
        }
    }

    @Test fun stopDeadlineAndMismatchedActionsRejectTheReply() {
        val stopped = SnowdenTrainingRun.start()
        SnowdenTrainingRun.cancel()
        assertNull(SnowdenTrainingRun.consume(stopped, """{"id":"$stopped","action":"CALL"}""", 12L))
        val expired = SnowdenTrainingRun.start()
        assertNull(SnowdenTrainingRun.consume(expired, """{"id":"$expired","action":"CALL"}""", 45_001L))
        val invalid = SnowdenTrainingRun.start()
        assertNull(SnowdenTrainingRun.consume(invalid, """{"id":"$invalid","action":"RAISE"}""", 12L))
        val newTurn = SnowdenTrainingRun.start()
        assertNull(SnowdenTrainingRun.consume(invalid, """{"id":"$invalid","action":"CALL"}""", 12L))
        assertEquals(LiveAction.FOLD,
            SnowdenTrainingRun.consume(newTurn, """{"id":"$newTurn","action":"FOLD"}""", 12L))
    }
}
