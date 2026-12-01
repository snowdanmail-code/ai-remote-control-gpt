package com.example.airemote

/** Parses display amounts only. Session permissions and game state are verified elsewhere. */
data class VirtualChipLabel(val kind: NumericCandidateKind,
                            val hundredths: Long, val original: String)

object VirtualChipDisplayParser {
    private val pot = Regex("^(?:pot|банк)\\s*[:=]?\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val actionLabels = mapOf(
        LiveAction.CALL to Regex("""^(?:call|колл|уравнять|ответить)\s*[:=]?\s*(.+)$""", RegexOption.IGNORE_CASE),
        LiveAction.BET to Regex("""^(?:bet|ставка|поставить)\s*[:=]?\s*(.+)$""", RegexOption.IGNORE_CASE),
        LiveAction.RAISE to Regex("""^(?:raise|рейз|повысить)\s*[:=]?\s*(.+)$""", RegexOption.IGNORE_CASE)
    )
    private const val SPACE = """[ \u00a0\u202f]"""
    private const val WHOLE = """(?:[0-9]{1,3}(?:${SPACE}[0-9]{3}){1,3}|[0-9]{1,12})"""
    private val amount = Regex("""^(?:\p{Sc}${SPACE}*)?($WHOLE)(?:[.,]([0-9]+))?(?:${SPACE}*\p{Sc})?$""")

    fun parseHundredths(raw: String): Long? {
        if (raw.length > 80) return null
        val match = amount.matchEntire(raw.trim()) ?: return null
        val whole = match.groupValues[1].filter { it in '0'..'9' }.toLongOrNull() ?: return null
        val fraction = match.groupValues[2]
        // Hundredths are persisted and signed. Extra zeros are exact; any
        // non-zero sub-hundredth cannot be represented without rounding.
        if (fraction.drop(2).any { it != '0' }) return null
        val part = fraction.take(2).padEnd(2, '0').toLong()
        return whole * 100L + part
    }

    fun parsePair(raw: String): Pair<Long, Long>? {
        if (raw.length > 80) return null
        val parts = raw.split('/', limit = 3)
        if (parts.size != 2) return null
        val first = parseHundredths(parts[0]) ?: return null
        val second = parseHundredths(parts[1]) ?: return null
        return first to second
    }

    fun parseActionAmount(raw: String, action: LiveAction): Long? {
        if (raw.length > 80) return null
        val match = actionLabels[action]?.matchEntire(raw.trim()) ?: return null
        return parseHundredths(match.groupValues[1])
    }

    fun parseLabel(raw: String): VirtualChipLabel? {
        if (raw.length > 80) return null
        val token = raw.trim()
        val potMatch = pot.matchEntire(token)
        if (potMatch != null) {
            val value = parseHundredths(potMatch.groupValues[1]) ?: return null
            return VirtualChipLabel(NumericCandidateKind.POT, value, token)
        }
        val callAmount = parseActionAmount(token, LiveAction.CALL) ?: return null
        return VirtualChipLabel(NumericCandidateKind.CALL_AMOUNT, callAmount, token)
    }
}
