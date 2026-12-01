package com.example.airemote

/** Screen evidence for a single capture and seated table. No names leave this ledger. */
enum class ScreenOpponentStyle { UNKNOWN, AGGRESSIVE, CALL_HEAVY, FOLD_HEAVY, MIXED }

data class ScreenOpponentSummary(
    val seat: Int,
    val observedHands: Int,
    val raises: Int,
    val bets: Int,
    val calls: Int,
    val checks: Int,
    val folds: Int,
    val allIns: Int,
    val preflopRaises: Int
) {
    val samples: Int get() = raises + bets + calls + checks + folds + allIns
    val style: ScreenOpponentStyle get() = when {
        observedHands < 5 || samples < 12 -> ScreenOpponentStyle.UNKNOWN
        100 * (raises + bets + allIns) >= 45 * samples -> ScreenOpponentStyle.AGGRESSIVE
        100 * calls >= 50 * samples -> ScreenOpponentStyle.CALL_HEAVY
        100 * folds >= 50 * samples -> ScreenOpponentStyle.FOLD_HEAVY
        else -> ScreenOpponentStyle.MIXED
    }
}

internal class ScreenOpponentHistory {
    private data class Badge(val hand: String, val boardCount: Int, val action: SeatCueAction)
    private class Seat {
        var name: String? = null
        var candidate: String? = null
        var lastBadge: Badge? = null
        var identityReady = false
        val hands = linkedMapOf<String, MutableSet<Badge>>()
    }

    private var session: T046TableSession? = null
    private var previous: OcrFrameTicket? = null
    private val seats = mutableMapOf<Int, Seat>()
    private val namePattern = Regex("""[\p{L}\p{N}_][\p{L}\p{N}_.-]{1,23}""")
    private val uiWords = setOf("fold", "check", "call", "bet", "raise", "all-in",
        "фолд", "чек", "колл", "ставка", "рейз", "олл-ин", "отошел", "отошёл")

    @Synchronized fun clear() {
        session = null
        previous = null
        seats.clear()
    }

    @Synchronized fun observe(ticket: OcrFrameTicket, hand: String?, boardCount: Int?,
                              hero: Int, names: Map<Int, String>, badges: Map<Int, SeatCueAction>) {
        val key = T046TableSession(ticket.sourcePackage, ticket.captureEpoch, ticket.windowGeneration)
        if (!key.valid() || hero !in 0..9) return
        if (session != key) {
            clear()
            session = key
        }
        val prior = previous
        if (prior != null && (ticket.frameSequence <= prior.frameSequence ||
                ticket.capturedAtMs <= prior.capturedAtMs)) return
        if (prior != null && ticket.capturedAtMs - prior.capturedAtMs > 4_000L) {
            for (seat in seats.values) {
                seat.candidate = null
                seat.lastBadge = null
            }
        }
        previous = ticket
        val normalized = names.filterKeys { it in 0..9 && it != hero }
            .mapValues { (_, raw) -> raw.trim().lowercase() }
            .filterValues { namePattern.matches(it) && it.any(Char::isLetter) &&
                !it.endsWith('.') && it !in uiWords }
        val ambiguousNames = normalized.values.groupingBy { it }.eachCount()
        for (index in seats.keys.toSet() + normalized.keys) {
            val seat = seats.getOrPut(index) { Seat() }
            val label = normalized[index]?.takeIf { ambiguousNames[it] == 1 }
            val repeated = label != null && seat.candidate == label
            seat.candidate = label
            seat.identityReady = repeated
            if (!repeated) {
                seat.lastBadge = null
                continue
            }
            if (seat.name != label) {
                seat.hands.clear()
                seat.lastBadge = null
                seat.name = label
            }
            val action = badges[index]
            val badge = if (hand != null && boardCount != null &&
                boardCount in listOf(0, 3, 4, 5) && action != null)
                Badge(hand, boardCount, action) else null
            if (badge != null && badge == seat.lastBadge) {
                val events = seat.hands.getOrPut(badge.hand) { mutableSetOf() }
                // One occurrence per action/street/hand avoids inflating samples
                // when a label flickers or OCR misses intervening frames.
                events.add(badge)
                if (seat.hands.size > 48) seat.hands.remove(seat.hands.keys.first())
            }
            seat.lastBadge = badge
        }
    }

    @Synchronized fun summaries(key: T046TableSession, frameSequence: Long): List<ScreenOpponentSummary> {
        if (session != key || previous?.frameSequence != frameSequence) return emptyList()
        return seats.toSortedMap().mapNotNull { (index, seat) ->
            if (!seat.identityReady || seat.hands.isEmpty()) return@mapNotNull null
            val events = seat.hands.values.flatten()
            val counts = events.groupingBy { it.action }.eachCount()
            fun count(action: SeatCueAction): Int = counts[action] ?: 0
            ScreenOpponentSummary(index, seat.hands.size, count(SeatCueAction.RAISE),
                count(SeatCueAction.BET), count(SeatCueAction.CALL), count(SeatCueAction.CHECK),
                count(SeatCueAction.FOLD), count(SeatCueAction.ALL_IN),
                events.count { it.boardCount == 0 && it.action == SeatCueAction.RAISE })
        }
    }
}

internal object OnDeviceScreenOpponentHistory {
    val ledger = ScreenOpponentHistory()
}
