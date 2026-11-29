package tv.telvy.core.common

internal actual fun defaultLogSink(): LogSink = LogSink { level, tag, message, throwable ->
    val line = "${level.name.first()}/$tag: $message"
    System.err.println(if (throwable == null) line else line + "\n" + throwable.stackTraceToString())
}
