package tv.telvy.data.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.data.remote.api.DiscoveryStatus
import java.io.Closeable
import java.io.IOException
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Wi-Fi multicast lock (Android `WifiManager.MulticastLock`); a no-op elsewhere. */
public interface MulticastLock {
    public fun acquire()

    public fun release()

    public object None : MulticastLock {
        override fun acquire(): Unit = Unit

        override fun release(): Unit = Unit
    }
}

/**
 * DIAL discovery on JVM platforms (§3.6): selects LAN interfaces, binds the HTTP listeners, the SSDP receive socket
 * and the reply sockets through [LanSockets], and re-selects on [networkChanges] or every 30 s. Not available on
 * Windows (§7 decision 13). A bind failure is [DiscoveryStatus.Error]; there is never a fallback address.
 */
@Suppress("LongParameterList")
public class LanDiscovery(
    private val dispatchers: DispatcherProvider,
    private val interfaces: LanInterfaces = LanInterfaces(),
    private val osName: String = System.getProperty("os.name").orEmpty(),
    private val networkChanges: Flow<Unit> = emptyFlow(),
    private val multicastLock: MulticastLock = MulticastLock.None,
    private val socketObserver: LanSocketObserver? = null,
    private val clock: Clock = Clock.System,
    private val random: Random = Random.Default,
) : RemoteDiscovery {
    private val sockets = LanSockets(socketObserver)

    override suspend fun run(
        screenName: String,
        udn: String,
        onLaunch: suspend (pairingCode: String) -> DialLaunchResult,
        onStatus: (DiscoveryStatus) -> Unit,
    ) {
        if (osName.startsWith("Windows", ignoreCase = true)) {
            onStatus(DiscoveryStatus.UnsupportedPlatform)
            awaitCancellation()
        }
        val changes = merge(
            flow {
                while (true) {
                    emit(Unit)
                    delay(POLL_INTERVAL)
                }
            },
            networkChanges,
        )
        var current: List<String>? = null
        changes.collectLatest {
            val selected = interfaces.select()
            val key = selected.map { "${it.address.hostAddress}/${it.prefix}" }
            if (key == current) return@collectLatest
            current = key
            advertise(selected, DialDevice(screenName, udn), onLaunch, onStatus)
        }
    }

    private suspend fun advertise(
        selected: List<LanAddress>,
        device: DialDevice,
        onLaunch: suspend (String) -> DialLaunchResult,
        onStatus: (DiscoveryStatus) -> Unit,
    ) {
        if (selected.isEmpty()) {
            onStatus(DiscoveryStatus.NoLanInterface)
            awaitCancellation()
        }
        val opened = mutableListOf<Closeable>()
        multicastLock.acquire()
        try {
            coroutineScope {
                // Closing the sockets is what ends the blocking accept/receive loops, so it happens in this scope.
                try {
                    val server = DialHttpServer(device, selected, dispatchers.io, clock, onLaunch)
                    val repliers = selected.map { lan ->
                        val listener = sockets.httpListener(lan.address).also { opened += it }
                        launch(dispatchers.io) { server.serve(this, listener, lan) }
                        SsdpReplier(lan, sockets.replySocket(lan.address).also { opened += it }, listener.localPort)
                    }
                    val receiver = sockets.ssdpReceiver(selected.map { it.nif }).also { opened += it }
                    val responder = SsdpResponder(device.udn, repliers, dispatchers.io, clock, random)
                    launch(dispatchers.io) { responder.serve(this, receiver) }
                    onStatus(DiscoveryStatus.Advertising)
                    awaitCancellation()
                } finally {
                    closeAll(opened)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG) { "DIAL discovery failed: ${e::class.simpleName}" }
            onStatus(DiscoveryStatus.Error)
            closeAll(opened)
            awaitCancellation()
        } finally {
            closeAll(opened)
            multicastLock.release()
        }
    }

    private fun closeAll(opened: MutableList<Closeable>) {
        opened.forEach { it.closeQuietly() }
        opened.clear()
    }

    private companion object {
        const val TAG = "Remote"
        val POLL_INTERVAL: Duration = 30.seconds
    }
}
