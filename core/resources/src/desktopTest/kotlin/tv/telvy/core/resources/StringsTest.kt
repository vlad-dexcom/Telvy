package tv.telvy.core.resources

import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StringsTest {
    private val russianPlurals = mapOf(
        1 to "1 подписчик",
        3 to "3 подписчика",
        5 to "5 подписчиков",
        21 to "21 подписчик",
    )

    private val resourcesDir = File("src/commonMain/composeResources")

    private fun keys(file: File): Set<String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val root = document.documentElement
        return listOf("string", "plurals").flatMapTo(mutableSetOf()) { tag ->
            val nodes = root.getElementsByTagName(tag)
            (0 until nodes.length).map { "$tag/" + (nodes.item(it) as Element).getAttribute("name") }
        }
    }

    /** AC-17: every key of values/strings.xml exists in every values-* locale and vice versa. */
    @Test
    fun ac17AllLocalesHaveTheSameKeys() {
        val defaultKeys = keys(File(resourcesDir, "values/strings.xml"))
        assertTrue(defaultKeys.isNotEmpty())
        val locales = resourcesDir.listFiles { file -> file.isDirectory && file.name.startsWith("values-") }.orEmpty()
        assertTrue(locales.isNotEmpty(), "at least one translation (ru) is expected")
        locales.forEach { dir ->
            assertEquals(defaultKeys, keys(File(dir, "strings.xml")), "keys of ${dir.name}")
        }
    }

    private fun <T> withLocale(locale: Locale, block: suspend () -> T): T {
        val previous = Locale.getDefault()
        Locale.setDefault(locale)
        try {
            return runBlocking { block() }
        } finally {
            Locale.setDefault(previous)
        }
    }

    /** AC-18: ru → Russian, en → English, unsupported (de) → English fallback. */
    @Test
    fun ac18LocaleSelection() {
        assertEquals("Повторить", withLocale(Locale.forLanguageTag("ru")) { getString(Res.string.action_retry) })
        assertEquals("Retry", withLocale(Locale.ENGLISH) { getString(Res.string.action_retry) })
        assertEquals("Retry", withLocale(Locale.GERMAN) { getString(Res.string.action_retry) })
    }

    /** AC-19: Russian plural forms of subscriber_count for 1, 3, 5, 21. */
    @Test
    fun ac19RussianPlurals() {
        russianPlurals.forEach { (count, text) ->
            assertEquals(
                text,
                withLocale(Locale.forLanguageTag("ru")) { getPluralString(Res.plurals.subscriber_count, count, count) },
            )
        }
    }

    /** features-public AC-3: Russian plurals of view_count, video_count and time_ago_* for 1, 3, 5, 21. */
    @Test
    fun ac3FeaturesPublicRussianPlurals() {
        val expected = mapOf(
            Res.plurals.view_count to listOf("просмотр", "просмотра", "просмотров", "просмотр"),
            Res.plurals.video_count to listOf("видео", "видео", "видео", "видео"),
            Res.plurals.time_ago_minutes to listOf("минуту назад", "минуты назад", "минут назад", "минуту назад"),
            Res.plurals.time_ago_hours to listOf("час назад", "часа назад", "часов назад", "час назад"),
            Res.plurals.time_ago_days to listOf("день назад", "дня назад", "дней назад", "день назад"),
            Res.plurals.time_ago_weeks to listOf("неделю назад", "недели назад", "недель назад", "неделю назад"),
            Res.plurals.time_ago_months to listOf("месяц назад", "месяца назад", "месяцев назад", "месяц назад"),
            Res.plurals.time_ago_years to listOf("год назад", "года назад", "лет назад", "год назад"),
        )
        val ru = Locale.forLanguageTag("ru")
        expected.forEach { (plural, words) ->
            listOf(1, 3, 5, 21).zip(words).forEach { (count, word) ->
                assertEquals("$count $word", withLocale(ru) { getPluralString(plural, count, count) })
            }
        }
        assertEquals("1 view", withLocale(Locale.ENGLISH) { getPluralString(Res.plurals.view_count, 1, 1) })
        assertEquals("5 views", withLocale(Locale.ENGLISH) { getPluralString(Res.plurals.view_count, 5, 5) })
    }
}
