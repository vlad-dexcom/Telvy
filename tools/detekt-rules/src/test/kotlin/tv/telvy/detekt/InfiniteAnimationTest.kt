package tv.telvy.detekt

import io.gitlab.arturbosch.detekt.test.lint
import kotlin.test.Test
import kotlin.test.assertEquals

/** designsystem-v2 AC-21: InfiniteAnimation positive and negative snippets. */
class InfiniteAnimationTest {
    private val rule = InfiniteAnimation()

    private fun assertFindings(expected: Int, code: String) {
        val found = rule.lint(code)
        assertEquals(expected, found.size, found.joinToString("\n") { "${it.location.source}: ${it.message}" })
    }

    @Test
    fun ac21ReportsBothBannedCalls() {
        val code = """
            package tv.telvy.feature.player
            import androidx.compose.animation.core.*
            fun pulse() {
                val transition = rememberInfiniteTransition(label = "live")
                val alpha = transition.animateFloat(0f, 1f, infiniteRepeatable(tween(500)), label = "a")
            }
        """.trimIndent()
        assertFindings(2, code)
    }

    @Test
    fun ac21ReportsAliasedImports() {
        val code = """
            package tv.telvy.feature.player
            import androidx.compose.animation.core.infiniteRepeatable as forever
            val spec = forever(tween<Float>(500))
        """.trimIndent()
        assertFindings(1, code)
    }

    @Test
    fun ac21AllowsFiniteAnimations() {
        val code = """
            package tv.telvy.feature.player
            import androidx.compose.animation.core.*
            suspend fun focus(a: Animatable<Float, AnimationVector1D>) {
                a.animateTo(1f, tween(100))
                a.animateTo(0f, repeatable(3, tween(100)))
            }
        """.trimIndent()
        assertFindings(0, code)
    }
}
