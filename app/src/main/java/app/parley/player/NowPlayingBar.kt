package app.parley.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.ui.common.WaveBar

/** The call that is still playing after its screen was closed: a card that floats over the end of the list. */
@Composable
fun NowPlayingBar(state: PlayerState, onOpen: () -> Unit, onPause: () -> Unit, onPlay: () -> Unit, onClose: () -> Unit) {
    AnimatedVisibility(state.recordingId != null, enter = expandVertically(), exit = shrinkVertically()) {
        Surface(
            Modifier.navigationBarsPadding().padding(12.dp), shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Column(Modifier.clickable(onClickLabel = stringResource(R.string.open_call), onClick = onOpen).padding(bottom = 14.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(state.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMediumEmphasized)
                    FilledIconButton(if (state.playing) onPause else onPlay, IconButtonDefaults.shapes()) {
                        if (state.playing) Icon(Icons.Filled.Pause, stringResource(R.string.pause))
                        else Icon(Icons.Filled.PlayArrow, stringResource(R.string.play))
                    }
                    IconButton(onClose, IconButtonDefaults.shapes()) { Icon(Icons.Outlined.Close, stringResource(R.string.stop_playing)) }
                }
                // Left to right in every language, as in the full player.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    WaveBar(
                        if (state.durationMs > 0) (state.positionMs * 100 / state.durationMs).toInt() else 0,
                        Modifier.padding(horizontal = 20.dp), track = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.2f), moving = state.playing,
                    )
                }
            }
        }
    }
}
