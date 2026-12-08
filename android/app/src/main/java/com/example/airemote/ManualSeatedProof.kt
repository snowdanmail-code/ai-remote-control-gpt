package com.example.airemote

/** Additional seat evidence, not gesture authorization. The observation
 * comes from ScreenPokerTurnSource's two-frame comparison. The separate
 * recorded-panel parser must also have confirmed the visible HERO controls.
 */
internal object ManualSeatedProof {
    fun matches(obs: AutonomousObservation, panel: OneWinRecordedUiSnapshot?,
                stack: Long?, nowMs: Long): Boolean {
        val view = obs.view
        val cards = obs.independentlyMatchedCards ?: return false
        val hero = obs.screenHeroSeat ?: return false
        if (!obs.screenDerived || !obs.tableHandIndependentlyVerified ||
            !obs.windowIndependentlyVerified || !view.foregroundVerified ||
            !view.stageVerified || !view.turnVerified || !view.exactLabelsVerified ||
            view.handKey != obs.handId || obs.handId.isBlank() || obs.turnId.isBlank() ||
            hero !in 0..9 || stack == null || stack <= 0 ||
            cards.hole.size != 2 || cards.board.size !in setOf(0,3,4,5) ||
            (cards.hole+cards.board).distinct().size != cards.hole.size+cards.board.size ||
            nowMs-view.capturedAtMs !in 0L..1000L ||
            LiveAction.FOLD !in view.legalActions ||
            (LiveAction.CHECK in view.legalActions) == (LiveAction.CALL in view.legalActions))
            return false
        val ui = panel ?: return false
        if (ui.sourcePackage != obs.foregroundPackage || ui.captureEpoch != view.captureEpoch ||
            ui.windowGeneration != obs.windowGeneration ||
            ui.firstCapturedAtMs >= ui.latestCapturedAtMs ||
            ui.latestCapturedAtMs > ui.confirmedAtMs ||
            ui.confirmedAtMs > nowMs ||
            nowMs-ui.latestCapturedAtMs !in 0L..1800L ||
            ui.reading.panel != OneWinRecordedTablePanel.HERO_TURN) return false
        val actions = ui.reading.actions.map { it.action }.toSet()
        return OneWinRecordedAction.FOLD in actions &&
            ((OneWinRecordedAction.CHECK in actions && LiveAction.CHECK in view.legalActions) ||
             (OneWinRecordedAction.CALL in actions && LiveAction.CALL in view.legalActions))
    }
}
