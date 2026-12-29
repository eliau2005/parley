package app.parley.data

import android.Manifest.permission.READ_CALL_LOG
import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.READ_MEDIA_AUDIO
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.telephony.TelephonyManager
import app.parley.core.CallApp
import app.parley.core.Direction
import app.parley.core.Recording
import app.parley.core.RecordingsFolder
import app.parley.core.RecordingsFolder.Companion.DEFAULT
import app.parley.core.TranscriptStatus
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowContentResolver

private const val JEMREC = "Recordings/JemRec/"

/** Answers every query with [rows], or as a broken provider does when there are none. */
private class FakeProvider(private val rows: List<List<Any?>>?) : ContentProvider() {
    var askedFor: List<String>? = null
    override fun onCreate() = true
    override fun query(uri: Uri, columns: Array<String>?, where: String?, args: Array<String>?, order: String?): Cursor? =
        rows.also { askedFor = args?.toList() }?.let { MatrixCursor(columns!!).apply { it.forEach { row -> addRow(row) } } }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun delete(uri: Uri, where: String?, args: Array<String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?): Int =
        throw UnsupportedOperationException()
}

@RunWith(RobolectricTestRunner::class)
class AndroidPhoneTest {
    private val phone = AndroidPhone(context())

    private fun provide(authority: String, vararg rows: List<Any?>) =
        ShadowContentResolver.registerProviderInternal(authority, FakeProvider(rows.toList()))

    private fun allow(vararg permissions: String) = shadowOf(context() as Application).grantPermissions(*permissions)

    @Test fun `without permission nothing is read`() {
        provide(MediaStore.AUTHORITY, listOf(7, "a.ogg", 1, 2, 3, 0, "external_primary", JEMREC))
        assertNull(phone.recordings(setOf(DEFAULT), emptySet()))
        assertNull(phone.calls(0, 1))
        assertNull(phone.contacts())
    }

