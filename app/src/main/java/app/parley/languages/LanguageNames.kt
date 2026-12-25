package app.parley.languages

import android.icu.text.ListFormatter
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import app.parley.core.CallLanguage
import app.parley.core.CallLanguages
import java.util.Locale

/** The name of a language in [locale], as a title: Android knows them all, so no language needs a text of its own. */
fun languageName(code: String, locale: Locale): String =
    Locale.forLanguageTag(code).let { it.getDisplayLanguage(locale).replaceFirstChar { c -> c.titlecase(locale) } }

/** What its own speakers call it. */
fun ownName(code: String): String = languageName(code, Locale.forLanguageTag(code))

/** "Hebrew and English", in the language and order of the screen. */
fun languageNames(codes: Set<String>, locale: Locale): String =
    ListFormatter.getInstance(locale).format(sortedByName(CallLanguages.of(codes), locale).map { languageName(it.code, locale) })

fun sortedByName(languages: List<CallLanguage>, locale: Locale): List<CallLanguage> =
    languages.sortedWith(compareBy(java.text.Collator.getInstance(locale)) { languageName(it.code, locale) })

@Composable
fun screenLocale(): Locale = LocalConfiguration.current.locales[0]

/**
 * What to suggest to a new user: the first of the phone's languages, if Parley can transcribe it. Otherwise nothing, because
 * any guess would be a download for a language they may not speak.
 */
fun suggestedLanguages(phone: LocaleList): Set<String> {
    if (phone.isEmpty) return emptySet()
    // Both sides through Locale, which has old and new codes for some languages, such as "iw" and "he".
    return CallLanguages.ALL.map { it.code }.filter { Locale.forLanguageTag(it).language == phone[0].language }.toSet()
}
