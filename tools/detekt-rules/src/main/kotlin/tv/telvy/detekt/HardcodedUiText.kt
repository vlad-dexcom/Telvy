package tv.telvy.detekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtEscapeStringTemplateEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

/**
 * features-public AC-2: user-visible text comes from `:core:resources`. Reports a string literal (other than `""`)
 * passed as `text` to `TelvyText`/`TelvyMessage`, or as a `label`, `actionLabel`, `message`, `title`, `subtitle` or
 * `contentDescription` argument, and assigned to a `contentDescription` semantics property. Named arguments are
 * matched by name for any call; positional arguments by the [POSITIONAL] table of the designsystem/core:ui
 * components and Compose `Image` (no type resolution needed, so the plain `detekt` task reports them too).
 * Purely interpolated templates (`"$name"`) are allowed.
 */
class HardcodedUiText(config: Config = Config.empty) : Rule(config) {
    override val issue: Issue = Issue(
        id = "HardcodedUiText",
        severity = Severity.Maintainability,
        description = "User-visible text and content descriptions must come from :core:resources (en + ru).",
        debt = Debt.FIVE_MINS,
    )

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val callee = (expression.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
        val positional = POSITIONAL[callee].orEmpty()
        var allPositionalSoFar = true
        expression.valueArguments.forEachIndexed { index, argument ->
            val name = argument.getArgumentName()?.asName?.asString()
            if (name != null || argument.isSpread) allPositionalSoFar = false
            val isText = when {
                name != null -> name in TEXT_PARAMETERS || (name == "text" && callee in TEXT_COMPOSABLES)
                else -> allPositionalSoFar && index in positional
            }
            if (isText) argument.getArgumentExpression()?.let(::check)
        }
    }

    override fun visitBinaryExpression(expression: KtBinaryExpression) {
        super.visitBinaryExpression(expression)
        if (expression.operationToken != KtTokens.EQ) return
        val target = when (val left = expression.left) {
            is KtNameReferenceExpression -> left.getReferencedName()
            is KtQualifiedExpression -> (left.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
            else -> null
        }
        if (target == "contentDescription") expression.right?.let(::check)
    }

    private fun check(expression: KtExpression) {
        val literal = expression.unwrapped() as? KtStringTemplateExpression ?: return
        val hasText = literal.entries.any {
            (it is KtLiteralStringTemplateEntry && it.text.isNotEmpty()) || it is KtEscapeStringTemplateEntry
        }
        if (hasText) {
            report(
                CodeSmell(
                    issue,
                    Entity.from(literal),
                    "Hardcoded UI text ${literal.text}: use stringResource(Res.string.…) from :core:resources.",
                ),
            )
        }
    }

    private fun KtExpression.unwrapped(): KtExpression? =
        if (this is KtParenthesizedExpression) expression?.unwrapped() else this

    private companion object {
        val TEXT_COMPOSABLES = setOf("TelvyText", "TelvyMessage")
        val TEXT_PARAMETERS = setOf("label", "actionLabel", "message", "title", "subtitle", "contentDescription")

        /** Positional indices of UI-text parameters (signatures in designsystem §3.5 and features-public §3.2). */
        val POSITIONAL: Map<String, Set<Int>> = mapOf(
            "TelvyText" to setOf(0),
            "TelvyMessage" to setOf(0, 2),
            "TelvyChip" to setOf(0),
            "TelvyError" to setOf(2),
            "ContentRow" to setOf(0),
            "ChannelCard" to setOf(3),
            "TelvyIcon" to setOf(1),
            "TelvyImage" to setOf(1),
            "Image" to setOf(1),
        )
    }
}
