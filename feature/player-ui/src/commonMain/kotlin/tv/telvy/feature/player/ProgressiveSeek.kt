package tv.telvy.feature.player

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Step model of a seek gesture (progressive-seek §3.1): a tap seeks [TapStep]; a held key moves a preview position
 * one step per [Tick], climbing one [Ladder] level per [LevelUp] held, capped at [CapFraction] of the duration.
 */
internal object ProgressiveSeek {
    val TapStep: Duration = PlayerViewModel.SeekStep
    val HoldDelay: Duration = 400.milliseconds
    val Tick: Duration = 250.milliseconds
    val LevelUp: Duration = 1.seconds
    val Ladder: List<Duration> = listOf(10.seconds, 30.seconds, 1.minutes, 2.minutes, 5.minutes, 10.minutes)
    const val CapFraction: Double = 0.02
    val EndMargin: Duration = 5.seconds

    /** Step for a hold that has lasted [held] (measured from hold start), for an item of [duration]. */
    fun step(held: Duration, duration: Duration): Duration {
        val level = (held.coerceAtLeast(Duration.ZERO) / LevelUp).toInt().coerceAtMost(Ladder.lastIndex)
        val cap = maxOf(TapStep, duration * CapFraction)
        return minOf(Ladder[level], cap)
    }

    /** Highest position a hold may move the preview to (§3.3 rule 2). */
    fun holdEnd(duration: Duration): Duration = if (duration <= EndMargin) duration else duration - EndMargin
}
