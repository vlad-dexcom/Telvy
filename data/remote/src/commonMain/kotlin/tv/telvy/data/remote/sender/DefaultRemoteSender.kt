package tv.telvy.data.remote.sender

import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.security.Crypto
import tv.telvy.core.security.SecureStorage
import tv.telvy.data.remote.LoungeHttpException
import tv.telvy.data.remote.LoungeProtocolException
import tv.telvy.data.remote.LoungeToken
import tv.telvy.data.remote.OutgoingMessage
import tv.telvy.data.remote.TokenBucket
import tv.telvy.data.remote.Validation
import tv.telvy.data.remote.WindowLimiter
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.DiscoveredScreen
import tv.telvy.data.remote.api.sender.DiscoveryState
import tv.telvy.data.remote.api.sender.LostReason
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SavedScreen
import tv.telvy.data.remote.api.sender.SavedScreenId
import tv.telvy.data.remote.api.sender.ScreenInfo
import tv.telvy.data.remote.api.sender.ScreenKind
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderError
import tv.telvy.data.remote.api.sender.SenderKeepAlive
import tv.telvy.data.remote.api.sender.SenderQueue
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.api.sender.TakeBackResult
import tv.telvy.data.remote.api.sender.TvAfterTakeBack
import tv.telvy.data.remote.api.sender.TvPlayState
import tv.telvy.data.remote.api.sender.TvPlayback
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The phone as a YouTube Lounge remote (remote-sender §3.3–§3.6, §3.12 data part). One active TV at a time. All work
 * runs on one serialized `dispatchers.io` lane in a supervisor scope; public calls never throw. Nothing here logs an
 * identifier, a token, a code, a TV name or an address.
 *
 * [resets] clears the phone's [SenderQueue] (bound to account switches by the app, §3.5).
 */
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
public class DefaultRemoteSender(
    secureStorage: SecureStorage,
    private val keepAlive: SenderKeepAlive,
    httpClient: HttpClient,
    private val discovery: SenderDiscovery,
    dispatchers: DispatcherProvider,
    private val clock: Clock = Clock.System,
    private val random: Random = Random.Default,
    private val senderName: String = ANDROID_SENDER_NAME,
    resets: Flow<Unit> = emptyFlow(),
) : RemoteSender, AutoCloseable {
    private val lane = dispatchers.io.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + lane)
    private val store = SenderStore(secureStorage)
    private val api = LoungeRemoteApi(httpClient)
    private val operations = Mutex()
    private val loaded = CompletableDeferred<Unit>()
    private val mutableState = MutableStateFlow<SenderState>(SenderState.Idle)
    private val mutableSaved = MutableStateFlow<List<SavedScreen>>(emptyList())
    private val mutableCanRemember = MutableStateFlow(true)
    private var saved: List<StoredScreen> = emptyList()
    private var session: Session? = null
    private var resume: SavedScreenId? = null
    private val codeLimiter = WindowLimiter<Unit>(CODE_WINDOWS, clock)
    private val commandBucket = TokenBucket(COMMAND_BURST, COMMAND_REFILL, clock)
    private val queueBucket = TokenBucket(QUEUE_BURST, QUEUE_REFILL, clock)

    override val state: StateFlow<SenderState> = mutableState.asStateFlow()
    override val savedScreens: StateFlow<List<SavedScreen>> = mutableSaved.asStateFlow()
    override val canRemember: StateFlow<Boolean> = mutableCanRemember.asStateFlow()

    /** Incoming messages not used by the sender (unknown, relayed commands, …); never logged one by one. */
    internal var ignoredMessages: Int = 0
        private set

    init {
        scope.launch { load() }
        scope.launch { keepAlive.active.collect { active -> if (active) onActive() else onInactive() } }
        scope.launch {
            resets.collect {
                session?.let {
                    it.queue = null
                    publish()
                }
            }
        }
    }

    override fun close() {
        scope.cancel()
    }

    override fun discover(): Flow<DiscoveryState> = discovery.discover()

    override suspend fun connectWithCode(code: String, remember: Boolean): SenderResult = guarded {
        val digits = code.filterNot { it == ' ' }
        if (!Validation.isLinkCode(digits)) return@guarded SenderResult.Failed(SenderError.InvalidCode)
        if (!codeLimiter.tryAcquire(Unit)) return@guarded SenderResult.Failed(SenderError.RateLimited)
        endSession(terminate = true)
        mutableState.value = SenderState.Connecting(ScreenInfo(null, "", ScreenKind.Unknown))
        val paired = when (val outcome = pair(digits)) {
            is PairOutcome.Paired -> outcome.screen
            is PairOutcome.Failed -> return@guarded idle(outcome.error)
        } ?: return@guarded idle(SenderError.CodeNotFound)
        startPaired(paired, ScreenKind.Unknown, remember)
    }

    override suspend fun connect(screen: DiscoveredScreen, remember: Boolean): SenderResult = guarded {
        endSession(terminate = true)
        mutableState.value = SenderState.Connecting(ScreenInfo(null, screen.name, screen.kind))
        val pairingCode = pairingCode()
        when (discovery.launch(screen, pairingCode)) {
            DialLaunchOutcome.Launched -> Unit
            DialLaunchOutcome.RateLimited -> return@guarded idle(SenderError.RateLimited)
            DialLaunchOutcome.Failed -> return@guarded idle(SenderError.Network)
        }
        // Path D: the TV registers the code with the Lounge; poll get_screen every 1 s for at most 15 s.
        val deadline = clock.now() + DIAL_PAIRING_TIMEOUT
        var result: SenderResult? = null
        while (result == null) {
            when (val outcome = pair(pairingCode)) {
                is PairOutcome.Paired -> outcome.screen?.let {
                    result = startPaired(it.withName(screen.name), screen.kind, remember)
                }
                is PairOutcome.Failed -> if (outcome.error == SenderError.Protocol) result = idle(outcome.error)
            }
            if (result == null) {
                if (clock.now() + DIAL_POLL_INTERVAL > deadline) {
                    result = idle(SenderError.Network)
                } else {
                    delay(
                        DIAL_POLL_INTERVAL
                    )
                }
            }
        }
        checkNotNull(result)
    }

    override suspend fun connect(screen: SavedScreenId): SenderResult = guarded { connectSaved(screen) }

    override suspend fun disconnect() {
        guarded {
            resume = null
            endSession(terminate = true)
            SenderResult.Ok
        }
    }

    override suspend fun forget(screen: SavedScreenId): SenderResult = guarded {
        if (session?.localId == screen.value) endSession(terminate = true)
        if (resume == screen) resume = null
        val remaining = saved.filterNot { it.localId == screen.value }
        if (remaining.size == saved.size) return@guarded SenderResult.Ok
        if (persist(remaining)) SenderResult.Ok else SenderResult.Failed(SenderError.SecureStorageUnavailable)
    }

    override suspend fun send(command: SenderCommand): SenderResult = onLane {
        val s = session?.takeIf { it.isActive } ?: return@onLane SenderResult.Failed(SenderError.NotConnected)
        when (command) {
            is SenderCommand.PlayQueue ->
                sendQueue(s, SenderQueue(command.videoIds, command.currentIndex, command.playlistId), command.start)
            is SenderCommand.AddToQueue -> addToQueue(s, command)
            is SenderCommand.SeekTo -> sendSimple(s, SenderCommandBuilder.seekTo(command.position, s.duration))
            is SenderCommand.SeekBy ->
                sendSimple(s, SenderCommandBuilder.seekTo(s.currentPosition() + command.delta, s.duration))
            is SenderCommand.SetVolume -> setVolume(s, command)
            SenderCommand.Play -> sendSimple(s, SenderCommandBuilder.play())
            SenderCommand.Pause -> sendSimple(s, SenderCommandBuilder.pause())
            SenderCommand.Next -> sendSimple(s, SenderCommandBuilder.next())
            SenderCommand.Previous -> sendSimple(s, SenderCommandBuilder.previous())
            SenderCommand.Stop -> sendSimple(s, SenderCommandBuilder.stopVideo())
        }
    }

    /**
     * §3.13 "Network while the screen is off": an unbound (or stale) channel is reconnected at once, and the
     * command is sent once `Active` again, within [BACKGROUND_RECONNECT_WAIT]. Only the latest command per kind is
     * kept; on timeout or loss it is dropped. Bound but not `Active` (waiting for the TV, screen offline): nothing.
     */
    @Suppress("ReturnCount")
    override suspend fun sendFromBackground(command: SenderCommand): SenderResult = onLane {
        val s = session?.takeIf { it.lost == null } ?: return@onLane SenderResult.Failed(SenderError.NotConnected)
        if (s.isActive) {
            val result = send(command)
            if (result != SenderResult.Failed(SenderError.Network)) return@onLane result
        } else if (s.bound && s.reconnecting == null) {
            return@onLane SenderResult.Failed(SenderError.NotConnected)
        }
        val kind = BackgroundKind.of(command)
        s.pendingBackground[kind] = command
        Log.d(TAG) { "Background command waits for a reconnect" }
        s.channel.reconnectNow()
        withTimeoutOrNull(BACKGROUND_RECONNECT_WAIT) {
            mutableState.first { session !== s || s.lost != null || s.isActive }
        }
        if (session === s && s.isActive) {
            val latest = s.pendingBackground.remove(kind) ?: return@onLane SenderResult.Ok
            send(latest)
        } else {
            if (s.pendingBackground[kind] === command) s.pendingBackground.remove(kind)
            Log.d(TAG) { "Background command dropped" }
            SenderResult.Failed(SenderError.Network)
        }
    }

    override suspend fun takeBack(tvAfter: TvAfterTakeBack): TakeBackResult = onLane {
        val s = session?.takeIf { it.isActive } ?: return@onLane TakeBackResult.Failed(SenderError.NotConnected)
        if (s.playback?.videoId == null) return@onLane TakeBackResult.Failed(SenderError.NothingPlaying)
        val version = s.stateVersion.value
        s.channel.send(listOf(SenderCommandBuilder.getNowPlaying()))
        withTimeoutOrNull(TAKE_BACK_WAIT) { s.stateVersion.first { it > version } }
        val playback = s.playback
        val videoId = playback?.videoId ?: return@onLane TakeBackResult.Failed(SenderError.NothingPlaying)
        val start = takeBackPosition(playback)
        val message = if (tvAfter == TvAfterTakeBack.Stop) {
            SenderCommandBuilder.stopVideo()
        } else {
            SenderCommandBuilder.pause()
        }
        val tvUpdated = commandBucket.tryAcquire() && s.channel.send(listOf(message))
        val playlistId = s.queue?.takeIf { videoId in it.videoIds }?.playlistId
        TakeBackResult.Open(videoId, playlistId, start, tvUpdated)
    }

    // ---------------------------------------------------------------------------------------------------------------

    private suspend fun load() {
        val available = store.isAvailable()
        mutableCanRemember.value = available
        if (available) {
            try {
                saved = store.load()
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                Log.w(TAG) { "Saved TVs unavailable: ${e::class.simpleName}" }
                mutableCanRemember.value = false
            }
        }
        mutableSaved.value = saved.map { it.toSaved() }
        loaded.complete(Unit)
    }

    private suspend fun onInactive() {
        operations.withLock {
            val s = session ?: return
            // The Lounge drops an unpolled remote after about 40 s; no terminate (§3.3 Lifecycle).
            resume = s.localId?.takeIf { s.lost == null }?.let(::SavedScreenId)
            endSession(terminate = false)
            Log.d(TAG) { "Sender paused" }
        }
    }

    private fun onActive() {
        val target = resume ?: return
        resume = null
        scope.launch { guarded { connectSaved(target) } }
    }

    @Suppress("ReturnCount")
    private suspend fun connectSaved(id: SavedScreenId): SenderResult {
        loaded.await()
        val entry = saved.firstOrNull { it.localId == id.value } ?: return SenderResult.Failed(SenderError.NotConnected)
        session?.let { if (it.localId == entry.localId && it.lost == null) return SenderResult.Ok }
        endSession(terminate = true)
        return startSession(
            screen = ScreenInfo(id, entry.name, entry.kind),
            screenId = entry.screenId,
            identity = SenderIdentity(entry.deviceId, senderName),
            token = entry.token,
            localId = entry.localId,
        )
    }

    private sealed interface PairOutcome {
        class Paired(val screen: PairedScreen?) : PairOutcome

        class Failed(val error: SenderError) : PairOutcome
    }

    private suspend fun pair(code: String): PairOutcome = try {
        PairOutcome.Paired(api.getScreen(code))
    } catch (e: CancellationException) {
        throw e
    } catch (_: LoungeProtocolException) {
        PairOutcome.Failed(SenderError.Protocol)
    } catch (e: LoungeHttpException) {
        Log.d(TAG) { "get_screen failed: HTTP ${e.status}" }
        PairOutcome.Failed(SenderError.Network)
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Log.d(TAG) { "get_screen failed: ${e::class.simpleName}" }
        PairOutcome.Failed(SenderError.Network)
    }

    private suspend fun startPaired(paired: PairedScreen, kind: ScreenKind, remember: Boolean): SenderResult {
        loaded.await()
        val existing = saved.firstOrNull { it.screenId == paired.screenId }
        var localId: String? = null
        var deviceId = newRandomId()
        if (remember && mutableCanRemember.value) {
            val entry = StoredScreen(
                localId = existing?.localId ?: newRandomId(),
                screenId = paired.screenId,
                name = paired.name,
                kind = kind,
                deviceId = existing?.deviceId ?: deviceId,
                loungeToken = paired.token.token,
                expiration = paired.token.expiration.toEpochMilliseconds(),
                lastUsed = clock.now().toEpochMilliseconds(),
            )
            if (persist(listOf(entry) + saved.filterNot { it.localId == entry.localId })) {
                localId = entry.localId
                deviceId = entry.deviceId
            }
        }
        return startSession(
            screen = ScreenInfo(localId?.let(::SavedScreenId), paired.name, kind),
            screenId = paired.screenId,
            identity = SenderIdentity(deviceId, senderName),
            token = paired.token,
            localId = localId,
        )
    }

    private suspend fun startSession(
        screen: ScreenInfo,
        screenId: String,
        identity: SenderIdentity,
        token: LoungeToken,
        localId: String?,
    ): SenderResult {
        val s = Session(screen, screenId, identity, token, localId)
        session = s
        publish()
        s.job = scope.launch { s.run() }
        val outcome = mutableState.first { session !== s || it !is SenderState.Connecting }
        return when {
            session !== s -> SenderResult.Failed(SenderError.NotConnected)
            outcome is SenderState.Lost -> SenderResult.Failed(
                if (outcome.reason == LostReason.Network) SenderError.Network else SenderError.Protocol,
            )
            else -> SenderResult.Ok
        }
    }

    private suspend fun endSession(terminate: Boolean) {
        val s = session ?: return
        session = null
        // The poll is cancelled first, so it is not re-opened after the terminate.
        s.job?.cancelAndJoin()
        s.volumeJob?.cancel()
        if (terminate && s.lost == null) withTimeoutOrNull(TERMINATE_TIMEOUT) { s.channel.terminate() }
        mutableState.value = SenderState.Idle
    }

    private fun idle(error: SenderError): SenderResult {
        if (session == null) mutableState.value = SenderState.Idle
        return SenderResult.Failed(error)
    }

    /** Writes [screens]; on failure nothing changes in memory and the caller stays session-only (§3.6). */
    private suspend fun persist(screens: List<StoredScreen>): Boolean = try {
        saved = store.save(screens)
        mutableSaved.value = saved.map { it.toSaved() }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Log.w(TAG) { "Saving TVs failed: ${e::class.simpleName}" }
        false
    }

    @Suppress("ReturnCount")
    private suspend fun sendSimple(s: Session, message: OutgoingMessage?): SenderResult {
        if (message == null) return SenderResult.Failed(SenderError.Protocol)
        if (!commandBucket.tryAcquire()) return SenderResult.Failed(SenderError.RateLimited)
        return result(s.channel.send(listOf(message)))
    }

    private suspend fun sendQueue(s: Session, queue: SenderQueue, start: Duration): SenderResult {
        val message = SenderCommandBuilder.setPlaylist(queue, start) ?: return SenderResult.Failed(SenderError.Protocol)
        return sendQueueMessage(s, queue, message)
    }

    @Suppress("ReturnCount")
    private suspend fun addToQueue(s: Session, command: SenderCommand.AddToQueue): SenderResult {
        val current = s.queue ?: return sendQueue(s, SenderQueue(listOf(command.videoId), 0, null), Duration.ZERO)
        if (current.videoIds.size >= SenderCommandBuilder.MAX_QUEUE) return SenderResult.Failed(SenderError.Protocol)
        val queue = current.copy(videoIds = current.videoIds + command.videoId)
        val message = SenderCommandBuilder.updatePlaylist(queue) ?: return SenderResult.Failed(SenderError.Protocol)
        return sendQueueMessage(s, queue, message)
    }

    private suspend fun sendQueueMessage(s: Session, queue: SenderQueue, message: OutgoingMessage): SenderResult {
        if (!queueBucket.tryAcquire() || !commandBucket.tryAcquire()) {
            return SenderResult.Failed(SenderError.RateLimited)
        }
        val ok = s.channel.send(listOf(message))
        if (ok && session === s) {
            s.queue = queue
            publish()
        }
        return result(ok)
    }

    /** Slider drags are coalesced: at most one `setVolume` per [VOLUME_INTERVAL], the last value always sent. */
    private fun setVolume(s: Session, command: SenderCommand.SetVolume): SenderResult {
        SenderCommandBuilder.setVolume(command.volume, command.muted)
            ?: return SenderResult.Failed(SenderError.Protocol)
        s.pendingVolume = command
        if (s.volumeJob == null) {
            s.volumeJob = scope.launch {
                delay(VOLUME_INTERVAL)
                val pending = s.pendingVolume
                s.pendingVolume = null
                s.volumeJob = null
                if (pending != null && session === s && commandBucket.tryAcquire()) {
                    SenderCommandBuilder.setVolume(pending.volume, pending.muted)?.let { s.channel.send(listOf(it)) }
                }
            }
        }
        return SenderResult.Ok
    }

    private fun result(ok: Boolean): SenderResult = if (ok) {
        SenderResult.Ok
    } else {
        SenderResult.Failed(
            SenderError.Network
        )
    }

    /**
     * §3.12: `Ended` or within the last 5 s → 0; clamped to `0..duration`;
     * unknown duration → the reported position.
     */
    private fun takeBackPosition(playback: TvPlayback): Duration {
        val duration = playback.duration ?: return playback.position
        val position = playback.position + elapsedWhilePlaying(playback)
        return when {
            playback.state == TvPlayState.Ended || position >= duration - END_MARGIN -> Duration.ZERO
            else -> position.coerceIn(Duration.ZERO, duration)
        }
    }

    private fun elapsedWhilePlaying(playback: TvPlayback): Duration =
        if (playback.state == TvPlayState.Playing) {
            (clock.now() - playback.positionAt).coerceAtLeast(Duration.ZERO)
        } else {
            Duration.ZERO
        }

    private fun publish() {
        val s = session ?: return
        mutableState.value = s.toState()
    }

    private suspend fun guarded(block: suspend () -> SenderResult): SenderResult =
        onLane { operations.withLock { block() } }

    private suspend fun <T> onLane(block: suspend () -> T): T = withContext(lane) { block() }

    // ---------------------------------------------------------------------------------------------------------------

    /** One connection to one TV. All fields are touched only on [lane]. */
    private inner class Session(
        val screen: ScreenInfo,
        val screenId: String,
        identity: SenderIdentity,
        var token: LoungeToken,
        val localId: String?,
    ) : SenderTokens {
        val channel = LoungeRemoteChannel(api, identity, this, random) { onEvent(it) }
        var job: Job? = null
        var bound = false
        var everBound = false
        var reconnecting: Int? = null
        var lost: LostReason? = null
        var approval = ApprovalState.WaitingForTv
        var screenOnline = true
        var playback: TvPlayback? = null
        var queue: SenderQueue? = null
        var pendingVolume: SenderCommand.SetVolume? = null
        var volumeJob: Job? = null
        val pendingBackground = mutableMapOf<BackgroundKind, SenderCommand>()
        val stateVersion = MutableStateFlow(0)
        private var approvalJob: Job? = null
        private var refreshed: LoungeToken? = null
        private var noScreenSince: Instant? = null
        private var availabilityOffline = false

        val isActive: Boolean
            get() = session === this && bound && lost == null && reconnecting == null &&
                approval == ApprovalState.Active && screenOnline

        val duration: Duration? get() = playback?.duration

        fun currentPosition(): Duration = playback?.let { it.position + elapsedWhilePlaying(it) } ?: Duration.ZERO

        suspend fun run(): Unit = coroutineScope {
            val monitor = launch { availabilityLoop() }
            channel.run()
            monitor.cancel()
        }

        override suspend fun current(): LoungeToken {
            val t = token
            if (t !== refreshed && t.expiration - clock.now() <= TOKEN_REFRESH_MARGIN) return refresh()
            return t
        }

        override suspend fun refresh(): LoungeToken {
            val fresh = api.loungeToken(screenId) ?: throw LinkRevokedException()
            token = fresh
            refreshed = fresh
            if (localId != null) {
                val updated = saved.map {
                    if (it.localId == localId) {
                        it.copy(loungeToken = fresh.token, expiration = fresh.expiration.toEpochMilliseconds())
                    } else {
                        it
                    }
                }
                persist(updated)
            }
            return fresh
        }

        private suspend fun onEvent(event: ChannelEvent) {
            if (session !== this) return
            when (event) {
                ChannelEvent.Bound -> onBound()
                is ChannelEvent.Reconnecting -> {
                    bound = false
                    reconnecting = event.attempt
                    approvalJob?.cancel()
                    Log.d(TAG) { "Reconnecting (attempt ${event.attempt})" }
                }
                is ChannelEvent.Message -> onMessage(event)
                is ChannelEvent.Lost -> {
                    lose(event.reason)
                    return
                }
            }
            publish()
        }

        private suspend fun onBound() {
            bound = true
            reconnecting = null
            approval = ApprovalState.WaitingForTv
            Log.d(TAG) { "Bound" }
            if (!everBound && localId != null) {
                everBound = true
                persist(
                    saved.map {
                        if (it.localId == localId) {
                            it.copy(
                                lastUsed = clock.now().toEpochMilliseconds()
                            )
                        } else {
                            it
                        }
                    }
                )
            }
            everBound = true
            channel.send(listOf(SenderCommandBuilder.getNowPlaying(), SenderCommandBuilder.getVolume()))
            approvalJob?.cancel()
            val boundAt = clock.now()
            approvalJob = scope.launch {
                // §3.3: no state for 60 s → NoResponse; at most one more getNowPlaying per 15 s while waiting.
                while (approval != ApprovalState.Active && session === this@Session) {
                    delay(APPROVAL_POLL)
                    if (approval == ApprovalState.Active || session !== this@Session || !bound) break
                    if (clock.now() - boundAt >= APPROVAL_TIMEOUT && approval == ApprovalState.WaitingForTv) {
                        approval = ApprovalState.NoResponse
                        publish()
                    }
                    channel.send(listOf(SenderCommandBuilder.getNowPlaying()))
                }
            }
        }

        private fun onMessage(event: ChannelEvent.Message) {
            when (val inbound = SenderStateReducer.reduce(event.message, playback, clock.now())) {
                is SenderInbound.Playback -> {
                    playback = inbound.playback
                    if (inbound.isState) {
                        if (approval != ApprovalState.Active) Log.d(TAG) { "TV state received" }
                        approval = ApprovalState.Active
                        approvalJob?.cancel()
                        followQueue(inbound.playback)
                        stateVersion.value++
                    }
                }
                is SenderInbound.ScreenPresence -> {
                    screenOnline = inbound.online
                    if (!inbound.online && noScreenSince == null) noScreenSince = clock.now()
                }
                is SenderInbound.Ignored -> {
                    ignoredMessages++
                    val name = inbound.name.takeIf { MessageName.matches(it) } ?: "?"
                    Log.d(TAG) { "Ignored message $name" }
                }
            }
        }

        private fun followQueue(playback: TvPlayback) {
            val current = queue ?: return
            val index = playback.videoId?.let { current.videoIds.indexOf(it) } ?: -1
            if (index >= 0 && index != current.currentIndex) queue = current.copy(currentIndex = index)
        }

        /**
         * §3.3: `get_screen_availability` every 30 s while reconnecting or while the Lounge says the screen is gone.
         * No screen seen for [OFFLINE_LIMIT] continuously (the Lounge's messages, `screenOnline = false`, or an
         * `offline` availability) → Lost. After a Deny the real Lounge removes the screen from the lounge but keeps
         * answering `online` for the rotated screen ID (PR-S1 recording), so either signal alone counts.
         */
        private suspend fun availabilityLoop() {
            while (true) {
                delay(AVAILABILITY_INTERVAL)
                if (lost != null) return
                if (reconnecting != null || !screenOnline) {
                    when (queryAvailability()) {
                        true -> availabilityOffline = false
                        false -> availabilityOffline = true
                        null -> Unit
                    }
                } else {
                    availabilityOffline = false
                }
                val noScreen = !screenOnline || availabilityOffline
                if (!noScreen) {
                    noScreenSince = null
                    continue
                }
                val since = noScreenSince ?: clock.now().also { noScreenSince = it }
                if (clock.now() - since >= OFFLINE_LIMIT) {
                    lose(LostReason.ScreenOffline)
                    job?.cancel()
                    return
                }
            }
        }

        private suspend fun queryAvailability(): Boolean? = try {
            api.isScreenOnline(token)
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.d(TAG) { "Availability failed: ${e::class.simpleName}" }
            null
        }

        private fun lose(reason: LostReason) {
            if (session !== this || lost != null) return
            lost = reason
            bound = false
            approvalJob?.cancel()
            Log.d(TAG) { "Lost: $reason" }
            publish()
        }

        fun toState(): SenderState = when {
            lost != null -> SenderState.Lost(screen, checkNotNull(lost))
            reconnecting != null -> SenderState.Reconnecting(screen, checkNotNull(reconnecting))
            !bound -> SenderState.Connecting(screen)
            else -> SenderState.Connected(screen, approval, screenOnline, playback, queue)
        }
    }

    public companion object {
        /** The fixed, non-localized sender name the TV prompt shows (§3.3, §8 Q3). */
        public const val ANDROID_SENDER_NAME: String = "Telvy (Android)"

        internal val CODE_WINDOWS: List<Pair<Int, Duration>> = listOf(1 to 3.seconds, 10 to 10.minutes)
        internal const val COMMAND_BURST: Int = 10
        internal val COMMAND_REFILL: Duration = 200.milliseconds
        internal const val QUEUE_BURST: Int = 3
        internal val QUEUE_REFILL: Duration = 1.seconds
        internal val VOLUME_INTERVAL: Duration = 250.milliseconds
        internal val APPROVAL_TIMEOUT: Duration = 60.seconds
        internal val APPROVAL_POLL: Duration = 15.seconds
        internal val AVAILABILITY_INTERVAL: Duration = 30.seconds
        internal val OFFLINE_LIMIT: Duration = 10.minutes
        internal val TOKEN_REFRESH_MARGIN: Duration = 1.hours
        internal val DIAL_POLL_INTERVAL: Duration = 1.seconds
        internal val DIAL_PAIRING_TIMEOUT: Duration = 15.seconds
        internal val TAKE_BACK_WAIT: Duration = 2.seconds
        internal val BACKGROUND_RECONNECT_WAIT: Duration = 10.seconds
        private val TERMINATE_TIMEOUT = 3.seconds
        private val END_MARGIN = 5.seconds
        private const val ID_BYTES = 16
        private const val TAG = "RemoteSender"
        private val MessageName = Regex("[A-Za-z]{1,40}")
        private val Base64Url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

        /** 128 random bits (CSPRNG), base64url, 22 chars: passes the receiver's V8. */
        internal fun newRandomId(): String = Base64Url.encode(Crypto.randomBytes(ID_BYTES))

        /** A UUID v4 from a CSPRNG; a fresh one per DIAL attempt, never stored (§3.3 path D). */
        @Suppress("MagicNumber")
        internal fun pairingCode(): String {
            val b = Crypto.randomBytes(ID_BYTES)
            b[6] = ((b[6].toInt() and 0x0f) or 0x40).toByte()
            b[8] = ((b[8].toInt() and 0x3f) or 0x80).toByte()
            val hex = b.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
                "${hex.substring(16, 20)}-${hex.substring(20)}"
        }
    }
}

/** "Latest command per kind" for background commands (§3.13): play/pause is one kind, seeks another. */
internal enum class BackgroundKind {
    PlayPause, Seek, Other;

    companion object {
        fun of(command: SenderCommand): BackgroundKind = when (command) {
            SenderCommand.Play, SenderCommand.Pause -> PlayPause
            is SenderCommand.SeekBy, is SenderCommand.SeekTo -> Seek
            else -> Other
        }
    }
}

private fun PairedScreen.withName(fallback: String): PairedScreen =
    if (name.isEmpty()) PairedScreen(screenId, token, fallback) else this
