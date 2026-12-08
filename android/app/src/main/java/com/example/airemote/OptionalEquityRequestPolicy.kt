package com.example.airemote

/** Missing optional analytics must not turn into proof of a different roster.
 * No sleep or polling on the UI/OCR thread. The next frame can try again. */
internal object OptionalEquityRequestPolicy {
    const val MAX_WAIT_MS = 180L
    const val MIN_REQUEST_REMAINING_MS = 3000L
    enum class Result { SEND_ESTIMATE, SEND_UNAVAILABLE, WAIT }
    fun decide(hasEstimate: Boolean, exactOpponentCount: Int?, waitingMs: Long,
               remainingMs: Long?): Result {
        if (hasEstimate) return Result.SEND_ESTIMATE
        if (exactOpponentCount !in 1..5 || remainingMs == null ||
            remainingMs <= MIN_REQUEST_REMAINING_MS ||
            waitingMs !in 0L until MAX_WAIT_MS) return Result.SEND_UNAVAILABLE
        return Result.WAIT
    }
}
