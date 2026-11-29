package tv.telvy.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.plugin
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.request.get
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import tv.telvy.core.common.AppResult
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.data.auth.AccountProfile
import tv.telvy.data.auth.AccountProfileSource
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DeviceFlowState
import tv.telvy.data.auth.GoogleAuth
import tv.telvy.data.dearrow.DeArrowService
import tv.telvy.data.ryd.RydService
import tv.telvy.data.sponsorblock.DatabaseSponsorBlockCategories
import tv.telvy.data.sponsorblock.SponsorBlockService
import tv.telvy.data.thirdparty.api.BrandingSource
import tv.telvy.data.thirdparty.api.DislikeSource
import tv.telvy.data.thirdparty.api.SponsorBlockCategories
import tv.telvy.data.thirdparty.api.SponsorBlockSegments
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

/** third-party §3.8 wiring and AC-7 client isolation (plan §3 item 3). */
class ThirdPartyWiringTest {
    private val dir = Files.createTempDirectory("telvy-thirdparty-di").toFile()

    @AfterTest
    fun tearDown() {
        stopKoin()
        dir.deleteRecursively()
    }

    /** A fake OAuth server (device flow answered at once) and profile, so that an account can really sign in. */
    private val signedInModule = module {
        single<HttpClient>(OAuthHttpClient) {
            createHttpClient(
                MockEngine { request ->
                    val body = if (request.url.encodedPath == "/device/code") {
                        """{"device_code":"dc","user_code":"ABCD-EFGH","expires_in":1800,"interval":1,""" +
                            """"verification_url":"https://www.google.com/device"}"""
                    } else {
                        """{"access_token":"ya29.fake-access","expires_in":3600,"token_type":"Bearer",""" +
                            """"scope":"s","refresh_token":"1//fake-refresh"}"""
                    }
                    respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                },
                get<NetworkConfig>(),
            )
        }
        single<AccountProfileSource> {
            AccountProfileSource { AppResult.Success(AccountProfile("ext-a", "Test A", null, null)) }
        }
    }

    @Test
    fun servicesAreBoundToTheThirdPartyImplementations() {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        assertIs<SponsorBlockService>(koin.get<SponsorBlockSegments>())
        assertIs<DatabaseSponsorBlockCategories>(koin.get<SponsorBlockCategories>())
        assertIs<RydService>(koin.get<DislikeSource>())
        assertIs<DeArrowService>(koin.get<BrandingSource>())
    }

    @Test
    fun ac7ThirdPartyClientsHaveNoAuthOrCookiePluginsAndAreSeparateInstances() {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        val thirdParty = listOf(SponsorBlockHttpClient, DeArrowHttpClient, RydHttpClient)
            .map { koin.get<HttpClient>(it) }
        val others = listOf(GoogleApiHttpClient, OAuthHttpClient, YouTubeHttpClient, ImageHttpClient)
            .map { koin.get<HttpClient>(it) } + koin.get<HttpClient>()
        thirdParty.forEach { client ->
            assertNull(client.pluginOrNull(GoogleAuth))
            assertNull(client.pluginOrNull(HttpCookies))
            (others + thirdParty).filter { it !== client }.forEach { assertFalse(it === client) }
        }
        assertEquals(3, thirdParty.toSet().size)
    }

    @Test
    fun ac7WithASignedInAccountThirdPartyRequestsCarryNoCredentials() = runBlocking {
        val koin = startKoin { modules(appModules(testModule(dir), signedInModule)) }.koin
        val state = withTimeout(30.seconds) {
            koin.get<AuthRepository>().signIn()
                .first { it is DeviceFlowState.SignedIn || it is DeviceFlowState.Failed }
        }
        assertIs<DeviceFlowState.SignedIn>(state)

        // Positive control: the Google API client of the same graph does attach the account's token.
        val google = capture(koin.get(GoogleApiHttpClient), "https://www.youtube.com/youtubei/v1/browse")
        assertNotNull(google[HttpHeaders.Authorization])

        listOf(
            SponsorBlockHttpClient to "https://sponsor.ajay.app/api/skipSegments/abcd",
            DeArrowHttpClient to "https://sponsor.ajay.app/api/branding/abcd",
            RydHttpClient to "https://returnyoutubedislikeapi.com/votes?videoId=dQw4w9WgXcQ",
        ).forEach { (qualifier, url) ->
            val headers = capture(koin.get(qualifier), url)
            assertNull(headers[HttpHeaders.Authorization], "$qualifier")
            assertNull(headers[HttpHeaders.Cookie], "$qualifier")
            assertFalse(headers.names().any { it.startsWith("X-Goog-", ignoreCase = true) }, "$qualifier")
        }
    }

    /** Headers of the request as handed to the engine; the request itself is aborted before the network. */
    @Suppress("RedundantSuspendModifier") // client.get suspends inside the inline runCatching
    private suspend fun capture(client: HttpClient, url: String): Headers {
        var captured: Headers? = null
        client.plugin(HttpSend).intercept { request ->
            captured = request.headers.build()
            throw CapturedException()
        }
        runCatching { client.get(url) }.exceptionOrNull().let { assertIs<CapturedException>(it) }
        return checkNotNull(captured)
    }

    private class CapturedException : RuntimeException()
}
