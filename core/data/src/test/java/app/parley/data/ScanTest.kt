package app.parley.data

import app.parley.core.AudioLocation
import app.parley.core.CallApp
import app.parley.core.Direction.INCOMING
import app.parley.core.Direction.OUTGOING
import app.parley.core.Direction.UNKNOWN
import app.parley.core.Recording
import app.parley.core.RecordingsFolder
import app.parley.core.RemoteCopy
import app.parley.core.ScanResult
import app.parley.core.TranscriptStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

private const val PHONE_IN = "20261217_150000_in.ogg"
private const val PHONE_OUT = "20261218_150000_out.ogg"
private const val WHATSAPP = "20261219_090000_in_whatsapp.ogg"

@OptIn(ExperimentalCoroutinesApi::class) // currentTime
@RunWith(RobolectricTestRunner::class)
class ScanTest {
    private lateinit var scope: TestScope

    private fun library(test: suspend Library.() -> Unit) = runTest {
        scope = this
        val library = Library(StandardTestDispatcher(testScheduler))
        try { library.test() } finally { library.db.close() }
    }

    private suspend fun Library.contactOf(id: String) = recordings.get(id)!!.let { it.contactName to it.number }

    @Test fun `new recordings are added once`() = library {
        phone.files = listOf(file(PHONE_IN), file(PHONE_OUT), file("notes.ogg"))
        assertEquals(ScanResult(listOf(PHONE_IN, PHONE_OUT), 2, unknown = 1), recordings.scan())
        assertEquals(ScanResult(emptyList(), 2, unknown = 1), recordings.scan())
        val row = recordings.get(PHONE_IN)!!
        assertEquals(localMs("2026-12-17T15:00:00"), row.startedAt.toEpochMilli())
        assertEquals(AudioLocation.PHONE_ONLY, row.location)
        assertEquals(TranscriptStatus.NONE, row.transcriptStatus)
        assertNull(recordings.get("notes.ogg"))
    }

    @Test fun `removed and returned files keep their row`() = library {
        phone.files = listOf(file(PHONE_IN), file(PHONE_OUT))
        recordings.scan()
        recordings.setRemote(PHONE_IN, remote())
        say(PHONE_IN, "hello")

        phone.files = emptyList()
        recordings.scan()
        assertEquals(AudioLocation.CLOUD_ONLY, recordings.get(PHONE_IN)!!.location)
        assertEquals(AudioLocation.MISSING, recordings.get(PHONE_OUT)!!.location)
        assertEquals("hello", transcripts.get(PHONE_IN)!!.turns.single().text)

        phone.files = listOf(file(PHONE_IN, uri = "content://media/99", size = 0))
        phone.sizeOf = { 1_000 }
        assertEquals(emptyList<String>(), recordings.scan().added)
        val back = recordings.get(PHONE_IN)!!
        assertEquals("content://media/99", back.localUri)
        assertEquals("a size not yet known is not a size", 1_000, back.sizeBytes)
        assertEquals(AudioLocation.PHONE_AND_CLOUD, back.location)
        assertEquals(TranscriptStatus.DONE, back.transcriptStatus)
    }

    @Test fun `an unreadable phone changes nothing`() = library {
        phone.files = listOf(file(PHONE_IN))
        phone.calls = listOf(call("2026-12-17T14:59:30", INCOMING, "0521234567"))
        recordings.scan()
        val before = recordings.get(PHONE_IN)
        phone.files = null
        phone.contacts = listOf(ContactNumber(1, "Dana", "0521234567"))
        assertEquals(ScanResult(emptyList(), 0), recordings.scan())
        assertEquals(before, recordings.get(PHONE_IN))
    }

    private val music = RecordingsFolder("Music/Calls", "external_primary")

