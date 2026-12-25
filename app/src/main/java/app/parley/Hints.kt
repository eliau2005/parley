package app.parley

import android.content.Context
import androidx.core.content.edit

/** What was shown or closed once and must not come back. */
interface Hints {
    var correctingLinesSeen: Boolean

    /** The choice of call languages was made, or its card in the library closed. */
    var languagesSeen: Boolean

    /** The version whose card in the library was closed. A newer one may show itself again. */
    var dismissedUpdate: String?
}

class StoredHints(context: Context) : Hints {
    private val store by lazy { context.getSharedPreferences("hints", Context.MODE_PRIVATE) }

    override var correctingLinesSeen: Boolean
        get() = store.getBoolean(CORRECTING, false)
        set(seen) = store.edit { putBoolean(CORRECTING, seen) }

    override var languagesSeen: Boolean
        get() = store.getBoolean(LANGUAGES, false)
        set(seen) = store.edit { putBoolean(LANGUAGES, seen) }

    override var dismissedUpdate: String?
        get() = store.getString(DISMISSED_UPDATE, null)
        set(version) = store.edit { putString(DISMISSED_UPDATE, version) }

    private companion object {
        const val CORRECTING = "correcting-lines"
        const val LANGUAGES = "languages"
        const val DISMISSED_UPDATE = "dismissed-update"
    }
}
