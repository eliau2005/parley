package app.parley.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.activity.ActivityState
import app.parley.activity.StatusLine
import app.parley.core.BackupProblem
import app.parley.core.LibraryFilter
import app.parley.core.LibraryItem
import app.parley.core.Party
import app.parley.core.RecordingsFolder
import app.parley.folder.FolderActions
import app.parley.folder.folderNames
import app.parley.ui.common.Avatar
import app.parley.ui.common.ChoiceButtons
import app.parley.ui.common.ContentWidth
import app.parley.ui.common.Formats
import app.parley.ui.common.GroupGap
import app.parley.ui.common.Loading
import app.parley.ui.common.MainButton
import app.parley.ui.common.Message
import app.parley.ui.common.QuietButton
import app.parley.ui.common.RefreshIndicator
import app.parley.ui.common.TonalButton
import app.parley.ui.common.groupColors
import app.parley.ui.common.groupRowShapes
import app.parley.ui.common.isolate
import app.parley.ui.common.ltr
import app.parley.ui.common.partyName
import app.parley.ui.common.rememberFormats
import app.parley.ui.common.rememberToday
import app.parley.ui.common.sharedAvatar
import app.parley.ui.theme.group
import app.parley.ui.theme.page
import java.time.LocalDate
import kotlinx.coroutines.flow.drop

data class LibraryActions(
    val search: (String) -> Unit = {},
    val filterBy: (LibraryFilter) -> Unit = {},
    val show: (LibraryTab) -> Unit = {},
    val refresh: () -> Unit = {},
    val openCall: (LibraryItem) -> Unit = {},
    val openPerson: (key: String) -> Unit = {},
    val openActivity: () -> Unit = {},
    val signIn: () -> Unit = {},
    val openFreeUp: () -> Unit = {},
    val openSettings: () -> Unit = {},
    val allowAudio: () -> Unit = {},
    val openAppSettings: () -> Unit = {},
    val folder: FolderActions = FolderActions(),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    state: LibraryUiState,
    activity: ActivityState,
    canReadAudio: Boolean,
    actions: LibraryActions,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    /** News that can wait. Not shown while something needs the user, nor among the answers to a search. */
    news: (@Composable () -> Unit)? = null,
    /** Floats over the calls. Not shown while something needs the user, nor over the answers to a search. */
    banner: (@Composable () -> Unit)? = null,
    /** Android has been told not to let Parley work while it is closed. */
    backgroundRestricted: Boolean = false,
    bottomBar: @Composable () -> Unit = {},
) {
    val calls = rememberLazyListState()
    val people = rememberLazyListState()
    // A new question starts from its first answer. The first value is only the screen coming back.
    val question by rememberUpdatedState(state.query to state.filter)
    LaunchedEffect(Unit) {
        snapshotFlow { question }.drop(1).collect { calls.scrollToItem(0); people.scrollToItem(0) }
    }
    Scaffold(
        bottomBar = bottomBar,
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.page,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { insets ->
        val shownBanner = banner.takeIf { !state.loading && activity.problem == null && state.query.isBlank() }
        var bannerHeight by remember { mutableIntStateOf(0) }
        Column(Modifier.fillMaxSize().padding(top = insets.calculateTopPadding()), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = ContentWidth)) {
                SearchField(state.query, actions)
                if (!canReadAudio && !state.libraryIsEmpty && !state.loading)
                    NoAccessLine(R.string.access_lost, R.string.allow_access, actions.allowAudio)
                else if (backgroundRestricted && !state.libraryIsEmpty && !state.loading)
                    NoAccessLine(R.string.background_restricted, R.string.update_permission_open, actions.openAppSettings)
                StatusLine(activity, if (activity.problem == BackupProblem.NEEDS_SIGN_IN) actions.signIn else actions.openActivity)
                ChoiceButtons(
                    LibraryTab.entries, state.tab, actions.show, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                ) { stringResource(if (it == LibraryTab.CALLS) R.string.tab_calls else R.string.tab_people) }
            }
            val padding = PaddingValues(
                // So that the last call can be brought out from under the banner.
                bottom = insets.calculateBottomPadding() + 16.dp + if (shownBanner == null) 0.dp else with(LocalDensity.current) { bannerHeight.toDp() },
            )
            val pull = rememberPullToRefreshState()
            PullToRefreshBox(
                state.refreshing, actions.refresh, Modifier.widthIn(max = ContentWidth).fillMaxSize(), pull,
                indicator = { RefreshIndicator(pull, state.refreshing, Modifier.align(Alignment.TopCenter)) },
            ) {
                when {
                    state.loading -> Loading()
                    state.libraryIsEmpty && !canReadAudio -> Message(
                        Icons.Outlined.FolderOff, stringResource(R.string.no_access_title), stringResource(R.string.no_access_text),
                    ) { MainButton(actions.allowAudio) { Text(stringResource(R.string.allow_access)) } }
                    state.libraryIsEmpty && state.looking -> Loading()
                    state.libraryIsEmpty -> Message(
                        Icons.Outlined.PhoneInTalk, stringResource(R.string.empty_title),
                        folderNames(state.folders).let {
                            if (state.folders.size == 1) stringResource(R.string.empty_text, it) else stringResource(R.string.empty_text_folders, it)
                        },
                    ) {
                        TonalButton(actions.refresh) { Text(stringResource(R.string.look_again)) }
                        QuietButton({ actions.folder.choose(null) }) { Text(stringResource(R.string.folder_add)) }
                        if (RecordingsFolder.DEFAULT !in state.folders) QuietButton(actions.folder.useDefault) {
                            Text(stringResource(R.string.folder_default))
                        }
                    }
                    state.tab == LibraryTab.PEOPLE -> People(state, actions.openPerson, padding, people)
                    else -> Calls(
                        state, actions, padding, calls,
                        news.takeIf { canReadAudio && activity.problem == null && state.query.isBlank() && state.filter == LibraryFilter.ALL },
                    )
                }
            }
        }
        if (shownBanner != null) Box(Modifier.fillMaxSize().padding(insets), Alignment.BottomCenter) {
            Box(Modifier.widthIn(max = ContentWidth).onSizeChanged { bannerHeight = it.height }) { shownBanner() }
        }
    }
}

