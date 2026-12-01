package com.example.airemote

import android.Manifest
import android.app.Activity
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SnowdenCaptureDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val logTag = "SnowdenCapture"

    private fun await(milliseconds: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + milliseconds
        do {
            if (condition()) return true
            SystemClock.sleep(125)
        } while (SystemClock.elapsedRealtime() < end)
        return false
    }

    private fun shownButtons(view: View): List<Button> = when {
        !view.isShown -> emptyList()
        view is Button -> listOf(view)
        view is ViewGroup -> (0 until view.childCount).flatMap { shownButtons(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun click(activity: Activity, label: String) {
        instrumentation.runOnMainSync {
            val buttons = shownButtons(activity.window.decorView)
            val target = buttons.singleOrNull { it.text.toString().startsWith(label, ignoreCase = true) }
                ?: error("Missing control $label · ${buttons.map { it.text }}")
            check(target.performClick())
        }
        instrumentation.waitForIdleSync()
    }

    private fun descendant(node: AccessibilityNodeInfo, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (matches(node)) return node
        return (0 until node.childCount).firstNotNullOfOrNull { index ->
            node.getChild(index)?.let { descendant(it, matches) }
        }
    }

    private fun consentClick(node: AccessibilityNodeInfo): Boolean =
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK) ||
            node.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true

    private fun approveTestDisplay() {
        assertTrue("Android's own consent dialog must be visible", await(12_000) {
            automation.rootInActiveWindow?.packageName?.toString() == "com.android.systemui"
        })
        val first = checkNotNull(automation.rootInActiveWindow)
        val selector = descendant(first) {
            it.className?.toString() == "android.widget.Spinner" ||
                it.text?.toString()?.equals("A single app", ignoreCase = true) == true
        }
        if (selector != null) {
            check(consentClick(selector))
            assertTrue("The system must offer the entire test display", await(5_000) {
                val root = automation.rootInActiveWindow ?: return@await false
                val option = descendant(root) {
                    val text = it.text?.toString().orEmpty()
                    text.contains("entire screen", true) || text.contains("full screen", true)
                }
                option != null && consentClick(option)
            })
        }
        assertTrue("Confirm using the genuine signed Android system dialog", await(5_000) {
            val root = automation.rootInActiveWindow ?: return@await false
            if (root.packageName?.toString() != "com.android.systemui") return@await false
            val approve = descendant(root) {
                val id = it.viewIdResourceName.orEmpty()
                val text = it.text?.toString().orEmpty()
                id == "android:id/button1" || text.equals("Start now", true) ||
                    text.equals("Start recording", true) || text.equals("Start sharing", true)
            }
            approve != null && consentClick(approve)
        })
    }

    private fun shot(name: String) {
        val folder = File(context.cacheDir, "snowden-ui-evidence")
        check(folder.isDirectory || folder.mkdirs())
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("screencap -p")).use { input ->
            File(folder, "$name.png").outputStream().use { output -> input.copyTo(output) }
        }
    }

    private fun launch(): Activity = instrumentation.startActivitySync(
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
            .use { it.bufferedReader().readText() }

    private fun checkLandscapeStop() {
        shell("wm density 420")
        try {
            assertTrue("Emulator density must be overridden", "Override density: 420" in shell("wm density"))
            check(automation.setRotation(UiAutomation.ROTATION_FREEZE_90))
            val landscape = launch()
            try {
                assertTrue("Application and STOP must be visible on the landscape display", await(10_000) {
                    val root = automation.rootInActiveWindow ?: return@await false
                    if (root.packageName?.toString() != context.packageName) return@await false
                    val window = Rect().also(root::getBoundsInScreen)
                    val stop = descendant(root) { it.text?.toString()?.startsWith("STOP  ·") == true }
                        ?: return@await false
                    val bounds = Rect().also(stop::getBoundsInScreen)
                    window.width() > window.height() && !bounds.isEmpty && window.contains(bounds)
                })
                val root = checkNotNull(automation.rootInActiveWindow)
                val stop = checkNotNull(descendant(root) { it.text?.toString()?.startsWith("STOP  ·") == true })
                assertTrue("STOP must remain clickable", consentClick(stop))
                assertTrue("STOP persisted after display reconfiguration",
                    OperatorStopStore.isStopped(context) && !FrameStore.isCapturing)
                android.util.Log.i(logTag, "Landscape 420 dpi: STOP remains visible and persisted")
                shot("landscape-stop")
            } finally {
                instrumentation.runOnMainSync { landscape.finish() }
            }
        } finally {
            automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
            shell("wm density reset")
        }
    }

    @Test fun platformConsentDeliversFramesAndStopReleasesTheCapture() {
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val activity = launch()
        try {
            click(activity, "Настройки")
            click(activity, "Сессия и защита")
            click(activity, "РАЗРЕШИТЬ НОВУЮ СЕССИЮ")
            click(activity, "Захват и OCR")
            click(activity, "Начать захват экрана")
            approveTestDisplay()
            assertTrue("MediaProjection did not deliver images · ${FrameStore.captureError}", await(15_000) {
                FrameStore.isCapturing && FrameStore.receivedImages > 0
            })
            android.util.Log.i(logTag, "MediaProjection delivered images: ${FrameStore.receivedImages}")
            shot("projection-active")
            click(activity, "STOP  ·  Прекратить все действия")
            assertTrue("STOP must clear capture and stale frames", await(10_000) {
                OperatorStopStore.isStopped(context) && !FrameStore.isCapturing && FrameStore.latest == null
            })
            android.util.Log.i(logTag, "STOP cleared the active projection and frame store")
            shot("projection-stopped")
        } catch (failure: Throwable) {
            shot("projection-failure")
            throw failure
        } finally {
            instrumentation.runOnMainSync {
                OperatorStopStore.stop(context)
                context.stopService(Intent(context, CaptureService::class.java))
                activity.finish()
            }
        }
        checkLandscapeStop()
    }
}
