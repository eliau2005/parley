package app.parley.data

import app.parley.core.CallApp
import app.parley.core.Direction
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** What a recording's file name says. [caller] is a name or number the recorder put there, if any. */
internal data class JemRecName(
    val startedAt: LocalDateTime,
    val direction: Direction,
    val app: CallApp,
    val caller: String?,
) {
    companion object {
        private val NAME = Regex("""(\d{14})_(in|out)(?:_(.+))?\.ogg""")
        private val TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

        // Longer names first: "whatsapp" is also the beginning of "whatsapp_business".
        private val APPS = listOf(
            "whatsapp_business" to CallApp.WHATSAPP_BUSINESS, "whatsappbusiness" to CallApp.WHATSAPP_BUSINESS,
            "whatsapp" to CallApp.WHATSAPP, "telegram" to CallApp.TELEGRAM, "viber" to CallApp.VIBER,
            "signal" to CallApp.SIGNAL, "messenger" to CallApp.MESSENGER, "meet" to CallApp.MEET,
            "voice" to CallApp.GOOGLE_VOICE, "zoom" to CallApp.ZOOM, "teams" to CallApp.TEAMS,
        )

        /** Null for a file that is not one of the recorder's. */
        fun parse(fileName: String): JemRecName? {
            if (fileName.getOrNull(8) != '_') return null
            val (time, direction, rest) = NAME.matchEntire(fileName.removeRange(8, 9))?.destructured ?: return null
            val startedAt = runCatching { LocalDateTime.parse(time, TIME) }.getOrNull() ?: return null
            val app = APPS.firstOrNull { (key, _) ->
                rest.equals(key, ignoreCase = true) || rest.startsWith("${key}_", ignoreCase = true)
            }
            return JemRecName(
                startedAt = startedAt,
                direction = if (direction == "in") Direction.INCOMING else Direction.OUTGOING,
                app = app?.second ?: CallApp.PHONE,
                caller = rest.drop(app?.first?.length ?: 0).replace('_', ' ').trim().ifEmpty { null },
            )
        }
    }
}
