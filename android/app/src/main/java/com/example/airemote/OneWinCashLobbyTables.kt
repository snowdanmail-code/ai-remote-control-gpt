package com.example.airemote

import kotlin.math.abs

/**
 * An on-device, read-only 1win CASH GAMES / Holdem lobby OCR model.
 * Rows and button anchors are derived only from visible labelled text, not
 * from hardcoded coordinates or imagined table profitability.
 *
 * Display amounts are represented in hundredths. A displayed "Бай-ин: 8$/20$"
 * is an ALLOWED RANGE, not an amount paid or an approved transaction.
 */
data class OneWinCashLobbyTable(
    val label: String,
    val occupiedSeats: Int,
    val totalSeats: Int,
    val smallBlindCents: Long,
    val bigBlindCents: Long,
    val minBuyInCents: Long,
    val maxBuyInCents: Long,
    val averagePotCents: Long?,
    val buyInOcrBox: NormalizedTextBox,
    val rowCenterY: Int
) {
    fun stableKey() = listOf(label.trim().lowercase(), occupiedSeats, totalSeats,
        smallBlindCents, bigBlindCents, minBuyInCents, maxBuyInCents,
        buyInOcrBox.centerX(), buyInOcrBox.centerY()).joinToString("|")
}

data class OneWinCashLobbyReading(
    val headerVerified: Boolean,
    val tables: List<OneWinCashLobbyTable>,
    val reason: String
) {
    val authorizesBuyIn: Boolean get() = false
    val authorizesWager: Boolean get() = false
}


/**
 * T053: counters only, never raw OCR text, player names or sensitive data.
 * A zero-table result must be attributable to a parsing gate or to missing
 * second-frame consensus. This is NOT game-state authority.
 */
object OneWinCashLobbyReadOnlyDiagnostics {
    private val buyIn = Regex("""(?iu)(?:бай\s*[- ]?\s*ин|buy\s*[- ]?\s*in|войти)""")
    private val seatPattern = Regex("""(?<!\d)\d{1,2}\s*/\s*\d{1,2}(?!\d)""")

    fun summarize(lines: List<PositionedOcrLine>,
                  scan: OneWinCashLobbyReading): String {
        // Count evidence at each gate, without returning any extracted content.
        val valid = lines.filter { it.box.valid() && it.text.length in 1..70 }
        val anchors = valid.count {
            it.box.centerX() in 690..970 &&
                it.box.centerY() in 180..940 &&
                buyIn.containsMatchIn(it.text)
        }
        val holdEmTags = valid.count {
            it.box.centerX() in 40..470 &&
                (it.text.contains("холдем", ignoreCase = true) ||
                 it.text.contains("holdem", ignoreCase = true) ||
                 it.text.contains("hold'em", ignoreCase = true))
        }
        val seatCounters = valid.count {
            it.box.centerX() in 440..725 && seatPattern.containsMatchIn(it.text)
        }
        val pricePairs = valid.count { it.box.centerX() >= 690 &&
            (VirtualChipDisplayParser.parsePair(it.text) != null ||
                VirtualChipDisplayParser.parsePair(buyIn.replaceFirst(it.text, "").trimStart(' ', ':', '=')) != null) }
        return "проверка: заголовок=${if (scan.headerVerified) "ДА" else "НЕТ"}; " +
            "метки Бай-ин=$anchors; Холдем=$holdEmTags; " +
            "счётчики мест=$seatCounters; пары сумм=$pricePairs; " +
            "строк=${lines.size}; кандидатов=${scan.tables.size}; " +
            "причина=${scan.reason}"
    }
}

object OneWinCashLobbyParser {
    private val ws = Regex("""\s+""")
    private val buyinLabel = Regex("""(?iu)(?:бай\s*[- ]?\s*ин|buy\s*[- ]?\s*in|войти)""")
    private val players = Regex("""(?<!\d)([0-9]{1,2})\s*/\s*([0-9]{1,2})(?!\d)""")
    private val tableLabel = Regex("""(?iu)[\p{L}\p{N}][\p{L}\p{N}\s#_.-]{2,44}""")

    /** Find right-column OCR regions from independently read game labels on this frame. */
    fun missingBuyInRegions(lines: List<PositionedOcrLine>): List<NormalizedTextBox> {
        if (!read(lines).headerVerified) return emptyList()
        val valid = lines.filter { it.box.valid() && it.text.length in 1..70 }
        val rows = valid.filter { it.box.centerX() in 40..470 &&
            it.box.centerY() in 180..880 && gameTag.matches(it.text.trim()) }
            .sortedBy { it.box.centerY() }
        return rows.mapIndexedNotNull { index, row ->
            if (!holdEmTag.matches(row.text.trim())) return@mapIndexedNotNull null
            val y = row.box.centerY()
            if (index > 0 && y - rows[index - 1].box.centerY() < 52)
                return@mapIndexedNotNull null
            val bottom = minOf(y + 46, rows.getOrNull(index + 1)?.box?.centerY()?.minus(18) ?: 926, 926)
            if (bottom < y + 35) return@mapIndexedNotNull null
            val region = NormalizedTextBox(730, y - 7, 968, bottom)
            if (valid.any { region.containsCenter(it.box) && buyinLabel.containsMatchIn(it.text) })
                null else region
        }.take(8)
    }

