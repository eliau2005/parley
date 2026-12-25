package app.parley.data

import app.parley.core.Direction.INCOMING
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val LOCAL = "20261217_150000_in_whatsapp_07911123456.ogg"
private const val ABROAD = "20261217_160000_in_whatsapp_+447911123456.ogg"
private const val ISRAELI = "20261217_170000_in_whatsapp_+972521234567.ogg"
private const val PINNED = "20261217_180000_in_whatsapp_Emma.ogg"

/** A library made when every number was read as in Israel, after the country has become known. */
@RunWith(RobolectricTestRunner::class)
class HomeCountryTest {
    private fun library(test: suspend Library.() -> Unit) = runTest {
        val library = Library(StandardTestDispatcher(testScheduler))
        try { library.test() } finally { library.db.close() }
    }

    private val british = listOf("07911123456", "07911123457", "02079460003").mapIndexed { i, n -> ContactNumber(i + 1L, "Person $i", n) }

    /** Four calls, stored the old way: Emma is there twice, as two people. */
    private suspend fun Library.fill() {
        phone.files = listOf(LOCAL, ABROAD, ISRAELI, PINNED).map(::file)
        phone.files!!.forEach { phone.heads[it.uri] = opusHead() }
        recordings.scan()
        recordings.pinContact(PINNED, "Emma", "07911 123456")
        assertEquals(listOf("+447911123456", "0521234567", "07911123456"), recordings.parties().first().mapNotNull { it.number }.sorted())
    }

    @Test fun `one person under two numbers becomes one, and nothing of theirs is lost`() = library {
        fill()
        val all = listOf(LOCAL, ABROAD, ISRAELI, PINNED)
        all.forEach { say(it, "the plans for $it", "goodbye") }
        transcripts.editTurn(LOCAL, 1000, "goodbye", "see you")
        recordings.setRemote(ABROAD, remote("drive2"))
        recordings.setRemote(PINNED, remote("drive4"))
        val before = all.associateWith { recordings.get(it)!! }
        val said = all.associateWith { transcripts.get(it) }

        phone.country = "gb"
        phone.contacts = british
        recordings.scan()

        assertEquals("GB", homeCountry)
        val people = recordings.parties().first()
        assertEquals(mapOf("+447911123456" to 3, "+972521234567" to 1), people.associate { it.key to it.calls })
        assertEquals(setOf(LOCAL, ABROAD, PINNED), recordings.library(partyKey = "+447911123456").first().map { it.recording.id }.toSet())
        for (id in all) {
            val now = recordings.get(id)!!
            assertEquals("only who it was", before.getValue(id), now.copy(contactName = before.getValue(id).contactName, number = before.getValue(id).number))
            assertEquals(said.getValue(id), transcripts.get(id))
        }
        assertEquals("Emma", recordings.get(PINNED)!!.contactName)
        assertEquals("Person 0", recordings.get(LOCAL)!!.contactName)

        suspend fun find(typed: String) = recordings.library(typed).first().map { it.recording.id }.toSet()
        for (typed in listOf("07911 123456", "+44 7911", "911123")) assertEquals(typed, setOf(LOCAL, ABROAD, PINNED), find(typed))
        for (typed in listOf("052-1234567", "+972 52")) assertEquals(typed, setOf(ISRAELI), find(typed))
        assertEquals(all.toSet(), find("plans"))

        val after = all.map { recordings.get(it) }
        recordings.scan()
        assertEquals("and that is all", after, all.map { recordings.get(it) })
    }

    @Test fun `what was found stays behind a contact the user chose`() = library {
        phone.files = listOf(file(LOCAL)); phone.heads[file(LOCAL).uri] = opusHead()
        recordings.scan()
        recordings.pinContact(LOCAL, "Emma", null)
        phone.country = "gb"; phone.contacts = british
        recordings.scan()
        assertEquals("Emma" to null, recordings.get(LOCAL)!!.let { it.contactName to it.number })
        recordings.unpinContact(LOCAL)
        assertEquals("+447911123456", recordings.get(LOCAL)!!.number)
    }

    @Test fun `a journey changes nothing`() = library {
        fill()
        phone.contacts = listOf("0521234567", "0521234568", "031234567").mapIndexed { i, n -> ContactNumber(i + 1L, "Person $i", n) }
        phone.country = "il"
        recordings.scan()
        assertEquals("IL", homeCountry)
        val before = recordings.library().first()
        phone.country = "ae"
        recordings.scan()
        assertEquals("IL", homeCountry)
        assertEquals(before, recordings.library().first())
        assertEquals("0521234567", recordings.get(ISRAELI)!!.number)
    }

    @Test fun `without a clear country everything stays as it was`() = library {
        fill()
        val before = recordings.library().first()
        for (country in listOf(null, "gb", "ae")) {
            phone.country = country
            recordings.scan()
            assertNull(homeCountry)
            assertEquals(before, recordings.library().first())
        }
    }

    @Test fun `calls that come later join too, from the call log and from Drive`() = library {
        homeCountry = "GB"
        val id = "20261217_190000_in.ogg"
        phone.files = listOf(file(id), file(ABROAD))
        phone.heads[file(ABROAD).uri] = opusHead()
        phone.calls = listOf(call("2026-12-17T18:59:30", INCOMING, "07911 123456"))
        recordings.scan()
        val stored = recordings.get(id)!!
        recordings.addFromCloud(stored.copy(id = "a.ogg", number = "07911123456", localUri = null, remote = remote()))
        recordings.addFromCloud(stored.copy(id = "b.ogg", number = "0521234567", localUri = null, remote = remote()))
        assertEquals(mapOf("+447911123456" to 3, "+972521234567" to 1), recordings.parties().first().associate { it.key to it.calls })
    }
}
