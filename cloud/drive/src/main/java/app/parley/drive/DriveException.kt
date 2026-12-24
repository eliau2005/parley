package app.parley.drive

import app.parley.core.BackupProblem
import java.io.IOException

/**
 * A Drive or sign-in call that did not succeed. [message] never holds names, numbers, file names or tokens.
 * [transient] means the same call may succeed in a moment.
 */
internal class DriveException(
    val problem: BackupProblem,
    message: String,
    val transient: Boolean = false,
    cause: Throwable? = null,
) : IOException(message, cause)

/** The phone's own file could not be read. Kept apart from network trouble, which looks the same to java.io. */
internal class LocalReadException(cause: Throwable?) : IOException("The recording on this phone cannot be read", cause)
