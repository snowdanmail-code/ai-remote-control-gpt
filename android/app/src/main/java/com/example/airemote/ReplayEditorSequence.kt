package com.example.airemote

/**
 * Isolated editor replay. This compares labelled observations, not hidden
 * state. It deliberately produces diagnostic events, never Android gestures.
 * A preset result is not an ALL-IN unless the exact additional amount
 * equals the independently known remaining stack.
 */
internal object ReplayEditorSequence {
    enum class Status { UNAVAILABLE, AMBIGUOUS, AMOUNT_MISMATCH, CONSISTENT }
    data class Sample(val frame: Long, val chosen: ReplayWagerPreset?,
                      val amount: Long?, val basis: WagerDisplayBasis)
    fun check(preset: ReplayWagerPreset, first: Sample, second: Sample,
              expectedAdditional: Long?, remainingStack: Long?, committed: Long?): Status {
        if (first.frame <= 0 || second.frame <= first.frame ||
            first.chosen != preset || second.chosen != preset ||
            first.amount != second.amount || first.basis != second.basis)
            return Status.AMBIGUOUS
        val amount = first.amount ?: return Status.UNAVAILABLE
        val stack = remainingStack ?: return Status.UNAVAILABLE
        val expected = expectedAdditional ?: return Status.UNAVAILABLE
        val extra = when(first.basis) {
            WagerDisplayBasis.ADDITIONAL -> amount
            WagerDisplayBasis.TOTAL -> amount - (committed ?: return Status.UNAVAILABLE)
            else -> return Status.UNAVAILABLE
        }
        if (stack <= 0 || expected <= 0 || extra !in 1..stack ||
            extra != expected || (preset == ReplayWagerPreset.ALL_IN && extra != stack))
            return Status.AMOUNT_MISMATCH
        return Status.CONSISTENT
    }
}
