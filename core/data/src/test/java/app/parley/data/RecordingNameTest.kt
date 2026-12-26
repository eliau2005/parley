package app.parley.data

import app.parley.core.CallApp
import app.parley.core.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class RecordingNameTest {
    private fun parse(rest: String) = RecordingName.parse("20261217_152834_$rest.ogg")

    @Test fun `plain phone call`() {
        assertEquals(
            RecordingName(LocalDateTime.of(2026, 12, 17, 15, 28, 34), Direction.INCOMING, CallApp.PHONE, null),
            parse("in"),
        )
        assertEquals(Direction.OUTGOING, parse("out")?.direction)
    }

    @Test fun `every app, with and without a caller`() {
        val apps = mapOf(
            "whatsapp" to CallApp.WHATSAPP, "whatsapp_business" to CallApp.WHATSAPP_BUSINESS,
            "whatsappbusiness" to CallApp.WHATSAPP_BUSINESS, "telegram" to CallApp.TELEGRAM, "viber" to CallApp.VIBER,
            "signal" to CallApp.SIGNAL, "messenger" to CallApp.MESSENGER, "meet" to CallApp.MEET,
            "voice" to CallApp.GOOGLE_VOICE, "zoom" to CallApp.ZOOM, "teams" to CallApp.TEAMS,
        )
        apps.forEach { (key, app) ->
            assertEquals(key, app to null, parse("in_$key")?.let { it.app to it.caller })
            assertEquals(key, app to "דנה כהן", parse("out_${key}_דנה_כהן")?.let { it.app to it.caller })
        }
        assertEquals(CallApp.WHATSAPP, parse("in_WhatsApp")?.app)
    }

    @Test fun `caller of a phone call`() {
        assertEquals("+972521234567", parse("in_+972521234567")?.caller)
        // Begins like an app but is a name.
        assertEquals(CallApp.PHONE to "Meetal", parse("in_Meetal")?.let { it.app to it.caller })
    }

    @Test fun `other files are not recordings`() {
        listOf(
            "", "a.ogg", "20261217_152834_in.mp3", "20261217_152834_in (1).ogg", "20261317_152834_in.ogg",
            "20261217_256000_in.ogg", "20261217-152834_in.ogg", "20261217_152834.ogg", "20261217_152834_up.ogg",
        ).forEach { assertNull(it, RecordingName.parse(it)) }
    }

    private fun RecordingName?.who() = this?.let { it.caller to it.number }

    @Test fun `SKVALEX, by its usual pattern`() {
        assertEquals(
            RecordingName(LocalDateTime.of(2026, 12, 17, 15, 28, 34), Direction.UNKNOWN, CallApp.PHONE, "Dana", "+972521234567"),
            RecordingName.parse("[Dana]_[+972521234567]_2026-12-17_15-28-34.m4a"),
        )
        val time = "2026-12-17_15-28-34"
        assertEquals("with the star itself", "Dana" to "0521234567", RecordingName.parse("[Dana]*[0521234567]*$time.mp3").who())
        assertEquals("with nothing between", "דנה כהן" to "0521234567", RecordingName.parse("[דנה כהן][0521234567]$time.ogg").who())
        assertEquals("Dana [work]" to "0521234567", RecordingName.parse("[Dana [work]]_[0521234567]_$time.wav").who())
        assertEquals("only a number", "0521234567" to null, RecordingName.parse("[0521234567]_$time.flac").who())
        assertEquals("only a name", "Dana" to null, RecordingName.parse("[Dana]_$time.amr").who())
        assertEquals("nobody", null to null, RecordingName.parse("$time.opus").who())
        listOf("$time.txt", "Dana_$time.m4a", "2026-13-17_15-28-34.m4a").forEach { assertNull(it, RecordingName.parse(it)) }
    }

    @Test fun `Samsung, in any language`() {
        assertEquals(
            RecordingName(LocalDateTime.of(2026, 12, 17, 15, 28, 34), Direction.UNKNOWN, CallApp.PHONE, "Dana Cohen"),
            RecordingName.parse("Call recording Dana Cohen_261217_152834.m4a"),
        )
        fun caller(text: String) = RecordingName.parse("${text}_261217_152834.m4a")!!.caller
        assertEquals("+972521234567", caller("Call recording +972521234567"))
        assertEquals("홍길동", caller("통화 녹음 홍길동"))
        assertEquals("052-1234567", caller("הקלטת שיחה 052-1234567"))
        assertNull("where the name begins is not known", caller("הקלטת שיחה דנה"))
        listOf("Voice 001.m4a", "Call recording Dana_261317_152834.m4a", "Call recording Dana_261217_152834.txt")
            .forEach { assertNull(it, RecordingName.parse(it)) }
    }

    @Test fun `vivo, with a name or a number`() {
        assertEquals(
            RecordingName(LocalDateTime.of(2026, 12, 17, 15, 28, 34), Direction.UNKNOWN, CallApp.PHONE, "דנה כהן"),
            RecordingName.parse("דנה כהן_20261217_152834.m4a"),
        )
        assertEquals("0521234567", RecordingName.parse("0521234567_20261217_152834.mp3")?.caller)
        assertEquals("Dana_work", RecordingName.parse("Dana_work_20261217_152834.wav")?.caller)
        listOf("20261217_152834.m4a", "Dana_20261317_152834.m4a", "Dana_20261217_152834.txt", "Dana_20261217_152834 (1).m4a")
            .forEach { assertNull(it, RecordingName.parse(it)) }
    }

    @Test fun `a name like vivo's is a call only in the folder for calls`() {
        val name = "Dana_20261217_152834.m4a"
        assertTrue(RecordingName.isCall(name, "Recordings/Record/Call"))
        assertTrue(RecordingName.isCall(name, "Call"))
        listOf("Recordings/Record", "Recordings/Call/Other", "Music/MyCall", "").forEach { assertFalse(it, RecordingName.isCall(name, it)) }
        assertTrue("others are known anywhere", RecordingName.isCall("Call recording Dana_261217_152834.m4a", "Music"))
        assertFalse(RecordingName.isCall("Song.mp3", "Recordings/Record/Call"))
    }

    @Test fun `direction from the folder`() {
        assertEquals(Direction.INCOMING, RecordingName.directionOf("CallRecorder/Incoming"))
        assertEquals(Direction.OUTGOING, RecordingName.directionOf("CallRecorder/outgoing/Dana"))
        assertEquals("the innermost", Direction.OUTGOING, RecordingName.directionOf("incoming/outgoing"))
        assertEquals(Direction.UNKNOWN, RecordingName.directionOf("Recordings/Call"))
        assertEquals(Direction.UNKNOWN, RecordingName.directionOf(""))
    }
}
