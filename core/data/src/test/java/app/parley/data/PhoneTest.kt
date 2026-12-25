package app.parley.data

import app.parley.core.Direction.INCOMING
import app.parley.core.Direction.OUTGOING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PhoneTest {
    @Test fun `one way to write a number`() {
        listOf(
            "0521234567", "052-123-4567", "+972521234567", "+972 52-123 4567", "00972521234567", "972521234567",
            "+972 (0)52 1234567", "\u202A+972 52\u00A0123 4567\u202C",
        ).forEach { assertEquals(it, "0521234567", PhoneNumbers(null).normalize(it)) }
        assertEquals("031234567", PhoneNumbers(null).normalize("97231234567"))
        assertEquals("+14155550123", PhoneNumbers(null).normalize("+1 (415) 555-0123"))
        assertEquals("+14155550123", PhoneNumbers(null).normalize("0014155550123"))
        assertEquals("*2700", PhoneNumbers(null).normalize("*2700"))
        assertEquals("100", PhoneNumbers(null).normalize("100"))
        assertEquals("9721", PhoneNumbers(null).normalize("9721"))
    }

    @Test fun `one way to write a number in other countries`() {
        val british = PhoneNumbers("GB")
        listOf("07911 123456", "+44 7911 123456", "0044 7911123456", "+44 (0)7911 123456", "447911123456")
            .forEach { assertEquals(it, "+447911123456", british.normalize(it)) }
        assertEquals("an Israeli number keeps its country", "+972521234567", british.normalize("+972 52-123-4567"))
        assertEquals("112", british.normalize("112"))
        assertEquals("*2700123", british.normalize("*2700123"))
        assertEquals("not a number anybody has", "0521234567", british.normalize("0521234567"))

        val american = PhoneNumbers("US")
        listOf("(212) 555-0123", "+1 212 555 0123", "1-212-555-0123").forEach { assertEquals(it, "+12125550123", american.normalize(it)) }
        assertEquals("+390612345678", PhoneNumbers("IT").normalize("06 1234 5678"))
    }

    @Test fun `a stored number is renewed only when it is clear whose it is`() {
        val british = PhoneNumbers("GB")
        assertEquals("+447911123456", british.renew("07911123456"))
        assertEquals("was +972 52… before", "+972521234567", british.renew("0521234567"))
        assertEquals("+14155550123", british.renew("+14155550123"))
        assertEquals("100", british.renew("100"))

        // 052 1234567 is a mobile number in the Emirates as well.
        val emirati = PhoneNumbers("AE")
        assertEquals("0521234567", emirati.renew("0521234567"))
        assertEquals("+971521234567", emirati.renew("0521234567") { it == "+971521234567" })
        assertEquals("+972521234567", emirati.renew("0521234567") { it == "+972521234567" })
        assertEquals("two people have it", "0521234567", emirati.renew("0521234567") { true })
        assertEquals("not both, though Android knows no such Israeli number", "0501111111", PhoneNumbers("FR").renew("0501111111"))
        assertEquals("+33612345678", PhoneNumbers("FR").renew("0612345678"))
        assertEquals("nothing changes in Israel", "0521234567", PhoneNumbers("IL").renew("0521234567"))
    }

    @Test fun `home is the country of the SIM card, when the numbers agree`() {
        val british = listOf("07911123456", "07911 123457", "02079460003", "+972521234567", "112")
        val israeli = listOf("0521234567", "052-1234568", "031234567", "+447911123456")
        assertEquals("GB", PhoneNumbers.homeCountry("gb", british))
        assertEquals("IL", PhoneNumbers.homeCountry("il", israeli))
        assertNull("a card bought in France", PhoneNumbers.homeCountry("fr", israeli))
        assertNull("a card bought in Israel", PhoneNumbers.homeCountry("il", british))
        assertNull("valid in both", PhoneNumbers.homeCountry("ae", listOf("0521234567", "0521234568", "0521234569")))
        assertNull("too few", PhoneNumbers.homeCountry("gb", british.take(1)))
        assertNull(PhoneNumbers.homeCountry(null, british))
        assertNull(PhoneNumbers.homeCountry("", british))
    }

    @Test fun `not numbers`() {
        listOf(null, "", " ", "-", "+", "*", "Dana", "Dana 052", "12+3").forEach { assertNull(it, PhoneNumbers(null).normalize(it)) }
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
            PhoneNumbers(null),
        )
        assertEquals("Dana", contacts.nameOf("0521234567"))
        assertEquals("0521234567", contacts.numberOf("Dana"))
        assertNull("two people", contacts.numberOf("Yossi"))
        assertEquals("one person twice", "0503333333", contacts.numberOf("Gil"))
        assertNull(contacts.nameOf("0504444444"))
        assertNull(contacts.numberOf("Nobody"))
    }
}
