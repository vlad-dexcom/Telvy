package tv.telvy.data.remote

import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.security.SecureStorageUnavailableException
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings
import tv.telvy.data.remote.api.AppVisibility
import tv.telvy.data.remote.api.DiscoveryStatus
import tv.telvy.data.remote.api.LinkCodeState
import tv.telvy.data.remote.api.LoungeStatus
import tv.telvy.data.remote.api.PairingRequest
import tv.telvy.data.remote.api.PairingRequestId
import tv.telvy.data.remote.api.PairingVia
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.api.RemoteDeviceId
import tv.telvy.data.remote.api.RemoteError
import tv.telvy.data.remote.api.RemoteResult
import tv.telvy.data.remote.api.UnavailableReason
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * The §3.5 runtime: runs while remote control is enabled, the platform is a receiver, [SecureStorage] is available
 * and the app is in the foreground; otherwise nothing is open or in flight. All work runs on `dispatchers.io` in one
 * supervisor scope; policy state is serialized by one mutex. Never throws to callers.
 */
@Suppress("LongParameterList", "TooManyFunctions")
public class DefaultRemoteControl(
    private val settings: Settings,
    private val secureStorage: SecureStorage,
    private val visibility: AppVisibility,
    private val hub: DefaultRemotePlaybackHub,
    httpClient: HttpClient,
    private val discovery: RemoteDiscovery,
    private val platform: RemotePlatform,
    dispatchers: DispatcherProvider,
    private val clock: Clock = Clock.System,
    private val random: Random = Random.Default,
) : RemoteControl, AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val store = RemoteStore(secureStorage)
    private val api = LoungeApi(httpClient, platform.screenName)
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<RemoteControlState>(RemoteControlState.Disabled)
    private val mutableRequests = MutableStateFlow<List<PairingRequest>>(emptyList())
    private var session: Session? = null
    private var linkCode: Pair<String, Instant>? = null
    private val linkCodeMutex = Mutex()
    private val channelDispatcher = dispatchers.io.limitedParallelism(1)

    override val state: StateFlow<RemoteControlState> = mutableState.asStateFlow()
    override val pairingRequests: StateFlow<List<PairingRequest>> = mutableRequests.asStateFlow()

    /** Commands not on the allow-list (§3.3); counted, logged by name only at debug. */
    internal var ignoredCommands: Int = 0
        private set

    /** Allow-listed commands dropped by validation, blocking (P6) or rate limits; counted, never logged one by one. */
    internal var droppedCommands: Int = 0
        private set

    private class Session(val policy: PairingPolicy, val reporter: StatusReporter) {
        val rotations = Channel<Unit>(Channel.CONFLATED)

        /** Incremented by every rotation; work of an older identity is dropped (its channel may still deliver). */
        var generation = 0

        /** Outgoing state is withheld while commands are blocked (an unapproved member would receive it). */
        @Volatile
        var blocked = false
        var identity: ScreenIdentity? = null
        var token: LoungeToken? = null
        var channel: LoungeChannel? = null
        var lounge: LoungeStatus = LoungeStatus.Connecting
        var discovery: DiscoveryStatus = DiscoveryStatus.Off
    }

    private val commandBucket = TokenBucket(RemoteLimits.COMMAND_BURST, RemoteLimits.COMMAND_REFILL, clock)
    private val queueBucket = TokenBucket(RemoteLimits.QUEUE_BURST, RemoteLimits.QUEUE_REFILL, clock)
    private val registerLimiter = WindowLimiter<Unit>(RemoteLimits.REGISTER_WINDOWS, clock)

    init {
        scope.launch {
            combine(
                settings.observe(AppSettings.RemoteControlEnabled),
                settings.observe(AppSettings.RemoteDiscoveryEnabled),
                visibility.isForeground,
            ) { enabled, discoveryEnabled, foreground -> Triple(enabled, discoveryEnabled, foreground) }
                .distinctUntilChanged()
                .collectLatest { (enabled, discoveryEnabled, foreground) ->
                    runFor(enabled, discoveryEnabled, foreground)
                }
        }
    }

    /** Stops everything for good (tests, process teardown). */
    override fun close() {
        scope.cancel()
    }

    private suspend fun runFor(enabled: Boolean, discoveryEnabled: Boolean, foreground: Boolean) {
        val storageAvailable = enabled && platform.isReceiver && storageAvailable()
        mutableState.value = when {
            !enabled -> RemoteControlState.Disabled
            !platform.isReceiver -> RemoteControlState.Unavailable(UnavailableReason.NotAReceiver)
            !storageAvailable -> RemoteControlState.Unavailable(UnavailableReason.SecureStorageUnavailable)
            !foreground -> RemoteControlState.Paused
            else -> RemoteControlState.Starting
        }
        if (mutableState.value != RemoteControlState.Starting) return
        Log.i(TAG) { "Remote control starting" }
        try {
            runSession(discoveryEnabled)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecureStorageUnavailableException) {
            mutableState.value = RemoteControlState.Unavailable(UnavailableReason.SecureStorageUnavailable)
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.w(TAG) { "Remote control stopped: ${e::class.simpleName}" }
            mutableState.value = RemoteControlState.Unavailable(UnavailableReason.SecureStorageUnavailable)
        } finally {
            mutex.withLockNonCancellable {
                session = null
                mutableRequests.value = emptyList()
                hub.clearQueue()
            }
            Log.i(TAG) { "Remote control stopped" }
        }
    }

    private suspend fun storageAvailable(): Boolean = try {
        secureStorage.isAvailable()
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") _: Exception) {
        false
    }

    private suspend fun runSession(discoveryEnabled: Boolean): Unit = coroutineScope {
        val policy = PairingPolicy(store.pairingState(), store.denied(), clock, ::newId)
        val reporter = StatusReporter(hub, clock) { messages ->
            session?.takeIf { !it.blocked }?.channel?.send(messages)
        }
        val current = Session(policy, reporter)
        mutex.withLock {
            session = current
            publish()
        }
        launch { reporter.run() }
        if (discoveryEnabled) {
            val udn = store.dialUdn { newId() }
            launch {
                discovery.run(platform.screenName, udn, ::onDialLaunch) { status ->
                    current.discovery = status
                    publishAsync()
                }
            }
        }
        while (true) {
            val job = launch { runIdentity(current) }
            current.rotations.receive()
            job.cancelAndJoin()
        }
    }

    private suspend fun runIdentity(current: Session) {
        val generation = mutex.withLock { current.generation }
        setLounge(current, generation, LoungeStatus.Connecting)
        val identity = try {
            ensureIdentity(current, generation)
        } catch (_: InvalidCredentialException) {
            setLounge(current, generation, LoungeStatus.Offline)
            return
        }
        val tokens = object : TokenSource {
            override suspend fun current(): LoungeToken {
                val cached = current.token ?: store.token(identity.screenId)
                if (cached != null && clock.now() < cached.expiration - TOKEN_REFRESH_MARGIN) {
                    current.token = cached
                    return cached
                }
                return refresh()
            }

            override suspend fun refresh(): LoungeToken {
                val fresh = try {
                    api.loungeToken(identity.screenId)
                } catch (_: LoungeProtocolException) {
                    throw InvalidCredentialException()
                }
                mutex.withLock {
                    // A token fetched for a rotated identity must never be stored for the new one.
                    if (current.generation != generation) throw CancellationException("Identity rotated")
                    store.saveToken(fresh, identity.screenId)
                    current.token = fresh
                }
                return fresh
            }
        }
        val channel = LoungeChannel(api, identity, tokens, random, { setLounge(current, generation, it) }) {
            onMessage(current, generation, it)
        }
        mutex.withLock { if (current.generation == generation) current.channel = channel }
        try {
            // One thread per channel: its send and bind loops share AID/RID/ofs/session state.
            withContext(channelDispatcher) { channel.run() }
        } finally {
            mutex.withLockNonCancellable { if (current.channel === channel) current.channel = null }
        }
    }

    /** The stored identity, or a new one (V1-validated `generate_screen_id` + a random lounge `device_id`). */
    @OptIn(ExperimentalUuidApi::class)
    @Suppress("ThrowsCount")
    private suspend fun ensureIdentity(current: Session, generation: Int): ScreenIdentity {
        var attempt = 0
        while (true) {
            store.identity()?.let { return adopt(current, generation, it) }
            try {
                val screenId = try {
                    api.generateScreenId()
                } catch (_: LoungeProtocolException) {
                    throw InvalidCredentialException()
                }
                val identity = ScreenIdentity(screenId, Uuid.random().toString())
                return mutex.withLock {
                    if (current.generation != generation) throw CancellationException("Identity rotated")
                    store.saveIdentity(identity)
                    current.identity = identity
                    identity
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: InvalidCredentialException) {
                throw e
            } catch (e: SecureStorageUnavailableException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                Log.d(TAG) { "Screen ID request failed: ${e::class.simpleName}" }
                delay((1L shl attempt.coerceAtMost(MAX_SHIFT)).seconds)
                attempt++
            }
        }
    }

    private suspend fun adopt(current: Session, generation: Int, identity: ScreenIdentity): ScreenIdentity =
        mutex.withLock {
            if (current.generation != generation) throw CancellationException("Identity rotated")
            current.identity = identity
            identity
        }

    @Suppress("CyclomaticComplexMethod")
    private suspend fun onMessage(source: Session, generation: Int, message: LoungeMessage) {
        mutex.withLock {
            val current = session ?: return
            // Messages of a rotated identity's channel (still draining) never reach the new policy.
            if (current !== source || current.generation != generation) return
            when (val inbound = LoungeCommands.map(message, hub.queue.value)) {
                is Inbound.Command -> onCommand(current, inbound.command)
                Inbound.QueryNowPlaying -> if (!current.policy.commandsBlocked) {
                    current.channel?.send(current.reporter.nowPlaying())
                } else {
                    droppedCommands++
                }
                Inbound.QueryVolume -> if (!current.policy.commandsBlocked) {
                    current.channel?.send(current.reporter.volume())
                } else {
                    droppedCommands++
                }
                is Inbound.Joined -> apply(current.policy.onJoin(inbound.device))
                is Inbound.Left -> apply(current.policy.onLeave(inbound.rawKey))
                is Inbound.Status -> apply(current.policy.onStatus(inbound.devices))
                is Inbound.Ignored -> {
                    ignoredCommands++
                    Log.d(TAG) { "Ignored remote command: ${loggableName(inbound.name)}" }
                }
                is Inbound.Rejected -> droppedCommands++
                is Inbound.SessionId, is Inbound.GSessionId, Inbound.Noop -> Unit
            }
        }
    }

    private fun onCommand(current: Session, command: RemoteCommand) {
        val isQueue = command is RemoteCommand.PlayQueue || command is RemoteCommand.UpdateQueue
        when {
            current.policy.commandsBlocked -> droppedCommands++
            !commandBucket.tryAcquire() -> droppedCommands++
            isQueue && !queueBucket.tryAcquire() -> droppedCommands++
            else -> hub.emit(command)
        }
    }

    /** Persists first (P2, P4), then publishes. Caller holds [mutex]. */
    private suspend fun apply(effect: PolicyEffect) {
        if (effect.persist) persistPairingState()
        publish()
    }

    private suspend fun persistPairingState() {
        val policy = session?.policy ?: return
        policy.trimApproved(store::fits)
        store.savePairingState(policy.state)
    }

    /** DIAL `POST /apps/YouTube` (§3.6, P2): registers the code, persists the counter, then answers `201`. */
    @Suppress("ReturnCount")
    private suspend fun onDialLaunch(pairingCode: String): DialLaunchResult {
        if (!Validation.isPairingCode(pairingCode)) return DialLaunchResult.Rejected
        val identity = mutex.withLock {
            if (!registerLimiter.tryAcquire(Unit)) return DialLaunchResult.RateLimited
            session?.identity
        } ?: return DialLaunchResult.Rejected
        return try {
            api.registerPairingCode(identity, pairingCode)
            mutex.withLock {
                val policy = session?.takeIf { it.identity === identity }?.policy ?: return DialLaunchResult.Rejected
                apply(policy.registrationIssued(PairingVia.Discovery))
            }
            DialLaunchResult.Created
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.d(TAG) { "Pairing code registration failed: ${e::class.simpleName}" }
            DialLaunchResult.Rejected
        }
    }

    override suspend fun approve(requestId: PairingRequestId): RemoteResult = guarded {
        mutex.withLock {
            val policy = session?.policy ?: return@guarded RemoteResult.Failed(RemoteError.NotRunning)
            val effect = policy.approve(requestId) ?: return@guarded RemoteResult.Failed(RemoteError.NotFound)
            apply(effect)
        }
        RemoteResult.Ok
    }

    override suspend fun deny(requestId: PairingRequestId): RemoteResult = guarded {
        mutex.withLock {
            val current = session ?: return@guarded RemoteResult.Failed(RemoteError.NotRunning)
            current.policy.deny(requestId) ?: return@guarded RemoteResult.Failed(RemoteError.NotFound)
            current.policy.trimDenied(store::fits)
            store.saveDenied(current.policy.denied)
            rotate(current, clearDenied = false)
        }
        RemoteResult.Ok
    }

    override suspend fun dismiss(requestId: PairingRequestId): RemoteResult = guarded {
        mutex.withLock {
            val policy = session?.policy ?: return@guarded RemoteResult.Failed(RemoteError.NotRunning)
            apply(policy.dismiss(requestId) ?: return@guarded RemoteResult.Failed(RemoteError.NotFound))
        }
        RemoteResult.Ok
    }

    override suspend fun forgetDevice(id: RemoteDeviceId): RemoteResult = guarded {
        mutex.withLock {
            val policy = session?.policy
            if (policy != null) {
                if (!policy.forget(id.value)) return@guarded RemoteResult.Failed(RemoteError.NotFound)
                persistPairingState()
                publish()
            } else {
                val stored = store.pairingState()
                if (stored.approved.none { it.id == id.value }) return@guarded RemoteResult.Failed(RemoteError.NotFound)
                store.savePairingState(stored.copy(approved = stored.approved.filter { it.id != id.value }))
            }
        }
        RemoteResult.Ok
    }

    override suspend fun resetPairing(): RemoteResult = guarded {
        mutex.withLock {
            store.clearAll()
            session?.let { rotate(it, clearDenied = true) }
        }
        RemoteResult.Ok
    }

    /** P8/P10: closes the bind channel, drops the identity; the session loop then creates a new one. */
    private suspend fun rotate(current: Session, clearDenied: Boolean) {
        current.generation++
        current.channel = null
        store.clearIdentity()
        current.policy.rotate(clearDenied)
        current.identity = null
        current.token = null
        linkCode = null
        hub.clearQueue()
        current.rotations.trySend(Unit)
        publish()
    }

    override fun linkCodes(): Flow<LinkCodeState> = flow {
        emit(LinkCodeState.Loading)
        var counted = false
        while (true) {
            val (next, fresh) = obtainLinkCode()
            if (next is LinkCodeState.Code && fresh && !counted) {
                // One P2 increment per display session (AC-66), persisted before the code is shown.
                val persisted = mutex.withLock {
                    val policy = session?.policy ?: return@withLock false
                    apply(policy.registrationIssued(PairingVia.LinkCode))
                    true
                }
                if (!persisted) {
                    emit(LinkCodeState.Failed(RemoteError.NotRunning))
                    return@flow
                }
                counted = true
            }
            emit(next)
            if (next !is LinkCodeState.Code) return@flow
            delay(RemoteLimits.LINK_CODE_REFRESH)
        }
    }

    /** A cached code younger than 30 s is reused without a request (rate limit, AC-17); `second` = newly issued. */
    private suspend fun obtainLinkCode(): Pair<LinkCodeState, Boolean> = linkCodeMutex.withLock {
        val now = clock.now()
        linkCode?.takeIf { now - it.second < RemoteLimits.LINK_CODE_INTERVAL }?.let { (digits, issued) ->
            return@withLock LinkCodeState.Code(digits, issued + RemoteLimits.LINK_CODE_VALIDITY) to false
        }
        val (identity, token) = mutex.withLock { session?.identity to session?.token }
        if (identity == null || token == null) return@withLock LinkCodeState.Failed(RemoteError.NotRunning) to false
        try {
            val digits = api.pairingCode(identity, token)
            linkCode = digits to now
            LinkCodeState.Code(digits, now + RemoteLimits.LINK_CODE_VALIDITY) to true
        } catch (e: CancellationException) {
            throw e
        } catch (_: LoungeProtocolException) {
            LinkCodeState.Failed(RemoteError.Protocol) to false
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.d(TAG) { "Link code request failed: ${e::class.simpleName}" }
            LinkCodeState.Failed(RemoteError.Network) to false
        }
    }

    private fun setLounge(current: Session, generation: Int, status: LoungeStatus) {
        scope.launch {
            mutex.withLock {
                if (current.generation != generation) return@withLock
                current.lounge = status
                publish()
            }
        }
    }

    private fun publishAsync() {
        scope.launch { mutex.withLock { publish() } }
    }

    /** Caller holds [mutex]. */
    private fun publish() {
        val current = session ?: return
        val policy = current.policy
        val blocked = policy.commandsBlocked
        if (current.blocked && !blocked) {
            // Unblocked: the remotes get the current state they were not sent while blocked.
            current.channel?.send(current.reporter.nowPlaying() + current.reporter.volume())
        }
        current.blocked = blocked
        mutableRequests.value = policy.requests
        mutableState.value = RemoteControlState.Running(
            lounge = current.lounge,
            discovery = current.discovery,
            connected = policy.connected,
            approved = policy.state.approved.map { it.toDevice() },
            commandsBlocked = policy.commandsBlocked,
            tainted = policy.state.tainted,
        )
    }

    private suspend inline fun guarded(block: () -> RemoteResult): RemoteResult = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: SecureStorageUnavailableException) {
        RemoteResult.Failed(RemoteError.SecureStorageUnavailable)
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Log.w(TAG) { "Remote control action failed: ${e::class.simpleName}" }
        RemoteResult.Failed(RemoteError.SecureStorageUnavailable)
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun newId(): String = Uuid.random().toString()

    private suspend inline fun <T> Mutex.withLockNonCancellable(crossinline block: () -> T): T =
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { withLock { block() } }

    private companion object {
        const val TAG = "Remote"
        val TOKEN_REFRESH_MARGIN = 1.hours
        const val MAX_SHIFT = 6
        private val LoggableName = Regex("[A-Za-z]{1,32}")

        /** Command names are sender-controlled; anything unusual is not echoed into logs. */
        fun loggableName(name: String): String = if (LoggableName.matches(name)) name else "<invalid>"
    }
}
