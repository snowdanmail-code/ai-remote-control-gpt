package com.example.airemote

/**
 * Operator-opted-in, non-wager table exit. A missing OCR label is UNKNOWN,
 * never proof that a player has left. Every seat must have a calibrated
 * stack/empty label; the hero seat must be explicitly known.
 */
enum class OneWinSeatPresence { OCCUPIED, EMPTY }

/** Read-only fusion. An unreadable stack is not a vacancy; conflicting evidence stays unknown. */
object OneWinSeatPresencePolicy {
    fun classify(positiveStack: Boolean, zeroStackWithName: Boolean,
                 emptyText: Boolean, vacancyArrow: Boolean): OneWinSeatPresence? {
        val occupied = positiveStack || zeroStackWithName
        val empty = emptyText || vacancyArrow
        return when {
            occupied && !empty -> OneWinSeatPresence.OCCUPIED
            empty && !occupied -> OneWinSeatPresence.EMPTY
            else -> null
        }
    }

    /** Associate a recognized arrow with a unique measured seat. Coordinates are read-only. */
    fun matchVacancySeats(markers: List<OneWinVacantSeatMarker>,
                          actionBoxes: Map<Int, NormalizedTextBox>): Set<Int> {
        if (actionBoxes.size != 6 || actionBoxes.values.any { !it.valid() }) return emptySet()
        val assigned = mutableListOf<Int>()
        for (marker in markers) {
            if (OneWinVacantSeatGeometry.slotFor(marker) == null) continue
            val box = marker.bounds
            val matches = actionBoxes.filterValues {
                kotlin.math.abs(it.centerX() - box.centerX()) <= 125 &&
                    kotlin.math.abs(it.centerY() - box.centerY()) <= 135
            }.keys
            matches.singleOrNull()?.let { assigned.add(it) }
        }
        return assigned.groupingBy { it }.eachCount().filterValues { it == 1 }.keys
    }
}

data class OneWinExitSeatObservation(
    val packageName: String,
    val epoch: Long,
    val window: Long,
    val frameSequence: Long,
    val atMs: Long,
    val heroSeat: Int,
    val seats: Map<Int, OneWinSeatPresence>,
    val expectedSeats: Int
) {
    val occupied: Int get() = seats.values.count { it == OneWinSeatPresence.OCCUPIED }
    fun complete(): Boolean =
        packageName.isNotBlank() && epoch >= 0 && window >= 0 &&
        frameSequence > 0 && atMs >= 0 && heroSeat in 0..9 &&
        expectedSeats in 2..10 && seats.size == expectedSeats && heroSeat in seats &&
        seats[heroSeat] == OneWinSeatPresence.OCCUPIED &&
        seats.keys.all { it in 0..9 }
}

/**
 * Screen-only evidence for non-wager navigation. A missing card, an auto-fold,
 * a single "show cards" button or a quiet action strip is NOT completion.
 * The recording shows "Победитель" + "Открыть карты", or the two separate
 * result controls "Скрыть карты при выигрыше" and "Открыть карты".
 */
object OneWinScreenRoundEndCue {
    fun positive(lines: List<PositionedOcrLine>): Boolean {
        val valid = lines.filter { it.box.valid() }
        fun norm(s: String) = s.trim().lowercase().replace(Regex("""\s+"""), " ")
        val lower = valid.filter { it.box.centerY() in 900..995 }
        val open = lower.any { norm(it.text) in setOf("открыть карты", "show cards") }
        val hide = lower.any { norm(it.text) in setOf("скрыть карты при выигрыше", "hide winning cards") }
        val winner = valid.any { it.box.centerY() in 150..880 &&
            norm(it.text) in setOf("победитель", "winner") }
        val conflicting = lower.any { line ->
            val s = norm(line.text)
            s in setOf("фолд", "чек", "колл", "рейз", "ставка", "fold", "check", "call", "raise", "bet",
                "мин", "макс", "1/2") ||
                s.startsWith("подтвердить") || s.startsWith("колл ") ||
                s.contains("уравнять любую") || s.contains("уравнять все ставки")
        }
        return open && (hide || winner) && !conflicting
    }
}

