package app.parley

import androidx.lifecycle.SavedStateHandle
import app.parley.background.NetworkStatus
import app.parley.call.AudioTrouble
import app.parley.call.CallViewModel
import app.parley.call.SpeakerNames
import app.parley.call.asksWhoIsMe
import app.parley.call.audioTrouble
import app.parley.call.lineAt
import app.parley.call.searchTurns
import app.parley.call.sidesKnown
import app.parley.call.transcriptAsText
import app.parley.core.Engine
import app.parley.core.ModelState
import app.parley.core.Speaker
import app.parley.core.Turn
import app.parley.fake.FakeAppGraph
import app.parley.player.PlayerProblem
import app.parley.player.PlayerState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class CallViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private fun TestScope.graph() = FakeAppGraph(RuntimeEnvironment.getApplication(), backgroundScope)

    private val turns = listOf(Turn(1_000, 2_000, Speaker.ME, "One"), Turn(5_000, 6_000, Speaker.OTHER, "Two"))

    @Test fun `the current line is the last one that began`() {
        assertEquals(listOf(null, 0, 0, 1, 1), listOf(0L, 1_000, 3_000, 5_000, 99_000).map { lineAt(turns, it) })
        assertNull(lineAt(emptyList(), 10))
    }

    @Test fun `shared text names both sides`() {
        val text = transcriptAsText("Call", turns, SpeakerNames("Me", "Noa", "Speaker 1", "Speaker 2", "Speaker"))
        assertEquals("Call\n\n[0:01] Me: One\n[0:05] Noa: Two", text.filter { it.code < 0x2000 })
    }

    @Test fun `tapping a line plays from it, and another call's playback is not shown as this one's`() = runTest {
        val graph = graph()
        val viewModel = main.use(CallViewModel(graph, "call-1.ogg", SavedStateHandle()))
        viewModel.state.first { it.recording != null }
        viewModel.play("Noa", 4_000)
        val (request, from) = graph.player.requests.single()
        assertEquals("content://media/audio/1", request.uri)
        assertEquals(4_000L, from)
        assertTrue(viewModel.player.first { it.recordingId != null }.playing)

        val other = main.use(CallViewModel(graph, "call-4.ogg", SavedStateHandle()))
        assertNull(other.player.first().recordingId)
    }

    @Test fun `Drive-only audio streams, and says what is wrong when it cannot`() = runTest {
        val graph = graph()
        val viewModel = main.use(CallViewModel(graph, "call-6.ogg", SavedStateHandle()))
        val online = viewModel.state.first { it.recording != null }
        assertNull(audioTrouble(online, PlayerState()))
        assertEquals(AudioTrouble.NOT_IN_DRIVE, audioTrouble(online, PlayerState(problem = PlayerProblem.UNAVAILABLE)))
        viewModel.play("Clinic", null)
        assertEquals("parley-drive://drive-6", graph.player.requests.single().first.uri)

        graph.network.status.value = NetworkStatus(online = false, metered = true)
        assertEquals(AudioTrouble.OFFLINE, audioTrouble(viewModel.state.first { it.offline }, PlayerState()))
    }

    @Test fun `audio on the phone that cannot be played is not said to be in Drive`() = runTest {
        val graph = graph()
        graph.network.status.value = NetworkStatus(online = false, metered = true)
        graph.recordings.change("call-1.ogg") { it.copy(remote = null) }
        val viewModel = main.use(CallViewModel(graph, "call-1.ogg", SavedStateHandle()))
        val offline = viewModel.state.first { it.recording != null && !it.activity.network.online }
        assertEquals(AudioTrouble.FAILED, audioTrouble(offline, PlayerState(problem = PlayerProblem.OFFLINE)))
    }

    @Test fun `Drive audio that stopped without internet can be played when it is back`() = runTest {
        val graph = graph()
        graph.network.status.value = NetworkStatus(online = false, metered = true)
        val viewModel = main.use(CallViewModel(graph, "call-6.ogg", SavedStateHandle()))
        val stopped = PlayerState(problem = PlayerProblem.OFFLINE)
        assertEquals(AudioTrouble.OFFLINE, audioTrouble(viewModel.state.first { it.offline }, stopped))
        graph.network.status.value = NetworkStatus(online = true, metered = false)
        assertNull(audioTrouble(viewModel.state.first { it.recording != null && !it.offline }, stopped))
    }

    @Test fun `search walks round the matches in both directions`() = runTest {
        val viewModel = main.use(CallViewModel(graph(), "call-1.ogg", SavedStateHandle()))
        viewModel.state.first { it.recording != null }
        viewModel.search("חמישי")
        val first = viewModel.state.first { it.search?.matches?.isNotEmpty() == true }.search!!
        assertEquals(listOf(0, 7) to 0, first.matches to first.turn)
        viewModel.nextMatch(-1)
        assertEquals(7, viewModel.state.first { it.search?.selected == 1 }.search?.turn)
        viewModel.nextMatch(1)
        assertEquals(0, viewModel.state.first { it.search?.selected == 0 }.search?.turn)
    }

    @Test fun `opened from a library search, the call is already at the match`() = runTest {
        val graph = graph()
        val saved = SavedStateHandle()
        val viewModel = main.use(CallViewModel(graph, "call-1.ogg", saved, openAt = "יום חמישי"))
        assertEquals(0, viewModel.state.first { it.search?.matches?.isNotEmpty() == true }.search?.turn)
        viewModel.closeSearch()
        assertNull("closed stays closed", main.use(CallViewModel(graph, "call-1.ogg", saved, openAt = "יום חמישי")).state.first { !it.loading }.search)
    }

    @Test fun `a line must have every word, unless no line has them all`() {
        val turns = listOf("a good day", "day one", "Thursday, a day off").map { Turn(0, 1, Speaker.ME, it) }
        assertEquals(listOf(2), searchTurns(turns, "day thursday"))
        assertEquals(listOf(0, 1, 2), searchTurns(turns, "good one off"))
        assertEquals(emptyList<Int>(), searchTurns(turns, " "))
    }

    @Test fun `naming one voice names both`() = runTest {
        val graph = graph()
        val voices = graph.transcripts.get("call-1.ogg")!!.let { t ->
            t.copy(turns = t.turns.map { it.copy(speaker = if (it.speaker == Speaker.OTHER) Speaker.VOICE_1 else Speaker.VOICE_2) })
        }
        graph.transcripts.save(voices)
        assertTrue(voices.asksWhoIsMe && !voices.sidesKnown)
        main.use(CallViewModel(graph, "call-1.ogg", SavedStateHandle())).identifyMe(Speaker.VOICE_2)
        val named = graph.transcripts.get("call-1.ogg")!!
        assertEquals(listOf(Speaker.OTHER, Speaker.ME), named.turns.take(2).map { it.speaker })
        assertTrue(named.sidesKnown && !named.asksWhoIsMe)
    }

    @Test fun `without a model one press queues the call and downloads`() = runTest {
        val graph = graph()
        graph.transcription.models.value = ModelState.Missing
        main.use(CallViewModel(graph, "call-8.ogg", SavedStateHandle())).getModelAndTranscribe()
        assertEquals(listOf("call-8.ogg" to Engine.ON_DEVICE), graph.transcription.asked)
        assertTrue(graph.transcription.models.value is ModelState.Downloading)
    }

    @Test fun `swapping exchanges the sides`() = runTest {
        val graph = graph()
        val before = graph.transcripts.get("call-1.ogg")!!.turns.first().speaker
        main.use(CallViewModel(graph, "call-1.ogg", SavedStateHandle())).swapSides()
        assertEquals(Speaker.OTHER to Speaker.ME, before to graph.transcripts.get("call-1.ogg")!!.turns.first().speaker)
    }
}
