package tv.telvy.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.input.InputMode
import tv.telvy.core.designsystem.input.LocalInputMode
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.darkTelvyColors
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class FocusHighlightTest {
    @Composable
    private fun Highlighted() {
        Box(Modifier.testTag("frame").background(Color.Black).padding(16.dp)) {
            Box(
                Modifier.size(40.dp).testTag("target")
                    .focusHighlight()
                    .focusable()
                    .background(Color.DarkGray),
            )
        }
    }

    private fun ComposeUiTest.capture(): ImageBitmap = onNodeWithTag("frame").captureToImage()

    private fun ComposeUiTest.focusedDiffersFromUnfocused(mode: InputMode): Boolean {
        val current by mutableStateOf(mode)
        setContent {
            TelvyTheme {
                CompositionLocalProvider(LocalInputMode provides current) { Highlighted() }
            }
        }
        val unfocused = capture()
        onNodeWithTag("target").requestFocus()
        onNodeWithTag("target").assertIsFocused()
        waitForIdle()
        return !unfocused.samePixels(capture())
    }

    /**
     * AC-15: focused element renders differently in Remote mode. Updated for designsystem-v2 AC-30: the v2 ring is
     * drawn outside the element's bounds (inside them only the scaled content), never over the content.
     */
    @Test
    fun ac15RemoteFocusedRendersHighlight() = runComposeUiTest {
        assertTrue(focusedDiffersFromUnfocused(InputMode.Remote))
        val ring = darkTelvyColors().focusRing
        val map = capture().toPixelMap()
        val frame = onNodeWithTag("frame").getBoundsInRoot()
        val target = onNodeWithTag("target").getBoundsInRoot()
        val scale = map.width / (frame.right - frame.left).value
        val left = ((target.left - frame.left).value * scale).roundToInt()
        val top = ((target.top - frame.top).value * scale).roundToInt()
        val right = ((target.right - frame.left).value * scale).roundToInt()
        val bottom = ((target.bottom - frame.top).value * scale).roundToInt()
        var inside = 0
        var outside = 0
        for (y in 0 until map.height) {
            for (x in 0 until map.width) {
                if (map[x, y] != ring) continue
                if (x in left until right && y in top until bottom) inside++ else outside++
            }
        }
        assertEquals(0, inside, "no focusRing pixels inside the bounds")
        assertTrue(outside > 0, "focusRing pixels outside the bounds")
    }

    /** AC-15: no highlight in Touch mode. */
    @Test
    fun ac15TouchFocusedRendersIdentically() = runComposeUiTest {
        assertFalse(focusedDiffersFromUnfocused(InputMode.Touch))
    }

    /** AC-15: no highlight in Mouse mode. */
    @Test
    fun ac15MouseFocusedRendersIdentically() = runComposeUiTest {
        assertFalse(focusedDiffersFromUnfocused(InputMode.Mouse))
    }

    /** AC-15: under TelvyRoot the highlight follows input-mode changes of an already focused element. */
    @Test
    fun ac15HighlightFollowsInputModeChanges() = runComposeUiTest {
        setContent { TelvyRoot(deviceType = DeviceType.Desktop) { Highlighted() } }
        val unfocused = capture()
        onNodeWithTag("target").requestFocus()
        waitForIdle()
        assertTrue(unfocused.samePixels(capture()), "Mouse mode: no highlight")
        press(Key.DirectionDown)
        onNodeWithTag("target").assertIsFocused()
        assertFalse(unfocused.samePixels(capture()), "Remote mode: highlight")
        onNodeWithTag("frame").performMouseInput { moveTo(topLeft) }
        waitForIdle()
        assertTrue(unfocused.samePixels(capture()), "back to Mouse mode: no highlight")
    }
}

internal fun ImageBitmap.samePixels(other: ImageBitmap): Boolean {
    if (width != other.width || height != other.height) return false
    val a = toPixelMap()
    val b = other.toPixelMap()
    return (0 until height).all { y -> (0 until width).all { x -> a[x, y] == b[x, y] } }
}
