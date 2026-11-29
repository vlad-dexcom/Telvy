package tv.telvy.core.network

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

public data class NetworkConfig(
    val userAgent: String,
    val connectTimeout: Duration = 15.seconds,
    val requestTimeout: Duration = 30.seconds,
    val socketTimeout: Duration = 30.seconds,
    /**
     * Retries on IOException and 5xx with exponential backoff — only for idempotent methods (GET, HEAD, OPTIONS, PUT,
     * DELETE, TRACE) or requests marked with [retryNonIdempotent]. [CleartextRequestException] is never retried.
     */
    val maxRetries: Int = 2,
    val logLevel: HttpLogLevel = HttpLogLevel.None,
) {
    init {
        require(maxRetries >= 0) { "maxRetries must be non-negative" }
        require(connectTimeout.isPositive() && requestTimeout.isPositive() && socketTimeout.isPositive()) {
            "Timeouts must be positive"
        }
    }
}

/** Bodies are never logged. */
public enum class HttpLogLevel { None, Info, Headers }
