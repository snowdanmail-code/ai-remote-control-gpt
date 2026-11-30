package com.example.airemote

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/** River spot with one opponent and virtual chips. Only the approved model supplies an action. */
internal class SnowdenTrainingHand(seed: Int) {
    private val deck = "23456789TJQKA".flatMap { rank ->
        "cdhs".map { suit -> "$rank$suit" }
    }.shuffled(Random(seed))
    val hero = deck.take(2)
    val board = deck.subList(2, 7)
    val opponent = deck.subList(7, 9)
    val pot = 100 + (seed and 255)
    val call = 10 + ((seed ushr 8) and 127)

    fun prompt(id: String): String =
        "Choose the best Texas Hold’em action at the river with virtual chips. " +
            "There is one opponent, whose cards are unknown. " +
            "Return only a JSON object with exactly these keys: id, action. " +
            "Copy id and choose CALL or FOLD. Input: " +
            JSONObject().put("id", id).put("hero", JSONArray(hero))
                .put("board", JSONArray(board)).put("pot_before_call", pot).put("call", call)

    fun resolve(action: LiveAction): Int {
        require(action == LiveAction.CALL || action == LiveAction.FOLD)
        if (action == LiveAction.FOLD) return 0
        val ownHand = PokerMath.evaluate((hero + board).map(PokerCard::parse))
        val rivalHand = PokerMath.evaluate((opponent + board).map(PokerCard::parse))
        return when {
            ownHand > rivalHand -> pot
            ownHand < rivalHand -> -call
            else -> (pot + call) / 2 - call
        }
    }
}

/** STOP invalidates the current turn before any later network callback can apply an action. */
internal object SnowdenTrainingRun {
    private var active: String? = null
    private const val MAX_REPLY_MS = 45_000L

    @Synchronized fun start(): String = UUID.randomUUID().toString().also { active = it }

    @Synchronized fun cancel(id: String? = null) {
        if (id == null || active == id) active = null
    }

    @Synchronized fun isActive(id: String): Boolean = active == id

    @Synchronized fun consume(id: String, raw: String?, elapsedMs: Long): LiveAction? {
        if (active != id) return null
        active = null
        if (elapsedMs !in 0L..MAX_REPLY_MS || raw == null || raw.length !in 2..256) return null
        val text = raw.trim()
        if (!text.startsWith('{') || !text.endsWith('}')) return null
        val value = try { JSONObject(text) } catch (_: Exception) { return null }
        if (value.length() != 2 || value.opt("id") != id) return null
        return when (value.opt("action")) {
            "CALL" -> LiveAction.CALL
            "FOLD" -> LiveAction.FOLD
            else -> null
        }
    }
}
