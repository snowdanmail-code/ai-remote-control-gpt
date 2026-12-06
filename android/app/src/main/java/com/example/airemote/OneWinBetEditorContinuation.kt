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
    private var presetAttempted = false
    private var presetCompletedAtMs: Long? = null
    internal var presetMismatch = false
        private set

    fun presetCompleted(atMs: Long) {
        if (presetAttempted && presetCompletedAtMs == null) presetCompletedAtMs = atMs
    }

    fun choosePreset(snapshot: OneWinRecordedUiSnapshot, pendingId: String?,
                     nowMs: Long, deadlineMs: Long): NormalizedTextBox? {
        if (presetAttempted || !eligible(snapshot, pendingId, nowMs, deadlineMs) ||
            minOf(deadlineMs, command.verifiedWagerDeadlineMs ?: return null) - nowMs < 1_600L)
            return null
        val wager = command.screenWager ?: return null
        val reading = snapshot.reading
        val shown = reading.proposedStakeCents ?: return null
        val expected = when (reading.wagerBasis) {
            WagerDisplayBasis.TOTAL -> wager.total
            WagerDisplayBasis.ADDITIONAL -> wager.additional
            WagerDisplayBasis.UNSPECIFIED -> wager.total.takeIf { wager.committed == 0L } ?: return null
        }
        val preset = when {
            shown > expected -> ReplayWagerPreset.MIN
            shown < expected -> ReplayWagerPreset.MAX
            else -> return null
        }
        val target = reading.presetTargets[preset] ?: return null
        if (!target.valid() || target.right > 665 || target.centerY() !in 902..995) return null
        presetAttempted = true
        return target
    }

    private fun eligible(snapshot: OneWinRecordedUiSnapshot, pendingId: String?,
                         nowMs: Long, deadlineMs: Long): Boolean {
        val turnDeadline = command.verifiedWagerDeadlineMs ?: return false
        val newerThan = if (presetAttempted) presetCompletedAtMs ?: return false else openerCompletedAtMs
        return !consumed && pendingId == command.id &&
            (command.verifiedWagerChips ?: 0L) > 0L &&
            command.action in setOf(LiveAction.BET, LiveAction.RAISE) &&
            snapshot.sourcePackage == packageName && snapshot.captureEpoch == command.captureEpoch &&
            snapshot.windowGeneration == command.expectedWindowGeneration &&
            snapshot.frameSequence > command.basedOnFrame && openerCompletedAtMs > command.createdMs &&
            snapshot.firstCapturedAtMs > newerThan &&
            snapshot.latestCapturedAtMs > snapshot.firstCapturedAtMs &&
            snapshot.confirmedAtMs in snapshot.latestCapturedAtMs..nowMs &&
            nowMs - snapshot.latestCapturedAtMs in 0L..2_000L &&
            nowMs < deadlineMs && nowMs < turnDeadline - 160L &&
            snapshot.reading.panel == OneWinRecordedTablePanel.BET_SIZE_EDITOR
    }

    fun consume(snapshot: OneWinRecordedUiSnapshot, pendingId: String?,
                nowMs: Long, deadlineMs: Long): NormalizedTextBox? {
        val amount = command.verifiedWagerChips ?: return null
        if (!eligible(snapshot, pendingId, nowMs, deadlineMs)) return null
        val reading = snapshot.reading
        val target = reading.confirmationBox ?: return null
        val shown = reading.proposedStakeCents ?: return null
        val amountMatches = command.screenWager?.matchesAmount(shown, reading.wagerBasis)
            ?: (shown == amount && !command.screenTurn)
        if (!target.valid() || target.centerX() !in 680..975 ||
            target.centerY() !in 900..969) return null
        if (!amountMatches) {
            if (presetAttempted) {
                presetMismatch = true
                consumed = true
            }
            return null
        }
        consumed = true
        return target
    }
}
