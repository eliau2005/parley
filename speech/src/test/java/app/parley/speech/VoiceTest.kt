package app.parley.speech

import app.parley.speech.audio.ArrayTrack
import app.parley.speech.audio.EchoMask
import app.parley.speech.audio.energy
import app.parley.speech.audio.joinFrames
import app.parley.speech.voice.OwnerSample
import app.parley.speech.voice.VoiceEmbedder
import app.parley.speech.voice.VoiceTrack
import app.parley.speech.voice.blend
import app.parley.speech.voice.centre
import app.parley.speech.voice.cleanVoice
import app.parley.speech.voice.consistent
import app.parley.speech.voice.dot
import app.parley.speech.voice.ownerPrint
import app.parley.speech.voice.separateVoices
import app.parley.speech.voice.speechWindows
import app.parley.speech.voice.unit
import app.parley.speech.voice.viterbi
import app.parley.speech.voice.whichIsOwner
import app.parley.speech.voice.windows
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTest {
    private val r = Noise(99)
    private val me = r.vector()
    private val them = r.vector()

    /** The voices take turns of nine windows, blurred by noise and by overlap where they meet. */
    private val truth = BooleanArray(60) { it / 9 % 2 == 1 }
    private fun windowsOf(noise: Float) = List(truth.size) { i ->
        val v = r.vector()
        val voice = if (truth[i]) me else them
        FloatArray(v.size) { voice[it] + noise * v[it] + if (i % 9 == 0) .6f * them[it] else 0f }.unit()
    }

    private fun BooleanArray.text() = joinToString("") { if (it) "1" else "0" }

    @Test fun separationMatchesThePrototype() {
        val windows = windowsOf(2.4f)
        val owner = me.blend(r.vector(), .5f)
        val contact = them.blend(r.vector(), .8f)
        assertEquals(PROTOTYPE_ALONE, separateVoices(windows, owner, null)!!.mine.text())
        assertEquals(PROTOTYPE_WITH_CONTACT, separateVoices(windows, owner, contact)!!.mine.text())
    }

    @Test fun withoutTheOwnerVoicesAreSplitButNotNamed() {
        val found = separateVoices(windowsOf(1f), null, null)!!
        assertFalse(found.named)
        assertFalse(found.confident)
        val same = found.mine.indices.count { found.mine[it] == truth[it] }
        assertTrue("$same of 60", same >= 57 || same <= 3)
        val named = whichIsOwner(me, found.me!!, found.other!!)
        assertEquals(same >= 57, named)
    }

    @Test fun aCallWithOneVoiceTeachesNothing() {
        // A voicemail: only the other's voice, though it varies enough to be split in two.
        val stranger = List(40) { i -> them.blend(r.vector(), .5f).blend(me, if (i % 2 == 0) .25f else 0f) }
        val found = separateVoices(stranger, me, null)!!
        assertTrue(found.named)
        assertTrue(found.mine.none { it })
        assertFalse(found.confident)
        assertNull(found.me)

        val alone = separateVoices(List(40) { me.blend(r.vector(), .5f) }, me, null)!!
        assertTrue(alone.mine.all { it })
        assertFalse(alone.confident)
        assertNull(alone.other)
    }

    @Test fun learningTakesMoreThanNaming() {
        val alike = me.blend(them, .9f)
        val windows = List(40) { (if (it / 10 % 2 == 0) me else alike).blend(r.vector(), .2f) }
        assertFalse(separateVoices(windows, me, null)!!.confident)
        assertTrue(separateVoices(windowsOf(.6f), me, null)!!.confident)
    }

    @Test fun theOthersCertainVoiceIsEnoughToNameBoth() {
        val found = separateVoices(windowsOf(1f), null, them, contactIsCertain = true)!!
        assertTrue(found.named)
        assertTrue(found.mine.indices.count { found.mine[it] == truth[it] } >= 57)
        val only = separateVoices(List(20) { them.blend(r.vector(), .3f) }, null, them, contactIsCertain = true)!!
        assertTrue(only.mine.none { it })
    }

    @Test fun oneVoiceIsNotSplitInTwo() {
        val found = separateVoices(List(40) { me.blend(r.vector(), .5f) }, null, null)!!
        assertTrue(found.mine.all { it })
        assertNull(found.other)
    }

    @Test fun contactPrintOfTheOwnersOwnVoiceIsIgnored() {
        val windows = windowsOf(1f)
        assertArrayEquals(separateVoices(windows, me, null)!!.mine, separateVoices(windows, me, me)!!.mine)
    }

    @Test fun tooLittleSpeechIsLeftAlone() = assertNull(separateVoices(List(5) { me }, me, null))

    @Test fun viterbiIgnoresABlipButFollowsAChange() {
        val scores = floatArrayOf(2f, 2f, -.3f, 2f, 2f, -2f, -2f, -2f)
        assertArrayEquals(booleanArrayOf(true, true, true, true, true, false, false, false), viterbi(scores))
        assertArrayEquals(booleanArrayOf(true, true, false, true), viterbi(floatArrayOf(2f, 2f, -3f, 2f)))
    }

    @Test fun speechWindowsSkipSilence() {
        val energy = FloatArray(100) { if (it < 40) .01f else 1e-8f }
        val starts = speechWindows(energy)
        assertEquals(0, starts.first())
        assertTrue(starts.all { it % 4 == 0 && it + 9 <= 40 })
        assertTrue(speechWindows(FloatArray(10) { 1f }).isEmpty())
    }

    @Test fun windowsAreSavedAndTimedAtTheirMiddle() {
        val track = ArrayTrack(FloatArray(16_000 * 10) { .1f })
        val scratch = MemoryScratch()
        var calls = 0
        val energy = track.energy(1600)
        val first = { s: FloatArray -> calls++; floatArrayOf(s.size.toFloat(), 1f) }.let { f ->
            VoiceEmbedder(f).windows(track, energy, scratch, {}, {})
        }
        assertEquals(.75f, first.times[0], 1e-6f)
        assertEquals(1.15f, first.times[1], 1e-6f)
        assertEquals(first.times.size, calls)
        val again = VoiceEmbedder { error("not again") }.windows(track, energy, scratch, {}, {})
        assertArrayEquals(first.vectors.last(), again.vectors.last(), 0f)
    }

    @Test fun cleanVoiceTakesOnlyMomentsWithoutTheOther() {
        val call = MessengerCall()
        val l = call.leftTrack.energy(EchoMask.FRAME).joinFrames(5)
        val r = call.rightTrack.energy(EchoMask.FRAME).joinFrames(5)
        var heard = FloatArray(0)
        val voice = VoiceEmbedder { heard = it; floatArrayOf(1f) }.cleanVoice(call.leftTrack, l, r)
        assertNotNull(voice)
        // The user speaks alone from 5 to 8 and, more quietly, from 13 to 14.5 seconds.
        assertEquals(4.5, heard.size / 16_000.0, .3)
        assertNull(VoiceEmbedder { floatArrayOf(1f) }.cleanVoice(call.leftTrack, l, FloatArray(l.size) { 1f }))
    }

    @Test fun trackAnswersByNearestMomentAndByStretch() {
        val track = VoiceTrack(floatArrayOf(1f, 2f, 3f, 4f), booleanArrayOf(true, true, false, false))
        assertTrue(track.isFirst(0f))
        assertTrue(track.isFirst(2.4f))
        assertFalse(track.isFirst(2.6f))
        assertFalse(track.isFirst(9f))
        assertEquals(1, track.evidence(.5f, 3.5f))
    }

    @Test fun channelTrackFollowsTheMask() {
        val call = MessengerCall()
        val right = call.rightTrack.energy(EchoMask.FRAME)
        val track = VoiceTrack.fromChannels(EchoMask.find(call.leftTrack.energy(EchoMask.FRAME), right), right)
        assertTrue(track.evidence(5.2f, 7.8f) > 100)
        assertTrue(track.evidence(1.2f, 3.8f) < -100)
        assertEquals(0, track.evidence(18f, 19f))
    }

    @Test fun strangerAmongTheOwnersSamplesIsRejected() {
        val mine = List(6) { me.blend(r.vector(), .4f) }
        assertEquals(6, consistent(mine + them).size)
        val print = ownerPrint((mine + them).map { OwnerSample(it, certain = true) })!!
        assertEquals(6, print.samples)
        assertArrayEquals(mine.centre(), print.vector, 1e-5f)
    }

    @Test fun ownerIsNotLearnedFromMixesAlone() {
        assertNull(ownerPrint(listOf(OwnerSample(me, certain = false))))
        assertNull(ownerPrint(emptyList()))
    }

    @Test fun mixesRefineTheOwnerUnlessTheyDoNotFit() {
        val seed = OwnerSample(me.blend(r.vector(), .8f), certain = true)
        val better = ownerPrint(listOf(seed) + List(10) { OwnerSample(me, certain = false) })!!
        assertTrue((better.vector dot me) > (seed.vector dot me))
        assertEquals(11, better.samples)
        val stranger = FloatArray(me.size) { -me[it] }
        assertEquals(1, ownerPrint(listOf(seed, OwnerSample(stranger, certain = false)))!!.samples)
    }

    @Test fun ownerIsNamedOnlyWhenClear() {
        assertEquals(true, whichIsOwner(me, me, them))
        assertEquals(false, whichIsOwner(me, them, me))
        assertNull(whichIsOwner(me, me.blend(them, .01f), me))
        val neither = FloatArray(me.size) { -me[it] }
        assertNull(whichIsOwner(me, neither, neither.blend(them, .5f)))
    }

    private companion object {
        const val PROTOTYPE_ALONE = "000000000111111111001000011111111111000000000111111111000000"
        const val PROTOTYPE_WITH_CONTACT = "000000000111111111001000011111111111000000000111111111100000"
    }
}
