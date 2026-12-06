package com.example.airemote

internal enum class CashLobbyEntrySubmission { BLOCKED, NOT_DISPATCHED, SUBMITTED }

internal class CashLobbyEntryRetry {
    private val failedTables = mutableSetOf<String>()
    private var rejectedAtMs = -1L

    fun reset() {
        failedTables.clear()
        rejectedAtMs = -1L
    }

    fun record(result: CashLobbyEntrySubmission, tableName: String, nowMs: Long): Boolean {
        if (result != CashLobbyEntrySubmission.NOT_DISPATCHED) return false
        failedTables.add(tableName.trim().lowercase())
        rejectedAtMs = nowMs
        return true
    }

    fun fresh(capturedAtMs: Long): Boolean = capturedAtMs > rejectedAtMs

    fun candidates(rows: List<OneWinCashLobbyTable>): List<OneWinCashLobbyTable> =
        rows.filterNot { it.label.trim().lowercase() in failedTables }
}
