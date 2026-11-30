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

    @Test fun threeIsolatedScenariosMustPassOnAndroid() {
        val context = instrumentation.targetContext
        assertTrue("Clean test installation must have STOP enabled", OperatorStopStore.isStopped(context))
        assertTrue("Screen capture must be off", !FrameStore.isCapturing)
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
