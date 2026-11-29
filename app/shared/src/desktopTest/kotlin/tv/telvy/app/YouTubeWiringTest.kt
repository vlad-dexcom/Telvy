package tv.telvy.app

import io.ktor.client.HttpClient
import kotlinx.coroutines.runBlocking
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DefaultDispatcherProvider
import tv.telvy.data.youtube.api.PoTokenProvider
import tv.telvy.data.youtube.api.TrendingCategory
import tv.telvy.data.youtube.api.UnavailablePoTokenProvider
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.home.HomeViewModel
import tv.telvy.feature.search.DatabaseSearchHistoryRepository
import tv.telvy.feature.search.SearchHistoryRepository
import tv.telvy.feature.search.SearchViewModel
import java.nio.file.Files
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

class YouTubeWiringTest {
    private val dir = Files.createTempDirectory("telvy-youtube").toFile()

    @AfterTest
    fun tearDown() {
        stopKoin()
        dir.deleteRecursively()
    }

    /**
     * features-public AC-23: NewPipe gets a dedicated plain client (not the GoogleApiHttpClient, not the shared one)
     * and UnavailablePoTokenProvider; the production factory is the NewPipe one. NewPipe itself is not initialised
     * here (it is process-global): a recording factory receives the arguments.
     */
    @Test
    fun ac23NewPipeGetsAPlainClientAndNoPoToken() {
        var received: Pair<HttpClient, PoTokenProvider>? = null
        val fake = FakeYouTubeSource()
        val koin = startKoin { modules(appModules(testModule(dir, fakeYouTube = false))) }.koin
        assertSame(NewPipeSourceFactory, koin.get<YouTubeSourceFactory>())
        koin.loadModules(
            listOf(
                module {
                    single<YouTubeSourceFactory> {
                        YouTubeSourceFactory { client, poToken ->
                            received = client to poToken
                            fake
                        }
                    }
                },
            ),
        )
        assertIs<LazyYouTubeSource>(koin.get<YouTubeSource>())
        assertNull(received, "resolving the binding creates nothing")
        val result = runBlocking { koin.get<YouTubeSource>().trending(TrendingCategory.Live) }
        assertEquals(fake.trendingResult, result)
        assertEquals(listOf("trending(Live, false)"), fake.calls)
        val (client, poToken) = received!!
        assertSame(koin.get<HttpClient>(YouTubeHttpClient), client)
        assertNotSame(koin.get<HttpClient>(GoogleApiHttpClient), client)
        assertNotSame(koin.get<HttpClient>(), client)
        assertNotSame(koin.get<HttpClient>(ImageHttpClient), client)
        assertSame(UnavailablePoTokenProvider, poToken)
    }

    /** features-public AC-23: the feature bindings resolve (§3.10). */
    @Test
    fun ac23FeatureBindingsResolve() {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        assertIs<DatabaseSearchHistoryRepository>(koin.get<SearchHistoryRepository>())
        assertIs<HomeViewModel>(koin.get<HomeViewModel>())
        assertIs<SearchViewModel>(koin.get<SearchViewModel>())
    }

    /** §6.2: NewPipe locale and country come from the system locale; the country falls back to US. */
    @Test
    fun newPipeConfigFromLocale() {
        val ru = newPipeConfig(Locale.forLanguageTag("ru-RU"))
        assertEquals("ru-RU", ru.languageTag)
        assertEquals("RU", ru.country)
        assertEquals("US", newPipeConfig(Locale.forLanguageTag("en")).country)
        assertEquals("US", newPipeConfig(Locale.forLanguageTag("es-419")).country)
        val root = newPipeConfig(Locale.ROOT)
        assertEquals("en-US", root.languageTag)
        assertEquals("US", root.country)
    }

    /** A failing creation is reported as AppError.Unknown (the contract never throws) and retried on the next call. */
    @Test
    fun lazySourceReportsCreationFailureAndRetries() = runBlocking {
        var attempts = 0
        val fake = FakeYouTubeSource()
        val source = LazyYouTubeSource(DefaultDispatcherProvider.io) {
            attempts++
            if (attempts == 1) throw SecurityException("foreign Rhino ContextFactory") else fake
        }
        val failure = source.searchSuggestions("x")
        assertIs<AppResult.Failure>(failure)
        assertIs<AppError.Unknown>(failure.error)
        assertEquals(fake.searchSuggestionsResult, source.searchSuggestions("x"))
        source.searchSuggestions("y")
        assertEquals(2, attempts)
    }
}
