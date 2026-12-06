package tv.telvy.data.remote.api.sender

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import kotlin.jvm.JvmInline
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * Telvy as a YouTube Lounge remote (remote-sender spec §3.1). Process-wide singleton on phones.
 * Never throws to callers. All network work is off the main thread.
 */
public interface RemoteSender {
    public val state: StateFlow<SenderState>

    /** Remembered TVs, most recently used first, at most [MAX_SAVED_SCREENS]. Read from SecureStorage. */
    public val savedScreens: StateFlow<List<SavedScreen>>

    /** False when SecureStorage is unavailable: every connection is session-only (§3.6). */
    public val canRemember: StateFlow<Boolean>

    /** Runs SSDP/DIAL discovery while collected (§3.4); completes when the collector cancels. */
    public fun discover(): Flow<DiscoveryState>

    /** Pairs with a discovered TV through DIAL (§3.3 path D) and connects. [remember] false: session-only. */
    public suspend fun connect(screen: DiscoveredScreen, remember: Boolean = true): SenderResult

    /** Pairs with the 12-digit code shown on the TV (§3.3 path C) and connects. [remember] false: session-only. */
    public suspend fun connectWithCode(code: String, remember: Boolean = true): SenderResult

    /** Reconnects to a remembered TV with its stored screen ID (§3.3 path R). */
    public suspend fun connect(screen: SavedScreenId): SenderResult

    /** Ends the bind session (`TYPE=terminate`); the TV stays remembered. */
    public suspend fun disconnect()

    /** Deletes the TV's screen ID, token and this phone's per-screen device ID from SecureStorage (§3.6). */
    public suspend fun forget(screen: SavedScreenId): SenderResult

    /** Typed commands only; each maps to one allow-listed Lounge command (§3.5). No-op unless Connected. */
    public suspend fun send(command: SenderCommand): SenderResult

    /**
     * A command from the notification or the lock screen (§3.13, PR-S3): like [send], but when the channel is not
     * bound (Doze cut the poll, a failed POST) it reconnects at once and sends the command once `Active` again,
     * waiting at most 10 s. Only the latest command per kind (play/pause, seek) is kept; a failed reconnect drops it.
     */
    public suspend fun sendFromBackground(command: SenderCommand): SenderResult = send(command)

    /**
     * "Watch on phone" (§3.12): refreshes the TV state, computes the position, sends `stopVideo` or `pause` per
     * [tvAfter], and returns what the phone should open. Never navigates by itself.
     */
    public suspend fun takeBack(tvAfter: TvAfterTakeBack): TakeBackResult

    public companion object {
        public const val MAX_SAVED_SCREENS: Int = 8
    }
}

/** Whether the sender's bind session may run: a Telvy activity is started or the sender service runs (§3.3). */
public interface SenderKeepAlive {
    public val active: StateFlow<Boolean>
}

public sealed interface SenderState {
    public data object Idle : SenderState

    public data class Unavailable(val reason: SenderUnavailableReason) : SenderState

    public data class Connecting(val screen: ScreenInfo) : SenderState

    /**
     * Bound to the TV's lounge. [approval] is inferred (§3.3 "Approval state"): the Lounge never tells a remote
     * whether the screen approved it; a blocked Telvy TV simply sends no playback state.
     */
    public data class Connected(
        val screen: ScreenInfo,
        val approval: ApprovalState,
        val screenOnline: Boolean,
        val playback: TvPlayback?,
        val queue: SenderQueue?,
    ) : SenderState

    /** Connection lost; retrying with backoff (§3.3 "Reconnect"). */
    public data class Reconnecting(val screen: ScreenInfo, val attempt: Int) : SenderState

    /** Gave up: the TV is offline, rotated its identity (Deny/Reset pairing) or forgot the phone (§3.3). */
    public data class Lost(val screen: ScreenInfo, val reason: LostReason) : SenderState
}

public enum class SenderUnavailableReason { NotASender, SecureStorageUnavailable }

public enum class ApprovalState { WaitingForTv, Active, NoResponse }

public enum class LostReason { ScreenOffline, LinkRevoked, Network, Protocol }

