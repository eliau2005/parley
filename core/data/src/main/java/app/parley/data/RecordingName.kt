package app.parley.data

import app.parley.core.AudioFormats
import app.parley.core.CallApp
import app.parley.core.Direction
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** What a recording's file name says, for each of the recorders Parley knows. */
internal data class RecordingName(
    val startedAt: LocalDateTime,
    val direction: Direction,
    val app: CallApp,
    /** A name or number the recorder put there, if any. */
    val caller: String?,
    /** The number, when the recorder wrote it next to the name. */
    val number: String? = null,
) {
    companion object {
        /** Null for a file that is not a recorder's. */
        fun parse(fileName: String): RecordingName? = byNameAlone(fileName) ?: vivo(fileName)

        /** Whether a file found in [folder] is a call. Other apps name files as vivo does, so there the folder has to agree. */
        fun isCall(fileName: String, folder: String): Boolean = byNameAlone(fileName) != null ||
            (folder.substringAfterLast('/').equals(VIVO_FOLDER, ignoreCase = true) && vivo(fileName) != null)

        private fun byNameAlone(fileName: String) = jemRec(fileName) ?: skvalex(fileName) ?: samsung(fileName)

        /** By the innermost folder that says it: SKVALEX keeps incoming and outgoing calls apart. */
        fun directionOf(folder: String): Direction =
            folder.split('/').asReversed().firstNotNullOfOrNull { FOLDERS[it.lowercase()] } ?: Direction.UNKNOWN

        private val FOLDERS = mapOf(
            "incoming" to Direction.INCOMING, "in" to Direction.INCOMING, "נכנסות" to Direction.INCOMING, "נכנסת" to Direction.INCOMING,
            "outgoing" to Direction.OUTGOING, "out" to Direction.OUTGOING, "יוצאות" to Direction.OUTGOING, "יוצאת" to Direction.OUTGOING,
        )

        private val JEMREC = Regex("""(\d{8}_\d{6})_(in|out)(?:_(.+))?\.ogg""")
        private val JEMREC_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

        // Longer names first: "whatsapp" is also the beginning of "whatsapp_business".
        private val APPS = listOf(
            "whatsapp_business" to CallApp.WHATSAPP_BUSINESS, "whatsappbusiness" to CallApp.WHATSAPP_BUSINESS,
            "whatsapp" to CallApp.WHATSAPP, "telegram" to CallApp.TELEGRAM, "viber" to CallApp.VIBER,
            "signal" to CallApp.SIGNAL, "messenger" to CallApp.MESSENGER, "meet" to CallApp.MEET,
            "voice" to CallApp.GOOGLE_VOICE, "zoom" to CallApp.ZOOM, "teams" to CallApp.TEAMS,
        )

        private fun jemRec(fileName: String): RecordingName? {
            val (time, direction, rest) = JEMREC.matchEntire(fileName)?.destructured ?: return null
            val app = APPS.firstOrNull { (key, _) ->
                rest.equals(key, ignoreCase = true) || rest.startsWith("${key}_", ignoreCase = true)
            }
            return RecordingName(
                startedAt = JEMREC_TIME.read(time) ?: return null,
                direction = if (direction == "in") Direction.INCOMING else Direction.OUTGOING,
                app = app?.second ?: CallApp.PHONE,
                caller = rest.drop(app?.first?.length ?: 0).replace('_', ' ').trim().ifEmpty { null },
            )
        }

        /**
         * Its usual pattern is `%type%/[%name%]_[%number%]_%time(yyyy-MM-dd_HH-mm-ss)%`, the type being a folder for each
         * direction. Either part can be missing, and what stands between them may differ.
         */
        private val SKVALEX = Regex(
            """(?:\[(.*?)][*_ -]*)??(?:\[([^\[\]]*)][*_ -]*)?(\d{4}-\d\d-\d\d_\d\d-\d\d-\d\d)\.(\w+)""",
        )
        private val SKVALEX_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")

        private fun skvalex(fileName: String): RecordingName? {
            val (first, last, time, ending) = SKVALEX.matchEntire(fileName)?.destructured ?: return null
            if (!AudioFormats.isKnown(ending)) return null
            return RecordingName(
                startedAt = SKVALEX_TIME.read(time) ?: return null,
                direction = Direction.UNKNOWN,
                app = CallApp.PHONE,
                caller = first.ifBlank { last }.trim().ifEmpty { null },
                number = last.trim().takeIf { first.isNotBlank() && it.isNotEmpty() },
            )
        }

        /** `Call recording Dana_261217_152834.m4a`, beginning in the language of the phone. The direction is not there. */
        private val SAMSUNG = Regex("""(.+)_(\d{6}_\d{6})\.(?:m4a|amr)""", RegexOption.IGNORE_CASE)
        private val SAMSUNG_TIME = DateTimeFormatter.ofPattern("yyMMdd_HHmmss")
        private val SAMSUNG_BEGINNINGS = listOf("Call recording", "통화 녹음")
        private val NUMBER_AT_END = Regex("""(?:^|\s)(\+?\d[\d ()-]{5,}\d)$""")

        private fun samsung(fileName: String): RecordingName? {
            val (text, time) = SAMSUNG.matchEntire(fileName)?.destructured ?: return null
            val beginning = SAMSUNG_BEGINNINGS.find { text.startsWith(it, ignoreCase = true) }
            return RecordingName(
                startedAt = SAMSUNG_TIME.read(time) ?: return null,
                direction = Direction.UNKNOWN,
                app = CallApp.PHONE,
                // In a language not listed, where the name begins cannot be told; a number can.
                caller = if (beginning != null) text.drop(beginning.length).trim().ifEmpty { null }
                else NUMBER_AT_END.find(text)?.groupValues?.get(1),
            )
        }

        /** `Dana_20261217_152834.m4a`, or the number in place of the name. The direction is not there. */
        private val VIVO = Regex("""(.+)_(\d{8}_\d{6})\.(?:m4a|mp3|wav)""", RegexOption.IGNORE_CASE)
        private val VIVO_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
        private const val VIVO_FOLDER = "Call"

        private fun vivo(fileName: String): RecordingName? {
            val (caller, time) = VIVO.matchEntire(fileName)?.destructured ?: return null
            return RecordingName(
                startedAt = VIVO_TIME.read(time) ?: return null,
                direction = Direction.UNKNOWN,
                app = CallApp.PHONE,
                caller = caller.trim().ifEmpty { null },
            )
        }

        private fun DateTimeFormatter.read(time: String) = runCatching { LocalDateTime.parse(time, this) }.getOrNull()
    }
}
