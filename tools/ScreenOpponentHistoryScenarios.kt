package com.example.airemote

object ScreenOpponentHistoryScenarios {
    @JvmStatic fun main(args: Array<String>) {
        val history = ScreenOpponentHistory()
        var frame = 0L
        val key = T046TableSession("example.virtual", 3, 7)
        fun observe(hand: Int, board: Int = 0, name: String = "PlayerRed",
                    action: SeatCueAction = SeatCueAction.RAISE, window: Long = 7,
                    duplicate: Boolean = false) {
            frame++
            val names = if (duplicate) mapOf(1 to name, 2 to name) else mapOf(1 to name, 4 to "Hero")
            history.observe(OcrFrameTicket(3, frame, frame * 600, key.expectedPackage, window),
                hand.toString(), board, 4, names, mapOf(1 to action, 4 to SeatCueAction.CALL))
        }
        observe(1)
        observe(1)
        check(history.summaries(key, frame).isEmpty())
        repeat(5) { observe(1) }
        val first = history.summaries(key, frame).single()
        check(first.samples == 1 && first.style == ScreenOpponentStyle.UNKNOWN)
        check(history.summaries(key, frame - 1).isEmpty())
        for (hand in 2..6) {
            for (board in listOf(0, 3, 4)) repeat(2) { observe(hand, board) }
        }
        val accumulated = history.summaries(key, frame).single()
        check(accumulated.observedHands == 6 && accumulated.samples == 16)
        check(accumulated.preflopRaises == 6 && accumulated.style == ScreenOpponentStyle.AGGRESSIVE)
        observe(6, duplicate = true)
        check(history.summaries(key, frame).isEmpty())
        observe(7, name = "PlayerBlue", action = SeatCueAction.CALL)
        check(history.summaries(key, frame).isEmpty())
        repeat(2) { observe(7, name = "PlayerBlue", action = SeatCueAction.CALL) }
        val newOccupant = history.summaries(key, frame).single()
        check(newOccupant.observedHands == 1 && newOccupant.calls == 1 && newOccupant.raises == 0)
        observe(7, window = 8)
        check(history.summaries(key, frame).isEmpty())
        check(history.summaries(key.copy(windowGeneration = 8), frame).isEmpty())
        val contextHistory = ScreenOpponentHistory()
        repeat(6) { sample ->
            val visible = if (sample >= 4) mapOf(1 to SeatCueAction.FOLD) else emptyMap()
            val facing = if (sample in 1..3) mapOf(1 to 20L) else emptyMap()
            val id = sample + 1L
            contextHistory.observe(OcrFrameTicket(3, id, id * 600, key.expectedPackage, 7),
                "hand-price", 3, 4, mapOf(1 to "PlayerBlue"), visible, facing)
        }
        val priced = contextHistory.summaries(key, 6).single()
        check(priced.facedBet == 1 && priced.foldedFacingBet == 1 && priced.calledFacingBet == 0)
        check(priced.streetSamples == listOf(0, 1, 0, 0))
        fun missingNameFrame(hand: String, name: String?, time: Long, sequence: Long,
                             action: SeatCueAction?) {
            contextHistory.observe(OcrFrameTicket(3, sequence, time, key.expectedPackage, 7),
                hand, 3, 4, name?.let { mapOf(1 to it) }.orEmpty(),
                action?.let { mapOf(1 to it) }.orEmpty())
        }
        // The name is hidden by a new badge on the decision frame.
        missingNameFrame("hand-price", null, 4_200, 7, SeatCueAction.CALL)
        missingNameFrame("hand-price", null, 4_800, 8, SeatCueAction.CALL)
        check(contextHistory.summaries(key, 8).single().calls == 0)
        missingNameFrame("hand-price", null, 5_401, 9, null)
        check(contextHistory.summaries(key, 9).isEmpty())
        missingNameFrame("hand-price", "PlayerBlue", 6_000, 10, null)
        missingNameFrame("hand-price", "PlayerBlue", 6_600, 11, null)
        check(contextHistory.summaries(key, 11).single().folds == 1)
        missingNameFrame("next-hand", null, 7_200, 12, null)
        check(contextHistory.summaries(key, 12).isEmpty())

        println("ScreenOpponentHistoryScenarios passed")
    }
}
