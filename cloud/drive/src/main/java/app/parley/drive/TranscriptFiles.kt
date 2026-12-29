package app.parley.drive

import app.parley.core.ReadTranscript
import app.parley.core.Recording
import app.parley.core.RecordingRepository
import app.parley.core.Transcript
import app.parley.core.TranscriptFormat
import app.parley.core.TranscriptRepository
import java.security.MessageDigest

/**
 * The transcripts in Drive beside those on this phone, for [TranscriptBackup] and [TranscriptRestore].
 *
 * More than one phone can use the same Drive, so that a file differs from what this phone would write does not say which of
 * the two is right. [DriveMemory.transcripts] therefore keeps the version of each file that this phone last read or wrote.
 * While Drive has that version, a difference is a change made here. Any other version is read first, and [whoWins] decides.
 * Losing that memory costs only reading the files again.
 *
 * Used only within a run of [BackupRunner], never by two at once.
 */
internal class TranscriptFiles(
    private val recordings: RecordingRepository,
    private val transcripts: TranscriptRepository,
    private val client: DriveClient,
    private val store: DriveStore,
    private val format: TranscriptFormat,
) {
    /** A transcript with words, and the file this phone would write for it. */
    class OnPhone(val call: Recording, val transcript: Transcript, val bytes: ByteArray) {
        val id get() = call.id
        val md5: String by lazy { md5Of(bytes) }
    }

    sealed interface InDrive {
        data object Nothing : InDrive
        /** The version this phone last read or wrote. */
        class Known(val file: DriveFile, val md5: String) : InDrive
        class Other(val file: DriveFile, val md5: String, val content: ReadTranscript.Whole) : InDrive
        /** There are files, and none can be read. */
        data object Damaged : InDrive
        data object TooNew : InDrive
    }

    enum class Winner {
        /** Nothing to do. */
        SAME,
        DRIVE,
        PHONE,
        /** Neither may replace the other. The phone keeps its own, and Drive gets it as one more file. */
        BOTH,
        /** The phone keeps its own, and Drive the other. */
        EACH_ITS_OWN,
    }

    /** Changes to the memory that are not in [store] yet: each change there writes all of it. */
    private val unsaved = mutableMapOf<String, KnownTranscript>()

    /** By recording id, the newest file first. */
    suspend fun list(): Map<String, List<DriveFile>> {
        val listed = client.list("${DriveClient.hasProperty(RecordingFile.TYPE, RecordingFile.TYPE_TRANSCRIPT)} and trashed=false")
            .filter { it.trashed == false }
            .mapNotNull { file -> RecordingFile.transcriptOf(file)?.let { it to file } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, files) -> files.sortedByDescending(RecordingFile::createdAt) }
        // Files made moments ago may not show up in the search yet, and must not be made twice.
        val (found, gone) = store.memory.transcripts.filterKeys { it !in listed }.mapValues { (_, known) -> client.get(known.fileId) }
            .entries.partition { it.value?.trashed == false }
        if (gone.isNotEmpty()) store.update { memory -> memory.copy(transcripts = memory.transcripts - gone.map { it.key }.toSet()) }
        return listed + found.associate { (id, file) -> id to listOf(file!!) }
    }

    /** Null when there is no such call, or no words in its transcript. */
    suspend fun onPhone(id: String): OnPhone? {
        val call = recordings.get(id) ?: return null
        val transcript = transcripts.get(id)?.takeIf { it.hasWords } ?: return null
        return OnPhone(call, transcript, format.write(call, transcript))
    }

    /** True when it is certain, without reading anything, that this phone has seen the newest file. */
    fun knows(phone: OnPhone?, files: List<DriveFile>): Boolean = phone != null && files.firstOrNull()?.let { isKnown(phone, it) } == true

    fun changedSinceKnown(phone: OnPhone) = known(phone.id)?.let { it.phoneMd5 != phone.md5 } == true

    /** What Drive has for [id]: its newest file that can be read. */
    suspend fun look(id: String, phone: OnPhone?, files: List<DriveFile>): InDrive {
        var damaged = false
        for (file in files) {
            if (phone != null && isKnown(phone, file)) return InDrive.Known(file, file.md5Checksum!!)
            val bytes = client.content(file.id, MAX_BYTES) ?: continue
            // Of what was read, because the list can be behind.
            val md5 = md5Of(bytes)
            if (phone != null && isKnown(phone, file.copy(md5Checksum = md5))) return InDrive.Known(file, md5)
            when (val content = format.read(bytes)) {
                ReadTranscript.TooNew -> return InDrive.TooNew
                is ReadTranscript.Whole -> if (content.call.id == id) return InDrive.Other(file, md5, content) else damaged = true
                ReadTranscript.Damaged -> damaged = true
            }
        }
        return if (damaged) InDrive.Damaged else InDrive.Nothing
    }

    private fun isKnown(phone: OnPhone, file: DriveFile): Boolean {
        val md5 = file.md5Checksum ?: return false
        if (known(phone.id)?.let { it.fileId == file.id && it.driveMd5 == md5 } == true) return true
        // The very bytes this phone would write.
        return (md5 == phone.md5).also { if (it) remember(phone.id, KnownTranscript(file.id, md5, md5)) }
    }

    /**
     * The rule for two versions, neither of which this phone made from the other. A correction by hand is never given up for
     * a version without any.
     */
    fun whoWins(phone: OnPhone, drive: InDrive.Other): Winner {
        val ours = phone.transcript
        val theirs = drive.content.transcript
        val seenBefore = known(phone.id) != null
        val changedHere = changedSinceKnown(phone)
        return when {
            // Only the contact can differ, and that is worth a new file only when it was changed here.
            ours == theirs -> if (changedHere) Winner.PHONE else Winner.SAME
            // Another phone went on from what this one has.
            seenBefore && !changedHere -> if (ours.edited && !theirs.edited) Winner.EACH_ITS_OWN else Winner.DRIVE
            // The same text and speakers; the file does not say what the text was before.
            ours.withoutOriginals() == theirs.withoutOriginals() -> if (ours.edited) Winner.PHONE else Winner.DRIVE
            ours.edited && theirs.edited -> Winner.BOTH
            ours.edited -> Winner.PHONE
            theirs.edited -> Winner.DRIVE
            // What was backed up is what the user knows; the one here was made without knowing of it.
            !seenBefore -> Winner.DRIVE
            else -> if (ours.createdAt > theirs.createdAt) Winner.PHONE else Winner.DRIVE
        }
    }

    /**
     * Puts Drive's version on the phone. False when [phone] is not what the phone has any more. [call] is for a call that is not
     * in the library.
     */
    suspend fun take(phone: OnPhone?, drive: InDrive.Other, call: Recording): Boolean {
        val transcript = drive.content.transcript
        val now = transcripts.get(call.id)
        if (phone?.transcript != now?.takeIf { it.hasWords }) return false
        if (!transcripts.restore(call, transcript, replacing = now)) return false
        // Not read back: the user may have corrected it already, and that has to count as a change.
        val inLibrary = recordings.get(call.id) ?: call
        remember(call.id, KnownTranscript(drive.file.id, drive.md5, md5Of(format.write(inLibrary, transcript))))
        return true
    }

    /** From now on, a difference between [phone] and this version is a change made here. */
    fun remember(phone: OnPhone, fileId: String, driveMd5: String) = remember(phone.id, KnownTranscript(fileId, driveMd5, phone.md5))

    private fun remember(id: String, known: KnownTranscript) {
        unsaved[id] = known
        if (unsaved.size >= BATCH) save()
    }

    /** Has to be called at the end of a run, also of one that failed. */
    fun save() {
        if (unsaved.isEmpty()) return
        store.update { it.copy(transcripts = it.transcripts + unsaved) }
        unsaved.clear()
    }

    private fun known(id: String) = unsaved[id] ?: store.memory.transcripts[id]

    private val Transcript.hasWords get() = turns.any { it.text.isNotBlank() }
    private fun Transcript.withoutOriginals() = copy(turns = turns.map { it.copy(original = null) })

    private companion object {
        /** Hours of talk take one or two. */
        const val MAX_BYTES = 16L * 1024 * 1024
        const val BATCH = 20
    }
}

private fun md5Of(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).toHex()
