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
 * passed as `text` to `TelvyText`/`TelvyMessage` (named or first positional argument), or as a `label`,
 * `actionLabel`, `message`, `title` or `contentDescription` argument of any call, and assigned to a
 * `contentDescription` semantics property. Purely interpolated templates (`"$name"`) are allowed.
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
        expression.valueArguments.forEachIndexed { index, argument ->
            val name = argument.getArgumentName()?.asName?.asString()
            val isText = callee in TEXT_COMPOSABLES &&
                (name == "text" || (name == null && index == 0 && !argument.isSpread))
            if (isText || name in TEXT_PARAMETERS) {
                argument.getArgumentExpression()?.let(::check)
            }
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
        val TEXT_PARAMETERS = setOf("label", "actionLabel", "message", "title", "contentDescription")
    }
}
