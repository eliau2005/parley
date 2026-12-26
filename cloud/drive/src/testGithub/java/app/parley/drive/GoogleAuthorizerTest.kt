package app.parley.drive

import app.parley.core.BackupProblem
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Status
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GoogleAuthorizerTest {
    @Test fun `sign-in failures are told apart`() {
        fun problem(code: Int, message: String = "") = ApiException(Status(code, message)).toDriveException().problem
        assertEquals(BackupProblem.NOT_CONFIGURED, problem(10))
        assertEquals(BackupProblem.NOT_CONFIGURED, problem(16, "[28444] Developer console is not set up correctly."))
        assertEquals(BackupProblem.NO_NETWORK, problem(7))
        assertEquals(BackupProblem.NEEDS_SIGN_IN, problem(16))
        assertEquals(BackupProblem.OTHER, problem(8))
    }
}
