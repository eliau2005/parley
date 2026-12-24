package app.parley.ui.common

import android.content.Context
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.parley.R
import app.parley.core.CallApp
import app.parley.core.Recording
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Text whose own direction must not disturb the sentence around it: names, file names, addresses. */
fun isolate(text: String) = "\u2068$text\u2069"

/** Phone numbers, times and sizes read left to right in every language. */
fun ltr(text: String) = "\u2066$text\u2069"

/** Turns values into text the way this device's language and settings write them. */
class Formats(private val context: Context, private val locale: Locale) {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val clock = DateTimeFormatter.ofPattern(pattern(if (DateFormat.is24HourFormat(context)) "Hm" else "hma"), locale)
    private val dayThisYear = DateTimeFormatter.ofPattern(pattern("EEEEdMMMM"), locale)
    private val dayOtherYear = DateTimeFormatter.ofPattern(pattern("EEEdMMMMy"), locale)
    private val shortDay = DateTimeFormatter.ofPattern(pattern("dMMM"), locale)
    private val shortDayYear = DateTimeFormatter.ofPattern(pattern("dMMMy"), locale)

    private fun pattern(skeleton: String) = DateFormat.getBestDateTimePattern(locale, skeleton)

    private val spoken = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE)

    fun time(at: Instant): String = clock.format(at.atZone(zone))

    fun day(day: LocalDate, today: LocalDate): String = when (day) {
        today -> context.getString(R.string.today)
        today.minusDays(1) -> context.getString(R.string.yesterday)
        else -> (if (day.year == today.year) dayThisYear else dayOtherYear).format(day)
    }

    /** The time for today, the date before that: as a list shows it. */
    fun lastSeen(at: Instant, today: LocalDate): String =
        if (at.atZone(zone).toLocalDate() == today) time(at) else shortDay(at, today)

    fun dateTime(at: Instant, today: LocalDate): String =
        context.getString(R.string.date_and_time, shortDay(at, today), time(at))

    private fun shortDay(at: Instant, today: LocalDate): String {
        val day = at.atZone(zone).toLocalDate()
        return when {
            day >= today.minusDays(1) -> day(day, today)
            day.year == today.year -> shortDay.format(day)
            else -> shortDayYear.format(day)
        }
    }

    fun size(bytes: Long): String = isolate(Formatter.formatShortFileSize(context, bytes))

    /** For screen readers: "4 minutes, 12 seconds". */
    fun spokenDuration(ms: Long): String {
        val seconds = ms / 1000
        val parts = buildList {
            if (seconds >= 3600) add(Measure(seconds / 3600, MeasureUnit.HOUR))
            if (seconds >= 60 && seconds % 3600 >= 60) add(Measure(seconds % 3600 / 60, MeasureUnit.MINUTE))
            if (seconds < 60 || seconds % 60 > 0 && seconds < 3600) add(Measure(seconds % 60, MeasureUnit.SECOND))
        }
        return spoken.formatMeasures(*parts.toTypedArray())
    }
}

/** 4:12 or 1:04:12. */
fun clockDuration(ms: Long): String {
    val s = ms / 1000
    val text = if (s >= 3600) "%d:%02d:%02d".format(Locale.ROOT, s / 3600, s % 3600 / 60, s % 60)
    else "%d:%02d".format(Locale.ROOT, s / 60, s % 60)
    return ltr(text)
}

@Composable
fun rememberFormats(): Formats {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration) { Formats(context, configuration.locales[0]) }
}

/** Today's date, looked at again whenever the screen comes back, so "Today" is not yesterday's. */
@Composable
fun rememberToday(): LocalDate {
    var today by remember { mutableStateOf(LocalDate.now()) }
    LifecycleResumeEffect(Unit) {
        today = LocalDate.now()
        onPauseOrDispose { }
    }
    return today
}

fun partyName(context: Context, name: String?, number: String?): String =
    name?.let(::isolate) ?: number?.let(::ltr) ?: context.getString(R.string.unknown_party)

@Composable
fun Recording.partyName(): String = contactName?.let(::isolate) ?: number?.let(::ltr) ?: stringResource(R.string.unknown_party)

/** App names are brands and stay as they are; only the two that are words are translated. */
@Composable
fun CallApp.displayName(): String = when (this) {
    CallApp.PHONE -> stringResource(R.string.app_phone)
    CallApp.OTHER -> stringResource(R.string.app_other)
    else -> label
}
