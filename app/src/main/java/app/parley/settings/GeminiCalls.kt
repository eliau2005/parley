package app.parley.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.parley.AppGraph
import app.parley.R
import app.parley.core.CallLength
import app.parley.core.GeminiRule
import app.parley.core.Party
import app.parley.core.Settings
import app.parley.library.callsAndNumber
import app.parley.ui.common.ConfirmDialog
import app.parley.ui.common.ContentWidth
import app.parley.ui.common.GroupGap
import app.parley.ui.common.Loading
import app.parley.ui.common.LocalGroupPlace
import app.parley.ui.common.MainButton
import app.parley.ui.common.PageScaffold
import app.parley.ui.common.RowGroup
import app.parley.ui.common.groupColors
import app.parley.ui.common.groupSwitchShapes
import app.parley.ui.common.partyName
import app.parley.ui.theme.page
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant

/** Which calls Gemini transcribes without being asked for each. */
enum class GeminiShare { ALL, SOME, NONE }

val Settings.geminiShare: GeminiShare
    get() = when {
        !geminiEnabled -> GeminiShare.NONE
        geminiRule.everything -> GeminiShare.ALL
        else -> GeminiShare.SOME
    }

data class GeminiCallsUiState(
    val loading: Boolean = true, val share: GeminiShare = GeminiShare.NONE, val rule: GeminiRule = GeminiRule(), val people: List<Party> = emptyList(),
)

class GeminiCallsViewModel(private val graph: AppGraph) : ViewModel() {
    val state: StateFlow<GeminiCallsUiState> = combine(graph.settings.settings, graph.recordings.parties()) { settings, people ->
        GeminiCallsUiState(false, settings.geminiShare, settings.geminiRule, people)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GeminiCallsUiState())

    /** Everything at once, so that no call is sent because of a choice that was only half made. Outlives this screen. */
    fun save(share: GeminiShare, rule: GeminiRule) {
        graph.appScope.launch {
            val hasKey = graph.transcription.geminiKeySet.value
            graph.settings.update {
                when {
                    share == GeminiShare.NONE || !hasKey -> it.withoutAutomaticGemini()
                    share == GeminiShare.ALL -> it.copy(geminiEnabled = true, geminiRule = GeminiRule())
                    else -> it.copy(geminiEnabled = true, geminiRule = rule)
                }
            }
            graph.transcription.reschedule()
        }
    }
}

@Composable
fun GeminiCallsRoute(viewModel: GeminiCallsViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    GeminiCallsScreen(state, onBack) { share, rule ->
        viewModel.save(share, rule)
        onBack()
    }
}

@Composable
fun GeminiCallsScreen(state: GeminiCallsUiState, onBack: () -> Unit, onSave: (GeminiShare, GeminiRule) -> Unit) {
    if (state.loading) return PageScaffold(stringResource(R.string.gemini_calls), onBack) { Loading() }
    val saved = state.rule
    var share by rememberSaveable { mutableStateOf(state.share) }
    var onlyPeople by rememberSaveable { mutableStateOf(saved.people != null) }
    var picked by rememberSaveable { mutableStateOf(saved.people.orEmpty().toList()) }
    var length by rememberSaveable { mutableStateOf(saved.length) }
    var minutes by rememberSaveable { mutableStateOf(saved.minutes.toString()) }
    var search by rememberSaveable { mutableStateOf("") }
    var asking by rememberSaveable { mutableStateOf(false) }

    val number = minutes.toIntOrNull()?.takeIf { it > 0 }
    val rule = GeminiRule(picked.toSet().takeIf { onlyPeople }, length, number ?: saved.minutes)
    // What still has to be chosen before this means anything, or null.
    val missing = when {
        share != GeminiShare.SOME -> null
        onlyPeople && picked.isEmpty() -> R.string.gemini_calls_no_people
        length != CallLength.ANY && number == null -> R.string.gemini_calls_no_minutes
        rule.everything -> R.string.gemini_calls_no_condition
        else -> null
    }
    val changed = share != state.share || share == GeminiShare.SOME && rule != saved

    PageScaffold(
        stringResource(R.string.gemini_calls), onBack,
        bottomBar = {
            SaveBar(missing, if (changed || missing != null) R.string.save else R.string.done) {
                when {
                    // Whoever has just connected Gemini may be content with what is chosen already.
                    !changed -> onBack()
                    // From here on calls are sent without a tap for each, which takes a yes of its own.
                    state.share == GeminiShare.NONE -> asking = true
                    else -> onSave(share, rule)
                }
            }
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            val people = rememberPeople(state.people, saved.people.orEmpty()).filter { person ->
                listOfNotNull(person.name, person.number).any { it.contains(search.trim(), ignoreCase = true) }
            }
            LazyColumn(
                Modifier.widthIn(max = ContentWidth).fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(GroupGap),
            ) {
                item {
                    Note(R.string.gemini_calls_text)
                    RowGroup {
                        GeminiShare.entries.forEach { row { ChoiceRow(stringResource(it.label), stringResource(it.detail), share == it) { share = it } } }
                    }
                }
                if (share != GeminiShare.SOME) return@LazyColumn
                item {
                    Heading(R.string.gemini_length)
                    RowGroup {
                        CallLength.entries.forEach { row { ChoiceRow(stringResource(it.label), null, length == it) { length = it } } }
                    }
                    if (length != CallLength.ANY) OutlinedTextField(
                        minutes, { text -> minutes = text.filter(Char::isDigit).take(3) }, Modifier.fillMaxWidth().padding(top = 12.dp), singleLine = true,
                        label = { Text(stringResource(R.string.gemini_minutes)) }, isError = number == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    )
                }
                item {
                    Heading(R.string.gemini_people)
                    RowGroup {
                        row { ChoiceRow(stringResource(R.string.gemini_everyone), null, !onlyPeople) { onlyPeople = false } }
                        row { ChoiceRow(stringResource(R.string.gemini_only_people), stringResource(R.string.gemini_only_people_detail), onlyPeople) { onlyPeople = true } }
                    }
                }
                if (!onlyPeople) return@LazyColumn
                item {
                    OutlinedTextField(
                        search, { search = it }, Modifier.fillMaxWidth().padding(vertical = 12.dp), singleLine = true, shape = MaterialTheme.shapes.extraLarge,
                        leadingIcon = { Icon(Icons.Outlined.Search, null) }, placeholder = { Text(stringResource(R.string.gemini_search_people)) },
                    )
                    if (people.isEmpty()) Note(R.string.gemini_nobody_found)
                }
                itemsIndexed(people, key = { _, person -> person.key }) { index, person ->
                    CompositionLocalProvider(LocalGroupPlace provides (index to people.size)) {
                        val on = person.key in picked
                        PersonRow(person, on) { picked = if (on) picked - person.key else picked + person.key }
                    }
                }
            }
        }
    }
    if (asking) ConfirmDialog(
        stringResource(R.string.gemini_auto_title), stringResource(R.string.gemini_auto_text), stringResource(R.string.gemini_accept),
        { onSave(share, rule) }, { asking = false },
    )
}