/** Without it new calls or their transcripts would simply stop appearing, with nothing to say why. */
@Composable
private fun NoAccessLine(text: Int, action: Int, onAllow: () -> Unit) = Surface(
    onAllow, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    shape = MaterialTheme.shapes.largeIncreased, color = MaterialTheme.colorScheme.errorContainer,
) {
    Row(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Text(stringResource(text), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(action), style = MaterialTheme.typography.labelLargeEmphasized)
    }
}

@Composable
private fun SearchField(query: String, actions: LibraryActions) {
    // The field owns its text while typing, so a slow search can never move the cursor or drop a letter.
    var text by rememberSaveable { mutableStateOf(query) }
    val focus = LocalFocusManager.current
    val set = { value: String -> text = value; actions.search(value) }
    BackHandler(text.isNotEmpty()) { set(""); focus.clearFocus() }
    TextField(
        text, set,
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 56.dp),
        placeholder = { Text(stringResource(R.string.search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        trailingIcon = {
            Row {
                if (text.isNotEmpty()) IconButton({ set("") }) {
                    Icon(Icons.Outlined.Close, stringResource(R.string.clear_search))
                }
                MainMenu(actions)
            }
        },
        singleLine = true,
        shape = CircleShape,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            focusedContainerColor = MaterialTheme.colorScheme.group,
            unfocusedContainerColor = MaterialTheme.colorScheme.group,
        ),
    )
}

@Composable
private fun MainMenu(actions: LibraryActions) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.menu)) }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.large) {
            DropdownMenuItem(
                { Text(stringResource(R.string.activity_title)) }, { open = false; actions.openActivity() },
                leadingIcon = { Icon(Icons.Outlined.Timeline, null) },
            )
            DropdownMenuItem(
                { Text(stringResource(R.string.free_up_title)) }, { open = false; actions.openFreeUp() },
                leadingIcon = { Icon(Icons.Outlined.CleaningServices, null) },
            )
            DropdownMenuItem(
                { Text(stringResource(R.string.settings_title)) }, { open = false; actions.openSettings() },
                leadingIcon = { Icon(Icons.Outlined.Settings, null) },
            )
        }
    }
}