/** Separate screen-only exit proof. It NEVER creates a HandStateSnapshot or a wager. */
class OneWinScreenExitEvidenceGate {
    private var first: OneWinExitSeatObservation? = null
    private var previous: OneWinExitSeatObservation? = null
    private var count = 0
    private var endHand: String? = null
    private var endFrame: Long = -1L
    private var endAt: Long = -1L
    private var approved: OneWinExitSeatObservation? = null

    @Synchronized fun reset() {
        first = null; previous = null; count = 0
        endHand = null; endFrame = -1L; endAt = -1L; approved = null
    }

    @Synchronized fun inspect(sample: OneWinExitSeatObservation?, hand: String?,
                              endCue: Boolean, nowMs: Long, stopped: Boolean,
                              actionPending: Boolean): Boolean {
        approved = null
        if (sample == null || !sample.complete() || sample.occupied !in 1..3 ||
            stopped || actionPending || hand.isNullOrBlank() ||
            nowMs - sample.atMs !in 0L..1_500L) { reset(); return false }
        val p = previous
        val same = p != null && p.packageName == sample.packageName &&
            p.epoch == sample.epoch && p.window == sample.window && p.heroSeat == sample.heroSeat &&
            p.seats == sample.seats && sample.frameSequence > p.frameSequence &&
            sample.atMs - p.atMs in 900L..4_000L
        if (!same) {
            reset()
            first = sample
        }
        previous = sample
        count++
        val confirmedEnd = endCue && endHand == hand &&
            sample.frameSequence > endFrame && sample.atMs - endAt in 250L..4_000L
        if (endCue) {
            endHand = hand
            endFrame = sample.frameSequence
            endAt = sample.atMs
        } else {
            endHand = null; endFrame = -1L; endAt = -1L
        }
        if (count >= 3 && sample.atMs - requireNotNull(first).atMs >= 2_400L && confirmedEnd) {
            approved = sample
            return true
        }
        return false
    }

    @Synchronized fun permitsCurrent(packageName: String, epoch: Long, window: Long,
                                      frame: Long, nowMs: Long): Boolean {
        val p = approved ?: return false
        return p.packageName == packageName && p.epoch == epoch && p.window == window &&
            p.frameSequence == frame && nowMs - p.atMs in 0L..1_500L
    }
}

/** Require repeated exact occupancy, fresh source and VERIFIED non-playing stage. */
class OneWinTableExitEvidenceGate {
    private var initial: OneWinExitSeatObservation? = null
    private var previous: OneWinExitSeatObservation? = null
    private var matches = 0

    fun reset() { initial = null; previous = null; matches = 0 }

    @Synchronized fun inspect(
        sample: OneWinExitSeatObservation?,
        stage: HandStateSnapshot,
        nowMs: Long,
        stopped: Boolean,
        actionPending: Boolean
    ): Boolean {
        if (sample == null || !sample.complete() || stopped || actionPending ||
            !stage.trustworthyNow ||
            stage.stage !in setOf(HandStage.WAITING, HandStage.FINISHED) ||
            sample.occupied > 3 || sample.occupied < 1 ||
            nowMs < sample.atMs || nowMs - sample.atMs > 1_500L
        ) { reset(); return false }
        val p = previous
        if (p == null || p.packageName != sample.packageName ||
            p.epoch != sample.epoch || p.window != sample.window ||
            p.heroSeat != sample.heroSeat || p.seats != sample.seats ||
            sample.frameSequence <= p.frameSequence ||
            sample.atMs - p.atMs !in 900L..4_000L) {
            initial = sample
            previous = sample
            matches = 1
            return false
        }
        previous = sample
        matches++
        return matches >= 3 && sample.atMs - requireNotNull(initial).atMs >= 2_400L
    }
}

/**
 * Re-read policy for UNKNOWN/OCR failures: never convert a poor reading into
 * gesture permission, but keep observing fresh frames at a bounded cadence.
 * There is no maximum retry count; STOP or lost session permission cancels.
 */
