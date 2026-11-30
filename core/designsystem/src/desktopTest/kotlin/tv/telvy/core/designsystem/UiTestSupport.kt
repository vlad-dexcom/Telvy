package tv.telvy.core.designsystem

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.component.TelvyCard
import tv.telvy.core.designsystem.theme.TelvyColors

@Composable
internal fun TestCard(tag: String, modifier: Modifier = Modifier, onClick: () -> Unit = {}) {
    TelvyCard(onClick = onClick, modifier = modifier.size(80.dp).testTag(tag)) {}
}

@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.press(key: Key) {
    onRoot().performKeyInput { pressKey(key) }
    waitForIdle()
}

/**
 * designsystem-v2 AC-4: a palette in which every role differs from dark (and from each other), standing in for a
 * future [tv.telvy.core.designsystem.theme.ThemeVariant]. Opaque so sampled pixels equal the roles exactly.
 */
internal fun syntheticTelvyColors(): TelvyColors = TelvyColors(
    background = Color(0xFF102030),
    onBackground = Color(0xFFE0F0A0),
    surface = Color(0xFF203040),
    onSurface = Color(0xFFF0E0B0),
    surfaceVariant = Color(0xFF304050),
    onSurfaceVariant = Color(0xFFD0F0C0),
    primary = Color(0xFF00C0E0),
    onPrimary = Color(0xFF400010),
    error = Color(0xFFE000E0),
    onError = Color(0xFF002000),
    focusRing = Color(0xFF00FF00),
    scrim = Color(0xFF000040),
    surfaceLow = Color(0xFF182838),
    surfaceActive = Color(0xFF405060),
    onSurfaceMuted = Color(0xFFA0B0C0),
    live = Color(0xFF0000C0),
    onLive = Color(0xFFFFFF00),
    focusRingInner = Color(0xFF800080),
    outline = Color(0xFF606060),
    outlineStrong = Color(0xFF707070),
    onScrim = Color(0xFFC0C0FF),
    segmentMarker = Color(0xFFFF8000),
)
