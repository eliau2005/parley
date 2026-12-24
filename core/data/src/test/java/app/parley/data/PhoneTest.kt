package app.parley.data

import app.parley.core.Direction.INCOMING
import app.parley.core.Direction.OUTGOING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneTest {
    @Test fun `one way to write a number`() {
        listOf(
            "0521234567", "052-123-4567", "+972521234567", "+972 52-123 4567", "00972521234567", "972521234567",
            "+972 (0)52 1234567", "\u202A+972 52\u00A0123 4567\u202C",
        ).forEach { assertEquals(it, "0521234567", PhoneNumbers.normalize(it)) }
        assertEquals("031234567", PhoneNumbers.normalize("97231234567"))
        assertEquals("+14155550123", PhoneNumbers.normalize("+1 (415) 555-0123"))
        assertEquals("+14155550123", PhoneNumbers.normalize("0014155550123"))
        assertEquals("*2700", PhoneNumbers.normalize("*2700"))
        assertEquals("100", PhoneNumbers.normalize("100"))
        assertEquals("9721", PhoneNumbers.normalize("9721"))
    }

    @Test fun `not numbers`() {
        listOf(null, "", " ", "-", "+", "*", "Dana", "Dana 052", "12+3").forEach { assertNull(it, PhoneNumbers.normalize(it)) }
    }

    @Test fun `a number is no name`() {
        listOf(null, "", "  ", "052-1234567", "+972 52 123", "\u200E0521234567").forEach { assertNull(it, PhoneNumbers.nameOrNull(it)) }
        assertEquals("דנה 2", PhoneNumbers.nameOrNull(" דנה 2\u200F"))
    }

    private val start = localMs("2026-12-17T15:00:00")
    private fun at(seconds: Int, number: String = "$seconds") = LoggedCall(start + seconds * 1000L, INCOMING, number, null)

    @Test fun `call window is ten minutes before to fifteen seconds after`() {
        assertEquals("-600", listOf(at(-600)).matching(start, INCOMING)?.number)
        assertNull(listOf(at(-601)).matching(start, INCOMING))
        assertEquals("15", listOf(at(15)).matching(start, INCOMING)?.number)
        assertNull(listOf(at(16)).matching(start, INCOMING))
    }

    @Test fun `nearest call in the same direction`() {
        val calls = listOf(at(-300), at(-20), at(10).copy(direction = OUTGOING))
        assertEquals("-20", calls.matching(start, INCOMING)?.number)
        assertEquals("10", calls.matching(start, OUTGOING)?.number)
    }

    @Test fun `contacts by number and name`() {
        val contacts = Contacts(
            listOf(
                ContactNumber(1, "Dana", "+972 52-1234567"), ContactNumber(1, "Dana", "03-1234567"),
                ContactNumber(2, "Old Dana", "0521234567"),
                ContactNumber(3, "Yossi", "0501111111"), ContactNumber(4, "Yossi", "0502222222"),
                ContactNumber(5, "Gil", "0503333333"), ContactNumber(6, "Gil", "+972503333333"),
                ContactNumber(7, "0504444444", "0504444444"),
            ),
        )
        assertEquals("Dana", contacts.nameOf("0521234567"))
        assertEquals("0521234567", contacts.numberOf("Dana"))
        assertNull("two people", contacts.numberOf("Yossi"))
        assertEquals("one person twice", "0503333333", contacts.numberOf("Gil"))
        assertNull(contacts.nameOf("0504444444"))
        assertNull(contacts.numberOf("Nobody"))
    }
}
