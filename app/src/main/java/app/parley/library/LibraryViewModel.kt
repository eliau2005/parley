package app.parley.library

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parley.AppGraph
import app.parley.backup.BackupConnector
import app.parley.core.LibraryFilter
import app.parley.core.LibraryItem
import app.parley.core.Party
import app.parley.core.RecordingsFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

data class DayGroup(val day: LocalDate, val items: List<LibraryItem>)

/** Keeps the repository's newest-first order, so each day appears once. */
fun groupByDay(items: List<LibraryItem>, zone: ZoneId): List<DayGroup> =
    items.groupBy { it.recording.startedAt.atZone(zone).toLocalDate() }.map { (day, calls) -> DayGroup(day, calls) }

/** A number can be typed with dashes and spaces, and with a country code or without. */
fun Party.matches(query: String): Boolean {
    if (query.isEmpty() || name?.contains(query, ignoreCase = true) == true) return true
    val digits = query.filter { it.isDigit() }
    val isNumber = digits.isNotEmpty() && query.none { it.isLetter() }
    val number = number
    if (!isNumber || number == null) return false
    // Israeli numbers are kept as 05…, and others as +447911…, which is 07911… at home.
    return digits in number || (digits.startsWith("972") && digits.drop(3) in number) ||
        (number.startsWith("+") && digits.length > 2 && digits[0] == '0' && digits.trimStart('0') in number)
}

enum class LibraryTab { CALLS, PEOPLE }

data class LibraryUiState(
    val loading: Boolean = true,
    val tab: LibraryTab = LibraryTab.CALLS,
    val query: String = "",
    val filter: LibraryFilter = LibraryFilter.ALL,
    val filters: List<LibraryFilter> = emptyList(),
    val days: List<DayGroup> = emptyList(),
    val people: List<Party> = emptyList(),
    val libraryIsEmpty: Boolean = false,
    val folders: Set<RecordingsFolder> = setOf(RecordingsFolder.DEFAULT),
    /** Whether a call that is only on this phone is worth marking. */
    val backupOn: Boolean = false,
    /** Any look at the phone's recordings, also one nobody asked for. */
    val looking: Boolean = false,
    /** The user pulled to refresh. */
    val refreshing: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class LibraryViewModel(private val graph: AppGraph, private val saved: SavedStateHandle) : ViewModel() {
    val connector = BackupConnector(graph)
    private val query = saved.getStateFlow(QUERY, "")
    private val filter = saved.getStateFlow(FILTER, LibraryFilter.ALL)
    private val tab = saved.getStateFlow(TAB, LibraryTab.CALLS)

    private val refreshing = MutableStateFlow(false)

    private val filters = combine(graph.recordings.stats(), graph.settings.settings) { stats, settings ->
        LibraryFilter.entries.filter {
            when (it) {
                LibraryFilter.NOT_BACKED_UP -> settings.backsUpRecordings
                LibraryFilter.CLOUD_ONLY -> stats.cloudOnly > 0
                else -> true
            }
        }
    }.distinctUntilChanged()

    /** A chosen filter that is no longer offered must not go on hiding calls. */
    private val usableFilter = combine(filter, filters) { chosen, offered -> if (chosen in offered) chosen else LibraryFilter.ALL }
        .distinctUntilChanged()

    private data class Search(val query: String, val filter: LibraryFilter, val days: List<DayGroup>)

    private val search = combine(query.debounce { if (it.isEmpty()) 0 else TYPING_PAUSE_MS }, usableFilter, ::Pair)
        .flatMapLatest { (text, filter) ->
            graph.recordings.library(text.trim(), filter).map { Search(text, filter, groupByDay(it, ZoneId.systemDefault())) }
        }.flowOn(Dispatchers.Default)

    private val people = combine(graph.recordings.parties(), query) { parties, text ->
        parties.filter { it.matches(text.trim()) }
    }

    val state: StateFlow<LibraryUiState> = combine(
        search, combine(people, tab, ::Pair), filters, combine(graph.recordings.stats(), graph.settings.settings, ::Pair),
        combine(graph.newCalls.looking, refreshing, ::Pair),
    ) { found, (parties, tab), filters, (stats, settings), (looking, refreshing) ->
        LibraryUiState(
            loading = false, tab = tab, query = found.query, filter = found.filter, filters = filters,
            days = found.days, people = parties, libraryIsEmpty = stats.recordings == 0, folders = settings.recordingsFolders,
            backupOn = settings.backsUpRecordings,
            looking = looking, refreshing = refreshing,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    fun search(text: String) { saved[QUERY] = text }
    fun filterBy(filter: LibraryFilter) { saved[FILTER] = filter }
    fun show(tab: LibraryTab) { saved[TAB] = tab }

    fun readFrom(folder: RecordingsFolder, instead: RecordingsFolder?) = graph.newCalls.readFrom(folder, instead)

    fun refresh() {
        viewModelScope.launch {
            refreshing.value = true
            graph.newCalls.start().join()
            refreshing.value = false
        }
    }

    private companion object {
        const val QUERY = "query"
        const val FILTER = "filter"
        const val TAB = "tab"
        const val TYPING_PAUSE_MS = 150L
    }
}

data class PersonUiState(
    val loading: Boolean = true, val party: Party? = null, val days: List<DayGroup> = emptyList(), val backupOn: Boolean = false,
)

class PersonViewModel(graph: AppGraph, partyKey: String) : ViewModel() {
    val state: StateFlow<PersonUiState> = combine(
        graph.recordings.parties(), graph.recordings.library(partyKey = partyKey), graph.settings.settings,
    ) { parties, calls, settings ->
        PersonUiState(false, parties.find { it.key == partyKey }, groupByDay(calls, ZoneId.systemDefault()), settings.backsUpRecordings)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PersonUiState())
}
