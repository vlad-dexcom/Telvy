package tv.telvy.player.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration

public data class DisplayMode(val id: Int, val width: Int, val height: Int, val refreshRate: Float)

/** Implemented by player-media3 on TV; Desktop and phones use [NoOpFrameRateController]. */
public interface FrameRateController {
    public val isSupported: Boolean
    public val currentMode: StateFlow<DisplayMode?>
    public val supportedModes: StateFlow<List<DisplayMode>>

    /** Suspends until the switch is reported done or a 5 s timeout; returns success. */
    public suspend fun switchTo(mode: DisplayMode): Boolean

    /** Restores the mode active before the first switchTo; no-op if nothing was switched. */
    public suspend fun restore()
}

/** isSupported = false, never switches. */
public object NoOpFrameRateController : FrameRateController {
    override val isSupported: Boolean = false
    override val currentMode: StateFlow<DisplayMode?> = MutableStateFlow<DisplayMode?>(null).asStateFlow()
    override val supportedModes: StateFlow<List<DisplayMode>> = MutableStateFlow(emptyList<DisplayMode>()).asStateFlow()

    override suspend fun switchTo(mode: DisplayMode): Boolean = false

    override suspend fun restore() {
        // Nothing was switched.
    }
}

public object FrameRateMatcher {
    /** Relative tolerance between refresh rate and k × frame rate. */
    public const val TOLERANCE: Float = 0.0005f

    private const val MAX_MULTIPLIER = 5
    private val NTSC_BASE_RATES = setOf(24, 30, 60)

    /**
     * Best mode for [frameRate] among modes with the current resolution (all modes if [current] is null):
     * refreshRate ≈ k × frameRate (k ∈ 1..5, within TOLERANCE), smallest k wins.
     * Integer metadata rates 24/30/60 also try the NTSC variant (×1000/1001) after the exact rate.
     * Returns null if nothing matches (caller keeps the current mode).
     */
    @Suppress("ReturnCount") // guard clauses
    public fun bestMode(frameRate: Float, modes: List<DisplayMode>, current: DisplayMode?): DisplayMode? {
        if (!(frameRate > 0f) || frameRate.isInfinite()) return null
        val candidates = if (current == null) {
            modes
        } else {
            modes.filter { it.width == current.width && it.height == current.height }
        }
        if (candidates.isEmpty()) return null
        val rounded = frameRate.roundToInt()
        val isIntegerRate = abs(frameRate - rounded) < INTEGER_EPSILON
        val rates = buildList {
            add(frameRate.toDouble())
            if (isIntegerRate && rounded in NTSC_BASE_RATES) add(rounded * NTSC_NUMERATOR / NTSC_DENOMINATOR)
        }
        for (rate in rates) {
            for (k in 1..MAX_MULTIPLIER) {
                val target = rate * k
                val match = candidates
                    .filter { abs(it.refreshRate - target) / target <= TOLERANCE }
                    .minByOrNull { abs(it.refreshRate - target) }
                if (match != null) return match
            }
        }
        return null
    }

    private const val INTEGER_EPSILON = 0.001f
    private const val NTSC_NUMERATOR = 1000.0
    private const val NTSC_DENOMINATOR = 1001.0
}

public data class AfrSettings(
    val enabled: Boolean = false,
    /** Some TVs drop the first seconds after a switch. */
    val pauseDuringSwitch: Duration = Duration.ZERO,
)
