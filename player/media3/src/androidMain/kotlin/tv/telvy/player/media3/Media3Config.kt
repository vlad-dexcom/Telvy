package tv.telvy.player.media3

public data class Media3Config(
    /** Device is a TV (leanback). Enables the TV-only renderer guard (AC-12) and AFR support (AC-14). */
    val isTv: Boolean,
    /** Media3's global log level stays LOG_LEVEL_OFF unless true (debug builds only; spec §5 row 3.8). */
    val verboseLogging: Boolean = false,
)