@Composable
private fun Calls(
    state: LibraryUiState, actions: LibraryActions, padding: PaddingValues, list: LazyListState, news: (@Composable () -> Unit)?,
) {
    Column(Modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.filters, key = { it }) { filter ->
                val chosen = state.filter == filter
                FilterChip(
                    chosen, { actions.filterBy(filter) }, { Text(stringResource(filter.label)) }, FilterChipDefaults.shapes(),
                    leadingIcon = if (chosen) ({ Icon(Icons.Outlined.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
                )
            }
        }
        if (state.days.isEmpty()) NothingFound(state.query)
        else CallDays(state.days, state.query, state.backupOn, actions.openCall, padding, list, news)
    }
}

@Composable
private fun NothingFound(query: String, emptyText: Int = R.string.search_empty_text) = Message(
    Icons.Outlined.SearchOff,
    if (query.isBlank()) stringResource(R.string.filter_empty_title) else stringResource(R.string.search_empty_title, isolate(query.trim())),
    stringResource(if (query.isBlank()) R.string.filter_empty_text else emptyText),
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CallDays(
    days: List<DayGroup>,
    query: String,
    backupOn: Boolean,
    openCall: (LibraryItem) -> Unit,
    padding: PaddingValues,
    list: LazyListState = rememberLazyListState(),
    top: (@Composable () -> Unit)? = null,
) {
    val formats = rememberFormats()
    val today = rememberToday()
    // A list keeps its place when something is added above. Someone who is at its top should see what was added there.
    LaunchedEffect(top != null) {
        if (top != null && list.firstVisibleItemIndex <= 1 && list.firstVisibleItemScrollOffset == 0) list.requestScrollToItem(0)
    }
    LazyColumn(Modifier.fillMaxSize(), list, padding) {
        if (top != null) item(contentType = "top") { top() }
        days.forEach { (day, calls) ->
            stickyHeader(key = day.toEpochDay(), contentType = "day") { DayHeader(day, today, formats) }
            itemsIndexed(calls, key = { _, call -> call.recording.id }, contentType = { _, _ -> "call" }) { index, item ->
                CallRow(
                    item, query, backupOn, formats, groupRowShapes(index, calls.size), { openCall(item) },
                    Modifier.animateItem().padding(horizontal = 12.dp).padding(bottom = GroupGap),
                )
            }
        }
    }
}

@Composable
private fun DayHeader(day: LocalDate, today: LocalDate, formats: Formats) = Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.page) {
    Text(
        formats.day(day, today),
        Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun People(state: LibraryUiState, openPerson: (String) -> Unit, padding: PaddingValues, list: LazyListState) {
    if (state.people.isEmpty()) return NothingFound(state.query, R.string.people_empty_text)
    val formats = rememberFormats()
    val today = rememberToday()
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 12.dp), list, PaddingValues(top = 12.dp, bottom = padding.calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(GroupGap),
    ) {
        itemsIndexed(state.people, key = { _, person -> person.key }) { index, person ->
            SegmentedListItem(
                { openPerson(person.key) }, groupRowShapes(index, state.people.size), Modifier.animateItem(), colors = groupColors(),
                leadingContent = { Avatar(person.name, person.key, Modifier.sharedAvatar(personAvatarKey(person.key)), 56.dp) },
                trailingContent = { Text(formats.lastSeen(person.lastCallAt, today), style = MaterialTheme.typography.bodySmall) },
                supportingContent = { Text(callsAndNumber(person)) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(partyName(LocalContext.current, person.name, person.number), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMediumEmphasized)
            }
        }
    }
}

/** Joins the avatar in the list of people with the one on the person's own page. */
fun personAvatarKey(partyKey: String) = "person-$partyKey"

@Composable
fun callsAndNumber(person: Party): String {
    val calls = pluralStringResource(R.plurals.calls, person.calls, person.calls)
    val number = person.number.takeIf { person.name != null }?.let(::ltr)
    return if (number == null) calls else stringResource(R.string.number_and_calls, number, calls)
}

private val LibraryFilter.label: Int
    get() = when (this) {
        LibraryFilter.ALL -> R.string.filter_all
        LibraryFilter.INCOMING -> R.string.filter_incoming
        LibraryFilter.OUTGOING -> R.string.filter_outgoing
        LibraryFilter.MESSENGERS -> R.string.filter_messengers
        LibraryFilter.TRANSCRIBED -> R.string.filter_transcribed
        LibraryFilter.NOT_BACKED_UP -> R.string.filter_not_backed_up
        LibraryFilter.CLOUD_ONLY -> R.string.filter_drive_only
    }
