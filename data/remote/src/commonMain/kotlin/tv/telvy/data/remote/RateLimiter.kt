package tv.telvy.data.remote

import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Token bucket on an injected [Clock]: [capacity] tokens, one token per [refillEvery]. Not thread-safe. */
internal class TokenBucket(private val capacity: Int, private val refillEvery: Duration, private val clock: Clock) {
    private var tokens = capacity.toDouble()
    private var last: Instant = clock.now()

    fun tryAcquire(): Boolean {
        val now = clock.now()
        val elapsed = now - last
        if (elapsed.isPositive()) {
            tokens = (tokens + elapsed / refillEvery).coerceAtMost(capacity.toDouble())
            last = now
        }
        if (tokens < 1.0) return false
        tokens -= 1.0
        return true
    }
}

/**
 * Sliding-window limits keyed by an arbitrary value (per source address, per device, or [Unit] for a global limit).
 * A request must fit into every window and then counts in all of them. At most [maxKeys] keys are remembered (oldest
 * forgotten). Not thread-safe.
 */
internal class WindowLimiter<K>(
    private val windows: List<Pair<Int, Duration>>,
    private val clock: Clock,
    private val maxKeys: Int = 256,
) {
    private val events = LinkedHashMap<K, ArrayDeque<Instant>>()
    private val longest = windows.maxOf { it.second }

    fun tryAcquire(key: K): Boolean {
        val now = clock.now()
        val log = events.remove(key) ?: ArrayDeque()
        while (log.isNotEmpty() && now - log.first() >= longest) log.removeFirst()
        val fits = windows.all { (limit, window) -> log.count { now - it < window } < limit }
        if (fits) log.addLast(now)
        events[key] = log
        while (events.size > maxKeys) events.remove(events.keys.first())
        return fits
    }
}

/** §3.3 / §3.6 rate limits and timings, in one place. */
internal object RemoteLimits {
    const val COMMAND_BURST: Int = 20
    val COMMAND_REFILL: Duration = 100.milliseconds
    const val QUEUE_BURST: Int = 3
    val QUEUE_REFILL: Duration = 1.seconds
    val PROMPT_INTERVAL: Duration = 60.seconds
    val LINK_CODE_INTERVAL: Duration = 30.seconds
    val LINK_CODE_REFRESH: Duration = 4.minutes
    val LINK_CODE_VALIDITY: Duration = 5.minutes
    val REGISTER_WINDOWS: List<Pair<Int, Duration>> = listOf(1 to 5.seconds, 20 to 1.hours)
    val HTTP_PER_SOURCE: List<Pair<Int, Duration>> = listOf(10 to 1.seconds, 60 to 1.minutes)
    val SSDP_PER_SOURCE: List<Pair<Int, Duration>> = listOf(2 to 1.seconds)
    val SSDP_TOTAL: List<Pair<Int, Duration>> = listOf(10 to 1.seconds)
}
