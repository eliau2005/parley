package app.parley.speech.work

import app.parley.core.AudioAccess
import app.parley.core.CallLanguages
import app.parley.core.Engine
import app.parley.core.ModelType
import app.parley.core.Recording
import app.parley.core.Speaker
import app.parley.core.Transcript
import app.parley.core.TranscriptionPhase
import app.parley.core.Turn
import app.parley.speech.audio.Alive
import app.parley.speech.audio.AudioDecoder
import app.parley.speech.audio.CallPcm
import app.parley.speech.audio.EchoMask
import app.parley.speech.audio.Layout
import app.parley.speech.audio.LevelledTrack
import app.parley.speech.audio.SAMPLE_RATE
import app.parley.speech.audio.Track
import app.parley.speech.audio.energy
import app.parley.speech.audio.joinFrames
import app.parley.speech.gemini.AudioFile
import app.parley.speech.gemini.GeminiEngine
import app.parley.speech.gemini.GeminiException
import app.parley.speech.gemini.GeminiKeyStore
import app.parley.speech.gemini.GeminiResult
import app.parley.speech.gemini.nameTurns
import app.parley.speech.recognition.Heard
import app.parley.speech.recognition.Word
import app.parley.speech.recognition.chooseLanguages
import app.parley.speech.recognition.dropEchoedWords
import app.parley.speech.recognition.recognize
import app.parley.speech.recognition.speechStretches
import app.parley.speech.transcript.VoicedTurn
import app.parley.speech.transcript.turnsFromMix
import app.parley.speech.transcript.turnsFromSides
import app.parley.speech.voice.CallVoices
import app.parley.speech.voice.SeparatedVoices
import app.parley.speech.voice.VoiceBook
import app.parley.speech.voice.VoiceTrack
import app.parley.speech.voice.VoiceWindows
import app.parley.speech.voice.cleanVoice
import app.parley.speech.voice.separateVoices
import app.parley.speech.voice.windows
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * A transcript together with what the call taught us about its voices (null when nothing may be kept). [geminiFailure] says
 * why the phone's own model had to step in for Gemini.
 */
internal class Transcribed(val transcript: Transcript, val voices: CallVoices?, val geminiFailure: GeminiException? = null)

/** The audio could not be fetched. That says nothing about the recording itself. */
internal class UnreachableAudio(cause: IOException) : Exception(cause.javaClass.simpleName)

/** Too little room on the phone to work in. */
internal class NoRoom : Exception()

/** The recording cannot be decoded. */
internal class UnreadableAudio(cause: Exception) : Exception(cause.javaClass.simpleName)

/** Whether Gemini may get a call. */
internal class GeminiConsent(
    /** Without it the phone's own model does the work as usual, even where Gemini's failure would leave things as they are. */
    val elsePhone: Boolean = false,
    /** The model the user has chosen, or null for our own choice. */
    val model: suspend () -> String? = { null },
    /** Asked again right before any audio leaves the phone. fromDrive: the audio was downloaded for this. */
    val mayAsk: suspend (fromDrive: Boolean) -> Boolean,
)

internal fun interface RecordingTranscriber {
    /** [languages]: those that may be spoken in it. */
    suspend fun transcribe(
        recording: Recording, engines: List<Engine>, languages: Set<String>, voiceRecognition: Boolean, scratch: Scratch,
        consent: GeminiConsent, report: (TranscriptionPhase, Int) -> Unit,
    ): Transcribed
}

