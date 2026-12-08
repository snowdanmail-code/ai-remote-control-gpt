package com.example.airemote

import java.io.InterruptedIOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Absolute monotonic deadline. Not a game decision or authority. */
internal class TurnHttpDeadline(private val endMs: Long, private val clock: () -> Long,
                                private val stillNeeded: () -> Boolean) {
    private var cancelled = false
    private var abort: (() -> Unit)? = null
    fun remainingMs(): Int {
        val now = clock()
        if (now < 0 || now >= endMs || !stillNeeded()) { cancel(); throw InterruptedIOException("TURN_REQUEST_EXPIRED") }
        synchronized(this) {
            if (cancelled) throw InterruptedIOException("TURN_REQUEST_CANCELLED")
        }
        return (endMs-now).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    fun attach(action: () -> Unit) {
        val runNow = synchronized(this) {
            if (cancelled) true else { abort = action; false }
        }
        if (runNow) runCatching(action)
        remainingMs()
    }
    fun cancel() {
        val action = synchronized(this) {
            if (cancelled) return
            cancelled = true
            abort.also { abort = null }
        }
        action?.let { runCatching(it) }
    }
    fun watch(): java.util.concurrent.ScheduledFuture<*> =
        watchdog.scheduleWithFixedDelay({ runCatching { remainingMs() } },0,50,TimeUnit.MILLISECONDS)
    companion object {
        private val watchdog = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r,"turn-http-deadline").apply { isDaemon = true }
        }
        fun end(captureAt: Long, remaining: Long?, reserve: Long = 1600): Long? {
            if (captureAt < 0 || remaining == null || reserve < 0 || remaining <= reserve ||
                remaining > 120_000 || captureAt > Long.MAX_VALUE - remaining) return null
            return minOf(captureAt + remaining - reserve,
                captureAt + ModelDecisionFrameContext.SCREEN_REPLY_MAX_AGE_MS)
        }
    }
}
