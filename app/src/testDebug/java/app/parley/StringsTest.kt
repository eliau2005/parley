package app.parley

import android.icu.text.PluralRules
import app.parley.core.AppLanguage
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.w3c.dom.Element

/** Every translation must say the same things with the same arguments; a mismatch would crash only in that language. */
@RunWith(RobolectricTestRunner::class)
class StringsTest {
    private val english = read("values")

    /** Its resource tag, such as "iw" for values-iw, to its texts. */
    private val translations = File("src/main/res").listFiles()!!.filter { it.name.startsWith("values-") && it.resolve("strings.xml").exists() }
        .associate { it.name.removePrefix("values-") to read(it.name) }

    @Test fun `every translation can be chosen, and every choice has a translation`() {
        assertTrue("iw" in translations)
        assertEquals(translations.keys + "en", AppLanguage.entries.mapNotNull { it.tag }.toSet())
        val built = Regex("""localeFilters \+= listOf\((.*?)\)""").find(File("build.gradle.kts").readText())!!.groupValues[1]
        assertEquals("localeFilters in app/build.gradle.kts", translations.keys + "en", Regex("\"(.+?)\"").findAll(built).map { it.groupValues[1] }.toSet())
    }

    @Test fun `every text is in every language`() {
        val expected = english.filterValues { it.translatable }.keys
        for ((language, texts) in translations) {
            assertEquals("$language: missing", emptySet<String>(), expected - texts.keys)
            assertEquals("$language: not in English", emptySet<String>(), texts.keys - expected)
        }
    }

    @Test fun `format arguments are the same in every language`() {
        for ((language, texts) in translations) for ((name, text) in texts) {
            assertEquals("$language: $name", english.getValue(name).arguments, text.arguments)
        }
    }

    @Test fun `counts have every form that the language has for whole numbers`() {
        for ((language, texts) in translations) {
            val rules = PluralRules.forLocale(Locale.forLanguageTag(language))
            val forms = (0..200).map { rules.select(it.toDouble()) }.toSet() + "other"
            val counts = texts.filterValues { it.quantities.isNotEmpty() }
            assertTrue(counts.isNotEmpty())
            for ((name, text) in counts) assertEquals("$language: $name", emptySet<String>(), forms - text.quantities)
        }
    }

    private class Text(val translatable: Boolean, val arguments: Set<String>, val quantities: Set<String>)

    private fun read(folder: String): Map<String, Text> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings.xml")).documentElement
        val children = (0 until root.childNodes.length).map(root.childNodes::item).filterIsInstance<Element>()
        return children.associate { node ->
            val items = node.getElementsByTagName("item").let { list -> (0 until list.length).map { list.item(it) as Element } }
            // The "other" form decides: "one" and "two" may write the number as a word.
            val text = items.find { it.getAttribute("quantity") == "other" }?.textContent ?: node.textContent
            node.getAttribute("name") to Text(
                node.getAttribute("translatable") != "false",
                Regex("""%(\d+\$)?[sd]""").findAll(text).map { it.value }.toSet(),
                items.map { it.getAttribute("quantity") }.toSet(),
            )
        }
    }
}
