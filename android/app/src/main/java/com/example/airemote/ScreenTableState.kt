package com.example.airemote

internal enum class ScreenTablePause {
    RECONNECTING, BETWEEN_HANDS, SITTING_OUT, RESEATING, NO_CHIPS, SIDE_POTS, MISSED_TURN;

    companion object {
        fun detect(lines: List<PositionedOcrLine>): ScreenTablePause? {
            val observed = mutableSetOf<ScreenTablePause>()
            for (line in lines) {
                if (!line.box.valid()) continue
                val text = line.text.trim().lowercase()
                val state = when {
                    text.startsWith("переподключ") || text.startsWith("восстановление соединения") ||
                        text.startsWith("reconnecting") || text == "connection lost" ||
                        text == "нет соединения" -> RECONNECTING
                    text in setOf("сит-аут", "sit out", "sitting out", "вернуться в игру") -> SITTING_OUT
                    text in setOf("пересадка", "table change", "выберите место", "бай-ин", "buy-in") -> RESEATING
                    text in setOf("недостаточно фишек", "insufficient chips", "пополнить стек", "rebuy") -> NO_CHIPS
                    text.startsWith("побочный банк") || text.startsWith("дополнительный банк") ||
                        text.startsWith("side pot") -> SIDE_POTS
                    text in setOf("автофолд", "auto-fold", "время вышло", "time is up") -> MISSED_TURN
                    text in setOf("вскрытие", "showdown", "открыть карты", "скрыть карты при выигрыше") -> BETWEEN_HANDS
                    else -> null
                }
                if (state != null) observed.add(state)
            }
            // A connection/modal/stack problem takes precedence over a lower result label.
            return listOf(RECONNECTING, RESEATING, NO_CHIPS, SITTING_OUT,
                SIDE_POTS, MISSED_TURN, BETWEEN_HANDS).firstOrNull { it in observed }
        }
    }
}

enum class WagerDisplayBasis { TOTAL, ADDITIONAL, UNSPECIFIED }

data class ScreenWager(val total: Long, val committed: Long, val basis: WagerDisplayBasis) {
    val additional: Long get() = total - committed

    fun matchesAmount(amount: Long, displayedBasis: WagerDisplayBasis): Boolean = when (displayedBasis) {
        WagerDisplayBasis.TOTAL -> amount == total
        WagerDisplayBasis.ADDITIONAL -> amount == additional
        WagerDisplayBasis.UNSPECIFIED -> committed == 0L && amount == total
    }

    companion object {
        private val totalPrefix = Regex("""^(?:рейз до|повысить до|raise to|ставка до|bet to)\s*""")
        private val additionalPrefix = Regex("""^(?:рейз на|повысить на|raise by|добавить|add)\s*""")
        fun basis(text: String): WagerDisplayBasis {
            val label = text.trim().lowercase().replace(Regex("""\s+"""), " ")
            return when {
                totalPrefix.containsMatchIn(label) -> WagerDisplayBasis.TOTAL
                additionalPrefix.containsMatchIn(label) -> WagerDisplayBasis.ADDITIONAL
                else -> WagerDisplayBasis.UNSPECIFIED
            }
        }

        fun displayedAmount(text: String): Long? {
            val label = text.trim().lowercase().replace(Regex("""\s+"""), " ")
            return VirtualChipDisplayParser.parseHundredths(
                label.replaceFirst(totalPrefix, "").replaceFirst(additionalPrefix, ""))
        }

        fun explicitAction(text: String): LiveAction? {
            if (basis(text) == WagerDisplayBasis.UNSPECIFIED || displayedAmount(text) == null) return null
            val label = text.trim().lowercase()
            return if (label.startsWith("ставка до") || label.startsWith("bet to")) LiveAction.BET
                else LiveAction.RAISE
        }

        fun from(text: String, action: LiveAction, committed: Long?, stack: Long?): ScreenWager? {
            if (committed == null || stack == null || committed < 0 || stack <= 0) return null
            val meaning = basis(text)
            val displayed = (if (meaning != WagerDisplayBasis.UNSPECIFIED) displayedAmount(text)
                else if (committed == 0L) VirtualChipDisplayParser.parseActionAmount(text, action)
                else null)?.takeIf { it > 0L } ?: return null
            val total = when (meaning) {
                WagerDisplayBasis.ADDITIONAL -> {
                    if (displayed > Long.MAX_VALUE - committed) return null
                    committed + displayed
                }
                else -> displayed
            }
            return ScreenWager(total, committed, meaning).takeIf { it.additional in 1L..stack }
        }
    }
}
