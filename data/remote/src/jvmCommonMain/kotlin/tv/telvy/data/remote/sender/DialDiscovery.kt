package tv.telvy.data.remote.sender

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.data.remote.LanAddress
import tv.telvy.data.remote.LanDatagramSocket
import tv.telvy.data.remote.LanInterfaces
import tv.telvy.data.remote.LanSocketObserver
import tv.telvy.data.remote.LanSockets
import tv.telvy.data.remote.WindowLimiter
import tv.telvy.data.remote.api.sender.DiscoveredScreen
import tv.telvy.data.remote.api.sender.DiscoveryState
import tv.telvy.data.remote.api.sender.DiscoveryUnavailableReason
import tv.telvy.data.remote.api.sender.ScreenKind
import tv.telvy.data.remote.closeQuietly
import tv.telvy.data.remote.sanitizeDeviceName
import java.io.IOException
import java.net.DatagramPacket
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The phone's DIAL discovery client (remote-sender §3.4), discovery and launch only; it never listens. While
 * [discover] is collected (at most 30 s) it sends the M-SEARCH three times from a socket on each selected
 * LAN address (`LanInterfaces`, the receiver's selection), accepts only replies whose `LOCATION` host is the reply's
 * same-subnet source, checks each device description and the YouTube app, and lists the TVs by an opaque handle.
 * Nothing is logged but counts and error classes.
 */
@Suppress("LongParameterList")
public class DialDiscovery internal constructor(
    private val dispatchers: DispatcherProvider,
    private val interfaces: LanInterfaces,
    private val networkChanges: Flow<Unit>,
    socketObserver: LanSocketObserver?,
    private val clock: Clock,
    private val random: Random,
    private val searchWindow: Duration,
) : SenderDiscovery {
    public constructor(
        dispatchers: DispatcherProvider,
        interfaces: LanInterfaces = LanInterfaces(),
        networkChanges: Flow<Unit> = emptyFlow(),
        socketObserver: LanSocketObserver? = null,
        clock: Clock = Clock.System,
        random: Random = Random.Default,
    ) : this(dispatchers, interfaces, networkChanges, socketObserver, clock, random, SEARCH_WINDOW)

    private val sockets = LanSockets(socketObserver)
    private val http = DialHttpClient(sockets, dispatchers.io)
    private val targets = HashMap<String, Target>()
    private val targetsLock = Any()
    private val launchLimiter = WindowLimiter<String>(LAUNCH_WINDOWS, clock)

    /** A discovered TV: where its YouTube app lives (never leaves this class). */
    private class Target(val lan: LanAddress, val app: DialLocation)

    override fun discover(): Flow<DiscoveryState> = channelFlow {
        send(DiscoveryState.Searching)
        synchronized(targetsLock) { targets.clear() }
        val found = mutableMapOf<String, DiscoveredScreen>()
        val mutex = Mutex()
        var failed = false
        withTimeoutOrNull(searchWindow) {
            merge(flowOf(Unit), networkChanges).collectLatest {
                val lans = interfaces.select()
                if (lans.isEmpty()) {
                    send(DiscoveryState.Unavailable(DiscoveryUnavailableReason.NoLanInterface))
                    awaitCancellation()
                }
                failed = !search(lans) { screen, key ->
                    mutex.withLock {
                        if (key !in found && found.size < MAX_LOCATIONS) {
                            found[key] = screen
                            send(DiscoveryState.Found(found.values.toList(), searching = true))
                        }
                    }
                }
            }
        }
        if (!failed) send(DiscoveryState.Found(mutex.withLock { found.values.toList() }, searching = false))
        awaitCancellation()
    }.flowOn(dispatchers.io)

    @Suppress("ReturnCount")
    override suspend fun launch(screen: DiscoveredScreen, pairingCode: String): DialLaunchOutcome {
        val target = synchronized(targetsLock) { targets[screen.handle] } ?: return DialLaunchOutcome.Failed
        val allowed = synchronized(launchLimiter) { launchLimiter.tryAcquire(target.app.key) }
        if (!allowed) return DialLaunchOutcome.RateLimited
        val body = "pairingCode=$pairingCode&theme=cl&v=2"
        return try {
            val response = http.postForm(target.lan, target.app, body)
            if (response.status == CREATED || response.status == OK) {
                DialLaunchOutcome.Launched
            } else {
                Log.d(TAG) { "DIAL launch answered ${response.status}" }
                DialLaunchOutcome.Failed
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.d(TAG) { "DIAL launch failed: ${e::class.simpleName}" }
            DialLaunchOutcome.Failed
        }
    }

    /**
     * Searches on every address until cancelled; [onScreen] gets each checked TV once per location key. Returns false
     * (after reporting [DiscoveryUnavailableReason.Error]) when a socket could not be opened.
     */
    private suspend fun ProducerScope<DiscoveryState>.search(
        lans: List<LanAddress>,
        onScreen: suspend (DiscoveredScreen, String) -> Unit,
    ): Boolean {
        val replies = WindowLimiter<Unit>(listOf(MAX_REPLIES_PER_SECOND to 1.seconds), clock)
        val seen = mutableSetOf<String>()
        val opened = mutableListOf<LanDatagramSocket>()
        try {
            coroutineScope {
                lans.forEach { lan ->
                    val socket = sockets.ssdpSearch(lan).also { opened += it }
                    launch(dispatchers.io) { sendSearches(socket) }
                    launch(dispatchers.io) {
                        receive(socket, lan) { location ->
                            val fresh = synchronized(seen) {
                                replies.tryAcquire(Unit) && seen.size < MAX_LOCATIONS && seen.add(location.id)
                            }
                            if (fresh) {
                                launch(
                                    dispatchers.io
                                ) { check(lan, location)?.let { onScreen(it, location.id) } }
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG) { "DIAL search failed: ${e::class.simpleName}" }
            send(DiscoveryState.Unavailable(DiscoveryUnavailableReason.Error))
            return false
        } finally {
            opened.forEach { it.closeQuietly() }
        }
        return true
    }

    private suspend fun sendSearches(socket: LanDatagramSocket) {
        val bytes = DialParsing.mSearch.encodeToByteArray()
        repeat(SEARCHES) { i ->
            if (i > 0) delay(SEARCH_INTERVAL)
            try {
                runInterruptible(dispatchers.io) {
                    socket.send(DatagramPacket(bytes, bytes.size, LanSockets.SSDP_GROUP, LanSockets.SSDP_PORT))
                }
            } catch (e: IOException) {
                Log.d(TAG) { "M-SEARCH failed: ${e::class.simpleName}" }
            }
        }
    }

    @Suppress("LoopWithTooManyJumpStatements")
    private suspend fun receive(socket: LanDatagramSocket, lan: LanAddress, onLocation: (DialLocation) -> Unit) {
        val buffer = ByteArray(DialParsing.MAX_REPLY + 1)
        coroutineScope {
            while (isActive && !socket.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    runInterruptible(dispatchers.io) {
                        socket.setTimeout(RECEIVE_POLL_MS)
                        socket.receive(packet)
                    }
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: IOException) {
                    break
                }
                val source = packet.address ?: continue
                DialParsing.reply(packet.data, packet.length, source, lan)?.let(onLocation)
            }
        }
    }

    /** Device description + app check (AC-S12); null = not a TV we list. */
    @Suppress("ReturnCount")
    private suspend fun check(lan: LanAddress, location: DialLocation): DiscoveredScreen? {
        try {
            val description = http.get(lan, location)
            if (description.status != OK || !DialParsing.safeXml(description.body)) return null
            val app = DialParsing.url(description.headers["application-url"] ?: return null) ?: return null
            if (app.address != location.address || !app.path.endsWith("/apps/")) return null
            val appTarget = DialLocation(app.address, app.port, app.path + "YouTube")
            val service = http.get(lan, appTarget)
            if (service.status != OK || !DialParsing.safeXml(service.body)) return null
            if (DialParsing.tag(service.body, "name") != "YouTube") return null
            // `additionalData` (e.g. a screenId) is ignored: every TV goes through the pairing-code path (§8 Q2).
            val rawName = DialParsing.tag(description.body, "friendlyName").orEmpty().take(DialParsing.MAX_NAME)
            val kind = if (DialParsing.tag(description.body, "manufacturer") == "Telvy") {
                ScreenKind.Telvy
            } else {
                ScreenKind.YouTube
            }
            val handle = newHandle()
            synchronized(targetsLock) { targets[handle] = Target(lan, appTarget) }
            return DiscoveredScreen(sanitizeDeviceName(rawName), kind, handle)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.d(TAG) { "DIAL device skipped: ${e::class.simpleName}" }
            return null
        }
    }

    private fun newHandle(): String = buildString {
        repeat(HANDLE_LENGTH) { append(HandleChars[random.nextInt(HandleChars.length)]) }
    }

    internal companion object {
        val SEARCH_WINDOW: Duration = 30.seconds
        const val SEARCHES: Int = 3
        val SEARCH_INTERVAL: Duration = 1.seconds
        const val MAX_LOCATIONS: Int = 16
        const val MAX_REPLIES_PER_SECOND: Int = 20
        val LAUNCH_WINDOWS: List<Pair<Int, Duration>> = listOf(1 to 5.seconds, 10 to 10.minutes)
        private const val RECEIVE_POLL_MS = 250
        private const val OK = 200
        private const val CREATED = 201
        private const val HANDLE_LENGTH = 16
        private const val HandleChars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        private const val TAG = "RemoteSender"
    }
}
