package com.example.airemote

/** Read-only review of visible amounts, NOT reconstruction of contributions or payouts. */
internal data class ScreenPotAmounts(val main: Long?, val side: Map<Int, Long>, val ambiguous: Boolean) {
    val visibleSum: Long? get() = if (!ambiguous && main != null && side.isNotEmpty())
        main + side.values.sum() else null
}
internal object ScreenRoundReview {
    private val main = Regex("""^(?:главный банк|основной банк|main pot)\s*[:=]?\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val side = Regex("""^(?:побочный банк|дополнительный банк|side pot)(?:\s*#?([1-9][0-9]?))?\s*[:=]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val sideUnnumbered = Regex("""^(?:побочный банк|дополнительный банк|side pot)\s+(.+)$""", RegexOption.IGNORE_CASE)
    fun pots(lines: List<PositionedOcrLine>): ScreenPotAmounts {
        val mains = mutableListOf<Long>()
        val sides = linkedMapOf<Int, Long>()
        var ambiguous = false
        for (l in lines.filter { it.box.valid() }) {
            val text = l.text.trim()
            val m = main.matchEntire(text)
            if (m != null) {
                val n = VirtualChipDisplayParser.parseHundredths(m.groupValues[1])
                if (n == null) ambiguous = true else mains.add(n)
                continue
            }
            val s = side.matchEntire(text)
            val u = if (s == null) sideUnnumbered.matchEntire(text) else null
            if (s != null || u != null) {
                val id = s?.groupValues?.get(1)?.toIntOrNull() ?: 1
                val raw = s?.groupValues?.get(2) ?: u!!.groupValues[1]
                val n = VirtualChipDisplayParser.parseHundredths(raw)
                if (n == null || id in sides) ambiguous = true else sides[id] = n
            } else if (text.lowercase().let { it.startsWith("side pot") ||
                    it.startsWith("побочный банк") || it.startsWith("дополнительный банк") }) ambiguous = true
        }
        if (mains.size > 1) ambiguous = true
        return ScreenPotAmounts(mains.singleOrNull(), sides.toMap(), ambiguous)
    }

    // Only a positive action label plus a measured zero stack can identify an all-in seat.
    // Missing stack, absence of cards or a zero stack alone do not prove all-in.
    fun allInSeats(badges: Map<Int, SeatCueAction>, stacks: Map<Int, Long>): Set<Int> =
        badges.filter { (seat, action) -> seat in 0..9 && action == SeatCueAction.ALL_IN && stacks[seat] == 0L }.keys
}

internal data class ScreenHistoryRow(val handId: String, val displayedAmount: Long, val combination: String?)
internal object ScreenHistoryParser {
    private val id = Regex("""^#\s*([0-9]{6,15})$""")
    private val date = Regex("""^\d{1,2}\s+[\p{L}.]+\s+\d{4},?\s+\d{1,2}:\d{2}$""")
    // History's amount is a displayed result, not necessarily net profit.
    fun parse(lines: List<PositionedOcrLine>): List<ScreenHistoryRow> {
        val panel = lines.filter { it.box.valid() && it.box.centerX() >= 330 }
        if (panel.none { it.box.centerY() in 30..105 &&
                it.text.trim().lowercase() in setOf("история", "history") }) return emptyList()
        val stamps = panel.filter { it.box.left >= 325 && it.box.centerX() in 350..690 &&
            it.box.centerY() in 105..950 && date.matches(it.text.trim()) }.sortedBy { it.box.centerY() }
        val out = mutableListOf<ScreenHistoryRow>()
        for ((i, stamp) in stamps.withIndex()) {
            val top = stamp.box.centerY()
            val bottom = stamps.getOrNull(i + 1)?.box?.centerY() ?: 1000
            val amounts = panel.filter { it.box.centerX() >= 820 &&
                kotlin.math.abs(it.box.centerY() - top) <= 13 }.mapNotNull {
                val raw = it.text.trim().trimEnd('▲', '▼', '△', '▽').trim()
                val sign = if (raw.startsWith("-") || raw.startsWith("−")) -1 else 1
                VirtualChipDisplayParser.parseHundredths(raw.removePrefix("+").removePrefix("-").removePrefix("−"))?.times(sign)
            }
            val ids = panel.filter { it.box.centerX() in 350..610 &&
                it.box.centerY() in (top+20)..(bottom-4) }.mapNotNull {
                id.matchEntire(it.text.trim())?.groupValues?.get(1)
            }
            val hand = ids.singleOrNull() ?: continue
            val amount = amounts.singleOrNull() ?: continue
            val combination = panel.filter { it.box.centerX() in 630..970 &&
                it.box.centerY() in (top+28)..(bottom-10) &&
                it.text.length in 3..80 && it.text.trim().lowercase().let { s ->
                    listOf("пара ", "две пары ", "тройка ", "сет ", "стрит", "флеш", "фулл-хаус", "каре", "pair ", "straight", "flush", "full house").any { s.startsWith(it) }
                } }.singleOrNull()?.text?.trim()
            out.add(ScreenHistoryRow(hand, amount, combination))
        }
        return out.groupBy { it.handId }.values.mapNotNull { it.singleOrNull() }.take(20)
    }
}

/** Independent, same-window pairs. Deduplicate across scrolls; conflicting rows stay uncommitted. */
internal class ScreenHistoryLedger {
    private var prior: Pair<OcrFrameTicket, List<ScreenHistoryRow>>? = null
    private val rows = linkedMapOf<String, ScreenHistoryRow>()
    @Synchronized fun resetCandidate() { prior = null }
    @Synchronized fun observe(ticket: OcrFrameTicket, current: List<ScreenHistoryRow>): List<ScreenHistoryRow> {
        val p = prior
        prior = ticket to current
        if (p == null || p.first.captureEpoch != ticket.captureEpoch ||
            p.first.windowGeneration != ticket.windowGeneration || p.first.sourcePackage != ticket.sourcePackage ||
            ticket.frameSequence <= p.first.frameSequence || ticket.capturedAtMs - p.first.capturedAtMs !in 200L..5_000L) return emptyList()
        val confirmed = current.filter { it in p.second && (rows[it.handId] == null || rows[it.handId] == it) }
        for (row in confirmed) rows[row.handId] = row
        while (rows.size > 250) rows.remove(rows.keys.first())
        return confirmed
    }
    @Synchronized fun snapshot(): List<ScreenHistoryRow> = rows.values.toList()
}
