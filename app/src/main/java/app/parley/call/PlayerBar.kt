package app.parley.call

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.core.Turn
import app.parley.player.PlaybackService
import app.parley.player.PlayerState
import app.parley.ui.common.Busy
import app.parley.ui.common.ContentWidth
import app.parley.ui.common.QuietButton
import app.parley.ui.common.VoiceRibbon
import app.parley.ui.common.clockDuration
import app.parley.ui.common.ltr
import app.parley.ui.common.rememberFormats
import java.text.DecimalFormat

/** Panels that rise from the bottom edge: the player and the line editor. */
val PanelShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)

private val Speeds = listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

data class PlayerActions(
    val playPause: () -> Unit = {},
    val seek: (Long) -> Unit = {},
    val setSpeed: (Float) -> Unit = {},
)

@Composable
fun PlayerBar(player: PlayerState, turns: List<Turn>, durationMs: Long, trouble: AudioTrouble?, transcriptKept: Boolean, location: String, actions: PlayerActions) {
    Surface(shape = PanelShape, color = MaterialTheme.colorScheme.surfaceContainer) {
        Box(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = ContentWidth).padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp)) {
                trouble?.let {
                    Text(stringResource(if (it == AudioTrouble.MISSING && transcriptKept) R.string.audio_missing_transcript_kept else it.sentence),
                        Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium,
                        color = if (it == AudioTrouble.FAILED || it == AudioTrouble.NOT_IN_DRIVE) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (trouble != AudioTrouble.MISSING) {
                    // Time runs left to right on every player, also in Hebrew.
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Timeline(player, turns, durationMs, actions.seek, actions.setSpeed)
                        Controls(player, durationMs, enabled = trouble != AudioTrouble.OFFLINE, actions)
                    }
                    if (trouble == null) Text(
                        location, Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun Timeline(player: PlayerState, turns: List<Turn>, durationMs: Long, onSeek: (Long) -> Unit, onSpeed: (Float) -> Unit) {
    var dragged by remember { mutableStateOf<Long?>(null) }
    var width by remember { mutableLongStateOf(1) }
    val seek by rememberUpdatedState(onSeek)
    val duration by rememberUpdatedState(durationMs)
    val position = dragged ?: player.positionMs
    val formats = rememberFormats()
    val label = stringResource(R.string.position)
    // Once a second is as often as anyone can hear it.
    val second = position / 1000
    val spokenAt = remember(formats, second) { formats.spokenDuration(second * 1000) }
    val spokenLength = remember(formats, durationMs) { formats.spokenDuration(durationMs) }
    val spoken = stringResource(R.string.part_of_whole, spokenAt, spokenLength)
    fun at(x: Float) = (duration * (x / width).coerceIn(0f, 1f)).toLong()

    VoiceRibbon(
        turns, durationMs, position,
        Modifier.fillMaxWidth().height(56.dp)
            .pointerInput(Unit) { width = size.width.toLong(); detectTapGestures { seek(at(it.x)) } }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { width = size.width.toLong(); dragged = at(it.x) },
                    onDragEnd = { dragged?.let { seek(it) }; dragged = null },
                    onDragCancel = { dragged = null },
                ) { change, _ -> dragged = at(change.position.x) }
            }
            .semantics {
                contentDescription = label
                stateDescription = spoken
                progressBarRangeInfo = ProgressBarRangeInfo(second * 1000f, 0f..durationMs.coerceAtLeast(1).toFloat())
                setProgress { seek(it.toLong()); true }
            },
    )
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        @Composable
        fun Time(ms: Long) = Text(clockDuration(ms), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Time(position)
        SpeedButton(player.speed, onSpeed)
        Time(durationMs)
    }
}

/**
 * Back, play, forward. While something plays the big button is a rounded square, and it is round when a press would
 * start it, so the state is seen from its shape as well as its icon. A pressed button widens and its neighbours give way.
 */
@Composable
private fun Controls(player: PlayerState, durationMs: Long, enabled: Boolean, actions: PlayerActions) {
    val touches = remember { List(3) { MutableInteractionSource() } }
    val corner by animateDpAsState(if (player.playing || player.buffering) 24.dp else 40.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "play")
    ButtonGroup(
        overflowIndicator = {}, Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        customItem({
            SkipButton(Icons.Filled.Replay10, R.string.back_10, enabled, touches[0], Modifier.animateWidth(touches[0])) {
                actions.seek((player.positionMs - PlaybackService.SKIP_MS).coerceAtLeast(0))
            }
        }, {})
        customItem({
            FilledIconButton(
                actions.playPause, Modifier.size(width = 96.dp, height = 80.dp).animateWidth(touches[1]), enabled, RoundedCornerShape(corner),
                interactionSource = touches[1],
            ) {
                when {
                    player.buffering -> Busy(size = 44.dp, color = MaterialTheme.colorScheme.onPrimary)
                    player.playing -> Icon(Icons.Filled.Pause, stringResource(R.string.pause), Modifier.size(36.dp))
                    else -> Icon(Icons.Filled.PlayArrow, stringResource(R.string.play), Modifier.size(36.dp))
                }
            }
        }, {})
        customItem({
            SkipButton(Icons.Filled.Forward10, R.string.forward_10, enabled, touches[2], Modifier.animateWidth(touches[2])) {
                actions.seek((player.positionMs + PlaybackService.SKIP_MS).coerceAtMost(durationMs))
            }
        }, {})
    }
}

@Composable
private fun SkipButton(icon: ImageVector, label: Int, enabled: Boolean, touch: MutableInteractionSource, modifier: Modifier, onClick: () -> Unit) =
    FilledTonalIconButton(onClick, IconButtonDefaults.shapes(), Modifier.size(56.dp).then(modifier), enabled, interactionSource = touch) {
        Icon(icon, stringResource(label), Modifier.size(28.dp))
    }

@Composable
private fun SpeedButton(speed: Float, onSpeed: (Float) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = stringResource(R.string.speed, speedText(speed))
    Box {
        QuietButton({ open = true }, Modifier.semantics { contentDescription = label }) {
            Text(speedText(speed), style = MaterialTheme.typography.titleMediumEmphasized)
        }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.large) {
            Speeds.forEach { DropdownMenuItem({ Text(speedText(it)) }, { open = false; onSpeed(it) }) }
        }
    }
}

private fun speedText(speed: Float) = ltr(DecimalFormat("0.##").format(speed) + "×")

private val AudioTrouble.sentence: Int
    get() = when (this) {
        AudioTrouble.MISSING -> R.string.audio_missing
        AudioTrouble.OFFLINE -> R.string.audio_offline
        AudioTrouble.NOT_IN_DRIVE -> R.string.audio_not_in_drive
        AudioTrouble.FAILED -> R.string.audio_failed
    }
