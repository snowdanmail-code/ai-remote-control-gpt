package com.example.airemote

/** Read-only process-local measurements. Missing stages remain UNKNOWN. */
enum class TurnTimingStage { CAPTURE, OCR, VERIFIED, REQUEST, FIRST_BYTE, RESPONSE, DISPATCH, EFFECT }

data class TurnTimingKey(val epoch: Long, val window: Long, val hand: String, val turn: String)
private data class TimingFrameKey(val epoch: Long, val frame: Long)
data class TurnTimingSnapshot(val key: TurnTimingKey, val times: Map<TurnTimingStage, Long>) {
    fun milliseconds(from: TurnTimingStage, to: TurnTimingStage): Long? {
        val a = times[from] ?: return null
        val b = times[to] ?: return null
        return (b-a).takeIf { it >= 0 }
    }
}

class TurnTimingLedger {
    private val frames = LinkedHashMap<TimingFrameKey, TurnTimingKey>()
    private val ocrTimes = LinkedHashMap<TimingFrameKey, Pair<Long, Long>>()
    private val records = LinkedHashMap<TurnTimingKey, MutableMap<TurnTimingStage, Long>>()
    private var latest: TurnTimingKey? = null

    private fun <K,V> trim(map: LinkedHashMap<K,V>, limit: Int) {
        while (map.size > limit) map.remove(map.keys.first())
    }

    @Synchronized fun ocr(epoch: Long, frame: Long, capture: Long, finished: Long) {
        if (frame <= 0 || capture < 0 || finished < capture) return
        ocrTimes[TimingFrameKey(epoch,frame)] = capture to finished
        trim(ocrTimes, 64)
    }

    @Synchronized fun verified(key: TurnTimingKey, frame: Long, capture: Long, at: Long) {
        if (frame <= 0 || capture < 0 || at < capture || key.hand.isBlank() || key.turn.isBlank()) return
        val fk = TimingFrameKey(key.epoch,frame)
        frames[fk] = key
        trim(frames, 64)
        val record = records.getOrPut(key) { linkedMapOf() }
        record.putIfAbsent(TurnTimingStage.CAPTURE, capture)
        ocrTimes[fk]?.takeIf { it.first == capture && it.second <= at }?.let {
            if (record[TurnTimingStage.CAPTURE] == capture) record.putIfAbsent(TurnTimingStage.OCR,it.second)
        }
        record.putIfAbsent(TurnTimingStage.VERIFIED,at)
        trim(records, 16)
        latest = key
    }

    @Synchronized fun mark(key: TurnTimingKey, stage: TurnTimingStage, at: Long) {
        if (stage.ordinal <= TurnTimingStage.VERIFIED.ordinal) return
        val record = records[key] ?: return
        if (at < (record[TurnTimingStage.VERIFIED] ?: return)) return
        val previous = record.filterKeys { it.ordinal < stage.ordinal }.values.maxOrNull() ?: return
        if (at < previous) return
        // A late model reply after fallback dispatch is still a reply, but not
        // a predecessor of that dispatch. The derived interval remains UNKNOWN.
        record.putIfAbsent(stage,at)
    }

    @Synchronized fun dispatch(epoch: Long, frame: Long, at: Long) {
        val key = frames[TimingFrameKey(epoch,frame)] ?: return
        mark(key,TurnTimingStage.DISPATCH,at)
    }

    @Synchronized fun snapshot(): TurnTimingSnapshot? =
        latest?.let { key -> records[key]?.let { TurnTimingSnapshot(key,it.toMap()) } }

    @Synchronized fun reset() {
        frames.clear(); ocrTimes.clear(); records.clear(); latest = null
    }
}

object OnDeviceTurnTiming {
    val ledger = TurnTimingLedger()
    fun key(obs: AutonomousObservation) = TurnTimingKey(obs.view.captureEpoch,
        obs.windowGeneration, obs.handId, obs.turnId)
    fun verified(obs: AutonomousObservation, at: Long) =
        ledger.verified(key(obs), obs.view.frameSequence, obs.view.capturedAtMs, at)
    fun summary(): String {
        val s = ledger.snapshot() ?: return "UNKNOWN"
        return TurnTimingStage.entries.zipWithNext().joinToString(" · ") { (a,b) ->
            a.name.lowercase() + "→" + b.name.lowercase() + "=" +
                (s.milliseconds(a,b)?.let { "${it}мс" } ?: "UNKNOWN")
        }
    }
}
