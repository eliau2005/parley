package app.parley.call

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.core.Engine
import app.parley.core.Speaker
import app.parley.core.Transcript
import app.parley.core.Turn
import app.parley.player.PlayerState
import app.parley.ui.common.TonalButton
import app.parley.ui.common.clockDuration
import app.parley.ui.common.highlighted
import app.parley.ui.common.partyName
import kotlinx.coroutines.flow.first

@Composable
fun Conversation(state: CallUiState, player: () -> PlayerState, actions: CallActions, editing: Long? = null) {
    val transcript = state.transcript ?: return
    val turns = transcript.turns
    val names = speakerNames(state.recording!!.partyName())
    val heading = when {
        transcript.asksWhoIsMe -> Heading.WHO_IS_ME
        transcript.sidesKnown -> null
        state.myVoiceUnknown -> Heading.VOICE_NOT_LEARNED
        else -> Heading.UNCLEAR
    }
    val linesStartAt = if (heading == null) 0 else 1
    val list = rememberLazyListState()
    val now by rememberUpdatedState(player)
    val currentLine by remember(turns) {
        derivedStateOf { now().takeIf { it.recordingId != null }?.let { lineAt(turns, it.positionMs) } }
    }
    val playing by remember { derivedStateOf { now().playing } }

    // Following stops when the reader scrolls away and starts again only when they ask.
    var following by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) following = false }
    }
    suspend fun bringIntoView(line: Int) {
        // On opening at a search match the list has not been measured yet.
        val height = snapshotFlow { list.layoutInfo.viewportSize.height }.first { it > 0 }
        list.animateScrollToItem(line + linesStartAt, -height / 3)
    }
    LaunchedEffect(currentLine, following, playing) {
        val line = currentLine
        if (following && playing && line != null) bringIntoView(line)
    }
    val match = state.search?.turn
    LaunchedEffect(match) {
        if (match != null) { following = false; bringIntoView(match) }
    }
    // The panel with the keyboard covers much of the list, so the line is brought back above it.
    LaunchedEffect(editing) {
        val line = turns.indexOfFirst { it.startMs == editing }
        if (line >= 0) bringIntoView(line)
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
            if (heading != null) item(contentType = "heading") { HeadingCard(heading, names, actions.identifyMe) }
            itemsIndexed(turns, contentType = { _, _ -> "line" }) { index, turn ->
                // Between voices that cannot be told apart, only the time can mark where one stops.
                fun begins(at: Int) = at == 0 || turns[at].speaker == Speaker.UNKNOWN || turns[at - 1].speaker != turns[at].speaker
                Line(
                    turn, names, startsGroup = begins(index), endsGroup = index == turns.lastIndex || begins(index + 1),
                    current = index == currentLine, query = state.search?.query.orEmpty(), selected = index == match,
                    onPlay = { following = true; actions.playFrom(turn.startMs) }.takeIf { state.hasAudio && !state.offline },
                    editing = turn.startMs == editing,
                    actions = LineActions(
                        // Another line cannot be opened over a draft: that would throw the draft away.
                        correct = { actions.correct(turn) }.takeIf { editing == null },
                        restore = { actions.restore(turn) }.takeIf { editing == null && turn.original != null },
                        copy = { actions.copyLine(turn.text) },
                    ),
                )
            }
            item(contentType = "note") { Note(transcript) }
        }
        AnimatedVisibility(playing && !following, Modifier.align(Alignment.BottomCenter).padding(16.dp), fadeIn(), fadeOut()) {
            ExtendedFloatingActionButton(
                { Text(stringResource(R.string.follow_playback)) }, { Icon(Icons.Outlined.MyLocation, null) }, { following = true },
            )
        }
    }
}

/** Null for what cannot be done now. */
private class LineActions(val correct: (() -> Unit)?, val restore: (() -> Unit)?, val copy: () -> Unit)

