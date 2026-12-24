package com.yumelabs.saathi

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Fills the screen with a made-up session so the cloud build can take pictures of every state
 * without a Gemini key or a microphone. Reached only by starting the app with a "demo" extra,
 * and only in test builds.
 */
object Demo {
    /** While true the home screen behaves as if setup were finished. */
    var pretendReady by mutableStateOf(false)
        private set

    /** While true the setup screen opens with the steps for getting a key already unfolded. */
    var guideOpen = false
        private set

    /** Returns whether to show the setup screen, or null when [intent] is not a demo request. */
    fun apply(context: Context, intent: Intent?): Boolean? {
        val state = intent?.getStringExtra("demo") ?: return null
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return null
        pretendReady = state != "fresh"
        guideOpen = state == "guide"
        SessionState.startFresh()
        when (state) {
            "listening" -> {
                SessionState.line(Who.INFO, "Connected. Say what you want done.")
                SessionState.speech(Who.YOU, "Open YouTube and search for lo-fi music")
                SessionState.phase.value = Phase.LISTENING
            }
            "acting", "speaking" -> {
                SessionState.line(Who.INFO, "Connected. Say what you want done.")
                SessionState.line(Who.YOU, "Open YouTube and search for lo-fi music")
                SessionState.line(Who.PLATO, "On it.")
                SessionState.line(Who.ACTION, "Open YouTube")
                SessionState.line(Who.ACTION, "Tap \"Search\"")
                SessionState.line(Who.ACTION, "Type \"lo-fi music\"")
                if (state == "speaking") SessionState.speech(Who.PLATO, "Here are the results for lo-fi music.")
                SessionState.phase.value = if (state == "acting") Phase.ACTING else Phase.SPEAKING
            }
            "error" -> {
                SessionState.phase.value = Phase.IDLE
                SessionState.error.value = "Google did not accept the API key. Check it in step 1."
            }
            else -> SessionState.phase.value = Phase.IDLE
        }
        return state == "setup" || state == "fresh" || state == "guide"
    }
}
