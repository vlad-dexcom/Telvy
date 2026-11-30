package tv.telvy

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import app.cash.sqldelight.db.SqlDriver
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import okio.Path
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.test.verify.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.telvy.app.Distribution
import tv.telvy.app.appModules
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.feature.player.PlaybackDefaults
import tv.telvy.feature.player.PlayerArgs
import tv.telvy.feature.player.PlayerEngine
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** features-public AC-42: the Android graph binds the Media3 PlayerEngine with allowSoftwareDecoding = !isTv. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PlayerEngineWiringTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @AfterTest
    fun tearDown() {
        stopKoin()
    }

    private fun engine(): PlayerEngine = startKoin {
        androidContext(context)
        modules(appModules(flavorModule))
    }.koin.get()

    @Test
    fun ac42PhoneAllowsSoftwareDecodingWithoutPip() {
        val engine = engine()
        assertEquals(PlaybackDefaults(allowSoftwareDecoding = true, preferHdr = false), engine.defaults)
        assertNull(engine.pictureInPicture)
    }

    @Test
    fun ac42TvDisallowsSoftwareDecodingAndOffersPip() {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        val engine = engine()
        assertEquals(PlaybackDefaults(allowSoftwareDecoding = false, preferHdr = false), engine.defaults)
        assertNotNull(engine.pictureInPicture)
    }

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun ac42AndroidAppGraphVerifies() {
        module { includes(appModules(flavorModule)) }.verify(
            extraTypes = listOf(
                Context::class,
                String::class,
                Boolean::class,
                Path::class,
                Distribution::class,
                HttpClientEngine::class,
                HttpClientConfig::class,
                SqlDriver::class,
                List::class,
                VideoId::class,
                ChannelId::class,
                PlaylistId::class,
                PlayerArgs::class,
                // PlayerEngineLoader's and PlaybackHistoryLoader's factory lambdas (they resolve lazily).
                Function0::class,
                // home-personalized §3.6: HomeViewModel's auth/youtube resolvers (suspend lambdas, resolved on IO).
                Function1::class,
                // PlaybackHistoryLoader's background context (dispatchers.io, library §3.8).
                CoroutineContext::class,
                // settings-feature: built from AppInfo / defaults; Android binds no CrashLogActions (Desktop only).
                tv.telvy.feature.settings.SettingsEnvironment::class,
                tv.telvy.feature.settings.BackupCrypto::class,
                tv.telvy.feature.settings.CrashLogActions::class,
            ) + flavorVerifyExtraTypes,
        )
    }
}