@Composable
private fun Line(
    turn: Turn, names: SpeakerNames, startsGroup: Boolean, endsGroup: Boolean, current: Boolean, query: String, selected: Boolean,
    onPlay: (() -> Unit)?, editing: Boolean, actions: LineActions,
) {
    var menu by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val look = when (turn.speaker) {
        Speaker.ME -> Look(scheme.primary, scheme.onPrimary, scheme.primaryContainer, scheme.onPrimaryContainer, Alignment.End)
        Speaker.OTHER -> Look(scheme.tertiary, scheme.onTertiary, scheme.tertiaryContainer, scheme.onTertiaryContainer, Alignment.Start)
        // Greys only: a tint would look like the colour of "me" or of the other party.
        Speaker.VOICE_1 -> Look(scheme.secondary, scheme.onSecondary, scheme.surfaceContainer, scheme.onSurface, Alignment.Start)
        Speaker.VOICE_2 -> Look(scheme.onSurfaceVariant, scheme.surface, scheme.surfaceContainerHighest, scheme.onSurface, Alignment.End)
        Speaker.UNKNOWN -> Look(scheme.secondary, scheme.onSecondary, scheme.surfaceContainerHigh, scheme.onSurface, Alignment.Start)
    }
    // Lines said in one breath are joined on the speaker's side.
    val above = if (startsGroup) 20.dp else 6.dp
    val below = if (endsGroup) 20.dp else 6.dp
    val shape = if (look.side == Alignment.End) RoundedCornerShape(topStart = 20.dp, topEnd = above, bottomEnd = below, bottomStart = 20.dp)
    else RoundedCornerShape(topStart = above, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = below)
    val background by animateColorAsState(if (current) look.strong else look.soft, label = "line")
    val color = if (current) look.onStrong else look.onSoft
    val status = listOfNotNull(
        if (current) stringResource(R.string.now_playing) else null,
        if (turn.original != null) stringResource(R.string.edited) else null,
    ).joinToString()
    // The same things the long press offers, straight from TalkBack's actions menu.
    val spokenActions = listOfNotNull(
        actions.correct?.let { stringResource(R.string.correct_line) to it },
        actions.restore?.let { stringResource(R.string.restore_original) to it },
        stringResource(R.string.copy_line) to actions.copy,
    ).map { (label, action) -> CustomAccessibilityAction(label) { action(); true } }
    Column(Modifier.fillMaxWidth().padding(top = if (startsGroup) 14.dp else 3.dp)) {
        if (startsGroup) Row(
            Modifier.align(look.side).padding(horizontal = 6.dp).padding(bottom = 4.dp), Arrangement.spacedBy(8.dp),
        ) {
            Text(names.of(turn.speaker), Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLargeEmphasized, color = look.strong)
            Text(clockDuration(turn.startMs), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        }
        // The empty strip on the far side is what makes two sides readable at a glance.
        Box(
            Modifier.align(look.side)
                .padding(
                    start = if (look.side == Alignment.End) 48.dp else 0.dp,
                    end = if (look.side == Alignment.Start && turn.speaker != Speaker.UNKNOWN) 48.dp else 0.dp,
                ),
        ) {
            Surface(shape = shape, color = background, contentColor = color, modifier = Modifier.widthIn(min = 48.dp),
                border = if (editing) BorderStroke(2.dp, look.strong) else null) {
                val text = if (query.isBlank()) AnnotatedString(turn.text) else highlighted(
                    turn.text, query, if (selected) scheme.inverseSurface else Color(0xFFFFE08A),
                    if (selected) scheme.inverseOnSurface else Color(0xFF2B2100),
                )
                Text(
                    text,
                    Modifier.clip(shape)
                        .combinedClickable(
                            onClickLabel = stringResource(R.string.play_from_here).takeIf { onPlay != null },
                            onLongClickLabel = stringResource(R.string.line_options), onLongClick = { menu = true },
                            onClick = { onPlay?.invoke() },
                        )
                        .semantics {
                            if (status.isNotEmpty()) stateDescription = status
                            customActions = spokenActions
                        }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                )
            }
            LineMenu(menu, { menu = false }, actions)
        }
        if (turn.original != null) Text(
            stringResource(R.string.edited), Modifier.align(look.side).padding(horizontal = 6.dp, vertical = 2.dp).clearAndSetSemantics { },
            style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LineMenu(open: Boolean, close: () -> Unit, actions: LineActions) = DropdownMenu(open, close, shape = MaterialTheme.shapes.large) {
    actions.correct?.let {
        DropdownMenuItem({ Text(stringResource(R.string.correct_line)) }, { close(); it() }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
    }
    actions.restore?.let {
        DropdownMenuItem({ Text(stringResource(R.string.restore_original)) }, { close(); it() },
            leadingIcon = { Icon(Icons.Outlined.SettingsBackupRestore, null) })
    }
    DropdownMenuItem({ Text(stringResource(R.string.copy_line)) }, { close(); actions.copy() },
        leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) })
}

private class Look(val strong: Color, val onStrong: Color, val soft: Color, val onSoft: Color, val side: Alignment.Horizontal)

@Composable
fun speakerNames(other: String) = SpeakerNames(
    stringResource(R.string.speaker_me), other, stringResource(R.string.speaker_1), stringResource(R.string.speaker_2),
    stringResource(R.string.speaker_unknown),
)

/** Why nobody is named in this conversation. Above it, because it is needed before reading. */
private enum class Heading { WHO_IS_ME, VOICE_NOT_LEARNED, UNCLEAR }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeadingCard(reason: Heading, names: SpeakerNames, identifyMe: (Speaker) -> Unit) = Surface(
    Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer,
) {
    Column(Modifier.padding(20.dp), Arrangement.spacedBy(8.dp)) {
        if (reason == Heading.WHO_IS_ME) Text(stringResource(R.string.who_is_me), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLargeEmphasized)
        Text(
            stringResource(when (reason) {
                Heading.WHO_IS_ME -> R.string.who_is_me_text
                Heading.VOICE_NOT_LEARNED -> R.string.voices_not_learned
                Heading.UNCLEAR -> R.string.voices_unclear
            }),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (reason == Heading.WHO_IS_ME) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Speaker.VOICE_1, Speaker.VOICE_2).forEach { voice ->
                TonalButton({ identifyMe(voice) }) { Text(stringResource(R.string.i_am, names.of(voice))) }
            }
        }
    }
}

/** Where the text came from, and how far to trust it. */
@Composable
private fun Note(transcript: Transcript) {
    Column(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 8.dp), Arrangement.spacedBy(4.dp)) {
        @Composable
        fun Line(text: Int) = Text(stringResource(text), Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Line(if (transcript.engine == Engine.GEMINI) R.string.made_by_gemini else R.string.made_on_phone)
        if (transcript.sidesKnown || transcript.asksWhoIsMe) Line(R.string.sides_not_certain)
    }
}
