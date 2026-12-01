@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.theme.TelvyRoot

fun ComposeUiTest.showSettings(
    fixture: UiFixture,
    device: TestDevice,
    content: @Composable () -> Unit = {
        SettingsScreen(fixture.viewModel, onNavigate = { fixture.navigated += it })
    }
) {
    setContent {
        Box(Modifier.requiredSize(device.width.dp, device.height.dp)) {
            TelvyRoot(deviceType = device.type) { content() }
        }
    }
    waitForIdle()
}

fun ComposeUiTest.count(tag: String): Int = onAllNodesWithTag(tag).fetchSemanticsNodes().size

fun ComposeUiTest.press(key: Key) {
    onRoot().performKeyInput { pressKey(key) }
    waitForIdle()
}
