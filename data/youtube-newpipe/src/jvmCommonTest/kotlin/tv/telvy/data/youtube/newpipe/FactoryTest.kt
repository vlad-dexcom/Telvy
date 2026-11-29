package tv.telvy.data.youtube.newpipe

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.mozilla.javascript.ContextFactory
import org.schabi.newpipe.extractor.NewPipe
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.youtube.api.TrendingCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FactoryTest : LogCheckingTest() {
    @Test
    fun ac25CreateAppliesLocaleAndASecondCreateThrows() {
        val client = createHttpClient(MockEngine { respond("") }, NetworkConfig(userAgent = "test"))
        val config = NewPipeConfig(languageTag = "ru-RU", country = "ru")
        // Only this test calls the public create() in the test JVM.
        val source = NewPipeYouTubeSourceFactory.create(client, config)
        assertEquals("ru", NewPipe.getPreferredLocalization().languageCode)
        assertEquals("RU", NewPipe.getPreferredLocalization().countryCode)
        assertEquals("RU", NewPipe.getPreferredContentCountry().countryCode)
        assertIs<TelvyRhinoContextFactory>(ContextFactory.getGlobal())
        assertIs<KtorDownloader>((NewPipe.getDownloader() as TappingDownloader).let { it.delegateForTest })
        // AC-30: the default provider is UnavailablePoTokenProvider, bridged into NewPipe.
        assertNull(assertNotNull(NewPipeYouTubeSourceFactory.installedPoTokenBridge).getWebClientPoToken("dQw4w9WgXcQ"))
        source.updateLocale("de-AT", "AT")
        assertEquals("de", NewPipe.getPreferredLocalization().languageCode)
        assertEquals("AT", NewPipe.getPreferredContentCountry().countryCode)
        assertFailsWith<IllegalStateException> { NewPipeYouTubeSourceFactory.create(client, config) }
    }

    @Test
    fun ac17TrendingCategoriesUseTheMatchingKiosks() = runTest {
        val gateway = FakeGateway()
        val source = sourceWith(
            gateway,
            dispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler)),
            clock = FakeClock()
        )
        TrendingCategory.entries.forEach { source.trending(it).success() }
        assertEquals(
            listOf(
                "live",
                "trending_music",
                "trending_gaming",
                "trending_movies_and_shows",
                "trending_podcasts_episodes"
            )
                .map { "kiosk:$it" },
            gateway.calls,
        )
    }
}
