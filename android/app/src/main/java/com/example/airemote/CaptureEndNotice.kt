package com.example.airemote

import android.content.Context

internal enum class CaptureEndCause(val label: String, val offerRecovery: Boolean) {
    PROJECTION_REVOKED("Android MediaProjection.onStop: захват отозван; источник не указан (система, кнопка записи или другая запись)",true),
    SERVICE_DESTROYED("Сервис захвата завершён без явного STOP; причина Android не предоставлена",true),
    START_ERROR("Ошибка запуска MediaProjection",true),
    OPERATOR_STOP("Оператор остановил захват",false),
    NOTIFICATION_STOP("STOP из уведомления",false),
    EMERGENCY_STOP("Аварийный STOP",false)
}

internal object CaptureEndNotice {
    private const val PREFS = "capture_end_notice_v1"
    @Synchronized fun record(context: Context, cause: CaptureEndCause) {
        val prefs=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        prefs.edit().putString("cause",cause.name)
            .putBoolean("pending",cause.offerRecovery).apply()
    }
    @Synchronized fun start(context: Context) {
        context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().clear().apply()
    }
    private fun cause(context: Context): CaptureEndCause? =
        context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString("cause",null)
            ?.let { runCatching { CaptureEndCause.valueOf(it) }.getOrNull() }
    fun message(context: Context): String? = cause(context)?.label
    @Synchronized fun recordUnexpectedDestroy(context: Context) {
        if (cause(context)==null) record(context,CaptureEndCause.SERVICE_DESTROYED)
    }
    @Synchronized fun acknowledgeRecovery(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("pending", false).apply()
    }
    @Synchronized fun pendingRecovery(context: Context): String? {
        val prefs=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        if (!prefs.getBoolean("pending",false)) return null
        return cause(context)?.takeIf { it.offerRecovery }?.label
    }
}
