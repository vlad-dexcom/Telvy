@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.update

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.AdaptiveInfo
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.focus.dpadNavigation
import tv.telvy.core.designsystem.theme.TelvyTheme

@Composable
internal fun Device(type: DeviceType, width: Int, height: Int, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalAdaptiveInfo provides AdaptiveInfo.of(type, width.dp, height.dp)) {
        TelvyTheme { androidx.compose.foundation.layout.Box(Modifier.dpadNavigation()) { content() } }
    }
}

internal fun ComposeUiTest.count(tag: String): Int = onAllNodesWithTag(tag).fetchSemanticsNodes().size

internal fun ComposeUiTest.press(key: Key) {
    onRoot().performKeyInput { pressKey(key) }
    waitForIdle()
}
