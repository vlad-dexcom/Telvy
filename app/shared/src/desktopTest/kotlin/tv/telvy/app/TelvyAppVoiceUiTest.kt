package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onSubscription
import org.koin.dsl.module
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.core.navigation.openPlayer
import tv.telvy.feature.search.voice.MicPermission
import tv.telvy.feature.search.voice.MicPermissionResult
import tv.telvy.feature.search.voice.VoiceEvent
import tv.telvy.feature.search.voice.VoiceInput
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** voice-search AC-11: the root key handler for the remote search/voice keys. */
@OptIn(ExperimentalTestApi::class)
class TelvyAppVoiceUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()

    /** Always granted and available; every [listen] call is recorded and never ends on its own. */
    private class ListeningVoiceInput : VoiceInput {
        var listens = 0

        override fun isAvailable(): Boolean = true

        override fun micPermission(): MicPermission = MicPermission.Granted

        override suspend fun requestMicPermission(): MicPermissionResult = MicPermissionResult.Granted

        override fun openAppSettings(): Boolean = false

        override fun listen(languageTag: String?): Flow<VoiceEvent> =
            MutableSharedFlow<VoiceEvent>().onSubscription { listens++ }
    }

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previousLocale)

    private fun ComposeUiTest.tvApp() {
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(1920.dp, 1080.dp)) {
                TelvyAppContent(Modifier, DeviceType.Tv, nav) {
                    appDestinations(nav)
                    composable<PlayerRoute> { Box(Modifier.fillMaxSize().testTag("player")) { BasicText("player") } }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.onSearch(): Boolean = currentDestination() == TopLevelDestination.Search

    private fun ComposeUiTest.cancelVoice() {
        press(Key.Back)
        waitUntil { !exists(VOICE_PANEL) }
    }

    /** AC-11: Search and VoiceAssist from Home, Library and the player route open Search with the panel listening. */
    @Test
    fun ac11SearchKeysStartVoiceFromAnyRoute() = runComposeUiTest {
        val voice = ListeningVoiceInput()
        start(module { single<VoiceInput> { voice } })
        tvApp()

        press(Key.Search)
        waitUntil { exists(VOICE_PANEL) }
        assertEquals(TopLevelDestination.Search, currentDestination())
        assertEquals(1, voice.listens)
        cancelVoice()

        runOnIdle { nav.navigateToTopLevel(TopLevelDestination.Library) }
        waitForIdle()
        press(Key.VoiceAssist)
        waitUntil { exists(VOICE_PANEL) }
        assertEquals(TopLevelDestination.Search, currentDestination())
        assertEquals(2, voice.listens)
        cancelVoice()

        runOnIdle {
            nav.navigateToTopLevel(TopLevelDestination.Home)
            nav.openPlayer(PlayerRoute("aaaaaaaaaaa"))
        }
        waitUntil { exists("player") }
        press(Key.Search)
        waitUntil { exists(VOICE_PANEL) }
        assertTrue(onSearch())
        assertFalse(exists("player"), "the player is left")
        val playerOnStack = runOnIdle {
            nav.currentBackStack.value.any { it.destination.route?.contains("PlayerRoute") == true }
        }
        assertFalse(playerOnStack)
        assertEquals(3, voice.listens)
    }

    /** AC-11: with voice Hidden (Desktop binding NoVoiceInput) the key only opens Search, with the field focused. */
    @Test
    fun ac11HiddenOnlyOpensSearch() = runComposeUiTest {
        start()
        tvApp()
        press(Key.Search)
        waitUntil { onSearch() }
        waitUntil { exists(SEARCH_FIELD) }
        waitForIdle()
        assertFalse(exists(VOICE_PANEL))
        onNodeWithTag(SEARCH_FIELD).assertIsFocused()
    }

    private companion object {
        const val VOICE_PANEL = "search_voice_panel"
        const val SEARCH_FIELD = "search_field"
    }
}
