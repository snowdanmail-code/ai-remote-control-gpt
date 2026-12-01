package com.example.airemote

import android.content.Context
import android.util.AtomicFile
import java.io.File

internal object SnowdenDiagnosticReport {
    fun file(context: Context): AtomicFile =
        AtomicFile(File(context.filesDir, "snowden-diagnostics.json"))

    fun save(context: Context, report: String) {
        val file = file(context)
        val stream = file.startWrite()
        try {
            stream.write(report.toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }
}
