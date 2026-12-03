@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.channel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot

/**
 * The §4.0 test windows: TV 1920×1080, Phone 360×640, Desktop 1280×800 dp; TvReal is a 1080p TV at density 2
 * (960×540dp) minus the 72dp collapsed rail.
 */
internal enum class TestWindow(val deviceType: DeviceType, val width: Int, val height: Int) {
    Tv(DeviceType.Tv, 1920, 1080),
    TvReal(DeviceType.Tv, 888, 540),
    Phone(DeviceType.Phone, 360, 640),
    Desktop(DeviceType.Desktop, 1280, 800),
}

@Composable
internal fun Window(window: TestWindow, content: @Composable () -> Unit) {
    Box(Modifier.requiredSize(window.width.dp, window.height.dp)) {
        TelvyRoot(deviceType = window.deviceType, content = content)
    }
}

internal fun ComposeUiTest.press(key: Key) {
    onRoot().performKeyInput { pressKey(key) }
    waitForIdle()
}

internal fun ComposeUiTest.awaitTag(tag: String) {
    waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
}

internal fun ComposeUiTest.awaitNode(matcher: SemanticsMatcher) {
    waitUntil(timeoutMillis = 5_000) { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
}

/** A UI test in a test window of exactly [window]'s size (density 1, so dp == px). */
internal fun windowTest(window: TestWindow, block: ComposeUiTest.() -> Unit) {
    runDesktopComposeUiTest(window.width, window.height) { block() }
}
