package com.example.airemote
import android.content.Context
import java.io.File

/** Always-on typed diagnostic journal; private local storage, bounded 2 x 64 KiB. */
internal object OnDeviceGptDebugJournal {
    private fun directory(context: Context)=File(context.applicationContext.filesDir,"gpt-turn-debug")
    fun enabled(context: Context): Boolean = true
    fun setEnabled(context: Context, enabled: Boolean) = Unit
    @Synchronized fun record(context: Context, prompt: String, reply: String?, atMs: Long) {
        runCatching { GptDebugJournal(directory(context)).record(prompt,reply,atMs) }
    }
    @Synchronized fun exportLines(context: Context): List<String> =
        listOf("gpt-turn-debug.1.jsonl","gpt-turn-debug.jsonl").flatMap { name ->
            val file=File(directory(context),name)
            if (file.isFile && file.length()<=64*1024) file.readLines() else emptyList()
        }
}
