package tv.telvy.data.remote.testing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.data.remote.DialLaunchResult
import tv.telvy.data.remote.LanDiscovery
import tv.telvy.data.remote.LanInterfaces
import tv.telvy.data.remote.LanSocketKind
import tv.telvy.data.remote.LanSocketObserver
import tv.telvy.data.remote.LoopbackForTestsOnly
import tv.telvy.data.remote.MulticastLock
import tv.telvy.data.remote.api.DiscoveryStatus
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Runs `DialHttpServer`/SSDP on loopback through `LanInterfaces.loopbackForTests()` (tests only, §3.10) and records
 * every socket `LanSockets` creates, and every DIAL launch.
 */
@OptIn(LoopbackForTestsOnly::class)
public class LanTestHarness(
    private val dispatchers: DispatcherProvider,
    interfaces: LanInterfaces = LanInterfaces.loopbackForTests(),
    osName: String = "Mac OS X",
    multicastLock: MulticastLock = MulticastLock.None,
) {
    public data class CreatedSocket(val kind: LanSocketKind, val localAddress: SocketAddress)

    private val created = CopyOnWriteArrayList<CreatedSocket>()
    private val statuses = CopyOnWriteArrayList<DiscoveryStatus>()
    private val launches = CopyOnWriteArrayList<String>()

    /** What DIAL launches answer (the `register_pairing_code` outcome). */
    @Volatile
    public var launchResult: DialLaunchResult = DialLaunchResult.Created

    public val discovery: LanDiscovery = LanDiscovery(
        dispatchers = dispatchers,
        interfaces = interfaces,
        osName = osName,
        multicastLock = multicastLock,
        socketObserver = LanSocketObserver { kind, address -> created += CreatedSocket(kind, address) },
    )

    public val sockets: List<CreatedSocket> get() = created.toList()
    public val status: DiscoveryStatus? get() = statuses.lastOrNull()
    public val launchedCodes: List<String> get() = launches.toList()

    /** The DIAL HTTP listener (first one). */
    public val httpAddress: InetSocketAddress?
        get() = created.firstOrNull { it.kind == LanSocketKind.HttpListener }?.localAddress as? InetSocketAddress

    public fun start(scope: CoroutineScope, screenName: String = "Telvy (macOS)", udn: String = UDN): Job =
        scope.launch(dispatchers.io) {
            discovery.run(screenName, udn, { code ->
                launches += code
                launchResult
            }) { statuses += it }
        }

    public companion object {
        public const val UDN: String = "0f1e2d3c-4b5a-4968-8776-5a4b3c2d1e0f"
    }
}
