@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.remote

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.data.remote.testing.FakeRemoteControl
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** remote-control AC-50, AC-51 and the UI part of AC-67: the pairing prompt. */
class RemotePairingPromptTest {
    private var previousLocale: Locale = Locale.getDefault()

    @BeforeTest
    fun english() {
        previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.ENGLISH)
    }

    @AfterTest
    fun restore() {
        Locale.setDefault(previousLocale)
    }

    private val belowKeys = mutableListOf<Key>()
    private val belowFocus = FocusRequester()
    private var belowClicks = 0

    /** The prompt above a focused "player" that records every key and click reaching it. */
    private fun ComposeUiTest.show(remote: FakeRemoteControl) {
        mainClock.autoAdvance = false
        setContent {
            Device {
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .testTag("below")
                            .onKeyEvent {
                                belowKeys += it.key
                                false
                            }
                            .initialFocus(belowFocus)
                            .focusable()
                            .then(
                                Modifier.pointerInputCounter { belowClicks++ },
                            ),
                    )
                    RemotePairingPrompt(remote)
                }
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()
    }

    private fun ComposeUiTest.pastGuard() {
        mainClock.advanceTimeBy(PromptInputGuard.inWholeMilliseconds + 100)
        waitForIdle()
    }

    /** AC-50: name, initial focus on Deny, the 1 s guard, Allow only after a move. */
    @Test
    fun remoteControlAc50FocusStartsOnDenyAndEarlyPressesDoNothing() = runComposeUiTest {
        val remote = FakeRemoteControl()
        remote.pairingRequests.value = listOf(request("p1", name = "Pixel 9a"))
        show(remote)
        onNodeWithText("Allow Pixel 9a to control Telvy?").assertExists()
        onNodeWithTag(RemoteTags.DENY).assertIsFocused()
        press(Key.Enter)
        press(Key.DirectionRight)
        onNodeWithTag(RemoteTags.ALLOW).assertIsFocused()
        press(Key.Enter)
        assertEquals(emptyList(), remote.calls)
        pastGuard()
        press(Key.Enter)
        assertEquals(listOf("approve:r-p1"), remote.calls)
    }

    @Test
    fun remoteControlAc50DenyCallsDeny() = runComposeUiTest {
        val remote = FakeRemoteControl()
        remote.pairingRequests.value = listOf(request("p1"))
        show(remote)
        pastGuard()
        press(Key.Enter)
        assertEquals(listOf("deny:r-p1"), remote.calls)
    }

    @Test
    fun remoteControlAc50BackAndTimeoutDismiss() = runComposeUiTest {
        val remote = FakeRemoteControl()
        remote.pairingRequests.value = listOf(request("p1"))
        show(remote)
        pastGuard()
        press(Key.Back)
        assertEquals(listOf("dismiss:r-p1"), remote.calls)
        // A new prompt: 60 s without input dismisses it; input restarts the timer.
        remote.calls.clear()
        remote.pairingRequests.value = listOf(request("p2"))
        mainClock.advanceTimeByFrame()
        waitForIdle()
        mainClock.advanceTimeBy(PromptTimeout.inWholeMilliseconds - 5_000)
        press(Key.DirectionRight)
        mainClock.advanceTimeBy(10_000)
        waitForIdle()
        assertTrue(remote.calls.isEmpty())
        mainClock.advanceTimeBy(PromptTimeout.inWholeMilliseconds)
        waitForIdle()
        assertEquals(listOf("dismiss:r-p2"), remote.calls)
    }

    /** AC-67 (UI) and AC-25 display rule: the warning iff claimsApprovedId; an empty name shows "Unknown device". */
    @Test
    fun remoteControlAc67SpoofWarningOnlyForApprovedIds() = runComposeUiTest {
        val remote = FakeRemoteControl()
        remote.pairingRequests.value = listOf(request("p1", name = ""))
        show(remote)
        assertEquals(0, count(RemoteTags.PROMPT_WARNING))
        onNodeWithText("Allow Unknown device to control Telvy?").assertExists()
        remote.pairingRequests.value = listOf(request("p2", claims = true))
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(1, count(RemoteTags.PROMPT_WARNING))
        onNodeWithTag(RemoteTags.DENY).assertIsFocused()
    }

    /** AC-51: above the screen; keys (except D-pad moves inside it) and clicks never reach what is below. */
    @Test
    fun remoteControlAc51PromptBlocksInputToTheScreenBelow() = runComposeUiTest {
        val remote = FakeRemoteControl()
        remote.pairingRequests.value = listOf(request("p1"))
        show(remote)
        belowKeys.clear()
        listOf(Key.MediaPlayPause, Key.Spacebar, Key.Back, Key.DirectionLeft).forEach { press(it) }
        onNodeWithTag("below").performClick()
        waitForIdle()
        assertEquals(emptyList(), belowKeys)
        assertEquals(0, belowClicks)
        assertEquals(1, count(RemoteTags.PROMPT))
        // The screen below grabbing focus (e.g. the player overlay appearing) cannot keep it.
        runOnIdle { belowFocus.requestFocus() }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        onNodeWithTag(RemoteTags.DENY).assertIsFocused()
        // Gone: input reaches the screen again.
        remote.pairingRequests.value = emptyList()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(0, count(RemoteTags.PROMPT))
    }
}

private fun Modifier.pointerInputCounter(onDown: () -> Unit): Modifier =
    this.then(
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type == androidx.compose.ui.input.pointer.PointerEventType.Press) onDown()
                }
            }
        },
    )
