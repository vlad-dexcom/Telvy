package tv.telvy.data.remote

import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.selects.select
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
    private var lastLinkAttempt: Instant? = null
    private val restarts = MutableStateFlow(0)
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

    private data class Inputs(
        val enabled: Boolean,
        val discoveryEnabled: Boolean,
        val foreground: Boolean,
        val restart: Int,
    )

    private class Session(val policy: PairingPolicy, val reporter: StatusReporter) {
        val rotations = Channel<Unit>(Channel.CONFLATED)

        /** Completed when a SecureStorage write failed: the session stops as Unavailable (§3.5). */
        val failed = CompletableDeferred<Unit>()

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
                restarts,
            ) { enabled, discovery, foreground, restart -> Inputs(enabled, discovery, foreground, restart) }
                .distinctUntilChanged()
                .collectLatest { runFor(it.enabled, it.discoveryEnabled, it.foreground) }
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
            val rotated = select {
                current.rotations.onReceive { true }
                current.failed.onAwait { false }
            }
            job.cancelAndJoin()
            if (!rotated) throw SecureStorageUnavailableException("Secure storage write failed")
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
        val channel = LoungeChannel(
            api = api,
            identity = identity,
            tokens = tokens,
            random = random,
            onStatus = { setLounge(current, generation, it) },
            onSessionStart = { onSessionStart(current, generation) },
            onMessage = { message, authoritative -> onMessage(current, generation, message, authoritative) },
            onSessionOpened = { onSessionOpened(current, generation) },
        )
        mutex.withLock { if (current.generation == generation) current.channel = channel }
        try {
            // One thread per channel: its send and bind loops share AID/RID/ofs/session state.
            withContext(channelDispatcher) { channel.run() }
        } catch (_: SecureStorageUnavailableException) {
            current.failed.complete(Unit)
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

    /** A new bind session: commands are blocked until its first valid `loungeStatus` (P1, P6). */
    private suspend fun onSessionStart(source: Session, generation: Int) {
        mutex.withLock {
            if (session !== source || source.generation != generation) return
            source.policy.sessionStarted()
            publish()
        }
    }

    /** P1/P6: a bind-open response without a valid `loungeStatus` keeps the session blocked; ask for another one. */
    private suspend fun onSessionOpened(source: Session, generation: Int) {
        mutex.withLock {
            if (session !== source || source.generation != generation) return
            if (source.policy.awaitingStatus) source.channel?.requestRebind()
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private suspend fun onMessage(source: Session, generation: Int, message: LoungeMessage, authoritative: Boolean) {
        mutex.withLock {
            val current = session ?: return
            // Messages of a rotated identity's channel (still draining) never reach the new policy.
            if (current !== source || current.generation != generation) return
            val inbound = LoungeCommands.map(message, hub.queue.value, current.identity?.deviceId)
            try {
                onInbound(current, inbound, authoritative)
            } catch (_: SecureStorageUnavailableException) {
                // The session is failing (commit() rolled the policy back); nothing of this message applies.
            }
        }
    }

    /** Caller holds [mutex]. */
    private suspend fun onInbound(current: Session, inbound: Inbound, authoritative: Boolean) {
        when (inbound) {
            is Inbound.Command -> onCommand(current, inbound.command)
            Inbound.QueryNowPlaying -> if (allowQuery(current)) current.channel?.send(current.reporter.nowPlaying())
            Inbound.QueryVolume -> if (allowQuery(current)) current.channel?.send(current.reporter.volume())
            is Inbound.Joined -> commit(current) { it.onJoin(inbound.device) }
            is Inbound.Left -> rebindIfNeeded(current, commit(current) { it.onLeave() })
            is Inbound.Status -> {
                val effect = commit(current) { it.onStatus(inbound.devices, authoritative) }
                rebindIfNeeded(current, effect)
            }
            is Inbound.Ignored -> {
                ignoredCommands++
                Log.d(TAG) { "Ignored remote command: ${loggableName(inbound.name)}" }
            }
            is Inbound.Rejected -> droppedCommands++
            is Inbound.SessionId, is Inbound.GSessionId, Inbound.Noop -> Unit
        }
    }

    private fun rebindIfNeeded(current: Session, effect: PolicyEffect?) {
        if (effect?.rebind == true) current.channel?.requestRebind()
    }

    /** Queries are answered only while unblocked, and count against the command rate limit (each is a POST). */
    private fun allowQuery(current: Session): Boolean {
        val allowed = !current.policy.commandsBlocked && commandBucket.tryAcquire()
        if (!allowed) droppedCommands++
        return allowed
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

    /**
     * Applies [change] to the policy and persists the result **before** it is published or acted on (P2, P4, P7). If
     * the write fails, the policy is rolled back, the session fails (Unavailable, §3.5) and
     * [SecureStorageUnavailableException] is thrown. Returns null when [change] did nothing. Caller holds [mutex].
     */
    private suspend fun commit(
        current: Session,
        persistDenied: Boolean = false,
        change: (PairingPolicy) -> PolicyEffect?,
    ): PolicyEffect? {
        val policy = current.policy
        val snapshot = policy.snapshot()
        val effect = change(policy) ?: return null
        try {
            if (effect.persist) {
                policy.trimApproved(store::fits)
                store.savePairingState(policy.state)
            }
            if (persistDenied) {
                policy.trimDenied(store::fits)
                store.saveDenied(policy.denied)
            }
        } catch (e: CancellationException) {
            policy.restore(snapshot)
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            policy.restore(snapshot)
            current.failed.complete(Unit)
            Log.w(TAG) { "Secure storage write failed: ${e::class.simpleName}" }
            throw SecureStorageUnavailableException("Secure storage write failed", e)
        }
        publish()
        return effect
    }

    /** DIAL `POST /apps/YouTube` (§3.6, P2): registers the code, persists the counter, then answers `201`. */
    @Suppress("ReturnCount")
    private suspend fun onDialLaunch(pairingCode: String): DialLaunchResult {
        if (!Validation.isPairingCode(pairingCode)) return DialLaunchResult.Rejected
        // P2: the counter goes up (persisted) before the code is registered, so there is no window in which a
        // registered sender could join while the counter still allows silent joins; a failure takes it back.
        var counted = false
        val (current, identity) = try {
            mutex.withLock {
                if (!registerLimiter.tryAcquire(Unit)) return DialLaunchResult.RateLimited
                val current = session ?: return DialLaunchResult.Rejected
                val identity = current.identity ?: return DialLaunchResult.Rejected
                counted = commit(current) { it.registrationIssued(PairingVia.Discovery) }?.persist == true
                current to identity
            }
        } catch (_: SecureStorageUnavailableException) {
            return DialLaunchResult.Rejected
        }
        return try {
            api.registerPairingCode(identity, pairingCode)
            DialLaunchResult.Created
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.d(TAG) { "Pairing code registration failed: ${e::class.simpleName}" }
            if (counted) {
                try {
                    mutex.withLock {
                        if (session === current && current.identity === identity) {
                            commit(current) { it.registrationFailed() }
                        }
                    }
                } catch (_: SecureStorageUnavailableException) {
                    // The session is failing anyway.
                }
            }
            DialLaunchResult.Rejected
        }
    }

    override suspend fun approve(requestId: PairingRequestId): RemoteResult = guarded {
        mutex.withLock {
            val current = session ?: return@guarded RemoteResult.Failed(RemoteError.NotRunning)
            commit(current) { it.approve(requestId) } ?: return@guarded RemoteResult.Failed(RemoteError.NotFound)
        }
        RemoteResult.Ok
    }

    override suspend fun deny(requestId: PairingRequestId): RemoteResult = guarded {
        mutex.withLock {
            val current = session ?: return@guarded RemoteResult.Failed(RemoteError.NotRunning)
            commit(current, persistDenied = true) { policy -> policy.deny(requestId)?.let { PolicyEffect() } }
                ?: return@guarded RemoteResult.Failed(RemoteError.NotFound)
            rotate(current, clearDenied = false)
        }
        RemoteResult.Ok
    }

    override suspend fun dismiss(requestId: PairingRequestId): RemoteResult = guarded {
        mutex.withLock {
            val current = session ?: return@guarded RemoteResult.Failed(RemoteError.NotRunning)
            commit(current) { it.dismiss(requestId) } ?: return@guarded RemoteResult.Failed(RemoteError.NotFound)
        }
        RemoteResult.Ok
    }

    override suspend fun forgetDevice(id: RemoteDeviceId): RemoteResult = guarded {
        mutex.withLock {
            val current = session
            if (current != null) {
                commit(current) { if (it.forget(id.value)) PolicyEffect(persist = true) else null }
                    ?: return@guarded RemoteResult.Failed(RemoteError.NotFound)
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
        // A full restart, so discovery advertises the new DIAL UDN as well.
        restarts.value++
        RemoteResult.Ok
    }

    /** P8/P10: closes the bind channel, drops the identity; the session loop then creates a new one. */
    private suspend fun rotate(current: Session, clearDenied: Boolean) {
        current.generation++
        current.channel = null
        try {
            store.clearIdentity()
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            current.failed.complete(Unit)
            throw SecureStorageUnavailableException("Secure storage write failed", e)
        }
        current.policy.rotate(clearDenied)
        current.identity = null
        current.token = null
        linkCode = null
        lastLinkAttempt = null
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
                // One P2 increment per display session (AC-66), persisted before the code is shown; never throws.
                val error = try {
                    mutex.withLock {
                        val current = session ?: return@withLock RemoteError.NotRunning
                        commit(current) { it.registrationIssued(PairingVia.LinkCode) }
                        null
                    }
                } catch (_: SecureStorageUnavailableException) {
                    RemoteError.SecureStorageUnavailable
                }
                if (error != null) {
                    emit(LinkCodeState.Failed(error))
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
        // 1 request per 30 s, failures included.
        lastLinkAttempt?.takeIf { now - it < RemoteLimits.LINK_CODE_INTERVAL }?.let {
            return@withLock LinkCodeState.Failed(RemoteError.RateLimited) to false
        }
        lastLinkAttempt = now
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
