package tv.telvy.core.common

internal actual fun defaultLogSink(): LogSink = LogSink { level, tag, message, throwable ->
    val priority = when (level) {
        LogLevel.Verbose -> android.util.Log.VERBOSE
        LogLevel.Debug -> android.util.Log.DEBUG
        LogLevel.Info -> android.util.Log.INFO
        LogLevel.Warn -> android.util.Log.WARN
        LogLevel.Error -> android.util.Log.ERROR
    }
    val text = if (throwable == null) message else message + "\n" + throwable.stackTraceToString()
    android.util.Log.println(priority, tag, text)
}
