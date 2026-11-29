package tv.telvy.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import org.koin.mp.KoinPlatform
import tv.telvy.core.designsystem.adaptive.DeviceType

/** PiP auto-enter (TV) and immersive system bars (Phone) through the [PlayerActivityHolder]. */
@Composable
internal actual fun PlayerWindowEffect(playerVisible: Boolean, deviceType: DeviceType) {
    val holder = remember { KoinPlatform.getKoin().getOrNull<PlayerActivityHolder>() } ?: return
    LaunchedEffect(holder, playerVisible, deviceType) {
        holder.setPlayerVisible(playerVisible, immersive = deviceType == DeviceType.Phone)
    }
}