    @Test fun `after a change of folder the earlier calls stay, and new ones come only from the new folder`() = library {
        phone.folders[RecordingsFolder.DEFAULT] = listOf(file(PHONE_IN))
        recordings.scan()
        recordings.setRemote(PHONE_IN, remote())
        say(PHONE_IN, "hello")
        val before = recordings.get(PHONE_IN)

        settings = settings.readingFrom(music, instead = RecordingsFolder.DEFAULT)
        phone.folders[music] = listOf(file(WHATSAPP))
        phone.folders[RecordingsFolder.DEFAULT] = listOf(file(PHONE_IN), file(PHONE_OUT))
        assertEquals(ScanResult(listOf(WHATSAPP), 1), recordings.scan())
        assertEquals("audio, backup and transcript as they were", before, recordings.get(PHONE_IN))
        assertEquals("hello", transcripts.get(PHONE_IN)!!.turns.single().text)
        assertNull(recordings.get(PHONE_OUT))

        settings = settings.readingFrom(RecordingsFolder.DEFAULT, instead = music)
        assertEquals(ScanResult(listOf(PHONE_OUT), 2), recordings.scan())
        assertEquals(AudioLocation.PHONE_ONLY, recordings.get(WHATSAPP)!!.location)
    }

    @Test fun `calls come from the folders of two recorders, and an answer can be about one of them`() = library {
        val samsung = RecordingsFolder("Recordings/Call", "external_primary")
        phone.folders[RecordingsFolder.DEFAULT] = listOf(file(WHATSAPP))
        phone.folders[samsung] = listOf(file(PHONE_IN), file(PHONE_OUT), file("memo.m4a"))
        recordings.scan()
        settings = settings.readingFrom(samsung)
        val refreshed = mutableSetOf<RecordingsFolder>()
        phone.onRefresh = { refreshed += it }
        assertEquals(ScanResult(listOf(PHONE_IN, PHONE_OUT), 3, unknown = 1), recordings.scan())
        assertEquals(setOf(RecordingsFolder.DEFAULT, samsung), refreshed)
        assertEquals(ScanResult(emptyList(), 2, unknown = 1), recordings.scan(samsung))
        assertEquals(ScanResult(emptyList(), 1), recordings.scan(RecordingsFolder.DEFAULT))

        settings = settings.notReadingFrom(samsung)
        assertEquals(ScanResult(emptyList(), 1), recordings.scan())
        assertEquals("still has its audio", AudioLocation.PHONE_ONLY, recordings.get(PHONE_IN)!!.location)
    }

    @Test fun `a call really deleted from an earlier folder is known to be gone`() = library {
        phone.folders[RecordingsFolder.DEFAULT] = listOf(file(PHONE_IN), file(PHONE_OUT))
        recordings.scan()
        settings = settings.readingFrom(music, instead = RecordingsFolder.DEFAULT)
        phone.folders[RecordingsFolder.DEFAULT] = listOf(file(PHONE_IN))
        recordings.scan()
        assertEquals(AudioLocation.PHONE_ONLY, recordings.get(PHONE_IN)!!.location)
        assertEquals(AudioLocation.MISSING, recordings.get(PHONE_OUT)!!.location)
    }

    @Test fun `calls moved to the new folder are the same calls`() = library {
        phone.folders[RecordingsFolder.DEFAULT] = listOf(file(PHONE_IN))
        recordings.scan()
        recordings.setRemote(PHONE_IN, remote())
        say(PHONE_IN, "hello")
        settings = settings.readingFrom(music, instead = RecordingsFolder.DEFAULT)
        phone.folders[RecordingsFolder.DEFAULT] = emptyList()
        phone.folders[music] = listOf(file(PHONE_IN, uri = "content://media/moved"))
        assertEquals(ScanResult(emptyList(), 1), recordings.scan())
        val moved = recordings.get(PHONE_IN)!!
        assertEquals("content://media/moved", moved.localUri)
        assertEquals(AudioLocation.PHONE_AND_CLOUD to TranscriptStatus.DONE, moved.location to moved.transcriptStatus)
    }

