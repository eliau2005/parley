package app.parley.speech

import app.parley.speech.audio.CallPcm
import app.parley.speech.audio.ChannelComparison
import app.parley.speech.audio.EchoMask
import app.parley.speech.audio.Layout
import app.parley.speech.audio.LevelledTrack
import app.parley.speech.audio.Resampler
import app.parley.speech.audio.energy
import app.parley.speech.audio.percentile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.log10

class AudioTest {
    @get:Rule val folder = TemporaryFolder()

    private fun resample(input: FloatArray, rate: Int, block: Int = 960): FloatArray {
        val resampler = Resampler(rate)
        val out = mutableListOf<Float>()
        for (from in input.indices step block) {
            val piece = input.copyOfRange(from, minOf(from + block, input.size))
            val room = FloatArray(resampler.outputSize(piece.size))
            out += room.take(resampler.process(piece, piece.size, room))
        }
        val room = FloatArray(resampler.outputSize(0))
        out += room.take(resampler.finish(room))
        return out.toFloatArray()
    }

    @Test fun speechToneKeepsItsLevelAndTiming() {
        for (rate in listOf(48_000, 44_100, 8_000)) {
            val out = resample(tone(1000.0, rate, 1.0), rate)
            val expected = tone(1000.0, 16_000, 1.0)
            assertEquals(16_000, out.size)
            for (i in 1000 until 15_000) assertEquals("$rate at $i", expected[i], out[i], 0.002f)
        }
    }

    @Test fun bandUpTo6500HzPasses() {
        val out = resample(tone(6500.0, 48_000, 1.0), 48_000)
        assertEquals(tone(6500.0, 48_000, 1.0).rms(), out.rms(1000, 15_000), 0.005)
    }

    @Test fun nothingAboveNyquistFoldsBack() {
        for (hz in listOf(8500.0, 9000.0, 12_000.0, 15_000.0, 20_000.0)) {
            val out = resample(tone(hz, 48_000, 1.0), 48_000)
            val db = 20 * log10(out.rms(1000, 15_000) / 0.3536)
            assertTrue("$hz Hz leaks at $db dB", db < -70)
        }
    }

    @Test fun blockSizeDoesNotMatter() {
        val input = tone(700.0, 48_000, 0.5)
        assertArrayEquals(resample(input, 48_000, input.size), resample(input, 48_000, 101), 0f)
    }

    @Test fun skippedSilenceKeepsThePlace() {
        val sound = tone(700.0, 48_000, .5)
        val whole = resample(FloatArray(9_601) + sound, 48_000)
        val resampler = Resampler(48_000)
        repeat(9) { resampler.skipSilence(1000) }
        resampler.skipSilence(601)
        val room = FloatArray(resampler.outputSize(sound.size))
        val n = resampler.process(sound, sound.size, room)
        val skipped = (9_601 - 72 + 2) / 3
        assertArrayEquals(whole.copyOfRange(skipped, skipped + n), room.copyOf(n), 0f)
    }

    private fun pcm(left: FloatArray, right: FloatArray): CallPcm {
        val writer = CallPcm.Writer(folder.newFile(), 48_000, 2)
        for (from in left.indices step 960) writer.write(listOf(left.copyOfRange(from, from + 960), right.copyOfRange(from, from + 960)), 960)
        return writer.finish()
    }

