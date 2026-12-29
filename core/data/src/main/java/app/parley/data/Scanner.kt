package app.parley.data

import androidx.room.withTransaction
import app.parley.core.CallApp
import app.parley.core.Direction
import app.parley.core.RecordingsFolder
import app.parley.core.ScanResult
import app.parley.core.Settings
import app.parley.core.TranscriptStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId
import kotlin.coroutines.CoroutineContext

/**
 * A file may still be being written when it changed this recently, or when its call began within [LONGEST_CALL_MS]: the
 * date in MediaStore can stand still during a call.
 */
private const val RECENT_MS = 60_000L
private const val LONGEST_CALL_MS = 6 * 3600_000L
private const val GROWTH_CHECK_MS = 2_000L

/** The call log entry is written around the end of the call; after this it will not come. */
private const val GIVE_UP_MS = 24 * 3600_000L

/** Brings the library in line with the phone. Reads the phone first, then writes the differences in one transaction. */
internal class Scanner(
    private val db: LibraryDatabase,
    private val phone: Phone,
    private val settings: suspend () -> Settings,
    private val home: HomeCountry,
    private val now: () -> Long = System::currentTimeMillis,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    private val dao = db.recordings()
    private val oneAtATime = Mutex()

    suspend fun scan(about: RecordingsFolder? = null): ScanResult = oneAtATime.withLock { withContext(io) { reconcile(about) } }

    private suspend fun reconcile(about: RecordingsFolder?): ScanResult {
        val folders = settings()
        coroutineScope { folders.recordingsFolders.forEach { launch { phone.refresh(it) } } }
        val (recorded, others) = phone.recordings(folders.recordingsFolders, folders.earlierFolders)
            ?.partition { RecordingName.isCall(it.name, it.folder) } ?: return ScanResult(emptyList(), 0)
        val copies = recorded.groupBy { it.name }
        val known = dao.all()
        val currentUris = known.associate { it.id to it.localUri }
        val files = copies.mapValues { (name, sameName) -> choose(sameName, currentUris[name]) }
        // An earlier folder only keeps the calls it already gave.
        val candidates = files.values.filter { it.name !in currentUris && it.inChosenFolder && !it.isPending }.map(::newRow)
        val changes = known.mapNotNull { row -> files[row.id]?.let { changeOf(row, it) } }.associateBy { it.row.id }

        // Outside its usual folder the recorder makes the file empty and fills it when the call ends. One it never came to
        // fill stays there, and is no call.
        val (unsure, settled) = candidates.partition { it.sizeBytes <= 0 || mayBeWriting(it.modifiedAt, it.startedAt) }
        val suspects = changes.values.filter { it.isNewContent && mayBeWriting(it.file.modifiedAtMs, it.row.startedAt) }
        val firstSizes = unsure.associate { it.localUri!! to measure(it.localUri) } + suspects.associate { it.file.uri to it.measured }
        val growing = stillGrowing(firstSizes)
        val new = settled + unsure.mapNotNull { row ->
            firstSizes[row.localUri]?.takeIf { row.localUri !in growing }?.let { row.copy(sizeBytes = it) }
        }

        val entries = phone.contacts().orEmpty()
        val seen = callsFor(known.map { it.copy(localUri = files[it.id]?.uri) } + new)
        val knownHome = home.get()
        val country = knownHome ?: PhoneNumbers.homeCountry(
            phone.simCountry(), entries.map { it.number } + known.mapNotNull { it.number } + seen.orEmpty().mapNotNull { it.number },
        )
        // Before the library changes: were it the other way round and this lost, the numbers that showed the country would be gone.
        if (country != null && country != knownHome) home.set(country)
        val numbers = PhoneNumbers(country)
        val contacts = Contacts(entries, numbers)
        fun renewed(number: String?) = number?.let { numbers.renew(it, contacts::contains) }
        val rows = known.map { it.copy(localUri = files[it.id]?.uri, number = renewed(it.number), foundNumber = renewed(it.foundNumber)) } + new
        val calls = seen?.map { it.copy(number = numbers.normalize(it.number)) }
        val identified = rows.associate { it.id to if (it.contactPinned) it else refresh(identify(it, calls, contacts, numbers, it.id in changes), contacts) }

        val added = db.withTransaction {
            known.forEach { row ->
                if (row.id !in files) { if (row.localUri != null) dao.clearLocal(row.rowId) }
                else changes[row.id]?.let { save(it, isGrowing = it.file.uri in growing) }
                val found = identified.getValue(row.id)
                when {
                    !row.contactPinned -> if (!found.sameContact(row)) dao.setFound(row.rowId, found.contactName, found.number, found.direction, found.identified)
                    found.number != row.number || found.foundNumber != row.foundNumber ->
                        dao.renewPinned(row.rowId, row.number, found.number, row.foundNumber, found.foundNumber)
                }
            }
            // How numbers can be searched for depends on nothing else, so this is the one time that all are indexed again.
            if (country != knownHome) known.forEach { dao.reindexWho(it.id) }
            new.map { identified.getValue(it.id) }.filter { dao.insert(it) }.map { it.id }
        }
        fun counts(file: PhoneFile) = if (about == null) file.inChosenFolder else about in file.chosenFolders
        val total = copies.values.count { it.any(::counts) }
        val unfinished = growing.isNotEmpty() || unsure.any { firstSizes[it.localUri] == null && mayBeWriting(it.modifiedAt, it.startedAt) }
        return ScanResult(added, total, unfinished, unknown = others.count(::counts))
    }

    /** A name can be in two folders or on two volumes. Staying with the file already in use keeps the choice from flipping. */
    private fun choose(sameName: List<PhoneFile>, currentUri: String?): PhoneFile =
        sameName.find { it.uri == currentUri }
            ?: sameName.maxWith(compareBy({ it.inChosenFolder }, { it.onPrimaryVolume }))

    private fun mayBeWriting(modifiedAtMs: Long, startedAtMs: Long) =
        now() - modifiedAtMs < RECENT_MS || now() - startedAtMs < LONGEST_CALL_MS

    private fun measure(uri: String): Long? = phone.size(uri)?.takeIf { it > 0 }

    /** Looks at all the files again after one short wait. */
    private suspend fun stillGrowing(firstSizes: Map<String, Long?>): Set<String> {
        if (firstSizes.values.all { it == null }) return emptySet()
        delay(GROWTH_CHECK_MS)
        return firstSizes.filter { (uri, size) -> measure(uri) != size }.keys
    }

    private class Change(val row: RecordingEntity, val file: PhoneFile, val measured: Long?, listed: Long?) {
        val size = measured ?: listed
        /** Not the file the library knew, or more or less of it. */
        val isNewContent = file.uri != row.localUri || (size != null && size != row.sizeBytes)
        val hasGrown = size != null && row.sizeBytes in 1..<size
    }

    /**
     * What is different about a file already in the library, or null. MediaStore's size can be late, so on any doubt the
     * file itself is measured. A cloud size unlike the row's is a doubt too: the file may have grown during its upload.
     */
    private fun changeOf(row: RecordingEntity, file: PhoneFile): Change? {
        val listed = file.sizeBytes.takeIf { it > 0 }
        val doubtful = file.uri != row.localUri || file.modifiedAtMs != row.modifiedAt ||
            (listed != null && listed != row.sizeBytes) || (row.remote != null && row.remote.sizeBytes != row.sizeBytes)
        if (!doubtful && (file.durationMs <= 0 || file.durationMs == row.durationMs)) return null
        return Change(row, file, if (doubtful) measure(file.uri) else null, listed)
    }

    private suspend fun save(change: Change, isGrowing: Boolean) = with(change) {
        // A transcription under way read the shorter file and will end as DONE. Seen as new again by the next scan, the
        // rest of the call then gets its turn.
        val wait = isGrowing || (hasGrown && dao.transcriptStatus(row.rowId) == TranscriptStatus.RUNNING)
        if (!wait) {
            val duration = file.durationMs.takeIf { it > 0 } ?: row.durationMs
            dao.setLocal(row.rowId, file.uri, size ?: row.sizeBytes, duration, file.modifiedAtMs)
            if (hasGrown) dao.transcribeAgain(row.rowId)
        }
        // While the library does not show this file yet, the cloud copy is still all it has.
        val isShown = !wait || row.localUri != null
        if (isShown && (isNewContent || measured != null)) dao.clearRemoteUnlessSize(row.rowId, size)
    }

    private fun newRow(file: PhoneFile): RecordingEntity {
        val name = checkNotNull(RecordingName.parse(file.name))
        return RecordingEntity(
            id = file.name,
            startedAt = name.startedAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            direction = name.direction.takeUnless { it == Direction.UNKNOWN } ?: RecordingName.directionOf(file.folder),
            app = name.app,
            contactName = null,
            number = null,
            partyKey = null,
            durationMs = file.durationMs,
            sizeBytes = file.sizeBytes,
            localUri = file.uri,
            modifiedAt = file.modifiedAtMs,
            remote = null,
        )
    }

    /** One read of the call log covering every call still without an answer; null when it cannot be read. */
    private fun callsFor(rows: List<RecordingEntity>): List<LoggedCall>? {
        val times = rows.filter { it.app == CallApp.PHONE && !it.identified && !it.contactPinned }.map { it.startedAt }
        if (times.isEmpty()) return null
        val window = callWindow(times.min(), times.max())
        return phone.calls(window.first, window.last)
    }

    private fun identify(
        row: RecordingEntity, calls: List<LoggedCall>?, contacts: Contacts, numbers: PhoneNumbers, fileChanged: Boolean,
    ): RecordingEntity {
        // The recorder may add the caller to a messenger recording after it was first read.
        val tagMayBeNew = fileChanged && row.app != CallApp.PHONE && row.partyKey == null
        if (row.identified && !tagMayBeNew) return row
        val inFileName = RecordingName.parse(row.id)
        if (row.app == CallApp.PHONE) {
            // Another call shortly before is not this one, when the recorder wrote whose number it was.
            val inName = numbers.normalize(inFileName?.number ?: inFileName?.caller)
            val call = calls?.filter { inName == null || it.number == inName }?.matching(row.startedAt, row.direction)
                ?: return row.withCaller(inFileName?.caller, contacts, numbers, inFileName?.number).copy(identified = calls != null && now() - row.startedAt > GIVE_UP_MS)
            return row.withContact(call.name, call.number).copy(direction = call.direction, identified = true)
        }
        val head = row.localUri?.let(phone::head)
        return row.withCaller(head?.let(OpusTags::caller) ?: inFileName?.caller, contacts, numbers).copy(identified = head != null)
    }

    /** Contacts change after the call: one saved or renamed since gives the call its name. */
    private fun refresh(row: RecordingEntity, contacts: Contacts): RecordingEntity {
        val number = row.number ?: row.contactName?.let(contacts::numberOf)
        return row.withContact(number?.let(contacts::nameOf) ?: row.contactName ?: number?.let { nameInFile(row, contacts) }, number)
    }

    /**
     * The name the recorder wrote, for a phone call whose number the call log gave without a name. Not when a contact has that
     * name: its number is another one, so the log may have given the number of another call.
     */
    private fun nameInFile(row: RecordingEntity, contacts: Contacts): String? =
        if (row.app != CallApp.PHONE) null
        else PhoneNumbers.nameOrNull(RecordingName.parse(row.id)?.caller)?.takeIf { contacts.numberOf(it) == null }

    /**
     * [caller] is a name or a number, whichever the recorder could see, and [callerNumber] the number when it gave both.
     * Keeps what is known when there is none.
     */
    private fun RecordingEntity.withCaller(
        caller: String?, contacts: Contacts, numbers: PhoneNumbers, callerNumber: String? = null,
    ): RecordingEntity {
        val number = numbers.normalize(callerNumber) ?: numbers.normalize(caller)
        val name = PhoneNumbers.nameOrNull(caller)
        return when {
            number != null -> withContact(contacts.nameOf(number) ?: name ?: contactName.takeIf { number == this.number }, number)
            name != null -> withContact(name, contacts.numberOf(name))
            else -> this
        }
    }

    private fun RecordingEntity.withContact(name: String?, number: String?) =
        copy(contactName = name, number = number, partyKey = number ?: name)

    private fun RecordingEntity.sameContact(other: RecordingEntity) =
        contactName == other.contactName && number == other.number && direction == other.direction && identified == other.identified
}
