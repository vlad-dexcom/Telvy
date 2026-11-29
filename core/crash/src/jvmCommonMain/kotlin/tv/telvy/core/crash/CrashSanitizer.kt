package tv.telvy.core.crash

import tv.telvy.core.common.Redactor
import tv.telvy.core.common.redact

/**
 * Makes a throwable safe to report or store (plan §3.8/§3.9). Pure, never throws.
 *
 * In the JVM source set shared by Android and Desktop because it copies stack traces.
 */
public object CrashSanitizer {
    public const val MAX_MESSAGE_LENGTH: Int = MaxCrashMessageLength

    /**
     * Returns a copy with the original stack trace, cause chain and suppressed exceptions. Every message is
     * Redactor.redact(…) + email addresses → "[EMAIL]" + [homeDir] (if given) → "~", truncated to
     * [MAX_MESSAGE_LENGTH] and prefixed with the original class name ("java.io.IOException: …"), so a report still
     * shows the real exception type. If sanitizing fails, returns a throwable with message "[REDACTED]" and the
     * original stack trace. A throwable this function returned is returned unchanged (handler chains sanitize once).
     */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    public fun sanitize(throwable: Throwable, homeDir: String? = null): Throwable {
        if (throwable is SanitizedThrowable) return throwable
        return try {
            copy(Redactor.redact(throwable), homeDir)
        } catch (e: Throwable) {
            SanitizedThrowable(Redactor.MASK, null).also { it.stackTrace = stackTraceOf(throwable) }
        }
    }

    /** Same text rules for a single string (crash keys, thread names). */
    public fun sanitizeText(text: String, homeDir: String? = null): String = sanitizeCrashText(text, homeDir)

    /** [redacted] is the acyclic Redactor copy whose toString() is "<original class>[: <redacted message>]". */
    private fun copy(redacted: Throwable, homeDir: String?): SanitizedThrowable {
        val message = redacted.message
        val className = if (message == null) redacted.toString() else redacted.toString().removeSuffix(": $message")
        val text = when {
            // A nested sanitized copy already carries its class prefix.
            className == SanitizedThrowable::class.java.name -> message?.let { sanitizeCrashText(it, homeDir) }
            message == null -> className
            else -> "$className: ${sanitizeCrashText(message, homeDir)}"
        }
        return SanitizedThrowable(text ?: Redactor.MASK, redacted.cause?.let { copy(it, homeDir) }).also { result ->
            result.stackTrace = redacted.stackTrace
            redacted.suppressed.forEach { result.addSuppressed(copy(it, homeDir)) }
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun stackTraceOf(throwable: Throwable): Array<StackTraceElement> = try {
        throwable.stackTrace
    } catch (e: Throwable) {
        emptyArray()
    }
}

/**
 * Result of [CrashSanitizer.sanitize]. Its message already starts with the original class name, so `toString()`
 * (used by printStackTrace and crash reporters) is just the message.
 */
internal class SanitizedThrowable(message: String, cause: Throwable?) : Throwable(message, cause) {
    override fun toString(): String = message.orEmpty()
}
