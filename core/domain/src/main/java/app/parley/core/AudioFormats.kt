package app.parley.core

/** What call recorders save, by the ending of the file name. */
object AudioFormats {
    private const val USUAL = "ogg"
    private val TYPES = mapOf(
        USUAL to "audio/ogg", "opus" to "audio/ogg", "m4a" to "audio/mp4", "mp3" to "audio/mpeg", "wav" to "audio/wav",
        "flac" to "audio/flac", "aac" to "audio/aac", "amr" to "audio/amr",
    )

    fun isKnown(ending: String) = ending.lowercase() in TYPES

    /** Without the dot. A name that does not tell is taken for the most common format. */
    fun endingOf(fileName: String): String = fileName.substringAfterLast('.', "").lowercase().takeIf(TYPES::containsKey) ?: USUAL

    fun typeOf(fileName: String): String = TYPES.getValue(endingOf(fileName))
}
