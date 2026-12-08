package com.example.airemote
import org.junit.Assert.assertEquals
import org.junit.Test
class SessionPermissionTextTest {
    @Test fun showsActualPermissionAndCaptureBinding() {
        fun expect(expected: String, stop: Boolean, permit: Boolean,
                   capture: Boolean, bound: Boolean, accessibility: Boolean) =
            assertEquals("Разрешение сессии: $expected",
                SessionPermissionText.render(stop,permit,capture,bound,accessibility))
        expect("НЕТ — STOP",true,true,true,true,true)
        expect("НЕТ — управление не разрешено",false,false,true,false,true)
        expect("НЕАКТИВНО — служба управления отключена",false,true,true,true,false)
        expect("ВЫДАНО — ожидается захват",false,true,false,false,true)
        expect("НЕАКТИВНО — нет привязки к текущему захвату",false,true,true,false,true)
        expect("АКТИВНО — привязано к текущему захвату",false,true,true,true,true)
    }
}
