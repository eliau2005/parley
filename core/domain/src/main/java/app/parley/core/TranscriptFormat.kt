package app.parley.core

/** A transcript as a file, for the backup. docs/TRANSCRIPT-FILES.md describes what is in it. Implemented in :app. */
interface TranscriptFormat {
    fun write(call: Recording, transcript: Transcript): ByteArray
    /** Never throws, whatever the file holds. */
    fun read(bytes: ByteArray): ReadTranscript
}

sealed interface ReadTranscript {
    /** [call] has no audio: the file does not say where that is. */
    data class Whole(val call: Recording, val transcript: Transcript) : ReadTranscript
    /** Not such a file, or not all of one. */
    data object Damaged : ReadTranscript
    /** Made by a newer Parley, in a way that this one could only read in part. */
    data object TooNew : ReadTranscript
}
