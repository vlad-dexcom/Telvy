package tv.telvy.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import org.koin.dsl.module
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.navigation.SignInRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class TelvyAppSignInUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()
    private val oauthRequests = mutableListOf<String>()

    // The OAuth client is replaced so the test never reaches Google: the device-code request is rejected.
    private val fakeOAuth = module {
        single<HttpClient>(OAuthHttpClient) {
            createHttpClient(
                MockEngine { request ->
                    oauthRequests += request.url.toString()
                    respond(
                        """{"error":"invalid_client"}""",
                        HttpStatusCode.Unauthorized,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                },
                get<NetworkConfig>(),
            )
        }
    }

    @BeforeTest
    fun english() {
        Locale.setDefault(Locale.ENGLISH)
    }

    @AfterTest
    fun restoreLocale() {
        Locale.setDefault(previousLocale)
    }

    /** The sign-in route is registered, uses the Koin-provided SignInViewModel and pops itself on close. */
    @Test
    fun signInRouteShowsTheScreenAndClosesBack() = runComposeUiTest {
        start(fakeOAuth)
        app(DeviceType.Desktop, 1280.dp, 800.dp)
        runOnIdle { nav.navigate(SignInRoute) }
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTextCount("Sign-in is temporarily unavailable, update Telvy.") == 1
        }
        onNodeWithText("Sign in to YouTube").assertExists()
        assertEquals(listOf("https://oauth2.googleapis.com/device/code"), oauthRequests)

        onNodeWithText("Close").assertExists()
        press(Key.Escape)
        waitUntil { currentDestination() == TopLevelDestination.Home }
        assertEquals(TopLevelDestination.Home, currentDestination())
    }

    private fun androidx.compose.ui.test.ComposeUiTest.onAllNodesWithTextCount(text: String): Int =
        onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().size
}
