package app.parley.drive

import android.content.Intent
import android.content.IntentSender

internal sealed interface Grant {
    class Token(val value: String) : Grant
    class Consent(val intentSender: IntentSender) : Grant
}

// Only files made by this Google Cloud project are visible under this scope.
internal const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file"

/**
 * Google's sign-in, behind an interface so tests need no Play services. Failures are [DriveException]s. There is one
 * `GoogleAuthorizer` in src/github and another in src/fdroid, and a build has one of them.
 */
internal interface Authorizer {
    /** A token without any screen, or the screen to show. [account] null lets the user choose. */
    suspend fun authorize(account: String?): Grant
    /** The outcome of the screen. Another one can follow: first the account, then the permission. */
    suspend fun fromConsent(result: Intent?): Grant
    /** Makes Google issue a new token next time instead of this one. */
    suspend fun clear(token: String)
}
