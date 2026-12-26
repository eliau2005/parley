package app.parley.drive

import android.accounts.Account
import android.accounts.AccountManager
import android.accounts.AuthenticatorDescription
import android.accounts.AuthenticatorException
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.parley.core.BackupProblem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class GoogleAuthorizerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val accounts = AccountManager.get(context)
    private val auth = GoogleAuthorizer(context)
    private val me = Account("me@example.com", "com.google")

    private fun googleOnPhone() = shadowOf(accounts).addAuthenticator(AuthenticatorDescription("com.google", "gms", 0, 0, 0, 0))
    private fun signedIn(token: String?) {
        googleOnPhone()
        shadowOf(accounts).addAccount(me)
        token?.let { accounts.setAuthToken(me, "oauth2:$DRIVE_SCOPE", it) }
    }
    private fun problem(block: suspend () -> Unit) = assertThrows(DriveException::class.java) { runBlocking { block() } }.problem

    @Test fun `a phone without Google accounts cannot connect`() =
        assertEquals(BackupProblem.NOT_CONFIGURED, problem { auth.authorize(null) })

    @Test fun `the account is asked for first`() = runBlocking {
        googleOnPhone()
        assertTrue(auth.authorize(null) is Grant.Consent)
    }

    @Test fun `the chosen account gives a token`() = runBlocking {
        signedIn("token-1")
        val chosen = Intent().putExtra(AccountManager.KEY_ACCOUNT_NAME, me.name)
        assertEquals("token-1", (auth.fromConsent(chosen) as Grant.Token).value)
        assertEquals("token-1", (auth.authorize(me.name) as Grant.Token).value)
    }

    @Test fun `an account that is gone needs a sign-in`() {
        googleOnPhone()
        assertEquals(BackupProblem.NEEDS_SIGN_IN, problem { auth.authorize(me.name) })
        assertEquals(BackupProblem.NEEDS_SIGN_IN, problem { auth.fromConsent(null) })
    }

    @Test fun `a cleared token is not given again`() = runBlocking {
        signedIn("token-1")
        auth.clear("token-1")
        assertEquals(null, accounts.peekAuthToken(me, "oauth2:$DRIVE_SCOPE"))
    }

    @Test fun `failures are told apart`() {
        fun problem(word: String?) = AuthenticatorException(word).toDriveException().problem
        assertEquals(BackupProblem.NOT_CONFIGURED, problem("UNREGISTERED_ON_API_CONSOLE"))
        assertEquals(BackupProblem.NOT_CONFIGURED, problem("UnregisteredOnApiConsole"))
        assertEquals(BackupProblem.NO_NETWORK, problem("NetworkError"))
        assertEquals(BackupProblem.NEEDS_SIGN_IN, problem("BadAuthentication"))
        assertEquals(BackupProblem.OTHER, problem(null))
    }
}
