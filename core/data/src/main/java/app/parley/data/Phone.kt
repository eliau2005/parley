package app.parley.data

import app.parley.core.Direction
import app.parley.core.RecordingsFolder

internal data class PhoneFile(
    val name: String,
    val uri: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val modifiedAtMs: Long,
    /** The recorder has not finished with it. */
    val isPending: Boolean = false,
    /** On the phone's own storage rather than a memory card. */
    val onPrimaryVolume: Boolean = true,
    /** Those of the folders calls are read from now that it is in. None: it is in one read before. */
    val chosenFolders: Set<RecordingsFolder> = setOf(RecordingsFolder.DEFAULT),
    /** The path of the folder it is in, on its storage. */
    val folder: String = "",
) {
    val inChosenFolder: Boolean get() = chosenFolders.isNotEmpty()
}

/** An answered or placed call from the phone's log. [number] is as the log has it, and null when it was withheld. */
internal data class LoggedCall(val atMs: Long, val direction: Direction, val number: String?, val name: String?)

/**
 * What the scan reads from the phone. Null always means "could not be read" (no permission, or the query failed), which
 * must never be taken for "nothing there".
 */
internal interface Phone {
    /** Has Android look for new files in [folder], which some recorders do not tell it of. Comes back when it has, or soon after. */
    suspend fun refresh(folder: RecordingsFolder)
    /** What is in [chosen] and in [earlier] and in the folders inside them, all read at the same moment. */
    fun recordings(chosen: Set<RecordingsFolder>, earlier: Set<RecordingsFolder>): List<PhoneFile>?
    fun size(uri: String): Long?
    fun head(uri: String): ByteArray?
    fun calls(fromMs: Long, toMs: Long): List<LoggedCall>?
    fun contacts(): List<ContactNumber>?
    /** ISO code of the SIM card's country. */
    fun simCountry(): String?
}

internal data class ContactNumber(val contactId: Long, val name: String, val number: String)

/** The phone's contacts by number and by name. When a number is in several contacts, the first in [entries] wins. */
internal class Contacts(entries: List<ContactNumber>, private val numbers: PhoneNumbers) {
    private val byNumber = entries.asReversed()
        .mapNotNull { e -> numbers.normalize(e.number)?.let { n -> PhoneNumbers.nameOrNull(e.name)?.let { n to it } } }
        .toMap()
    private val byName = entries.groupBy { it.name.trim() }

    fun nameOf(number: String): String? = byNumber[number]

    operator fun contains(number: String) = number in byNumber

    /** Null when different people share the name, since guessing would file the call under the wrong one. */
    fun numberOf(name: String): String? {
        val found = byName[name] ?: return null
        val numbers = found.mapNotNull { this.numbers.normalize(it.number) }.distinct()
        return if (found.distinctBy { it.contactId }.size == 1) numbers.firstOrNull() else numbers.singleOrNull()
    }
}

private const val RINGING_MS = 10 * 60_000L
private const val CLOCK_SLACK_MS = 15_000L

/** The part of the call log that can hold calls recorded between the two times. */
internal fun callWindow(firstMs: Long, lastMs: Long) = firstMs - RINGING_MS..lastMs + CLOCK_SLACK_MS

/**
 * The call a recording belongs to: same direction, unless the recorder did not tell it, and closest in time. The log has when the phone rang, the recording when
 * the call was answered, so the call may be up to 10 minutes earlier but hardly later.
 */
internal fun List<LoggedCall>.matching(startedAtMs: Long, direction: Direction): LoggedCall? {
    val window = callWindow(startedAtMs, startedAtMs)
    return filter { (direction == Direction.UNKNOWN || it.direction == direction) && it.atMs in window }.minByOrNull { kotlin.math.abs(it.atMs - startedAtMs) }
}
