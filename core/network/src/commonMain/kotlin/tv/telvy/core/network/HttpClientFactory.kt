package tv.telvy.core.network

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.http.HttpMethod
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.AttributeKey
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import tv.telvy.core.common.Log
import tv.telvy.core.common.Redactor

/** Production client: OkHttp engine on Android and Desktop. */
public fun createHttpClient(config: NetworkConfig, block: HttpClientConfig<*>.() -> Unit = {}): HttpClient =
    createHttpClient(okHttpEngine(), config, block)

/** Same plugins on a supplied engine (tests use MockEngine). */
public fun createHttpClient(
    engine: HttpClientEngine,
    config: NetworkConfig,
    block: HttpClientConfig<*>.() -> Unit = {},
): HttpClient = createHttpClient(engine, config, RetryDelay.Exponential, block)

/**
 * Allows automatic retries for this request although its method is not idempotent. Use only when repeating the
 * request has no additional effect (e.g. a read-only InnerTube `POST /browse`).
 */
public fun HttpRequestBuilder.retryNonIdempotent() {
    attributes.put(RetryNonIdempotentKey, true)
}

internal enum class RetryDelay { Exponential, None }

internal fun createHttpClient(
    engine: HttpClientEngine,
    config: NetworkConfig,
    retryDelay: RetryDelay,
    block: HttpClientConfig<*>.() -> Unit,
): HttpClient = HttpClient(engine) {
    // HTTPS enforcement first, so it sees every request before any other plugin can act on it.
    install(HttpsOnly)
    install(UserAgent) { agent = config.userAgent }
    install(HttpTimeout) {
        connectTimeoutMillis = config.connectTimeout.inWholeMilliseconds
        requestTimeoutMillis = config.requestTimeout.inWholeMilliseconds
        socketTimeoutMillis = config.socketTimeout.inWholeMilliseconds
    }
    install(HttpRequestRetry) {
        retryIf(config.maxRetries) { request, response ->
            response.status.value in SERVER_ERRORS && isRetryable(request.method, request.attributes)
        }
        retryOnExceptionIf(config.maxRetries) { request, cause ->
            cause is IOException && cause !is CleartextRequestException &&
                isRetryable(request.method, request.attributes)
        }
        when (retryDelay) {
            RetryDelay.Exponential -> exponentialDelay()
            RetryDelay.None -> delayMillis(respectRetryAfterHeader = false) { 0L }
        }
    }
    followRedirects = true
    install(HttpRedirect) {
        checkHttpMethod = true
        allowHttpsDowngrade = false
    }
    install(ContentNegotiation) {
        json(Json { ignoreUnknownKeys = true })
    }
    install(Logging) {
        level = when (config.logLevel) {
            HttpLogLevel.None -> LogLevel.NONE
            HttpLogLevel.Info -> LogLevel.INFO
            HttpLogLevel.Headers -> LogLevel.HEADERS
        }
        sanitizeHeader { Redactor.isSensitiveHeader(it) }
        logger = object : Logger {
            override fun log(message: String) {
                Log.i(LOG_TAG) { message }
            }
        }
    }
    block()
}

internal expect fun okHttpEngine(): HttpClientEngine

private val RetryNonIdempotentKey = AttributeKey<Boolean>("TelvyRetryNonIdempotent")

private val IDEMPOTENT_METHODS = setOf(
    HttpMethod.Get,
    HttpMethod.Head,
    HttpMethod.Options,
    HttpMethod.Put,
    HttpMethod.Delete,
    HttpMethod("TRACE"),
)

private fun isRetryable(method: HttpMethod, attributes: io.ktor.util.Attributes): Boolean =
    method in IDEMPOTENT_METHODS || attributes.getOrNull(RetryNonIdempotentKey) == true

private val SERVER_ERRORS = 500..599
private const val LOG_TAG = "HTTP"