    @Test fun `a folder that goes away and comes back takes nothing with it`() = library {
        settings = settings.readingFrom(music, instead = RecordingsFolder.DEFAULT)
        phone.folders[music] = listOf(file(PHONE_IN))
        recordings.scan()
        recordings.setRemote(PHONE_IN, remote())
        say(PHONE_IN, "hello")
        val before = recordings.get(PHONE_IN)

        phone.folders.remove(music)
        assertEquals(ScanResult(emptyList(), 0), recordings.scan())
        assertEquals(AudioLocation.CLOUD_ONLY, recordings.get(PHONE_IN)!!.location)
        assertEquals("hello", transcripts.get(PHONE_IN)!!.turns.single().text)

        settings = settings.readingFrom(RecordingsFolder.DEFAULT, instead = music)
        phone.folders[music] = listOf(file(PHONE_IN))
        recordings.scan()
        assertEquals("also as an earlier folder", before, recordings.get(PHONE_IN))
    }

    @Test fun `in a chosen folder a call is an empty file until it ends`() = library {
        settings = settings.readingFrom(music, instead = RecordingsFolder.DEFAULT)
        phone.folders[music] = listOf(file(current, size = 0), file(PHONE_IN, size = 0))
        phone.sizeOf = { 0 }
        val before = scope.currentTime
        assertEquals(ScanResult(emptyList(), 2, unfinished = true), recordings.scan())
        assertEquals("nothing to compare, so no wait", before, scope.currentTime)
        now += 24 * 3600_000L
        assertEquals("never filled", ScanResult(emptyList(), 2), recordings.scan())

        phone.sizeOf = { 900 }
        assertEquals("a size that Android's index has not caught up with", 2, recordings.scan().added.size)
        assertEquals(900, recordings.get(current)!!.sizeBytes)
    }

    @Test fun `without permission a change of folder changes no call`() = library {
        phone.folders[RecordingsFolder.DEFAULT] = listOf(file(PHONE_IN))
        recordings.scan()
        val before = recordings.get(PHONE_IN)
        settings = settings.readingFrom(music, instead = RecordingsFolder.DEFAULT)
        phone.files = null
        assertEquals(ScanResult(emptyList(), 0), recordings.scan())
        assertEquals(before, recordings.get(PHONE_IN))
    }

    @Test fun `phone calls are named from the call log, and by contacts first`() = library {
        phone.files = listOf(file(PHONE_IN), file(PHONE_OUT))
        phone.calls = listOf(
            call("2026-12-17T14:59:30", INCOMING, "0521234567", "Name in log"),
            call("2026-12-18T14:59:50", OUTGOING, "0501111111", "Yossi"),
        )
        phone.contacts = listOf(ContactNumber(1, "Dana", "+972521234567"))
        recordings.scan()
        assertEquals("Dana" to "0521234567", contactOf(PHONE_IN))
        assertEquals("Yossi" to "0501111111", contactOf(PHONE_OUT))
        assertEquals("one read for all calls", 1, phone.callReads)
        recordings.scan()
        assertEquals("nothing left to look up", 1, phone.callReads)
    }

    @Test fun `call log entry that comes late, and access granted late`() = library {
        phone.files = listOf(file(PHONE_IN))
        phone.calls = null
        recordings.scan()
        assertEquals(null to null, contactOf(PHONE_IN))
        phone.calls = listOf(call("2026-12-17T14:59:30", INCOMING, "0521234567"))
        recordings.scan()
        assertEquals(null to "0521234567", contactOf(PHONE_IN))
    }

    @Test fun `an old call missing from the log is not looked up for ever`() = library {
        phone.files = listOf(file(PHONE_IN))
        recordings.scan()
        recordings.scan()
        assertEquals(1, phone.callReads)
    }

    @Test fun `contact saved or renamed later`() = library {
        phone.files = listOf(file(PHONE_IN))
        phone.calls = listOf(call("2026-12-17T14:59:30", INCOMING, "0521234567"))
        recordings.scan()
        phone.contacts = listOf(ContactNumber(1, "Dana", "052-1234567"))
        recordings.scan()
        assertEquals("Dana", contactOf(PHONE_IN).first)
        assertEquals(1, recordings.library("dana").first().size)
        phone.contacts = listOf(ContactNumber(1, "Dana Cohen", "052-1234567"))
        recordings.scan()
        assertEquals("Dana Cohen", contactOf(PHONE_IN).first)
        phone.contacts = null
        recordings.scan()
        assertEquals("kept without access to contacts", "Dana Cohen", contactOf(PHONE_IN).first)
    }

