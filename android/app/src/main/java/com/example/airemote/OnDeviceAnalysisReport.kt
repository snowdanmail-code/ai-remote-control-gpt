package com.example.airemote

import android.content.Context
import android.os.SystemClock
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/** Always-on local diagnostics. Only allow-listed, bounded diagnostics are stored.
 * No network transmission. Thumbnails are rendered from allowed game geometry, without screen pixels or text.
 */
internal object OnDeviceAnalysisReport {
    private val worker=Executors.newSingleThreadExecutor()
    private val ringLock=Any()
    private var ring: AnalysisReportRing?=null
    private var lastSample=0L
    private var lastSignature=""
    private var queued=false
    private fun store(context: Context): AnalysisReportRing = synchronized(ringLock) {
        ring ?: AnalysisReportRing(File(context.applicationContext.filesDir,"analysis-report")).also { ring=it }
    }
    fun event(context: Context, kind: String, detail: String) {
        if (kind !in setOf("state","stop","capture_end","capture_error","app_closed","equity","buyin","lobby","timing","ocr","gesture_blocked")) return
        runCatching {
            store(context).append(JSONObject().put("elapsed_ms",SystemClock.elapsedRealtime())
                .put("wall_ms",System.currentTimeMillis()).put("kind",kind)
                .put("detail",detail.take(2000)).toString())
        }
    }
    fun editorFailure(context: Context, snapshot: OneWinRecordedUiSnapshot) {
        val panel = snapshot.reading
        val confirm = panel.confirmationBox ?: return
        if (panel.panel != OneWinRecordedTablePanel.BET_SIZE_EDITOR || !confirm.valid() ||
            panel.presetTargets.size != 4 || panel.presetTargets.values.any { !it.valid() }) return
        val epoch = snapshot.captureEpoch
        val sequence = snapshot.frameSequence
        val controls = panel.presetTargets.values.toList()
        val app = context.applicationContext
        worker.execute {
            runCatching {
                val bitmap = Bitmap.createBitmap(160, 48, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(Color.rgb(22, 25, 32))
                    val paint = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f }
                    fun draw(box: NormalizedTextBox, color: Int) {
                        paint.color = color
                        canvas.drawRect(box.left * .16f, (box.top - 880) * .4f,
                            box.right * .16f, (box.bottom - 880) * .4f, paint)
                    }
                    controls.forEach { draw(it, Color.LTGRAY) }
                    draw(confirm, Color.RED)
                    val encoded = ByteArrayOutputStream().use { out ->
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                    }
                    store(app).append(JSONObject()
                        .put("kind", "failure_frame")
                        .put("surface", "verified_bet_editor_geometry")
                        .put("reason", "PRESET_AMOUNT_MISMATCH")
                        .put("capture_epoch", epoch).put("frame_sequence", sequence)
                        .put("wall_ms", System.currentTimeMillis())
                        .put("png_base64", encoded).toString())
                } finally { bitmap.recycle() }
            }
        }
    }

    @Synchronized fun sample(context: Context) {
        val now=SystemClock.elapsedRealtime()
        if (queued || now-lastSample<2000L) return
        queued=true; lastSample=now
        val app=context.applicationContext
        worker.execute {
            try {
                val preSeat = OnDeviceOneWinPreSeatScanner.current()
                val facts=CurrentGameStateText.describe(app,SystemClock.elapsedRealtime())+"\n"+
                    OnDeviceSessionPermissionText.current(app)+"\n"+CurrentGameStateText.seatingStatus()+"\n"+
                    "Посадка: ${preSeat.phase} — ${preSeat.description}\n"+
                    "AUTO: "+OnDeviceAutonomousRuntime.status().state
                val timing=OnDeviceTurnTiming.summary()
                val rows=OnDeviceCashLobbySelection.tableScoreDiagnostics()
                val ocr=OnDeviceOneWinCashLobby.diagnosticStatus()
                val signature=listOf(facts,timing,rows,ocr).joinToString("\n")
                if (signature!=lastSignature) {
                    lastSignature=signature
                    event(app,"state",facts)
                    event(app,"timing",timing)
                    rows.lineSequence().filter { it.isNotBlank() }.take(12).forEach { event(app,"lobby",it) }
                    event(app,"ocr",ocr)
                }
            } finally { synchronized(this) { queued=false } }
        }
    }
    private fun hash(file: File): String {
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf=ByteArray(65536)
            while (true) { val n=input.read(buf); if(n<0) break; md.update(buf,0,n) }
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    fun export(context: Context, done: (Result<File>)->Unit) {
        val app=context.applicationContext
        worker.execute {
            done(runCatching {
                val info=app.packageManager.getPackageInfo(app.packageName,0)
                val events = store(app).read().mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
                val failureFrames = events.filter { it.optString("kind") == "failure_frame" }
                val preSeat = OnDeviceOneWinPreSeatScanner.current()
                val report=JSONObject().put("version",info.versionName)
                    .put("apk_sha256",hash(File(app.applicationInfo.sourceDir)))
                    .put("generated_at_ms",System.currentTimeMillis())
                    .put("permission",OnDeviceSessionPermissionText.current(app))
                    .put("state",CurrentGameStateText.describe(app,SystemClock.elapsedRealtime()))
                    .put("seating",CurrentGameStateText.seatingStatus())
                    .put("seating_diagnostic", JSONObject()
                        .put("phase", preSeat.phase.name)
                        .put("reason", preSeat.description))
                    .put("capture_end",CaptureEndNotice.message(app) ?: JSONObject.NULL)
                    .put("incident_log",JSONObject(OnDeviceIncidentRecorder.exportReport(app)))
                    .put("round_review",OnDeviceRoundReview.summary(app))
                    .put("turn_timing",OnDeviceTurnTiming.summary())
                    .put("state_events",JSONArray(events.filter { it.optString("kind") != "failure_frame" }))
                    .put("gpt_turns",JSONArray(OnDeviceGptDebugJournal.exportLines(app).mapNotNull { runCatching { JSONObject(it) }.getOrNull() }))
                    .put("ocr_diagnostic",OnDeviceOneWinCashLobby.diagnosticStatus())
                    .put("ocr_accuracy","UNKNOWN_NO_LABELLED_REFERENCE")
                    .put("failure_frames", JSONArray(failureFrames.takeLast(12)))
                val dir=File(app.cacheDir,"analysis-share").apply { mkdirs() }
                val file=File(dir,"snowden-analysis.json")
                val atomic=android.util.AtomicFile(file)
                val output=atomic.startWrite()
                try { output.write(report.toString(2).toByteArray(Charsets.UTF_8)); atomic.finishWrite(output) }
                catch (e:Exception) { atomic.failWrite(output); throw e }
                file
            })
        }
    }
}
