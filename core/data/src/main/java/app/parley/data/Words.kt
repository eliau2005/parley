package app.parley.data

import app.parley.core.WordChange

/** A whole word in a text. Two words are the same when their [key]s are: case and the kind of quote mark do not matter. */
internal class Word(val range: IntRange, val key: String)

private const val QUOTES = "'\"׳״’‘”“"
private val WORD = Regex("""[\p{L}\p{M}\p{N}\p{Cf}$QUOTES]+""")
private val BETWEEN_WORDS = Regex("""[\s\-־–]+""")
private const val HEBREW_PREFIXES = "והבלמשכ"

/** Shorter words are too often the end of another one: שר is in בשר. */
private const val MIN_LETTERS_FOR_PREFIX = 3

private const val MAX_WORDS_LEARNED = 3
private const val MAX_WORDS_COMPARED = 2_000

private fun Char.isInvisible() = category == CharCategory.FORMAT
private fun Char.isVowelPoint() = this in '\u0591'..'\u05C7' && !isLetter()

/** Quote marks inside a word belong to it (גב״ל, don't); around it they are punctuation. */
internal fun wordsOf(text: String): List<Word> = WORD.findAll(text).mapNotNull { match ->
    var first = match.range.first
    var last = match.range.last
    while (first <= last && (text[first] in QUOTES || text[first].isInvisible())) first++
    while (first <= last && (text[last] in QUOTES || text[last].isInvisible())) last--
    keyOf(text.substring(first, last + 1)).takeIf { it.isNotEmpty() }?.let { Word(first..last, it) }
}.toList()

private fun keyOf(word: String): String = buildString(word.length) {
    for (c in word) when {
        c.isInvisible() || c.isVowelPoint() -> {}
        c in "\"”“" -> append('״')
        c in "'’‘" -> append('׳')
        else -> append(c)
    }
}.replace("׳׳", "״").lowercase()

/** What identifies a rule: its words, however they were written. Empty when there are none. */
internal fun ruleKey(text: String): String = wordsOf(text).joinToString(" ") { it.key }

/** Replaces learned words. Each place changes at most once, so rules cannot feed each other. */
internal class WordRules(changes: List<WordChange>) {
    private class Rule(val index: Int, val from: List<String>, val to: String) {
        private val toKeys = wordsOf(to).map { it.key }
        val takesPrefix = from.size == 1 && from[0].count(Char::isLetter) >= MIN_LETTERS_FOR_PREFIX

        /** Where the new text has the old one in it (גמל -> קופת גמל): there, it may be that nothing needs changing. */
        private val inside = toKeys.windowed(from.size).withIndex().filter { it.value == from }.map { it.index }

        fun isDoneAt(words: List<Word>, at: Int): Boolean = inside.any { offset ->
            val start = at - offset
            start >= 0 && start + toKeys.size <= words.size && toKeys.indices.all { i ->
                val key = words[start + i].key
                // The first word may have any prefixes before it.
                if (i == 0) key.trimStart { it in HEBREW_PREFIXES } == toKeys[0].trimStart { it in HEBREW_PREFIXES } else key == toKeys[i]
            }
        }
    }

    /** [uses] has the number of places changed by each of the given changes, in their order. */
    class Result(val text: String, val uses: IntArray) {
        val places: Int get() = uses.sum()
    }

    private val count = changes.size
    private val rules = changes.mapIndexed { i, c -> Rule(i, wordsOf(c.from).map { it.key }, c.to) }
        .filter { it.from.isNotEmpty() }.associateBy { it.from }
    private val lengths = rules.keys.map { it.size }.distinct().sortedDescending()

