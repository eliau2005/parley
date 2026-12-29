package app.parley

import android.content.Context
import androidx.core.content.edit

/** What was shown or closed once and must not come back. */
interface Hints {
    var correctingLinesSeen: Boolean

    /** The choice of call languages was made, or its card in the library closed. */
    var languagesSeen: Boolean
}

class StoredHints(context: Context) : Hints {
    private val store by lazy { context.getSharedPreferences("hints", Context.MODE_PRIVATE) }

    override var correctingLinesSeen: Boolean
        get() = store.getBoolean(CORRECTING, false)
        set(seen) = store.edit { putBoolean(CORRECTING, seen) }

    override var languagesSeen: Boolean
        get() = store.getBoolean(LANGUAGES, false)
        set(seen) = store.edit { putBoolean(LANGUAGES, seen) }

    private companion object {
        const val CORRECTING = "correcting-lines"
        const val LANGUAGES = "languages"
    }
}
