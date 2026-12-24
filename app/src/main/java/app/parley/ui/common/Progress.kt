@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.parley.ui.common

import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.parley.R

/** The system's "remove animations": things then stand still instead of moving for ever. */
@Composable
fun animationsRemoved(): Boolean {
    val resolver = LocalContext.current.contentResolver
    val inspected = LocalInspectionMode.current
    return remember(resolver, inspected) {
        inspected || Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

/** For short waits whose end is not known. */
@Composable
fun Busy(modifier: Modifier = Modifier, size: Dp = 48.dp, color: Color = MaterialTheme.colorScheme.primary) {
    if (animationsRemoved()) LoadingIndicator({ 0f }, modifier.size(size), color)
    else LoadingIndicator(modifier.size(size), color)
}

@Composable
fun Loading(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.loading)
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Busy(Modifier.clearAndSetSemantics { contentDescription = label }, 64.dp)
    }
}

/**
 * Work in progress as a wave; null when how much is not known. The text beside it says the same, so screen readers skip it.
 * It fills in reading direction, from the right in Hebrew.
 */
@Composable
fun WaveBar(
    percent: Int?, modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary, track: Color = MaterialTheme.colorScheme.outlineVariant,
    moving: Boolean = true,
) {
    val bar = modifier.fillMaxWidth().clearAndSetSemantics { }
    val still = animationsRemoved() || !moving
    // An unknown share that may not move would look like no progress at all.
    if (percent == null && still) return
    val speed = if (still) 0.dp else WavyProgressIndicatorDefaults.LinearDeterminateWavelength
    if (percent == null) LinearWavyProgressIndicator(bar, color, track)
    else LinearWavyProgressIndicator({ percent / 100f }, bar, color, track, stopSize = 0.dp, waveSpeed = speed,
        amplitude = { if (moving) WavyProgressIndicatorDefaults.indicatorAmplitude(it) else 0f })
}

/** A share of a whole. The wave means that it is growing right now; at rest it is a plain ring. */
@Composable
fun WaveRing(
    share: Float, running: Boolean, modifier: Modifier = Modifier, size: Dp = 64.dp,
    color: Color = MaterialTheme.colorScheme.primary, track: Color = MaterialTheme.colorScheme.outlineVariant,
) {
    val moving = running && !animationsRemoved()
    CircularWavyProgressIndicator(
        { share }, modifier.size(size).clearAndSetSemantics { }, color, track,
        amplitude = { if (running) 1f else 0f },
        waveSpeed = if (moving) WavyProgressIndicatorDefaults.CircularWavelength else 0.dp,
    )
}

/** Pull to refresh with the same shapes as every other short wait. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefreshIndicator(state: PullToRefreshState, refreshing: Boolean, modifier: Modifier = Modifier) =
    PullToRefreshDefaults.LoadingIndicator(state, refreshing, modifier)
