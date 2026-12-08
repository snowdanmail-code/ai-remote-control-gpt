package com.example.airemote

import android.app.Activity
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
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

    private val automation by lazy {
        instrumentation.getUiAutomation(
            UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES or
                UiAutomation.FLAG_DONT_USE_ACCESSIBILITY)
    }

    private fun captureScreen(name: String) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(400L)
        val folder = File(instrumentation.targetContext.cacheDir, "snowden-ui-evidence")
        check(folder.isDirectory || folder.mkdirs())
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("screencap -p")).use { input ->
            File(folder, "$name.png").outputStream().use { output -> input.copyTo(output) }
        }
    }

    private fun logAccessibilityState() {
        val commands = listOf("dumpsys accessibility", "logcat -d -t 120 -s AndroidRuntime AccessibilityManagerService AccessibilityService")
        for (command in commands) {
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { stream ->
                stream.bufferedReader().useLines { lines ->
                    lines.take(150).forEach { android.util.Log.i("Code104Lab", it) }
                }
            }
        }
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
            assertTrue("One-step launch entry is visible",
                home.count { it == "Выбрать приложение и запустить" } == 1)
            assertTrue("Home must not expose specialist controls: $home",
                home.none { it.startsWith("1WIN") || it.startsWith("АНАЛИЗ ИГРЫ") })
            captureScreen("home")
            navigate(activity, "Настройки")
            captureScreen("settings")
            val categories = listOf("ChatGPT", "Захват и распознавание", "Память и данные",
                "Система и безопасность", "Внешний вид")
            val settings = buttonLabels(activity)
            assertTrue("Settings must show exactly five collapsed categories: $settings",
                categories.all { name -> settings.count { it == "$name  ▾" } == 1 } &&
                    settings.size == 9)
            navigate(activity, "Система и безопасность  ▾")
            assertTrue(buttonLabels(activity).contains("Система и безопасность  ▴"))
            navigate(activity, "ChatGPT  ▾")
            val expanded = buttonLabels(activity)
            assertTrue("Only one section may be expanded: $expanded",
                expanded.count { it.endsWith("▴") } == 1 &&
                    expanded.contains("ChatGPT  ▴") &&
                    expanded.contains("Система и безопасность  ▾"))
            navigate(activity, "Журнал")
            captureScreen("journal")
            assertTrue(buttonLabels(activity).count { it == "Экспорт отчёта (JSON)" } == 1)
            val oldOverlay = OnDeviceOperatorLiveTrace.overlayEnabled(context)
            val overlayLabel = if (oldOverlay) "ВЫКЛЮЧИТЬ МИНИ-ЖУРНАЛ ФАКТОВ"
                else "ПОКАЗЫВАТЬ МИНИ-ЖУРНАЛ ФАКТОВ"
            navigate(activity, overlayLabel)
            assertTrue("Journal preference must change", OnDeviceOperatorLiveTrace.overlayEnabled(context) != oldOverlay)
            val newLabel = if (oldOverlay) "ПОКАЗЫВАТЬ МИНИ-ЖУРНАЛ ФАКТОВ"
                else "ВЫКЛЮЧИТЬ МИНИ-ЖУРНАЛ ФАКТОВ"
            navigate(activity, newLabel)
            assertTrue("Journal preference must restore", OnDeviceOperatorLiveTrace.overlayEnabled(context) == oldOverlay)
            navigate(activity, "Главная")
            val trainingMonitor = instrumentation.addMonitor(SnowdenTrainingActivity::class.java.name, null, false)
            try {
                navigate(activity, "Начать учебную сессию")
                val training = checkNotNull(trainingMonitor.waitForActivityWithTimeout(5_000L))
                try {
                    captureScreen("training")
                    val before = context.getSharedPreferences("snowden_training", Context.MODE_PRIVATE)
                        .getLong("hands", 0)
                    assertTrue("No account should be authorized on a clean emulator",
                        !ChatGptCloudBridge.planUsageAuthorized(context))
                    navigate(training, "Раздать и запросить ходы ChatGPT")
                    assertTrue("Training must explain a blocked model request",
                        await(5_000L) { visibleText(training).contains("Подключите ChatGPT") })
                    assertTrue("A blocked model request must leave completed hands intact",
                        context.getSharedPreferences("snowden_training", Context.MODE_PRIVATE)
                            .getLong("hands", 0) == before)
                } finally { instrumentation.runOnMainSync { training.finish() } }
            } finally {
                instrumentation.removeMonitor(trainingMonitor)
            }
            val stop = "STOP  ·  Прекратить все действия"
            assertTrue("The main console did not regain focus after exiting training",
                await(10_000L) { buttonLabels(activity).contains(stop) })
            navigate(activity, stop)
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

    private fun withReboundAccessibility(context: Context, run: () -> Unit) {
        val key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        val enabledKey = Settings.Secure.ACCESSIBILITY_ENABLED
        val resolver = context.contentResolver
        val component = ComponentName(context, LiveGestureAccessibilityService::class.java)
        val old = Settings.Secure.getString(resolver, key)
        val oldEnabled = Settings.Secure.getInt(resolver, enabledKey, 0)
        val other = old.orEmpty().split(':').filter {
            it.isNotBlank() && ComponentName.unflattenFromString(it) != component
        }
        automation.adoptShellPermissionIdentity(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        try {
            // Instrumentation force-stops the target process before the test starts.
            // Toggle the service after that stop so Android binds this process again.
            check(Settings.Secure.putString(resolver, key, other.joinToString(":")))
            check(await(10_000) { LiveForegroundProbe.activeService() == null })
            check(Settings.Secure.putString(resolver, key, (other + component.flattenToString()).joinToString(":")))
            check(Settings.Secure.putInt(resolver, enabledKey, 1))
            val bound = await(20_000) { LiveForegroundProbe.activeService() != null }
            if (!bound) logAccessibilityState()
            assertTrue("Android did not bind the enabled accessibility service", bound)
            run()
        } finally {
            Settings.Secure.putString(resolver, key, old)
            Settings.Secure.putInt(resolver, enabledKey, oldEnabled)
            automation.dropShellPermissionIdentity()
        }
    }

    @Test fun threeIsolatedScenariosMustPassOnAndroid() {
        val context = instrumentation.targetContext
        assertTrue("Clean test installation must have STOP enabled", OperatorStopStore.isStopped(context))
        assertTrue("Screen capture must be off", !FrameStore.isCapturing)
        assertCompactConsole()
        withReboundAccessibility(context) { assertLabScenarios(context) }
        assertCaptureRecoveryAfterRecreation(context)
    }

    private fun assertCaptureRecoveryAfterRecreation(context: Context) {
        val automation = instrumentation.uiAutomation
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            automation.grantRuntimePermission(context.packageName, permission)
        }
        fun recoveryButton(): AccessibilityNodeInfo? =
            automation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Восстановить")
                ?.firstOrNull { it.isClickable && it.text?.toString().equals("Восстановить", ignoreCase = true) }

        try {
            assertTrue("Isolated recovery needs an operator-armed session", OperatorStopStore.armFromOperator(context))
            CaptureEndNotice.record(context, CaptureEndCause.PROJECTION_REVOKED)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                assertTrue("Recovery is offered after projection revocation", await(5_000) { recoveryButton() != null })
                scenario.recreate()
                assertTrue("Recovery survives console recreation", await(5_000) { recoveryButton() != null })
                assertTrue("Recovery button accepts a click",
                    recoveryButton()?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
                assertTrue("A fresh Android consent window opens", await(7_000) {
                    val root = automation.rootInActiveWindow ?: return@await false
                    val pkg = root.packageName?.toString()
                    pkg == "com.android.systemui" || pkg?.contains("permissioncontroller") == true
                })
                assertTrue("Capture stays off before fresh consent", !FrameStore.isCapturing)
                ParcelFileDescriptor.AutoCloseInputStream(
                    automation.executeShellCommand("input keyevent KEYCODE_BACK")).use { it.readBytes() }
                assertTrue("Cancel returns to the operator console", await(5_000) {
                    automation.rootInActiveWindow?.packageName?.toString() == context.packageName
                })
                assertTrue("Cancelling Android consent keeps capture off", !FrameStore.isCapturing)
            }
        } finally {
            CaptureEndNotice.acknowledgeRecovery(context)
            OperatorStopStore.stop(context)
        }
    }

    private fun assertLabScenarios(context: Context) {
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
            captureScreen("lab")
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
