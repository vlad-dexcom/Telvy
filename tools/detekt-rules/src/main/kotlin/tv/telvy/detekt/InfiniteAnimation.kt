package tv.telvy.detekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression

/**
 * designsystem-v2 AC-21 (§3.6 M1, §3.9): no infinite animations in main code — they redraw every frame and a TV
 * never idles. Reports calls of `rememberInfiniteTransition` and `infiniteRepeatable` (also under an import alias).
 * A LIVE pulse or similar must be finite or static.
 */
class InfiniteAnimation(config: Config = Config.empty) : Rule(config) {
    override val issue: Issue = Issue(
        id = "InfiniteAnimation",
        severity = Severity.Performance,
        description = "Infinite animations keep the TV redrawing forever; use a finite or static state (M1).",
        debt = Debt.TEN_MINS,
    )

    private var bannedNames = BANNED

    override fun visitKtFile(file: KtFile) {
        bannedNames = BANNED + file.importDirectives.mapNotNull { directive ->
            val path = directive.importPath ?: return@mapNotNull null
            path.alias?.asString()?.takeIf { path.fqName.shortName().asString() in BANNED }
        }
        super.visitKtFile(file)
    }

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val name = (expression.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() ?: return
        if (name in bannedNames) {
            report(
                CodeSmell(
                    issue,
                    Entity.from(expression),
                    "Infinite animation $name(...): animations must be finite (designsystem-v2 §3.6 M1).",
                ),
            )
        }
    }

    private companion object {
        val BANNED = setOf("rememberInfiniteTransition", "infiniteRepeatable")
    }
}
