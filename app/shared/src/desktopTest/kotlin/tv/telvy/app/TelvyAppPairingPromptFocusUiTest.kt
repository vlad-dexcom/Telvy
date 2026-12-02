package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.koin.core.context.startKoin
import org.koin.dsl.module
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.RemoteLinkCodeRoute
import tv.telvy.core.ui.component.TelvyDialog
import tv.telvy.core.ui.component.TelvyDialogActions
import tv.telvy.data.remote.api.PairingRequest
import tv.telvy.data.remote.api.PairingRequestId
import tv.telvy.data.remote.api.PairingVia
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.data.remote.api.RemoteDevice
import tv.telvy.data.remote.api.RemoteDeviceId
import tv.telvy.data.remote.api.RemoteDeviceKind
import tv.telvy.data.remote.testing.FakeRemoteControl
import tv.telvy.data.updater.UpdateService
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * remote-control §3.8 / screens-restyle AC-3b: the pairing prompt over "Link with TV code" (TV), whose Back button sits
 * just below the dialog. D-pad focus never leaves the prompt, and while focus is outside it (the 0.1.1 bug: focus on
 * the app root or the screen below), no key acts there.
 */
@OptIn(ExperimentalTestApi::class)
class TelvyAppPairingPromptFocusUiTest : TelvyAppUiTest() {
    private val previous = Locale.getDefault()
    private val fake = FakeRemoteControl()
    private val device = RemoteDevice(RemoteDeviceId("p1"), "Pixel", RemoteDeviceKind.Phone)

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previous)

    private fun ComposeUiTest.frames(n: Int = 3) = repeat(n) {
        mainClock.advanceTimeByFrame()
        waitForIdle()
    }

    private fun ComposeUiTest.promptOverLinkScreen() {
        start(remoteModule, module { single<RemoteControl> { fake } })
        mainClock.autoAdvance = false
        app(DeviceType.Tv, 960.dp, 540.dp)
        frames()
        runOnIdle { nav.navigate(RemoteLinkCodeRoute) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        onNodeWithTag(LINK_BACK).assertIsFocused()
        fake.pairingRequests.value = listOf(PairingRequest(PairingRequestId("r1"), device, PairingVia.LinkCode, false))
        frames()
        onNodeWithTag(DENY).assertIsFocused()
        // Past the prompt's 1 s input guard.
        mainClock.advanceTimeBy(1_100)
        waitForIdle()
    }

    private fun ComposeUiTest.onLinkScreen() =
        runOnIdle { nav.currentDestination?.hasRoute<RemoteLinkCodeRoute>() == true }

    /** Focus moves to the Link screen's Back and [key] arrives before the next frame. */
    private fun ComposeUiTest.keyWithFocusOnLinkBack(key: Key) {
        val requestFocus = onNodeWithTag(LINK_BACK).fetchSemanticsNode().config[SemanticsActions.RequestFocus].action!!
        onRoot().performKeyInput {
            requestFocus()
            pressKey(key)
        }
        frames()
    }

    @Test
    fun dpadNeverLeavesThePromptAndRightFromDenyReachesAllow() = runComposeUiTest {
        promptOverLinkScreen()
        listOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft).forEach {
            press(it)
            onNodeWithTag(DENY).assertIsFocused()
        }
        press(Key.DirectionRight)
        onNodeWithTag(ALLOW).assertIsFocused()
        listOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionRight).forEach {
            press(it)
            onNodeWithTag(ALLOW).assertIsFocused()
        }
        onNodeWithTag(LINK_BACK).assertIsNotFocused()
        press(Key.DirectionLeft)
        onNodeWithTag(DENY).assertIsFocused()
        assertTrue(onLinkScreen())
        assertEquals(emptyList(), fake.calls)
    }

    @Test
    fun backWithFocusBehindThePromptDismissesOnlyThePrompt() = runComposeUiTest {
        promptOverLinkScreen()
        keyWithFocusOnLinkBack(Key.Back)
        assertEquals(listOf("dismiss:r1"), fake.calls)
        assertTrue(onLinkScreen(), "the Link screen stays")
    }

    /**
     * The state the 0.1.1 bug left behind: a dialog shown (above the NavHost, like the pairing prompt) whose own focus
     * request did not land, so the app's fallback focus parked focus on the root, and Right from the root entered the
     * screen below. Now the root fallback and every key go to the dialog.
     */
    @Test
    fun aShownDialogTakesTheFallbackFocusInsteadOfTheAppRoot() = runComposeUiTest {
        startKoin { modules(updateUiModule, module { single<UpdateService> { UpdateService.Disabled } }) }
        var belowClicks = 0
        var deny = 0
        mainClock.autoAdvance = false
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(960.dp, 540.dp)) {
                TelvyAppContent(
                    Modifier,
                    DeviceType.Tv,
                    nav,
                    overlay = {
                        // Its default focus is never attached: the dialog's own request fails.
                        TelvyDialog("Allow?", remember { FocusRequester() }, onDismissRequest = {}) {
                            TelvyDialogActions(
                                dismissLabel = "Deny",
                                onDismiss = { deny++ },
                                dismissModifier = Modifier.testTag(DENY),
                                confirmLabel = "Allow",
                                onConfirm = {},
                                confirmModifier = Modifier.testTag(ALLOW),
                            )
                        }
                    },
                ) {
                    composable<HomeRoute> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                            TelvyButton(onClick = { belowClicks++ }, modifier = Modifier.testTag(BELOW)) {
                                TelvyText("Back")
                            }
                        }
                    }
                }
            }
        }
        frames(FallbackFocusFrames + 3)
        onNodeWithTag(BELOW).assertIsNotFocused()
        press(Key.DirectionRight)
        onNodeWithTag(BELOW).assertIsNotFocused()
        press(Key.DirectionCenter)
        assertEquals(0, belowClicks, "the screen below was not clicked")
        onNodeWithTag(ALLOW).assertIsFocused()
        press(Key.DirectionLeft)
        onNodeWithTag(DENY).assertIsFocused()
        assertEquals(0, deny)
    }

    private companion object {
        const val BELOW = "below"
        const val DENY = "remote_prompt_deny"
        const val ALLOW = "remote_prompt_allow"
        const val LINK_BACK = "remote_link_back"
    }
}