    @Test fun `messenger caller from the file's tags`() = library {
        val byNumber = "20261219_100000_in_whatsapp.ogg"
        phone.files = listOf(file(WHATSAPP), file(byNumber))
        phone.heads["content://media/$WHATSAPP"] = opusHead("JEMREC_CALLER=Dana")
        phone.heads["content://media/$byNumber"] = opusHead("JEMREC_CALLER=\u202A+972 50-111 1111\u202C")
        // A phone call at the same time says nothing about a messenger call.
        phone.calls = listOf(call("2026-12-19T09:00:00", INCOMING, "0599999999"))
        recordings.scan()
        assertEquals("Dana" to null, contactOf(WHATSAPP))
        assertEquals(null to "0501111111", contactOf(byNumber))

        phone.contacts = listOf(ContactNumber(1, "Dana", "0521234567"), ContactNumber(2, "Yossi", "0501111111"))
        recordings.scan()
        assertEquals("Dana" to "0521234567", contactOf(WHATSAPP))
        assertEquals("Yossi" to "0501111111", contactOf(byNumber))
        assertEquals("tags are read once", 2, phone.headReads)
    }

    @Test fun `caller in the file name`() = library {
        val named = "20261219_100000_in_telegram_דנה_כהן.ogg"
        val numbered = "20261219_110000_in_+972521234567.ogg"
        phone.files = listOf(file(named), file(numbered))
        phone.calls = null
        recordings.scan()
        assertEquals("דנה כהן" to null, contactOf(named))
        assertEquals(CallApp.TELEGRAM, recordings.get(named)!!.app)
        assertEquals(null to "0521234567", contactOf(numbered))
    }

    @Test fun `a pinned contact is never overwritten, and unpinning brings back what was found`() = library {
        phone.files = listOf(file(PHONE_IN))
        phone.calls = listOf(call("2026-12-17T14:59:30", INCOMING, "0521234567", "Dana"))
        recordings.scan()
        recordings.pinContact(PHONE_IN, "Office", null)
        recordings.pinContact(PHONE_IN, "Yossi", "+972 50-1111111")
        phone.contacts = listOf(ContactNumber(1, "Dana", "0521234567"), ContactNumber(2, "Other", "0501111111"))
        recordings.scan()
        assertEquals("Yossi" to "0501111111", contactOf(PHONE_IN))
        assertTrue(recordings.get(PHONE_IN)!!.contactPinned)
        assertEquals(1, recordings.library("yossi").first().size)
        assertEquals(0, recordings.library("dana").first().size)

        recordings.unpinContact(PHONE_IN)
        assertEquals("Dana" to "0521234567", contactOf(PHONE_IN))
        assertFalse(recordings.get(PHONE_IN)!!.contactPinned)
        assertEquals(1, recordings.library("dana").first().size)
    }

    @Test fun `a file still being written waits for the next scan`() = library {
        val modified = NOW - 5_000
        var size = 100L
        phone.files = listOf(file(PHONE_IN, modifiedAtMs = modified), file(PHONE_OUT).copy(isPending = true))
        phone.sizeOf = { size.also { size += 50 } }
        assertEquals(emptyList<String>(), recordings.scan().added)
        phone.sizeOf = { null }
        assertEquals(emptyList<String>(), recordings.scan().added)
        phone.sizeOf = { 700 }
        assertEquals("recent but finished", listOf(PHONE_IN), recordings.scan().added)
        assertEquals(700, recordings.get(PHONE_IN)!!.sizeBytes)
    }

