package app.parley.drive

import android.accounts.Account
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import app.parley.core.BackupProblem
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await

internal sealed interface Grant {
    class Token(val value: String) : Grant
    class Consent(val intentSender: IntentSender) : Grant
}

/** Google's sign-in, behind an interface so tests need no Play services. Failures are [DriveException]s. */
internal interface Authorizer {
    /** A token without any screen, or the consent screen to show. [account] null lets Google choose. */
    suspend fun authorize(account: String?): Grant
    /** The outcome of the consent screen. */
    fun fromConsent(result: Intent?): Grant
    /** Makes Google issue a new token next time instead of this one. */
    suspend fun clear(token: String)
}

internal class GoogleAuthorizer(context: Context) : Authorizer {
    private val client = Identity.getAuthorizationClient(context)

    // Only files made by this Google Cloud project are visible under this scope.
    private val scope = Scope("https://www.googleapis.com/auth/drive.file")

    override suspend fun authorize(account: String?): Grant = try {
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(scope))
        account?.let { request.setAccount(Account(it, "com.google")) }
        client.authorize(request.build()).await().toGrant()
    } catch (e: ApiException) {
        throw e.toDriveException()
    }

    override fun fromConsent(result: Intent?): Grant = try {
        client.getAuthorizationResultFromIntent(result).toGrant()
    } catch (e: ApiException) {
        throw e.toDriveException()
    }

    override suspend fun clear(token: String) {
        try {
            client.clearToken(ClearTokenRequest.builder().setToken(token).build()).await()
        } catch (e: ApiException) {
            throw e.toDriveException()
        }
    }

    private fun AuthorizationResult.toGrant(): Grant {
        pendingIntent?.takeIf { hasResolution() }?.let { return Grant.Consent(it.intentSender) }
        val token = accessToken
        // The user can untick the permission on Google's screen and still get a token.
        if (token == null || scope.scopeUri !in grantedScopes)
            throw DriveException(BackupProblem.NEEDS_SIGN_IN, "Access to Drive was not granted")
        return Grant.Token(token)
    }
}

internal fun ApiException.toDriveException(): DriveException {
    val problem = when {
        // 28444 is "Developer console is not set up correctly", which can arrive under other status codes.
        statusCode == CommonStatusCodes.DEVELOPER_ERROR || message.orEmpty().contains("[28444]") -> BackupProblem.NOT_CONFIGURED
        statusCode == CommonStatusCodes.NETWORK_ERROR || statusCode == CommonStatusCodes.TIMEOUT -> BackupProblem.NO_NETWORK
        statusCode == CommonStatusCodes.CANCELED || statusCode == CommonStatusCodes.SIGN_IN_REQUIRED ||
            statusCode == CommonStatusCodes.RESOLUTION_REQUIRED || statusCode == CommonStatusCodes.INVALID_ACCOUNT ->
            BackupProblem.NEEDS_SIGN_IN
        else -> BackupProblem.OTHER
    }
    return DriveException(problem, "Google sign-in status $statusCode", transient = problem == BackupProblem.NO_NETWORK, cause = this)
}
