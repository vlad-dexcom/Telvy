package tv.telvy.data.youtube.newpipe

import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

public data class NewPipeConfig(
    /** BCP-47, e.g. "ru-RU" → NewPipe Localization. */
    val languageTag: String,
    /** ISO 3166-1 alpha-2 → NewPipe ContentCountry. */
    val country: String,
    /** Hard cap above potoken's mintTimeout (30 s). */
    val poTokenTimeout: Duration = 35.seconds,
    val cacheTtl: Duration = 5.minutes,
    val cacheSize: Int = 16,
    val maxResponseBytes: Long = DefaultMaxResponseBytes,
    /** Rhino wall-clock budget per JS call. */
    val scriptTimeout: Duration = 5.seconds,
    /** How long the `iframe_api` player id (and a remembered player JS failure) is reused (signed-in-streams §3.3). */
    val playerIdTtl: Duration = 1.hours,
    /**
     * Free heap required before the player JS is fetched and evaluated: below it, the deobfuscator fails with
     * `Unavailable(Unsupported, "player js <id>: heap")` instead of risking an OutOfMemoryError (§3.3 "Budgets").
     * The default covers the transient peak measured in-app on the TV emulator (~105–120 MiB above the baseline for
     * the 2.6 MB player, signed-in-streams §8.3) with some margin; no `largeHeap`, no Rhino memory cap.
     */
    val playerJsHeapHeadroom: Long = DefaultPlayerJsHeapHeadroom,
    /**
     * Size cap of the player JS download (signed-in-streams §3.3 step 2), below [maxResponseBytes]: the current
     * `tv-player-ias` is ~2.6 MB, and Rhino's compile time and transient heap grow with the input.
     */
    val maxPlayerJsBytes: Long = DefaultMaxPlayerJsBytes,
) {
    init {
        require(languageTag.isNotBlank()) { "languageTag must not be blank" }
        require(country.length == 2) { "country must be an ISO 3166-1 alpha-2 code" }
        require(
            poTokenTimeout.isPositive() && cacheTtl.isPositive() && scriptTimeout.isPositive() &&
                playerIdTtl.isPositive(),
        ) {
            "Timeouts must be positive"
        }
        require(cacheSize > 0) { "cacheSize must be positive" }
        require(maxResponseBytes > 0) { "maxResponseBytes must be positive" }
        require(playerJsHeapHeadroom >= 0) { "playerJsHeapHeadroom must not be negative" }
        require(maxPlayerJsBytes > 0) { "maxPlayerJsBytes must be positive" }
    }
}

private const val DefaultMaxResponseBytes = 16L * 1024 * 1024
private const val DefaultMaxPlayerJsBytes = 6L * 1024 * 1024
private const val DefaultPlayerJsHeapHeadroom = 128L * 1024 * 1024
