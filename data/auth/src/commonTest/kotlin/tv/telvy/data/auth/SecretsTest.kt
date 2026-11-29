@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.auth

import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.network.HttpLogLevel
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.security.Secret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val Access3 = "ya29.access-token-three-FFFF"

class SecretsTest {
    private val secrets = listOf(
        Access1,
        Access2,
        Refresh1,
        Refresh2,
        DeviceCodeValue,
        UserCode,
        YouTubeTvOAuthClient.CLIENT_SECRET,
        Email,
        Access3,
    )

    private fun Throwable.messages(): List<String> =
        listOfNotNull(message, toString()) + (cause?.takeIf { it !== this }?.messages() ?: emptyList())

    @Test
    fun ac32NoSecretReachesTheLog() = runTest {
        val previousLevel = Log.minLevel
        Log.minLevel = LogLevel.Verbose
        try {
            val env = AuthEnv(this, HttpLogLevel.Headers)
            val sink = env.logs
            val repository = env.repository()
            // AC-3
            env.google.pollReplies += listOf(oauthError("authorization_pending", 428), tokens())
            val account = env.signInAccount(repository)
            // AC-19 (with rotation)
            advanceTimeBy(2.hours)
            env.google.refreshReplies += tokens(Access2, Refresh2)
            repository.accessToken(account.id)
            // AC-30 through a GoogleAuth client on the same engine
            var unauthorizedOnce = true
            env.google.otherReply = {
                if (unauthorizedOnce) {
                    unauthorizedOnce = false
                    Reply.Json(HttpStatusCode.Unauthorized.value, "{}")
                } else {
                    ok("{}")
                }
            }
            env.google.refreshReplies += tokens(Access3, refresh = null)
            val google = createGoogleApiClient(
                env.engine,
                NetworkConfig("Telvy/test", logLevel = HttpLogLevel.Headers),
                repository,
            ) { repository.activeAccount.value?.id }
            google.get("https://www.youtube.com/youtubei/v1/browse")
            google.get("https://www.youtube.com/youtubei/v1/browse")
            // AC-24 (revoke fails, so a warning is logged too)
            env.google.revokeReply = Reply.Io
            repository.signOut(account.id)

            val browse = env.google.requests.filter { it.url.host == "www.youtube.com" }
            assertEquals(
                listOf("Bearer $Access2", "Bearer $Access3", "Bearer $Access3"),
                browse.map { it.headers[HttpHeaders.Authorization] },
            )
            assertTrue(sink.entries.any { "Authorization" in it.message }, "headers were logged (redacted)")
            assertTrue(sink.entries.any { it.level == LogLevel.Warn }, "warnings were logged")
            val logged = sink.entries.flatMap { listOf(it.message) + (it.throwable?.messages() ?: emptyList()) }
            secrets.forEach { secret ->
                assertFalse(logged.any { secret in it }, "log contains a secret: ${logged.filter { secret in it }}")
            }
        } finally {
            Log.minLevel = previousLevel
        }
    }

    @Test
    fun ac33ToStringsHideTokens() {
        val expiresAt = Instant.fromEpochMilliseconds(1)
        val credential = StoredCredential(Secret(Refresh1), Secret(Access1), 1, "s")
        val tokens = OAuthTokens(Secret(Access1), Secret(Refresh1), 1.seconds, "s")
        val objects: List<Any> = listOf(
            DeviceFlowState.AwaitingUser(
                UserCode,
                "https://www.google.com/device",
                "https://www.google.com/device?c=$UserCode",
                expiresAt,
            ),
            TokenResult.Token(Secret(Access1), expiresAt),
            credential,
            tokens,
            DeviceCode(Secret(DeviceCodeValue), UserCode, null, null, 1.seconds, Duration.ZERO),
            DeviceAuthorization.Outcome.Authorized(tokens, Secret(Refresh1)),
            AccountEntry("id", StoredProfile("x", "Name", Email, null), credential),
            AuthState(false, listOf(AccountEntry("id", StoredProfile("x", "Name", Email, null), credential)), "id"),
            AppResult.Success(TokenResult.Token(Secret(Access1), expiresAt)),
        )
        objects.forEach { value ->
            val text = value.toString()
            secrets.forEach { assertFalse(it in text, "$text contains a secret") }
        }
        assertEquals("[REDACTED]", Secret(Access1).toString())
    }
}
