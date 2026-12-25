package app.parley.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTextTest {
    @Test fun `phone numbers become one term, other numbers stay apart`() {
        assertEquals(listOf("0521234"), SearchText.query("052-12 34"))
        assertEquals(listOf("97252"), SearchText.query("+972 (0)52"))
        assertEquals(listOf("5", "3"), SearchText.query("5 3"))
        assertEquals(listOf("0521", "דוד"), SearchText.query("דוד 052-1"))
        assertEquals(listOf("0521234567", "0501234567"), SearchText.query("0521234567 0501234567"))
    }

    @Test fun `a number with a country code is found as it is dialled at home`() {
        for (typed in listOf("07911 123", "+44 7911", "+44 (0)7911", "0044 7911", "123456")) {
            assertTrue(typed, SearchText.matchesWho(SearchText.query(typed), null, "+447911123456"))
        }
        assertFalse(SearchText.matchesWho(SearchText.query("07912"), null, "+447911123456"))
    }

    @Test fun `terms hold only letters and digits`() {
        val hostile = "\"a* OR (b NEAR/3 c) -d who:e ^f 'g ⑴ ½ ;--\u0000 \uD83D\uDE00"
        SearchText.query(hostile).forEach { term -> assertTrue(term, term.all { it.isLetterOrDigit() }) }
        assertTrue(SearchText.query(" \"*()-':^ ").isEmpty())
        assertTrue(SearchText.query("א ".repeat(50_000) + "x").size <= 16)
        assertEquals(16, SearchText.query((10..60).joinToString(" ") { "w$it" }).size)
    }

    @Test fun `snippet is cut around the match`() {
        val long = "מילה ".repeat(50) + "הבנק הבינלאומי " + "אחרת ".repeat(50)
        val snippet = SearchText.snippet(listOf("שלום", long), listOf("בנק"))!!
        assertTrue(snippet, "הבנק הבינלאומי" in snippet)
        assertTrue(snippet, snippet.startsWith("…מילה") && snippet.endsWith("אחרת…"))
        assertTrue(snippet, snippet.length <= 125)
        assertNull(SearchText.snippet(listOf("שלום"), listOf("בנק")))
    }

    @Test fun `snippet prefers the line with most of the words`() {
        assertEquals("the big bank", SearchText.snippet(listOf("a bank", "the big bank"), listOf("bank", "big")))
    }

    @Test fun `very long words and digit runs`() {
        val index = SearchText.index("1 2-".repeat(100_000) + "א".repeat(100_000))
        assertFalse(index.isEmpty())
        SearchText.snippet(listOf("א".repeat(100_000)), listOf("א"))
    }
}
