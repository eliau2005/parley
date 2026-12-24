package app.parley.update

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
internal data class UpdateMemory(
    val etag: String? = null,
    val lastCheckedAt: Long? = null,
    /** GitHub asked not to be asked before this. */
    val askAfter: Long? = null,
    /** Newer than the installed app, or null. */
    val release: Release? = null,
    /** The release's file failed the checks. It is not downloaded again by itself, only when asked for by hand. */
    val rejected: Boolean = false,
)

/** What is known about the newest release, and its file. In a folder of its own: nothing else in Parley is ever touched. */
internal class UpdateStore(private val dir: File) {
    private val memoryFile = File(dir, "update.json")

    var memory: UpdateMemory = runCatching { Json.decodeFromString<UpdateMemory>(memoryFile.readText()) }.getOrDefault(UpdateMemory())
        private set

    /** The checked file. It gets this name only after every check. */
    val apk = File(dir, "parley.apk")

    /** Named after its content, so that the start of one release is never continued with the end of another. */
    fun part(release: Release) = File(dir, "${release.sha256}.part")

    fun save(change: (UpdateMemory) -> UpdateMemory) {
        memory = change(memory)
        dir.mkdirs()
        // Written aside first, so being killed here leaves the old file and not half a new one.
        val new = File(dir, "update.json.new")
        new.writeText(Json.encodeToString(memory))
        new.renameTo(memoryFile)
    }

    /** Removes downloaded files, except the unfinished one of [keep]. */
    fun clearFiles(keep: Release? = null) {
        val spared = keep?.let(::part)
        dir.listFiles().orEmpty().filter { it == apk || it.name.endsWith(".part") && it != spared }.forEach { it.delete() }
    }
}
