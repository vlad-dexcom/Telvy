package tv.telvy.core.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.ui.press
import tv.telvy.core.ui.screen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * remote-control §3.8 / screens-restyle AC-3b: every modal layer (TelvyDialog, TelvySheet, ItemMenu) over a screen with
 * focusables above, below, left and right of it keeps D-pad focus inside, and with the app root's
 * [ModalStack.guardKey] no key ever acts on the screen below, even while focus is outside the layer.
 */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per layer and case plus small helpers.
class ModalFocusTrapTest {
    private val below = listOf(TOP, BOTTOM, LEFT, RIGHT)
    private val belowClicks = mutableListOf<String>()
    private val belowFocused = mutableListOf<String>()

    /** The app root as TelvyApp sets it up: the modal stack and its key guard around the screen and the layer. */
    private fun ComposeUiTest.app(layer: @Composable BoxScope.() -> Unit) = screen(DeviceType.Tv) {
        val modals = remember { ModalStack() }
        CompositionLocalProvider(LocalModalOpen provides modals) {
            Box(Modifier.fillMaxSize().onPreviewKeyEvent(modals::guardKey)) {
                listOf(
                    TOP to Alignment.TopCenter,
                    BOTTOM to Alignment.BottomCenter,
                    LEFT to Alignment.CenterStart,
                    RIGHT to Alignment.CenterEnd,
                ).forEach { (tag, alignment) ->
                    TelvyButton(
                        onClick = { belowClicks += tag },
                        modifier = Modifier
                            .align(alignment)
                            .padding(8.dp)
                            .testTag(tag)
                            .onFocusChanged { if (it.isFocused) belowFocused += tag },
                    ) { TelvyText(tag) }
                }
                layer()
            }
        }
    }

    @Composable
    private fun Buttons(first: FocusRequester?) {
        listOf(A, B).forEach { tag ->
            TelvyButton(
                onClick = {},
                modifier = Modifier
                    .testTag(tag)
                    .then(if (tag == A && first != null) Modifier.focusRequester(first) else Modifier),
            ) { TelvyText(tag) }
        }
    }

    /** [defaultFocus] attached to A, or (false) never attached: the layer's own focus request does not land. */
    @Composable
    private fun BoxScope.Dialog(attached: Boolean = true) {
        val first = remember { FocusRequester() }
        TelvyDialog("Dialog", first, onDismissRequest = {}) { Buttons(first.takeIf { attached }) }
    }

    @Composable
    private fun BoxScope.Sheet(attached: Boolean = true) {
        val first = remember { FocusRequester() }
        TelvySheet("Sheet", first, onDismissRequest = {}) { Buttons(first.takeIf { attached }) }
    }

    @Composable
    private fun BoxScope.Menu() {
        ItemMenu("Video", listOf(ItemMenuAction(A) {}, ItemMenuAction(B) {}), onDismissRequest = {})
    }

    private fun ComposeUiTest.focused(label: String): Boolean = onAllNodes(hasText(label))
        .fetchSemanticsNodes()
        .any { SemanticsMatcher.expectValue(SemanticsProperties.Focused, true).matches(it) }

    private fun ComposeUiTest.focusedLabel(): String? = listOf(A, B).firstOrNull { focused(it) }

    /**
     * Every D-pad direction from each of the layer's two entries keeps focus on one of them ([toB] moves from A to B,
     * [toA] back); nothing below is focused or clicked.
     */
    private fun ComposeUiTest.assertTrapped(toB: Key, toA: Key) {
        assertEquals(A, focusedLabel())
        press(toB)
        assertEquals(B, focusedLabel())
        listOf(A to toA, B to toB).forEach { (start, back) ->
            listOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight).forEach { key ->
                if (focusedLabel() != start) press(back)
                assertEquals(start, focusedLabel())
                press(key)
                assertTrue(focusedLabel() != null, "$start + $key stays in the layer")
            }
        }
        assertEquals(emptyList(), belowFocused)
        assertEquals(emptyList(), belowClicks)
    }

    @Test
    fun dialogTrapsDpadFocus() = runComposeUiTest {
        app { Dialog() }
        assertTrapped(toB = Key.DirectionRight, toA = Key.DirectionLeft)
    }

    @Test
    fun sheetTrapsDpadFocus() = runComposeUiTest {
        app { Sheet() }
        assertTrapped(toB = Key.DirectionDown, toA = Key.DirectionUp)
    }

    @Test
    fun itemMenuTrapsDpadFocus() = runComposeUiTest {
        app { Menu() }
        assertTrapped(toB = Key.DirectionDown, toA = Key.DirectionUp)
    }

    /** The 0.1.1 bug's state: focus outside the shown layer. No key acts below; the first key brings focus in. */
    @Test
    fun keysWithFocusOutsideTheDialogNeverActBelow() = runComposeUiTest {
        keysWithFocusOutside { Dialog(attached = false) }
    }

    @Test
    fun keysWithFocusOutsideTheSheetNeverActBelow() = runComposeUiTest {
        keysWithFocusOutside { Sheet(attached = false) }
    }

    private fun ComposeUiTest.keysWithFocusOutside(layer: @Composable BoxScope.() -> Unit) {
        app(layer)
        // The screen below holds focus (its own initial focus); the layer's request did not land.
        onAllNodesWithTag(LEFT)[0].performSemanticsAction(SemanticsActions.RequestFocus)
        onAllNodesWithTag(LEFT)[0].assertIsFocused()
        belowFocused.clear()
        listOf(Key.DirectionRight, Key.DirectionCenter, Key.Enter, Key.DirectionDown, Key.DirectionUp).forEach {
            press(it)
            assertEquals(emptyList(), belowClicks, "$it never clicks below")
        }
        assertTrue(focusedLabel() != null, "focus is in the layer")
        assertTrue(below.none { focused(it) })
    }

    /** A guarded Back's KeyUp acts only on the layer that saw its KeyDown, not on the next one after it closes. */
    @OptIn(InternalComposeUiApi::class)
    @Test
    fun guardedBackDoesNotCarryOverToTheNextLayer() {
        val stack = ModalStack()
        val backs = mutableListOf<String>()
        val lower = ModalLayerToken(alwaysOnTop = false).apply { onBack = { backs += "lower" } }
        val upper = ModalLayerToken(alwaysOnTop = false).apply { onBack = { backs += "upper" } }
        stack.push(lower)
        stack.push(upper)
        assertTrue(stack.guardKey(KeyEvent(Key.Back, KeyEventType.KeyDown)))
        stack.remove(upper)
        assertTrue(stack.guardKey(KeyEvent(Key.Back, KeyEventType.KeyUp)), "still consumed")
        assertEquals(emptyList(), backs)

        stack.guardKey(KeyEvent(Key.Back, KeyEventType.KeyDown))
        stack.guardKey(KeyEvent(Key.Back, KeyEventType.KeyUp))
        assertEquals(listOf("lower"), backs)
    }

    private companion object {
        const val A = "a"
        const val B = "b"
        const val TOP = "top"
        const val BOTTOM = "bottom"
        const val LEFT = "left"
        const val RIGHT = "right"
    }
}
