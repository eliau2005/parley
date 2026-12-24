package app.parley

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** English and Hebrew must say the same things with the same arguments; a mismatch would crash only in one language. */
class StringsTest {
    private val english = read("values")
    private val hebrew = read("values-iw")

    @Test fun `every English string has a Hebrew one, and the other way round`() {
        assertEquals(english.filterValues { it.translatable }.keys, hebrew.keys)
    }

    @Test fun `format arguments are the same in both languages`() {
        hebrew.forEach { (name, text) -> assertEquals(name, english.getValue(name).arguments, text.arguments) }
    }

    @Test fun `Hebrew counts have the dual form`() {
        val plurals = hebrew.values.filter { it.quantities.isNotEmpty() }
        assertTrue(plurals.isNotEmpty())
        plurals.forEach { assertEquals(setOf("one", "two", "other"), it.quantities) }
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
