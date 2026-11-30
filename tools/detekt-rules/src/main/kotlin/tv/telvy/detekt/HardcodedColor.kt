package tv.telvy.detekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression

/**
 * designsystem-v2 AC-5 (§3.1 layering, §3.9): colours come from `TelvyTheme.colors`. Reports calls of the
 * `androidx.compose.ui.graphics.Color(...)` factory outside package `tv.telvy.core.designsystem.theme`, where the
 * primitive palette lives. `Color.Black`, `Color.White`, `Color.Transparent`, `Color.Unspecified` and
 * `.copy(alpha = …)` are property reads or other calls and are not reported.
 *
 * Without type resolution (so the plain `detekt` task reports it too) a `Color(...)` call counts as the Compose
 * factory when the file imports `androidx.compose.ui.graphics.Color` (or the whole package), or when the call is
 * fully qualified.
 */
class HardcodedColor(config: Config = Config.empty) : Rule(config) {
    override val issue: Issue = Issue(
        id = "HardcodedColor",
        severity = Severity.Maintainability,
        description = "Colours must come from TelvyTheme.colors; literals live only in tv.telvy.core.designsystem.theme.",
        debt = Debt.FIVE_MINS,
    )

    private var importsComposeColor = false
    private var inThemePackage = false

    override fun visitKtFile(file: KtFile) {
        inThemePackage = file.packageFqName.asString() == THEME_PACKAGE
        importsComposeColor = file.importDirectives.any { directive ->
            val path = directive.importPath ?: return@any false
            val fqName = path.fqName.asString()
            when {
                path.isAllUnder -> fqName == GRAPHICS_PACKAGE
                else -> fqName == COLOR_FQ_NAME && (path.alias == null || path.alias?.asString() == COLOR)
            }
        }
        super.visitKtFile(file)
    }

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (inThemePackage) return
        val callee = expression.calleeExpression as? KtNameReferenceExpression ?: return
        if (callee.getReferencedName() != COLOR) return
        val qualified = expression.parent as? KtDotQualifiedExpression
        val isFactory = if (qualified != null && qualified.selectorExpression == expression) {
            qualified.receiverExpression.text.filterNot(Char::isWhitespace) == GRAPHICS_PACKAGE
        } else {
            importsComposeColor
        }
        if (isFactory) {
            report(
                CodeSmell(
                    issue,
                    Entity.from(expression),
                    "Hardcoded colour ${expression.text}: use a TelvyTheme.colors role (designsystem-v2 §3.2.3).",
                ),
            )
        }
    }

    private companion object {
        const val COLOR = "Color"
        const val GRAPHICS_PACKAGE = "androidx.compose.ui.graphics"
        const val COLOR_FQ_NAME = "$GRAPHICS_PACKAGE.$COLOR"
        const val THEME_PACKAGE = "tv.telvy.core.designsystem.theme"
    }
}
