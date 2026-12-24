package app.parley.speech.work

import java.io.File
import java.security.MessageDigest

/** Finished parts of a transcription, so that being stopped half way through a long call does not mean starting again. */
internal interface Scratch {
    fun get(name: String): ByteArray?
    fun put(name: String, bytes: ByteArray)
}

/** [name]'s saved result, or [compute]'s, which is then saved. */
internal inline fun <T> Scratch.saved(name: String, write: (T) -> ByteArray, read: (ByteArray) -> T, compute: () -> T): T {
    get(name)?.let { bytes -> runCatching { read(bytes) }.getOrNull()?.let { return it } }
    return compute().also { put(name, write(it)) }
}

/** One directory per recording, private to the app and outside Android backup. */
internal class ScratchStore(private val root: File) {

    /** [onSaved] hears of every new part: proof that the work is getting somewhere. */
    fun open(recordingId: String, onSaved: () -> Unit): Scratch = object : Scratch {
        private val dir = dir(recordingId)

        override fun get(name: String): ByteArray? = File(dir, name).takeIf { it.exists() }?.readBytes()

        override fun put(name: String, bytes: ByteArray) {
            dir.mkdirs()
            val part = File(dir, "$name.part")
            part.writeBytes(bytes)
            part.renameTo(File(dir, name))
            onSaved()
        }
    }

    fun clear(recordingId: String) { dir(recordingId).deleteRecursively() }

    fun clearAll() { root.deleteRecursively() }

    /** File names carry callers' names, so directories are named by hash. */
    private fun dir(recordingId: String) = File(root, sha256(recordingId.toByteArray()).take(32))
}

internal fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
