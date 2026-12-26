package app.parley.drive

import app.parley.core.CallApp
import app.parley.core.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class RecordingFileTest {
    private val zone = ZoneId.of("Asia/Jerusalem")

    private fun stored(props: Map<String, String>) = DriveFile("f", 5, "m", false, "2026-12-01T10:00:00Z", props)

    @Test fun `file names sort by date and can be read`() {
        assertEquals("2026-12-10 11-30-00 · WhatsApp incoming · Dana · 0521234567 · 00-58.ogg", RecordingFile.fileName(recording(), zone))
        val unknown = recording(name = null, number = null).copy(app = CallApp.PHONE, durationMs = 3_700_000)
        assertEquals("2026-12-10 11-30-00 · incoming · Unknown · 01-01-40.ogg", RecordingFile.fileName(unknown, zone))
        assertEquals("a-b-c · 0521234567", RecordingFile.folderName(recording(name = "a/b\nc")))
        assertEquals("Unknown", RecordingFile.folderName(unknown))
    }

    @Test fun `long Hebrew and emoji text fits Drive's limit and comes back whole`() {
        val id = "20261210_113000_in_whatsapp_" + "שלום😀".repeat(12) + ".ogg"
        val original = recording(id, name = "אבגדה😀 ".repeat(15).trim())
        val props = RecordingFile.properties(original)
        assertTrue(props.all { (k, v) -> (k + v).toByteArray().size <= 124 })
        assertTrue(props.size <= 30)
        val back = RecordingFile.toRecording(stored(props))!!
        assertEquals(original.id to original.contactName, back.id to back.contactName)
        assertEquals(id, RecordingFile.recordingId(stored(props)))
    }

    @Test fun `a file without what a row needs makes no row`() {
        val props = RecordingFile.properties(recording())
        listOf("parley_id", "parley_start", "parley_dir").forEach { assertNull(RecordingFile.toRecording(stored(props - it))) }
        assertNull(RecordingFile.toRecording(stored(props).copy(size = null)))
        assertEquals(CallApp.OTHER, RecordingFile.toRecording(stored(props + ("parley_app" to "NEW_APP")))!!.app)
    }

    @Test fun `other formats keep their ending and type, and an unknown direction stays unknown`() {
        val call = recording("Call recording Dana_261210_113000.M4A").copy(app = CallApp.PHONE, direction = Direction.UNKNOWN)
        assertEquals("2026-12-10 11-30-00 · call · Dana · 0521234567 · 00-58.m4a", RecordingFile.fileName(call, zone))
        assertEquals("audio/mp4", RecordingFile.of(call, "folder", zone).mimeType)
        assertEquals(Direction.UNKNOWN, RecordingFile.toRecording(stored(RecordingFile.properties(call)))!!.direction)
    }
}