    @Test fun `a failed query is not an empty phone`() {
        allow(READ_MEDIA_AUDIO)
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, FakeProvider(null))
        assertNull(phone.recordings(setOf(DEFAULT), emptySet()))
        provide(MediaStore.AUTHORITY)
        assertEquals(emptyList<PhoneFile>(), phone.recordings(setOf(DEFAULT), emptySet()))
    }

    @Test fun recordings() {
        allow(READ_MEDIA_AUDIO)
        provide(MediaStore.AUTHORITY, listOf(7, "a.ogg", 5_000, 100, 60, 0, "external_primary", JEMREC),
            listOf(8, "b.ogg", null, null, 60, 1, "1a2b-3c4d", JEMREC))
        assertEquals(
            listOf(
                PhoneFile("a.ogg", "content://media/external/audio/media/7", 5_000, 100, 60_000, isPending = false, onPrimaryVolume = true, folder = "Recordings/JemRec"),
                PhoneFile("b.ogg", "content://media/external/audio/media/8", 0, 0, 60_000, isPending = true, onPrimaryVolume = false, folder = "Recordings/JemRec"),
            ),
            phone.recordings(setOf(DEFAULT), emptySet()),
        )
    }

    @Test fun `a chosen folder is one path on one volume, and an earlier one is told apart`() {
        allow(READ_MEDIA_AUDIO)
        val provider = FakeProvider(
            listOf(
                listOf(1, "card.ogg", 1, 1, 1, 0, "1a2b-3c4d", "Music/Calls/"),
                listOf(2, "same-path-on-the-phone.ogg", 1, 1, 1, 0, "external_primary", "Music/Calls/"),
                listOf(3, "before.ogg", 1, 1, 1, 0, "external_primary", JEMREC),
                listOf(4, "inside.ogg", 1, 1, 1, 0, "1a2b-3c4d", "Music/Calls/incoming/"),
                listOf(5, "beside.ogg", 1, 1, 1, 0, "1a2b-3c4d", "Music/Calls2/"),
            ),
        )
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
        val found = phone.recordings(setOf(RecordingsFolder("Music/Calls", "1a2b-3c4d")), setOf(DEFAULT))!!
        assertEquals(listOf("card.ogg" to true, "before.ogg" to false, "inside.ogg" to true), found.map { it.name to it.inChosenFolder })
        assertEquals(setOf("Music/Calls/", "Music/Calls0", JEMREC, "Recordings/JemRec0"), provider.askedFor!!.toSet())

        assertEquals(
            "the top of a card holds all of it", listOf("card.ogg", "inside.ogg", "beside.ogg"),
            phone.recordings(setOf(RecordingsFolder("", "1a2b-3c4d")), emptySet())!!.map { it.name },
        )
        assertNull(provider.askedFor)

        val card = RecordingsFolder("Music", "1a2b-3c4d")
        val both = phone.recordings(setOf(DEFAULT, card, RecordingsFolder("Music/Calls", "1a2b-3c4d")), emptySet())!!
        assertEquals(
            "several at once, also one inside another", mapOf("card.ogg" to 2, "before.ogg" to 1, "inside.ogg" to 2, "beside.ogg" to 1),
            both.associate { it.name to it.chosenFolders.size },
        )
    }

    @Test fun `call log`() {
        allow(READ_CALL_LOG)
        val shown = CallLog.Calls.PRESENTATION_ALLOWED
        provide(
            CallLog.AUTHORITY,
            listOf(1, CallLog.Calls.INCOMING_TYPE, "+972521234567", shown, "Dana"),
            listOf(2, CallLog.Calls.OUTGOING_TYPE, "0501111111", shown, "050-1111111"),
            listOf(3, CallLog.Calls.MISSED_TYPE, "0501111111", shown, null),
            listOf(4, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE, "-2", CallLog.Calls.PRESENTATION_RESTRICTED, null),
        )
        assertEquals(
            listOf(
                LoggedCall(1, Direction.INCOMING, "+972521234567", "Dana"),
                LoggedCall(2, Direction.OUTGOING, "0501111111", null),
                LoggedCall(4, Direction.INCOMING, null, null),
            ),
            phone.calls(0, 10),
        )
    }

    @Test fun contacts() {
        allow(READ_CONTACTS)
        provide(ContactsContract.AUTHORITY, listOf(1, "Dana", "052-1234567"), listOf(2, null, "0501111111"))
        assertEquals(listOf(ContactNumber(1, "Dana", "052-1234567")), phone.contacts())
    }

    @Test fun `the whole library follows the SIM card's country, which is remembered`() = runTest {
        fun cloud(id: String, number: String) = Recording(
            id, Instant.EPOCH, Direction.INCOMING, CallApp.WHATSAPP, null, number, 1, 1, localUri = null, remote = remote(id), transcriptStatus = TranscriptStatus.NONE,
        )
        val library = DataModule(context()).recordings
        library.addFromCloud(cloud("a.ogg", "07911123456"))
        library.addFromCloud(cloud("b.ogg", "+44 7911 123456"))
        assertEquals(2, library.parties().first().size)

        allow(READ_MEDIA_AUDIO, READ_CONTACTS)
        provide(MediaStore.AUTHORITY)
        provide(ContactsContract.AUTHORITY, listOf(1, "Emma", "07911 123456"), listOf(2, "Liam", "07911 123457"), listOf(3, "Dan", "020 7946 0003"))
        shadowOf(context().getSystemService(TelephonyManager::class.java)).setSimCountryIso("gb")
        library.scan()
        assertEquals(listOf("Emma" to 2), library.parties().first().map { it.name to it.calls })

        shadowOf(context().getSystemService(TelephonyManager::class.java)).setSimCountryIso("fr")
        val later = DataModule(context()).recordings
        later.addFromCloud(cloud("c.ogg", "07911123456"))
        assertEquals(listOf("+447911123456" to 3), later.parties().first().map { it.number to it.calls })
    }

    @Test fun `a file that cannot be opened`() {
        assertNull(phone.size("content://nobody/1"))
        assertNull(phone.head("content://nobody/1"))
    }
}
