package com.example.airemote
import android.content.Context
import java.io.File

/** Explicit local opt-in; turning off also removes both journal generations. */
internal object OnDeviceGptDebugJournal {
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("gpt_turn_debug",Context.MODE_PRIVATE)
    fun enabled(context: Context): Boolean = prefs(context).getBoolean("enabled",false)

    @Synchronized fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("enabled",enabled).apply()
        if (!enabled) runCatching { journal(context).clear() }
    }

    private fun journal(context: Context) =
        GptDebugJournal(File(context.applicationContext.filesDir,"gpt-turn-debug"))

    @Synchronized fun record(context: Context, prompt: String, reply: String?, atMs: Long) {
        if (!enabled(context)) return
        runCatching { journal(context).record(prompt,reply,atMs) }
    }
}
