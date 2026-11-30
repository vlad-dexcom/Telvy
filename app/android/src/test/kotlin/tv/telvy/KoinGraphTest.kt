package tv.telvy

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import okio.Path
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.dsl.module
import org.koin.test.verify.verify
import tv.telvy.app.Distribution
import tv.telvy.app.authModule
import tv.telvy.app.coreModule
import tv.telvy.app.featuresModule
import tv.telvy.app.libraryModule
import tv.telvy.app.platformModule
import tv.telvy.app.settingsModule
import tv.telvy.app.thirdPartyModule
import tv.telvy.app.youtubeModule
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.feature.player.PlayerArgs
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.settings.BackupCrypto
import tv.telvy.feature.settings.CrashLogActions
import tv.telvy.feature.settings.SettingsEnvironment
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test

class KoinGraphTest {
    /**
     * AC-10 (app-shells and crash-reporting): platformModule() + coreModule + this variant's flavor module verify,
     * with Context as an extra type;
     * features-public AC-23: including youtubeModule and featuresModule; third-party AC-25: and thirdPartyModule;
     * library AC-27: including authModule and libraryModule.
     */
    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun ac10AndroidGraphVerifies() {
        val modules = listOf(
            platformModule(),
            coreModule,
            authModule,
            libraryModule,
            youtubeModule,
            featuresModule,
            thirdPartyModule,
            settingsModule,
            flavorModule,
        )
        module { includes(modules) }.verify(
            extraTypes = listOf(
                Context::class,
                // Constructor arguments that definitions build themselves rather than inject.
                String::class,
                Boolean::class,
                Path::class,
                Distribution::class,
                HttpClientEngine::class,
                HttpClientConfig::class,
                SqlDriver::class,
                // HomeViewModel's categories parameter has a default value.
                List::class,
                // Route arguments passed as Koin parameters; the engine is verified by PlayerEngineWiringTest.
                VideoId::class,
                ChannelId::class,
                PlaylistId::class,
                PlayerArgs::class,
                PlayerEngine::class,
                // PlayerEngineLoader's and PlaybackHistoryLoader's factory lambdas (they resolve lazily).
                Function0::class,
                // home-personalized §3.6: HomeViewModel's auth/youtube resolvers (suspend lambdas, resolved on IO).
                Function1::class,
                // PlaybackHistoryLoader's background context (dispatchers.io, library §3.8).
                CoroutineContext::class,
                // settings-feature: built from AppInfo / defaults; Android binds no CrashLogActions (Desktop only).
                SettingsEnvironment::class,
                BackupCrypto::class,
                CrashLogActions::class,
            ) + flavorVerifyExtraTypes,
        )
    }
}
