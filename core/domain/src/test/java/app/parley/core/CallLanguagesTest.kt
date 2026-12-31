package app.parley.core

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reads every language in the list, so that a slip in a new one fails here and not on somebody's phone. */
class CallLanguagesTest {
    private val models = CallLanguages.ALL.map { it.model }.distinctBy { it.id }
    private val files = models.flatMap { it.files.all } + CallLanguages.VOICES

    @Test fun `every language has an ISO 639 code of its own that Java has a name for`() {
        val codes = CallLanguages.ALL.map { it.code }
        assertEquals("twice in the list", codes.distinct(), codes)
        for (code in codes) {
            assertTrue("$code: use the ISO 639 code, in lower case", Regex("[a-z]{2,3}").matches(code))
            assertTrue("$code is not known", Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH) != code)
        }
    }

    @Test fun `languages share a model only as the same object`() {
        for ((id, languages) in CallLanguages.ALL.groupBy { it.model.id }) {
            assertTrue(id, Regex("[a-z0-9][a-z0-9.-]+").matches(id))
            for (language in languages) assertSame("$id is described twice", languages[0].model, language.model)
        }
    }

    @Test fun `every model comes from a fixed revision, with its checksum`() {
        val pinned = Regex("""https://huggingface\.co/[\w.-]+/[\w.-]+/resolve/[0-9a-f]{40}/[\w./-]+""")
        for (file in models.flatMap { it.files.all }) {
            assertTrue("${file.url}: the revision is a full commit, not a branch", pinned.matches(file.url))
        }
        for (file in files) {
            assertTrue("${file.path}: SHA-256", Regex("[0-9a-f]{64}").matches(file.sha256))
            assertTrue("${file.path}: size", file.bytes > 0)
        }
    }

    @Test fun `no two files have the same place on the phone`() {
        assertEquals(files.map { it.path }.distinct(), files.map { it.path })
        for (model in models.filter { it.id != "zipformer2-66m-streaming-he" }) for (file in model.files.all) {
            assertTrue("${model.id} needs a folder", Regex("""[a-z0-9.-]+/[\w.-]+""").matches(file.path))
        }
    }

    /** People who use Parley have these files under these names. Moving them would mean a new download for everybody. */
    @Test fun `the files that are on phones already stay where they are`() {
        assertEquals(
            listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt", "campplus.onnx"),
            CallLanguages.files(setOf("he")).map { it.path },
        )
        assertEquals(100_598_125L, CallLanguages.bytes(setOf("he")))
    }

    @Test fun `a model that hears another chosen language too is enough for both`() {
        fun ids(vararg codes: String) = CallLanguages.models(codes.toSet()).map { it.id }
        assertEquals(listOf("parakeet-tdt-110m-en"), ids("en"))
        assertEquals(listOf("parakeet-tdt-0.6b-ultra"), ids("en", "de"))
        assertEquals(setOf("parakeet-tdt-0.6b-ultra", "zipformer2-66m-streaming-he"), ids("en", "de", "he").toSet())
        val english = CallLanguages.of(setOf("en")).single().model
        val german = CallLanguages.of(setOf("de")).single().model
        assertEquals("a call in English, with German chosen too", listOf(german), CallLanguages.modelsAmong(setOf("en")) { it == german })
        assertEquals(listOf(english), CallLanguages.modelsAmong(setOf("en")) { it == english })
        assertTrue("it can still be deleted", CallLanguages.everyFile.map { it.path }.containsAll(english.files.all.map { it.path }))
        val known = CallLanguages.ALL.map { it.code }
        for (model in models) assertTrue(model.id, known.containsAll(model.alsoHears))
    }

    @Test fun `everybody gets credit`() {
        for (model in models) {
            assertTrue(model.id, model.name.isNotBlank() && model.author.isNotBlank())
            assertTrue(model.source, model.source.startsWith("https://"))
        }
    }

    @Test fun `what speaks for a model can be counted`() {
        for (model in models) model.evidence.run {
            assertTrue("${model.id}: script", script.isNotEmpty() && script.none { it.isEmpty() })
            assertEquals("${model.id}: common words go with their weight", common != 0.0, commonWords.isNotEmpty())
            // They are compared with lower-case words without their punctuation.
            for (word in commonWords) assertEquals("${model.id}: $word", word.lowercase().filter(Char::isLetter), word)
        }
    }

    @Test fun `sums are over what is needed, and no more`() {
        assertEquals(164_771_586L, CallLanguages.bytes(setOf("en")))
        assertEquals(237_088_546L, CallLanguages.bytes(setOf("he", "en")))
        assertEquals(699_888_606L, CallLanguages.bytes(setOf("de")))
        assertEquals("one model for both", 699_888_606L, CallLanguages.bytes(setOf("de", "en")))
        assertEquals(772_205_566L, CallLanguages.bytes(setOf("de", "en", "he")))
        assertEquals("one from a later version", CallLanguages.bytes(setOf("he")), CallLanguages.bytes(setOf("he", "xx")))
    }
}
