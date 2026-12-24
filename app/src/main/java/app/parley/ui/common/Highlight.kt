package app.parley.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight

/** Where the words of [query] appear in [text], ignoring case; in order, without overlaps. */
fun matchRanges(text: String, query: String): List<IntRange> {
    val found = query.split(' ').filter { it.isNotBlank() }.flatMap { word ->
        generateSequence(text.indexOf(word, ignoreCase = true)) { text.indexOf(word, it + word.length, ignoreCase = true) }
            .takeWhile { it >= 0 }
            .map { it until it + word.length }
    }.sortedBy { it.first }
    return found.fold(emptyList()) { kept, next ->
        val last = kept.lastOrNull()
        when {
            last == null || next.first > last.last -> kept + listOf(next)
            next.last > last.last -> kept.dropLast(1) + listOf(last.first..next.last)
            else -> kept
        }
    }
}

/** Whether every word of [query] is somewhere in [text]. */
fun containsAll(text: String, query: String) =
    query.split(' ').filter { it.isNotBlank() }.let { words -> words.isNotEmpty() && words.all { text.contains(it, ignoreCase = true) } }

fun highlighted(text: String, query: String, background: Color, color: Color): AnnotatedString = buildAnnotatedString {
    append(text)
    matchRanges(text, query).forEach {
        addStyle(SpanStyle(background = background, color = color, fontWeight = FontWeight.SemiBold), it.first, it.last + 1)
    }
}
