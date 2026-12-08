package com.example.airemote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SnowdenTrainingRunTest {
    @Test fun tenThousandSyntheticHandsRevealCardsAndSettleOnce() {
        repeat(10_000) { seed ->
            val hand = SnowdenTrainingHand(seed)
            for (street in SnowdenTrainingHand.Street.entries) {
                assertEquals(street, hand.street)
                assertEquals(street.cardCount, hand.board.size)
                val allowed = hand.actions
                val action = when {
                    seed % 3 == 0 -> if (hand.call == 0) LiveAction.BET else LiveAction.RAISE
                    hand.call == 0 -> LiveAction.CHECK
                    else -> LiveAction.CALL
                }
                val potBefore = hand.pot
                val toCall = hand.call
                val id = SnowdenTrainingRun.start()
                val prompt = hand.prompt(id)
                assertTrue(prompt.length <= 1600)
                val data = JSONObject(prompt.substring(prompt.indexOf('{')))
                assertEquals(street.cardCount, data.getJSONArray("board").length())
                assertFalse(data.has("opponent"))
                val reply = """{"id":"$id","action":"${action.name}"}"""
                assertEquals(action, SnowdenTrainingRun.consume(id, reply, 2_500L, allowed))
                val step = checkNotNull(hand.apply(action))
                assertEquals(street, step.street)
                val opponentMatch = if (action in setOf(LiveAction.BET, LiveAction.RAISE)) street.bet else 0
                assertEquals(toCall + opponentMatch, step.committed)
                assertEquals(potBefore + step.committed + opponentMatch +
                    if (street == SnowdenTrainingHand.Street.RIVER) 0 else hand.call, hand.pot)
                assertNull(SnowdenTrainingRun.consume(id, reply, 2_501L, allowed))
            }
            assertEquals(9, (hand.hero + hand.board + hand.opponent).toSet().size)
            val result = checkNotNull(hand.result)
            assertTrue(result.showdown)
            assertEquals(0, hand.pot % 2)
            assertTrue(result.change in setOf(-hand.pot / 2, 0, hand.pot / 2))
            assertNull(hand.apply(LiveAction.CALL))
            assertEquals(result, hand.result)
        }
    }

    @Test fun foldKeepsUnrevealedCardsAndOnlyChargesAlreadyCommittedChips() {
        val hand = (0..100).asSequence().map(::SnowdenTrainingHand).first { it.call > 0 }
        assertNotNull(hand.apply(LiveAction.FOLD))
        assertEquals(SnowdenTrainingHand.Result(-10, false), hand.result)
        assertTrue(hand.board.isEmpty())
        assertNull(hand.apply(LiveAction.FOLD))
    }

    @Test fun stopDeadlineAndMismatchedActionsRejectTheReply() {
        val allowed = setOf(LiveAction.CALL, LiveAction.FOLD)
        val stopped = SnowdenTrainingRun.start()
        SnowdenTrainingRun.cancel()
        assertNull(SnowdenTrainingRun.consume(stopped, """{"id":"$stopped","action":"CALL"}""", 12L, allowed))
        val expired = SnowdenTrainingRun.start()
        assertNull(SnowdenTrainingRun.consume(expired, """{"id":"$expired","action":"CALL"}""", 45_001L, allowed))
        val invalid = SnowdenTrainingRun.start()
        assertNull(SnowdenTrainingRun.consume(invalid, """{"id":"$invalid","action":"RAISE"}""", 12L, allowed))
        val newTurn = SnowdenTrainingRun.start()
        assertNull(SnowdenTrainingRun.consume(invalid, """{"id":"$invalid","action":"CALL"}""", 12L, allowed))
        assertEquals(LiveAction.FOLD,
            SnowdenTrainingRun.consume(newTurn, """{"id":"$newTurn","action":"FOLD"}""", 12L, allowed))
    }
}
