package com.example.airemote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** Operator diagnostic run. It reads local state and never arms the external input path. */
internal class SnowdenDiagnosticSuite(
    private val context: Context,
    private val stillSafe: () -> Boolean,
    private val progress: (String) -> Unit,
    private val completed: (Boolean) -> Unit
) {
    private data class Outcome(val status: String, val message: String)
    private data class Step(val id: String, val title: String,
                            val run: ((Outcome) -> Unit) -> Unit)

    private val main = Handler(Looper.getMainLooper())
    private val entries = JSONArray()
    private var currentStep = 0
    private var active = true
    private val steps = listOf(
        Step("access", "Системные разрешения") { done ->
            val access = LiveForegroundProbe.connected()
            val notifications = Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            done(Outcome(if (access && notifications) "PASS" else "ACTION_REQUIRED",
                "Accessibility: $access · уведомления: $notifications"))
        },
        Step("capture", "Захват экрана") { done ->
            done(Outcome("SKIPPED", "Тест MediaProjection требует системного подтверждения отдельного захвата."))
        },
        Step("ocr", "Распознавание учебного изображения") { done ->
            OnDeviceTextRecognition.inspectStructured(ocrSample()) { result ->
                val lines = result.getOrNull()?.lines.orEmpty()
                val text = lines.joinToString(" ") { it.text }
                val recognized = text.contains("CHECK", ignoreCase = true) && text.contains("250")
                done(Outcome(if (recognized) "PASS" else "FAIL",
                    if (recognized) "Распознаны CHECK и 250." else "OCR не подтвердил контрольный текст."))
            }
        },
        Step("sqlite", "SQLite") { done ->
            Thread({
                val result = runCatching {
                    AndroidHandLearningStore(context).use { helper ->
                        helper.readableDatabase.rawQuery("PRAGMA quick_check(1)", null).use { cursor ->
                            cursor.moveToFirst() && cursor.getString(0) == "ok"
                        }
                    }
                }.getOrDefault(false)
                done(Outcome(if (result) "PASS" else "FAIL",
                    if (result) "SQLite quick_check: ok" else "SQLite quick_check не прошёл"))
            }, "snowden-diagnostics-sqlite").start()
        },
        Step("memory", "Память процесса") { done ->
            val runtime = Runtime.getRuntime()
            val used = (runtime.totalMemory() - runtime.freeMemory()) / 1_048_576
            val max = runtime.maxMemory() / 1_048_576
            done(Outcome("MEASURED", "Куча процесса: $used из $max МиБ."))
        },
        Step("sync", "Синхронизация") { done ->
            done(Outcome("SKIPPED", "Для проверки требуется настроенный испытательный сервер FTPS."))
        },
        Step("network", "DNS и HTTPS OpenAI") { done ->
            ChatGptCloudBridge.diagnoseOpenAiNetwork { report ->
                val reachable = report.lines().count { "HTTPS_REACHABLE" in it } == 2
                done(Outcome(if (reachable) "PASS" else "FAIL", report))
            }
        },
        Step("model", "Подключение ChatGPT") { done ->
            if (!ChatGptCloudBridge.planUsageAuthorized(context)) {
                done(Outcome("ACTION_REQUIRED", "Нет разрешения на запросы модели."))
            } else {
                ChatGptCloudBridge.testInference(context) { report ->
                    done(Outcome(if (report.startsWith("CLOUD_OK")) "PASS" else "FAIL", report))
                }
            }
        },
        Step("decision_contract", "Формат ответа ChatGPT") { done ->
            if (!ChatGptCloudBridge.planUsageAuthorized(context)) {
                done(Outcome("ACTION_REQUIRED", "Нет разрешения на запросы модели."))
            } else if (entries.length() == 0 ||
                entries.getJSONObject(entries.length() - 1).optString("status") != "PASS") {
                done(Outcome("SKIPPED", "Подключение модели не подтверждено."))
            } else {
                ChatGptCloudBridge.testDecisionContract(context) { report ->
                    done(Outcome(if ("Допустимая рекомендация" in report) "PASS" else "FAIL", report))
                }
            }
        },
        Step("stop", "Аварийная остановка") { done ->
            val stopped = OperatorStopStore.isStopped(context) && !FrameStore.isCapturing
            done(Outcome(if (stopped) "PASS" else "FAIL", "Проверено состояние STOP и службы захвата."))
        }
    )

    fun start() = next()

    fun stop() {
        active = false
        main.removeCallbacksAndMessages(null)
    }

    fun results(): JSONArray = JSONArray(entries.toString())

    private fun next() {
        if (!active) return
        if (!stillSafe() || currentStep == steps.size) {
            val cancelled = !stillSafe()
            stop()
            completed(cancelled)
            return
        }
        val index = currentStep
        val step = steps[index]
        val start = SystemClock.elapsedRealtime()
        progress("${index + 1}/${steps.size} · ${step.title}")
        fun accept(outcome: Outcome) {
            if (!active || currentStep != index) return
            if (stillSafe()) {
                entries.put(JSONObject().put("id", step.id).put("status", outcome.status)
                    .put("message", outcome.message)
                    .put("duration_ms", SystemClock.elapsedRealtime() - start))
                currentStep++
            }
            next()
        }
        val timeout = Runnable { accept(Outcome("TIMEOUT", "Превышено время проверки.")) }
        main.postDelayed(timeout, 60_000L)
        try {
            step.run { outcome ->
                main.post {
                    main.removeCallbacks(timeout)
                    accept(outcome)
                }
            }
        } catch (_: Exception) {
            main.removeCallbacks(timeout)
            accept(Outcome("FAIL", "Не удалось выполнить проверку."))
        }
    }

    private fun ocrSample(): ByteArray {
        val bitmap = Bitmap.createBitmap(640, 240, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).apply {
                drawColor(Color.WHITE)
                drawText("CHECK 250", 44f, 145f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.BLACK
                    textSize = 68f
                })
            }
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it))
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
