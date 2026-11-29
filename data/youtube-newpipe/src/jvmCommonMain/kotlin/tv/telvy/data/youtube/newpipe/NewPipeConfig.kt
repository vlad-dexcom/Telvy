package tv.telvy.data.youtube.newpipe

import kotlin.time.Duration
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
) {
    init {
        require(languageTag.isNotBlank()) { "languageTag must not be blank" }
        require(country.length == 2) { "country must be an ISO 3166-1 alpha-2 code" }
        require(poTokenTimeout.isPositive() && cacheTtl.isPositive() && scriptTimeout.isPositive()) {
            "Timeouts must be positive"
        }
        require(cacheSize > 0) { "cacheSize must be positive" }
        require(maxResponseBytes > 0) { "maxResponseBytes must be positive" }
    }
}

private const val DefaultMaxResponseBytes = 16L * 1024 * 1024