    fun apply(text: String): Result {
        val uses = IntArray(count)
        if (rules.isEmpty()) return Result(text, uses)
        val words = wordsOf(text)
        val taken = BooleanArray(words.size)
        val edits = sortedMapOf<Int, Pair<IntRange, String>>()

        fun use(rule: Rule, at: Int, prefixEnd: Int) {
            val last = at + rule.from.size - 1
            for (i in at..last) taken[i] = true
            if (rule.isDoneAt(words, at)) return
            edits[prefixEnd] = prefixEnd..words[last].range.last to rule.to
            uses[rule.index]++
        }

        for (length in lengths) {
            for (at in 0..words.size - length) {
                if ((at until at + length).any { taken[it] } || !areTogether(text, words, at, at + length - 1)) continue
                val rule = rules[words.subList(at, at + length).map { it.key }] ?: continue
                use(rule, at, words[at].range.first)
            }
        }
        for ((at, word) in words.withIndex()) {
            if (taken[at]) continue
            val rule = word.key.withoutPrefix()?.let { rules[listOf(it)] }?.takeIf { it.takesPrefix } ?: continue
            var stem = word.range.first + 1
            while (text[stem].isVowelPoint() || text[stem].isInvisible()) stem++
            use(rule, at, stem)
        }

        if (edits.isEmpty()) return Result(text, uses)
        val changed = StringBuilder()
        var end = 0
        for ((range, to) in edits.values) {
            changed.append(text, end, range.first).append(to)
            end = range.last + 1
        }
        return Result(changed.append(text, end, text.length).toString(), uses)
    }
}

private fun String.withoutPrefix(): String? = if (length > 1 && this[0] in HEBREW_PREFIXES) drop(1) else null

/** Words on both sides of a full stop or a comma are not one expression. */
private fun areTogether(text: String, words: List<Word>, first: Int, last: Int) = (first until last).all { i ->
    BETWEEN_WORDS.matches(text.substring(words[i].range.last + 1, words[i + 1].range.first))
}

/** The word changes in an edit that are worth offering to learn. */
internal fun learnableChanges(old: String, new: String): List<WordChange> {
    val before = wordsOf(old)
    val after = wordsOf(new)
    if (maxOf(before.size, after.size) > MAX_WORDS_COMPARED) return emptyList()
    val hunks = differences(before.map { it.key }, after.map { it.key })
    val changed = hunks.sumOf { (from, to) -> maxOf(from.count(), to.count()) }
    if (changed * 2 > maxOf(before.size, after.size)) return emptyList() // rewritten, not corrected
    return hunks.mapNotNull { (from, to) ->
        val fromText = expression(old, before, from) ?: return@mapNotNull null
        val toText = expression(new, after, to) ?: return@mapNotNull null
        WordChange(fromText, toText)
    }.distinctBy { ruleKey(it.from) to ruleKey(it.to) }
}

/** The words as written, or null when they are not something to learn: too many, none, only numbers, or not together. */
private fun expression(text: String, words: List<Word>, range: IntRange): String? {
    if (range.count() !in 1..MAX_WORDS_LEARNED || !areTogether(text, words, range.first, range.last)) return null
    val written = text.substring(words[range.first].range.first, words[range.last].range.last + 1)
    return written.replace(Regex("""\s+"""), " ").takeIf { it.any(Char::isLetter) }
}

/** The ranges of [a] and [b] that differ, around their longest common subsequence. */
private fun differences(a: List<String>, b: List<String>): List<Pair<IntRange, IntRange>> {
    val common = Array(a.size + 1) { IntArray(b.size + 1) }
    for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
        common[i][j] = if (a[i] == b[j]) common[i + 1][j + 1] + 1 else maxOf(common[i + 1][j], common[i][j + 1])
    }
    val found = mutableListOf<Pair<IntRange, IntRange>>()
    var i = 0
    var j = 0
    while (i < a.size || j < b.size) {
        val fromI = i
        val fromJ = j
        while ((i < a.size || j < b.size) && !(i < a.size && j < b.size && a[i] == b[j])) {
            if (j == b.size || (i < a.size && common[i + 1][j] >= common[i][j + 1])) i++ else j++
        }
        if (i > fromI || j > fromJ) found += (fromI until i) to (fromJ until j)
        while (i < a.size && j < b.size && a[i] == b[j]) { i++; j++ }
    }
    return found
}
