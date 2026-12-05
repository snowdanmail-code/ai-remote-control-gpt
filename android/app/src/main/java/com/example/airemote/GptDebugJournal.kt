package com.example.airemote

import java.io.File
import org.json.JSONObject

/**
 * Private opt-in diagnostic journal for the typed T043 request ONLY.
 * No HTTP headers, auth/session errors, credentials or arbitrary model output.
 * Invalid/non-schema replies leave length + digest, not raw text.
 */
internal class GptDebugJournal(private val dir: File, private val maxFileBytes: Int = 64*1024) {
    init { require(maxFileBytes in 4096..(256*1024)) }
    private val active get() = File(dir,"gpt-turn-debug.jsonl")
    private val previous get() = File(dir,"gpt-turn-debug.1.jsonl")
    private val suspicious = Regex("""(?i)(?:bearer\s+|sk-[A-Za-z0-9_-]{12,}|eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.|access_token|refresh_token|id_token|api[_-]?key|authorization\s*:)""")

    private fun digest(value: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun safeReply(raw: String): JSONObject? {
        if (raw.length !in 2..1024 || suspicious.containsMatchIn(raw)) return null
        val obj = try { JSONObject(raw) } catch (_: Exception) { return null }
        if (obj.keys().asSequence().toSet() != setOf("schema","action","amount_chips") ||
            obj.opt("schema") != T043GptDecisionContract.SCHEMA) return null
        val action = obj.opt("action") as? String ?: return null
        if (action !in LiveAction.entries.map { it.name }) return null
        val amount = obj.opt("amount_chips")
        if (amount !== JSONObject.NULL && amount !is Int && amount !is Long) return null
        return JSONObject().put("schema",T043GptDecisionContract.SCHEMA)
            .put("action",action).put("amount_chips",amount)
    }

    @Synchronized fun record(prompt: String, reply: String?, atMs: Long) {
        if (atMs < 0 || prompt.length !in 1..1600 ||
            !prompt.startsWith("NLHE chip units") ||
            suspicious.containsMatchIn(prompt)) return
        val line = JSONObject().put("elapsed_ms",atMs).put("prompt",prompt)
        if (reply == null) line.put("reply_status","NO_COMPLETED_REPLY")
        else {
            val safe = safeReply(reply)
            if (safe != null) line.put("reply",safe)
            else line.put("reply_status","NON_SCHEMA_REPLY_OMITTED")
                .put("reply_chars",reply.length).put("reply_sha256",digest(reply))
        }
        val bytes = (line.toString()+"\n").toByteArray(Charsets.UTF_8)
        if (bytes.size > maxFileBytes) return
        dir.mkdirs()
        if (active.length()+bytes.size > maxFileBytes) {
            if (previous.exists() && !previous.delete()) return
            if (active.exists() && !active.renameTo(previous)) return
        }
        active.appendBytes(bytes)
    }

    @Synchronized fun clear() {
        active.delete(); previous.delete()
    }
}