    @Test fun `calls that are only in the cloud`() = library {
        val cloud = Recording(
            PHONE_IN, Instant.ofEpochMilli(localMs("2026-12-17T15:00:00")), INCOMING, CallApp.PHONE, "Dana", "+972521234567",
            5_000, 1_000, "content://other/phone", remote(), TranscriptStatus.DONE,
        )
        recordings.addFromCloud(cloud)
        val row = recordings.get(PHONE_IN)!!
        assertEquals(AudioLocation.CLOUD_ONLY, row.location)
        assertEquals("0521234567", row.number)
        assertEquals("there is no transcript here", TranscriptStatus.NONE, row.transcriptStatus)

        recordings.addFromCloud(cloud.copy(contactName = "Someone else", remote = remote("drive2")))
        assertEquals("drive2", recordings.get(PHONE_IN)!!.remote!!.fileId)
        assertEquals("Dana", recordings.get(PHONE_IN)!!.contactName)

        phone.files = listOf(file(PHONE_IN))
        assertEquals(ScanResult(emptyList(), 1), recordings.scan())
        assertEquals(AudioLocation.PHONE_AND_CLOUD, recordings.get(PHONE_IN)!!.location)
    }

    private fun cloudCall(remote: RemoteCopy = remote()) = Recording(
        PHONE_IN, Instant.ofEpochMilli(localMs("2026-12-17T15:00:00")), INCOMING, CallApp.PHONE, "Dana", null,
        5_000, remote.sizeBytes, null, remote, TranscriptStatus.NONE,
    )

    private suspend fun Library.locationOf(id: String) = recordings.get(id)!!.location

    @Test fun `a file that grew after its upload is not backed up`() = library {
        phone.files = listOf(file(PHONE_IN))
        recordings.scan()
        recordings.setRemote(PHONE_IN, remote())
        recordings.scan()
        assertEquals(AudioLocation.PHONE_AND_CLOUD, locationOf(PHONE_IN))

        phone.files = listOf(file(PHONE_IN, size = 1_500))
        recordings.scan()
        assertEquals(listOf(PHONE_IN), recordings.pendingBackup().map { it.id })
        recordings.setRemote(PHONE_IN, remote().copy(sizeBytes = 1_500))
        recordings.scan()
        assertEquals(AudioLocation.PHONE_AND_CLOUD, locationOf(PHONE_IN))
    }

    @Test fun `a file that grew during its upload is not backed up`() = library {
        phone.files = listOf(file(PHONE_IN, size = 1_500))
        recordings.scan()
        recordings.setRemote(PHONE_IN, remote()) // 1000 bytes: what the file had when the upload began
        recordings.scan()
        assertEquals(AudioLocation.PHONE_ONLY, locationOf(PHONE_IN))
    }

    @Test fun `a late MediaStore size does not undo a good backup`() = library {
        phone.files = listOf(file(PHONE_IN, size = 400))
        phone.sizeOf = { 1_000 }
        recordings.scan()
        recordings.setRemote(PHONE_IN, remote())
        repeat(2) {
            recordings.scan()
            assertEquals(AudioLocation.PHONE_AND_CLOUD, locationOf(PHONE_IN))
            assertEquals(1_000, recordings.get(PHONE_IN)!!.sizeBytes)
        }
    }

    @Test fun `a cloud call that meets a different local file`() = library {
        recordings.addFromCloud(cloudCall())
        phone.files = listOf(file(PHONE_IN, size = 900))
        recordings.scan()
        assertEquals(AudioLocation.PHONE_ONLY, locationOf(PHONE_IN))
        assertEquals(900, recordings.get(PHONE_IN)!!.sizeBytes)
    }

    @Test fun `a cloud call that meets a local file of unknown size`() = library {
        recordings.addFromCloud(cloudCall())
        phone.files = listOf(file(PHONE_IN, size = 0))
        recordings.scan()
        assertEquals(AudioLocation.PHONE_ONLY, locationOf(PHONE_IN))
    }

    @Test fun `a cloud call that meets a local file of equal size`() = library {
        recordings.addFromCloud(cloudCall())
        phone.files = listOf(file(PHONE_IN, size = 1_000))
        recordings.scan()
        assertEquals(AudioLocation.PHONE_AND_CLOUD, locationOf(PHONE_IN))
    }

