package com.example.airemote

/**
 * Read-only labels for an isolated recorded-frame editor replay.
 * A visible preset is not proof that a control is enabled, or that
 * an editor has a valid independently verified amount.
 */
enum class ReplayWagerPreset { MIN, HALF_POT, POT, MAX, ALL_IN }

data class ReplayPresetToken(val text: String, val x: Int, val y: Int)

data class ReplayPresetPanel(val visible: Set<ReplayWagerPreset>,
    val ambiguous: Boolean, val confirmationRecognized: Boolean) {
    val authorizesGesture: Boolean get() = false
}

object ReplayPresetReader {
    private val labels = mapOf(
        "мин" to ReplayWagerPreset.MIN, "min" to ReplayWagerPreset.MIN,
        "1/2" to ReplayWagerPreset.HALF_POT,
        "банк" to ReplayWagerPreset.POT, "pot" to ReplayWagerPreset.POT,
        "макс" to ReplayWagerPreset.MAX, "max" to ReplayWagerPreset.MAX,
        "all-in" to ReplayWagerPreset.ALL_IN, "олл-ин" to ReplayWagerPreset.ALL_IN,
        "ва-банк" to ReplayWagerPreset.ALL_IN
    )
    private val lanes = mapOf(
        ReplayWagerPreset.MIN to 30..180,
        ReplayWagerPreset.HALF_POT to 150..350,
        ReplayWagerPreset.POT to 320..530,
        ReplayWagerPreset.MAX to 490..690
    )

    internal fun editorTargets(lines: List<PositionedOcrLine>): Map<ReplayWagerPreset, NormalizedTextBox> {
        val bottom = lines.filter { it.box.valid() && it.box.centerY() in 902..995 }
        val targets = bottom.mapNotNull { line ->
            val preset = labels[line.text.trim().lowercase().trimEnd('.')] ?: return@mapNotNull null
            val lane = lanes[preset] ?: return@mapNotNull null
            if (line.box.centerX() !in lane || line.box.right > 665) return emptyMap()
            preset to line.box
        }
        if (targets.size != lanes.size || targets.map { it.first }.toSet() != lanes.keys) return emptyMap()
        return targets.toMap()
    }

    fun read(tokens: List<ReplayPresetToken>): ReplayPresetPanel {
        val seen = linkedSetOf<ReplayWagerPreset>()
        var ambiguous = tokens.size > 150
        var confirmCount = 0
        if (ambiguous) return ReplayPresetPanel(emptySet(), true, false)
        for (token in tokens) {
            if (token.x !in 20..990 || token.y !in 902..995) continue
            val text = token.text.trim().lowercase().trimEnd('.')
            if ((text == "подтвердить" || text == "confirm") && token.x in 665..990)
                confirmCount++
            val preset = labels[text] ?: continue
            val lane = lanes[preset]
            // ALL-IN has not been located in this recording. Its label may
            // be reported as evidence, but MAX must never be renamed ALL-IN.
            if (lane != null && token.x !in lane) {
                ambiguous = true
                continue
            }
            if (!seen.add(preset)) ambiguous = true
        }
        return ReplayPresetPanel(seen.toSet(), ambiguous || confirmCount > 1, confirmCount == 1)
    }
}
