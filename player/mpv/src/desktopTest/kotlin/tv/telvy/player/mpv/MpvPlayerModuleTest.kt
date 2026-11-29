package tv.telvy.player.mpv

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineConfig
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.test.verify.verify
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.network.NetworkConfig
import tv.telvy.player.api.DecoderCapabilities
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.PlayerError
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/** AC-26: without natives the module binds UnavailablePlayerController and the graph still resolves. */
class MpvPlayerModuleTest {
    @AfterTest
    fun tearDown() {
        stopKoin()
    }

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun ac26ModuleGraphVerifies() {
        mpvPlayerModule.verify(
            extraTypes = listOf(
                HttpClient::class,
                DispatcherProvider::class,
                NetworkConfig::class,
                HttpClientEngine::class,
                HttpClientEngineConfig::class,
                Function1::class,
            ),
        )
    }

    @Test
    fun ac26UnavailableNativesBindAnUnavailableController() {
        val server = FixtureServer()
        val koin = startKoin {
            allowOverride(true)
            modules(
                mpvPlayerModule,
                module {
                    single<MpvLoadResult> { MpvLoadResult.Unavailable(MpvLoadResult.Reason.NativesMissing) }
                    single { server.client() }
                    single<DispatcherProvider> { TestDispatchers }
                    single { NetworkConfig(userAgent = "Telvy/Test") }
                },
            )
        }.koin
        val controller = koin.get<PlayerController>()
        assertIs<UnavailablePlayerController>(controller)
        assertSame(MpvVideoSurfaceRenderer, koin.get<VideoSurfaceRenderer>())
        assertSame(NoDecoderCapabilities, koin.get<DecoderCapabilities>())
        controller.load(FixtureServer.item(), PlaybackPreferences(allowSoftwareDecoding = true))
        assertEquals(PlaybackStatus.Error, controller.state.value.status)
        assertEquals(PlayerError.UnsupportedFormat("Video player unavailable"), controller.state.value.error)
        controller.release()
    }

    @Test
    fun loadedNativesBindTheMpvController() {
        val runtime = requireRuntime()
        val server = FixtureServer()
        val koin = startKoin {
            allowOverride(true)
            modules(
                mpvPlayerModule,
                module {
                    single<MpvLoadResult> { MpvLoadResult.Loaded(runtime) }
                    single { server.client() }
                    single<DispatcherProvider> { TestDispatchers }
                },
            )
        }.koin
        val controller = koin.get<PlayerController>()
        assertIs<MpvPlayerController>(controller)
        assertSame(runtime.decoders, koin.get<DecoderCapabilities>())
        controller.release()
        controller.awaitReleased()
    }
}
