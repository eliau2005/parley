package app.parley.player

import kotlinx.coroutines.flow.StateFlow

/** [OFFLINE]: there was no internet when it failed. Whether that is the reason depends on where the audio is. */
enum class PlayerProblem { OFFLINE, UNAVAILABLE }

data class PlayerState(
    val recordingId: String? = null,
    val title: String = "",
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val speed: Float = 1f,
    val problem: PlayerProblem? = null,
    /** Playing stops here by itself: one line is being listened to, not the call. */
    val untilMs: Long? = null,
)

/** What to play. [title] names the caller and stays inside the app. A recording and the URI its audio is read from right now. */
data class PlayRequest(val recordingId: String, val uri: String, val title: String, val durationMs: Long)

/** The one player of the app. It keeps going when the call screen closes. */
interface CallPlayer {
    val state: StateFlow<PlayerState>

    /**
     * Starts [request] at [positionMs]; when it is already loaded this only seeks and plays. Stops at [untilMs] if given.
     */
    fun play(request: PlayRequest, positionMs: Long? = null, untilMs: Long? = null)
    fun pause()
    /** Continues what is loaded. */
    fun resume()
    fun seekTo(positionMs: Long)
    fun setSpeed(speed: Float)
    fun close()
}
