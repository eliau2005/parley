package app.parley.fake

import app.parley.core.CallApp
import app.parley.core.Direction
import app.parley.core.Engine
import app.parley.core.Recording
import app.parley.core.RemoteCopy
import app.parley.core.Speaker
import app.parley.core.Transcript
import app.parley.core.TranscriptStatus
import app.parley.core.Turn
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Invented people, numbers and conversations. */
object SampleData {
    private val today: LocalDate = LocalDate.now()

    private fun at(daysAgo: Long, time: String): Instant =
        today.minusDays(daysAgo).atTime(LocalTime.parse(time)).atZone(ZoneId.systemDefault()).toInstant()

    private fun call(
        id: Int, daysAgo: Long, time: String, who: Pair<String?, String?>, direction: Direction, app: CallApp,
        seconds: Long, status: TranscriptStatus, onPhone: Boolean = true, inDrive: Boolean = true,
    ) = Recording(
        id = "call-$id.ogg", startedAt = at(daysAgo, time), direction = direction, app = app, contactName = who.first, number = who.second,
        durationMs = seconds * 1000, sizeBytes = seconds * 4_100, localUri = if (onPhone) "content://media/audio/$id" else null,
        remote = if (inDrive) RemoteCopy("drive-$id", "md5-$id", seconds * 4_100, at(daysAgo, "23:00")) else null,
        transcriptStatus = status,
    )

    /** The same calls in the [language] of whoever made them: "he", or English for any other. */
    fun calls(language: String): List<Recording> {
        fun say(english: String, hebrew: String) = if (language == "he") hebrew else english
        val friend = say("Emma Clarke", "נועה ברק") to say("+12025550101", "0520000001")
        val brother = say("Liam Novak", "איתי שגב") to say("+12025550104", "0540000004")
        val colleague = say("Daniel Hart", "דניאל הרט") to say("+442079460003", "0730000003")
        val dentist = say("Riverside Dental", "מרפאת השיניים אלמוג") to say("+12025550106", "035000006")
        return listOf(
            call(1, 0, "14:32", friend, Direction.INCOMING, CallApp.PHONE, 94, TranscriptStatus.DONE),
            call(2, 0, "11:05", null to say("+12025550102", "0730000002"), Direction.OUTGOING, CallApp.PHONE, 412, TranscriptStatus.RUNNING, inDrive = false),
            call(3, 0, "09:18", colleague, Direction.INCOMING, CallApp.WHATSAPP, 1_265, TranscriptStatus.QUEUED, inDrive = false),
            call(4, 1, "19:47", brother, Direction.OUTGOING, CallApp.TELEGRAM, 187, TranscriptStatus.DONE),
            call(5, 1, "13:02", null to null, Direction.INCOMING, CallApp.PHONE, 23, TranscriptStatus.NO_SPEECH),
            call(6, 6, "17:26", dentist, Direction.OUTGOING, CallApp.PHONE, 156, TranscriptStatus.DONE, onPhone = false),
            call(7, 6, "08:40", friend, Direction.OUTGOING, CallApp.WHATSAPP, 3_840, TranscriptStatus.DONE, onPhone = false),
            call(8, 48, "10:15", colleague, Direction.OUTGOING, CallApp.MEET, 2_210, TranscriptStatus.FAILED, onPhone = false),
            call(9, 48, "09:00", brother, Direction.INCOMING, CallApp.SIGNAL, 305, TranscriptStatus.DONE, false, false),
        )
    }

    val calls = calls("he")

    private val inEnglish = listOf(
        Speaker.OTHER to "Hi, how are you? I wanted to settle Thursday with you.",
        Speaker.ME to "All good. I was just thinking about that.",
        Speaker.ME to "Does four in the afternoon work for you?",
        Speaker.OTHER to "Perfect. Shall we meet at the café by the station?",
        Speaker.ME to "Yes. I’ll book a table for three, Maya is coming too.",
        Speaker.OTHER to "Then I’ll bring the kitchen plans, and we can go over them before we talk to the builder.",
        Speaker.OTHER to "And don’t forget the window measurements.",
        Speaker.ME to "Got it. See you on Thursday.",
        Speaker.OTHER to "See you, bye.",
    )

    private val inHebrew = listOf(
        Speaker.OTHER to "היי, מה שלומך? רציתי לסגור איתך לגבי יום חמישי.",
        Speaker.ME to "הכול טוב, כן, בדיוק חשבתי על זה.",
        Speaker.ME to "ארבע אחר הצהריים מתאים לך?",
        Speaker.OTHER to "מצוין. ניפגש בבית הקפה ליד התחנה?",
        Speaker.ME to "כן. אני אזמין שולחן לשלושה, גם מאיה אמרה שהיא מגיעה.",
        Speaker.OTHER to "אז אני מביאה את התוכניות של המטבח, ונעבור עליהן ביחד לפני שמתחילים לדבר עם הקבלן.",
        Speaker.OTHER to "ואל תשכח את המידות של החלון.",
        Speaker.ME to "רשמתי. נתראה ביום חמישי.",
        Speaker.OTHER to "נתראה, ביי.",
    )

    /** Other calls begin differently, so that a search does not find the same line in each. */
    private fun opening(id: String, hebrew: Boolean) = when (id) {
        "call-4.ogg" -> if (hebrew) "החבילה אמורה להגיע ביום חמישי." else "The parcel should arrive on Thursday."
        "call-6.ogg" -> if (hebrew) "יש לנו תור פנוי ביום חמישי בעשר." else "We have an opening on Thursday at ten."
        "call-7.ogg" -> if (hebrew) "יום חמישי עדיין מתאים לקבלן?" else "Is Thursday still good for the builder?"
        "call-9.ogg" -> if (hebrew) "אני בחופש מיום חמישי עד יום שני." else "I am away from Thursday until Monday."
        else -> null
    }

    fun transcript(recordingId: String, language: String = "he"): Transcript {
        val conversation = if (language == "he") inHebrew else inEnglish
        val turns = opening(recordingId, language == "he")?.let { listOf(Speaker.OTHER to it) + conversation.drop(1).take(6) } ?: conversation
        var start = 800L
        return Transcript(
            recordingId,
            turns.map { (speaker, text) ->
                val length = 1_500L + text.length * 110L
                Turn(start, start + length, speaker, text).also { start += length + 700 }
            },
            Engine.ON_DEVICE, "sample", at(0, "15:00"),
        )
    }
}
