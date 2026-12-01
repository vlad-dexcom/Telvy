package tv.telvy.data.youtube.innertube

import io.ktor.http.Url
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.Log
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.network.CleartextRequestException
import tv.telvy.data.auth.AccessTokenProvider
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.TokenResult
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.TimeSource

/** Account snapshot, token pre-flight and the post-response account check (§3.3 "Call lifecycle"). */
internal class AccountCalls(private val auth: AuthRepository, private val tokens: AccessTokenProvider) {
    fun activeAccountId(): String? = auth.activeAccount.value?.id

    /** Whether [accountId] is still listed by the repository (signed out or removed accounts are not). */
    fun isListed(accountId: String): Boolean = auth.accounts.value.any { it.account.id == accountId }

    /**
     * IDs of the listed accounts after each account change, only once the account state is loaded (an empty list
     * while loading means "unknown"). The flows are only a trigger; the current values are read load state first
     * (AuthRepository contract).
     */
    fun listedAccountIds(): Flow<Set<String>> = combine(auth.loadState, auth.accounts) { _, _ -> }.mapNotNull {
        if (auth.loadState.value != AuthLoadState.Loaded) return@mapNotNull null
        auth.accounts.value.mapTo(mutableSetOf()) { it.account.id }
    }

    /** Lifecycle step 2: `null` when a token is available, so the GoogleAuth plugin will attach one. */
    suspend fun preflight(accountId: String): AppError? = when (val result = tokens.accessToken(accountId)) {
        is TokenResult.Token -> null
        TokenResult.NotSignedIn -> authRequired(AuthRequiredReason.NotSignedIn)
        TokenResult.ReauthRequired -> authRequired(AuthRequiredReason.ReauthRequired)
        TokenResult.SecureStorageUnavailable -> authRequired(AuthRequiredReason.SecureStorageUnavailable)
        is TokenResult.Failure -> result.error
    }
}

/** Requests of one call, all as [accountId]. The token pre-flight runs once, before the first request. */
internal class AccountScope(
    val accountId: String,
    private val calls: AccountCalls,
    private val http: InnerTubeHttp,
) {
    private var preflightPassed = false

    /**
     * Sends [json] to [endpoint] and returns the parsed body. [forbiddenMeansPrivate] maps HTTP 403 to
     * `Unavailable(Private)` (account-visible targets: playlists and videos).
     */
    suspend fun post(endpoint: Endpoint, json: String, forbiddenMeansPrivate: Boolean = false): AppResult<JsonObject> {
        ensureToken()
        val mark = TimeSource.Monotonic.markNow()
        val reply = http.post(endpoint, accountId, json)
        Log.d(TAG) { "${endpoint.path} → ${reply.status} in ${mark.elapsedNow().inWholeMilliseconds} ms" }
        val body = reply.body
        return if (body == null) {
            AppResult.Failure(statusError(endpoint.path, reply.status, forbiddenMeansPrivate))
        } else {
            parseBody(endpoint.path, body)
        }
    }

    suspend fun ping(url: Url, name: String): AppResult<Unit> {
        ensureToken()
        val reply = http.ping(url, accountId)
        Log.d(TAG) { "$name → ${reply.status}" }
        return if (reply.status in SUCCESS) {
            AppResult.Success(Unit)
        } else {
            AppResult.Failure(statusError(name, reply.status))
        }
    }

    private suspend fun ensureToken() {
        if (preflightPassed) return
        calls.preflight(accountId)?.let { throw PreflightFailure(it) }
        preflightPassed = true
    }
}

/** Ends a call with [error] before any request is sent. */
internal class PreflightFailure(val error: AppError) : RuntimeException("Pre-flight failed")

internal const val TAG = "InnerTube"

private val SUCCESS = 200..299
private val json = Json { ignoreUnknownKeys = true }

internal fun authRequired(reason: AuthRequiredReason): AppError.AuthRequired =
    AppError.AuthRequired(reason, "Sign-in required (${reason.name})")

internal fun notSignedIn(): AppResult.Failure = AppResult.Failure(authRequired(AuthRequiredReason.NotSignedIn))

/** Error table of §3.3; the message holds only the endpoint name and the status. */
internal fun statusError(name: String, status: Int, forbiddenMeansPrivate: Boolean = false): AppError = when {
    status == HttpUnauthorized -> authRequired(AuthRequiredReason.ReauthRequired)
    status == HttpTooManyRequests -> AppError.Unavailable(UnavailableReason.BotCheck, "$name: HTTP $status")
    status == HttpNotFound -> AppError.Unavailable(UnavailableReason.NotFound, "$name: HTTP $status")
    status == HttpForbidden && forbiddenMeansPrivate ->
        AppError.Unavailable(UnavailableReason.Private, "$name: HTTP $status")
    else -> AppError.Http(status, "$name failed: HTTP $status")
}

@Suppress("ReturnCount")
private fun parseBody(name: String, body: String): AppResult<JsonObject> {
    val root = try {
        json.parseToJsonElement(body) as? JsonObject
    } catch (_: SerializationException) {
        null
    } ?: return AppResult.Failure(AppError.Parsing("$name: malformed response"))
    val error = root["error"] as? JsonObject ?: return AppResult.Success(root)
    val message = (error["message"] as? JsonPrimitive)?.content.orEmpty()
    // "Sign in to confirm you're not a bot": matched, never copied into the AppError message.
    return if (BotCheckText.containsMatchIn(message)) {
        AppResult.Failure(AppError.Unavailable(UnavailableReason.BotCheck, "$name: bot check"))
    } else {
        AppResult.Failure(AppError.Parsing("$name: error response"))
    }
}

/** Maps an exception of a call; the message never contains the exception text (it may hold URLs). */
internal fun mapThrowable(name: String, error: Throwable): AppError = when (error) {
    is CancellationException -> throw error
    is CleartextRequestException -> AppError.Security("$name: cleartext request blocked")
    is UnsafeServerUrlException -> AppError.Security("$name: server-provided URL rejected")
    is ResponseTooLargeException -> AppError.Parsing("$name: response too large")
    is SerializationException, is MalformedResponseException -> AppError.Parsing("$name: unexpected response")
    is IOException -> AppError.Network("$name: network error (${error::class.simpleName})")
    else -> AppError.Unknown("$name failed (${error::class.simpleName})")
}

/** A 2xx response without the expected root renderer. */
internal class MalformedResponseException : IllegalStateException("Unexpected response")

private val BotCheckText = Regex("not a bot", RegexOption.IGNORE_CASE)
private const val HttpUnauthorized = 401
private const val HttpForbidden = 403
private const val HttpNotFound = 404
private const val HttpTooManyRequests = 429
