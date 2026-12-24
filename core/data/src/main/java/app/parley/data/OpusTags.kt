package app.parley.data

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads the caller that the recorder writes into messenger recordings, as the OpusTags field JEMREC_CALLER. */
internal object OpusTags {
    /** Enough of the file to hold the tags, which sit in the second Ogg page. */
    const val HEAD_BYTES = 64 * 1024

    private const val MAGIC = "OpusTags"
    private const val FIELD = "JEMREC_CALLER="

    /** RFC 7845: magic, vendor length and vendor, field count, then a length and "NAME=value" for each field. */
    fun caller(head: ByteArray): String? {
        val magic = String(head, Charsets.ISO_8859_1).indexOf(MAGIC)
        if (magic < 0) return null
        val data = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        data.position(magic + MAGIC.length)
        data.chunk() ?: return null // vendor
        if (data.remaining() < 4) return null
        repeat(data.getInt()) {
            val field = String(data.chunk() ?: return null, Charsets.UTF_8)
            if (field.startsWith(FIELD, ignoreCase = true)) return field.drop(FIELD.length).trim().ifEmpty { null }
        }
        return null
    }

    /** A length and that many bytes, or null when the length cannot be true. */
    private fun ByteBuffer.chunk(): ByteArray? {
        if (remaining() < 4) return null
        val length = getInt()
        if (length !in 0..remaining()) return null
        return ByteArray(length).also(::get)
    }
}
