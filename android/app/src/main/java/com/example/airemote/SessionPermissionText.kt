package com.example.airemote

/** Read-only presentation; does not grant or change any permissions. */
internal object SessionPermissionText {
    fun render(stopped: Boolean, permitted: Boolean, capturing: Boolean,
               boundToCapture: Boolean, accessibility: Boolean): String {
        val status = when {
            stopped -> "НЕТ — STOP"
            !permitted -> "НЕТ — управление не разрешено"
            !accessibility -> "НЕАКТИВНО — служба управления отключена"
            !capturing -> "ВЫДАНО — ожидается захват"
            !boundToCapture -> "НЕАКТИВНО — нет привязки к текущему захвату"
            else -> "АКТИВНО — привязано к текущему захвату"
        }
        return "Разрешение сессии: $status"
    }
}
