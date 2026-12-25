package app.parley.speech.models

import app.parley.core.ModelFile
import app.parley.core.ModelState
import app.parley.speech.fetch
import app.parley.speech.work.hex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * The model files on this phone. A download continues where it stopped, also after the app was killed, and a file gets its
 * real name only once its checksum is right.
 */
internal class ModelStore(
    private val dir: File,
    private val client: OkHttpClient,
    /** Those that are needed. */
    files: List<ModelFile>,
    private val freeSpace: () -> Long = { dir.usableSpace },
    /** A file that was fine has gone bad and was deleted. */
    private val onDamaged: () -> Unit = {},
) {
    @Volatile var files = files
        private set
    private val totalBytes get() = files.sumOf { it.bytes }

    private val _state = MutableStateFlow<ModelState>(if (complete()) ModelState.Ready else ModelState.Missing)
    val state: StateFlow<ModelState> = _state

    private val lock = Mutex()
    /** Checked once per process: hashing 100 MB for every call would be waste. */
    private var verified = false

    private val _onPhone = MutableStateFlow(onDisk())
    /** How much of what is needed is here, as of the last change. */
    val bytesOnPhone: StateFlow<Long> = _onPhone

    fun file(model: ModelFile) = File(dir, model.path)
    private fun part(model: ModelFile) = File(dir, model.path + ".part")

    /** From now on [files] are needed, and [unwanted] ones are deleted. Waits for a download to end, so cancel that first. */
    suspend fun choose(files: List<ModelFile>, unwanted: List<ModelFile> = emptyList()) = lock.withLock {
        if (files.map { it.path } != this.files.map { it.path }) verified = false
        this.files = files
        for (model in unwanted) {
            file(model).delete()
            part(model).delete()
            // Succeeds only when it is empty, and never for the main folder.
            if ('/' in model.path) file(model).parentFile?.delete()
        }
        settle(if (complete()) ModelState.Ready else ModelState.Missing)
    }

    private fun settle(state: ModelState) {
        _onPhone.value = onDisk()
        _state.value = state
    }
    private fun complete() = files.all { file(it).length() == it.bytes }

    /** A download was asked for and may still be waiting for a network. */
    fun markWaiting() {
        if (_state.value != ModelState.Ready) _state.value = ModelState.Downloading(onDisk(), totalBytes)
    }

    fun markCancelled() {
        if (_state.value is ModelState.Downloading) settle(ModelState.Missing)
    }

    fun markFailed(detail: String) { _state.value = ModelState.Failed(detail) }

    /**
     * Gets whatever is missing. Throws [IOException] when the network failed and it is worth going on later; any other
     * trouble ends in [ModelState.Failed] with one of the reasons in the companion object.
     */
    suspend fun download(): Boolean = lock.withLock {
        dir.mkdirs()
        _state.value = ModelState.Downloading(onDisk(), totalBytes)
        if (freeSpace() < totalBytes - onDisk() + SPARE_BYTES) return fail(NO_SPACE)
        for (model in files) {
            if (file(model).length() == model.bytes) continue
            // A second try from the start, in case the first was damaged on the way or continued a damaged part.
            val fetched = try { fetch(model) || fetch(model) } catch (e: HttpFailure) { return fail("http ${e.status}") }
            if (!fetched) return fail(BAD_CHECKSUM)
        }
        verified = true
        settle(ModelState.Ready)
        true
    }

    private fun fail(detail: String): Boolean {
        markFailed(detail)
        return false
    }

    /** True once the file is in place; false when what arrived was not the right file. */
    private suspend fun fetch(model: ModelFile): Boolean {
        val part = part(model)
        part.parentFile?.mkdirs()
        if (part.length() > model.bytes) part.delete()
        if (part.length() < model.bytes) {
            val have = part.length()
            val request = Request.Builder().url(model.url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
            client.fetch(request) { response ->
                if (!response.isSuccessful) {
                    if (response.code >= 500 || response.code == 429) throw IOException("HTTP ${response.code}")
                    if (response.code == 416) { part.delete(); return@fetch }
                    throw HttpFailure(response.code)
                }
                val resumed = response.code == 206
                val before = onDisk() - part.length() + if (resumed) have else 0
                FileOutputStream(part, resumed).use { out ->
                    val source = response.body.byteStream()
                    val buffer = ByteArray(1 shl 16)
                    var got = 0L
                    while (true) {
                        val n = source.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        got += n
                        if ((if (resumed) have else 0) + got > model.bytes) break
                        _state.value = ModelState.Downloading(before + got, totalBytes)
                    }
                    out.fd.sync()
                }
            }
            if (part.length() in 1 until model.bytes) throw IOException("The connection ended early")
        }
        if (part.length() == model.bytes && sha256(part) == model.sha256) return part.renameTo(file(model))
        part.delete()
        return false
    }

    /** Are the files whole? A damaged one is deleted, so that the next download brings it back. */
    suspend fun verify(): Boolean = lock.withLock {
        if (verified) return complete()
        if (!complete()) {
            if (_state.value == ModelState.Ready) settle(ModelState.Missing)
            return false
        }
        val damaged = files.filter { sha256(file(it)) != it.sha256 }
        damaged.forEach { file(it).delete() }
        verified = damaged.isEmpty()
        if (!verified) {
            settle(ModelState.Missing)
            onDamaged()
        }
        verified
    }

    suspend fun delete() = lock.withLock {
        dir.deleteRecursively()
        verified = false
        settle(ModelState.Missing)
    }

    private fun onDisk() = files.sumOf { if (file(it).length() == it.bytes) it.bytes else part(it).length() }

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
        return digest.digest().hex()
    }

    private class HttpFailure(val status: Int) : Exception()

    companion object {
        const val NO_SPACE = "storage"
        const val BAD_CHECKSUM = "checksum"
        const val NO_NETWORK = "network"
        private const val SPARE_BYTES = 50L * 1024 * 1024
    }
}
