package tv.telvy.core.common

import kotlin.concurrent.Volatile

public enum class LogLevel { Verbose, Debug, Info, Warn, Error }

public fun interface LogSink {
    public fun write(level: LogLevel, tag: String, message: String, throwable: Throwable?)
}

/**
 * Process-wide logger. Every message (and the message of every logged throwable and its causes) passes through
 * [Redactor] before it reaches [sink], so a sink never receives a raw secret.
 */
public object Log {
    /** Defaults to Warn (release); app shells lower it for debug builds. */
    @Volatile
    public var minLevel: LogLevel = LogLevel.Warn

    /** Platform default: android.util.Log / stderr. */
    @Volatile
    public var sink: LogSink = defaultLogSink()

    public fun d(tag: String, message: () -> String) {
        write(LogLevel.Debug, tag, null, message)
    }

    public fun i(tag: String, message: () -> String) {
        write(LogLevel.Info, tag, null, message)
    }

    public fun w(tag: String, throwable: Throwable? = null, message: () -> String) {
        write(LogLevel.Warn, tag, throwable, message)
    }

    public fun e(tag: String, throwable: Throwable? = null, message: () -> String) {
        write(LogLevel.Error, tag, throwable, message)
    }

    private inline fun write(level: LogLevel, tag: String, throwable: Throwable?, message: () -> String) {
        if (level < minLevel) return
        sink.write(level, tag, Redactor.redact(message()), throwable?.let(::redactedThrowable))
    }
}

internal expect fun defaultLogSink(): LogSink

/** Copy of [throwable] (and its causes) with redacted messages; the platform keeps the original stack trace. */
internal expect fun redactedThrowable(throwable: Throwable): Throwable
