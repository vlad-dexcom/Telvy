package tv.telvy.core.common

/** Stand-in for a logged throwable: same stack trace and cause chain, but every message is redacted. */
internal class RedactedThrowable(
    private val originalClassName: String,
    message: String?,
    cause: Throwable?,
) : Throwable(message, cause) {
    override fun toString(): String = message?.let { "$originalClassName: $it" } ?: originalClassName
}

internal actual fun redactedThrowable(throwable: Throwable): Throwable = redact(throwable, HashSet())

private fun redact(throwable: Throwable, seen: MutableSet<Throwable>): Throwable {
    seen += throwable
    val cause = throwable.cause?.takeUnless { it in seen }?.let { redact(it, seen) }
    return RedactedThrowable(
        originalClassName = throwable::class.java.name,
        message = throwable.message?.let(Redactor::redact),
        cause = cause,
    ).also { copy ->
        copy.stackTrace = throwable.stackTrace
        throwable.suppressed.filterNot { it in seen }.forEach { copy.addSuppressed(redact(it, seen)) }
    }
}
