package tv.telvy.core.crash

import tv.telvy.core.common.Redactor

internal const val MaxCrashMessageLength: Int = 512

private val EmailRegex = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}""")

internal const val EmailMask: String = "[EMAIL]"

private const val Ellipsis = "…"

/**
 * Redactor.redact + email addresses → [EmailMask] + [homeDir] (either separator style, case-insensitive) → `~`,
 * truncated to [maxLength] characters. Never throws: returns [Redactor.MASK] if any step fails.
 */
@Suppress("TooGenericExceptionCaught", "SwallowedException")
internal fun sanitizeCrashText(text: String, homeDir: String?, maxLength: Int = MaxCrashMessageLength): String =
    try {
        // Bounds regex work on huge messages; a cut never exposes more than the uncut text would.
        var result = Redactor.redact(text.take(maxLength * PreTruncationFactor))
        result = EmailRegex.replace(result, EmailMask)
        result = maskHome(result, homeDir)
        if (result.length > maxLength) result.take(maxLength - Ellipsis.length) + Ellipsis else result
    } catch (e: Throwable) {
        // Includes StackOverflowError from regex backtracking: a crash path must never throw.
        Redactor.MASK
    }

private fun maskHome(text: String, homeDir: String?): String {
    val home = homeDir?.trimEnd('/', '\\')
    // "/" or "C:" would mask every path separator; such a home directory is ignored.
    if (home == null || home.length < MinHomeLength) return text
    return listOf(home, home.replace('\\', '/'), home.replace('/', '\\'))
        .distinct()
        .fold(text) { acc, variant -> acc.replace(variant, "~", ignoreCase = true) }
}

private const val MinHomeLength = 3

private const val PreTruncationFactor = 4