    @Test fun `the cloud cannot vouch for a call with local audio`() = library {
        phone.files = listOf(file(PHONE_IN))
        recordings.scan()
        recordings.addFromCloud(cloudCall())
        assertNull(recordings.get(PHONE_IN)!!.remote)
        recordings.setRemote(PHONE_IN, remote("uploaded"))
        recordings.addFromCloud(cloudCall(remote("other")))
        assertEquals("uploaded", recordings.get(PHONE_IN)!!.remote!!.fileId)
    }

    @Test fun `the same name on two volumes`() = library {
        val card = file(PHONE_IN, uri = "content://media/1", size = 700).copy(onPrimaryVolume = false)
        val primary = file(PHONE_IN, uri = "content://media/2", size = 1_000)
        phone.files = listOf(card, primary)
        assertEquals(ScanResult(listOf(PHONE_IN), 1), recordings.scan())
        assertEquals(primary.uri, recordings.get(PHONE_IN)!!.localUri)
        recordings.setRemote(PHONE_IN, remote())

        phone.files = listOf(card)
        recordings.scan()
        assertEquals(card.uri, recordings.get(PHONE_IN)!!.localUri)
        assertEquals("the card's file is another one", AudioLocation.PHONE_ONLY, locationOf(PHONE_IN))

        listOf(listOf(card, primary), listOf(primary, card)).forEach { order ->
            phone.files = order
            recordings.scan()
            assertEquals("stays with the file in use", card.uri, recordings.get(PHONE_IN)!!.localUri)
            assertEquals(700, recordings.get(PHONE_IN)!!.sizeBytes)
        }
    }

    /** A call that began an hour before [NOW], with a MediaStore date that stands still. */
    private val current = "20261220_110000_in_whatsapp.ogg"
    private fun currentFile(size: Long, modifiedAtMs: Long = NOW - 3_000_000) = file(current, size = size, modifiedAtMs = modifiedAtMs)

    /** The file gains 50 bytes each time it is looked at. */
    private fun Library.grow(from: Long) {
        var size = from
        phone.sizeOf = { size.also { size += 50 } }
    }

    @Test fun `a call still being recorded is known by its name, whatever its date`() = library {
        phone.files = listOf(currentFile(100))
        grow(from = 100)
        assertEquals("and has to be looked at again", ScanResult(emptyList(), 1, unfinished = true), recordings.scan())
        phone.sizeOf = { 700 }
        assertEquals(ScanResult(listOf(current), 1), recordings.scan())
        assertEquals(700, recordings.get(current)!!.sizeBytes)
    }

    @Test fun `a call that grew after it was transcribed is transcribed again`() = library {
        for (status in listOf(TranscriptStatus.DONE, TranscriptStatus.NO_SPEECH, TranscriptStatus.FAILED)) {
            val size = 1_000L * (status.ordinal + 1)
            phone.files = listOf(currentFile(size))
            phone.sizeOf = { size }
            recordings.scan()
            say(current, "first half")
            recordings.setTranscriptStatus(current, status)

            phone.files = listOf(currentFile(size + 100, modifiedAtMs = NOW - 2_000_000))
            grow(from = size + 100)
            recordings.scan()
            assertEquals("still growing", status, recordings.get(current)!!.transcriptStatus)
            assertEquals(size, recordings.get(current)!!.sizeBytes)

            phone.sizeOf = { size + 500 }
            recordings.scan()
            assertEquals(TranscriptStatus.NONE, recordings.get(current)!!.transcriptStatus)
            assertEquals(size + 500, recordings.get(current)!!.sizeBytes)
            assertEquals("first half", transcripts.get(current)!!.turns.single().text)
        }
    }

    @Test fun `a call that grew while it was being transcribed`() = library {
        phone.files = listOf(currentFile(1_000))
        recordings.scan()
        recordings.setTranscriptStatus(current, TranscriptStatus.RUNNING)
        phone.files = listOf(currentFile(2_000, modifiedAtMs = NOW - 2_000_000))
        recordings.scan()
        assertEquals(TranscriptStatus.RUNNING, recordings.get(current)!!.transcriptStatus)
        say(current, "first half")
        recordings.scan()
        assertEquals(TranscriptStatus.NONE, recordings.get(current)!!.transcriptStatus)
        assertEquals(2_000, recordings.get(current)!!.sizeBytes)
    }

