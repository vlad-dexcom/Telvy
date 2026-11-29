package tv.telvy.core.designsystem

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.component.TelvyCard

@Composable
internal fun TestCard(tag: String, modifier: Modifier = Modifier, onClick: () -> Unit = {}) {
    TelvyCard(onClick = onClick, modifier = modifier.size(80.dp).testTag(tag)) {}
}

@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.press(key: Key) {
    onRoot().performKeyInput { pressKey(key) }
    waitForIdle()
}
