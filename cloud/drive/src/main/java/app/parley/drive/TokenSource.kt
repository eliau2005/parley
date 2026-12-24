package app.parley.drive

import app.parley.core.BackupProblem
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The access token for background use. It is held in memory only. */
internal class TokenSource(private val authorizer: Authorizer, private val store: DriveStore) {
    private val lock = Mutex()
    private var token: String? = null

    /** Always for the connected account, and never with a screen: when Google wants the user, this fails with NEEDS_SIGN_IN. */
    suspend fun token(): String = lock.withLock {
        token ?: run {
            // Google would still hand out a token after "disconnect", as its own grant is untouched.
            if (!store.memory.connected) throw needsSignIn()
            when (val grant = authorizer.authorize(store.memory.accountEmail)) {
                is Grant.Token -> grant.value.also { token = it }
                is Grant.Consent -> throw needsSignIn()
            }
        }
    }

    suspend fun accept(fresh: String) = lock.withLock { token = fresh }

    /** Drive refused [stale]. Does nothing when another call has already replaced it. */
    suspend fun invalidate(stale: String) = lock.withLock {
        if (token == stale) {
            token = null
            authorizer.clear(stale)
        }
    }

    suspend fun forget() = lock.withLock {
        val old = token ?: return@withLock
        token = null
        try {
            authorizer.clear(old)
        } catch (_: DriveException) {
            // Only tidies Google's cache; the token expires within the hour anyway.
        }
    }

    private fun needsSignIn() = DriveException(BackupProblem.NEEDS_SIGN_IN, "Google needs the user to sign in")
}
