package tv.telvy.detekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtUserType

/**
 * Forbids custom TLS trust decisions (plan §3.1) and JS bridges (§3.7) in every syntactic form, without type
 * resolution: explicit, aliased and star imports; fully-qualified types, annotations, class literals and calls;
 * SAM-lambda configuration calls and setter assignments that need no import; and trust-callback overrides.
 */
class ForbiddenSecurityApi(config: Config = Config.empty) : Rule(config) {
    override val issue: Issue = Issue(
        id = "ForbiddenSecurityApi",
        severity = Severity.Security,
        description = "Custom TrustManager/HostnameVerifier/SSL error handling and WebView JS bridges are forbidden " +
            "(telvy-plan.md §3.1, §3.7).",
        debt = Debt.TWENTY_MINS,
    )

    // super is not called: the import's qualified reference must not be reported a second time as an expression.
    override fun visitImportDirective(importDirective: KtImportDirective) {
        val path = importDirective.importedFqName?.asString() ?: return
        when {
            importDirective.isAllUnder && path in FORBIDDEN_PACKAGES ->
                report(importDirective, "Star import of '$path' may hide forbidden security APIs; import explicitly.")
            !importDirective.isAllUnder && path in FORBIDDEN_TYPES ->
                report(importDirective, FORBIDDEN_TYPES.getValue(path))
        }
    }

    override fun visitUserType(type: KtUserType) {
        super.visitUserType(type)
        if (type.qualifier == null) return
        val name = type.qualifiedName() ?: return
        FORBIDDEN_TYPES[name]?.let { report(type, it) }
    }

    override fun visitDotQualifiedExpression(expression: KtDotQualifiedExpression) {
        super.visitDotQualifiedExpression(expression)
        val name = expression.qualifiedName() ?: return
        FORBIDDEN_TYPES[name]?.let { report(expression, it) }
    }

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val callee = (expression.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() ?: return
        FORBIDDEN_CALLS[callee]?.let { report(expression, it) }
    }

    override fun visitBinaryExpression(expression: KtBinaryExpression) {
        super.visitBinaryExpression(expression)
        if (expression.operationToken != KtTokens.EQ) return
        val target = when (val left = expression.left) {
            is KtNameReferenceExpression -> left.getReferencedName()
            is KtQualifiedExpression -> (left.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
            else -> null
        } ?: return
        FORBIDDEN_PROPERTIES[target]?.let { report(expression, it) }
    }

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)
        if (!function.hasModifier(KtTokens.OVERRIDE_KEYWORD)) return
        FORBIDDEN_OVERRIDES[function.name]?.let { report(function, it) }
    }

    private fun report(element: PsiElement, message: String) {
        report(CodeSmell(issue, Entity.from(element), message))
    }

    private companion object {
        const val TRUST = "Custom TrustManager is forbidden (§3.1): use the system trust store."
        const val VERIFIER = "Custom HostnameVerifier is forbidden (§3.1)."
        const val SOCKET_FACTORY = "Custom SSLSocketFactory is forbidden (§3.1): use the platform default."
        const val SSL_ERROR = "Overriding TLS errors is forbidden (§3.1)."
        const val JS_BRIDGE = "JS bridges into app code are forbidden (§3.7)."

        val FORBIDDEN_PACKAGES = setOf("javax.net.ssl", "android.webkit")

        val FORBIDDEN_TYPES = mapOf(
            "javax.net.ssl.TrustManager" to TRUST,
            "javax.net.ssl.X509TrustManager" to TRUST,
            "javax.net.ssl.X509ExtendedTrustManager" to TRUST,
            "javax.net.ssl.HostnameVerifier" to VERIFIER,
            "android.webkit.JavascriptInterface" to JS_BRIDGE,
            "android.webkit.SslErrorHandler" to SSL_ERROR,
        )

        val FORBIDDEN_CALLS = mapOf(
            "hostnameVerifier" to VERIFIER,
            "setHostnameVerifier" to VERIFIER,
            "setDefaultHostnameVerifier" to VERIFIER,
            "sslSocketFactory" to SOCKET_FACTORY,
            "setSSLSocketFactory" to SOCKET_FACTORY,
            "setDefaultSSLSocketFactory" to SOCKET_FACTORY,
            "addJavascriptInterface" to JS_BRIDGE,
        )

        val FORBIDDEN_PROPERTIES = mapOf(
            "hostnameVerifier" to VERIFIER,
            "defaultHostnameVerifier" to VERIFIER,
            "sslSocketFactory" to SOCKET_FACTORY,
            "defaultSSLSocketFactory" to SOCKET_FACTORY,
        )

        val FORBIDDEN_OVERRIDES = mapOf(
            "onReceivedSslError" to SSL_ERROR,
            "checkServerTrusted" to TRUST,
            "checkClientTrusted" to TRUST,
        )
    }
}

/** `a.b.C` for a qualified user type (type arguments ignored); null if any segment is not a plain name. */
private fun KtUserType.qualifiedName(): String? {
    val name = referencedName
    val parent = qualifier
    return when {
        name == null -> null
        parent == null -> name
        else -> parent.qualifiedName()?.let { "$it.$name" }
    }
}

/**
 * `a.b.C` for `a.b.C`, and also for `a.b.C(...)`/`a.b.C { }` (the callee name is used for a call selector), so a
 * fully-qualified SAM constructor such as `javax.net.ssl.HostnameVerifier { _, _ -> true }` is caught.
 */
private fun KtExpression.qualifiedName(): String? = when (this) {
    is KtNameReferenceExpression -> getReferencedName()
    is KtDotQualifiedExpression -> {
        val receiver = receiverExpression.qualifiedName()
        val selector = when (val s = selectorExpression) {
            is KtNameReferenceExpression -> s.getReferencedName()
            is KtCallExpression -> (s.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
            else -> null
        }
        if (receiver != null && selector != null) "$receiver.$selector" else null
    }
    else -> null
}
