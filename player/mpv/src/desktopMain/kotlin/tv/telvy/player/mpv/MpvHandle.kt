package tv.telvy.player.mpv

import com.sun.jna.Memory
import com.sun.jna.Pointer
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.thread
import kotlin.concurrent.write

/**
 * One `mpv_handle` with the §3.2 options applied, plus the event thread. Thread-safe: libmpv's client API may be
 * called from any thread; [destroy] is idempotent.
 */
@Suppress("LongParameterList", "TooManyFunctions") // thin wrapper over the client API
internal class MpvHandle(
    val lib: MpvLib,
    profile: MpvOptions.Profile,
    userAgent: String,
    caFile: String? = MpvNatives.platformId()?.takeIf { it.startsWith("linux") }?.let { MpvOptions.linuxCaBundle() },
    extraOptions: List<Pair<String, String>> = emptyList(),
    /** mpv log level requested from the core; lines are filtered again by [Log.minLevel]. */
    logLevel: String = if (Log.minLevel <= LogLevel.Debug) "debug" else "warn",
    private val onEvent: (MpvEvent) -> Unit,
) {
    val ctx: Pointer = CLocale.ensureNumericC().let { lib.mpv_create() } ?: error("mpv_create failed")

    @Volatile
    private var destroyed = false

    /** Receives every mpv log line (all levels) before filtering; used by the AC-19 privacy test. */
    @Volatile
    var logListener: ((level: String, prefix: String, text: String) -> Unit)? = null

    private val eventThread: Thread

    init {
        for ((name, value) in MpvOptions.all(profile, userAgent, caFile) + extraOptions) {
            val rc = lib.mpv_set_option_string(ctx, name, value)
            check(rc >= 0) { "mpv option $name rejected: ${lib.mpv_error_string(rc)}" }
        }
        lib.mpv_request_log_messages(ctx, logLevel)
        check(lib.mpv_initialize(ctx) >= 0) { "mpv_initialize failed" }
        eventThread = thread(name = "mpv-events", isDaemon = true) { eventLoop() }
    }

    private fun eventLoop() {
        while (!destroyed) {
            val event = MpvEvent(lib.mpv_wait_event(ctx, -1.0))
            when (event.eventId) {
                MpvLib.EVENT_SHUTDOWN -> return
                MpvLib.EVENT_LOG_MESSAGE -> event.data?.let { forwardLog(MpvEventLogMessage(it)) }
                MpvLib.EVENT_NONE -> Unit
                else -> runCatching { onEvent(event) }.onFailure { Log.e(LogTag, it) { "event handler failed" } }
            }
        }
    }

    private fun forwardLog(message: MpvEventLogMessage) {
        val level = message.level.orEmpty()
        val prefix = message.prefix.orEmpty()
        val text = message.text.orEmpty().trimEnd()
        logListener?.invoke(level, prefix, text)
        // mpv never sees media URLs for VOD (telvy://); live URLs are masked by Redactor + PlayerError rules anyway.
        when (level) {
            "fatal", "error" -> Log.e(LogTag) { "[$prefix] $text" }
            "warn" -> Log.w(LogTag) { "[$prefix] $text" }
            "info" -> Log.i(LogTag) { "[$prefix] $text" }
            else -> Log.d(LogTag) { "[$prefix] $text" }
        }
    }

    /**
     * Every client call holds the read lock and is a no-op once [destroy] started, so a late caller (ticker, event
     * handler, test) can never touch a freed `mpv_handle`. [destroy] takes the write lock for `mpv_terminate_destroy`.
     */
    private val guard = ReentrantReadWriteLock()

    private inline fun <T> alive(dead: T, block: () -> T): T = guard.read { if (destroyed) dead else block() }

    fun command(vararg args: String): Int =
        alive(MPV_ERROR_UNINITIALIZED) { lib.mpv_command(ctx, arrayOf(*args, null)) }

    fun commandAsync(vararg args: String): Int =
        alive(MPV_ERROR_UNINITIALIZED) { lib.mpv_command_async(ctx, 0, arrayOf(*args, null)) }

    /** Async command whose completion arrives as EVENT_COMMAND_REPLY with [replyUserdata]. */
    fun commandAsyncWithReply(replyUserdata: Long, vararg args: String): Int =
        alive(MPV_ERROR_UNINITIALIZED) { lib.mpv_command_async(ctx, replyUserdata, arrayOf(*args, null)) }

    fun setProperty(name: String, value: String): Int =
        alive(MPV_ERROR_UNINITIALIZED) { lib.mpv_set_property_string(ctx, name, value) }

    fun getString(name: String): String? = alive(null) {
        lib.mpv_get_property_string(ctx, name)?.let { ptr ->
            try {
                ptr.getString(0, "UTF-8")
            } finally {
                lib.mpv_free(ptr)
            }
        }
    }

    fun getDouble(name: String): Double? = alive(null) {
        val mem = Memory(DOUBLE_SIZE)
        if (lib.mpv_get_property(ctx, name, MpvLib.FORMAT_DOUBLE, mem) >= 0) mem.getDouble(0) else null
    }

    fun getLong(name: String): Long? = alive(null) {
        val mem = Memory(LONG_SIZE)
        if (lib.mpv_get_property(ctx, name, MpvLib.FORMAT_INT64, mem) >= 0) mem.getLong(0) else null
    }

    fun observe(id: Long, name: String, format: Int) {
        alive(Unit) { lib.mpv_observe_property(ctx, id, name, format) }
    }

    /** Raw handle for calls that must happen while alive (stream callback registration, render contexts). */
    fun <T> withCtx(dead: T, block: (Pointer) -> T): T = alive(dead) { block(ctx) }

    fun destroy() {
        synchronized(this) {
            if (destroyed) return
            destroyed = true
        }
        // The handle must not be used by the event thread while it is destroyed: stop the loop first.
        lib.mpv_wakeup(ctx)
        if (Thread.currentThread() != eventThread) eventThread.join(JOIN_TIMEOUT_MS)
        // Waits for in-flight client calls (read lock holders) before the handle is freed.
        guard.write { lib.mpv_terminate_destroy(ctx) }
    }

    val isDestroyed: Boolean get() = destroyed

    val eventThreadAlive: Boolean get() = eventThread.isAlive

    private companion object {
        const val DOUBLE_SIZE = 8L
        const val LONG_SIZE = 8L
        const val JOIN_TIMEOUT_MS = 5_000L
        const val MPV_ERROR_UNINITIALIZED = -3
    }
}
