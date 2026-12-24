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
        id: Int, daysAgo: Long, time: String, name: String?, number: String?, direction: Direction, app: CallApp,
        seconds: Long, status: TranscriptStatus, onPhone: Boolean = true, inDrive: Boolean = true,
    ) = Recording(
        id = "call-$id.ogg", startedAt = at(daysAgo, time), direction = direction, app = app, contactName = name, number = number,
        durationMs = seconds * 1000, sizeBytes = seconds * 4_100, localUri = if (onPhone) "content://media/audio/$id" else null,
        remote = if (inDrive) RemoteCopy("drive-$id", "md5-$id", seconds * 4_100, at(daysAgo, "23:00")) else null,
        transcriptStatus = status,
    )

    val calls = listOf(
        call(1, 0, "14:32", "נועה ברק", "0520000001", Direction.INCOMING, CallApp.PHONE, 94, TranscriptStatus.DONE),
        call(2, 0, "11:05", null, "0730000002", Direction.OUTGOING, CallApp.PHONE, 412, TranscriptStatus.RUNNING, inDrive = false),
        call(3, 0, "09:18", "Daniel Hart", "+442070000003", Direction.INCOMING, CallApp.WHATSAPP, 1_265, TranscriptStatus.QUEUED, inDrive = false),
        call(4, 1, "19:47", "איתי שגב", "0540000004", Direction.OUTGOING, CallApp.TELEGRAM, 187, TranscriptStatus.DONE),
        call(5, 1, "13:02", null, null, Direction.INCOMING, CallApp.PHONE, 23, TranscriptStatus.NO_SPEECH),
        call(6, 6, "17:26", "מרפאת השיניים ד״ר אלמוג", "035000006", Direction.OUTGOING, CallApp.PHONE, 156, TranscriptStatus.DONE, onPhone = false),
        call(7, 6, "08:40", "נועה ברק", "0520000001", Direction.OUTGOING, CallApp.WHATSAPP, 3_840, TranscriptStatus.DONE, onPhone = false),
        call(8, 48, "10:15", "Daniel Hart", "+442070000003", Direction.OUTGOING, CallApp.MEET, 2_210, TranscriptStatus.FAILED, onPhone = false),
        call(9, 48, "09:00", "איתי שגב", "0540000004", Direction.INCOMING, CallApp.SIGNAL, 305, TranscriptStatus.DONE, false, false),
    )

    private val conversation = listOf(
        Speaker.OTHER to "היי, מה שלומך? רציתי לסגור איתך לגבי יום חמישי.",
        Speaker.ME to "הכול טוב, כן, בדיוק חשבתי על זה.",
        Speaker.ME to "ארבע אחר הצהריים מתאים לך?",
        Speaker.OTHER to "מצוין. ניפגש בבית הקפה ליד התחנה?",
        Speaker.ME to "כן. אני אזמין שולחן לשלושה, גם Maya אמרה שהיא מגיעה.",
        Speaker.OTHER to "אז אני מביאה את התוכניות של המטבח, ונעבור עליהן ביחד לפני שמתחילים לדבר עם הקבלן.",
        Speaker.OTHER to "ואל תשכח את המידות של החלון.",
        Speaker.ME to "רשמתי. נתראה ביום חמישי.",
        Speaker.OTHER to "נתראה, ביי.",
    )

    fun transcript(recordingId: String, turns: List<Pair<Speaker, String>> = conversation): Transcript {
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
