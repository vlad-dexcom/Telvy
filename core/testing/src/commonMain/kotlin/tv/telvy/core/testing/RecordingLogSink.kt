package tv.telvy.core.testing

import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update

/** Records everything written to it (thread-safe); install with `Log.sink = sink`. */
@OptIn(ExperimentalAtomicApi::class)
public class RecordingLogSink : LogSink {
    public data class Entry(val level: LogLevel, val tag: String, val message: String, val throwable: Throwable?)

    private val recorded = AtomicReference(emptyList<Entry>())

    public val entries: List<Entry>
        get() = recorded.load()

    override fun write(level: LogLevel, tag: String, message: String, throwable: Throwable?) {
        recorded.update { it + Entry(level, tag, message, throwable) }
    }
}
