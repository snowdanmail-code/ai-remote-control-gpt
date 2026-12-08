package com.example.airemote

/** Normalized OCR rectangle: each coordinate is in 0..1000 (inclusive).
 * Input rectangles are raw *candidates*, not verified identities or permissions.
 */
data class NormalizedTextBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun valid(): Boolean = left in 0..1000 && top in 0..1000 && right in 0..1000 &&
        bottom in 0..1000 && left < right && top < bottom
    fun centerX(): Int = left + (right - left) / 2
    fun centerY(): Int = top + (bottom - top) / 2
}

data class PositionedOcrLine(val text: String, val box: NormalizedTextBox)

enum class ExactActionCandidate { FOLD, CHECK, CALL, BET, RAISE, CONFIRM }
enum class NumericCandidateKind { POT, CALL_AMOUNT, TIMER_SECONDS }

data class ActionLabelCandidate(
    val action: ExactActionCandidate,
    val box: NormalizedTextBox,
    val text: String
)
data class NumericLabelCandidate(
    val kind: NumericCandidateKind,
    val amount: Long,
    val box: NormalizedTextBox,
    val text: String,
    val fractionalHundredths: Int = 0
) {
    val wholeAmountOrNull: Long? get() = amount.takeIf { fractionalHundredths == 0 }
    val displayAmount: String get() = if (fractionalHundredths == 0) amount.toString() else
        "$amount.${fractionalHundredths.toString().padStart(2, '0')}"
}

/** Diagnostic-only parse of ML Kit line rectangles.
 * No OCR label confirms source/app/table/hand/turn and this API cannot authorize tapping.
 * Ambiguous duplicate action labels or numerical values are discarded rather than guessed.
 */
data class FrameTextInterpretation(
    val actions: List<ActionLabelCandidate>,
    val numbers: List<NumericLabelCandidate>,
    val rejected: List<String>
)

object FrameTextEvidence {
    private val fullAction = listOf(
        ExactActionCandidate.FOLD to Regex("(?:fold|сброс|сбросить|пас)", RegexOption.IGNORE_CASE),
        ExactActionCandidate.CHECK to Regex("(?:check|чек|пропустить)", RegexOption.IGNORE_CASE),
        ExactActionCandidate.CALL to Regex("(?:call|колл|уравнять|ответить)", RegexOption.IGNORE_CASE),
        ExactActionCandidate.BET to Regex("(?:bet|ставка|поставить)", RegexOption.IGNORE_CASE),
        ExactActionCandidate.RAISE to Regex("(?:raise|рейз|повысить)", RegexOption.IGNORE_CASE),
        ExactActionCandidate.CONFIRM to Regex("(?:confirm|подтвердить|готово)", RegexOption.IGNORE_CASE)
    )
    private val timerPattern = Regex("""(?:time|timer|время|таймер)\s*[:=]?\s*([0-9]{1,3})\s*(?:s|sec|сек|с)?""", RegexOption.IGNORE_CASE)
    private val startsNumericLabel = Regex("""^(?:pot|банк|call|колл|уравнять|ответить|time|timer|время|таймер)\b""",
        RegexOption.IGNORE_CASE)

    fun parse(lines: List<PositionedOcrLine>): FrameTextInterpretation {
        val actions = mutableListOf<ActionLabelCandidate>()
        val numbers = mutableListOf<NumericLabelCandidate>()
        val rejected = mutableListOf<String>()
        for (line in lines.take(100)) {
            val raw = line.text.trim().replace(Regex("\\s+"), " ")
            if (raw.isEmpty()) continue
            if (!line.box.valid()) { rejected.add("Недостоверные координаты OCR"); continue }
            if (raw.length > 80) { rejected.add("Слишком длинная строка OCR"); continue }
            val centerX = line.box.centerX()
            val centerY = line.box.centerY()
            // Exact action labels only, limited to the calibrated bottom strip.
            // A label elsewhere (chat, history, statistics, player name) is NOT a control.
            if (centerY in 915..985) {
                val token = raw.lowercase().trim()
                val matching = fullAction.filter { (_, pattern) -> pattern.matches(token) }
                if (matching.size == 1) {
                    val role = matching.single().first
                    val correctLane = when (role) {
                        ExactActionCandidate.FOLD -> centerX in 0..333
                        ExactActionCandidate.CHECK, ExactActionCandidate.CALL -> centerX in 334..666
                        ExactActionCandidate.BET, ExactActionCandidate.RAISE, ExactActionCandidate.CONFIRM -> centerX in 667..1000
                    }
                    if (correctLane) actions.add(ActionLabelCandidate(role, line.box, raw))
                    else rejected.add("Название кнопки не в ожидаемой области")
                } else if (matching.size > 1) rejected.add("Несколько несовместимых значений кнопки")
            }
            val chips = VirtualChipDisplayParser.parseLabel(raw)
            val timer = timerPattern.matchEntire(raw)?.groupValues?.get(1)?.toLongOrNull()
            if (chips != null) {
                val inRegion = when (chips.kind) {
                    NumericCandidateKind.POT -> centerY in 100..910
                    NumericCandidateKind.CALL_AMOUNT -> centerY in 915..985 && centerX in 334..666
                    NumericCandidateKind.TIMER_SECONDS -> false
                }
                if (inRegion) numbers.add(NumericLabelCandidate(chips.kind,
                    chips.hundredths / 100L, line.box, raw, (chips.hundredths % 100L).toInt()))
                else rejected.add("Число за пределами зоны ${chips.kind.name}")
            } else if (timer != null) {
                if (timer <= 120L && centerY in 700..985)
                    numbers.add(NumericLabelCandidate(NumericCandidateKind.TIMER_SECONDS, timer, line.box, raw))
                else rejected.add("Некорректное положение или значение таймера")
            } else if (startsNumericLabel.containsMatchIn(raw) &&
                fullAction.none { (_, pattern) -> pattern.matches(raw) }) {
                rejected.add("Неоднозначная подпись или число")
            }
        }
        // Multiple OCR hits for same role/kind must never count as one confirmed reading.
        val distinctActions = actions.groupBy { it.action }.filterValues { it.size == 1 }
            .values.map { it.single() }
        val distinctNumbers = numbers.groupBy { it.kind }.filterValues { it.size == 1 }
            .values.map { it.single() }
        if (distinctActions.size != actions.size) rejected.add("Дублирование подписи кнопки")
        if (distinctNumbers.size != numbers.size) rejected.add("Дублирование числового показания")
        if (distinctActions.any { it.action == ExactActionCandidate.CHECK } &&
            distinctActions.any { it.action == ExactActionCandidate.CALL }) {
            rejected.add("Конфликт CHECK/CALL")
            return FrameTextInterpretation(distinctActions.filterNot {
                it.action == ExactActionCandidate.CHECK || it.action == ExactActionCandidate.CALL
            }, distinctNumbers, rejected.distinct())
        }
        if (distinctActions.count { it.action == ExactActionCandidate.BET ||
                    it.action == ExactActionCandidate.RAISE || it.action == ExactActionCandidate.CONFIRM } > 1) {
            rejected.add("Конфликт BET/RAISE/CONFIRM")
            return FrameTextInterpretation(distinctActions.filterNot {
                it.action == ExactActionCandidate.BET || it.action == ExactActionCandidate.RAISE ||
                    it.action == ExactActionCandidate.CONFIRM
            }, distinctNumbers, rejected.distinct())
        }
        return FrameTextInterpretation(distinctActions, distinctNumbers, rejected.distinct())
    }
}
