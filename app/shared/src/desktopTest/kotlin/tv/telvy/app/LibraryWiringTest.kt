@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.parameter.parametersOf
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.database.DatabaseDriverFactory
import tv.telvy.core.database.createDatabase
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.auth.AccountProfile
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.DefaultAuthRepository
import tv.telvy.data.auth.DeviceFlowState
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.PlaybackHistory
import tv.telvy.data.youtube.innertube.InnerTubeAuthenticatedYouTube
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import tv.telvy.feature.library.DatabaseLocalWatchHistory
import tv.telvy.feature.library.DefaultPlaybackHistory
import tv.telvy.feature.library.HistoryOwner
import tv.telvy.feature.library.LocalWatchEntry
import tv.telvy.feature.library.LocalWatchHistory
import tv.telvy.feature.player.PlayerArgs
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.player.PlayerViewModel
import tv.telvy.feature.player.UnavailablePlayerEngine
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** library wiring (library §3.8) and the purge against the real auth repository (AC-13a). */
class LibraryWiringTest {
    private val dir = Files.createTempDirectory("telvy-library-di").toFile()
    private val previousSink = Log.sink

    @AfterTest
    fun tearDown() {
        stopKoin()
        Log.sink = previousSink
        dir.deleteRecursively()
    }

    /**
     * library §3.8 (PR-L2): a PlaybackHistory that fails to be created (e.g. the database cannot be opened) falls
     * back to PlaybackHistory.None, so the player does not wait forever; only the error type is logged.
     */
    @Test
    fun playbackHistoryLoaderFallsBackToNoneWhenCreationFails() = runTest {
        val sink = RecordingLogSink()
        Log.sink = sink
        val background = PlaybackHistoryLoader(StandardTestDispatcher(testScheduler)) {
            throw IllegalStateException("cannot open /secret/path/telvy.db")
        }
        val state = background.start()
        assertNull(state.value)
        advanceUntilIdle()
        assertSame(PlaybackHistory.None, state.value)
        assertSame(PlaybackHistory.None, PlaybackHistoryLoader(null) { error("db") }.start().value)
        val warnings = sink.entries.filter { it.tag == "PlaybackHistoryLoader" }
        assertEquals(2, warnings.size)
        assertTrue(warnings.all { it.level == LogLevel.Warn && "secret" !in it.message && it.throwable == null })
    }

    /**
     * library §3.8 (PR-L2): once the loader has fallen back to PlaybackHistory.None, the PlayerViewModel binding uses
     * that result; it neither retries the failing creation (on the main thread) nor throws.
     */
    @Test
    fun playerViewModelBindingUsesTheLoaderFallbackWithoutRecreatingHistory() {
        Log.sink = RecordingLogSink()
        var attempts = 0
        val failingHistory = module {
            single<PlayerEngine> { UnavailablePlayerEngine }
            single<PlaybackHistory> {
                attempts++
                throw IllegalStateException("cannot open telvy.db")
            }
            single { PlaybackHistoryLoader(null) { getKoin().get<PlaybackHistory>() } }
        }
        val koin = startKoin { modules(appModules(testModule(dir), failingHistory)) }.koin
        assertSame(PlaybackHistory.None, koin.get<PlaybackHistoryLoader>().start().value)
        assertEquals(1, attempts)

        Dispatchers.setMain(StandardTestDispatcher())
        try {
            val args = PlayerArgs(VideoId("dQw4w9WgXcQ"), null, Duration.ZERO)
            assertIs<PlayerViewModel>(koin.get<PlayerViewModel> { parametersOf(args) })
            assertEquals(1, attempts)
        } finally {
            Dispatchers.resetMain()
        }
    }

    /** AC-27: AuthenticatedYouTube is the InnerTube instance (one per app) and no HttpClient binding is added. */
    @Test
    fun ac27AuthenticatedYouTubeIsTheInnerTubeInstance() {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        val youtube = koin.get<AuthenticatedYouTube>()
        assertIs<InnerTubeAuthenticatedYouTube>(youtube)
        assertSame(youtube, koin.get<AuthenticatedYouTube>())
        assertIs<DatabaseLocalWatchHistory>(koin.get<LocalWatchHistory>())
        assertIs<DefaultPlaybackHistory>(koin.get<PlaybackHistory>())
        // libraryModule binds no HttpClient: the graph without it has the same clients.
        val clients = koin.getAll<HttpClient>()
        val withoutLibrary = koinApplication { modules(appModules(testModule(dir)).filter { it !== libraryModule }) }
        try {
            assertEquals(withoutLibrary.koin.getAll<HttpClient>().size, clients.size)
        } finally {
            withoutLibrary.close()
        }
        assertEquals(clients.size, clients.toSet().size)
        clients.forEach { assertNotSame<Any>(it, youtube) }
    }