    @Test fun `a growing call loses its shorter cloud copy at once`() = library {
        phone.files = listOf(currentFile(1_000))
        recordings.scan()
        recordings.setRemote(current, remote())
        phone.files = listOf(currentFile(1_100))
        grow(from = 1_100)
        recordings.scan()
        assertEquals(AudioLocation.PHONE_ONLY, locationOf(current))
    }

    @Test fun `a file that only got a new date is not transcribed again`() = library {
        phone.files = listOf(currentFile(1_000))
        recordings.scan()
        say(current, "hello")
        phone.files = listOf(currentFile(1_000, modifiedAtMs = NOW - 2_000_000))
        val before = scope.currentTime
        recordings.scan()
        assertEquals("no wait", before, scope.currentTime)
        assertEquals(TranscriptStatus.DONE, recordings.get(current)!!.transcriptStatus)
    }

    @Test fun `a scan with nothing new opens no file and does not wait`() = library {
        phone.files = listOf(file(PHONE_IN), file(WHATSAPP), currentFile(1_000))
        phone.files!!.forEach { phone.heads[it.uri] = opusHead() }
        recordings.scan()
        val sizeReads = phone.sizeReads
        val headReads = phone.headReads
        val before = scope.currentTime
        recordings.scan()
        assertEquals(sizeReads, phone.sizeReads)
        assertEquals(headReads, phone.headReads)
        assertEquals(before, scope.currentTime)
    }

    @Test fun `a caller tag added when the call ends`() = library {
        phone.files = listOf(currentFile(1_000))
        phone.heads["content://media/$current"] = opusHead()
        recordings.scan()
        phone.files = listOf(currentFile(1_020, modifiedAtMs = NOW - 2_000_000))
        phone.heads["content://media/$current"] = opusHead("JEMREC_CALLER=Dana")
        recordings.scan()
        assertEquals("Dana" to null, contactOf(current))
    }

    @Test fun `a transcript corrected by hand is not queued again when its file grows`() = library {
        phone.files = listOf(currentFile(1_000))
        recordings.scan()
        say(current, "hello")
        transcripts.editTurn(current, 0, "hello", "hallo")
        phone.files = listOf(currentFile(2_000, modifiedAtMs = NOW - 2_000_000))
        recordings.scan()
        assertEquals(TranscriptStatus.DONE, recordings.get(current)!!.transcriptStatus)
        assertEquals(2_000, recordings.get(current)!!.sizeBytes)
    }

    @Test fun `SKVALEX calls, with the direction from the folder`() = library {
        val name = "[Dana]_[+972521234567]_2026-12-17_15-00-00.m4a"
        val withheld = "2026-12-18_15-00-00.m4a"
        phone.files = listOf(file(name).copy(folder = "CallRecorder/incoming"), file(withheld).copy(folder = "CallRecorder/outgoing"))
        phone.calls = null
        assertEquals(ScanResult(listOf(name, withheld), 2), recordings.scan())
        assertEquals(INCOMING, recordings.get(name)!!.direction)
        assertEquals("both are in the name", "Dana" to "0521234567", contactOf(name))
        assertEquals(OUTGOING, recordings.get(withheld)!!.direction)
        assertEquals(null to null, contactOf(withheld))
    }

    @Test fun `Samsung calls get their direction from the call log, also when it comes late`() = library {
        val name = "Call recording Dana_261217_150000.m4a"
        phone.files = listOf(file(name).copy(folder = "Recordings/Call"))
        phone.calls = null
        recordings.scan()
        assertEquals(UNKNOWN, recordings.get(name)!!.direction)
        assertEquals("Dana" to null, contactOf(name))

        phone.calls = listOf(call("2026-12-17T14:55:00", INCOMING, "0501111111"), call("2026-12-17T14:59:50", OUTGOING, "0521234567", "Dana"))
        recordings.scan()
        assertEquals(OUTGOING, recordings.get(name)!!.direction)
        assertEquals("Dana" to "0521234567", contactOf(name))
    }

