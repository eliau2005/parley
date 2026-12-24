package app.parley.speech.voice

import app.parley.speech.audio.Alive
import app.parley.speech.audio.Track
import app.parley.speech.audio.percentile
import app.parley.speech.audio.toDb
import app.parley.speech.work.Scratch
import app.parley.speech.work.saved
import java.nio.ByteBuffer

/** 100 ms, the step in which speech is looked for. */
internal const val VOICE_FRAME = 1600
private const val WINDOW = 15
private const val STEP = 4

/** Voice vectors of the 1.5 s windows that hold speech, and the second at the middle of each. */
internal class VoiceWindows(val times: FloatArray, val vectors: List<FloatArray>)

/** First frames of the windows worth looking at. [energy] is per 100 ms. */
internal fun speechWindows(energy: FloatArray): List<Int> {
    if (energy.size <= WINDOW) return emptyList()
    val db = energy.toDb()
    val floor = db.percentile(95.0) - 28
    return (0 until energy.size - WINDOW step STEP).filter { from ->
        (from until from + WINDOW).count { db[it] > floor } >= .55 * WINDOW
    }
}

internal fun VoiceEmbedder.windows(
    track: Track, energy: FloatArray, scratch: Scratch, alive: Alive, progress: (Float) -> Unit,
): VoiceWindows {
    val starts = speechWindows(energy)
    val samples = FloatArray(WINDOW * VOICE_FRAME)
    val vectors = starts.chunked(BATCH).flatMapIndexed { batch, froms ->
        scratch.saved("voices-$batch", ::pack, ::unpack) {
            froms.mapIndexed { i, from ->
                alive()
                track.read(from * VOICE_FRAME, samples)
                progress((batch * BATCH + i + 1f) / starts.size)
                embed(samples)
            }
        }
    }
    return VoiceWindows(FloatArray(starts.size) { starts[it] * .1f + .75f }, vectors)
}

/** Windows per saved batch: about three minutes of speech. */
private const val BATCH = 500

internal fun pack(vectors: List<FloatArray>): ByteArray {
    val buffer = ByteBuffer.allocate(4 + vectors.sumOf { it.size } * 4).putInt(vectors.size)
    for (v in vectors) for (x in v) buffer.putFloat(x)
    return buffer.array()
}

internal fun unpack(bytes: ByteArray): List<FloatArray> {
    val buffer = ByteBuffer.wrap(bytes)
    val count = buffer.getInt()
    val size = if (count == 0) 0 else buffer.remaining() / 4 / count
    return List(count) { FloatArray(size) { buffer.getFloat() } }
}