    /** AC-13a: a real DefaultAuthRepository with A and B stored deletes none of their rows on start. */
    @Test
    fun ac13aRealRepositoryKeepsStoredAccountsRowsOnStart() = runTest {
        Log.sink = RecordingLogSink()
        val storage = InMemorySecureStorage()
        val first = repository(storage)
        val a = signIn(first, "gaia-a")
        val b = signIn(first, "gaia-b")

        val dbFile = File(dir, "telvy.db")
        val clock = FakeClock()
        val dispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler))
        DatabaseDriverFactory(dbFile).create().use { driver ->
            val local = DatabaseLocalWatchHistory(createDatabase(driver), clock, dispatchers)
            listOf(HistoryOwner.Guest, HistoryOwner.account(a), HistoryOwner.account(b)).forEach {
                local.put(it, entry())
            }

            // App restart: a new repository on the same storage, next to the database that holds the rows.
            val restarted = repository(storage)
            val youtube = FakeAuthenticatedYouTube()
            DefaultPlaybackHistory(youtube, restarted, local, FakeSettingsForWiring, clock, backgroundScope)
            restarted.loadState.first { it != AuthLoadState.Loading }
            advanceTimeBy(1.hours)
            assertEquals(AuthLoadState.Loaded, restarted.loadState.value)
            assertEquals(listOf(a, b), restarted.accounts.value.map { it.account.id })
            listOf(HistoryOwner.Guest, HistoryOwner.account(a), HistoryOwner.account(b)).forEach {
                assertEquals(1, local.observe(it).first().size, "$it")
            }

            // The purge is live: signing A out now removes exactly A's rows.
            restarted.signOut(a)
            advanceTimeBy(1.hours)
            assertEquals(0, local.observe(HistoryOwner.account(a)).first().size)
            assertEquals(1, local.observe(HistoryOwner.account(b)).first().size)
            assertEquals(1, local.observe(HistoryOwner.Guest).first().size)
        }
    }

    private fun TestScope.repository(storage: InMemorySecureStorage): DefaultAuthRepository {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = MockEngine { request ->
            val body = if (request.url.encodedPath == "/device/code") DeviceCodeJson else TokensJson
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val client = createHttpClient(engine, NetworkConfig(userAgent = "Telvy/test"))
        return DefaultAuthRepository(
            storage = storage,
            oauthHttpClient = client,
            profileSource = { AppResult.Success(AccountProfile(profiles.single(), "Name", null, null)) },
            clock = FakeClock(Instant.fromEpochMilliseconds(1_800_000_000_000)),
            dispatchers = TestDispatcherProvider(dispatcher),
            scope = backgroundScope,
        )
    }

    private val profiles = mutableListOf<String>()

    @Suppress("RedundantSuspendModifier") // Flow.last() suspends; detekt resolves it without the coroutines types.
    private suspend fun signIn(repository: DefaultAuthRepository, externalId: String): String {
        profiles.clear()
        profiles += externalId
        val state = repository.signIn().last()
        return assertIs<DeviceFlowState.SignedIn>(state).account.id
    }

    private fun entry() = LocalWatchEntry(
        video = VideoId("dQw4w9WgXcQ"),
        title = "T",
        channel = ChannelRef(ChannelId("UC" + "c".repeat(22)), "C"),
        position = 30.seconds,
        duration = 600.seconds,
        updatedAt = Instant.fromEpochMilliseconds(0),
    )
}

private const val DeviceCodeJson = """{"device_code":"dc","user_code":"ABCD-EFGH","expires_in":1800,""" +
    """"verification_url":"https://www.google.com/device","interval":5}"""
private const val TokensJson = """{"access_token":"ya29.test","expires_in":3600,"refresh_token":"1//r",""" +
    """"scope":"s","token_type":"Bearer"}"""

/** Defaults only (RecordWatchHistory on). */
private object FakeSettingsForWiring : Settings {
    override fun <T> observe(key: SettingKey<T>): Flow<T> = flowOf(key.default)

    override suspend fun <T> get(key: SettingKey<T>): T = key.default

    override suspend fun <T> set(key: SettingKey<T>, value: T) = Unit

    override suspend fun reset(key: SettingKey<*>) = Unit
}
