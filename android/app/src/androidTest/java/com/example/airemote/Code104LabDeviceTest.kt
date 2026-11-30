package com.example.airemote

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs only the app's isolated lab on a clean CI Android emulator. */
@RunWith(AndroidJUnit4::class)
class Code104LabDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun await(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return true
            SystemClock.sleep(100)
        }
        return condition()
    }

    private fun textOf(view: View): List<String> {
        val own = if (view is TextView) listOf(view.text.toString()) else emptyList()
        return if (view is ViewGroup) own + (0 until view.childCount).flatMap {
            textOf(view.getChildAt(it))
        } else own
    }

    private fun visibleText(activity: Activity): String {
        var value = ""
        instrumentation.runOnMainSync {
            value = textOf(activity.window.decorView).joinToString("\n")
        }
        return value
    }

    private fun shownButtons(view: View): List<android.widget.Button> {
        if (!view.isShown) return emptyList()
        if (view is android.widget.Button) return listOf(view)
        if (view !is ViewGroup) return emptyList()
        return (0 until view.childCount).flatMap { shownButtons(view.getChildAt(it)) }
    }

    private fun buttonLabels(activity: Activity): List<String> {
        var labels = emptyList<String>()
        instrumentation.runOnMainSync {
            labels = shownButtons(activity.window.decorView).map { it.text.toString() }
        }
        return labels
    }

    // These are in-process navigation callbacks, not a system gesture test.
    // The separate lab below must still receive actual Android input.
    private fun navigate(activity: Activity, label: String) {
        instrumentation.runOnMainSync {
            val buttons = shownButtons(activity.window.decorView)
            val target = buttons.singleOrNull { it.text.toString() == label }
                ?: error("Expected exactly one visible control: $label")
            check(target.performClick()) { "Navigation callback missing: $label" }
        }
        instrumentation.waitForIdleSync()
    }

    private fun assertCompactConsole() {
        val context = instrumentation.targetContext
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        try {
            instrumentation.waitForIdleSync()
            val home = buttonLabels(activity)
            assertTrue("Home must have one diagnostic control: $home",
                home.count { it == "Запустить диагностику" } == 1)
            assertTrue("Home must not expose specialist controls: $home",
                home.none { it.startsWith("1WIN") || it.startsWith("АНАЛИЗ ИГРЫ") })
            navigate(activity, "Настройки")
            val categories = listOf("Сессия и защита", "ChatGPT", "Захват и OCR",
                "Стол и лимиты", "Память и распознавание", "Отчёты")
            val settings = buttonLabels(activity)
            assertTrue("Settings must show exactly six collapsed categories: $settings",
                categories.all { name -> settings.count { it == "$name  ▾" } == 1 } &&
                    settings.size == 10)
            navigate(activity, "Сессия и защита  ▾")
            assertTrue(buttonLabels(activity).contains("Сессия и защита  ▴"))
            navigate(activity, "ChatGPT  ▾")
            val expanded = buttonLabels(activity)
            assertTrue("Only one section may be expanded: $expanded",
                expanded.count { it.endsWith("▴") } == 1 &&
                    expanded.contains("ChatGPT  ▴") &&
                    expanded.contains("Сессия и защита  ▾"))
            navigate(activity, "Журнал")
            val oldOverlay = OnDeviceOperatorLiveTrace.overlayEnabled(context)
            val overlayLabel = if (oldOverlay) "ВЫКЛЮЧИТЬ МИНИ-ЖУРНАЛ ПОВЕРХ ИГРЫ"
                else "ПОКАЗЫВАТЬ МИНИ-ЖУРНАЛ ПОВЕРХ ИГРЫ"
            navigate(activity, overlayLabel)
            assertTrue("Journal preference must change", OnDeviceOperatorLiveTrace.overlayEnabled(context) != oldOverlay)
            val newLabel = if (oldOverlay) "ПОКАЗЫВАТЬ МИНИ-ЖУРНАЛ ПОВЕРХ ИГРЫ"
                else "ВЫКЛЮЧИТЬ МИНИ-ЖУРНАЛ ПОВЕРХ ИГРЫ"
            navigate(activity, newLabel)
            assertTrue("Journal preference must restore", OnDeviceOperatorLiveTrace.overlayEnabled(context) == oldOverlay)
            navigate(activity, "STOP  ·  Прекратить все действия")
            assertTrue("STOP must remain persisted", OperatorStopStore.isStopped(context))
            assertTrue("Capture must remain disabled", !FrameStore.isCapturing)
            android.util.Log.i("Code104Lab", "Console: home, six categories, single expanded section, journal toggle and STOP verified")
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
        instrumentation.waitForIdleSync()
        val restarted = instrumentation.startActivitySync(intent)
        try {
            assertTrue("STOP after activity restart", OperatorStopStore.isStopped(context))
            assertTrue("Home after activity restart", buttonLabels(restarted).contains("Запустить диагностику"))
        } finally {
            instrumentation.runOnMainSync { restarted.finish() }
        }
        instrumentation.waitForIdleSync()
    }

    @Test fun threeIsolatedScenariosMustPassOnAndroid() {
        val context = instrumentation.targetContext
        assertTrue("Clean test installation must have STOP enabled", OperatorStopStore.isStopped(context))
        assertTrue("Screen capture must be off", !FrameStore.isCapturing)
        assertCompactConsole()
        assertTrue("CI must enable the existing accessibility service on its emulator",
            await(15000) { LiveForegroundProbe.activeService() != null })
        val intent = Intent(context, T051ActionLabActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("AUTO_LAB_BATCH", true)
        val activity = instrumentation.startActivitySync(intent)
        try {
            val terminal = await(25000) {
                val text = visibleText(activity)
                text.contains("Результат: PASS") || text.contains("Результат: FAILED") ||
                    text.contains("Результат: STOPPED")
            }
            val actual = visibleText(activity)
            assertTrue("Lab did not finish: $actual", terminal)
            assertTrue("All three isolated scenarios must pass: $actual",
                actual.contains("Результат: PASS · завершено 3/3"))
            assertTrue("STOP must remain enabled", OperatorStopStore.isStopped(context))
            assertTrue("Capture must remain disabled", !FrameStore.isCapturing)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