    fun mergeBuyInRegion(
        primary: List<PositionedOcrLine>,
        region: NormalizedTextBox,
        recovered: List<PositionedOcrLine>
    ): List<PositionedOcrLine> {
        val lines = recovered.filter { it.box.valid() && region.containsCenter(it.box) &&
            (buyinLabel.containsMatchIn(it.text) || amountPair(it.text) != null) }
        if (lines.count { buyinLabel.containsMatchIn(it.text) } != 1 ||
            lines.count { amountPair(it.text) != null } != 1) return primary
        val additions = lines.filterNot { line -> primary.any {
            region.containsCenter(it.box) && it.text.replace(ws, "") == line.text.replace(ws, "")
        } }
        return if (primary.size + additions.size <= 130) primary + additions else primary
    }

    private fun NormalizedTextBox.containsCenter(other: NormalizedTextBox): Boolean =
        other.centerX() in left..right && other.centerY() in top..bottom

    private val holdEmTag = Regex("""(?iu)(?:холдем|hold.?em)(?:\s+NL)?""")
    private val gameTag = Regex("""(?iu)(?:холдем|hold.?em|омаха|omaha)(?:\s+(?:NL|PL))?""")

    private val meanPot = Regex("""(?iu)^(?:средний\s+банк|average\s+pot)\s*[:=]?\s*(.+)$""")

    private fun amountPair(raw: String): Pair<Long, Long>? {
        val amount = buyinLabel.replaceFirst(raw, "").trimStart(' ', ':', '=')
        return VirtualChipDisplayParser.parsePair(amount)
            ?.takeIf { (first, last) -> first > 0 && first <= last }
    }

