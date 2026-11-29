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
}