/** From a recording to its turns: decode, recognise or ask Gemini, and find out who is speaking. */
internal class CallTranscriber(
    private val audio: AudioAccess,
    private val decoder: AudioDecoder,
    private val engines: SpeechEngines,
    private val gemini: GeminiEngine,
    private val geminiKey: GeminiKeyStore,
    private val voices: VoiceBook,
    private val pcmDir: File,
    private val freeSpace: () -> Long = { pcmDir.usableSpace },
    private val open: (uri: String) -> AudioFile,
) : RecordingTranscriber {

    override suspend fun transcribe(
        recording: Recording, engines: List<Engine>, languages: Set<String>, voiceRecognition: Boolean, scratch: Scratch,
        consent: GeminiConsent, report: (TranscriptionPhase, Int) -> Unit,
    ): Transcribed = withContext(Dispatchers.Default) {
        report(TranscriptionPhase.PREPARING, 0)
        pcmDir.mkdirs()
        if (freeSpace() < SPARE_BYTES + recording.durationMs * PCM_BYTES_PER_MS) throw NoRoom()
        val context = currentCoroutineContext()
        val uri = try {
            audio.openForDecoding(recording)
        } catch (e: IOException) {
            context.ensureActive()
            throw if (freeSpace() < SPARE_BYTES) NoRoom() else UnreachableAudio(e)
        }
        try {
            decode(uri, { context.ensureActive() }, report).use { pcm ->
                Call(recording, uri, pcm, languages, scratch, voiceRecognition, consent, { context.ensureActive() }, report).run(engines)
            }
        } finally {
            audio.releaseTemp(uri)
        }
    }

    private fun decode(uri: String, alive: Alive, report: (TranscriptionPhase, Int) -> Unit): CallPcm = try {
        decoder.decode(uri, File(pcmDir, "${UUID.randomUUID()}.pcm"), alive) { report(TranscriptionPhase.PREPARING, (10 * it).toInt()) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        alive()
        throw if (freeSpace() < SPARE_BYTES) NoRoom() else UnreadableAudio(e)
    }

    private companion object {
        const val SPARE_BYTES = 50L * 1024 * 1024
        /** Two lines of 16-bit samples at 16 kHz. */
        const val PCM_BYTES_PER_MS = 64L
        /** A model that hears the call as it goes writes a word a little after it was said. In seconds. */
        const val STREAMING_LAG = .2f
    }

    /** One call while it is being worked on. */
    private inner class Call(
        private val recording: Recording, private val uri: String, private val pcm: CallPcm, private val languages: Set<String>,
        private val scratch: Scratch, private val voiceRecognition: Boolean, private val consent: GeminiConsent, private val alive: Alive,
        private val report: (TranscriptionPhase, Int) -> Unit,
    ) {
        /** Only the phone's own recordings are content addresses; whatever else we were given is a copy from Drive. */
        private val fromDrive = !uri.startsWith("content:")
        /** One for each language, or fewer when languages share one. */
        private val models = CallLanguages.models(languages)
        private val separate = pcm.layout == Layout.SEPARATE
        private val rightEnergy = if (separate) pcm.right.energy(EchoMask.FRAME, alive) else FloatArray(0)
        private val leftEnergy = if (separate) pcm.left.energy(EchoMask.FRAME, alive) else FloatArray(0)
        private val mixEnergy by lazy { pcm.mix.energy(EchoMask.FRAME, alive) }
        private val mask = EchoMask.find(leftEnergy, rightEnergy)
        /** What the user has told us about the sides of this very call. */
        private val told = voices.get(recording.id)?.takeIf { it.confirmed }

        suspend fun run(engines: List<Engine>): Transcribed {
            var failure: GeminiException? = null
            for (engine in engines) {
                if (engine == Engine.ON_DEVICE) return listen(failure)
                // Seen here already, it saves reading the key and the file.
                if (!consent.mayAsk(fromDrive)) { failure = GeminiException(GeminiException.Kind.NOT_ALLOWED, "Gemini is off"); continue }
                val answer = try { askGemini() } catch (e: GeminiException) { failure = e; continue }
                val identity = identify()
                return finish(nameTurns(answer.turns, identity.track, pcm.durationMs), identity, Engine.GEMINI, answer.model)
            }
            if (failure?.kind == GeminiException.Kind.NOT_ALLOWED && consent.elsePhone) return listen(null)
            throw failure ?: IllegalArgumentException("No engine")
        }

        private suspend fun listen(geminiFailure: GeminiException?): Transcribed {
            report(TranscriptionPhase.LISTENING, 10)
            val model = models.joinToString(" + ") { it.id }
            if (separate) {
                val heard = { part: Int -> { done: Float -> report(TranscriptionPhase.LISTENING, 10 + (40 * (part + done)).toInt()) } }
                val theirs = words(LevelledTrack(pcm.right, alive), rightEnergy, "right", heard(0))
                val clean = mask.apply(pcm.left)
                val mine = words(LevelledTrack(clean, alive), clean.energy(EchoMask.FRAME, alive), "left", heard(1))
                return finish(turnsFromSides(dropEchoedWords(mine, theirs), theirs), identify(), Engine.ON_DEVICE, model, geminiFailure)
            }
            val words = words(pcm.mix, mixEnergy, "mix") {
                report(TranscriptionPhase.LISTENING, 10 + (55 * it).toInt())
            }
            if (words.isEmpty()) return finish(emptyList(), Identity.NOBODY, Engine.ON_DEVICE, model, geminiFailure)
            val identity = identify()
            val turns = turnsFromMix(words) { identity.track.isEmpty || identity.track.isFirst((it.start + it.end) / 2) }
            return finish(turns, identity, Engine.ON_DEVICE, model, geminiFailure)
        }

        /** Every model hears all of [track]. With more than one, each stretch of speech then keeps the words of one of them. */
        private fun words(track: Track, energy: FloatArray, name: String, progress: (Float) -> Unit): List<Word> {
            val heard = models.mapIndexed { i, model ->
                val key = if (model.type == ModelType.ZIPFORMER2_STREAMING && models.size == 1) name else "$name-${model.id}"
                val report = { done: Float -> progress((i + done.coerceAtMost(1f)) / models.size) }
                when (model.type) {
                    ModelType.ZIPFORMER2_STREAMING ->
                        Heard(engines.streaming(model).recognize(track, energy, EchoMask.FRAME, key, scratch, alive, report), model.evidence, STREAMING_LAG)
                    ModelType.NEMO_TRANSDUCER ->
                        Heard(engines.stretches(model).recognize(track, energy, EchoMask.FRAME, key, scratch, alive, report), model.evidence, 0f)
                }
            }
            val second = SAMPLE_RATE.toFloat() / EchoMask.FRAME
            return if (heard.size == 1) heard[0].words
            else chooseLanguages(heard, speechStretches(energy, second.toInt()).map { it.first / second..(it.last + 1) / second })
        }

        /** Whatever goes wrong here is Gemini's failure, so that the phone's own model can step in. */
        private suspend fun askGemini(): GeminiResult {
            report(TranscriptionPhase.ASKING_GEMINI, 10)
            try {
                return gemini.transcribe({ if (consent.mayAsk(fromDrive)) geminiKey.read() else null }, open(uri), pcm.layout, pcm.durationMs, consent.model(), languages) {
                    report(TranscriptionPhase.ASKING_GEMINI, 10 + (55 * it).toInt())
                }
            } catch (e: GeminiException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw GeminiException(GeminiException.Kind.NO_ANSWER, e.javaClass.simpleName)
            }
        }

        /** Without the voice model (Gemini works without it) only Gemini's own labels tell the voices of a mix apart. */
        private suspend fun identify(): Identity {
            report(TranscriptionPhase.IDENTIFYING, 90.takeIf { separate } ?: 65)
            val embedding = engines.ready()
            return if (separate) identifySides(embedding && voiceRecognition) else if (embedding) identifyMix() else Identity.NOBODY
        }

        private fun identifySides(learn: Boolean): Identity {
            val track = VoiceTrack.fromChannels(mask, rightEnergy)
            val mine = if (learn) engines.embedder().cleanVoice(pcm.left, leftEnergy.joinFrames(5), rightEnergy.joinFrames(5)) else null
            alive()
            val other = if (learn) engines.embedder().cleanVoice(pcm.right, rightEnergy.joinFrames(5), leftEnergy.joinFrames(5)) else null
            return Identity(track, named = true, mine, other, learned = true, told = told, reversed = told?.swapped == true)
        }

        private suspend fun identifyMix(): Identity {
            val windows = engines.embedder().windows(pcm.mix, mixEnergy.joinFrames(5), scratch, alive) {
                report(TranscriptionPhase.IDENTIFYING, 65 + (32 * it).toInt())
            }
            if (!voiceRecognition) return separated(windows, separateVoices(windows.vectors, null, null), null)
            // Voices the user confirmed for this very call say more than the voiceprints, which got it wrong.
            val sure = told?.takeIf { it.first != null || it.second != null }
            val owner = sure?.first ?: voices.owner()
            val contact = sure?.second ?: voices.contact(recording.partyKey)
            return separated(windows, separateVoices(windows.vectors, owner, contact, contactIsCertain = sure?.second != null), sure)
        }

        private fun separated(windows: VoiceWindows, found: SeparatedVoices?, sure: CallVoices?): Identity {
            if (found == null) return Identity.NOBODY
            return Identity(VoiceTrack(windows.times, found.mine), found.named, found.me, found.other, found.confident, sure, reversed = false)
        }

        private fun finish(
            turns: List<VoicedTurn>, identity: Identity, engine: Engine, model: String, geminiFailure: GeminiException? = null,
        ): Transcribed {
            report(TranscriptionPhase.SAVING, 98)
            val names = names(turns, identity)
            val transcript = Transcript(
                recording.id,
                turns.map { Turn(it.startMs, minOf(it.endMs, maxOf(pcm.durationMs, it.startMs)), names(it.first), it.text) },
                // Whole milliseconds, which any store keeps exactly.
                engine, model, Instant.now().truncatedTo(ChronoUnit.MILLIS),
            )
            return Transcribed(transcript, if (voiceRecognition) voicesOf(identity, turns) else null, geminiFailure)
        }

        private fun names(turns: List<VoicedTurn>, identity: Identity): (Boolean) -> Speaker {
            if (identity.named) return { first -> if (first != identity.reversed) Speaker.ME else Speaker.OTHER }
            if (!twoVoices(turns)) return { Speaker.UNKNOWN }
            return { first -> if (first == turns[0].first) Speaker.VOICE_1 else Speaker.VOICE_2 }
        }

        private fun voicesOf(identity: Identity, turns: List<VoicedTurn>): CallVoices? {
            // Unnamed voices are kept in the order in which they speak, like their names in the transcript.
            val turned = if (identity.named) identity.reversed else turns.isNotEmpty() && !turns[0].first
            val first = if (turned) identity.other else identity.first
            val second = if (turned) identity.first else identity.other
            if (!identity.named && (first == null || second == null || !twoVoices(turns))) return null
            if (first == null && second == null && !separate) return null
            val told = identity.told ?: return CallVoices(recording.id, separate, first, second, identity.named, identity.learned)
            return told.copy(separate = separate, first = first ?: told.first, second = second ?: told.second)
        }

        private fun twoVoices(turns: List<VoicedTurn>) = turns.any { it.first } && turns.any { !it.first }
    }

    /**
     * Who speaks when. [first] is the user if [named]. [told] is what the user said about this call, if that is what the
     * names go by. [reversed]: the sides of the channels are the other way round, as the user has told us.
     */
    private class Identity(
        val track: VoiceTrack, val named: Boolean, val first: FloatArray?, val other: FloatArray?,
        val learned: Boolean, val told: CallVoices?, val reversed: Boolean,
    ) {
        companion object { val NOBODY = Identity(VoiceTrack.NONE, false, null, null, learned = false, told = null, reversed = false) }
    }
}
