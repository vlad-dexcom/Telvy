package tv.telvy.data.auth

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppResult
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.security.Secret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

private object NoTokens : AccessTokenProvider {
    override suspend fun accessToken(accountId: String) = TokenResult.NotSignedIn

    override suspend fun refreshAfterRejection(accountId: String, rejected: Secret) = TokenResult.NotSignedIn
}

class ProfileSourceTest {
    private val sample = """
        {"actions":[{"getMultiPageMenuAction":{"menu":{"multiPageMenuRenderer":{"sections":[
          {"accountSectionListRenderer":{"contents":[{"accountItemSectionRenderer":{"contents":[
            {"accountItem":{"accountName":{"simpleText":"Other"},"isSelected":false,
              "serviceEndpoint":{"selectActiveIdentityEndpoint":{"supportedTokens":[
                {"datasyncIdToken":{"datasyncIdToken":"other||"}}]}}}},
            {"accountItem":{"accountName":{"runs":[{"text":"Jane "},{"text":"Doe"}]},"isSelected":true,
              "accountByline":{"simpleText":"jane@example.com"},
              "accountPhoto":{"thumbnails":[{"url":"//yt3.ggpht.com/small"},{"url":"https://yt3.ggpht.com/big"}]},
              "serviceEndpoint":{"selectActiveIdentityEndpoint":{"supportedTokens":[
                {"offlineCacheKeyToken":{"clientCacheKey":"cachekey"}},
                {"datasyncIdToken":{"datasyncIdToken":"gaia123||"}}]}}}}
          ]}}]}}]}}}}]}
    """.trimIndent()

    /** AC-13 relies on this source: a valid response becomes a profile; anything else is a Failure. */
    @Test
    fun ac13ParsesSelectedAccountWithExplicitBearer() = runTest {
        val engine = MockEngine {
            respond(sample, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val client = createGoogleApiClient(engine, NetworkConfig("Telvy/test"), NoTokens) { null }
        val result = InnerTubeAccountProfileSource(client).fetch(Secret("new-token"))
        assertEquals(
            AppResult.Success(AccountProfile("gaia123", "Jane Doe", "jane@example.com", "https://yt3.ggpht.com/big")),
            result,
        )
        val request = engine.requestHistory.single()
        assertEquals("Bearer new-token", request.headers[HttpHeaders.Authorization])
        assertEquals("/youtubei/v1/account/accounts_list", request.url.encodedPath)
    }

    @Test
    fun ac13FailuresAreReportedNotThrown() = runTest {
        listOf(HttpStatusCode.OK to "{}", HttpStatusCode.OK to "<html>", HttpStatusCode.Forbidden to sample)
            .forEach { (status, body) ->
                val client = createGoogleApiClient(MockEngine { respond(body, status) }, NetworkConfig("t"), NoTokens) {
                    null
                }
                assertIs<AppResult.Failure>(InnerTubeAccountProfileSource(client).fetch(Secret("t")))
            }
    }
}
