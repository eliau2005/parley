package app.parley.drive

import app.parley.core.BackupProblem
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.coroutines.resumeWithException
import kotlin.random.Random

/** Waits before try number [Int] (from 1). */
internal typealias Backoff = suspend (Int) -> Unit

internal val exponentialBackoff: Backoff = { attempt -> delay((1000L shl (attempt - 1)) + Random.nextLong(1000)) }

/** Sends requests with the user's token, renews it once when refused, and turns failures into [DriveException]s. */
internal class DriveHttp(
    private val client: OkHttpClient,
    private val tokens: TokenSource,
    private val backoff: Backoff = exponentialBackoff,
) {
    /**
     * [accept] lists codes besides 2xx that [read] handles itself. [repeatable] is false for a request that must not be
     * sent again after a server error, because the first one may have been carried out.
     */
    suspend fun <T> send(
        request: Request,
        accept: Set<Int> = emptySet(),
        repeatable: Boolean = true,
        read: (Response) -> T,
    ): T {
        var refreshed = false
        var tries = 0
        while (true) {
            val token = tokens.token()
            val reply = network { client.newCall(request.with(token)).await { r -> Reply.of(r, accept, read) } }
            when (reply) {
                is Reply.Ok -> return reply.value
                is Reply.Refused -> when {
                    reply.code == 401 && !refreshed -> { refreshed = true; tokens.invalidate(token) }
                    reply.mayRetry(repeatable) && ++tries < MAX_TRIES -> backoff(tries)
                    else -> throw reply.toException()
                }
            }
        }
    }

    /** For the player, which reads on its own thread and does its own retrying. The caller closes the response. */
    fun open(request: Request, accept: Set<Int>): Response = try {
        val token = runBlocking { tokens.token() }
        val response = openWith(token, request)
        if (response.code == 401) {
            response.close()
            runBlocking { tokens.invalidate(token) }
            openWith(runBlocking { tokens.token() }, request).orThrow(accept)
        } else response.orThrow(accept)
    } catch (e: InterruptedException) {
        throw InterruptedIOException().apply { initCause(e) }
    }

    private fun openWith(token: String, request: Request) = network { client.newCall(request.with(token)).execute() }

    private fun Response.orThrow(accept: Set<Int>): Response =
        if (isSuccessful || code in accept) this else throw use { Reply.Refused.of(it) }.toException()

    private fun Request.with(token: String) = newBuilder().header("Authorization", "Bearer $token").build()

    private inline fun <T> network(block: () -> T): T = try {
        block()
    } catch (e: DriveException) {
        throw e
    } catch (e: LocalReadException) {
        throw e
    } catch (e: InterruptedIOException) {
        // A timeout is one of these too; only a real interrupt must reach the player as such.
        if (Thread.currentThread().isInterrupted) throw e else throw e.asNoNetwork()
    } catch (e: IOException) {
        throw e.asNoNetwork()
    }

    private companion object { const val MAX_TRIES = 4 }
}

private fun IOException.asNoNetwork() =
    DriveException(BackupProblem.NO_NETWORK, "The connection to Drive failed", transient = true, cause = this)

private sealed interface Reply<out T> {
    class Ok<T>(val value: T) : Reply<T>

    class Refused(val code: Int, private val reason: String?) : Reply<Nothing> {
        private val rateLimited get() = code == 429 || code == 403 && reason in RATE_LIMITS

        fun mayRetry(repeatable: Boolean) = rateLimited || repeatable && code >= 500

        fun toException(): DriveException {
            val problem = when {
                code == 401 -> BackupProblem.NEEDS_SIGN_IN
                code == 403 && reason in FULL -> BackupProblem.DRIVE_FULL
                code == 403 && reason in NOT_SET_UP -> BackupProblem.NOT_CONFIGURED
                code == 403 && reason in NO_SCOPE -> BackupProblem.NEEDS_SIGN_IN
                else -> BackupProblem.OTHER
            }
            return DriveException(problem, "Drive answered $code ${reason.orEmpty()}".trim(), transient = rateLimited || code >= 500)
        }

        companion object {
            private val RATE_LIMITS = setOf("rateLimitExceeded", "userRateLimitExceeded", "sharingRateLimitExceeded")
            private val FULL = setOf("storageQuotaExceeded")
            private val NOT_SET_UP = setOf("accessNotConfigured", "SERVICE_DISABLED")
            private val NO_SCOPE = setOf("insufficientPermissions", "ACCESS_TOKEN_SCOPE_INSUFFICIENT")

            fun of(response: Response): Refused {
                val reason = runCatching {
                    json.decodeFromString(ErrorBody.serializer(), response.body.string()).error?.errors?.firstOrNull()?.reason
                }.getOrNull()
                return Refused(response.code, reason)
            }
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun <T> of(response: Response, accept: Set<Int>, read: (Response) -> T): Reply<T> =
            if (response.isSuccessful || response.code in accept) Ok(read(response)) else Refused.of(response)
    }
}

@Serializable private data class ErrorBody(val error: ErrorDetail? = null)
@Serializable private data class ErrorDetail(val errors: List<ErrorReason> = emptyList())
@Serializable private data class ErrorReason(val reason: String? = null)

/** Runs the call and [read]s the answer on OkHttp's thread; cancelling the coroutine cuts either one short. */
private suspend fun <T> Call.await(read: (Response) -> T): T = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
        override fun onResponse(call: Call, response: Response) = cont.finish(runCatching { response.use(read) })
    })
}

private fun <T> CancellableContinuation<T>.finish(result: Result<T>) = resumeWith(result)
