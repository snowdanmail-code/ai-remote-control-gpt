package com.example.airemote

import android.content.Context

/** Operator-facing explanation only; no authorization or game-control capability. */
internal object CurrentGameStateText {
    fun seatingStatus(): String {
        val phase = OnDeviceOneWinPreSeatScanner.current().phase
        val verified = FrameStore.windowOrigin?.let {
            OnDeviceOneWinPreSeatScanner.verifiedSeatedIn(it)
        } == true
        return "Посадка: " + if (verified) "ПОДТВЕРЖДЕНА" else "НЕ ПОДТВЕРЖДЕНА ($phase)"
    }

    fun describe(context: Context, now: Long): String {
        fun line(state: String, wait: String) = "Состояние: $state, жду: $wait"
        if (OperatorStopStore.isStopped(context)) return line("STOP","ARM оператора")
        if (!FrameStore.isCapturing) return line("нет захвата",
            CaptureEndNotice.message(context)?.let { "$it; восстанови захват" } ?: "MediaProjection")
        if (!LiveGamePermissionGate.permitted()) return line("захват","разрешение сессии")
        val origin = FrameStore.windowOrigin
        val phase = OnDeviceOneWinPreSeatScanner.current().phase
        val lobby = OnDeviceCashLobbySelection.status()
        if (OnDeviceCashLobbySelection.scanning()) {
            val seen = OnDeviceOneWinCashLobby.latest()
            if (seen == null || now-seen.confirmedAtMs !in 0L..6000L)
                return line("поиск лобби","открой Кэш-Игры 1win; закрой сторонние окна, если они видны")
            return line("поиск лобби",lobby.message)
        }
        if (phase in setOf(OneWinPreSeatPhase.WAITING_BUYIN,OneWinPreSeatPhase.BUYIN_RECHECK,
                OneWinPreSeatPhase.BUYIN_VERIFIED,OneWinPreSeatPhase.MIN_TAP_PENDING,
                OneWinPreSeatPhase.WAITING_MIN_RECHECK,OneWinPreSeatPhase.OK_TAP_PENDING))
            return line("бай-ин",OnDeviceOneWinPreSeatScanner.current().description)
        if (origin != null && OnDeviceOneWinPreSeatScanner.verifiedSeatedIn(origin))
            return line("посадка подтверждена",OnDeviceAutonomousRuntime.readiness(context))
        val cards = FrameStore.cardConsensus.current(now)
        if (cards != null && cards.captureEpoch == FrameStore.captureEpoch && cards.hole.size == 2)
            return line("видны карты HERO","независимое подтверждение посадки; Посадка=$phase")
        return line("экран не подтверждён","открой Кэш-Игры или игровой стол; закрой кассу/пополнение и другие окна")
    }
}
