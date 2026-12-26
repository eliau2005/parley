package app.parley.drive

import android.accounts.Account
import android.accounts.AccountManager
import android.accounts.AuthenticatorException
import android.accounts.OperationCanceledException
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import app.parley.core.BackupProblem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Through Android's own account manager, without any library from Google. The phone's Google account answers it, so it needs
 * Play services or microG on the phone, and Google checks the package name and signature just as it does for its library.
 */
internal class GoogleAuthorizer(context: Context) : Authorizer {
    private val app = context.applicationContext
    private val accounts = AccountManager.get(app)

    /** Whose permission screen is open. Google's answer need not say it. */
    @Volatile private var asking: String? = null

    override suspend fun authorize(account: String?): Grant {
        if (accounts.authenticatorTypes.none { it.type == GOOGLE })
            throw DriveException(BackupProblem.NOT_CONFIGURED, "This phone has no Google accounts")
        // Android shows an app only the accounts that the user picked for it, so the question also gives access.
        if (account == null) return screen(AccountManager.newChooseAccountIntent(null, null, arrayOf(GOOGLE), null, null, null, null), CHOOSE)
        if (accounts.getAccountsByType(GOOGLE).none { it.name == account })
            throw DriveException(BackupProblem.NEEDS_SIGN_IN, "The account is not on this phone, or not chosen for Parley")
        return tokenFor(account)
    }

    override suspend fun fromConsent(result: Intent?): Grant {
        val account = result?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME) ?: asking
            ?: throw DriveException(BackupProblem.NEEDS_SIGN_IN, "No account was chosen")
        return tokenFor(account)
    }

    override suspend fun clear(token: String) = withContext(Dispatchers.IO) { accounts.invalidateAuthToken(GOOGLE, token) }

    private suspend fun tokenFor(account: String): Grant {
        val answer = try {
            withContext(Dispatchers.IO) {
                accounts.getAuthToken(Account(account, GOOGLE), "oauth2:$DRIVE_SCOPE", Bundle(), false, null, null)
                    .getResult(1, TimeUnit.MINUTES)
            }
        } catch (e: OperationCanceledException) {
            // Also when no answer came in time.
            throw DriveException(BackupProblem.OTHER, "Google sign-in was cancelled", cause = e)
        } catch (e: AuthenticatorException) {
            throw e.toDriveException()
        } catch (e: IOException) {
            throw DriveException(BackupProblem.NO_NETWORK, "Google sign-in could not connect", transient = true, cause = e)
        }
        answer.getString(AccountManager.KEY_AUTHTOKEN)?.let { asking = null; return Grant.Token(it) }
        val question = answer.getParcelable(AccountManager.KEY_INTENT, Intent::class.java)
            ?: throw DriveException(BackupProblem.OTHER, "Google sign-in gave no answer")
        asking = account
        return screen(question, PERMIT)
    }

    private fun screen(intent: Intent, code: Int): Grant.Consent {
        // In a task of its own, a screen cannot give its result back.
        intent.flags = intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK.inv()
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT
        return Grant.Consent(PendingIntent.getActivity(app, code, intent, flags).intentSender)
    }

    private companion object {
        const val GOOGLE = "com.google"
        const val CHOOSE = 1
        const val PERMIT = 2
    }
}

/** Google's answer is only a word in the message, spelled UNREGISTERED_ON_API_CONSOLE in one place and UnregisteredOnApiConsole in another. */
internal fun AuthenticatorException.toDriveException(): DriveException {
    val word = message.orEmpty().replace("_", "").lowercase(Locale.ROOT)
    fun says(vararg words: String) = words.any { it in word }
    val problem = when {
        says("unregisteredonapiconsole", "invalidaudience", "developererror", "28444") -> BackupProblem.NOT_CONFIGURED
        says("networkerror", "serviceunavailable") -> BackupProblem.NO_NETWORK
        says("badauthentication", "needpermission", "needremoteconsent", "usercancel", "invalidgrant") -> BackupProblem.NEEDS_SIGN_IN
        else -> BackupProblem.OTHER
    }
    return DriveException(problem, "Google sign-in: $message", transient = problem == BackupProblem.NO_NETWORK, cause = this)
}
