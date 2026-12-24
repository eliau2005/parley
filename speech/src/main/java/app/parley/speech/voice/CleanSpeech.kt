package app.parley.speech.voice

import app.parley.speech.audio.SAMPLE_RATE
import app.parley.speech.audio.Track
import app.parley.speech.audio.percentile
import app.parley.speech.audio.toDb

/**
 * The voice on one of two separate channels, from the moments when [track] is loud and the other channel is quiet, so
 * that no echo gets in. Null when there are not three such seconds. Energies are per 100 ms.
 */
internal fun VoiceEmbedder.cleanVoice(track: Track, energy: FloatArray, otherEnergy: FloatArray): FloatArray? {
    if (energy.isEmpty()) return null
    val mine = energy.toDb()
    val other = otherEnergy.toDb()
    val loud = mine.percentile(97.0) - 15
    val quiet = other.percentile(97.0) - 25
    if (mine.percentile(97.0) < AUDIBLE_DB) return null
    val silent = other.percentile(97.0) < AUDIBLE_DB
    val frames = mine.indices.filter { mine[it] > loud && (silent || other[it] < quiet) }.take(MAX_SECONDS * SAMPLE_RATE / VOICE_FRAME)
    if (frames.size * VOICE_FRAME <= MIN_SECONDS * SAMPLE_RATE) return null
    val samples = FloatArray(frames.size * VOICE_FRAME)
    val frame = FloatArray(VOICE_FRAME)
    frames.forEachIndexed { i, f ->
        track.read(f * VOICE_FRAME, frame)
        frame.copyInto(samples, i * VOICE_FRAME)
    }
    return embed(samples)
}

private const val MAX_SECONDS = 20
private const val MIN_SECONDS = 3
/** Below this a channel carries no speech at all. */
private const val AUDIBLE_DB = -60f
