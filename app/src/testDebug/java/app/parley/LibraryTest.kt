package app.parley

import androidx.lifecycle.SavedStateHandle
import app.parley.core.LibraryFilter
import app.parley.core.LibraryItem
import app.parley.core.Party
import app.parley.fake.FakeAppGraph
import app.parley.fake.SampleData
import app.parley.library.LibraryTab
import app.parley.library.LibraryViewModel
import app.parley.library.groupByDay
import app.parley.library.matches
import app.parley.ui.common.avatarText
import app.parley.ui.common.matchRanges
import app.parley.ui.common.shapeIndex
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class LibraryTest {
    @get:Rule val main = MainDispatcherRule()

    private fun callAt(id: String, instant: String) =
        LibraryItem(SampleData.calls.first().copy(id = id, startedAt = Instant.parse(instant)))

    @Test fun `calls are grouped by the day where the phone is`() {
        val calls = listOf(callAt("c", "2026-03-02T06:00:00Z"), callAt("b", "2026-03-01T22:30:00Z"), callAt("a", "2026-03-01T21:30:00Z"))
        val days = groupByDay(calls, ZoneId.of("Asia/Jerusalem"))
        assertEquals(listOf(LocalDate.of(2026, 3, 2), LocalDate.of(2026, 3, 1)), days.map { it.day })
        assertEquals(listOf(listOf("c", "b"), listOf("a")), days.map { day -> day.items.map { it.recording.id } })
    }

    @Test fun `matches are found whatever the case, and overlaps are joined`() {
        assertEquals(listOf(0..4, 6..10), matchRanges("Hello hello", "hello"))
        assertEquals(listOf(0..3), matchRanges("abcd", "abc bcd"))
        assertEquals(emptyList<IntRange>(), matchRanges("abc", "  "))
    }

    @Test fun `people are found by name and by any way of writing the number`() {
        val noa = Party("0520000001", "Noa", "0520000001", 1, Instant.EPOCH)
        listOf("", "no", "052-000", "+972 52 000").forEach { assertTrue(it, noa.matches(it)) }
        listOf("Dan", "053", "a1").forEach { assertFalse(it, noa.matches(it)) }
        val emma = Party("+447911123456", "Emma", "+447911123456", 1, Instant.EPOCH)
        listOf("07911", "+44 79", "123 456").forEach { assertTrue(it, emma.matches(it)) }
        listOf("07912", "00").forEach { assertFalse(it, emma.matches(it)) }
    }

    @Test fun `a person's shape depends only on who they are`() {
        val keys = (0 until 200).map { "05200%05d".format(it) }
        assertEquals("written down, because it must not change between versions", listOf(4, 5, 6), keys.take(3).map { shapeIndex(it, 11) })
        assertEquals("every shape is used", (0 until 11).toSet(), keys.map { shapeIndex(it, 11) }.toSet())
    }

    @Test fun `an avatar has a letter, else an emoji, else nothing`() {
        mapOf("נועה" to "נ", " dana" to "D", "❤️ אמא" to "א", "👩‍👧" to "👩‍👧", "❤️" to "❤️", "052" to null, "" to null, null to null)
            .forEach { (name, text) -> assertEquals(name, text, avatarText(name)) }
    }

    @Test fun `search and filter narrow the list and survive in saved state`() = runTest {
        val graph = FakeAppGraph(RuntimeEnvironment.getApplication(), backgroundScope)
        val saved = SavedStateHandle()
        val viewModel = main.use(LibraryViewModel(graph, saved))
        assertEquals(SampleData.calls.size, viewModel.state.first { !it.loading }.days.sumOf { it.items.size })

        viewModel.search("דניאל")
        viewModel.filterBy(LibraryFilter.INCOMING)
        viewModel.show(LibraryTab.PEOPLE)
        val narrowed = viewModel.state.first { it.query == "דניאל" && it.filter == LibraryFilter.INCOMING }
        assertEquals(listOf("call-3.ogg"), narrowed.days.flatMap { it.items }.map { it.recording.id })
        assertEquals(listOf("דניאל הרט"), viewModel.state.first { it.people.size == 1 }.people.map { it.name })

        val restored = main.use(LibraryViewModel(graph, saved)).state.first { !it.loading }
        assertEquals("דניאל" to LibraryTab.PEOPLE, restored.query to restored.tab)
    }

    @Test fun `a scan hands new calls to transcription and backup, but not before onboarding`() = runTest {
        val graph = FakeAppGraph(RuntimeEnvironment.getApplication(), backgroundScope)
        graph.settings.update { it.copy(onboardingDone = false) }
        graph.newCalls.look()
        assertEquals(0, graph.recordings.scans)

        graph.settings.update { it.copy(onboardingDone = true) }
        graph.recordings.found = listOf(SampleData.calls.first().copy(id = "new.ogg", remote = null))
        graph.newCalls.look()
        assertEquals(1 to 1, graph.transcription.queueings to graph.backup.runs)
        graph.newCalls.look()
        assertEquals("also when nothing is new: an earlier scan may have been cut short", 2, graph.transcription.queueings)
    }

    @Test fun `a filter that is no longer offered stops hiding calls`() = runTest {
        val graph = FakeAppGraph(RuntimeEnvironment.getApplication(), backgroundScope)
        val viewModel = main.use(LibraryViewModel(graph, SavedStateHandle()))
        viewModel.filterBy(LibraryFilter.NOT_BACKED_UP)
        viewModel.state.first { it.filter == LibraryFilter.NOT_BACKED_UP }
        graph.settings.update { it.copy(backupEnabled = false) }
        val shown = viewModel.state.first { it.filter == LibraryFilter.ALL && LibraryFilter.NOT_BACKED_UP !in it.filters }
        assertEquals(SampleData.calls.size, shown.days.sumOf { it.items.size })
    }
}
