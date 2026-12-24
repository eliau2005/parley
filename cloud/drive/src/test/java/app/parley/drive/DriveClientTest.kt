package app.parley.drive

import app.parley.core.BackupProblem
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Status
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DriveClientTest {
    @get:Rule val dir = TemporaryFolder()
    private lateinit var bench: Bench
    private val drive get() = bench.drive

    @Before fun setUp() { bench = Bench(dir.root, authorizer = FakeAuthorizer("token-1", "token-2")) }
    @After fun tearDown() = drive.server.close()

    private fun failure(block: suspend () -> Unit) = assertThrows(DriveException::class.java) { runBlocking { block() } }

    @Test fun `a refused token is cleared and renewed once`() = runBlocking {
        drive.validToken = "token-2"
        assertEquals("me@example.com", bench.client.accountEmail())
        assertEquals(listOf("token-1"), bench.auth.cleared)
        assertEquals(2, drive.requests.size)
    }

    @Test fun `a token refused twice needs a sign-in`() {
        drive.validToken = "none"
        assertEquals(BackupProblem.NEEDS_SIGN_IN, failure { bench.client.accountEmail() }.problem)
        assertEquals(2, drive.requests.size)
    }

    @Test fun `busy answers are tried again`() = runBlocking {
        val answers = ArrayDeque(listOf(429 to "rateLimitExceeded", 503 to "backendError", 403 to "userRateLimitExceeded"))
        drive.intercept = { answers.removeFirstOrNull()?.let { (code, why) -> FakeDrive.error(code, why) } }
        assertEquals("me@example.com", bench.client.accountEmail())
        assertEquals(3, bench.backoffs)
    }

    @Test fun `retrying ends`() {
        drive.intercept = { FakeDrive.error(500, "backendError") }
        assertEquals(BackupProblem.OTHER, failure { bench.client.accountEmail() }.problem)
        assertEquals(4, drive.requests.size)
    }

    @Test fun `making a folder is not repeated after a server error`() {
        drive.intercept = { FakeDrive.error(500, "backendError") }
        failure { bench.client.createFolder(NewFile("x", DriveClient.FOLDER_TYPE, appProperties = emptyMap())) }
        assertEquals(1, drive.requests.size)
    }

    @Test fun `refusals are told apart`() {
        fun problem(reason: String): BackupProblem {
            drive.intercept = { FakeDrive.error(403, reason) }
            return failure { bench.client.accountEmail() }.problem
        }
        assertEquals(BackupProblem.DRIVE_FULL, problem("storageQuotaExceeded"))
        assertEquals(BackupProblem.NOT_CONFIGURED, problem("accessNotConfigured"))
        assertEquals(BackupProblem.NEEDS_SIGN_IN, problem("insufficientPermissions"))
        assertEquals(BackupProblem.OTHER, problem("appNotAuthorizedToFile"))
        assertEquals(0, bench.backoffs)
    }

    @Test fun `a lost connection is no network`() {
        drive.server.close()
        assertEquals(BackupProblem.NO_NETWORK, failure { bench.client.accountEmail() }.problem)
    }

    @Test fun `a page that is not JSON is an error and not an empty answer`() {
        drive.intercept = { FakeDrive.ok("<html>sign in to the hotel network</html>") }
        assertEquals(BackupProblem.OTHER, failure { bench.client.list("") }.problem)
    }

    @Test fun `lists every page`() = runBlocking {
        drive.pageSize = 2
        repeat(5) { drive.add("f$it", ByteArray(it), mapOf("k" to "v")) }
        assertEquals((0..4).map { "f$it" }, bench.client.list(DriveClient.hasProperty("k", "v")).map { it.id })
        assertEquals(3, drive.requests.size)
    }

    @Test fun `an incomplete search fails`() {
        drive.intercept = { FakeDrive.ok("""{"files":[],"incompleteSearch":true}""") }
        failure { bench.client.list("") }
    }

    @Test fun `a missing file is null`() = runBlocking { assertNull(bench.client.get("nope")) }

    @Test fun `sign-in failures are told apart`() {
        fun problem(code: Int, message: String = "") = ApiException(Status(code, message)).toDriveException().problem
        assertEquals(BackupProblem.NOT_CONFIGURED, problem(10))
        assertEquals(BackupProblem.NOT_CONFIGURED, problem(16, "[28444] Developer console is not set up correctly."))
        assertEquals(BackupProblem.NO_NETWORK, problem(7))
        assertEquals(BackupProblem.NEEDS_SIGN_IN, problem(16))
        assertEquals(BackupProblem.OTHER, problem(8))
    }

    @Test fun `no token is asked for without a connected account`() {
        bench.store.update { DriveMemory() }
        assertEquals(BackupProblem.NEEDS_SIGN_IN, failure { bench.client.accountEmail() }.problem)
        assertEquals(0, bench.auth.asked)
    }
}
