package app.parley.player

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.parley.R
import app.parley.background.NetworkMonitor
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Drives [PlaybackService]. The service is started on the first play and let go on [close]. Main thread only. */
class MediaCallPlayer(
    private val context: Context,
    private val network: NetworkMonitor,
    private val scope: CoroutineScope,
) : CallPlayer {
    private val _state = MutableStateFlow(PlayerState())
    override val state = _state.asStateFlow()

    private var connecting: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var ticker: Job? = null
    /** The recording the service has. Kept here because its id, the file name, holds the caller and must not leave the app. */
    private var loadedId: String? = null

    override fun play(request: PlayRequest, positionMs: Long?, untilMs: Long?) {
        val sameCall = _state.value.recordingId == request.recordingId
        val ready = sameCall && _state.value.problem == null
        // After a problem too, the call goes on from where it stopped.
        val start = positionMs ?: if (sameCall) _state.value.positionMs else 0
        _state.update {
            it.copy(recordingId = request.recordingId, title = request.title, problem = null, positionMs = start,
                durationMs = request.durationMs, buffering = !ready, untilMs = untilMs)
        }
        withController { player ->
            // A newer request may have replaced this one while the service was starting.
            if (_state.value.recordingId != request.recordingId) return@withController
            val loaded = player.currentMediaItem != null && loadedId == request.recordingId && player.playerError == null
            when {
                !loaded -> {
                    player.setMediaItem(request.toMediaItem(), start)
                    player.prepare()
                    loadedId = request.recordingId
                }
                player.playbackState == Player.STATE_ENDED -> player.seekTo(positionMs ?: 0)
                positionMs != null -> player.seekTo(positionMs)
            }
            player.setPlaybackSpeed(_state.value.speed)
            player.play()
        }
    }

    override fun pause() { controller?.pause() }

    override fun resume() {
        _state.update { it.copy(untilMs = null) }
        controller?.run {
            _state.update { it.copy(problem = null) }
            if (playbackState == Player.STATE_IDLE) prepare()
            if (playbackState == Player.STATE_ENDED) seekTo(0)
            play()
        }
    }

    override fun seekTo(positionMs: Long) {
        val target = positionMs.coerceIn(0, _state.value.durationMs)
        controller?.seekTo(target)
        _state.update { it.copy(positionMs = target, untilMs = null) }
    }

    override fun setSpeed(speed: Float) {
        controller?.setPlaybackSpeed(speed)
        _state.update { it.copy(speed = speed) }
    }

    override fun close() {
        ticker?.cancel()
        controller?.run { stop(); clearMediaItems() }
        connecting?.let(MediaController::releaseFuture)
        connecting = null
        controller = null
        _state.update { PlayerState(speed = it.speed) }
    }

    private fun withController(action: (MediaController) -> Unit) {
        controller?.let { return action(it) }
        val future = connecting ?: MediaController.Builder(
            context, SessionToken(context, ComponentName(context, PlaybackService::class.java)),
        ).setListener(disconnected).buildAsync().also { connecting = it }
        future.addListener({
            if (future !== connecting) return@addListener
            val ready = runCatching { future.get() }.getOrNull()
            if (ready == null) {
                connecting = null
                _state.update { it.copy(buffering = false, problem = PlayerProblem.UNAVAILABLE) }
            } else {
                if (controller == null) {
                    controller = ready
                    ready.addListener(listener)
                }
                action(ready)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /** The service went away, for example when the app was swiped off the recents screen. The next play starts it again. */
    private val disconnected = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            if (this@MediaCallPlayer.controller !== controller) return
            ticker?.cancel()
            connecting = null
            this@MediaCallPlayer.controller = null
            _state.update { PlayerState(speed = it.speed) }
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            _state.update {
                it.copy(
                    playing = player.isPlaying,
                    buffering = player.playbackState == Player.STATE_BUFFERING,
                    positionMs = player.currentPosition,
                    durationMs = player.duration.takeIf { ms -> ms > 0 } ?: it.durationMs,
                )
            }
            if (player.isPlaying) startTicker(player) else ticker?.cancel()
        }

        override fun onPlayerError(error: PlaybackException) {
            val problem = if (network.status.value.online) PlayerProblem.UNAVAILABLE else PlayerProblem.OFFLINE
            _state.update { it.copy(playing = false, buffering = false, problem = problem) }
        }
    }

    private fun startTicker(player: Player) {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                val position = player.currentPosition
                val until = _state.value.untilMs
                if (until != null && position >= until) player.pause()
                _state.update { it.copy(positionMs = position) }
                // The last tick of a line comes when the line ends, so the next one is not heard beginning.
                val left = until?.let { ((it - position) / player.playbackParameters.speed).toLong() } ?: TICK_MS
                delay(left.coerceIn(10, TICK_MS))
            }
        }
    }

    private fun PlayRequest.toMediaItem() = MediaItem.Builder()
        .setUri(uri.toUri())
        // Android shows this on the lock screen and to other devices, so it never says who the call was with.
        .setMediaMetadata(MediaMetadata.Builder().setTitle(context.getString(R.string.media_title)).build())
        .build()

    private companion object { const val TICK_MS = 200L }
}
