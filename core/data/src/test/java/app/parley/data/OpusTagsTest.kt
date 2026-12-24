package app.parley.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class OpusTagsTest {
    @Test fun `finds the caller among other fields`() {
        assertEquals("דנה כהן", OpusTags.caller(opusHead("TITLE=x", "JEMREC_CALLER= דנה כהן ", "DATE=2026")))
    }

    @Test fun `no caller`() {
        assertNull(OpusTags.caller(opusHead()))
        assertNull(OpusTags.caller(opusHead("TITLE=JEMREC_CALLER=x")))
        assertNull(OpusTags.caller(opusHead("JEMREC_CALLER= ")))
        assertNull(OpusTags.caller(ByteArray(0)))
        assertNull(OpusTags.caller("not an ogg file".toByteArray()))
    }

    @Test fun `cut off anywhere`() {
        val whole = opusHead("TITLE=x", "JEMREC_CALLER=Dana")
        for (length in 0 until whole.size) assertNull(OpusTags.caller(whole.copyOf(length)))
    }

    @Test fun `impossible lengths`() {
        val vendorLength = "OggS....OpusHead....OggS....OpusTags".length
        listOf(vendorLength, vendorLength + 4 + "encoder".length + 4).forEach { at ->
            listOf(0xFF.toByte(), 0x7F.toByte()).forEach { high ->
                val bytes = opusHead("JEMREC_CALLER=Dana")
                bytes[at + 3] = high
                assertNull(OpusTags.caller(bytes))
            }
        }
    }

    @Test fun `random damage never throws`() {
        val random = Random(1)
        repeat(5_000) {
            val bytes = opusHead("TITLE=x", "JEMREC_CALLER=Dana")
            repeat(4) { bytes[random.nextInt(bytes.size)] = random.nextInt().toByte() }
            OpusTags.caller(bytes)
        }
    }
}
