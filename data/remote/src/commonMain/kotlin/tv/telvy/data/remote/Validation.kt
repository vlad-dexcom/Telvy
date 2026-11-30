package tv.telvy.data.remote

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Validation rules V1–V11 of remote-control spec §3.3/§3.6. Pure; every rejection is a `null`/`false`. */
internal object Validation {
    private val ScreenId = Regex("[A-Za-z0-9_-]{8,128}")
    private val LinkCode = Regex("[0-9]{12}")
    private val DeviceId = Regex("[A-Za-z0-9_-]{1,128}")
    private val PairingCode = Regex("[A-Za-z0-9-]{8,64}")
    private val Seconds = Regex("[0-9]{1,6}(\\.[0-9]{1,9})?")
    private val Volume = Regex("[0-9]{1,3}")

    const val MAX_TIME_SECONDS: Double = 86_400.0
    const val MAX_NAME_CODE_POINTS: Int = 40
    private const val TOKEN_MIN = 16
    private const val TOKEN_MAX = 1024
    private const val PRINTABLE_FIRST = '!'
    private const val PRINTABLE_LAST = '~'
    private const val MAX_VOLUME = 100

    /** V1. */
    fun isScreenId(value: String): Boolean = ScreenId.matches(value)

    /** V1: printable ASCII (no space), 16..1024 chars. */
    fun isLoungeToken(value: String): Boolean =
        value.length in TOKEN_MIN..TOKEN_MAX && value.all { it in PRINTABLE_FIRST..PRINTABLE_LAST }

    /** V7. */
    fun isLinkCode(value: String): Boolean = LinkCode.matches(value)

    /** V8. */
    fun isDeviceId(value: String): Boolean = DeviceId.matches(value)

    /** V11. */
    fun isPairingCode(value: String): Boolean = PairingCode.matches(value)

    /** V5: decimal seconds, finite, 0..86 400. */
    @Suppress("ReturnCount")
    fun time(value: String?): Duration? {
        if (value == null || !Seconds.matches(value)) return null
        val seconds = value.toDoubleOrNull() ?: return null
        return if (seconds.isFinite() && seconds in 0.0..MAX_TIME_SECONDS) seconds.seconds else null
    }

    /** V6: integer 0..100. */
    fun volume(value: String?): Int? =
        value?.takeIf { Volume.matches(it) }?.toIntOrNull()?.takeIf { it in 0..MAX_VOLUME }

    /** V6: `"true"`/`"false"` only; [Invalid] otherwise; null when absent. */
    fun muted(value: String?): Tristate = when (value) {
        null -> Tristate.Absent
        "true" -> Tristate.True
        "false" -> Tristate.False
        else -> Tristate.Invalid
    }

    enum class Tristate { Absent, True, False, Invalid }
}

/**
 * V9: Unicode NFC, control/format characters (`Cc`, `Cf`, incl. bidi overrides and zero-width characters) removed,
 * trimmed, at most [Validation.MAX_NAME_CODE_POINTS] code points.
 */
internal expect fun sanitizeDeviceName(raw: String): String
