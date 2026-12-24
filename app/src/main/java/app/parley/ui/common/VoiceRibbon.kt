package app.parley.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp
import app.parley.core.Speaker
import app.parley.core.Turn

/**
 * The shape of a call: the user's speech above the line, the other party's below, silence as gaps. Two voices
 * without names get the same two lanes in neutral colours. It is drawn left to
 * right in every language, like the time codes beside it.
 */
@Composable
fun VoiceRibbon(turns: List<Turn>, durationMs: Long, positionMs: Long, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Canvas(modifier) {
        val duration = durationMs.coerceAtLeast(1).toFloat()
        val played = size.width * (positionMs / duration).coerceIn(0f, 1f)
        val line = 2.dp.toPx()
        val gap = 2.dp.toPx()
        val lane = (size.height - line) / 2 - gap
        val middle = size.height / 2

        fun bars(alpha: Float) = turns.forEach { turn ->
            val x = size.width * (turn.startMs / duration)
            val width = (size.width * ((turn.endMs - turn.startMs) / duration)).coerceAtLeast(2.dp.toPx())
            val (color, top, height) = when (turn.speaker) {
                Speaker.ME -> Triple(scheme.primary, 0f, lane)
                Speaker.OTHER -> Triple(scheme.tertiary, size.height - lane, lane)
                Speaker.VOICE_1 -> Triple(scheme.secondary, size.height - lane, lane)
                Speaker.VOICE_2 -> Triple(scheme.outline, 0f, lane)
                Speaker.UNKNOWN -> Triple(scheme.secondary, middle - lane / 2, lane)
            }
            drawRoundRect(color, Offset(x, top), Size(width, height), CornerRadius(4.dp.toPx()), alpha = alpha)
        }

        fun track(from: Float, to: Float, color: Color) =
            drawRect(color, Offset(from, middle - line / 2), Size((to - from).coerceAtLeast(0f), line))

        track(0f, size.width, scheme.outlineVariant)
        bars(alpha = 0.35f)
        clipRect(right = played) {
            track(0f, played, scheme.onSurface)
            bars(alpha = 1f)
        }
        if (positionMs > 0) {
            // Where the listening is: a handle over both lanes.
            val handle = 4.dp.toPx()
            val x = (played - handle / 2).coerceIn(0f, size.width - handle)
            drawRoundRect(scheme.onSurface, Offset(x, 0f), Size(handle, size.height), CornerRadius(handle / 2))
        }
    }
}
