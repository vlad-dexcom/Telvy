package tv.telvy.core.testing

import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/** Manually driven [Clock]. */
public class FakeClock(public var now: Instant = Instant.fromEpochMilliseconds(0)) : Clock {
    override fun now(): Instant = now

    public fun advanceBy(d: Duration) {
        now += d
    }
}
