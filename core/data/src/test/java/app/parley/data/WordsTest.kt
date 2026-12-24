package app.parley.data

import app.parley.core.WordChange
import org.junit.Assert.assertEquals
import org.junit.Test

class WordsTest {
    private fun apply(text: String, vararg rules: Pair<String, String>) =
        WordRules(rules.map { WordChange(it.first, it.second) }).apply(text).text

    private fun changes(old: String, new: String) = learnableChanges(old, new).map { it.from to it.to }

    private val gmal = "גמל" to "גב״ל"

    @Test fun `whole words, with their punctuation and Hebrew prefix kept`() {
        assertEquals("(גב״ל), \"גב״ל\"! גב״ל.", apply("(גמל), \"גמל\"! גמל.", gmal))
        for (prefix in "והבלמשכ") assertEquals("אמר $prefix" + "גב״ל?", apply("אמר ${prefix}גמל?", gmal))
        assertEquals("הַגב״ל", apply("הַגמל", gmal))
        listOf("גמלים", "וכשהגמל", "והגמל", "נגמל").forEach { assertEquals(it, apply(it, gmal)) }
        assertEquals("", apply("", gmal))
    }

    @Test fun `short words and expressions take no prefix`() {
        assertEquals("של בשר", apply("שר בשר", "שר" to "של"))
        assertEquals("בבית ספר", apply("בבית ספר", "בית ספר" to "ביה״ס"))
    }

    @Test fun `gershayim and case do not matter`() {
        listOf("צה\"ל", "צה״ל", "צה”ל", "צה''ל").forEach { assertEquals("הצבא", apply(it, "צה״ל" to "הצבא")) }
        assertEquals("צהל", apply("צהל", "צה״ל" to "הצבא"))
        assertEquals("Parley, Parley", apply("parlay, PARLAY", "Parlay" to "Parley"))
        assertEquals("don't", apply("dont", "dont" to "don't"))
    }

    @Test fun `expressions of several words`() {
        val rule = "בית ספר" to "ביה״ס"
        assertEquals("ליד ביה״ס, ביה״ס.", apply("ליד בית  ספר, בית-ספר.", rule))
        assertEquals("not across punctuation", "בית. ספר", apply("בית. ספר", rule))
    }

    @Test fun `longest first, each place once`() {
        assertEquals("X d", apply("a b c d", "a b c" to "X", "a b" to "Y", "c d" to "Z"))
        assertEquals("longest first even when it begins later", "a X", apply("a b c d", "a b" to "Y", "b c d" to "X"))
        assertEquals("no chain", "two three", apply("one two", "one" to "two", "two" to "three"))
        assertEquals("no loop", "two one", apply("one two", "one" to "two", "two" to "one"))
        assertEquals("exact before prefix", "exact", apply("הגמל", gmal, "הגמל" to "exact"))
    }

    @Test fun `a rule that adds words does not add them twice`() {
        val rule = "גמל" to "קופת גמל"
        assertEquals("קופת גמל", apply("גמל", rule))
        assertEquals("קופת גמל, בקופת גמל ובקופת גמל", apply("קופת גמל, בקופת גמל ובקופת גמל", rule))
    }

    @Test fun `counts places for each rule`() {
        val result = WordRules(listOf(WordChange("גמל", "גב״ל"), WordChange("nothing", "x"), WordChange("bank", "Bank Leumi")))
            .apply("גמל הגמל bank")
        assertEquals(listOf(2, 0, 1), result.uses.toList())
        assertEquals(3, result.places)
    }

    @Test fun `corrections worth learning`() {
        assertEquals(listOf(gmal), changes("דיברתי עם גמל, אתמול", "דיברתי עם גב״ל, אתמול"))
        assertEquals(listOf("בית ספר" to "ביה״ס"), changes("הלכתי אל בית ספר היום", "הלכתי אל ביה״ס היום"))
        assertEquals(listOf("צהל" to "צה\"ל"), changes("הוא שירת צהל", "הוא שירת צה\"ל"))
        assertEquals(
            listOf("one" to "won", "six" to "sicks"),
            changes("one two three four five six", "won two three four five sicks"),
        )
        assertEquals("the same one twice", listOf("a" to "b"), changes("a x y a z w", "b x y b z w"))
    }

    @Test fun `nothing to learn`() {
        assertEquals("punctuation and case", emptyList<Any>(), changes("well hello there", "Well, hello: \"there\"!"))
        assertEquals("insertion", emptyList<Any>(), changes("one two three", "one two and three"))
        assertEquals("deletion", emptyList<Any>(), changes("one two and three", "one two three"))
        assertEquals("numbers", emptyList<Any>(), changes("call me at 5 today", "call me at 7 today"))
        assertEquals("a number for a word", emptyList<Any>(), changes("call me at five today", "call me at 5 today"))
        assertEquals("rewritten", emptyList<Any>(), changes("one two three four", "I said something four"))
        assertEquals("more than three words", emptyList<Any>(), changes("a b c d 1 2 3 4 5 6", "e f g h 1 2 3 4 5 6"))
        assertEquals("across a full stop", emptyList<Any>(), changes("go home. now one two three four", "go hall. then one two three four"))
        assertEquals("empty", emptyList<Any>(), changes("", "hello"))
    }

    @Test fun `odd input`() {
        listOf("\"", "'", "\u200F", "\uD83D", "😀 😀", "א'".repeat(50_000), "a ".repeat(3_000)).forEach { text ->
            assertEquals(text, apply(text, gmal, "x y" to "z"))
            changes(text, "$text x")
        }
    }
}