/** Those chosen before come first. One who is not in the library any more stays in sight, or could not be taken out. */
@Composable
private fun rememberPeople(people: List<Party>, chosen: Set<String>): List<Party> = remember(people, chosen) {
    val gone = (chosen - people.map { it.key }.toSet()).map { Party(it, it, null, 0, Instant.EPOCH) }
    people.filter { it.key in chosen } + gone + people.filter { it.key !in chosen }
}

@Composable
private fun Heading(text: Int) = Text(
    stringResource(text), Modifier.padding(horizontal = 12.dp).padding(top = 24.dp, bottom = 10.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary,
)

@Composable
private fun Note(text: Int) = Text(
    stringResource(text), Modifier.padding(horizontal = 4.dp).padding(bottom = 16.dp),
    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun ChoiceRow(title: String, detail: String?, on: Boolean, onClick: () -> Unit) =
    PickRow(on, Role.RadioButton, { RadioButton(on, onClick = null) }, detail, onClick) { Text(title) }

@Composable
private fun PersonRow(person: Party, on: Boolean, onClick: () -> Unit) =
    PickRow(on, Role.Checkbox, { Checkbox(on, onCheckedChange = null) }, if (person.calls > 0) callsAndNumber(person) else null, onClick) {
        Text(partyName(LocalContext.current, person.name, person.number), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

@Composable
private fun PickRow(on: Boolean, kind: Role, mark: @Composable () -> Unit, detail: String?, onClick: () -> Unit, title: @Composable () -> Unit) {
    val (index, count) = LocalGroupPlace.current
    val colors = groupColors()
    SegmentedListItem(
        on, { _: Boolean -> onClick() }, groupSwitchShapes(index, count), Modifier.semantics { role = kind }, leadingContent = mark,
        supportingContent = detail?.let { { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
        verticalAlignment = Alignment.CenterVertically,
        colors = colors.copy(selectedContainerColor = colors.containerColor, selectedContentColor = colors.contentColor,
            selectedLeadingContentColor = colors.leadingContentColor),
        content = title,
    )
}

@Composable
private fun SaveBar(missing: Int?, label: Int, onClick: () -> Unit) = Surface(color = MaterialTheme.colorScheme.page) {
    Box(Modifier.fillMaxWidth().navigationBarsPadding().imePadding(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = ContentWidth).padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(8.dp)) {
            if (missing != null) Text(stringResource(missing), Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            MainButton(onClick, Modifier.fillMaxWidth(), enabled = missing == null) { Text(stringResource(label)) }
        }
    }
}

/** The choice in a few words, for the row in Settings. */
@Composable
fun geminiCallsSummary(settings: Settings): String {
    val rule = settings.geminiRule
    if (settings.geminiShare != GeminiShare.SOME) return stringResource(settings.geminiShare.label)
    val people = rule.people?.let { pluralStringResource(R.plurals.gemini_people_chosen, it.size, it.size) }
    val length = when (rule.length) {
        CallLength.ANY -> null
        CallLength.AT_LEAST -> pluralStringResource(R.plurals.gemini_at_least, rule.minutes, rule.minutes)
        CallLength.AT_MOST -> pluralStringResource(R.plurals.gemini_at_most, rule.minutes, rule.minutes)
    }
    return if (people != null && length != null) stringResource(R.string.gemini_both_conditions, people, length) else people ?: length.orEmpty()
}

private val GeminiShare.label: Int
    get() = when (this) {
        GeminiShare.ALL -> R.string.gemini_share_all
        GeminiShare.SOME -> R.string.gemini_share_some
        GeminiShare.NONE -> R.string.gemini_share_none
    }

private val GeminiShare.detail: Int
    get() = when (this) {
        GeminiShare.ALL -> R.string.gemini_share_all_detail
        GeminiShare.SOME -> R.string.gemini_share_some_detail
        GeminiShare.NONE -> R.string.gemini_share_none_detail
    }

private val CallLength.label: Int
    get() = when (this) {
        CallLength.ANY -> R.string.gemini_length_any
        CallLength.AT_LEAST -> R.string.gemini_length_at_least
        CallLength.AT_MOST -> R.string.gemini_length_at_most
    }
