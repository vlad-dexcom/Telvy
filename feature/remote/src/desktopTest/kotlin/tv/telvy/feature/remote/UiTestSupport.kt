@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.remote

import androidx.compose.foundation.layout.Box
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
import tv.telvy.data.remote.api.PairingRequest
import tv.telvy.data.remote.api.PairingRequestId
import tv.telvy.data.remote.api.PairingVia
import tv.telvy.data.remote.api.RemoteDevice
import tv.telvy.data.remote.api.RemoteDeviceId
import tv.telvy.data.remote.api.RemoteDeviceKind

@Composable
internal fun Device(type: DeviceType = DeviceType.Tv, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalAdaptiveInfo provides AdaptiveInfo.of(type, 1280.dp, 720.dp)) {
        TelvyTheme { Box(Modifier.dpadNavigation()) { content() } }
    }
}

internal fun ComposeUiTest.count(tag: String): Int = onAllNodesWithTag(tag).fetchSemanticsNodes().size

internal fun ComposeUiTest.press(key: Key) {
    onRoot().performKeyInput { pressKey(key) }
    waitForIdle()
}

internal fun device(id: String, name: String = "Pixel"): RemoteDevice =
    RemoteDevice(RemoteDeviceId(id), name, RemoteDeviceKind.Phone)

internal fun request(id: String, name: String = "Pixel", claims: Boolean = false): PairingRequest =
    PairingRequest(PairingRequestId("r-$id"), device(id, name), PairingVia.LinkCode, claims)