public data class ScreenInfo(
    /** Null while not remembered (session-only, §3.6). */
    val id: SavedScreenId?,
    /** Sanitized (remote-control V9); untrusted, shown as plain text only. */
    val name: String,
    val kind: ScreenKind,
) {
    override fun toString(): String = "ScreenInfo(kind=$kind)"
}

/** Local handle of a remembered TV (random, not the Lounge screen ID). */
@JvmInline
public value class SavedScreenId(public val value: String) {
    override fun toString(): String = "SavedScreenId(***)"
}

public enum class ScreenKind { Telvy, YouTube, Unknown }

public data class SavedScreen(val id: SavedScreenId, val name: String, val kind: ScreenKind, val lastUsed: Instant) {
    override fun toString(): String = "SavedScreen(kind=$kind)"
}

public sealed interface DiscoveryState {
    public data object Searching : DiscoveryState

    public data class Found(val screens: List<DiscoveredScreen>, val searching: Boolean) : DiscoveryState

    public data class Unavailable(val reason: DiscoveryUnavailableReason) : DiscoveryState
}

public enum class DiscoveryUnavailableReason { NoLanInterface, PermissionDenied, Error }

/**
 * One DIAL device that offers the YouTube app. Holds only display data and an opaque, random [handle] that the
 * discovery that found it resolves to its validated LAN address; never a screen ID, token or address (§3.1, §3.4).
 */
public class DiscoveredScreen(
    /** Sanitized friendlyName (V9); untrusted, plain text only. */
    public val name: String,
    /** From the untrusted device description; used only for an icon. */
    public val kind: ScreenKind,
    public val handle: String,
) {
    override fun toString(): String = "DiscoveredScreen(kind=$kind)"
}

public data class TvPlayback(
    /** `VideoId.parseOrNull` of the TV's report; null = idle. */
    val videoId: VideoId?,
    val state: TvPlayState,
    val position: Duration,
    /** Phone clock when [position] was reported (for the moving progress bar). */
    val positionAt: Instant,
    val duration: Duration?,
    /** 0..100. */
    val volume: Int?,
    val muted: Boolean?,
    val hasPrevious: Boolean,
    val hasNext: Boolean,
)

public enum class TvPlayState { Unstarted, Playing, Paused, Buffering, Ended, Idle }

/** The queue this phone last sent (the TV never sends the video list back, §3.5). */
public data class SenderQueue(val videoIds: List<VideoId>, val currentIndex: Int, val playlistId: PlaylistId?)

public sealed interface SenderCommand {
    /** `setPlaylist`. [videoIds] 1..200, valid IDs; [start] 0..24 h. */
    public data class PlayQueue(
        val videoIds: List<VideoId>,
        val currentIndex: Int,
        val playlistId: PlaylistId?,
        val start: Duration,
    ) : SenderCommand

    /** `updatePlaylist` with the phone's queue plus [videoId] at the end (rejected when the queue is full). */
    public data class AddToQueue(val videoId: VideoId) : SenderCommand

    public data object Play : SenderCommand

    public data object Pause : SenderCommand

    public data class SeekTo(val position: Duration) : SenderCommand

    /** Relative seek, computed from the last reported position (§3.5). */
    public data class SeekBy(val delta: Duration) : SenderCommand

    public data class SetVolume(val volume: Int, val muted: Boolean?) : SenderCommand

    public data object Next : SenderCommand

    public data object Previous : SenderCommand

    public data object Stop : SenderCommand
}

public enum class TvAfterTakeBack { Stop, LeavePaused }

public sealed interface TakeBackResult {
    /** Open `PlayerRoute(videoId, playlistId, start)` on the phone. [tvUpdated] false: the TV command failed. */
    public data class Open(
        val videoId: VideoId,
        val playlistId: PlaylistId?,
        val start: Duration,
        val tvUpdated: Boolean,
    ) : TakeBackResult

    /** Nothing playing on the TV, not Active, … */
    public data class Failed(val error: SenderError) : TakeBackResult
}

public sealed interface SenderResult {
    public data object Ok : SenderResult

    public data class Failed(val error: SenderError) : SenderResult
}

public enum class SenderError {
    InvalidCode,
    CodeNotFound,
    NotConnected,
    Network,
    RateLimited,
    SecureStorageUnavailable,
    Protocol,
    TooManyScreens,
    NothingPlaying,
}
