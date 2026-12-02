package tv.telvy.data.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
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
 * and the reply sockets through [LanSockets], and re-selects on [networkChanges] or every 30 s. The sockets are
 * restarted only when the selected addresses change. Not available on Windows (§7 decision 13). A bind failure, or a
 * socket that closes while advertising, is [DiscoveryStatus.Error]; there is never a fallback address.
 */
@Suppress("LongParameterList")
public class LanDiscovery internal constructor(
    private val dispatchers: DispatcherProvider,
    private val interfaces: LanInterfaces,
    private val osName: String,
    private val networkChanges: Flow<Unit>,
    private val multicastLock: MulticastLock,
    private val socketObserver: LanSocketObserver?,
    private val clock: Clock,
    private val random: Random,
    private val pollInterval: Duration,
) : RemoteDiscovery {
    public constructor(
        dispatchers: DispatcherProvider,
        interfaces: LanInterfaces = LanInterfaces(),
        osName: String = System.getProperty("os.name").orEmpty(),
        networkChanges: Flow<Unit> = emptyFlow(),
        multicastLock: MulticastLock = MulticastLock.None,
        socketObserver: LanSocketObserver? = null,
        clock: Clock = Clock.System,
        random: Random = Random.Default,
    ) : this(
        dispatchers, interfaces, osName, networkChanges, multicastLock, socketObserver, clock, random, POLL_INTERVAL,
    )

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
                    delay(pollInterval)
                }
            },
            networkChanges,
        )
        // Deduplicate before collectLatest: a new emission cancels the running advertise block (closing its sockets),
        // so an unchanged re-check must never reach it.
        changes
            .map { interfaces.select() }
            .distinctUntilChanged { old, new -> old.key() == new.key() }
            .collectLatest { selected -> advertise(selected, DialDevice(screenName, udn), onLaunch, onStatus) }
    }

    private fun List<LanAddress>.key(): List<String> = map { "${it.address.hostAddress}/${it.prefix}" }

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
                        launch(dispatchers.io) {
                            server.serve(this, listener, lan)
                            endedWhileActive("DIAL listener")
                        }
                        SsdpReplier(lan, sockets.replySocket(lan.address).also { opened += it }, listener.localPort)
                    }
                    val receiver = sockets.ssdpReceiver(selected.map { it.nif }).also { opened += it }
                    val responder = SsdpResponder(device.udn, repliers, dispatchers.io, clock, random)
                    launch(dispatchers.io) {
                        responder.serve(this, receiver)
                        endedWhileActive("SSDP receiver")
                    }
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

    /** A serve loop returned without cancellation: its socket closed underneath us, so stop claiming Advertising. */
    private suspend fun endedWhileActive(what: String): Nothing {
        currentCoroutineContext().ensureActive()
        throw IOException("$what closed")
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
