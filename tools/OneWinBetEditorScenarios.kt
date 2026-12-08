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
        val min = NormalizedTextBox(40, 928, 155, 965)
        val max = NormalizedTextBox(510, 928, 650, 965)
        val presetPanel = raised.copy(reading = raised.reading.copy(proposedStakeCents = 25,
            presetTargets = mapOf(ReplayWagerPreset.MIN to min, ReplayWagerPreset.MAX to max)))
        fun presetGate() = OneWinBetEditorContinuation(screenCommand, "game.example", 1080, 2340, 2_150)
        val adjusted = presetGate()
        check(adjusted.choosePreset(presetPanel, "cmd", 4_100, 7_000) == min)
        check(adjusted.choosePreset(presetPanel, "cmd", 4_110, 7_000) == null)
        check(adjusted.consume(raised, "cmd", 4_150, 7_000) == null)
        adjusted.presetCompleted(4_175)
        val fresh = raised.copy(frameSequence = 46, firstCapturedAtMs = 4_200,
            latestCapturedAtMs = 4_850, confirmedAtMs = 4_900)
        check(adjusted.consume(fresh.copy(firstCapturedAtMs = 4_175), "cmd", 4_910, 7_000) == null)
        check(adjusted.consume(fresh, "cmd", 4_910, 7_000) == box)
        val mismatch = presetGate()
        check(mismatch.choosePreset(presetPanel.copy(reading = presetPanel.reading.copy(proposedStakeCents = 10)),
            "cmd", 4_100, 7_000) == max)
        mismatch.presetCompleted(4_175)
        check(mismatch.consume(fresh.copy(reading = raised.reading.copy(proposedStakeCents = 21)),
            "cmd", 4_910, 7_000) == null && mismatch.presetMismatch)
        check(mismatch.consume(fresh, "cmd", 4_920, 7_000) == null)
        check(presetGate().choosePreset(presetPanel, "cmd", 4_100, 5_699) == null)
        val fusion = T048SeatSignalFusion()
        fun stableFrame(seq: Long, time: Long) = T048SeatFrame(
            OcrFrameTicket(7, seq, time, "game.example", 9), 1080, 2340,
            emptyMap(), mapOf(4 to 100L), emptyMap(), emptyMap(), 12L, 0)
        check(!fusion.observe(stableFrame(45, 4_200), 4_210).hasCurrentMeasurements)
        val stable = fusion.observe(stableFrame(46, 4_700), 4_710)
        check(stable.hasCurrentMeasurements && stable.potMinor == 12L && stable.combined.isEmpty())
        check(!fusion.observe(stableFrame(46, 4_700), 4_720).hasCurrentMeasurements)
        val source = ScreenPokerTurnSource()
        val buttons = listOf(
            ActionStripCue(HeroControlLane.FOLD, ExactActionCandidate.FOLD,
                NormalizedTextBox(19, 942, 331, 990), "Фолд"),
            ActionStripCue(HeroControlLane.CHECK_CALL, ExactActionCandidate.CHECK,
                NormalizedTextBox(344, 942, 656, 990), "CHECK"))
        fun capture(seq: Long, hand: String, board: List<String> = emptyList()): AutonomousObservation? {
            val time = 6_000 + seq * 600
            val game = "game.example"
            val ticket = OcrFrameTicket(7, seq, time, game, 9)
            val cards = StableCardReading(time, 7, seq, listOf("Ah", "Ks"), board, .99)
            val frame = FrameInfo(ByteArray(0), seq, 1080, 2340, 75, 0, time, 7, game, 9, cards)
            val visual = ConfirmedTurnDisplay(TurnDisplayState.READY,
                emptySet(), time, 7, seq, false)
            val strip = ActionStripReport(ActionStripStatus.STABLE_DIAGNOSTIC, "", seq, stable = buttons)
            val regions = RegionObservationReport(RegionObservationStatus.OBSERVED, "", seq,
                listOf(RegionTextObservation(RealFieldRole.TIMER, null, "12", 12)))
            val pair = T048Reading(T048ReadingStatus.INCONCLUSIVE, seq, potMinor = 100,
                freshPair = true)
            return source.observe(ticket, time + 10, frame, visual, strip, regions, pair,
                CaptureViewport(1080, 2340, 1080, 2340, 0, 0, 1080, 2340), 4, hand)
        }
        check(capture(49, "не прочитан") == null)
        check(source.waitingReason == "номер раздачи не прочитан")
        check(capture(50, "101") == null)
        check(source.waitingReason == "ожидаем второй согласованный кадр хода")
        val first = requireNotNull(capture(51, "101"))
        check(first.handId.endsWith("-101"))
        val manualActions = listOf(
            OneWinRecordedActionLabel(OneWinRecordedAction.FOLD, box),
            OneWinRecordedActionLabel(OneWinRecordedAction.CHECK, box))
        val manualTime = first.view.capturedAtMs
        val manualPanel = OneWinRecordedUiSnapshot(first.foregroundPackage, first.view.captureEpoch,
            first.windowGeneration, first.view.frameSequence, manualTime,
            OneWinRecordedTableUiReading(OneWinRecordedTablePanel.HERO_TURN, manualActions),
            manualTime - 600L, manualTime)
        check(ManualSeatedProof.matches(first, manualPanel, 100L, manualTime + 10L))
        check(!ManualSeatedProof.matches(first, manualPanel, null, manualTime + 10L))
        check(!ManualSeatedProof.matches(first, manualPanel.copy(windowGeneration = 10L), 100L, manualTime + 10L))
        check(!ManualSeatedProof.matches(first, manualPanel, 100L, manualTime + 1_001L))
        val row = OneWinCashLobbyTable("Alpha", 4, 6, 1, 2, 20, 100, null, box, 300)
        val next = row.copy(label = "Beta")
        val retry = CashLobbyEntryRetry()
        check(!retry.record(CashLobbyEntrySubmission.SUBMITTED, row.label, 100))
        check(!retry.record(CashLobbyEntrySubmission.BLOCKED, row.label, 100))
        check(retry.record(CashLobbyEntrySubmission.NOT_DISPATCHED, row.label, 101))
        check(!retry.fresh(101) && retry.fresh(102))
        check(retry.candidates(listOf(row.copy(rowCenterY = 400), next)) == listOf(next))
        retry.reset()
        check(retry.candidates(listOf(row, next)) == listOf(row, next))
        source.settled()
        val flop = listOf("2h", "3s", "4d")
        check(capture(52, "101", flop) == null)
        check(requireNotNull(capture(53, "101", flop)).turnId != first.turnId)
        check(capture(54, "101") == null)
        check(capture(55, "101") == null)
        check(capture(56, "102") == null)
        check(requireNotNull(capture(57, "102")).handId.endsWith("-102"))
        check(capture(58, "101") == null)
        check(capture(59, "101") == null)
        println("OneWinBetEditorScenarios passed")
    }
}
