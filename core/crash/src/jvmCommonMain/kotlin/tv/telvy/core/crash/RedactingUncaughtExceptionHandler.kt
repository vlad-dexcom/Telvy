package tv.telvy.core.crash

import java.lang.Thread.UncaughtExceptionHandler

/**
 * Wraps the current default uncaught-exception handler so that it receives CrashSanitizer.sanitize(throwable).
 * Idempotent: does nothing if the current default is already a [RedactingUncaughtExceptionHandler].
 */
public fun installRedactingUncaughtExceptionHandler(homeDir: String? = null) {
    synchronized(HandlerLock) {
        val current = Thread.getDefaultUncaughtExceptionHandler()
        if (current is RedactingUncaughtExceptionHandler) return
        Thread.setDefaultUncaughtExceptionHandler(RedactingUncaughtExceptionHandler(current, homeDir))
    }
}

/** Shared by every default-handler installer in this module, so concurrent installs cannot lose a handler. */
internal val HandlerLock = Any()

/**
 * Passes a sanitized copy to [previous]; without one, prints it the way the JVM's ThreadGroup would (minus the raw
 * message).
 */
internal class RedactingUncaughtExceptionHandler(
    internal val previous: UncaughtExceptionHandler?,
    private val homeDir: String?,
) : UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        val sanitized = CrashSanitizer.sanitize(throwable, homeDir)
        if (previous != null) {
            previous.uncaughtException(thread, sanitized)
        } else {
            printUncaught(thread, sanitized, homeDir)
        }
    }
}

/** stderr output for an uncaught [sanitized] throwable when no other handler exists. */
internal fun printUncaught(thread: Thread, sanitized: Throwable, homeDir: String?) {
    System.err.print("Exception in thread \"" + CrashSanitizer.sanitizeText(thread.name, homeDir) + "\" ")
    sanitized.printStackTrace(System.err)
}
