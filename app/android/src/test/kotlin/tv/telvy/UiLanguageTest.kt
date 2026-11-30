package tv.telvy

import android.app.Application
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import org.jetbrains.compose.resources.stringResource
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.telvy.app.ExternalNavigation
import tv.telvy.app.PlayerActivityHolder
import tv.telvy.app.UiLanguageCache
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_retry
import tv.telvy.core.ui.VideoBrandingProvider
import tv.telvy.data.updater.UpdateService
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.home.HomeViewModel
import tv.telvy.feature.search.SearchRequests
import tv.telvy.feature.update.UpdateViewModel
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** settings-feature AC-21: MainActivity applies the stored app language through attachBaseContext. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-rUS")
class UiLanguageTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val previousLocale: Locale = Locale.getDefault()

    @BeforeTest
    fun startUi() {
        startKoin {
            modules(
                module {
                    viewModel { UpdateViewModel(UpdateService.Disabled) }
                    viewModel {
                        HomeViewModel(FakeYouTubeSource(), auth = { error("guest") }, youtube = { error("guest") })
                    }
                    single { PlayerActivityHolder() }
                    single { VideoBrandingProvider.None }
                    // voice-search §3.5: the in-memory hand-offs TelvyApp observes.
                    single { ExternalNavigation() }
                    single { SearchRequests() }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        stopKoin()
        UiLanguageCache.write(context, "")
        Locale.setDefault(previousLocale)
    }

    private fun retryText(): Pair<String, String> {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        var text = ""
        activity.setContent {
            val resolved = stringResource(Res.string.action_retry)
            SideEffect { text = resolved }
        }
        shadowOf(Looper.getMainLooper()).idle()
        return activity.resources.configuration.locales[0].language to text
    }

    @Test
    fun ac21StoredRussianWinsOverEnglishSystem() {
        UiLanguageCache.write(context, "ru")
        assertEquals("ru" to "Повторить", retryText())
    }

    @Test
    fun ac21EmptyFollowsSystemLocale() {
        UiLanguageCache.write(context, "")
        assertEquals("en" to "Retry", retryText())
        // An unsupported cached value is ignored (system language).
        UiLanguageCache.write(context, "de")
        assertEquals("en" to "Retry", retryText())
    }
}
