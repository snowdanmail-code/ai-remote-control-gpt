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
    val preflopRaises: Int,
    val facedBet: Int = 0,
    val foldedFacingBet: Int = 0,
    val calledFacingBet: Int = 0,
    val raisedFacingBet: Int = 0,
    val postflopSamples: Int = 0,
    val streetSamples: List<Int> = emptyList()
) {
    val samples: Int get() = raises + bets + calls + checks + folds + allIns
    val style: ScreenOpponentStyle get() = when {
        observedHands < 5 || samples < 12 -> ScreenOpponentStyle.UNKNOWN
        100 * (raises + bets + allIns) >= 45 * samples -> ScreenOpponentStyle.AGGRESSIVE
        100 * calls >= 50 * samples -> ScreenOpponentStyle.CALL_HEAVY
        facedBet >= 8 && 100 * foldedFacingBet >= 55 * facedBet -> ScreenOpponentStyle.FOLD_HEAVY
        else -> ScreenOpponentStyle.MIXED
    }
}

internal class ScreenOpponentHistory {
    private data class Badge(val hand: String, val boardCount: Int, val action: SeatCueAction)
    private data class Price(val hand: String, val boardCount: Int, val toCall: Long)
    private data class Event(val badge: Badge, val price: Price?)
    private class Seat {
        var name: String? = null
        var candidate: String? = null
        var lastBadge: Badge? = null
        var identityReady = false
        var lastConfirmedHand: String? = null
        var lastConfirmedAtMs = -1L
        var priorPrice: Price? = null
        var agreedPrice: Price? = null
        var badgePrice: Price? = null
        val hands = linkedMapOf<String, MutableMap<Badge, Event>>()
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
                              hero: Int, names: Map<Int, String>, badges: Map<Int, SeatCueAction>,
                              observedCallPrices: Map<Int, Long> = emptyMap(),
                              observedVacancies: Set<Int> = emptySet()) {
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
                seat.priorPrice = null
                seat.agreedPrice = null
                seat.badgePrice = null
            }
        }
        previous = ticket
        // A positively recognized vacancy ends this seat identity immediately.
        // Do not restore it from a stale label on the same frame.
        observedVacancies.filter { it != hero }.forEach { seats.remove(it) }
        val normalized = names.filterKeys { it in 0..9 && it != hero && it !in observedVacancies }
            .mapValues { (_, raw) -> raw.trim().lowercase() }
            .filterValues { namePattern.matches(it) && it.any(Char::isLetter) &&
                !it.endsWith('.') && it !in uiWords }
        val ambiguousNames = normalized.values.groupingBy { it }.eachCount()
        for (index in seats.keys.toSet() + normalized.keys) {
            val seat = seats.getOrPut(index) { Seat() }
            val parsed = normalized[index]
            val label = parsed?.takeIf { ambiguousNames[it] == 1 }
            val repeated = label != null && seat.candidate == label
            val identityWasReady = seat.identityReady
            seat.candidate = label
            seat.identityReady = repeated
            if (!repeated) {
                // An action badge can cover the label on the decision frame.
                // Keep recent statistics in the same hand but attribute no new events.
                seat.identityReady = parsed == null && identityWasReady &&
                    hand != null && seat.lastConfirmedHand == hand &&
                    ticket.capturedAtMs - seat.lastConfirmedAtMs in 0L..1_800L
                seat.lastBadge = null
                seat.priorPrice = null
                seat.agreedPrice = null
                seat.badgePrice = null
                continue
            }
            if (seat.name != label) {
                seat.hands.clear()
                seat.lastBadge = null
                seat.priorPrice = null
                seat.agreedPrice = null
                seat.badgePrice = null
                seat.name = label
            }
            seat.lastConfirmedHand = hand
            seat.lastConfirmedAtMs = ticket.capturedAtMs
            val action = badges[index]
            val badge = if (hand != null && boardCount != null &&
                boardCount in listOf(0, 3, 4, 5) && action != null)
                Badge(hand, boardCount, action) else null
            val shownPrice = observedCallPrices[index]
            val price = if (hand != null && boardCount != null && shownPrice != null && shownPrice > 0L)
                Price(hand, boardCount, shownPrice) else null
            if (badge != seat.lastBadge) seat.badgePrice = seat.agreedPrice?.takeIf {
                badge != null && it.hand == badge.hand && it.boardCount == badge.boardCount &&
                    badge.action in setOf(SeatCueAction.FOLD, SeatCueAction.CALL, SeatCueAction.RAISE)
            }
            if (badge != null && badge == seat.lastBadge) {
                val events = seat.hands.getOrPut(badge.hand) { mutableMapOf() }
                // One sample per observed action and street per hand.
                if (badge !in events) events[badge] = Event(badge, seat.badgePrice)
                if (seat.hands.size > 48) seat.hands.remove(seat.hands.keys.first())
            }
            seat.lastBadge = badge
            seat.agreedPrice = price?.takeIf { it == seat.priorPrice }
            seat.priorPrice = price
        }
    }

    @Synchronized fun summaries(key: T046TableSession, frameSequence: Long): List<ScreenOpponentSummary> {
        if (session != key || previous?.frameSequence != frameSequence) return emptyList()
        return seats.toSortedMap().mapNotNull { (index, seat) ->
            if (!seat.identityReady || seat.hands.isEmpty()) return@mapNotNull null
            val events = seat.hands.values.flatMap { it.values }
            val counts = events.groupingBy { it.badge.action }.eachCount()
            val faced = events.filter { it.price != null }
            fun count(action: SeatCueAction): Int = counts[action] ?: 0
            ScreenOpponentSummary(index, seat.hands.size, count(SeatCueAction.RAISE),
                count(SeatCueAction.BET), count(SeatCueAction.CALL), count(SeatCueAction.CHECK),
                count(SeatCueAction.FOLD), count(SeatCueAction.ALL_IN),
                events.count { it.badge.boardCount == 0 && it.badge.action == SeatCueAction.RAISE },
                faced.size, faced.count { it.badge.action == SeatCueAction.FOLD },
                faced.count { it.badge.action == SeatCueAction.CALL },
                faced.count { it.badge.action == SeatCueAction.RAISE },
                events.count { it.badge.boardCount > 0 },
                listOf(0, 3, 4, 5).map { board -> events.count { it.badge.boardCount == board } })
        }
    }
}

internal object OnDeviceScreenOpponentHistory {
    val ledger = ScreenOpponentHistory()
}
