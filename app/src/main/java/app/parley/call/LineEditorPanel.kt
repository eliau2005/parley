package app.parley.call

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.player.PlayerState
import app.parley.ui.common.ContentWidth
import app.parley.ui.common.MainButton
import app.parley.ui.common.QuietButton
import app.parley.ui.common.isolate

data class EditorActions(
    val type: (String) -> Unit = {},
    val save: () -> Unit = {},
    val cancel: () -> Unit = {},
    /** Null when the audio cannot be reached. */
    val playLine: (() -> Unit)? = null,
    val stop: () -> Unit = {},
    val copy: (String) -> Unit = {},
)

/** Takes the player's place while a line is corrected, so the conversation stays in sight above it. */
@Composable
fun LineEditorPanel(draft: LineDraft, player: () -> PlayerState, actions: EditorActions) {
    // The field owns the text and the cursor; the view model keeps a copy that outlives the process.
    var value by rememberSaveable(draft.startMs, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(draft.text, TextRange(draft.text.length)))
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(draft.startMs) { focus.requestFocus() }

    Surface(shape = PanelShape, color = MaterialTheme.colorScheme.surfaceContainer) {
        Box(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = ContentWidth).verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp),
                Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.correct_line), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMediumEmphasized)
                OutlinedTextField(
                    value, { value = it; actions.type(it.text) },
                    Modifier.fillMaxWidth().focusRequester(focus),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    label = { Text(stringResource(R.string.line_text)) }, maxLines = 5, shape = MaterialTheme.shapes.large,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
                draft.problem?.let { Problem(it, draft, actions.copy) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    actions.playLine?.let { play ->
                        val playing = player().playing
                        FilledTonalIconButton(if (playing) actions.stop else play, IconButtonDefaults.shapes(), Modifier.size(48.dp)) {
                            if (playing) Icon(Icons.Filled.Stop, stringResource(R.string.stop_playing))
                            else Icon(Icons.Filled.PlayArrow, stringResource(R.string.play_line))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    QuietButton(actions.cancel) { Text(stringResource(R.string.cancel)) }
                    MainButton(actions.save, Modifier.padding(start = 8.dp), enabled = draft.canSave && draft.changed) {
                        Text(stringResource(R.string.save))
                    }
                }
            }
        }
    }
}

@Composable
private fun Problem(problem: DraftProblem, draft: LineDraft, copy: (String) -> Unit) =
    Row(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        Text(
            when (problem) {
                DraftProblem.CHANGED -> stringResource(R.string.draft_changed, isolate(draft.expected))
                DraftProblem.GONE -> stringResource(R.string.draft_gone)
                DraftProblem.FAILED -> stringResource(R.string.draft_failed)
            },
            Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
        )
        if (problem == DraftProblem.GONE) IconButton({ copy(draft.text) }) {
            Icon(Icons.Outlined.ContentCopy, stringResource(R.string.copy_correction))
        }
    }
