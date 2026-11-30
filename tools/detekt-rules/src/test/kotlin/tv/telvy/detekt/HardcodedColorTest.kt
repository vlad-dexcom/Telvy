package tv.telvy.detekt

import io.gitlab.arturbosch.detekt.test.lint
import kotlin.test.Test
import kotlin.test.assertEquals

/** designsystem-v2 AC-5: HardcodedColor positive and negative snippets. */
class HardcodedColorTest {
    private val rule = HardcodedColor()

    private fun assertFindings(expected: Int, code: String) {
        val found = rule.lint(code)
        assertEquals(expected, found.size, found.joinToString("\n") { "${it.location.source}: ${it.message}" })
    }

    private fun feature(body: String) = """
        package tv.telvy.feature.player
        import androidx.compose.ui.graphics.Color
        $body
    """.trimIndent()

    @Test
    fun ac5ReportsColorLiteralsInFeatureCode() {
        assertFindings(1, feature("val Live = Color(0xFF123456)"))
        assertFindings(1, feature("val Red = Color(1f, 0f, 0f)"))
        assertFindings(1, feature("fun f() = Color(red = 1f, green = 0f, blue = 0f)"))
        assertFindings(2, feature("val a = Color(0xFF123456)\nval b = Color(0x80FFFFFF)"))
    }

    @Test
    fun ac5ReportsStarImportsAndFullyQualifiedCalls() {
        assertFindings(
            1,
            "package tv.telvy.feature.x\nimport androidx.compose.ui.graphics.*\nval c = Color(0xFF123456)"
        )
        assertFindings(1, "package tv.telvy.feature.x\nval c = androidx.compose.ui.graphics.Color(0xFF123456)")
    }

    /** designsystem-v2 AC-5 (D1 review note): an aliased import of the Compose Color is still reported. */
    @Test
    fun ac5ReportsAliasedColorImport() {
        val code = """
            package tv.telvy.feature.x
            import androidx.compose.ui.graphics.Color as C
            val c = C(0xFF123456)
            val black = C.Black
        """.trimIndent()
        assertFindings(1, code)
        assertFindings(0, "package tv.telvy.feature.x\nimport java.awt.Color as C\nval c = C(1, 2, 3)")
    }

    @Test
    fun ac5AllowsColorLiteralsInTheDesignSystemThemePackage() {
        val code = """
            package tv.telvy.core.designsystem.theme
            import androidx.compose.ui.graphics.Color
            internal object TelvyPalette { val Gold400 = Color(0xFFFBBF24); val Red = Color(1f, 0f, 0f) }
        """.trimIndent()
        assertFindings(0, code)
    }

    @Test
    fun ac5AllowsColorConstantsAndCopies() {
        assertFindings(0, feature("val a = Color.Black"))
        assertFindings(0, feature("val a = Color.White.copy(alpha = 0.3f)"))
        assertFindings(0, feature("val a = Color.Transparent"))
        assertFindings(0, feature("val a = Color.Unspecified"))
        assertFindings(0, feature("fun f(c: Color) = c.copy(alpha = 0.5f)"))
    }

    @Test
    fun ac5IgnoresOtherColorTypes() {
        assertFindings(0, "package tv.telvy.app\nimport java.awt.Color\nval c = Color(1, 2, 3)")
        assertFindings(0, "package tv.telvy.app\nval c = Color(1, 2, 3)")
    }
}
