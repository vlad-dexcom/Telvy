package tv.telvy.feature.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.model.Account
import tv.telvy.core.model.VideoId
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.PlaybackHistory
import tv.telvy.data.youtube.api.PlaybackRecording
import tv.telvy.data.youtube.api.PlaybackSubject
import tv.telvy.data.youtube.api.WatchSession
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * [PlaybackHistory] of the active identity (library §3.4): local `watch_history` rows for every identity, keyed by
 * [HistoryOwner], and the account's YouTube history through [WatchSession] when signed in. Both writes are gated by
 * [AppSettings.RecordWatchHistory]. All work runs on [scope] (the app scope). Each recording that wrote a local row
 * ends with [HistoryChanges.recordingFinished] (continue-watching §3.4).
 */
@Suppress("LongParameterList") // Signature fixed by the spec (library §3.4).
public class DefaultPlaybackHistory(
    private val youtube: AuthenticatedYouTube,
    private val auth: AuthRepository,
    private val local: LocalWatchHistory,
    private val settings: Settings,
    private val clock: Clock,
    private val scope: CoroutineScope,
    private val changes: HistoryChanges = HistoryChanges(),
) : PlaybackHistory {
    /**
     * Serializes local writes with the purge: a write re-checks its identity under the lock, so a row of an account
     * that was just signed out is never written after that account's purge.
     */
    private val writeLock = Mutex()

    init {
        // Step 2: purge signed-out accounts' rows, only once the account state is really loaded.
        // The flows are only a trigger: combine collects each upstream separately, so on a multi-threaded scope it can
        // pair Loaded with a stale empty account list. The current values are read under the lock instead, load state
        // first: AuthRepository publishes the accounts before Loaded, so seeing Loaded guarantees the real accounts.
        scope.launch {
            combine(auth.loadState, auth.accounts) { _, _ -> }.collect {
                quietly("purge") { writeLock.withLock { purgeSignedOutAccounts() } }
            }
        }
    }

    private suspend fun purgeSignedOutAccounts() {
        if (auth.loadState.value != AuthLoadState.Loaded) return
        local.retainAccounts(auth.accounts.value.map { HistoryOwner.account(it.account.id) }.toSet())
    }

    override suspend fun resumePosition(video: VideoId, duration: Duration?): Duration? {
        val total = duration?.takeIf { it.isPositive() } ?: return null
        return withTimeoutOrNull(PlaybackHistory.ResumeLookupTimeout) {
            quietly("resume") { lookup(video, total) }
        }
    }

    override fun startRecording(subject: PlaybackSubject): PlaybackRecording =
        if (subject.isLive) PlaybackRecording.None else Recording(subject).also { it.start() }

    override fun toString(): String = "DefaultPlaybackHistory"

    /** Step 1: never read the identity while the account state is loading. */
    private suspend fun identity(): Account? {
        auth.loadState.first { it != AuthLoadState.Loading }
        return auth.activeAccount.value
    }

    /**
     * A completed local row, or one at [MinResume] or later, decides alone; otherwise (no row, or a row of a playback
     * stopped right at its start) the signed-in account's progress (step 3).
     */
    private suspend fun lookup(video: VideoId, total: Duration): Duration? {
        val account = identity()
        val row = local.get(owner(account), video)?.takeIf { it.isCompleted || it.position >= MinResume }
        return when {
            row != null -> row.position.takeUnless { row.isCompleted }?.inResumeWindow(total)
            account != null -> accountResume(video, total)
            else -> null
        }
    }

    private suspend fun accountResume(video: VideoId, total: Duration): Duration? =
        when (val state = youtube.videoState(video)) {
            is AppResult.Failure -> {
                Log.d(TAG) { "Account resume lookup failed: ${state.error::class.simpleName}" }
                null
            }
            is AppResult.Success -> {
                val progress = state.value.progress?.takeIf { it.fraction < COMPLETED_FRACTION }
                progress?.let { (it.position ?: (total * it.fraction.toDouble())).inResumeWindow(total) }
            }
        }

    private fun Duration.inResumeWindow(total: Duration): Duration? =
        takeIf { it >= MinResume && it <= total - CompletedMargin }

    private sealed interface Op {
        data class Progress(val position: Duration, val isPlaying: Boolean) : Op

        data class Seek(val from: Duration, val to: Duration) : Op

        data class Finish(val position: Duration) : Op
    }

    /** The playback position after [this] call. */
    private val Op.position: Duration
        get() = when (this) {
            is Op.Progress -> position
            is Op.Seek -> to
            is Op.Finish -> position
        }

    /** One playback. Calls are queued in order and consumed on [scope]; the identity is snapshotted first. */
    @OptIn(ExperimentalAtomicApi::class)
    private inner class Recording(private val subject: PlaybackSubject) : PlaybackRecording {
        private val ops = Channel<Op>(Channel.UNLIMITED)
        private val finished = AtomicBoolean(false)
        private val total = subject.duration?.takeIf { it.isPositive() }

        private var account: Account? = null
        private var session: WatchSession? = null
        private var stopped = false
        private var position = Duration.ZERO
        private var playing = false
        private var playedSinceWrite = Duration.ZERO
        private var wrote = false

        fun start() {
            scope.launch { run() }
        }

        override fun onProgress(position: Duration, isPlaying: Boolean) {
            if (!finished.load()) ops.trySend(Op.Progress(position, isPlaying))
        }

        override fun onSeek(from: Duration, to: Duration) {
            if (!finished.load()) ops.trySend(Op.Seek(from, to))
        }

        override fun finish(position: Duration) {
            if (!finished.compareAndSet(expectedValue = false, newValue = true)) return
            ops.trySend(Op.Finish(position))
            ops.close()
        }

        private suspend fun run() {
            // Settings are read asynchronously; when recording is off the queued calls are simply dropped.
            if (quietly("settings") { settings.get(AppSettings.RecordWatchHistory) } != true) {
                ops.cancel()
                return
            }
            account = identity()
            session = account?.let { startSession() }
            // The first row is written at once (History shows the video immediately), at the first queued position.
            // A queued seek or finish writes its own row.
            val first = ops.tryReceive().getOrNull()
            position = first?.position ?: Duration.ZERO
            if (first == null || first is Op.Progress) write()
            first?.let { handle(it) }
            for (op in ops) handle(op)
            // continue-watching §3.4: after the last local write and the account's final report.
            if (wrote) changes.emitFinished(RecordingFinished(owner(account), subject.video))
        }

        private suspend fun startSession(): WatchSession? =
            when (val result = quietly("watch session") { youtube.startWatchSession(subject.video) }) {
                is AppResult.Success -> result.value
                is AppResult.Failure -> {
                    val reason = (result.error as? AppError.Unavailable)?.let { " (${it.reason})" }.orEmpty()
                    Log.w(TAG) { "Watch session failed: ${result.error::class.simpleName}$reason" }
                    null
                }
                null -> null
            }

        /** Never attribute progress to an identity that did not start the playback. */
        private fun identityChanged(): Boolean {
            val id = account?.id
            val signedOut = id != null && auth.accounts.value.none { it.account.id == id }
            if (signedOut || auth.activeAccount.value?.id != id) stopped = true
            return stopped
        }

        private suspend fun handle(op: Op) {
            if (identityChanged()) return
            when (op) {
                is Op.Progress -> {
                    if (playing) playedSinceWrite += (op.position - position).coerceAtLeast(Duration.ZERO)
                    val paused = playing && !op.isPlaying
                    position = op.position
                    playing = op.isPlaying
                    if (paused || playedSinceWrite >= LocalWriteInterval) write()
                    session?.report("progress") { onProgress(op.position, op.isPlaying) }
                }
                is Op.Seek -> {
                    position = op.to
                    write()
                    session?.report("seek") { onSeek(op.from, op.to) }
                }
                is Op.Finish -> {
                    position = op.position
                    write()
                    session?.report("finish") { finish(op.position) }
                }
            }
        }

        private suspend fun write() {
            playedSinceWrite = Duration.ZERO
            val stored = if (total != null && isCompleted(position, total)) total else position
            val entry = LocalWatchEntry(subject.video, subject.title, subject.channel, stored, total, clock.now())
            quietly("local write") {
                writeLock.withLock {
                    if (!identityChanged()) {
                        local.put(owner(account), entry)
                        wrote = true
                    }
                }
            }
        }

        private suspend fun WatchSession.report(what: String, call: suspend WatchSession.() -> AppResult<Unit>) {
            val result = quietly(what) { call() }
            if (result is AppResult.Failure) Log.w(TAG) { "Watch $what failed: ${result.error::class.simpleName}" }
        }
    }

    public companion object {
        /** Local rows are written after at most this much playing time. */
        public val LocalWriteInterval: Duration = 10.seconds

        /** Positions before this start at 0. */
        public val MinResume: Duration = 10.seconds

        /** Positions within this margin of the end count as completed. */
        public val CompletedMargin: Duration = 20.seconds

        public const val COMPLETED_FRACTION: Float = 0.95f

        private const val TAG = "PlaybackHistory"

        internal fun isCompleted(position: Duration, total: Duration): Boolean =
            position >= total - CompletedMargin || position >= total * COMPLETED_FRACTION.toDouble()
    }
}

private fun owner(account: Account?): HistoryOwner =
    account?.let { HistoryOwner.account(it.id) } ?: HistoryOwner.Guest

/** Runs [block]; any exception except cancellation is logged by type only and gives null (methods never throw). */
@Suppress("TooGenericExceptionCaught")
private suspend fun <T> quietly(what: String, block: suspend () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Log.w("PlaybackHistory") { "$what failed: ${e::class.simpleName}" }
    null
}
