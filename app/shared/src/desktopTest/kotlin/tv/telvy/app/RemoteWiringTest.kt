@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.app

import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.request.get
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import tv.telvy.core.network.HttpsOnly
import tv.telvy.data.auth.GoogleAuth
import tv.telvy.data.remote.DefaultRemoteControl
import tv.telvy.data.remote.RemotePlatform
import tv.telvy.data.remote.api.AppVisibility
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.data.remote.api.RemotePlaybackHub
import tv.telvy.feature.settings.RemotePairingResetter
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** remote-control AC-59, AC-60 (Desktop) and AC-61. */
class RemoteWiringTest {
    private val dir = Files.createTempDirectory("telvy-remote").toFile()

    @AfterTest
    fun tearDown() {
        stopKoin()
        dir.deleteRecursively()
    }

    @Test
    fun remoteControlAc60DesktopHasExactlyOneRemoteControl() {
        val plain = startKoin { modules(appModules(testModule(dir))) }.koin
        assertNull(plain.getOrNull<RemotePlaybackHub>())
        assertNull(plain.getOrNull<RemotePairingResetter>())
        stopKoin()
        val koin = startKoin { modules(appModules(testModule(dir), remoteModule)) }.koin
        val remote = koin.get<RemoteControl>()
        assertSame(koin.get<DefaultRemoteControl>(), remote)
        assertSame(koin.get<AppRemotePlaybackHub>(), koin.get<RemotePlaybackHub>())
        assertEquals(
            RemotePlatform.desktopScreenName(System.getProperty("os.name")),
            koin.get<RemotePlatform>().screenName
        )
        assertSame(AlwaysForeground, koin.get<AppVisibility>())
        assertTrue(koin.get<AppVisibility>().isForeground.value)
        assertNotNull(koin.get<RemotePairingResetter>())
    }

    /** AC-61: HTTPS-only, the www.youtube.com host guard, no GoogleAuth and no cookies. */
    @Test
    fun remoteControlAc61LoungeClientIsIsolated() {
        val koin = startKoin { modules(appModules(testModule(dir), remoteModule)) }.koin
        val client = koin.get<HttpClient>(LoungeHttpClient)
        assertNotNull(client.pluginOrNull(HttpsOnly))
        assertNull(client.pluginOrNull(GoogleAuth))
        assertNull(client.pluginOrNull(HttpCookies))
        listOf("https://example.com/api/lounge/x", "https://www.youtube.com/watch").forEach { url ->
            val failure = runBlocking { runCatching { client.get(url) }.exceptionOrNull() }
            assertEquals("Lounge request to a host that is not allowed", failure?.message, url)
        }
    }

    /** AC-59: a stop takes effect only after 10 s (a start within it cancels it); Desktop is always foreground. */
    @Test
    fun remoteControlAc59VisibilityDebouncesStops() = runTest {
        val started = MutableStateFlow(true)
        val visibility = DebouncedAppVisibility(started, backgroundScope, initial = true)
        runCurrent()
        assertTrue(visibility.isForeground.value)
        started.value = false
        advanceTimeBy(9.seconds)
        runCurrent()
        assertTrue(visibility.isForeground.value)
        started.value = true
        advanceTimeBy(20.seconds)
        runCurrent()
        assertTrue(visibility.isForeground.value)
        started.value = false
        advanceTimeBy(DebouncedAppVisibility.StopDebounce + 1.seconds)
        runCurrent()
        assertFalse(visibility.isForeground.value)
        started.value = true
        runCurrent()
        assertTrue(visibility.isForeground.value)
        assertTrue(AlwaysForeground.isForeground.value)
    }
}
