package app.parley.data

import java.text.Normalizer

/**
 * Turns text into search terms, the same way for the index and for what the user types. Terms hold only letters and
 * digits, so nothing typed can reach the MATCH syntax.
 */
internal object SearchText {
    private const val MAX_QUERY_CHARS = 200
    private const val MAX_QUERY_TERMS = 16
    private const val SNIPPET_BEFORE = 30
    private const val SNIPPET_LENGTH = 120

    private const val QUOTES = "'\"׳״’”"
    private val WORD = Regex("""[\p{L}\p{M}\p{N}\p{Cf}$QUOTES]+""")
    private val DIGIT_RUN = Regex("""(?<![\p{L}\p{N}])[+(]*[0-9][-0-9.() ]*""")

    // Hebrew writes "the", "and", "to", "in"… as letters attached to the word.
    private const val HEBREW_PREFIXES = "והבכלמש"
    private const val MAX_PREFIXES = 3
    private const val MIN_STEM = 3

    /** Everything [text] should be found by, for the index. */
    fun index(text: String): String = pieces(text).flatMapTo(LinkedHashSet()) { it.terms }.joinToString(" ")

    /** Only the words themselves, each as it stands in the index. */
    fun words(text: String): List<String> = WORD.findAll(text).map { fold(it.value) }.filter { it.isNotEmpty() }.toList()

    fun indexWho(name: String?, number: String?): String = whoTerms(name, number).joinToString(" ")

    /** The terms that must all be found, each as the beginning of a word. */
    fun query(typed: String): List<String> {
        val terms = mutableListOf<String>()
        val words = DIGIT_RUN.replace(typed.take(MAX_QUERY_CHARS)) { run ->
            // The 0 in +44 (0)7911 is not dialled with the country code.
            val digits = run.value.replace("(0)", "").filter(Char::isAsciiDigit)
            val isPhone = digits.length in 2..15 && (run.value[0] in "+(0" || digits.length >= 7)
            if (isPhone) { terms += canonicalDigits(digits); " " } else run.value
        }
        WORD.findAll(words).mapTo(terms) { fold(it.value) }
        return terms.filter { it.isNotEmpty() }.distinct().take(MAX_QUERY_TERMS)
    }

    fun match(terms: List<String>): String = terms.joinToString(" ") { "\"$it*\"" }

    fun matchesWho(terms: List<String>, name: String?, number: String?): Boolean {
        val who = whoTerms(name, number)
        return terms.all { term -> who.any { it.startsWith(term) } }
    }

    /** The part of the conversation that has the most of [terms], cut to a line or two. */
    fun snippet(turns: List<String>, terms: List<String>): String? {
        var best: String? = null
        var bestFound = 0
        for (turn in turns) {
            var first: IntRange? = null
            val found = mutableSetOf<String>()
            for (piece in pieces(turn)) {
                val here = terms.filter { term -> piece.terms.any { it.startsWith(term) } }
                if (here.isNotEmpty() && first == null) first = piece.range
                found += here
            }
            if (first != null && found.size > bestFound) {
                best = cut(turn, first)
                bestFound = found.size
            }
            if (bestFound == terms.size) break
        }
        return best
    }

    private class Piece(val range: IntRange, val terms: Set<String>)

    private fun pieces(text: String): Sequence<Piece> =
        WORD.findAll(text).map { Piece(it.range, wordTerms(fold(it.value))) } +
            DIGIT_RUN.findAll(text).mapNotNull { run ->
                val digits = run.value.filter(Char::isAsciiDigit)
                if (digits.length in 4..15) Piece(run.range, digitTerms(digits)) else null
            }

    private fun wordTerms(word: String): Set<String> = buildSet {
        if (word.isEmpty()) return@buildSet
        add(word)
        var stem = word
        repeat(MAX_PREFIXES) {
            if (stem.length <= MIN_STEM || stem[0] !in HEBREW_PREFIXES) return@buildSet
            stem = stem.drop(1)
            add(stem)
        }
    }

    private fun whoTerms(name: String?, number: String?): Set<String> = buildSet {
        name?.let { n -> pieces(n).forEach { addAll(it.terms) } }
        number?.let {
            val digits = it.filter(Char::isAsciiDigit)
            addAll(digitTerms(digits))
            // +44 7911… is dialled 07911… at home. A country code has one to three digits, and here it does not matter which.
            if (it.startsWith("+")) (1..3).mapTo(this) { code -> "0" + digits.drop(code) }
        }
    }

    /** Every ending of the number, local and international, so any part of it finds it by prefix. */
    private fun digitTerms(raw: String): Set<String> {
        val digits = canonicalDigits(raw)
        val otherForm = when {
            digits.startsWith("972") && digits.length in 11..12 -> "0" + digits.drop(3)
            digits.startsWith("0") && digits.length in 9..10 -> "972" + digits.drop(1)
            else -> null
        }
        return listOfNotNull(digits, otherForm).flatMapTo(LinkedHashSet()) { form ->
            (0..maxOf(0, form.length - 2)).map(form::drop)
        }
    }

    /** 00972… and +972 (0)… are both 972…. */
    private fun canonicalDigits(digits: String): String {
        val international = if (digits.length > 2) digits.removePrefix("00") else digits
        return if (international.startsWith("9720")) "972" + international.drop(4) else international
    }

    /** Lower case, without vowel points, accents, quotes (צה"ל is צהל) and invisible marks. */
    private fun fold(word: String): String = Normalizer.normalize(word, Normalizer.Form.NFKD)
        .filter { it.isLetterOrDigit() || it.isSurrogate() }.lowercase()

    private fun cut(text: String, hit: IntRange): String {
        val from = if (hit.first <= SNIPPET_BEFORE) 0
        else (text.indexOf(' ', hit.first - SNIPPET_BEFORE) + 1).takeIf { it in 1..hit.first } ?: hit.first
        val limit = from + SNIPPET_LENGTH
        val to = if (limit >= text.length) text.length
        else text.lastIndexOf(' ', limit).takeIf { it > hit.last } ?: limit
        val middle = text.substring(from, to).replace(Regex("""\s+"""), " ").trim()
        return (if (from > 0) "…" else "") + middle + (if (to < text.length) "…" else "")
    }
}

private fun Char.isAsciiDigit() = this in '0'..'9'