    /**
     * Strictly reject unrelated screenshots: the top bar must say CASH GAMES
     * and the view must show Holdem / a number of tables. Two-frame approval
     * and the Android package binding are separate observer requirements.
     */
    fun read(lines: List<PositionedOcrLine>): OneWinCashLobbyReading {
        if (lines.size !in 5..130) return OneWinCashLobbyReading(false, emptyList(), "NO_OCR")
        val valid = lines.filter { it.box.valid() && it.text.length in 1..70 }
        // A dropdown overlays the left half of the rows. Never treat OCR
        // of partly concealed table names as a legal table-entry target.
        if (OneWinCashLobbySortParser.inspect(valid) != null)
            return OneWinCashLobbyReading(false, emptyList(), "SORT_MENU_VISIBLE")
        val upper = valid.filter { it.box.centerY() in 25..210 }
            .joinToString(" ") { it.text.lowercase().replace(ws, " ") }
        val isCashGames = (upper.contains("кэш") && upper.contains("игр")) ||
            upper.contains("cash games")
        // The screenshot shows 'Холдем NL' in EACH table row, not in the
        // top bar. Require cash-games header here and independently verify
        // the game variant for each actionable row below.
        if (!isCashGames)
            return OneWinCashLobbyReading(false, emptyList(), "NOT_CASH_GAMES_LOBBY")

        val anchors = valid.filter {
            it.box.centerX() in 690..970 &&
                it.box.centerY() in 180..940 &&
                buyinLabel.containsMatchIn(it.text)
        }.sortedBy { it.box.centerY() }
        val results = mutableListOf<OneWinCashLobbyTable>()
        for ((idx, anchor) in anchors.withIndex()) {
            // The NL Hold'em tag is left of / just above the BUY-IN button.
            // Never let a Hold'em tag from one row validate a different row
            // (or a neighbouring Omaha table). Reject missing or ambiguous
            // OCR instead of guessing the game type from a global header.
            val anchorY = anchor.box.centerY()
            val variants = valid.filter { line ->
                line.box.centerX() in 40..470 &&
                    line.box.centerY() in (anchorY - 75)..(anchorY + 12) &&
                    (line.text.contains("холдем", ignoreCase = true) ||
                     line.text.contains("holdem", ignoreCase = true) ||
                     line.text.contains("hold'em", ignoreCase = true) ||
                     line.text.contains("омаха", ignoreCase = true) ||
                     line.text.contains("omaha", ignoreCase = true))
            }
            if (variants.size != 1) continue
            val gameTag = variants.single().text
            if (gameTag.contains("омаха", ignoreCase = true) ||
                gameTag.contains("omaha", ignoreCase = true)) continue
            val top = (anchor.box.centerY() - 18).coerceAtLeast(175)
            val bottom = minOf(anchor.box.centerY() + 85,
                anchors.getOrNull(idx + 1)?.box?.centerY()?.minus(8) ?: 950)
            val row = valid.filter { it.box.centerY() in top..bottom }
            if (row.size < 4) continue
            val right = row.filter { it.box.centerX() >= 690 }
            val rangeTokens = right.distinct()
                .filter { it.box.centerY() in (anchor.box.centerY()-12)..(anchor.box.centerY()+36) }
                .mapNotNull { line -> amountPair(line.text)?.let { it to line } }
            val buyin = when {
                rangeTokens.size == 1 -> rangeTokens.single().first
                rangeTokens.isNotEmpty() -> null
                else -> {
                    // Split OCR: price is a separate line directly under 'Бай-ин'.
                    right.filter { it.box.centerY() in anchor.box.centerY()..(anchor.box.centerY() + 35) }
                        .mapNotNull { amountPair(it.text) }
                        .singleOrNull()
                }
            } ?: continue

            val blind = right.mapNotNull { l ->
                amountPair(l.text)?.takeIf { l.box.centerY() > anchor.box.centerY() + 38 }
            }.singleOrNull() ?: continue
            if (blind.first == 0L || blind.first >= blind.second) continue
            val seats = row.mapNotNull { l ->
                if (l.box.centerX() !in 440..725) null
                else players.find(l.text)?.let {
                    it.groupValues[1].toIntOrNull() to it.groupValues[2].toIntOrNull()
                }
            }.filter { it.first != null && it.second != null }
                .map { requireNotNull(it.first) to requireNotNull(it.second) }
                .singleOrNull() ?: continue
            if (seats.first !in 0..10 || seats.second !in 2..10 ||
                seats.first > seats.second) continue
            val average = row.mapNotNull { meanPot.find(it.text)?.groupValues?.get(1)?.let(VirtualChipDisplayParser::parseHundredths) }
                .singleOrNull()

            // One named table on the left, above the average-pot label.
            val title = row.filter { line ->
                line.box.centerX() in 50..470 &&
                    line.box.centerY() in (anchor.box.centerY()+10)..(anchor.box.centerY()+70) &&
                    !line.text.contains("средний", ignoreCase = true) &&
                    !line.text.contains("холдем", ignoreCase = true) &&
                    !line.text.contains("holdem", ignoreCase = true) &&
                    tableLabel.matches(line.text.trim())
            }.minByOrNull { it.box.centerY() }?.text?.trim() ?: continue

            // The label itself lies INSIDE the blue BUY-IN table-row button.
            // It is an OCR anchor, never a freely editable betting target.
            if (anchor.box.centerY() !in 190..925) continue
            results.add(OneWinCashLobbyTable(title, seats.first, seats.second,
                blind.first, blind.second, buyin.first, buyin.second,
                average, anchor.box, anchor.box.centerY()))
        }
        return OneWinCashLobbyReading(true, results.distinctBy { it.stableKey() },
            if (results.isEmpty()) "LOBBY_BUT_UNVERIFIED_TABLE_ROWS" else "OCR_TABLE_CANDIDATES")
    }
}

data class OneWinCashLobbyPage(
    val visibleRows: List<OneWinCashLobbyTable>,
    val confirmedRows: List<OneWinCashLobbyTable>
)

/**
 * User-chosen financial exposure limits are REQUIRED even for an automated
 * lobby join. This selector never pays the buy-in or places a wager.
 */
private const val DEFAULT_MIN_OPPONENTS = 4

data class OneWinCashTableLimits(
    val maxBigBlindCents: Long,
    val maxBuyInCents: Long,
    val minOpponents: Int = DEFAULT_MIN_OPPONENTS,
    val preferredOpponents: Int = 4
) {
    fun valid(): Boolean = maxBigBlindCents in 1..100_000 &&
        maxBuyInCents in 1..1_000_000 &&
        minOpponents in 1..9 && preferredOpponents in minOpponents..9
}

data class OneWinLobbyTableChoice(
    val table: OneWinCashLobbyTable,
    /** Suggested cap is NOT an approved transaction. */
    val permittedBuyInCapCents: Long
)

