package com.example.airemote

import java.io.File

internal class AnalysisReportRing(private val directory: File, private val maxBytes: Int = 128*1024) {
    init { require(maxBytes in 256..(512*1024)) }
    private val active get() = File(directory,"analysis.jsonl")
    private val previous get() = File(directory,"analysis.1.jsonl")
    private val sensitive = Regex("""(?i)(?:bearer\s+|sk-[A-Za-z0-9_-]{12,}|eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.|access[_-]?token|refresh[_-]?token|id[_-]?token|api[_-]?key|authorization\s*[:=]|password\s*[:=])""")
    @Synchronized fun append(line: String): Boolean {
        if (line.isBlank() || '\n' in line || '\r' in line || sensitive.containsMatchIn(line)) return false
        val bytes=(line+"\n").toByteArray(Charsets.UTF_8)
        if (bytes.size > maxBytes) return false
        directory.mkdirs()
        if (active.length()+bytes.size > maxBytes) {
            if (previous.exists() && !previous.delete()) return false
            if (active.exists() && !active.renameTo(previous)) return false
        }
        active.appendBytes(bytes)
        return true
    }
    @Synchronized fun read(): List<String> =
        listOf(previous,active).flatMap { file ->
            if (file.isFile && file.length()<=maxBytes) file.readLines() else emptyList()
        }
}
