package tv.telvy.feature.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class StrictJsonTest {
    private fun quoted(body: String) = "\"" + body + "\""

    /** AC-28/AC-29 strictness: a backslash-u escape takes exactly four hex digits. */
    @Test
    fun unicodeEscapeNeedsFourHexDigits() {
        assertEquals(JsonValue.Str("A\u00e9"), StrictJson.parse(quoted("\\u0041\\u00E9")))
        listOf("\\u+041", "\\u004", "\\u00g1", "\\u-001", "\\u 041").forEach {
            assertFailsWith<JsonFormatException>(it) { StrictJson.parse(quoted(it)) }
        }
    }

    @Test
    fun rejectsDuplicatesArraysNullAndTrailingData() {
        listOf("""{"a":1,"a":2}""", """{"a":[1]}""", """{"a":null}""", """{"a":1} x""").forEach {
            assertFailsWith<JsonFormatException>(it) { StrictJson.parse(it) }
        }
    }
}
