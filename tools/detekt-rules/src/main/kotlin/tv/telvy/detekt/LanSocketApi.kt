package tv.telvy.detekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

/**
 * remote-control AC-41 (plan §3.12): listening sockets exist only in `data/remote/.../LanSockets.kt`, and never on the
 * wildcard address anywhere. Without type resolution:
 *
 * - outside `LanSockets.kt`, every reference to `ServerSocket`, `DatagramSocket`, `MulticastSocket`,
 *   `ServerSocketChannel` or `DatagramChannel` (imports, types, calls, receivers, class literals);
 * - in every file, the wildcard-binding forms: `ServerSocket()` / `ServerSocket(port)` / `ServerSocket(port, backlog)`,
 *   `DatagramSocket()` / `MulticastSocket()` and their one-argument forms unless the argument is an inline
 *   two-argument `InetSocketAddress(address, port)`, the one-argument `InetSocketAddress(port)`, `bind(null)`,
 *   `anyLocalAddress`, and the string literals `"0.0.0.0"` / `"::"`;
 * - in the main source sets of `data/remote` outside `LanSockets.kt`, every `Socket(…)` construction (remote-sender
 *   AC-S9: the DIAL client socket must be bound to the LAN address, which only `LanSockets` does).
 */
class LanSocketApi(config: Config = Config.empty) : Rule(config) {
    override val issue: Issue = Issue(
        id = "LanSocketApi",
        severity = Severity.Security,
        description = "Sockets only in data/remote LanSockets.kt, bound to an explicit LAN/group address, never the " +
            "wildcard (telvy-plan.md §3.12, remote-control spec §3.6).",
        debt = Debt.TWENTY_MINS,
    )

    private var exempt = false
    private var remoteMain = false

    override fun visitKtFile(file: KtFile) {
        val path = file.virtualFilePath.replace('\\', '/')
        exempt = path.endsWith(ALLOWED_FILE)
        remoteMain = RemoteMainSources.containsMatchIn(path)
        super.visitKtFile(file)
    }

    // super is not called: the import's name references must not be reported a second time.
    override fun visitImportDirective(importDirective: KtImportDirective) {
        if (exempt) return
        val path = importDirective.importedFqName?.asString() ?: return
        when {
            importDirective.isAllUnder && path in SOCKET_PACKAGES ->
                report(importDirective, "Star import of '$path' may hide socket types; import explicitly.")
            !importDirective.isAllUnder && path.substringAfterLast('.') in SOCKET_TYPES ->
                report(importDirective, SOCKET_OUTSIDE)
        }
    }

    override fun visitSimpleNameExpression(expression: KtSimpleNameExpression) {
        super.visitSimpleNameExpression(expression)
        val name = expression.getReferencedName()
        when {
            name == "anyLocalAddress" -> report(expression, WILDCARD)
            !exempt && name in SOCKET_TYPES -> report(expression, SOCKET_OUTSIDE)
        }
    }

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val callee = (expression.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() ?: return
        val args = expression.valueArguments.mapNotNull { it.getArgumentExpression() }
        val wildcard = when (callee) {
            "ServerSocket" -> args.size <= 2
            "DatagramSocket", "MulticastSocket" -> args.isEmpty() || (args.size == 1 && !isExplicitAddress(args[0]))
            "InetSocketAddress" -> args.size == 1
            "bind" -> args.size == 1 && (args[0] as? KtConstantExpression)?.text == "null"
            else -> false
        }
        if (wildcard) report(expression, WILDCARD)
        if (callee == "Socket" && remoteMain && !exempt) report(expression, SOCKET_OUTSIDE)
    }

    override fun visitStringTemplateExpression(expression: KtStringTemplateExpression) {
        super.visitStringTemplateExpression(expression)
        if (!expression.hasInterpolation() && expression.plainContent in WILDCARD_LITERALS) report(expression, WILDCARD)
    }

    private fun isExplicitAddress(argument: PsiElement): Boolean {
        val call = argument as? KtCallExpression ?: (argument as? org.jetbrains.kotlin.psi.KtDotQualifiedExpression)
            ?.selectorExpression as? KtCallExpression ?: return false
        val name = (call.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
        return name == "InetSocketAddress" && call.valueArguments.size == 2
    }

    private fun report(element: PsiElement, message: String) {
        report(CodeSmell(issue, Entity.from(element), message))
    }

    private companion object {
        const val ALLOWED_FILE = "data/remote/src/jvmCommonMain/kotlin/tv/telvy/data/remote/LanSockets.kt"
        const val SOCKET_OUTSIDE = "Sockets may only be created in data/remote LanSockets.kt (remote-control §3.6)."
        const val WILDCARD = "Wildcard binding is forbidden: bind to an explicit LAN or group address (plan §3.12)."
        val SOCKET_TYPES = setOf(
            "ServerSocket",
            "DatagramSocket",
            "MulticastSocket",
            "ServerSocketChannel",
            "DatagramChannel",
        )
        val SOCKET_PACKAGES = setOf("java.net", "java.nio.channels")
        val WILDCARD_LITERALS = setOf("0.0.0.0", "::")
        val RemoteMainSources = Regex("""(^|/)data/remote/src/[A-Za-z]+Main/""")
    }
}

private val KtStringTemplateExpression.plainContent: String
    get() = entries.joinToString("") { it.text }
