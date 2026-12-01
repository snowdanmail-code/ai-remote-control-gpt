package com.example.airemote

data class OneWinRecordedUiSnapshot(
    val sourcePackage: String,
    val captureEpoch: Long,
    val windowGeneration: Long,
    val frameSequence: Long,
    val confirmedAtMs: Long,
    val reading: OneWinRecordedTableUiReading,
    val firstCapturedAtMs: Long,
    val latestCapturedAtMs: Long
)

/**
 * The right-hand BET/RAISE control in the recorded UI opens an amount editor.
 * Only an already verified command can authorize its confirmation.
 */
internal class OneWinBetEditorContinuation(
    val command: LiveCommand,
    val packageName: String,
    val displayWidth: Int,
    val displayHeight: Int,
    private val openerCompletedAtMs: Long
) {
    private var consumed = false

    fun consume(snapshot: OneWinRecordedUiSnapshot, pendingId: String?,
                nowMs: Long, deadlineMs: Long): NormalizedTextBox? {
        val amount = command.verifiedWagerChips ?: return null
        val turnDeadline = command.verifiedWagerDeadlineMs ?: return null
        val reading = snapshot.reading
        val target = reading.confirmationBox ?: return null
        val shown = reading.proposedStakeCents ?: return null
        val amountMatches = command.screenWager?.matchesAmount(shown, reading.wagerBasis)
            ?: (shown == amount && !command.screenTurn)
        if (consumed || pendingId != command.id || amount <= 0L ||
            command.action !in setOf(LiveAction.BET, LiveAction.RAISE) ||
            snapshot.sourcePackage != packageName ||
            snapshot.captureEpoch != command.captureEpoch ||
            snapshot.windowGeneration != command.expectedWindowGeneration ||
            snapshot.frameSequence <= command.basedOnFrame ||
            openerCompletedAtMs <= command.createdMs ||
            snapshot.firstCapturedAtMs <= openerCompletedAtMs ||
            snapshot.latestCapturedAtMs <= snapshot.firstCapturedAtMs ||
            snapshot.confirmedAtMs !in snapshot.latestCapturedAtMs..nowMs ||
            nowMs - snapshot.latestCapturedAtMs !in 0L..2_000L ||
            nowMs >= deadlineMs || nowMs >= turnDeadline - 160L ||
            reading.panel != OneWinRecordedTablePanel.BET_SIZE_EDITOR ||
            !amountMatches || !target.valid() ||
            target.centerX() !in 680..975 || target.centerY() !in 900..969) return null
        consumed = true
        return target
    }
}
