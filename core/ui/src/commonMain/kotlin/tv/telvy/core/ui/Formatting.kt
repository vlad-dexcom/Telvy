package tv.telvy.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.format_count_billions
import tv.telvy.core.resources.format_count_millions
import tv.telvy.core.resources.format_count_thousands
import tv.telvy.core.resources.format_decimal_separator
import tv.telvy.core.resources.subscriber_count
import tv.telvy.core.resources.time_ago_days
import tv.telvy.core.resources.time_ago_hours
import tv.telvy.core.resources.time_ago_minutes
import tv.telvy.core.resources.time_ago_months
import tv.telvy.core.resources.time_ago_weeks
import tv.telvy.core.resources.time_ago_years
import tv.telvy.core.resources.time_just_now
import tv.telvy.core.resources.view_count
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

public object TelvyFormat {
    private const val SECONDS_PER_MINUTE = 60L
    private const val SECONDS_PER_HOUR = 3600L

    /** "4:05", "12:34", "1:02:03"; null/negative → "". */
    public fun duration(d: Duration?): String {
        if (d == null || d.isNegative()) return ""
        val total = d.inWholeSeconds
        val hours = total / SECONDS_PER_HOUR
        val minutes = total % SECONDS_PER_HOUR / SECONDS_PER_MINUTE
        val seconds = total % SECONDS_PER_MINUTE
        val ss = seconds.toString().padStart(2, '0')
        return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$ss" else "$minutes:$ss"
    }
}

/**
 * Locale data loaded from :core:resources (decimal separator, K/M/B suffix patterns), so a new language needs
 * only strings.
 */
@Composable
public fun rememberCountFormatter(): CountFormatter {
    val separator = stringResource(Res.string.format_decimal_separator)
    val thousands = stringResource(Res.string.format_count_thousands)
    val millions = stringResource(Res.string.format_count_millions)
    val billions = stringResource(Res.string.format_count_billions)
    return remember(separator, thousands, millions, billions) {
        CountFormatter(separator, thousands, millions, billions)
    }
}

/**
 * Compact counts: < 1 000 exact; then 1 decimal below 10 units ("1.2K", "1,2 тыс."), no decimals from 10 units
 * ("12K", "12 тыс."). Values are truncated, never rounded up into the next unit (999 999 → "999K").
 * Unit patterns use `%1$s` for the number.
 */
public class CountFormatter internal constructor(
    private val decimalSeparator: String,
    private val thousandsPattern: String,
    private val millionsPattern: String,
    private val billionsPattern: String,
) {
    public fun compact(n: Long): String = when {
        n < 0 -> "-" + compact(if (n == Long.MIN_VALUE) Long.MAX_VALUE else -n)
        n >= BILLION -> scaled(n, BILLION, billionsPattern)
        n >= MILLION -> scaled(n, MILLION, millionsPattern)
        n >= THOUSAND -> scaled(n, THOUSAND, thousandsPattern)
        else -> n.toString()
    }

    private fun scaled(n: Long, unit: Long, pattern: String): String {
        val tenths = n / (unit / TEN)
        val number = if (tenths < TEN * TEN) {
            val whole = tenths / TEN
            val fraction = tenths % TEN
            if (fraction == 0L) whole.toString() else "$whole$decimalSeparator$fraction"
        } else {
            (n / unit).toString()
        }
        return pattern.replace("%1\$s", number)
    }

    private companion object {
        const val TEN = 10L
        const val THOUSAND = 1_000L
        const val MILLION = 1_000_000L
        const val BILLION = 1_000_000_000L
    }
}

/** Plural quantity for [n]: exact when it fits an Int, else a value with the same plural category. */
internal fun pluralQuantity(n: Long): Int = when {
    n in 0..Int.MAX_VALUE -> n.toInt()
    n < 0 -> pluralQuantity(if (n == Long.MIN_VALUE) Long.MAX_VALUE else -n)
    else -> (n % PluralModulus + PluralModulus).toInt()
}

private const val PluralModulus = 1_000_000L

/** "1.2M views" / "1,2 млн просмотров" (plural chosen by the exact n); null → "". */
@Composable
public fun viewCountText(n: Long?): String {
    val formatter = rememberCountFormatter()
    if (n == null) return ""
    return pluralStringResource(Res.plurals.view_count, pluralQuantity(n), formatter.compact(n))
}

/** "12K subscribers" / "12 тыс. подписчиков"; null → "". */
@Composable
public fun subscriberCountText(n: Long?): String {
    val formatter = rememberCountFormatter()
    if (n == null) return ""
    return pluralStringResource(Res.plurals.subscriber_count, pluralQuantity(n), formatter.compact(n))
}

private const val DaysPerWeek = 7
private const val DaysPerMonth = 30
private const val DaysPerYear = 365

/** "3 days ago" (minutes, hours, days, weeks, months, years); future/unknown instant → "". */
@Composable
public fun relativeTimeText(instant: Instant?, now: Instant): String {
    val age = instant?.let { now - it }
    val bucket = age?.takeIf { it >= 1.minutes }?.let(::ageBucket)
    return when {
        age == null || age.isNegative() -> ""
        bucket == null -> stringResource(Res.string.time_just_now)
        else -> pluralStringResource(bucket.first, bucket.second, bucket.second)
    }
}

private fun ageBucket(age: Duration): Pair<PluralStringResource, Int> {
    val days = age.inWholeDays.toInt()
    return when {
        age < 1.hours -> Res.plurals.time_ago_minutes to age.inWholeMinutes.toInt()
        age < 1.days -> Res.plurals.time_ago_hours to age.inWholeHours.toInt()
        days < DaysPerWeek -> Res.plurals.time_ago_days to days
        days < DaysPerMonth -> Res.plurals.time_ago_weeks to days / DaysPerWeek
        days < DaysPerYear -> Res.plurals.time_ago_months to days / DaysPerMonth
        else -> Res.plurals.time_ago_years to days / DaysPerYear
    }
}

/** Language display name in the UI locale (java.util.Locale on both JVM targets); unknown tag → the tag itself. */
public expect fun displayLanguageName(tag: String, uiLanguage: String): String
