package app.parley.speech.work

import app.parley.core.Speaker
import app.parley.core.TranscriptRepository
import app.parley.speech.voice.VoiceBook
import app.parley.speech.voice.named
import app.parley.speech.voice.whichIsOwner

/** What it takes to put names in a transcript whose voices were only told apart. */
internal fun naming(firstIsMe: Boolean) = mapOf(
    Speaker.VOICE_1 to if (firstIsMe) Speaker.ME else Speaker.OTHER,
    Speaker.VOICE_2 to if (firstIsMe) Speaker.OTHER else Speaker.ME,
)

/**
 * Calls transcribed before the user's voice was known have two voices without names. Once it is known, this names them from
 * the voices kept with each call, without touching the audio again.
 */
internal class VoiceNamer(private val voices: VoiceBook, private val transcripts: TranscriptRepository) {

    suspend fun nameWhatIsKnown() {
        val waiting = voices.unnamed().ifEmpty { return }
        val owner = voices.owner() ?: return
        for (call in waiting) {
            val firstIsMe = whichIsOwner(owner, call.first ?: continue, call.second ?: continue) ?: continue
            transcripts.relabel(call.recordingId, naming(firstIsMe))
            voices.save(call.named(firstIsMe))
        }
    }
}
