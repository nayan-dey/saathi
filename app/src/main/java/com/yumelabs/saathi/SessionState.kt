package com.yumelabs.saathi

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

enum class Phase { IDLE, CONNECTING, LISTENING, SPEAKING, ACTING }

enum class Who { YOU, SAATHI, ACTION, INFO }

/** One line of the on-screen log. [open] means speech is still arriving for this line. */
data class LogLine(val who: Who, val text: String, val open: Boolean = false)

/** What the session is doing right now. Written by the services, read by the screen and the bubble. */
object SessionState {
    private const val MAX_LINES = 150

    val phase = MutableStateFlow(Phase.IDLE)
    val log = MutableStateFlow<List<LogLine>>(emptyList())
    val error = MutableStateFlow<String?>(null)

    /** True while Android has the phone control (accessibility) service switched on. */
    val controlConnected = MutableStateFlow(false)

    fun startFresh() {
        log.value = emptyList()
        error.value = null
    }

    fun line(who: Who, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        log.update { lines -> (lines.map { it.copy(open = false) } + LogLine(who, clean)).takeLast(MAX_LINES) }
    }

    /** Speech arrives in pieces: add to the speaker's current line, or start a new one. */
    fun speech(who: Who, piece: String) {
        if (piece.isEmpty()) return
        log.update { lines ->
            val last = lines.lastOrNull()
            if (last != null && last.who == who && last.open) {
                lines.dropLast(1) + last.copy(text = last.text + piece)
            } else {
                (lines.map { it.copy(open = false) } + LogLine(who, piece.trimStart(), open = true)).takeLast(MAX_LINES)
            }
        }
    }

    fun endTurn() {
        log.update { lines -> if (lines.any { it.open }) lines.map { it.copy(open = false) } else lines }
    }
}
