package app.parley.call

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.core.Occurrences
import app.parley.core.WordChange
import app.parley.ui.common.GroupCell
import app.parley.ui.common.MainButton
import app.parley.ui.common.OutlineButton
import app.parley.ui.common.RowGroup
import app.parley.ui.common.TonalButton
import app.parley.ui.common.stringWithWords

data class LearnActions(
    val always: (WordChange) -> Unit = {},
    val onlyHere: (WordChange) -> Unit = {},
    val fixExisting: (WordChange) -> Unit = {},
    val close: () -> Unit = {},
)

/** Asked once, right after a correction. Closing it any way at all means "only here". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LearnSheet(lessons: List<Lesson>, actions: LearnActions) =
    ModalBottomSheet(actions.close, containerColor = MaterialTheme.colorScheme.surfaceContainer, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(horizontal = 16.dp).padding(bottom = 16.dp),
            Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.padding(horizontal = 8.dp), Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.learn_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmallEmphasized)
                Text(stringResource(R.string.learn_text), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            RowGroup { lessons.forEach { lesson -> row { GroupCell { Question(lesson, actions) } } } }
            if (lessons.any { it.answer != null }) TonalButton(actions.close, Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.done))
            }
        }
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Question(lesson: Lesson, actions: LearnActions) {
    val (from, to) = lesson.change
    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.padding(20.dp), Arrangement.spacedBy(12.dp)) {
        Text(
            when (lesson.answer) {
                null -> stringWithWords(R.string.always_write, to, from)
                Lesson.Answer.ALWAYS -> stringWithWords(R.string.will_always_write, to, from)
                Lesson.Answer.ONLY_HERE -> stringWithWords(R.string.only_here_done, to)
            },
            style = MaterialTheme.typography.bodyLarge,
        )
        if (lesson.answer == null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MainButton({ actions.always(lesson.change) }, enabled = !lesson.working) { Text(stringResource(R.string.always)) }
            OutlineButton({ actions.onlyHere(lesson.change) }, enabled = !lesson.working) { Text(stringResource(R.string.only_here)) }
        }
        val fixed = lesson.fixed
        if (fixed != null) Text(
            stringResource(R.string.fixed_existing, placesInCalls(fixed)), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.tertiary,
        ) else if (lesson.offersMore) {
            Text(stringResource(R.string.fix_existing_optional), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlineButton({ actions.fixExisting(lesson.change) }, enabled = !lesson.working) {
                Text(stringResource(R.string.fix_existing, placesInCalls(lesson.existing!!)))
            }
        }
    }
}

/** "7 places in 4 calls": two counts, each with its own plural. */
@Composable
private fun placesInCalls(found: Occurrences) = stringResource(
    R.string.places_in_calls,
    pluralStringResource(R.plurals.places, found.places, found.places),
    pluralStringResource(R.plurals.in_calls, found.calls, found.calls),
)
