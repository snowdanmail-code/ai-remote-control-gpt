package com.example.airemote

object OneWinVisualActionEffectScenarios {
    @JvmStatic fun main(args: Array<String>) {
        val source = "example.virtual"
        val view = VerifiedLiveView(2, 20, 1_000, "hand", "before", true, true, true, true, setOf(LiveAction.BET))
        val tap = VerifiedTapArea(600, 1_900, 850, 2_000, 700, 1_950, 1080, 2340,
            LiveAction.BET, "BET", source, 11)
        val before = T048Reading(T048ReadingStatus.OBSERVED, 20, 100, mapOf(5 to 0))
        fun observer() = OneWinVisualEffectObserver().apply {
            submit("wager", LiveAction.BET, view, tap, 1_100, 5, before, 8)
        }
        fun ticket(seq: Long, time: Long) = OcrFrameTicket(2, seq, time, source, 11)
        fun after(seq: Long, pot: Long = 108, paid: Long = 8) =
            T048Reading(T048ReadingStatus.OBSERVED, seq, pot, mapOf(5 to paid))
        fun turn(seq: Long, time: Long, state: TurnDisplayState = TurnDisplayState.WAITING) =
            ConfirmedTurnDisplay(state, emptySet(), time, 2, seq, false)
        val o = observer()
        check(o.observe("wager", ticket(21, 1_300), 1_400, after(21), turn(21, 1_300, TurnDisplayState.BET_SIZING)) == null)
        check(o.observe("wager", ticket(22, 1_600), 1_650, after(22, 108, 6), turn(22, 1_600)) == null)
        check(o.observe("wager", ticket(23, 1_900), 1_950, after(23), turn(23, 1_900)) == null)
        check(o.observe("wager", ticket(23, 1_900), 2_000, after(23), turn(23, 1_900)) == null)
        val result = requireNotNull(o.observe("wager", ticket(24, 2_200), 2_250, after(24), turn(24, 2_200)))
        check(result.commandId == "wager" && result.action == LiveAction.BET && result.contributionChange == 8L)
        check(o.observe("wager", ticket(25, 2_500), 2_550, after(25), turn(25, 2_500)) == null)
        val wrong = observer()
        check(wrong.observe("other", ticket(21, 1_300), 1_350, after(21), turn(21, 1_300)) == null)
        check(wrong.observe("wager", ticket(22, 1_600), 1_650, after(22), turn(22, 1_600)) == null)
        println("OneWinVisualActionEffectScenarios passed")
    }
}
