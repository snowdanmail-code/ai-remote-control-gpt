package com.example.airemote

internal enum class OneWinWaitBigBlindResult { UNAVAILABLE, ALREADY_OFF, CLICK_SENT, STILL_ON }

internal object OneWinWaitBigBlindControl {
    private val whitespace = Regex("\\s+")
    fun matches(label: CharSequence?): Boolean {
        val normalized = label?.toString()?.lowercase()?.trim()?.replace(whitespace, " ")
        return normalized in setOf("дождаться бб", "дождаться большого блайнда",
            "ждать бб", "wait for bb", "wait for big blind", "wait for the big blind")
    }
}
