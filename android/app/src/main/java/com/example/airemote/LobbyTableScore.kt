package com.example.airemote

/** Read-only evaluation; scores are heuristics, not predicted winnings. */
object LobbyTableScore {
    data class Profile(val hands: Int, val vpip: Int, val pfr: Int,
        val aggressionPercent: Int, val stackBb: Int?)
    data class Row(val id: String, val occupied: Int, val seats: Int,
        val sb: Long, val bb: Long, val min: Long, val max: Long,
        val averagePot: Long?, val flopPercent: Int? = null,
        val waiting: Int? = null, val profiles: List<Profile> = emptyList())
    data class Result(val id: String, val score: Int?, val buyIn: Long?, val reasons: List<String>)
    const val DEFAULT_MAX_BB = 10_000L

    fun evaluate(row: Row, maxBb: Long = DEFAULT_MAX_BB): Result =
        evaluateInternal(row,maxBb)

    /** Navigation ranking only; an independently checked buy-in remains required. */
    fun evaluateNavigation(row: Row): Result = evaluateInternal(row,null)

    private fun evaluateInternal(row: Row, maxBb: Long?): Result {
        fun reject(reason: String) = Result(row.id,null,null,listOf(reason))
        if (row.id.isBlank() || row.seats !in 2..10 || row.occupied !in 0..row.seats)
            return reject("INVALID_ROW")
        if (row.sb <= 0 || row.bb <= row.sb) return reject("INVALID_BLIND_ORDER")
        if (maxBb != null && (maxBb !in 1..100_000 || row.bb > maxBb ||
                row.sb != row.bb/2 + row.bb%2))
            return reject("INVALID_OR_HIGH_BLINDS")
        if (row.min <= 0 || row.max < row.min || row.min < row.bb ||
            (maxBb != null && row.max/row.bb > 1000))
            return reject("INVALID_BUY_IN_RANGE")
        if (row.occupied < 2) return reject("TOO_FEW_PLAYERS")
        if (row.occupied == row.seats) return reject("NO_VACANCY")
        var score = 0
        val reasons = mutableListOf<String>()
        fun add(name: String, value: Int) { score += value; reasons.add("$name=$value") }
        add("OCCUPANCY",row.occupied*60/row.seats)
        add("VACANCIES",minOf(row.seats-row.occupied,2)*3)
        val average = row.averagePot?.takeIf { it >= 0 && it/row.bb <= 1000 }
        if (average != null) add("AVERAGE_POT_BB",minOf(average/row.bb,20).toInt())
        else reasons.add("AVERAGE_POT_UNKNOWN")
        val flop = row.flopPercent?.takeIf { it in 0..100 }
        if (flop != null) add("FLOP_PERCENT",flop/5) else reasons.add("FLOP_UNKNOWN")
        val waiting = row.waiting?.takeIf { it in 0..100 }
        if (waiting != null) add("WAITING",-minOf(waiting,10)*3) else reasons.add("WAITING_UNKNOWN")
        val valid = row.profiles.takeIf { it.size <= row.occupied }.orEmpty().filter {
            it.hands >= 30 && it.vpip in 0..100 && it.pfr in 0..it.vpip &&
                it.aggressionPercent in 0..100
        }
        if (valid.isEmpty()) reasons.add("PROFILES_UNKNOWN")
        else {
            // Only table-bound, current samples may be supplied by caller.
            add("PASSIVE_PROFILE",valid.count { it.vpip-it.pfr >= 15 && it.aggressionPercent <= 30 }*8)
            add("AGGRESSIVE_PROFILE",-valid.count { it.aggressionPercent >= 60 }*8)
            val depths = valid.mapNotNull { it.stackBb?.takeIf { bb -> bb in 1..1000 } }
            if (depths.isNotEmpty()) add("OBSERVED_DEPTH",minOf(depths.sum()/depths.size,100)/10)
            else reasons.add("STACK_DEPTH_UNKNOWN")
        }
        reasons.add("MINIMUM_BUY_IN")
        return Result(row.id,score,row.min,reasons)
    }

    fun rank(rows: List<Row>, maxBb: Long = DEFAULT_MAX_BB): List<Result> =
        rows.map { evaluate(it,maxBb) }.sortedWith(
            compareByDescending<Result> { it.score ?: Int.MIN_VALUE }.thenBy { it.id })

    enum class Transition { STAY, CONSIDER_SWITCH, RECOVER, WAIT_FOR_EFFECT }
    fun rotation(currentScore: Int?, nextScore: Int?, completedHands: Int,
        elapsedMs: Long, seatLostOrClosed: Boolean, pendingEffect: Boolean,
        minHands: Int = 30, minImprovement: Int = 15,
        cooldownMs: Long = 300_000): Transition {
        if (pendingEffect) return Transition.WAIT_FOR_EFFECT
        if (seatLostOrClosed) return Transition.RECOVER
        if (minHands < 1 || minImprovement < 1 || cooldownMs < 0 ||
            completedHands < minHands || elapsedMs < cooldownMs ||
            currentScore == null || nextScore == null) return Transition.STAY
        return if (nextScore.toLong()-currentScore >= minImprovement) Transition.CONSIDER_SWITCH
        else Transition.STAY
    }
}
