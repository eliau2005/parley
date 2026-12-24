package app.parley.call

import app.parley.core.Speaker
import app.parley.core.Turn
import app.parley.ui.common.clockDuration

/** The words used for the two sides when a conversation leaves the app as text. */
data class SpeakerNames(val me: String, val other: String, val voice1: String, val voice2: String, val unknown: String) {
    fun of(speaker: Speaker) = when (speaker) {
        Speaker.ME -> me
        Speaker.OTHER -> other
        Speaker.VOICE_1 -> voice1
        Speaker.VOICE_2 -> voice2
        Speaker.UNKNOWN -> unknown
    }
}

fun transcriptAsText(header: String, turns: List<Turn>, names: SpeakerNames): String = buildString {
    appendLine(header)
    turns.forEach { turn ->
        appendLine()
        append('[').append(clockDuration(turn.startMs)).append("] ").append(names.of(turn.speaker)).append(": ").append(turn.text)
    }
}
