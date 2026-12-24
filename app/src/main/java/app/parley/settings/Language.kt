package app.parley.settings

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import app.parley.core.AppLanguage

/** Android keeps the choice itself, so it is also the one shown in the system's per-app language settings. */
var Context.appLanguage: AppLanguage
    get() {
        val chosen = getSystemService(LocaleManager::class.java).applicationLocales
        if (chosen.isEmpty) return AppLanguage.SYSTEM
        // Java writes Hebrew as "iw" or "he" depending on its version.
        return if (chosen[0].language in setOf("iw", "he")) AppLanguage.HEBREW else AppLanguage.ENGLISH
    }
    set(language) {
        getSystemService(LocaleManager::class.java).applicationLocales =
            language.tag?.let(LocaleList::forLanguageTags) ?: LocaleList.getEmptyLocaleList()
    }
