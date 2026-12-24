package app.parley.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight

/**
 * A sentence with [words] in bold. Quotation marks would not do: Hebrew abbreviations such as גב״ל have their own inside.
 * Each word is isolated, so a Latin one cannot turn the Hebrew sentence around it, or the other way round.
 */
@Composable
fun stringWithWords(id: Int, vararg words: String): AnnotatedString =
    embolden(stringResource(id, *words.map(::isolate).toTypedArray()), words.toList())

fun embolden(sentence: String, words: List<String>): AnnotatedString = buildAnnotatedString {
    append(sentence)
    words.distinct().forEach { word ->
        val isolated = isolate(word)
        generateSequence(sentence.indexOf(isolated)) { sentence.indexOf(isolated, it + isolated.length) }
            .takeWhile { it >= 0 }
            .forEach { addStyle(SpanStyle(fontWeight = FontWeight.Bold), it, it + isolated.length) }
    }
}
