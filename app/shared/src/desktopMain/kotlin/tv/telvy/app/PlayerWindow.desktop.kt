package tv.telvy.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import org.koin.mp.KoinPlatform
import tv.telvy.core.designsystem.adaptive.DeviceType

/** Leaving the player leaves window fullscreen (§7 decision 12). */
@Composable
internal actual fun PlayerWindowEffect(playerVisible: Boolean, deviceType: DeviceType) {
    val control = remember { KoinPlatform.getKoin().getOrNull<DesktopFullscreenControl>() } ?: return
    LaunchedEffect(control, playerVisible) {
        if (!playerVisible) control.setFullscreen(false)
    }
}
