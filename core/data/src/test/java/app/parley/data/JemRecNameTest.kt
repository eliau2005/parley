package app.parley.data

import app.parley.core.CallApp
import app.parley.core.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class JemRecNameTest {
    private fun parse(rest: String) = JemRecName.parse("20261217_152834_$rest.ogg")

    @Test fun `plain phone call`() {
        assertEquals(
            JemRecName(LocalDateTime.of(2026, 12, 17, 15, 28, 34), Direction.INCOMING, CallApp.PHONE, null),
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
        ).forEach { assertNull(it, JemRecName.parse(it)) }
    }
}