    @Test fun `the name in the file name stays when the call log has only the number`() = library {
        val name = "Call recording Dana_261217_150000.amr"
        val other = "Call recording Yossi_261218_150000.amr"
        phone.files = listOf(name, other).map { file(it).copy(folder = "Recordings/Call") }
        phone.calls = listOf(call("2026-12-17T14:59:50", OUTGOING, "0521234567"), call("2026-12-18T14:59:50", INCOMING, "0501111111"))
        phone.contacts = listOf(ContactNumber(1, "Yossi", "0502222222"))
        recordings.scan()
        assertEquals("Dana" to "0521234567", contactOf(name))
        assertEquals("a contact with another number is not guessed", null to "0501111111", contactOf(other))
        assertEquals(1, recordings.library("dana").first().size)

        phone.contacts = listOf(ContactNumber(1, "Dana Cohen", "0521234567"))
        recordings.scan()
        assertEquals("a contact saved later comes first", "Dana Cohen" to "0521234567", contactOf(name))
    }

    @Test fun `a call already in the library as a bare number gets the name in its file name`() = library {
        val name = "Call recording Dana_261217_150000.amr"
        phone.files = listOf(file(name).copy(folder = "Recordings/Call"))
        phone.calls = listOf(call("2026-12-17T14:59:50", OUTGOING, "0521234567"))
        recordings.scan()
        db.recordings().run { setFound(all().single().rowId, null, "0521234567", OUTGOING, identified = true) }
        assertEquals(null to "0521234567", contactOf(name))
        recordings.scan()
        assertEquals("Dana" to "0521234567", contactOf(name))
    }

    @Test fun `vivo calls get their direction from the call log, and voice memos stay out`() = library {
        val named = "Dana_20261217_150000.m4a"
        val numbered = "0521234567_20261218_150000.m4a"
        val memo = "Memo_20261217_160000.m4a"
        phone.files = listOf(named, numbered).map { file(it).copy(folder = "Recordings/Record/Call") } + file(memo).copy(folder = "Recordings/Record")
        phone.calls = listOf(call("2026-12-17T14:59:50", OUTGOING, "0521234567", "Dana"), call("2026-12-18T14:59:50", INCOMING, "0521234567"))
        assertEquals(ScanResult(listOf(named, numbered), 2, unknown = 1), recordings.scan())
        assertEquals(OUTGOING, recordings.get(named)!!.direction)
        assertEquals("Dana" to "0521234567", contactOf(named))
        assertEquals(INCOMING, recordings.get(numbered)!!.direction)
        assertEquals(null to "0521234567", contactOf(numbered))
    }

    @Test fun `a direction not known at the backup can still come from the call log`() = library {
        val name = "Call recording Dana_261217_150000.m4a"
        recordings.addFromCloud(cloudCall().copy(id = name, direction = UNKNOWN))
        phone.calls = listOf(call("2026-12-17T14:59:50", OUTGOING, "0521234567", "Dana"))
        recordings.scan()
        assertEquals(OUTGOING, recordings.get(name)!!.direction)
    }

    @Test fun `Android is asked to look at the chosen folder first`() = library {
        settings = settings.readingFrom(music, instead = RecordingsFolder.DEFAULT)
        phone.onRefresh = { folder -> phone.folders[folder] = listOf(file(PHONE_IN)) }
        assertEquals(ScanResult(listOf(PHONE_IN), 1), recordings.scan())
        assertEquals(setOf(music), phone.folders.keys)
    }

    @Test fun `the number in the file name decides which call in the log it was`() = library {
        val name = "[Dana]_[+972521234567]_2026-12-17_15-00-00.opus"
        phone.files = listOf(file(name).copy(folder = "voix/incoming"))
        phone.calls = listOf(call("2026-12-17T14:55:00", INCOMING, "0501111111", "Yossi"))
        recordings.scan()
        assertEquals("Dana" to "0521234567", contactOf(name))
    }
}
