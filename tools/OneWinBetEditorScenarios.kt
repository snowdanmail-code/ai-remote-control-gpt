package com.example.airemote

object OneWinBetEditorScenarios {
    @JvmStatic fun main(args: Array<String>) {
        val command = LiveCommand("cmd", "hand", LiveAction.BET, 7, 40,
            "before", 2_000, 1_800, 9, verifiedWagerChips = 8, verifiedWagerDeadlineMs = 8_000)
        val box = NormalizedTextBox(700, 925, 955, 969)
        val reading = OneWinRecordedTableUiReading(
            OneWinRecordedTablePanel.BET_SIZE_EDITOR, proposedStakeCents = 8, confirmationBox = box)
        val snapshot = OneWinRecordedUiSnapshot(
            "game.example", 7, 9, 43, 4_000, reading, 3_000, 3_800)
        fun gate() = OneWinBetEditorContinuation(command, "game.example", 1080, 2340, 2_150)
        fun allowed(candidate: OneWinRecordedUiSnapshot = snapshot, id: String? = "cmd",
                    now: Long = 4_100, deadline: Long = 6_000) =
            gate().consume(candidate, id, now, deadline) != null

        check(allowed())
        check(!allowed(snapshot.copy(firstCapturedAtMs = 2_130)))
        check(!allowed(snapshot.copy(captureEpoch = 8)))
        check(!allowed(snapshot.copy(windowGeneration = 10)))
        check(!allowed(snapshot.copy(sourcePackage = "other.example")))
        check(!allowed(snapshot.copy(reading = reading.copy(proposedStakeCents = 9))))
        check(!allowed(snapshot.copy(reading = reading.copy(confirmationBox = null))))
        check(!allowed(snapshot.copy(reading = reading.copy(panel = OneWinRecordedTablePanel.PREACTION))))
        check(!allowed(id = null))
        check(!allowed(id = "previous"))
        check(!allowed(now = 6_000))
        val earlyTurn = command.copy(verifiedWagerDeadlineMs = 4_200)
        check(OneWinBetEditorContinuation(earlyTurn, "game.example", 1080, 2340, 2_150)
            .consume(snapshot, "cmd", 4_100, 6_000) == null)
        val oneShot = gate()
        check(oneShot.consume(snapshot, "cmd", 4_100, 6_000) == box)
        check(oneShot.consume(snapshot, "cmd", 4_110, 6_000) == null)
        val raise = requireNotNull(ScreenWager.from("Рейз на 0.20", LiveAction.RAISE, 40, 200))
        check(raise.total == 60L && raise.additional == 20L)
        check(ScreenWager.from("Рейз до 0.60", LiveAction.RAISE, 40, 200)?.total == 60L)
        check(ScreenWager.from("Рейз 0.60", LiveAction.RAISE, 40, 200) == null)
        check(!raise.matchesAmount(20, WagerDisplayBasis.TOTAL))
        check(!raise.matchesAmount(60, WagerDisplayBasis.UNSPECIFIED))
        val screenCommand = command.copy(action = LiveAction.RAISE, verifiedWagerChips = 60,
            screenWager = raise, screenTurn = true)
        val raised = snapshot.copy(reading = reading.copy(proposedStakeCents = 20,
            wagerBasis = WagerDisplayBasis.ADDITIONAL))
        check(OneWinBetEditorContinuation(screenCommand, "game.example", 1080, 2340, 2_150)
            .consume(raised, "cmd", 4_100, 6_000) == box)
        check(ScreenTablePause.detect(listOf(PositionedOcrLine("Side pot 2", box))) == ScreenTablePause.SIDE_POTS)
        check(ScreenTablePause.detect(listOf(PositionedOcrLine("Переподключение", box))) == ScreenTablePause.RECONNECTING)
        check(LiveDispatchFreshness.verify(screenCommand.copy(verifiedWagerDeadlineMs = 2_220), 2_100,
            7, true, "game.example", "game.example", 9) == LiveDispatchCheck.TURN_EXPIRED)
        val fusion = T048SeatSignalFusion()
        fun stableFrame(seq: Long, time: Long) = T048SeatFrame(
            OcrFrameTicket(7, seq, time, "game.example", 9), 1080, 2340,
            emptyMap(), mapOf(4 to 100L), emptyMap(), emptyMap(), 12L, 0)
        check(!fusion.observe(stableFrame(45, 4_200), 4_210).hasCurrentMeasurements)
        val stable = fusion.observe(stableFrame(46, 4_700), 4_710)
        check(stable.hasCurrentMeasurements && stable.potMinor == 12L && stable.combined.isEmpty())
        check(!fusion.observe(stableFrame(46, 4_700), 4_720).hasCurrentMeasurements)
        println("OneWinBetEditorScenarios passed")
    }
}
