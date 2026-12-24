package app.parley.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.parley.AppGraph
import app.parley.R
import app.parley.core.LearnedWord
import app.parley.ui.common.ContentWidth
import app.parley.ui.common.GroupCell
import app.parley.ui.common.GroupGap
import app.parley.ui.common.Loading
import app.parley.ui.common.LocalGroupPlace
import app.parley.ui.common.Message
import app.parley.ui.common.PageScaffold
import app.parley.ui.common.isolate
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class WordsUiState(val loading: Boolean = true, val words: List<LearnedWord> = emptyList())

class WordsViewModel(private val graph: AppGraph) : ViewModel() {
    val state: StateFlow<WordsUiState> = graph.words.words().map { WordsUiState(false, it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WordsUiState())

    fun remove(word: LearnedWord) { graph.appScope.launch { graph.words.forget(word.id) } }
    fun putBack(word: LearnedWord) { graph.appScope.launch { graph.words.learn(word.change) } }
}

@Composable
fun WordsRoute(viewModel: WordsViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val removed = stringResource(R.string.word_removed)
    val undo = stringResource(R.string.undo)
    WordsScreen(state, onBack, snackbar) { word ->
        viewModel.remove(word)
        scope.launch { if (snackbar.showSnackbar(removed, undo) == SnackbarResult.ActionPerformed) viewModel.putBack(word) }
    }
}

@Composable
fun WordsScreen(state: WordsUiState, onBack: () -> Unit, snackbar: SnackbarHostState, onRemove: (LearnedWord) -> Unit) = PageScaffold(
    stringResource(R.string.words_title), onBack, snackbar,
) { insets ->
    Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
        when {
            state.loading -> Loading()
            state.words.isEmpty() -> Message(
                Icons.Outlined.EditNote, stringResource(R.string.words_empty_title), stringResource(R.string.words_empty_text),
            )
            else -> LazyColumn(
                Modifier.widthIn(max = ContentWidth).fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(GroupGap),
            ) {
                item {
                    Text(stringResource(R.string.words_text), Modifier.padding(horizontal = 4.dp).padding(bottom = 16.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                itemsIndexed(state.words, key = { _, word -> word.id }) { index, word ->
                    CompositionLocalProvider(LocalGroupPlace provides (index to state.words.size)) {
                        GroupCell(Modifier.animateItem()) { WordRow(word) { onRemove(word) } }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordRow(word: LearnedWord, onRemove: () -> Unit) {
    val (from, to) = word.change
    val used = if (word.timesUsed == 0) stringResource(R.string.word_not_used)
    else pluralStringResource(R.plurals.word_used, word.timesUsed, word.timesUsed)
    val spoken = stringResource(R.string.word_spoken, isolate(to), isolate(from), used)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = spoken }, Arrangement.spacedBy(2.dp)) {
            // An icon, because it mirrors with the layout; an arrow character would point the wrong way in Hebrew.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(isolate(from), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(isolate(to), style = MaterialTheme.typography.titleMediumEmphasized)
            }
            Text(used, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onRemove) { Icon(Icons.Outlined.Delete, stringResource(R.string.remove_word, isolate(to))) }
    }
}