    @Test fun oneMixIsKeptOnce() {
        val r = Noise(3)
        val left = tone(400.0, 48_000, 2.0)
        val right = FloatArray(left.size) { left[it] + (r.next() * .002).toFloat() }
        val pcm = pcm(left, right)
        assertEquals(Layout.MIX, pcm.layout)
        assertEquals(1, folder.root.listFiles()!!.size)
        assertEquals(.3536, pcm.mix.all().rms(1000, 30_000), .001)
        pcm.close()
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test fun sidesThatDifferOnlyLaterStillLineUp() {
        val shared = FloatArray(48_000)
        val pcm = pcm(shared + tone(400.0, 48_000, 2.0), shared + tone(900.0, 48_000, 2.0, level = .25))
        assertEquals(Layout.SEPARATE, pcm.layout)
        val left = pcm.left.all()
        val right = pcm.right.all()
        val wantLeft = tone(400.0, 16_000, 2.0)
        val wantRight = tone(900.0, 16_000, 2.0, level = .25)
        for (i in 1000 until 31_000) {
            assertEquals(wantLeft[i], left[16_000 + i], .002f)
            assertEquals(wantRight[i], right[16_000 + i], .002f)
        }
        pcm.close()
    }

    private fun layout(left: FloatArray, right: FloatArray) = ChannelComparison().apply {
        add(FloatArray(left.size) { (left[it] + right[it]) / 2 }, FloatArray(left.size) { (left[it] - right[it]) / 2 }, left.size)
    }.layout()

    @Test fun oneMixWithCodecNoiseIsAMix() {
        val r = Noise(3)
        val voice = FloatArray(32_000) { (r.next() * .2).toFloat() }
        val noisy = FloatArray(32_000) { voice[it] + (r.next() * .01).toFloat() }
        assertEquals(Layout.MIX, layout(voice, noisy))
    }

    @Test fun separateSidesAreSeparateDespiteTheEcho() {
        val call = MessengerCall()
        assertEquals(Layout.SEPARATE, layout(call.left, call.right))
    }

    @Test fun oneSilentSideIsSeparateAndTwoAreNot() {
        val voice = tone(300.0, 16_000, 1.0)
        val silence = FloatArray(16_000)
        assertEquals(Layout.SEPARATE, layout(voice, silence))
        assertEquals(Layout.SEPARATE, layout(silence, voice))
        assertEquals(Layout.MIX, layout(silence, silence))
    }

    @Test fun percentileInterpolatesBetweenRanks() {
        assertEquals(2.5f, floatArrayOf(4f, 1f, 3f, 2f).percentile(50.0), 1e-6f)
        assertEquals(3.7f, floatArrayOf(4f, 1f, 3f, 2f).percentile(90.0), 1e-5f)
    }

    private fun mask(call: MessengerCall) =
        EchoMask.find(call.leftTrack.energy(EchoMask.FRAME), call.rightTrack.energy(EchoMask.FRAME))

    @Test fun echoMaskMatchesThePrototype() {
        val mask = mask(MessengerCall())
        val expected = BooleanArray(1000) { it in 242 until 408 || it in 492 until 558 || it in 642 until 733 }
        assertArrayEquals(expected, BooleanArray(1000, mask::isMine))
    }

    @Test fun maskedAndLevelledSamplesMatchThePrototype() {
        val call = MessengerCall()
        val masked = mask(call).apply(call.leftTrack)
        val levelled = LevelledTrack(masked) {}
        val points = intArrayOf(157361, 157410, 157450, 157500, 90000, 100001, 128000, 164444, 176030, 215000)
        val wantMasked = floatArrayOf(.000088f, -.002023f, -.005288f, -.001394f, -.021385f, .000646f, .000267f, -.036226f, -.006592f, -.015557f)
        val wantLevelled = floatArrayOf(.000418f, -.009569f, -.024928f, -.006545f, -.064331f, .001785f, .001559f, -.077843f, -.02463f, -.086543f)
        val gotMasked = masked.all()
        val gotLevelled = levelled.all()
        for (i in points.indices) {
            assertEquals(wantMasked[i], gotMasked[points[i]], 2e-6f)
            assertEquals(wantLevelled[i], gotLevelled[points[i]], 5e-6f)
        }
        assertArrayEquals(gotLevelled, levelled.allInPieces(), 0f)
    }

    @Test fun withoutAnotherPartyTheUserIsNotMuted() {
        val call = MessengerCall()
        val silent = FloatArray(call.size / EchoMask.FRAME)
        val mask = EchoMask.find(call.leftTrack.energy(EchoMask.FRAME), silent)
        assertTrue(mask.isMine(300))
        assertFalse(mask.isMine(950))
    }

    @Test fun scratchFileHoldsBothChannelsAndGoesAway() {
        val file = folder.newFile()
        val writer = CallPcm.Writer(file, 48_000, 2)
        val left = tone(400.0, 48_000, 2.0)
        val right = tone(900.0, 48_000, 2.0, level = .25)
        for (from in left.indices step 960) {
            writer.write(listOf(left.copyOfRange(from, from + 960), right.copyOfRange(from, from + 960)), 960)
        }
        val pcm = writer.finish()
        assertEquals(Layout.SEPARATE, pcm.layout)
        assertEquals(2000, pcm.durationMs)
        assertEquals(.3536, pcm.left.all().rms(1000, 30_000), .001)
        assertEquals(.1768, pcm.right.all().rms(1000, 30_000), .001)
        val beyond = FloatArray(100) { 9f }.also { pcm.left.read(pcm.frames - 50, it) }
        assertEquals(0f, beyond[99], 0f)
        pcm.close()
        assertFalse(file.exists())
    }
}