object OneWinCashLobbySelector {
    private fun sameRow(old: OneWinCashLobbyTable, row: OneWinCashLobbyTable): Boolean =
        old.label == row.label && old.totalSeats == row.totalSeats &&
            old.smallBlindCents == row.smallBlindCents &&
            old.bigBlindCents == row.bigBlindCents && old.minBuyInCents == row.minBuyInCents &&
            old.maxBuyInCents == row.maxBuyInCents &&
            abs(old.buyInOcrBox.centerX() - row.buyInOcrBox.centerX()) <= 12 &&
            abs(old.buyInOcrBox.centerY() - row.buyInOcrBox.centerY()) <= 12

    /** Only a row seen in both frames can supply a tap location. */
    fun stableRows(previous: List<OneWinCashLobbyTable>,
                   current: List<OneWinCashLobbyTable>): List<OneWinCashLobbyTable> =
        current.filter { row ->
            previous.count { old ->
                sameRow(old, row) && old.occupiedSeats == row.occupiedSeats
            } == 1
        }

    /** A changing player count is fine for identifying the list, never for tapping a row. */
    fun confirmPage(previous: List<OneWinCashLobbyTable>,
                    current: List<OneWinCashLobbyTable>): OneWinCashLobbyPage? {
        if (current.none { row -> previous.count { sameRow(it, row) } == 1 }) return null
        return OneWinCashLobbyPage(current, stableRows(previous, current))
    }

    /** Positive evidence of empty places can disprove the lobby's occupancy. */
    internal fun tooFewPlayers(totalSeats: Int, confirmedVacancies: Int,
                               limits: OneWinCashTableLimits): Boolean =
        tooFewPlayers(totalSeats, confirmedVacancies, limits.minOpponents)

    internal fun tooFewPlayers(totalSeats: Int, confirmedVacancies: Int,
                               minOpponents: Int = DEFAULT_MIN_OPPONENTS): Boolean =
        confirmedVacancies in 1..totalSeats && totalSeats - confirmedVacancies < minOpponents

    /**
     * Rank eligible current rows, never use an off-screen coordinate.
     * No missing OCR value is converted to a valid amount.
     */
    fun navigationScore(row: OneWinCashLobbyTable): LobbyTableScore.Result =
        LobbyTableScore.evaluateNavigation(LobbyTableScore.Row(row.label,
            row.occupiedSeats,row.totalSeats,row.smallBlindCents,row.bigBlindCents,
            row.minBuyInCents,row.maxBuyInCents,row.averagePotCents))

    fun chooseRanked(tables: List<OneWinCashLobbyTable>,
                     limits: OneWinCashTableLimits?): OneWinLobbyTableChoice? {
        if (limits?.valid() != true) return null
        return rank(tables) { row -> minOf(limits.maxBuyInCents, row.maxBuyInCents) }
    }

    fun chooseRanked(tables: List<OneWinCashLobbyTable>): OneWinLobbyTableChoice? =
        rank(tables) { it.maxBuyInCents }

    private fun rank(tables: List<OneWinCashLobbyTable>,
                     cap: (OneWinCashLobbyTable) -> Long): OneWinLobbyTableChoice? {
        val candidates = tables.mapNotNull { row ->
            val score = navigationScore(row).score ?: return@mapNotNull null
            OneWinLobbyTableChoice(row, cap(row)) to score
        }
        if (candidates.isEmpty()) return null
        // Sparse statistics must not lead to additional scrolling.
        if (candidates.none { it.first.table.averagePotCents != null })
            return candidates.first().first
        return candidates.sortedWith(compareByDescending<Pair<OneWinLobbyTableChoice,Int>> { it.second }
            .thenBy { it.first.table.label }).first().first
    }

    fun choose(tables: List<OneWinCashLobbyTable>,
               limits: OneWinCashTableLimits?): OneWinLobbyTableChoice? {
        if (limits?.valid() != true) return null
        val available = tables.filter { table ->
            table.bigBlindCents <= limits.maxBigBlindCents &&
                table.minBuyInCents <= limits.maxBuyInCents &&
                table.smallBlindCents > 0L &&
                table.bigBlindCents > table.smallBlindCents &&
                table.occupiedSeats >= limits.minOpponents &&
                table.occupiedSeats < table.totalSeats &&
                table.totalSeats <= 10 &&
                table.label.isNotBlank()
        }
        // Avoid claims that average pot size indicates profitability. Prefer
        // tables with sufficient opponents and lower blinds within limits.
        val chosen = available.sortedWith(
            compareBy<OneWinCashLobbyTable> {
                abs(it.occupiedSeats - limits.preferredOpponents)
            }.thenBy { it.bigBlindCents }
                .thenBy { it.minBuyInCents }
                .thenBy { it.label }
        ).firstOrNull() ?: return null
        return OneWinLobbyTableChoice(chosen,
            minOf(limits.maxBuyInCents, chosen.maxBuyInCents))
    }
}