class OneWinExitRecognitionRetryPolicy(
    private val minimumDelayMs: Long = 1_300L,
    private val maximumDelayMs: Long = 8_000L
) {
    var inconclusiveFrames: Int = 0
        private set
    var nextReadAtMs: Long = 0L
        private set

    fun reset() {
        inconclusiveFrames = 0
        nextReadAtMs = 0L
    }

    fun mayRead(nowMs: Long): Boolean =
        nowMs >= 0L && nowMs >= nextReadAtMs

    fun observe(nowMs: Long, recognized: Boolean) {
        if (nowMs < 0L) return
        inconclusiveFrames = if (recognized) 0
            else (inconclusiveFrames + 1).coerceAtMost(1_000_000)
        val shift = (inconclusiveFrames - 1).coerceIn(0, 3)
        val delay = if (recognized) minimumDelayMs
            else (minimumDelayMs * (1L shl shift)).coerceAtMost(maximumDelayMs)
        nextReadAtMs = nowMs + delay
    }
}

/**
 * Exact menu OCR, not inferred coordinates. The owner screenshot shows the
 * left drawer contains 'Покинуть игру', 'Касса', 'Настройки', 'Назад в лобби'.
 */
/** Exact, individually localized Yes/No controls of the exit confirmation modal. */
data class OneWinExitConfirmationDialog(
    val yesBox: NormalizedTextBox,
    val noBox: NormalizedTextBox
)

object OneWinTableExitMenuParser {
    private fun norm(s: String): String = s.trim().lowercase().replace(Regex("""\s+"""), " ")
    fun leaveButton(lines: List<PositionedOcrLine>): NormalizedTextBox? {
        val left = lines.filter { it.box.valid() && it.box.centerX() in 35..525 }
        val target = left.filter {
            norm(it.text) == "покинуть игру" &&
                it.box.centerY() in 95..280 &&
                it.box.right - it.box.left in 60..460
        }
        val support = left.any {
            norm(it.text) in setOf("касса", "настройки", "настройки стола", "назад в лобби")
        }
        return target.singleOrNull()?.box?.takeIf { support }
    }

    /**
     * After 'Покинуть игру', 1win asks:
     * 'Вы уверены, что хотите закрыть стол?' with No on the left and
     * Yes on the right. Never tap Yes from an isolated 'Да' OCR fragment.
     * All three labels must belong to one central dialog on THIS frame.
     */
    fun confirmationDialog(lines: List<PositionedOcrLine>): OneWinExitConfirmationDialog? {
        val valid = lines.filter { it.box.valid() && it.text.isNotBlank() }
        val questionLines = valid.filter {
            it.box.centerX() in 120..900 && it.box.centerY() in 435..555 &&
                it.text.length in 2..80
        }.sortedWith(compareBy<PositionedOcrLine> { it.box.centerY() }
            .thenBy { it.box.centerX() })
        fun normalizedQuestion(text: String): String =
            norm(text).replace(Regex("""[^\p{L}\p{N}\s]"""), "")
                .replace(Regex("""\s+"""), " ").trim()
        val question = normalizedQuestion(questionLines.joinToString(" ") { it.text })
        if (question != "вы уверены что хотите закрыть стол") return null
        val choices = valid.filter { it.box.centerY() in 525..650 &&
            it.box.right - it.box.left in 8..240 }
        val yes = choices.filter {
            norm(it.text) == "да" && it.box.centerX() in 510..940
        }.singleOrNull()?.box ?: return null
        val no = choices.filter {
            norm(it.text) == "нет" && it.box.centerX() in 60..500
        }.singleOrNull()?.box ?: return null
        if (yes.centerX() <= no.centerX() + 100 ||
            kotlin.math.abs(yes.centerY() - no.centerY()) > 38 ||
            yes.centerY() <= questionLines.maxOf { it.box.centerY() }) return null
        return OneWinExitConfirmationDialog(yes, no)
    }

    fun lobbyVisible(lines: List<PositionedOcrLine>): Boolean {
        val upper = lines.filter { it.box.valid() && it.box.centerY() in 25..215 }
        val header = upper.any {
            val t = norm(it.text)
            t == "кэш-игры" || t == "cash games"
        }
        val tableCount = upper.any {
            Regex("""^\d{1,3}\s*(?:столы|столов|tables)$""")
                .matches(norm(it.text))
        }
        return header && tableCount && leaveButton(lines) == null
    }
}
