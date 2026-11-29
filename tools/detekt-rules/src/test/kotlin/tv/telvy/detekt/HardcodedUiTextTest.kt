package tv.telvy.detekt

import io.gitlab.arturbosch.detekt.test.lint
import kotlin.test.Test
import kotlin.test.assertEquals

/** features-public AC-2: HardcodedUiText positive and negative snippets. */
class HardcodedUiTextTest {
    private val rule = HardcodedUiText()

    private fun assertFindings(expected: Int, code: String) {
        val found = rule.lint(code)
        assertEquals(expected, found.size, found.joinToString("\n") { "${it.location.source}: ${it.message}" })
    }

    @Test
    fun ac2ReportsLiteralTextOfTelvyTextAndTelvyMessage() {
        assertFindings(1, """fun f() { TelvyText("Hello") }""")
        assertFindings(1, """fun f() { TelvyText(text = "Hello") }""")
        assertFindings(1, """fun f() { TelvyText(modifier = m, text = "Hello") }""")
        assertFindings(1, """fun f() { TelvyMessage("Nothing here") }""")
        assertFindings(1, """fun f() { TelvyText(("Hello")) }""")
        assertFindings(1, "fun f() { TelvyText(\"\"\"Raw\"\"\") }")
        assertFindings(1, """fun f(n: Int) { TelvyText("${'$'}n views") }""")
        assertFindings(1, """fun f() { TelvyText("\n") }""")
    }

    @Test
    fun ac2ReportsLiteralLabelsTitlesMessagesAndContentDescriptions() {
        assertFindings(1, """fun f() { TelvyChip(label = "All", selected = true, onClick = {}) }""")
        assertFindings(1, """fun f() { TelvyMessage(text = s, actionLabel = "Retry", onAction = {}) }""")
        assertFindings(1, """fun f() { TelvyError(onRetry = {}, message = "Oops") }""")
        assertFindings(1, """fun f() { ContentRow(title = "Music", state = s) }""")
        assertFindings(1, """fun f() { TelvyImage(t, contentDescription = "Thumbnail") }""")
        assertFindings(1, """fun f() { Modifier.semantics { contentDescription = "Play" } }""")
        assertFindings(1, """fun f() { Modifier.semantics { this.contentDescription = "Play" } }""")
    }

    @Test
    fun ac2AllowsResourcesEmptyStringsAndOtherParameters() {
        assertFindings(0, """fun f() { TelvyText(stringResource(Res.string.app_name)) }""")
        assertFindings(0, """fun f() { TelvyText(text = "") }""")
        assertFindings(0, """fun f(name: String) { TelvyText("${'$'}name") }""")
        assertFindings(0, """fun f() { TelvyText(title, modifier = Modifier.testTag("title")) }""")
        assertFindings(0, """fun f() { TelvyImage(t, contentDescription = null) }""")
        assertFindings(0, """fun f() { Log.d(tag = "Search", message = { "x" }) }""")
        assertFindings(0, """fun f() { BasicText("not a Telvy component") }""")
        assertFindings(0, """fun f() { key("row") }""")
        assertFindings(0, """fun f() { TelvyMessage(text = t, actionLabel = null) }""")
    }
}
