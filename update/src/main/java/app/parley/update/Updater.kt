package app.parley.update

import app.parley.core.AppUpdate
import app.parley.core.UpdateProblem
import app.parley.core.UpdateStage
import app.parley.core.UpdateState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** Finds, downloads and checks a newer release. Installs nothing. */
internal class Updater(
    private val releases: GitHubReleases,
    private val http: OkHttpClient,
    private val store: UpdateStore,
    private val apkCheck: ApkCheck,
    private val installedCode: Long,
    supported: Boolean,
    private val clock: Clock,
    private val freeSpace: () -> Long,
) {
    private val oneAtATime = Mutex()
    private val _state = MutableStateFlow(UpdateState(supported = supported))
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    init {
        // After an update the release that was known is the one now running, and its file is only taking up space.
        if (store.memory.release?.let { it.code <= installedCode } == true) {
            store.save { it.copy(release = null, etag = null) }
            store.clearFiles()
        }
        show()
    }

    /** Is there something to download without being asked again? */
    val wantsDownload get() = store.memory.run { release != null && !rejected } && _state.value.stage != UpdateStage.READY

    /** Did the last answer from GitHub come within [age]? A clock set back does not count as recent. */
    fun checkedWithin(age: Duration): Boolean =
        store.memory.lastCheckedAt?.let { Duration.between(Instant.ofEpochMilli(it), clock.instant()) in Duration.ZERO..age } == true

    /** Without a usable answer, what was known before stays. */
    suspend fun check() = oneAtATime.withLock {
        _state.update { it.copy(checking = true, problem = null) }
        var problem: UpdateProblem? = null
        try {
            problem = withContext(Dispatchers.IO) { ask() }
        } catch (_: IOException) {
            problem = UpdateProblem.NO_NETWORK
        } finally {
            show(problem)
        }
    }

    private suspend fun ask(): UpdateProblem? {
        val now = clock.instant()
        val askAfter = store.memory.askAfter?.let(Instant::ofEpochMilli)
        // Never more than a day ahead, unless the phone's clock was changed.
        if (askAfter != null && now < askAfter && askAfter <= now + Duration.ofDays(1)) return UpdateProblem.RATE_LIMITED
        when (val answer = releases.newest(store.memory.etag)) {
            is Answer.AskLater -> {
                store.save { it.copy(askAfter = answer.at.toEpochMilli()) }
                return UpdateProblem.RATE_LIMITED
            }
            Answer.Unchanged -> store.save { it.copy(lastCheckedAt = now.toEpochMilli(), askAfter = null) }
            is Answer.Newest -> {
                // A release that was withdrawn is no longer the newest one, so it goes away here together with its file.
                val newer = answer.release?.takeIf { it.code > installedCode }
                val sameFile = newer != null && newer.sha256 == store.memory.release?.sha256
                if (!sameFile) store.clearFiles(keep = newer)
                store.save { UpdateMemory(answer.etag, now.toEpochMilli(), null, newer, sameFile && it.rejected) }
            }
        }
        return null
    }

    /** Continues where an earlier try stopped. Throws [IOException] when it is worth going on later. */
    suspend fun download() = oneAtATime.withLock {
        val release = store.memory.release ?: return@withLock
        if (_state.value.stage == UpdateStage.READY) return@withLock
        var problem: UpdateProblem? = null
        try {
            _state.update { it.copy(stage = UpdateStage.DOWNLOADING, problem = null) }
            problem = withContext(Dispatchers.IO) { fetch(release) }
        } catch (e: IOException) {
            problem = UpdateProblem.NO_NETWORK
            throw e
        } finally {
            show(problem)
        }
    }

    private suspend fun fetch(release: Release): UpdateProblem? {
        val part = store.part(release)
        part.parentFile?.mkdirs()
        if (part.length() > release.bytes) part.delete()
        val have = part.length()
        // Android's installer makes its own copy, so there must be room for two.
        if (freeSpace() < 2 * release.bytes - have) return UpdateProblem.NO_SPACE
        if (have < release.bytes && !receive(release, part, have)) {
            // The file is gone: the release was withdrawn. The next check says what is newest now.
            store.clearFiles()
            store.save { it.copy(release = null, etag = null) }
            return null
        }
        if (part.length() < release.bytes) throw IOException("The connection ended early")
        val problem = if (sha256(part) != release.sha256) UpdateProblem.NOT_VERIFIED else apkCheck.problem(part)
        if (problem != null) {
            part.delete()
            store.save { it.copy(rejected = true) }
            return problem
        }
        store.save { it.copy(rejected = false) }
        if (!part.renameTo(store.apk)) return UpdateProblem.OTHER
        return null
    }

    /** False when the file is not there any more. */
    private suspend fun receive(release: Release, part: File, have: Long): Boolean {
        val request = Request.Builder().url(release.url).header("User-Agent", "Parley")
            .apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        return http.fetch(request) { response ->
            if (response.code == 404 || response.code == 410) return@fetch false
            if (response.code == 416) part.delete()
            if (!response.isSuccessful) throw IOException("The download answered ${response.code}")
            val resumed = response.code == 206
            var total = if (resumed) have else 0
            FileOutputStream(part, resumed).use { out ->
                val source = response.body.byteStream()
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = source.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    total += n
                    if (total > release.bytes) break
                    _state.update { it.copy(percent = (total * 100 / release.bytes).toInt()) }
                }
                out.fd.sync()
            }
            true
        }
    }

    /** The downloaded file, looked at once more now; null when it is not good, and then it is gone. */
    suspend fun checkedApk(): File? = oneAtATime.withLock {
        withContext(Dispatchers.IO) {
            val release = store.memory.release ?: return@withContext null
            if (!store.apk.exists()) { show(UpdateProblem.OTHER); return@withContext null }
            val problem = if (sha256(store.apk) != release.sha256) UpdateProblem.NOT_VERIFIED else apkCheck.problem(store.apk)
            if (problem != null) { store.clearFiles(); show(problem) }
            store.apk.takeIf { problem == null }
        }
    }

    fun report(problem: UpdateProblem?) = _state.update { it.copy(problem = problem) }

    private fun show(problem: UpdateProblem? = null) {
        val release = store.memory.release
        _state.value = UpdateState(
            supported = _state.value.supported,
            update = release?.let { AppUpdate(it.version, it.notes, it.bytes) },
            stage = if (release != null && store.apk.length() == release.bytes) UpdateStage.READY else UpdateStage.AVAILABLE,
            lastCheckedAt = store.memory.lastCheckedAt?.let(Instant::ofEpochMilli),
            problem = problem,
        )
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
