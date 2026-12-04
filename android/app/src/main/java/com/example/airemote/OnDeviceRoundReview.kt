package com.example.airemote

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Separate local diagnostics: never passed to gesture/decision authority. */
internal object OnDeviceRoundReview {
    private val history = ScreenHistoryLedger()
    private var lastSession: T046TableSession? = null
    private var lastHand: String? = null
    private var previous: OcrFrameTicket? = null
    private var previousAllIn = emptySet<Int>()
    private val allIn = mutableSetOf<Int>()
    private var pots: ScreenPotAmounts? = null
    private const val PREFS = "screen_history_review_v1"

    @Synchronized fun observeTable(ticket: OcrFrameTicket, hand: String?, reading: T048Reading?,
                                   lines: List<PositionedOcrLine>) {
        val key = T046TableSession(ticket.sourcePackage, ticket.captureEpoch, ticket.windowGeneration)
        if (!key.valid() || hand.isNullOrBlank()) { clearTable(); return }
        if (lastSession != key || lastHand != hand) {
            clearTable()
            lastSession = key
            lastHand = hand
        }
        val p = previous
        if (p != null && (ticket.frameSequence <= p.frameSequence || ticket.capturedAtMs <= p.capturedAtMs)) return
        val fresh = reading?.takeIf { it.hasCurrentMeasurements && it.frameSequence == ticket.frameSequence }
        val candidates = ScreenRoundReview.allInSeats(fresh?.actionBadges.orEmpty(), fresh?.seatStacksMinor.orEmpty())
        if (p != null && ticket.capturedAtMs - p.capturedAtMs in 200L..4_000L)
            allIn.addAll(candidates.intersect(previousAllIn))
        previousAllIn = candidates
        previous = ticket
        val observed = ScreenRoundReview.pots(lines)
        pots = observed.takeIf { it.main != null || it.side.isNotEmpty() || it.ambiguous }
    }

    @Synchronized fun clearTable() {
        lastSession = null; lastHand = null; previous = null
        previousAllIn = emptySet(); allIn.clear(); pots = null
    }

    @Synchronized fun resetHistoryCandidate() = history.resetCandidate()

    @Synchronized fun observeHistory(context: Context, ticket: OcrFrameTicket, lines: List<PositionedOcrLine>) {
        if (OperatorStopStore.isStopped(context) || !FrameStore.isCapturing ||
            FrameStore.captureEpoch != ticket.captureEpoch) return
        val parsed = ScreenHistoryParser.parse(lines)
        val confirmed = history.observe(ticket, parsed)
        if (confirmed.isEmpty()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        runCatching {
            val old = JSONArray(prefs.getString("rows", "[]") ?: "[]")
            val rows = linkedMapOf<String, JSONObject>()
            for (i in 0 until old.length()) {
                val row = old.optJSONObject(i) ?: continue
                rows[row.getString("id")] = row
            }
            for (row in confirmed) if (row.handId !in rows)
                rows[row.handId] = JSONObject().put("id", row.handId).put("amount", row.displayedAmount)
                    .put("combination", row.combination ?: JSONObject.NULL)
            val array = JSONArray()
            rows.values.toList().takeLast(250).forEach { array.put(it) }
            prefs.edit().putString("rows", array.toString()).apply()
        }
    }

    @Synchronized fun summary(context: Context): String {
        val stored = runCatching {
            val data = JSONArray(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("rows", "[]") ?: "[]")
            (0 until data.length()).mapNotNull { data.optJSONObject(it) }
        }.getOrDefault(emptyList())
        val positive = stored.count { it.optLong("amount") > 0 }
        val zero = stored.count { it.optLong("amount") == 0L }
        val negative = stored.count { it.optLong("amount") < 0 }
        val potText = pots?.let { "главный: ${it.main ?: "?"}; побочные: ${it.side}; " +
            if (it.ambiguous) "неполные показания" else "видимые суммы, не распределение" } ?: "нет данных"
        return "ALL-IN: " + allIn.sorted().joinToString().ifBlank { "нет подтверждённых мест" } +
            "\nБанки (сотые): " + potText +
            "\nИстория: ${stored.size} уникальных раздач; положительная сумма: $positive; нулевая: $zero; отрицательная: $negative." +
            "\nСумма истории не является чистой прибылью. " +
            stored.takeLast(6).joinToString("\n") { "#${it.optString("id")}: ${it.optLong("amount")} сотых; ${it.optString("combination", "?")}" }
    }
}
