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
        println("OneWinBetEditorScenarios: 14 checks passed")
    }
}
