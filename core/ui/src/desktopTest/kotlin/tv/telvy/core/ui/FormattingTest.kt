package tv.telvy.core.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** AC-9: duration, compact counts (en/ru from resources) and relative time buckets. */
@OptIn(ExperimentalTestApi::class)
class FormattingTest {
    private val previous = Locale.getDefault()

    @AfterTest
    fun restore() {
        Locale.setDefault(previous)
    }

    @Test
    fun ac9Duration() {
        assertEquals("0:05", TelvyFormat.duration(5.seconds))
        assertEquals("4:05", TelvyFormat.duration(4.minutes + 5.seconds))
        assertEquals("59:59", TelvyFormat.duration(59.minutes + 59.seconds))
        assertEquals("1:00:00", TelvyFormat.duration(1.hours))
        assertEquals("1:02:03", TelvyFormat.duration(1.hours + 2.minutes + 3.seconds))
        assertEquals("", TelvyFormat.duration(null))
        assertEquals("", TelvyFormat.duration(-1.seconds))
    }

    private fun compactIn(locale: Locale, vararg values: Long): List<String> {
        Locale.setDefault(locale)
        var result = emptyList<String>()
        runComposeUiTest {
            setContent {
                val formatter = rememberCountFormatter()
                result = values.map { formatter.compact(it) }
            }
            waitForIdle()
        }
        return result
    }

    @Test
    fun ac9CompactCountsEnglish() {
        assertEquals(
            listOf("999", "1.2K", "12K", "999K", "1.2M", "1K", "1.5B", "-1.2K"),
            compactIn(Locale.ENGLISH, 999, 1_234, 12_345, 999_999, 1_200_000, 1_000, 1_500_000_000, -1_234),
        )
    }

    @Test
    fun ac9CompactCountsRussian() {
        assertEquals(
            listOf("1,2 тыс.", "1,2 млн", "12 тыс.", "999"),
            compactIn(Locale.forLanguageTag("ru"), 1_234, 1_200_000, 12_345, 999),
        )
    }

    @Test
    fun ac9ViewCountUsesTheExactPlural() {
        Locale.setDefault(Locale.forLanguageTag("ru"))
        var texts = emptyList<String>()
        runComposeUiTest {
            setContent {
                texts = listOf(
                    viewCountText(1_200_000),
                    viewCountText(21),
                    subscriberCountText(12_345),
                    viewCountText(null),
                )
            }
            waitForIdle()
        }
        assertEquals(listOf("1,2 млн просмотров", "21 просмотр", "12 тыс. подписчиков", ""), texts)
    }

    @Test
    fun ac9RelativeTimeBuckets() {
        Locale.setDefault(Locale.ENGLISH)
        val now = Instant.parse("2026-06-01T12:00:00Z")
        val ages = listOf(
            10.seconds, 5.minutes, 1.minutes, 3.hours, 1.days, 6.days, 7.days, 29.days, 30.days, 200.days,
            365.days, 800.days,
        )
        var texts = emptyList<String>()
        var edge = emptyList<String>()
        runComposeUiTest {
            setContent {
                texts = ages.map { relativeTimeText(now - it, now) }
                edge = listOf(relativeTimeText(null, now), relativeTimeText(now + 1.minutes, now))
            }
            waitForIdle()
        }
        assertEquals(
            listOf(
                "Just now", "5 minutes ago", "1 minute ago", "3 hours ago", "1 day ago", "6 days ago", "1 week ago",
                "4 weeks ago", "1 month ago", "6 months ago", "1 year ago", "2 years ago",
            ),
            texts,
        )
        assertEquals(listOf("", ""), edge)
    }

    @Test
    fun languageNamesUseTheUiLocale() {
        assertEquals("English", displayLanguageName("en", "en"))
        assertEquals("Английский", displayLanguageName("en", "ru"))
        assertEquals("German (Germany)", displayLanguageName("de-DE", "en"))
        assertEquals("zz", displayLanguageName("zz", "en"))
        assertEquals("", displayLanguageName("", "en"))
    }

    @Test
    fun pluralQuantityKeepsTheCategoryForHugeNumbers() {
        assertEquals(21, pluralQuantity(21))
        assertEquals(1_000_021, pluralQuantity(5_000_000_021))
    }
}
