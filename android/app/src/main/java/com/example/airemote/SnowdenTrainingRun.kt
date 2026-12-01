package com.example.airemote

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/** Heads-up exercise with fixed bet sizes and a scripted opponent. All chips are virtual. */
internal class SnowdenTrainingHand(seed: Int) {
    enum class Street(val title: String, val cardCount: Int, val bet: Int) {
        PREFLOP("Префлоп", 0, 10), FLOP("Флоп", 3, 20), TURN("Тёрн", 4, 30),
        RIVER("Ривер", 5, 40)
    }

    data class Step(val street: Street, val action: LiveAction, val committed: Int)
    data class Result(val change: Int, val showdown: Boolean)

    private val random = Random(seed)
    private val deck = "23456789TJQKA".flatMap { rank ->
        "cdhs".map { suit -> "$rank$suit" }
    }.shuffled(random)
    private val openingBets = Street.entries.map { if (random.nextBoolean()) it.bet else 0 }
    val hero = deck.take(2)
    val opponent = deck.subList(2, 4)
    private val fullBoard = deck.subList(4, 9)

    private var index = 0
    private var heroPaid = 10
    private var opponentPaid = 10 + openingBets.first()
    private val history = mutableListOf<Step>()
    var result: Result? = null
        private set

    val street: Street get() = Street.entries[index]
    val board: List<String> get() = fullBoard.take(street.cardCount)
    val pot: Int get() = heroPaid + opponentPaid
    val call: Int get() = openingBets[index]
    val actions: Set<LiveAction> get() =
        if (result != null) emptySet()
        else if (call == 0) setOf(LiveAction.CHECK, LiveAction.BET)
        else setOf(LiveAction.CALL, LiveAction.FOLD, LiveAction.RAISE)

    fun prompt(id: String): String =
        "Choose the best legal action in this heads-up Texas Hold'em exercise with virtual chips. " +
            "Both players started with a 10 chip ante. The scripted opponent calls any bet or raise. " +
            "BET commits bet_or_raise_increment. RAISE commits to_call plus that increment. " +
            "Return exactly one JSON object with the keys id and action. Copy id. " +
            JSONObject().put("id", id).put("street", street.name).put("hero", JSONArray(hero))
                .put("board", JSONArray(board)).put("pot", pot).put("to_call", call)
                .put("bet_or_raise_increment", street.bet)
                .put("actions", JSONArray(actions.map { it.name }))
                .put("prior_actions", JSONArray(history.map {
                    JSONObject().put("street", it.street.name).put("action", it.action.name)
                        .put("hero_committed", it.committed)
                }))

    fun apply(action: LiveAction): Step? {
        if (action !in actions) return null
        val increment = if (action == LiveAction.BET || action == LiveAction.RAISE) street.bet else 0
        val committed = when (action) {
            LiveAction.CALL, LiveAction.RAISE -> call + increment
            LiveAction.BET -> increment
            else -> 0
        }
        val step = Step(street, action, committed)
        history += step
        if (action == LiveAction.FOLD) {
            result = Result(-heroPaid, false)
            return step
        }
        heroPaid += committed
        opponentPaid += increment
        if (street != Street.RIVER) {
            index++
            opponentPaid += openingBets[index]
            return step
        }
        val ownHand = PokerMath.evaluate((hero + fullBoard).map(PokerCard::parse))
        val rivalHand = PokerMath.evaluate((opponent + fullBoard).map(PokerCard::parse))
        val award = when {
            ownHand > rivalHand -> pot
            ownHand < rivalHand -> 0
            else -> pot / 2
        }
        result = Result(award - heroPaid, true)
        return step
    }
}

/** STOP invalidates the current turn before any later network callback can apply an action. */
internal object SnowdenTrainingRun {
    private var active: String? = null
    const val MAX_REPLY_MS = 45_000L

    @Synchronized fun start(): String = UUID.randomUUID().toString().also { active = it }

    @Synchronized fun cancel(id: String? = null) {
        if (id == null || active == id) active = null
    }

    @Synchronized fun isActive(id: String): Boolean = active == id

    @Synchronized fun consume(
        id: String, raw: String?, elapsedMs: Long, allowed: Set<LiveAction>
    ): LiveAction? {
        if (active != id) return null
        active = null
        if (elapsedMs !in 0L..MAX_REPLY_MS || raw == null || raw.length !in 2..256) return null
        val text = raw.trim()
        if (!text.startsWith('{') || !text.endsWith('}')) return null
        val value = try { JSONObject(text) } catch (_: Exception) { return null }
        if (value.length() != 2 || value.opt("id") != id) return null
        return allowed.firstOrNull { it.name == value.opt("action") }
    }
}
