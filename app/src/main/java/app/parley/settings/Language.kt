package app.parley.settings

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.parley.R
import app.parley.core.AppLanguage
import app.parley.languages.ownName
import java.util.Locale

/** Android keeps the choice itself, so it is also the one shown in the system's per-app language settings. */
var Context.appLanguage: AppLanguage
    get() {
        val chosen = getSystemService(LocaleManager::class.java).applicationLocales
        if (chosen.isEmpty) return AppLanguage.SYSTEM
        // Through Locale on both sides: Java writes Hebrew as "iw" or "he" depending on its version.
        return AppLanguage.entries.find { it.tag != null && Locale.forLanguageTag(it.tag!!).language == chosen[0].language } ?: AppLanguage.ENGLISH
    }
    set(language) {
        getSystemService(LocaleManager::class.java).applicationLocales =
            language.tag?.let(LocaleList::forLanguageTags) ?: LocaleList.getEmptyLocaleList()
    }

/** Each in its own language, so that whoever ended up in a language they cannot read finds the way back. */
@Composable
fun appLanguageName(language: AppLanguage) = language.tag?.let(::ownName) ?: stringResource(R.string.language_system)

@Composable
fun AppLanguageDialog(current: AppLanguage, onSelect: (AppLanguage) -> Unit, onDismiss: () -> Unit) = ChoiceDialog(
    stringResource(R.string.app_language), AppLanguage.entries.map { Choice(it, appLanguageName(it)) }, current, onSelect, onDismiss,
)
