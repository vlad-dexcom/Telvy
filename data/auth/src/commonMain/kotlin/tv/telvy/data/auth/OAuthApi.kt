package tv.telvy.data.auth

import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.parameters
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import tv.telvy.core.common.AppError
import tv.telvy.core.common.Redactor
import tv.telvy.core.network.CleartextRequestException
import tv.telvy.core.security.Secret
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal class DeviceCode(
    val deviceCode: Secret,
    val userCode: String,
    val verificationUrl: String?,
    val verificationUriComplete: String?,
    val expiresIn: Duration,
    val interval: Duration,
) {
    override fun toString(): String = "DeviceCode(expiresIn=$expiresIn, interval=$interval)"
}

internal class OAuthTokens(
    val accessToken: Secret,
    val refreshToken: Secret?,
    val expiresIn: Duration,
    val scope: String?,
) {
    override fun toString(): String = "OAuthTokens(expiresIn=$expiresIn, scope=$scope)"
}

internal sealed interface OAuthResult<out T> {
    data class Ok<T>(val value: T) : OAuthResult<T>

    /** An RFC 6749 / 8628 `error` code from a 4xx response. */
    data class Error(val code: String) : OAuthResult<Nothing>

    /** IO error or 5xx: may succeed if repeated. */
    data class Transient(val error: AppError) : OAuthResult<Nothing>

    /** Unparseable response; [message] never contains the body. */
    data class Malformed(val message: String) : OAuthResult<Nothing>
}

/** Raw OAuth calls on the plain (non-GoogleAuth) client; credentials only ever travel in form bodies. */
internal class OAuthApi(private val client: HttpClient) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun requestDeviceCode(): OAuthResult<DeviceCode> = post(
        YouTubeTvOAuthClient.DEVICE_CODE_URL,
        mapOf("client_id" to YouTubeTvOAuthClient.CLIENT_ID, "scope" to YouTubeTvOAuthClient.SCOPE),
    ) { body ->
        val deviceCode = body.string("device_code")
        val userCode = body.string("user_code")
        val expiresIn = body.long("expires_in")
        if (deviceCode == null || userCode == null || expiresIn == null) {
            null
        } else if (expiresIn <= 0) {
            null
        } else {
            DeviceCode(
                deviceCode = Secret(deviceCode),
                userCode = userCode,
                verificationUrl = body.string("verification_url") ?: body.string("verification_uri"),
                verificationUriComplete = body.string("verification_uri_complete"),
                expiresIn = expiresIn.seconds,
                interval = (body.long("interval")?.takeIf { it > 0 } ?: DEFAULT_INTERVAL_SECONDS).seconds,
            )
        }
    }

    suspend fun pollToken(deviceCode: Secret): OAuthResult<OAuthTokens> = post(
        YouTubeTvOAuthClient.TOKEN_URL,
        mapOf(
            "client_id" to YouTubeTvOAuthClient.CLIENT_ID,
            "client_secret" to YouTubeTvOAuthClient.CLIENT_SECRET,
            "device_code" to deviceCode.value,
            "grant_type" to YouTubeTvOAuthClient.DEVICE_GRANT_TYPE,
        ),
        ::parseTokens,
    )

    suspend fun refresh(refreshToken: Secret): OAuthResult<OAuthTokens> = post(
        YouTubeTvOAuthClient.TOKEN_URL,
        mapOf(
            "client_id" to YouTubeTvOAuthClient.CLIENT_ID,
            "client_secret" to YouTubeTvOAuthClient.CLIENT_SECRET,
            "refresh_token" to refreshToken.value,
            "grant_type" to "refresh_token",
        ),
        ::parseTokens,
    )

    /** Token in the form body, never in the query string (§3.8). */
    suspend fun revoke(token: Secret): OAuthResult<Unit> =
        post(YouTubeTvOAuthClient.REVOKE_URL, mapOf("token" to token.value)) { }

    private fun parseTokens(body: JsonObject): OAuthTokens? {
        val access = body.string("access_token")
        val expiresIn = body.long("expires_in")
        return if (access == null || expiresIn == null) {
            null
        } else {
            OAuthTokens(
                accessToken = Secret(access),
                refreshToken = body.string("refresh_token")?.let(::Secret),
                expiresIn = expiresIn.seconds,
                scope = body.string("scope"),
            )
        }
    }

    /**
     * Only an IOException (incl. timeouts) is a transient network error; any other failure is a client-side bug or
     * misconfiguration and becomes [OAuthResult.Malformed], so it is never shown as "No connection".
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun <T> post(
        url: String,
        form: Map<String, String>,
        parse: (JsonObject) -> T?,
    ): OAuthResult<T> {
        val response = try {
            client.submitForm(url, parameters { form.forEach { (name, value) -> append(name, value) } })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return failure(e)
        }
        return interpret(response, parse)
    }

    private fun failure(e: Exception): OAuthResult<Nothing> = when (e) {
        is CleartextRequestException -> OAuthResult.Malformed("Request blocked (${e::class.simpleName})")
        is IOException -> OAuthResult.Transient(AppError.Network(Redactor.redact(e.message.orEmpty()), e))
        else -> OAuthResult.Malformed("Request failed (${e::class.simpleName})")
    }

    @Suppress("TooGenericExceptionCaught", "ReturnCount")
    private suspend fun <T> interpret(response: HttpResponse, parse: (JsonObject) -> T?): OAuthResult<T> {
        val status = response.status.value
        if (status >= SERVER_ERROR) return OAuthResult.Transient(AppError.Http(status, "Server error"))
        val text = try {
            response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return failure(e)
        }
        val body = try {
            if (text.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(text).jsonObject
        } catch (_: IllegalArgumentException) {
            return OAuthResult.Malformed("Malformed response (HTTP $status)")
        }
        if (status in SUCCESS) {
            return parse(body)?.let { OAuthResult.Ok(it) }
                ?: OAuthResult.Malformed("Unexpected response fields (HTTP $status)")
        }
        val error = body.string("error") ?: return OAuthResult.Malformed("Unexpected error response (HTTP $status)")
        return OAuthResult.Error(error)
    }

    private companion object {
        const val DEFAULT_INTERVAL_SECONDS = 5L
        const val SERVER_ERROR = 500
        val SUCCESS = 200..299
    }
}

internal fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.long(name: String): Long? =
    (this[name] as? JsonPrimitive)?.let { it.longOrNull ?: it.content.toLongOrNull() }
