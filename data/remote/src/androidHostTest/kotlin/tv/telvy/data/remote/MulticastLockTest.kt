package tv.telvy.data.remote

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.remote.api.DiscoveryStatus
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * remote-control AC-58: the Wi-Fi multicast lock is held only while discovery runs, and released when remote control
 * is disabled, when the app goes to the background (AppVisibility, after its 10 s debounce) and on network loss.
 * The synthetic LAN address is not on this host, so binding fails (discovery `Error`) and no socket stays open; the
 * lock is held for the whole time discovery runs, as on a device.
 */
@RunWith(RobolectricTestRunner::class)
class MulticastLockTest {
    private val app: Context = RuntimeEnvironment.getApplication()
    private val wifi = AndroidMulticastLock(app)

    private var interfaces = listOf(lan())

    private fun lan() = InterfaceInfo(
        name = "wlan0",
        isUp = true,
        isLoopback = false,
        isVirtual = false,
        isPointToPoint = false,
        supportsMulticast = true,
        addresses = listOf(InetAddress.getByName("192.168.254.253") to 24),
    )

    @Test
    fun remoteControlAc58MulticastLockOnlyWhileDiscoveryRuns() = runTest {
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        val discoveryDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val discovery = LanDiscovery(
            dispatchers = TestDispatcherProvider(discoveryDispatcher),
            interfaces = LanInterfaces({ interfaces }, loopbackOnly = false),
            osName = "Android",
            networkChanges = changes,
            multicastLock = wifi,
        )
        val env = RemoteEnv(this, discovery = discovery)
        withRemote(env) {
            advance(1.seconds)
            assertEquals(DiscoveryStatus.Error, running.discovery)
            assertTrue(wifi.isHeld)
            // Network loss: no eligible interface any more.
            interfaces = emptyList()
            changes.tryEmit(Unit)
            advance(1.seconds)
            assertEquals(DiscoveryStatus.NoLanInterface, running.discovery)
            assertFalse(wifi.isHeld)
            interfaces = listOf(lan())
            changes.tryEmit(Unit)
            advance(1.seconds)
            assertTrue(wifi.isHeld)
            // Background (AppVisibility already applied its debounce): released within 2 s.
            visibility.isForeground.value = false
            advance(2.seconds)
            assertFalse(wifi.isHeld)
            visibility.isForeground.value = true
            advance(1.seconds)
            assertTrue(wifi.isHeld)
            // Disabled.
            settings.set(AppSettings.RemoteControlEnabled, false)
            advance(2.seconds)
            assertFalse(wifi.isHeld)
        }
    }
}
