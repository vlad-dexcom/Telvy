# Spec: remote-sender

Task `remote-sender` (user request, 2026-12-02): "а можем добавить через наше Android приложение тоже?". In
English: can we also control Telvy on the TV from our own Android app? Today Telvy on Android TV and Desktop can be
controlled from the official YouTube mobile app through the YouTube Lounge, "Link with TV code" and DIAL
([remote-control](remote-control.md), PR-R1/PR-R2, #54). This task makes **Telvy on an Android phone a sender**
(a remote) for Telvy on the TV, and for any other YouTube screen.
It builds on remote-control (Lounge client, framing, validation, rate limiter, LAN socket rules), and uses
`player-api` ([spec](player-api.md)), `features-public` ([spec](features-public.md), Video screen and player),
`player-overlay-restyle` ([spec](player-overlay-restyle.md) §3.3.2, phone controls), `video-card-menu`
([spec](video-card-menu.md), item menu), `screens-restyle` ([spec](screens-restyle.md), dialogs, sheets, notices),
`navigation-restyle` ([spec](navigation-restyle.md), phone bottom bar), `auth` ([spec](auth.md), only as a
boundary) and `core-modules` ([spec](core-modules.md), `SecureStorage`, `Redactor`).
Status: **accepted**. The user decided every open question of the spec PR (2026-12-02); the answers are in §8 (all
closed) and §7. Two answers differ from the first draft's recommendations and are specified here: background control
with a media notification and lock-screen controls (§3.13, PR-S3), and "Watch on phone" (§3.12, PR-S2). The implementation PRs must reference the `AC-Sn` IDs below in test names or KDoc
(for example `senderAcS12NoCttSent`) and in their descriptions.

## 0. What exists today

- **Receiver only.** Telvy is a Lounge *screen* on Android TV and Desktop (remote-control §7 decision 1). Phones and
  tablets are not receivers: `remoteModule` is not loaded there (`isRemoteControlReceiver()` = `isTelevision()`),
  and remote-control §2 lists "Telvy acting as a sender" as out of scope.
- **The TV side already accepts any Lounge remote.** The TV registers a `screen_id`, shows a 12-digit link code
  (`get_pairing_code`), answers DIAL `POST /apps/YouTube` with a `pairingCode` (`register_pairing_code`), and gates
  every new remote with the pairing prompt (remote-control §3.4 P1–P11, Deny focused by default, 1 s input guard,
  Deny rotates the screen identity). It executes only the allow-list of remote-control §3.3.
- **A scripted sender already worked against Telvy.** PR-R2 linked an unauthenticated scripted sender
  (`device=REMOTE_CONTROL`, `app=youtube-desktop`) with a link code through `pairing/get_screen` and recorded the
  screen side (`fixtures/lounge/relayed-by-sender.txt`, remote-control §7 decision 16). It confirmed that a sender
  needs no Google account and that a sender sees every lounge member's `id` and `name` in `loungeStatus`.
- **Reusable code in `:data:remote`** (internal today): `LoungeFraming` (chunk parser with the AC-10 limits),
  `Validation` (V1, V2–V9), `RateLimiter` (token buckets), `createLoungeHttpClient` (HTTPS-only + `www.youtube.com`
  host guard, no `GoogleAuth`, logging off), `LanInterfaces` (private-IPv4 interface selection) and `LanSockets`
  (the only file allowed to create sockets, detekt `LanSocketApi`).

## 1. Goal

On an Android phone (or tablet), the user can:

1. **Connect to a TV**: pick a Telvy/YouTube TV found on the same Wi-Fi, or type the 12-digit code that Telvy shows
   under Settings → Remote control → "Link with TV code". On a Telvy TV, "Allow control from phone" must be turned on
   first (it stays off by default, remote-control §3.11). The TV shows its pairing prompt; once the user allows the
   phone on the TV, the phone is a remote.
2. **Send a video to the TV**: from the phone player ("Play on TV", optionally from the current position), the Video
   screen and video card menus ("Play on TV", "Add to TV queue").
3. **Control playback** on a remote screen: now playing, play/pause, seek, ±10 s, volume, next/previous, the queue
   the phone sent, disconnect. A mini-controller stays visible on top-level screens while connected.
4. **Take the video back**: "Watch on phone" continues the TV's video on the phone from the same position, then stops
   the TV or leaves it paused (the user chooses each time, §3.12).
5. **Control from the background**: while connected, a media-style notification and the lock screen offer play/pause,
   ±10 s and Disconnect (§3.13).
6. **Come back later**: the TV is remembered; the next time the phone connects silently (if the TV's pairing policy
   allows a silent rejoin, remote-control §3.4 P3). Several TVs can be remembered; one is active at a time.

It works **signed out** on both sides. Telvy never sends the phone's account, cookies or credential-transfer tokens
to the Lounge or the TV; the TV plays with its own active account (or guest).

### 1.1 Transport options

| | (A) Telvy phone as a Lounge remote | (B) Custom direct LAN protocol between Telvy apps | (C) Google Cast sender (CASTV2 / Cast SDK) |
|---|---|---|---|
| How | Pair by the TV's 12-digit code (`pairing/get_screen`) or by DIAL discovery on the same Wi-Fi (SSDP `M-SEARCH`, `POST /apps/YouTube pairingCode=<random>`, then `get_screen`); bind to `bc/bind` as `device=REMOTE_CONTROL`; send `setPlaylist`, `play`, `pause`, `seekTo`, `setVolume`, …; receive `nowPlaying`, `onStateChange`, … | mDNS/DNS-SD advertisement, a TLS listener on the TV, a pairing ceremony (PIN/QR), a Telvy-specific command protocol | Cast SDK sender on the phone, a registered Cast receiver app on the TV |
| TV-side work | **None.** The receiver, its approval prompt and every check of remote-control §3–§5 are reused unchanged | New listener, TLS key management, pairing UI, a second command parser, a second set of rate limits | A Cast receiver (Telvy TV is not a Cast device; Desktop cannot be one), Google Cast developer registration |
| Works with | Telvy TV/Desktop **and** official YouTube TV screens (smart TVs, Chromecast with Google TV's YouTube app) | Telvy only | Cast devices only |
| Off-LAN | Code pairing works across networks (the Lounge relays); discovery is LAN only | LAN only | LAN only |
| Attack surface | Outbound HTTPS to `www.youtube.com/api/lounge` + a short-lived, outbound-only DIAL discovery client on the phone | A **new inbound** TLS service on the TV, new crypto and pairing code to review | Proprietary SDK (Play Services), closed protocol, new dependency tree |
| Dependencies | None new (Ktor, `java.net`, existing code) | Possibly an mDNS library; TLS certificates | `play-services-cast-framework` (not in the `foss` flavor) |
| Risks | Undocumented Google API (same accepted risk as the receiver, remote-control §5.2) | Our own protocol bugs; two remote-control systems to keep in sync | ToS/registration, FOSS build excluded, no Desktop |

**Recommendation: (A).** The TV-side security model was designed, reviewed and implemented for exactly this case: an
untrusted Lounge remote. Making Telvy-phone just another Lounge remote means it gets no privilege the official
YouTube app does not have, the TV prompt stays the only way in, and nothing new listens on the TV. (B) and (C) add
attack surface or proprietary dependencies for no user-visible gain.

## 2. Out of scope

- **Desktop as a sender** (§7 decision 2 recommendation: later). The data layer is `commonMain`/`jvmCommonMain` so a
  later Desktop UI is cheap; this task ships the UI on Android phones and tablets only.
- **Android TV as a sender** (a TV controlling another TV). Receivers keep `remoteModule` only.
- **Google Cast / Chromecast (CASTV2)** sending, DLNA/UPnP AV, AirPlay, Miracast, screen mirroring.
- **Background work without a connection**: the foreground service of §3.13 runs only while connected to a TV; no
  discovery, pairing or reconnect-from-scratch in the background, no wake lock, no Wi-Fi lock, no boot receiver, no
  media-button receiver, no `MediaSessionService`/`MediaBrowserService` (nothing exported).
- **Notification/lock-screen extras** beyond §3.13: no next/previous, queue, volume (no remote-volume `DeviceInfo`),
  seek bar scrubbing, "Watch on phone" or pairing actions there; no Android Auto, Wear or Assistant controllers.
- **Using the phone user's account on the TV**: no `ctt`, no `Authorization`, no cookies, no account name, avatar or
  history is ever sent (§3.5). Private/unlisted videos that only the phone account can see fail on the TV with its
  normal player error (the phone shows "The TV could not play this video" when the TV reports `Ended`/`Unstarted`
  without progress, §3.8).
- **Commands outside the TV allow-list** (remote-control §3.3): no D-pad, voice, subtitle/audio track, quality, speed,
  autoplay mode, captions style, live chat, account or settings commands, even toward official YouTube screens.
- **Automatic hand-over** (moving playback without a user action, e.g. when the phone leaves the Wi-Fi), and taking
  over the TV's whole queue: "Watch on phone" moves one video (with the phone's own playlist context, §3.12).
- **Changes to the receiver** (remote-control §3), except the documentation amendments listed in §6.2.
- **Recording or using the official YouTube app's traffic** beyond what remote-control §4.8 already plans.
- IPv6 discovery (same as remote-control §7 decision 6), Wake-on-LAN, waking a TV that is off or in the background.

## 3. Public interfaces

Signatures are normative for names and semantics. Minor shape changes (extra default parameters, helpers, private
names) are allowed if this spec is updated in the same PR. All code uses `explicitApi()`, the existing conventions
(`telvy.kmp.library`, `telvy.compose`), strings from `:core:resources` (en + ru, prefix `remote_sender_*`), the
designsystem FocusSystem, and the feature dependency rules (`verifyFeatureDependencies`).

| Module | Change |
|---|---|
| `:data:remote-api` | New package `tv.telvy.data.remote.api.sender`: `RemoteSender` and models (§3.1) |
| `:data:remote` | New package `tv.telvy.data.remote.sender` (`commonMain` Lounge remote client, store, command builder; `jvmCommonMain` DIAL discovery client) reusing the existing internals (§3.2–§3.6) |
| `:data:remote-testing` | `FakeLoungeServer` gains a remote-side mode; `FakeRemoteSender`; `FakeDialScreen` for `LanTestHarness` (§3.10) |
| `:feature:remote` | New package `tv.telvy.feature.remote.sender`: Connect screen, remote screen, mini-controller, cast button, "Linked TVs" settings content (§3.7) |
| `:core:navigation` | `RemoteSenderConnectRoute`, `RemoteSenderControlRoute` (additive) |
| `:feature:player-ui`, `:feature:video`, `:feature:home`, `:feature:search`, `:feature:playlist`, `:feature:library` | Optional cast slots / item-menu entries (§3.8); no dependency on the sender API |
| `:app:shared`, `:app:android` | `remoteSenderModule` (phones only), wiring, routes, mini-controller placement (§3.9) |
| `:feature:settings` | Optional "Linked TVs" section slot, phones only (§3.11) |
| `:app:shared` (`androidMain`), `:app:android` manifest | `RemoteSenderService` (foreground service `connectedDevice`, non-exported), `RemoteTvSession` (Media3 `MediaSession` around a remote-state player), notification (§3.13, PR-S3) |

### 3.1 `:data:remote-api` — sender surface (package `tv.telvy.data.remote.api.sender`)

```kotlin
/** Process-wide singleton on phones. Never throws to callers. All network work is off the main thread. */
public interface RemoteSender {
    public val state: StateFlow<SenderState>

    /** Remembered TVs, most recently used first, at most [MAX_SAVED_SCREENS]. Read from SecureStorage. */
    public val savedScreens: StateFlow<List<SavedScreen>>

    /** False when SecureStorage is unavailable: every connection is session-only (§3.6). */
    public val canRemember: StateFlow<Boolean>

    /** Runs SSDP/DIAL discovery while collected (§3.4); completes when the collector cancels. */
    public fun discover(): Flow<DiscoveryState>

    /** Pairs with a discovered TV through DIAL (§3.3 path D) and connects. */
    public suspend fun connect(screen: DiscoveredScreen, remember: Boolean = true): SenderResult

    /** Pairs with the 12-digit code shown on the TV (§3.3 path C) and connects. */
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
     * PR-S3 (§3.13 "Network while the screen is off"): a notification/lock-screen command. Like [send]; when the
     * channel is not bound (or the POST fails on a stale one) it rebinds at once and sends once `Active` again,
     * within 10 s; latest command per kind; dropped on failure. Bound but not `Active` → `Failed(NotConnected)`.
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
    val id: SavedScreenId?,          // null while not remembered (session-only, §3.6)
    /** Sanitized (remote-control V9); untrusted, shown as plain text only. */
    val name: String,
    val kind: ScreenKind,
) { override fun toString(): String = "ScreenInfo(kind=$kind)" }

/** Local handle of a remembered TV (random, not the Lounge screen ID). */
@JvmInline public value class SavedScreenId(public val value: String) { override fun toString(): String = "SavedScreenId(***)" }
public enum class ScreenKind { Telvy, YouTube, Unknown }

public data class SavedScreen(val id: SavedScreenId, val name: String, val kind: ScreenKind, val lastUsed: Instant)

public sealed interface DiscoveryState {
    public data object Searching : DiscoveryState
    public data class Found(val screens: List<DiscoveredScreen>, val searching: Boolean) : DiscoveryState
    public data class Unavailable(val reason: DiscoveryUnavailableReason) : DiscoveryState
}
public enum class DiscoveryUnavailableReason { NoLanInterface, PermissionDenied, Error }

/** One DIAL device that offers the YouTube app. Holds only LAN data; never a screen ID or token. */
/**
 * One DIAL device that offers the YouTube app. Holds only display data and an opaque random [handle] that the
 * discovery which found it resolves to its validated `Application-URL` (kept inside `:data:remote`); never a screen
 * ID, token or address. (PR-S1: a public constructor with a handle, since `:data:remote` cannot call an internal
 * constructor of `:data:remote-api`.)
 */
public class DiscoveredScreen(
    public val name: String,               // sanitized friendlyName (V9)
    public val kind: ScreenKind,
    public val handle: String,             // opaque, random per discovery
) { override fun toString(): String = "DiscoveredScreen(kind=$kind)" }

public data class TvPlayback(
    val videoId: VideoId?,                 // VideoId.parseOrNull of the TV's report; null = idle
    val state: TvPlayState,
    val position: Duration,
    val positionAt: Instant,               // phone clock when [position] was reported (for the moving progress bar)
    val duration: Duration?,
    val volume: Int?,                      // 0..100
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
        val videoIds: List<VideoId>, val currentIndex: Int, val playlistId: PlaylistId?, val start: Duration,
    ) : SenderCommand
    /** `updatePlaylist` with the phone's queue plus [videoId] at the end (dropped when the queue is full). */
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
        val videoId: VideoId, val playlistId: PlaylistId?, val start: Duration, val tvUpdated: Boolean,
    ) : TakeBackResult
    public data class Failed(val error: SenderError) : TakeBackResult   // nothing playing on the TV, not Active, …
}

public sealed interface SenderResult {
    public data object Ok : SenderResult
    public data class Failed(val error: SenderError) : SenderResult
}
public enum class SenderError {
    InvalidCode, CodeNotFound, NotConnected, Network, RateLimited, SecureStorageUnavailable, Protocol, TooManyScreens,
    NothingPlaying,
}
```

### 3.2 Module layout and reuse (`:data:remote`)

- `tv.telvy.data.remote.sender` (internal, `commonMain`): `LoungeRemoteApi` (the remote-side endpoints, §3.3),
  `LoungeRemoteChannel` (bind session, long poll, outgoing POSTs, reconnect), `SenderCommandBuilder` (typed command →
  `req0__sc` + fields, §3.5), `SenderStateReducer` (incoming messages → `TvPlayback`, §3.5), `SenderStore`
  (SecureStorage, §3.6), `DefaultRemoteSender` (public, §3.9).
- `jvmCommonMain`: `DialDiscoveryClient` (SSDP search + DIAL HTTP client, §3.4). Its sockets are created only in
  `LanSockets.kt` (two new factory methods, §3.4), so detekt `LanSocketApi` (remote-control AC-41) keeps covering them.
- Reused unchanged: `LoungeFraming`, `Validation` (V1, V2, V4, V5, V6, V7, V9), `RateLimiter`, `LanInterfaces`,
  `createLoungeHttpClient` (a separate `HttpClient` instance, qualifier `LoungeSenderHttpClient`). Moving or
  renaming these is allowed if both sides keep using one implementation.
- `:data:remote` still has no dependency on `:data:auth*`, `:data:updater*` or `:data:youtube*` (remote-control AC-23
  extended to the sender package, AC-S29).

### 3.3 Pairing and connection (Lounge remote side)

All requests go to `https://www.youtube.com/api/lounge/…` through the sender's Lounge client (HTTPS only, host guard,
no `Authorization`, no cookies, HTTP logging off). Exact constant values of the remote-side requests (`app`,
`mdx-version`, `capabilities`, `theme`, `VER`, `v`) are taken from a **recording made in PR-S1** (a throw-away screen
identity on a Telvy Desktop or TV emulator and the PR-S1 sender; §3.10) and are constants in code; the starting point
is the PR-R2 scripted sender (`device=REMOTE_CONTROL`, `app=youtube-desktop`, `theme=cl`, `VER=8`, `v=2`).
`deviceContext`, `magnaKey`, `ctt`, `os_name`, user agent details and any device model are **never** sent.

| Purpose | Request | Validation |
|---|---|---|
| Path C — code | `POST pairing/get_screen` form `pairing_code=<12 digits>`; at most 1 per 3 s and 10 per 10 min | Input: V7 (12 ASCII digits after removing spaces). Response JSON `screen.{screenId, loungeToken, name, expiration}`: `screenId`/`loungeToken` V1, `name` V9; anything else → `Failed(Protocol)`, nothing stored. `404`/empty → `Failed(CodeNotFound)` |
| Path D — discovered TV | DIAL `POST <applicationUrl>YouTube` (§3.4) with `pairingCode=<UUID v4>`, then `POST pairing/get_screen` with that `pairing_code` every 1 s for at most 15 s | As path C. The UUID is generated with a CSPRNG per attempt, never reused, never stored |
| Path R — remembered TV | `POST pairing/get_lounge_token_batch` form `screen_ids=<stored id>` (only when the stored token is within 1 h of `expiration`, or on `401` from `bind`) | As remote-control §3.3 (V1, `screens[0].screenId` must equal the stored ID) |
| Screen presence | `POST pairing/get_screen_availability` form `lounge_token=<token>` (at most once per 30 s, only while `Reconnecting` or `screenOnline = false`) | `screens[0].status` `online`/`offline`; anything else = offline |
| Bind open | `POST bc/bind?RID=1&VER=8&CVER=1&auth_failure_option=send_error&device=REMOTE_CONTROL&id=<per-screen device ID>&name=<sender name>&app&mdx-version&capabilities&theme&loungeIdToken&v` (form `count=0`; the PR-S1 recording confirmed these in the query, as the receiver does) | Framing: remote-control AC-10 limits; `c`/`S` give `SID`/`gsessionid` (not logged) |
| Long poll | `GET bc/bind?…&SID=…&gsessionid=…&AID=…&RID=rpc&CI=0&TYPE=xmlhttp` | Same parser |
| Command | `POST bc/bind?…&RID=<n>` form `count=1, ofs=<n>, req0__sc=<name>, req0_<field>=…` | Only §3.5 names |
| Disconnect | `POST bc/bind?…` form `TYPE=terminate, clientDisconnectReason=MDX_SESSION_DISCONNECT_REASON_DISCONNECTED_BY_USER` | — |

- **Sender identity.** `name` = the fixed, non-localized string "Telvy (Android)" (no model, no user name; it is what
  the TV prompt shows, remote-control §3.8; §8 Q3). `id` = a random 128-bit device ID **per remembered screen**
  (base64url, 22 chars, passes the receiver's V8), so two TVs cannot link the same phone, and forgetting a TV makes the
  phone a new device for it. It is stored with the screen (§3.6); a session-only connection uses a fresh one.
- **Approval state.** The Lounge does not tell a remote whether a screen approved it. Telvy TV drops every command and
  reports **no** playback state while any unapproved device is in its lounge (remote-control §3.4 P6), then sends a
  fresh `nowPlaying` when blocking ends. So after `bind` the sender is `Connected(approval = WaitingForTv)` and sends
  one `getNowPlaying`; it becomes `Active` on the first `nowPlaying`/`onStateChange` received after the bind (from
  any source, since messages are unattributed, §3.5) and stays `Active` while it receives state; after 60 s without any
  it is `NoResponse` ("The TV didn't respond. Check the TV for a request, or link again"), and it sends at most one
  more `getNowPlaying` per 15 s while `WaitingForTv`/`NoResponse`. Commands typed while not `Active` are
  **not** queued: the UI disables the controls, and `send` returns `Failed(NotConnected)`. The phone never tries to
  approve itself; there is no Lounge command for it (AC-S16). Known limit (PR-S1 recording, fixtures README): a Telvy screen posts one
  `nowPlaying` when its own bind session unblocks; a phone joining within that moment (about 1 s) is inferred `Active`
  while the prompt is still open. The TV still drops its commands until Allow; it only affects what the phone shows.
- **Reconnect.** Network/protocol errors back off 1, 2, 4 … 60 s (±20 %); `400 Unknown SID`/`410` → new bind session
  with the same token; `401` → one token refresh (path R) then a new bind. A `loungeScreenDisconnected`, or a
  `loungeStatus` that lists no `LOUNGE_SCREEN`, makes `screenOnline = false` (shown, controls disabled) without
  disconnecting. After 5 consecutive protocol errors the state becomes `Lost(Protocol)`; when
  no screen has been seen for 10 min continuously (`screenOnline = false` from the Lounge's messages, or
  `get_screen_availability` `offline`, whichever comes first) it becomes `Lost(ScreenOffline)`. (PR-S1 recording:
  after a Deny the real Lounge removes the screen from the lounge 60–90 s later, but `get_screen_availability` keeps
  answering `online` for the rotated screen ID, so availability alone would never end the connection.)
- **Revocation.** When the TV denies the phone (Deny rotates its screen identity, remote-control §3.4 P8), resets
  pairing, or the user forgets the phone on the TV, the phone's stored screen ID points to a screen that never comes
  online again. The Lounge does not distinguish this from a TV that is off, so the phone shows `Lost(ScreenOffline)`
  with both explanations and the actions **Link again** and **Forget**. If the token batch returns no token for the
  stored screen ID, the reason is `LinkRevoked`. The phone never retries a denied pairing on its own: Link again is a
  user action and the TV prompts again.
- **One active TV.** Connecting to another TV disconnects the current one first. Discovery and connection attempts
  are cancelled when the Connect screen is left, except a connection already bound.
- **Lifecycle.** The sender's bind session runs while `SenderKeepAlive.active` is true: a Telvy activity is started
  (`AppVisibility`, 10 s stop debounce, as remote-control §3.5) **or** `RemoteSenderService` is running (§3.13,
  PR-S3; before PR-S3 only the activity counts). When it turns false, the bind poll is cancelled (no `terminate`; the
  Lounge drops the remote after about 40 s, fixtures README). Discovery always stops when the Connect screen is left.
  When it turns true again, a previously connected, remembered TV reconnects silently (path R); a session-only
  connection is gone. The receiver policy decides whether that rejoin is silent on the TV (P3).

### 3.4 DIAL discovery client (`:data:remote`, `jvmCommonMain`, internal)

Used **only** to find TVs and to hand them a one-time `pairingCode`. It never listens for inbound connections.

- **When.** Only while `RemoteSender.discover()` is collected (the Connect screen is visible), at most 30 s per
  collection (then `searching = false`; a "Search again" button restarts it). No background search, no periodic
  search, no multicast lock (replies are unicast, §7 decision 6).
- **Interfaces.** `LanInterfaces` exactly as the receiver (private IPv4 only, no VPN/point-to-point/CGNAT/link-local,
  ≤ 4 interfaces). None → `Unavailable(NoLanInterface)`; code pairing still works.
- **Sockets** (new `LanSockets` methods, explicit addresses only, `LanSocketKind.SsdpSearch` / `DialClient`):

| Socket | Local address | Purpose |
|---|---|---|
| SSDP search, one per eligible address | IPv4 `DatagramChannel` bound to `InetSocketAddress(<LAN address>, 0)`, `IP_MULTICAST_TTL = 1`, `IP_MULTICAST_IF` = that interface, `IP_MULTICAST_LOOP` off (a dual-stack `MulticastSocket` cannot send IPv4 multicast on every platform, as for the receiver's test sender) | Sends `M-SEARCH` to `239.255.255.250:1900`, receives the unicast replies |
| DIAL HTTP client, one per request | `Socket()` then `bind(InetSocketAddress(<LAN address>, 0))`, `connect(<peer>, 3 s)` | `GET` device description, `POST /apps/YouTube` |

- **Search.** `M-SEARCH * HTTP/1.1`, `HOST: 239.255.255.250:1900`, `MAN: "ssdp:discover"`, `MX: 1`,
  `ST: urn:dial-multiscreen-org:service:dial:1`, sent 3 times 1 s apart. Replies: ≤ 2 KiB, UTF-8, start line exactly
  `HTTP/1.1 200 OK`, `ST` equal to the DIAL ST, `LOCATION` an `http://` URL whose host is an IPv4 literal **equal to
  the reply's source address**, which must be inside the subnet of the receiving interface; port 1..65535; path ≤
  256 chars. Anything else is ignored. At most 16 distinct locations per search; 20 replies/s total.
- **HTTP client** (hand-written, like the receiver's server, remote-control §7 decision 3; Android's
  `network_security_config` keeps forbidding cleartext for every other client, and this client cannot reach anything
  but a same-subnet private IPv4 address, AC-S9):
  - only `http://` to the validated peer address and port; requests carry `Host: <ip>:<port>`, `Connection: close`,
    no cookies, no `Origin`, no `Authorization`, `User-Agent: Telvy`;
  - limits: connect 3 s, whole response 5 s, status line ≤ 1 KiB, headers ≤ 8 KiB and ≤ 32 lines, body ≤ 16 KiB with
    `Content-Length` or connection close; no redirects (any `3xx` = not a TV), no chunked encoding (rejected), no
    keep-alive;
  - **device description** `GET <LOCATION>`: requires the `Application-URL` header with the same host as `LOCATION`
    and a path ending in `/apps/`; reads `friendlyName` (≤ 256 chars, then V9) and `modelName`/`manufacturer` only to
    set `ScreenKind` (`Telvy` iff `manufacturer` is `Telvy`; untrusted, used only for the icon). The XML is read by a
    minimal tag extractor: any `<!DOCTYPE`, `<!ENTITY` or processing instruction other than the XML declaration
    rejects the document (no XML parser with external entities is ever used);
  - **app check** `GET <Application-URL>YouTube`: `200` with `<name>YouTube</name>` required; `additionalData` (some
    YouTube TV apps put a `screenId` there) is **ignored**, so every discovered TV goes through the pairing-code path
    and Telvy TVs show their prompt (§8 Q2);
  - **launch** `POST <Application-URL>YouTube`, `Content-Type: application/x-www-form-urlencoded`, body
    `pairingCode=<UUID>&theme=cl&v=2` (only these fields; no `t`, no `ctt`, no account data); `201`/`200` = launched,
    then path D polling (§3.3). Any other status → `Failed(Network)`.
- **Rate limits.** At most 1 launch per screen per 5 s and 10 per 10 min (the receiver allows 1 per 5 s); `get_screen`
  polling stops at the first valid screen or after 15 s.
- **Permissions.** No new Android permission is needed today (`INTERNET` and `ACCESS_NETWORK_STATE` are already
  requested; sending multicast and receiving unicast need no multicast lock). If a future target SDK requires a
  runtime permission for local-network access, PR-S2 requests it only when the user taps "Search on Wi-Fi"; denied →
  `Unavailable(PermissionDenied)` and code entry still works (§8 Q6).

### 3.5 Commands, incoming messages and queue

**Outgoing allow-list** (`SenderCommandBuilder`; there is no generic "send a named command" API):

| `SenderCommand` | Lounge command | Fields (exactly) |
|---|---|---|
| `PlayQueue` | `setPlaylist` | `videoId` (current), `videoIds` (comma-separated, ≤ 200), `currentIndex`, `listId` (only when non-null), `currentTime` (decimal seconds, 3 decimals) |
| `AddToQueue` | `updatePlaylist` | `videoIds`, `currentIndex`, `listId` (as last sent) |
| `Play` / `Pause` / `Next` / `Previous` / `Stop` | `play` / `pause` / `next` / `previous` / `stopVideo` | none |
| `SeekTo` / `SeekBy` | `seekTo` | `newTime` (clamped to `0..duration`, or `0..86 400` when unknown) |
| `SetVolume` | `setVolume` | `volume` 0..100, `muted` `"true"`/`"false"` only when non-null |
| (on bind / while waiting) | `getNowPlaying`, `getVolume` | none |

These are exactly the receiver's accepted values (remote-control §3.3 V2–V6), so a Telvy TV accepts every command
the phone sends; the builder re-validates with the same `Validation` functions and drops anything invalid
(`Failed(Protocol)`). Never sent: `ctt`, `params`, `playerParams`, `audioOnly`, `prioritizeMobileSenderPlaybackStateOnConnection`,
`dpadCommand`, `voiceCommand`, `setSubtitlesTrack`, `setAudioTrack`, `setAutoplayMode`, `skipAd`, or any other name.

- `SeekBy` = last reported position + elapsed time while `Playing` (from `positionAt`) + delta, clamped.
- Volume slider drags are coalesced: at most 4 `setVolume` per second, the last value always sent.
- **Rate limits** (token buckets): commands 5/s, burst 10; `setPlaylist`/`updatePlaylist` 1/s, burst 3 (equal to the
  receiver's, so the TV never drops a well-behaved phone's command); excess → `Failed(RateLimited)`, the UI keeps
  its state.

**Queue.** The phone is the source of truth for the queue it sent (`SenderQueue`); the TV reports only the current
`videoId`/`listId`/`currentIndex`, never the list. Sending from a playlist sends the playlist's loaded entries (≤ 200)
with `listId`; from a single video, a queue of one. `AddToQueue` appends to the phone's queue and sends
`updatePlaylist` (current video unchanged); with no queue it is `PlayQueue` of one. When the TV's `nowPlaying` names a
video that is in the queue, `currentIndex` follows it; otherwise the queue is kept and the remote screen shows the
TV's video as "Playing on TV" outside the queue.

**Incoming messages** (all untrusted: any lounge member can relay any message, remote-control §7 decision 16):

| Message | Effect |
|---|---|
| `nowPlaying`, `onStateChange` | `TvPlayback` (`videoId` through `VideoId.parseOrNull`, else null; times V5; `state` codes of remote-control §3.3; unknown code → `Unstarted`) |
| `onVolumeChanged` | `volume` (V6), `muted` |
| `onHasPreviousNextChanged` | `hasPrevious`, `hasNext` (`"true"`/`"false"` only) |
| `loungeStatus` | Only: is a `LOUNGE_SCREEN` member present (`screenOnline`). Other members' IDs and names are **not** kept, shown or logged |
| `loungeScreenDisconnected` | `screenOnline = false` |
| `c`, `S`, `noop` | Channel bookkeeping |
| anything else (`remoteConnected`, `onAutoplayModeChanged`, `autoplayUpNext`, `adPlaying`, …) | Ignored, counted, debug-logged by name only |

Incoming messages are **display-only**: they never navigate the phone, never start local playback, never open a URL,
never change a setting or the account, and never cause the phone to send a command by themselves (except the
`getNowPlaying` rule of §3.3). Title and thumbnail of `TvPlayback.videoId` come from the phone's own
`YouTubeSource.videoDetails` (the request the Video screen makes), cached per video, at most one lookup per 2 s; a
failed lookup shows "Video on TV" without a title. An account switch on the phone (the same `resets` flow) clears this
cache too, since titles were looked up with the previous account (PR-S2).

### 3.6 Storage (`SenderStore`, SecureStorage only)

- One `SecureStorage` value `remote.sender.screens` (JSON, ≤ 8 KiB, oldest dropped beyond `MAX_SAVED_SCREENS` or the
  size): per TV `{localId, screenId, name, kind, deviceId, loungeToken, expiration, lastUsed}`. The screen ID and the
  per-screen device ID are bearer-like secrets (with them, anyone can join the TV's lounge as this phone and may be
  silent there, remote-control §3.4 P3), so they are never written to DataStore, the database, settings exports,
  logs, crash reports, or Android backups (`SecureStorage` lives in `noBackupFilesDir`).
- `SecureStorage` unavailable → the sender works **session-only**: connecting is allowed, nothing is remembered, the
  Connect screen says "This TV won't be remembered on this device" (§8 Q5). Every failed write rolls back the
  in-memory list and leaves the connection session-only.
- **Remember** is the default after the first successful connection; the user can turn it off per connection on the
  Connect screen ("Remember this TV"). `forget` deletes the entry; "Forget all TVs" in Settings deletes the value.

### 3.7 UI (`:feature:remote`, package `tv.telvy.feature.remote.sender`, phones and tablets only)

```kotlin
/** Full screen "Connect to TV" (route RemoteSenderConnectRoute). */
@Composable public fun RemoteSenderConnectScreen(viewModel: SenderConnectViewModel, onConnected: () -> Unit, onBack: () -> Unit)
/** Full screen remote (route RemoteSenderControlRoute). */
@Composable public fun RemoteSenderControlScreen(viewModel: SenderControlViewModel, onBack: () -> Unit, onConnectOther: () -> Unit)
/** Mini-controller shown by :app:shared above the bottom bar on top-level destinations while connected. */
@Composable public fun RemoteSenderMiniController(viewModel: SenderControlViewModel, onOpen: () -> Unit, modifier: Modifier = Modifier)
/** Cast icon button: "Connect to TV" when idle, "Connected to ‹name›" (filled) when connected. */
@Composable public fun RemoteSenderButton(state: SenderState, onClick: () -> Unit, modifier: Modifier = Modifier)
/** Content of the Settings "Linked TVs" section (§3.11). */
@Composable public fun LinkedTvsSettingsContent(viewModel: SenderSettingsViewModel, onConnectToTv: () -> Unit, onForgetAll: () -> Unit, notificationsDenied: Boolean = false)  // PR-S3: §3.13 hint
/** PR-S2: the full-window layers placed once by :app:shared: Watch-on-phone sheet, mini-controller menu, notices. */
@Composable public fun BoxScope.RemoteSenderOverlays(viewModel: SenderControlViewModel, onOpenPlayer: (TakeBackOpen) -> Unit, onConnectOther: () -> Unit)
/** PR-S2: the player's "Play on TV" sheet (§3.8). */
@Composable public fun BoxScope.PlayOnTvSheet(position: Duration, onPlayFromPosition: () -> Unit, onPlayFromStart: () -> Unit, onAddToQueue: () -> Unit, onDismissRequest: () -> Unit)

public class SenderConnectViewModel(sender: RemoteSender, phoneName: String) : ViewModel()   // phoneName = "Telvy (Android)"
public class SenderControlViewModel(sender: RemoteSender, source: YouTubeSource, clock: Clock, titleResets: Flow<Unit> = emptyFlow()) : ViewModel()
// PR-S3: the title/thumbnail lookup of §3.5 is the process-wide `SenderVideoLookup(sender, source, clock, titleResets)`
// (run in the app scope), shared with the notification (§3.13); the app uses the second constructor, the first one
// owns a private lookup (tests).
//   public constructor(sender: RemoteSender, videos: SenderVideoLookup, clock: Clock)
public class SenderSettingsViewModel(sender: RemoteSender) : ViewModel()
```

**Connect to TV** (opened by the cast button, the mini-controller's "switch TV", Settings):
- *Saved TVs* (most recent first): name, kind icon, "Connect", overflow **Forget**.
- *On this Wi-Fi*: discovery results while searching (progress indicator, finite animation; "Search again" after
  30 s). Empty: "No TVs found. Make sure the TV and this phone are on the same Wi-Fi, Telvy is open on the TV, and
  'Allow control from phone' and 'Show on my Wi-Fi network' are on in its Settings."
- *Enter TV code*: 12-digit numeric field grouped 3-3-3-3 (paste accepted, non-digits removed), **Connect**; help text:
  "On the TV, open Telvy → Settings → Remote control → Link with TV code". Errors: invalid length (inline), code not
  found/expired, network.
- After pairing: a waiting state "Allow ‹phone name› on the TV" with the TV name and a **Cancel** button, until
  `approval == Active` (then `onConnected`) or `NoResponse` (message + **Try again** / **Cancel**).
- "Remember this TV" switch (on by default; disabled with a message when SecureStorage is unavailable).

**Remote screen**: TV name + connection status (Waiting for TV / Connected / TV offline / Reconnecting); now playing
(thumbnail, title, channel from the phone's lookup); a progress bar that moves locally while `Playing` and seeks on
release; −10 / play-pause / +10 (`SeekBy(±10 s)`, the same step as the player, features-public decision 16);
previous/next (enabled from `hasPrevious`/`hasNext`); volume slider and mute; **Stop**; the queue (the phone's
`SenderQueue`, current item marked; tap → `PlayQueue` at that index); **Disconnect** (returns to Idle; the TV stays
remembered); **Watch on phone** (§3.12). `Lost` shows the two explanations of §3.3 with **Link again** and
**Forget**.

**Mini-controller**: 64 dp bar above the phone bottom bar (navigation-restyle §3.3) on top-level destinations only,
with thumbnail, title, play/pause and a tap target that opens the remote screen; hidden while Idle/Unavailable;
takes its height out of the destination's area like the bottom bar does (PR-S2: laid out below the NavHost, so no
content, sheet or menu of the destination is drawn under it).

All controls are disabled (not hidden) while `approval != Active` or `!screenOnline`. Every string is a resource
(`remote_sender_*`, en + ru); TV/device names are plain text. Accessibility: buttons have content descriptions; the
status line is a polite live region.

### 3.8 Entry points in existing screens (phones only)

Feature modules get **slots**, not a dependency on the sender API (`:app:shared` fills them; null hides the entry):

- `:feature:player-ui` — `PlayerScreen(…, castButton: (@Composable (castContext: () -> CastContext) -> Unit)? = null)`
  (PR-S2: the slot reads the context when pressed, so the position is current); on Phone the
  button sits in `OVERLAY_TOP` before `SETTINGS` (player-overlay-restyle §3.3.2, AC-6 still holds at 360×640 dp).
  `CastContext(videoId, playlistId, playlistVideoIds (≤ 200, the loaded `PlaylistCursor` entries), currentIndex,
  position)`. Tapping it when connected and `Active` opens a sheet: **Play on TV from ‹position›** (default focus),
  **Play on TV from the start**, **Add to TV queue**; when not connected it opens Connect to TV and, after
  `onConnected`, the same sheet. Choosing "Play on TV" sends `PlayQueue`, **pauses** the local player (it is not
  closed; Back returns to it) and opens the remote screen.
- `:feature:video` — `VideoScreen(…, onPlayOnTv: ((VideoId) -> Unit)? = null)`: a secondary "Play on TV" button next
  to Play (Phone only; TV and Desktop pass null).
- Video card item menus (video-card-menu §3.3: Home, Search, Playlist, Library) — `:app:shared` passes extra
  `ItemMenuAction`s through each screen's menu-actions slot (PR-S2: `videoMenuActions: (Video) -> List<ItemMenuAction>`
  on `HomeScreen`, `SearchScreen`, `PlaylistScreen` and `LibraryScreen`, provided to every `videoCardMenu` and
  `VideoCardMenuOverlay` below the screen through `LocalVideoMenuActions` in `:core:ui`): **Play on
  TV** and **Add to TV queue**, shown only while a TV is connected and `Active`; "Go to channel" stays first.
- Settings: "Linked TVs" (§3.11).

TV and Desktop builds never show any sender entry (no `remoteSenderModule`, slots null).

### 3.9 Wiring (`:app:shared`, `:app:android`)

- `remoteSenderModule` (public in `:app:shared`, not part of `appModules()`): loaded by the Android app only when
  `!isRemoteControlReceiver()` (phones/tablets); never on TV or Desktop in this task (§7 decision 2). Binds
  `DefaultRemoteSender` (single, `AutoCloseable`), its Lounge `HttpClient` (`createLoungeHttpClient`, qualifier
  `LoungeSenderHttpClient`), `DialDiscovery` (Android: `LanInterfaces()` + `androidNetworkChanges`), and the three
  view models. `AppVisibility` is the same `ProcessLifecycleOwner` binding as the receiver (moved to a module both use).
- PR-S1 public entry points of `:data:remote` (implementation types stay internal):
  `DefaultRemoteSender(secureStorage, keepAlive, httpClient, discovery, dispatchers, clock, random, senderName, resets)`
  (`resets: Flow<Unit>` clears the phone's `SenderQueue`; `:app:shared` binds it to account switches)
  (`keepAlive: SenderKeepAlive`, `StateFlow<Boolean>` = activity started ∨ service running, §3.3),
  `SenderDiscovery` (`None` = no LAN discovery) and, in `jvmCommonMain`, `DialDiscovery(dispatchers, interfaces,
  networkChanges, socketObserver, clock, random)`.
- Routes (`:core:navigation`, additive, serializable, no arguments): `RemoteSenderConnectRoute`,
  `RemoteSenderControlRoute`. They are never opened by a deep link or by incoming Lounge data.
- Logging: the sender's Lounge client has HTTP logging forced off, like the receiver's (bind URLs and forms carry the
  phone's per-screen `id` and the token). `Redactor` (`:core:common`) already covers `pairing_code`, `pairingCode`,
  `screen_id`, `screenId`, `screen_ids`, `lounge_token`, `loungeToken`, `loungeIdToken`, `SID`, `gsessionid`, `AID`;
  PR-S1 adds any parameter the sender uses that is missing.
- Android manifest: no change in PR-S1/PR-S2; PR-S3 adds exactly the service and permissions of §3.13 (AC-S27,
  AC-S57).

### 3.10 Testing support (`:data:remote-testing`)

```kotlin
// FakeLoungeServer, additive: the remote side of the same in-process Lounge, so one test can run a Telvy receiver
// (DefaultRemoteControl) and a Telvy sender (DefaultRemoteSender) against each other.
public fun registerScreenForPairingCode(screenId: String, pairingCode: String)  // what register_pairing_code does
public val remoteRequests: List<RecordedLoungeRequest>                          // redacted, sender side
public fun screenSend(name: String, args: Map<String, String>)                  // a message from the screen to remotes
public fun setScreenOnline(online: Boolean)                                     // get_screen_availability, loungeStatus
public fun revokeScreen(screenId: String)                                       // token batch returns nothing

public class FakeRemoteSender : RemoteSender                                     // settable state for UI tests

/** jvmCommonMain: a DIAL TV (SSDP responder + HTTP) on loopback through LanTestHarness, scriptable replies. */
public class FakeDialScreen
// PR-S1: FakeLoungeServer serves the remote side on a second engine, `remoteEngine` (remoteRequests/remoteOutgoing are
// its records), so screen-side tests are unchanged. AC-S14 runs the real receiver's DIAL (`LanTestHarness`), and
// FakeDialScreen scripts hostile and edge-case TVs.
```

Fixtures `fixtures/lounge/sender-*.txt` are recorded in PR-S1 from a throw-away screen identity (a Telvy Desktop
build or the TV emulator) and the PR-S1 sender, identifiers replaced, reviewed for secrets; `fixtures/README.md` gets
a "Sender side" section. No physical device and no official YouTube app is needed for PR-S1.

### 3.11 Settings (`:feature:settings`, phones only)

- `SettingsSection.LinkedTvs` ("Linked TVs"), after `Privacy`, shown only when `:app:shared` passes the slot
  `linkedTvsSection: (@Composable () -> Unit)?` (null on TV/Desktop). Content: saved TVs with **Forget**, **Connect to
  TV**, **Forget all TVs** (with confirmation `Confirmation.ForgetAllTvs`).
- No settings key: the sender makes outbound requests only on a user action and listens on nothing, so it needs no
  off-by-default switch (§8 Q1). Nothing of it is exported or imported.

### 3.12 Watch on phone ("take back", PR-S2)

The user moves the video playing on the TV to the phone and continues from the same position.

- **Entry.** **Watch on phone** on the remote screen (enabled while `Active`, `screenOnline` and
  `TvPlayback.videoId != null`); the mini-controller's overflow has the same entry. Not in the notification (§2).
- **Choice.** Tapping it opens a `TelvySheet` titled with the video's title (from the phone's own lookup, §3.5, so the
  user sees what will open) with two actions: **Stop on TV** (default focus, first) and **Leave TV paused**, plus
  Cancel. The choice is asked every time (no stored preference).
- **Position.** `takeBack` sends `getNowPlaying` and waits up to 2 s for a fresh `nowPlaying`/`onStateChange` (else
  uses the last one); position = last reported position + elapsed time while `Playing`, clamped to `0..duration`;
  `Ended` or within the last 5 s → 0; unknown duration (live or not reported) → the reported position as is, and the
  player applies its normal start rules (features-public §3.7).
- **TV command first, then the phone.** **Stop on TV** sends `stopVideo` (the receiver calls `PlayerController.stop()`,
  remote-control §3.7); **Leave TV paused** sends `pause`. Then the result `Open(videoId, playlistId, start)` is
  returned; `:app:shared` opens `PlayerRoute(videoId, playlistId, start)` with `replacePlayer` (one `PlayerRoute` on
  the stack, like any other player open). If the TV command fails or is rate limited, the phone still opens the video
  (`tvUpdated = false`) and shows the notice "Couldn't stop the TV" / "Couldn't pause the TV".
- **Playlist context.** `playlistId` = the `listId` of the phone's `SenderQueue` when the TV's `videoId` is in that
  queue, else null (a single video). The phone never takes the TV's queue from incoming data.
- **Connection.** The phone stays connected after a take-back (the user can send the video back); §3.13's inactivity
  rule ends the background service later.
- **Untrusted input.** `videoId`/position come from incoming Lounge state that any lounge member can forge
  (remote-control §7 decision 16). This is acceptable because it happens only on the user's tap, shows the title
  first, opens only a `VideoId` (validated) in Telvy's own player with the phone's normal account and rules (the same
  as tapping any video in the app), and never opens a URL. A forged state can at worst open a different public video.
- **Recording.** Playback on the phone is recorded in the phone's history by the normal library rules; nothing is
  sent to the TV about it.

### 3.13 Background control: notification and lock screen (PR-S3, Android phones)

While connected to a TV, the user can control it from a media-style notification and the lock screen.

**Component.** `RemoteSenderService` (`:app:shared` `androidMain`, declared in the app manifest):
`android:exported="false"`, no intent filter, `android:foregroundServiceType="connectedDevice"`. Android 14+ rules:
the `connectedDevice` type requires `FOREGROUND_SERVICE_CONNECTED_DEVICE` and one prerequisite permission; the app
already holds `CHANGE_WIFI_MULTICAST_STATE` (normal, remote-control §3.6), which is one of the allowed prerequisites,
and `ACCESS_NETWORK_STATE`. `mediaPlayback` is **not** used: nothing plays on the phone, and its notification would
claim local playback. The type is a decision of this spec (§7 decision 5); if Google Play's foreground-service
declaration review rejects `connectedDevice` for this use, the fallback is `mediaPlayback` with a spec update.

**Manifest additions (PR-S3, all variants; one APK serves TV and phone):** `FOREGROUND_SERVICE` (normal),
`FOREGROUND_SERVICE_CONNECTED_DEVICE` (normal), `POST_NOTIFICATIONS` (runtime, API 33+), and the service. No
`WAKE_LOCK` (still removed), no receiver, no `MediaSessionService`, nothing exported. `ManifestSecurityRules`
`AllowedPermissions` gets the three entries with justifications; remote-control AC-57 is amended accordingly
(remote-control §7 decision 17). The receiver (TV, Desktop) never starts the service.

**Start.** When the sender becomes `Connected(approval = Active)` while a Telvy activity is started (so the start is
always a foreground start, allowed on Android 12+), `:app:shared` starts the service with
`startForegroundService` and the service calls `startForeground(id, notification, FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)`
within 5 s. It is never started from the background, from a notification action, by another app or by incoming
Lounge data. If the start is refused (`ForegroundServiceStartNotAllowedException`, missing permission), the sender
keeps working in the foreground only and logs the failure class name.

**Notification permission.** `POST_NOTIFICATIONS` is requested (API 33+) once, at the first `Active` connection, with a
one-line rationale shown before the system dialog ("Show TV controls in notifications and on the lock screen"). Denied
→ no further prompts; the foreground service still runs (the system lists it in the task manager), and a hint in
"Linked TVs" explains how to enable it. Media-session notifications may be shown without the permission on some
versions; the spec does not rely on it.

**Notification** (channel `remote_sender`, importance low, no sound/vibration, `CATEGORY_TRANSPORT`, ongoing, `MediaStyle`
with the session token):
- content: title = the video title from the phone's lookup (the same text the remote screen shows), text = "On
  ‹TV name›" (the sanitized name the user saw when connecting), large icon = the thumbnail already loaded for the
  remote screen (no extra request); while nothing plays: "Connected to ‹TV name›". Never a video ID, screen ID,
  token, code, device ID, account name or URL;
- `VISIBILITY_PRIVATE` with a public version "Telvy · Connected to a TV" and no title, so the lock screen follows the
  user's "sensitive notification content" setting;
- actions (compact view: all three): −10 s, Play/Pause, +10 s, and **Disconnect** (expanded view). There is no
  connect, pair, approve, forget, "watch on phone", queue or volume action;
- content intent: `PendingIntent.getActivity` (explicit `MainActivity`, `FLAG_IMMUTABLE`) with the action
  `tv.telvy.action.OPEN_TV_REMOTE` and no extras; `MainActivity` opens `RemoteSenderControlRoute` only if the sender
  is `Connected`, else it just shows the app. The action carries no data, so another app sending it can at most open
  the remote screen;
- action intents: explicit `PendingIntent.getService` to `RemoteSenderService` (`FLAG_IMMUTABLE`), actions
  `…SEEK_BACK`, `…TOGGLE`, `…SEEK_FORWARD`, `…DISCONNECT`; the service ignores any other action and any extra.

**MediaSession (lock screen, system media controls, headset buttons).** `RemoteTvSession` = a Media3 `MediaSession`
(`media3-session`, already a dependency of `:player:media3`) owned by the service, around `RemoteTvPlayer`, a
`SimpleBasePlayer` that mirrors `TvPlayback` (one `MediaItem` with title, artist = channel, artwork; state
playing/paused/buffering/ended; position + `positionAt`) and maps:

| Player command | Sender command |
|---|---|
| `COMMAND_PLAY_PAUSE` | `Play` / `Pause` |
| `COMMAND_SEEK_BACK` / `COMMAND_SEEK_FORWARD` (increment 10 s) | `SeekBy(∓10 s)` |
| `COMMAND_STOP` | `disconnect()` (the same as the Disconnect action) |
| `COMMAND_GET_CURRENT_MEDIA_ITEM`, `COMMAND_GET_METADATA`, `COMMAND_GET_TIMELINE` | read-only |

All other commands (set media items, seek in item, next/previous, volume, speed, shuffle/repeat, `setDeviceVolume`)
are unavailable. `DeviceInfo` is `PLAYBACK_TYPE_LOCAL` with no volume control, so the phone's volume keys keep
controlling the phone (§2). `MediaSession.Callback.onConnect` accepts only the media notification controller, the
system (System UI, `Process.SYSTEM_UID`, the platform's legacy controller for media buttons) and Telvy itself; every
other app's controller (notification listeners, Wear, Auto, Assistant) is rejected. The session has no
`setSessionActivity` beyond the content intent above and no custom commands. It reports `Playing` only while the TV
reports `Playing`, so a local Telvy player session (features-public, activity-scoped) that plays wins media buttons by
the normal system rule.

All commands from the notification and the session go through `RemoteSender.send`, so the allow-list, `Active`
gating and rate limits of §3.5 apply unchanged; while not `Active` or `!screenOnline` the controls are shown disabled
(actions omitted, session commands unavailable).

**Network while the screen is off.** No wake lock or Wi-Fi lock is taken. In Doze the long poll may be cut; the
sender reconnects with backoff when the network returns. A notification/lock-screen action wakes the screen; if the
channel is not bound, the sender reconnects (path R, ≤ 10 s) and then sends the command (only that one command is
kept, latest per kind; it is dropped if the reconnect fails, and the notification shows "Reconnecting…").

**Stop.** The service stops itself (`stopForeground(REMOVE)` + `stopSelf`) and the session is released when:
- the user taps **Disconnect** (notification or app), forgets the TV, or connects to another TV (the new connection
  starts it again);
- the sender is `Idle`, `Lost` or `Unavailable`;
- **inactivity**: while no Telvy activity is started and the TV reports `Idle`, `Ended`, `Unstarted`, `Paused` or no
  state for 10 min, or the sender has been `Reconnecting` / `!screenOnline` for 5 min;
- the user swipes Telvy from Recents (`onTaskRemoved`): connected-device control continues, like other cast senders
  (§7 decision 6); the notification's Disconnect ends it.
Process death ends everything; the service is `START_NOT_STICKY` and is never restarted by the system. Stopping the
service does not disconnect while a Telvy activity is started (the activity lifecycle then applies).

**PR-S3 implementation notes and amendments** (made in the PR-S3 PR; none widens what the phone can do):
- *Lock-screen/System UI actions (amendment).* On Android 13+ System UI draws the media notification from the session,
  not from the notification's actions, and shows no rewind/fast-forward. The session therefore sets **media button
  preferences** with three *player-command* buttons — −10 s (`COMMAND_SEEK_BACK`), +10 s (`COMMAND_SEEK_FORWARD`) and
  Disconnect (`COMMAND_STOP`) — so the same actions appear there. They are not custom commands; the session still
  has none (available session commands are empty).
- *Background commands (amendment, §3.1).* `RemoteSender.sendFromBackground` implements "Network while the screen is
  off": notification and session commands use it; a stale bound channel whose POST fails is rebound at once too
  (a poll cut by Doze can hang until its timeout). While rebinding the state is `Reconnecting`, so the notification
  shows "Reconnecting…".
- *Shared lookup (amendment, §3.7).* The title, channel and thumbnail list come from the process-wide
  `SenderVideoLookup`; the large icon is read directly from Coil's memory cache, then its disk cache (no image request
  is executed: Coil's `networkCachePolicy = DISABLED` would still send one on a disk miss, since Telvy's Ktor client
  has no HTTP cache to enforce `only-if-cached`); nothing cached → no large icon (test with a request-counting
  MockEngine).
- *Content.* Nothing playing → title "Connected to ‹TV›", text "Nothing is playing on the TV" (the remote screen's
  string; System UI shows the literal "null" when a media notification has neither text nor artist); `Reconnecting` → title "Reconnecting…", text = the
  TV name; the public version has only "Telvy · Connected to a TV". **Disconnect stays in the notification while the
  controls are disabled** (the other actions are omitted), so a reconnecting or waiting connection can always be ended.
  The status-bar icon is the app's monochrome launcher icon.
- *Start (clarification).* The app asks for the start whenever `Connected(Active)` ∧ an activity is started (the
  process lifecycle, not the 10 s debounce) ∧ the service is not running — also when the activity starts while
  already `Active`. The start intent carries the internal action `tv.telvy.remote.sender.START` and is never put in a
  PendingIntent; any other intent reaching a service that is not yet in the foreground stops it at once. The action
  intents are `tv.telvy.remote.sender.SEEK_BACK|TOGGLE|SEEK_FORWARD|DISCONNECT`; extras and data are never read
  (AC-S58 "with extras changes nothing" = the extras change nothing; the mapping is by action only).
- *Stop (clarification).* Both timers run only while no activity is started and are independent: 10 min without the
  TV `Playing`/`Buffering` (any of the listed states, no state — `Connected` while waiting for the TV counts as no
  state — or the connection being down), and 5 min of `Reconnecting`/`!screenOnline` without a break. So a connection
  that flaps between reconnecting and waiting (seen on the emulators) still ends after 10 min. `Connecting` (another
  TV) stops it at once. A started activity restarts both.
- *Permission.* "Asked once" is a private `SharedPreferences` flag (`remote_sender`, no setting, nothing exported);
  the rationale is a `TelvyDialog` with **Continue** (then the system dialog) and **Not now**; both end the prompts.
- *Manifest check.* `ManifestSecurityRules` also pins the service: only `tv.telvy.app.RemoteSenderService` may declare
  a `foregroundServiceType`, exactly `connectedDevice`, `exported="false"`, no intent filter.

## 4. Acceptance criteria

Implementation is split into **PR-S1** (data layer: AC-S1…AC-S30, AC-S47–AC-S49), **PR-S2** (phone UI, slots,
wiring, Watch on phone: AC-S31…AC-S46, AC-S50–AC-S52) and **PR-S3** (background service, notification, MediaSession:
AC-S53…AC-S66). Unless stated otherwise, tests are `commonTest` with `FakeLoungeServer`, `InMemorySecureStorage` /
`UnavailableSecureStorage`, `FakeClock`, a test dispatcher and `RecordingLogSink`.

### 4.1 Pairing and connection (PR-S1)

- AC-S1 `connectWithCode("123 456 789 012")` sends exactly one `get_screen` with `pairing_code=123456789012`; a code
  that is not 12 digits after removing spaces sends nothing and returns `Failed(InvalidCode)`; code attempts are
  limited to 1 per 3 s and 10 per 10 min (`Failed(RateLimited)`, no request).
- AC-S2 A `get_screen` response whose `screenId`/`loungeToken` fail V1, or whose name contains bidi/control
  characters, is rejected (`Failed(Protocol)`, nothing stored) / sanitized (V9) respectively; `404` → `CodeNotFound`.
- AC-S3 After a successful `get_screen`, the sender opens `bc/bind` with `device=REMOTE_CONTROL`, `name=Telvy
  (Android)`, a 22-char device ID that passes the receiver's V8, the token as `loungeIdToken`, and none of
  `deviceContext`, `magnaKey`, `ctt`, `os_name`.
- AC-S4 Two remembered TVs get different device IDs; forgetting and re-linking a TV gives it a new device ID.
- AC-S5 Reconnect to a remembered TV uses the stored screen ID (no `get_screen`); a token within 1 h of `expiration`,
  or a `401` from `bind`, causes exactly one `get_lounge_token_batch`, and the new token is stored.
- AC-S6 `400 Unknown SID`/`410` → new bind with the same token; network/protocol errors back off 1, 2, 4 … 60 s
  (±20 %); 5 protocol errors in a row → `Lost(Protocol)`.
- AC-S7 Token batch without a token for the stored screen → `Lost(LinkRevoked)`; no screen seen for 10 min of
  virtual time (`screenOnline = false`, or `get_screen_availability` offline, even while availability says
  `online`) → `Lost(ScreenOffline)`; `NoResponse` alone never ends the connection; no automatic re-pairing in any case.
- AC-S8 `SenderKeepAlive.active` false (no started activity and no service) → within 2 s the poll is cancelled, no
  request is in flight, discovery sockets are closed; true again → a remembered, previously connected TV reconnects
  without `get_screen`; a session-only connection does not come back. With the service running, a stopped activity
  does not cancel the poll (PR-S3 part: AC-S55).

### 4.2 DIAL discovery (PR-S1, `desktopTest` with `LanTestHarness` + `FakeDialScreen`, plus pure tests)

- AC-S9 Interface selection is the receiver's (`LanInterfaces`, remote-control AC-34); the search socket's local
  address is the selected LAN address (never wildcard), TTL 1; the HTTP client socket is bound to the LAN address;
  the harness records no other socket. The detekt rule `LanSocketApi` passes with the new `LanSockets` methods and
  reports a `Socket()`/`MulticastSocket` created elsewhere in `:data:remote` (rule test).
- AC-S10 `M-SEARCH` content matches §3.4 and is sent 3 times; `discover()` stops searching after 30 s and closes its
  sockets when the collector cancels.
- AC-S11 Replies are ignored when: > 2 KiB, wrong start line, wrong `ST`, `LOCATION` not `http`, host not an IPv4
  literal, host ≠ source address, source outside the interface subnet, or port out of range; more than 16 locations
  are capped.
- AC-S12 Device description: missing `Application-URL`, an `Application-URL` on another host, a `3xx`, chunked
  encoding, a body > 16 KiB, a response slower than 5 s, or a document with `<!DOCTYPE`/`<!ENTITY` → the device is
  skipped; `friendlyName` is sanitized (V9); `additionalData` with a `screenId` is ignored (still pairing-code path).
- AC-S13 Launch: `POST …/apps/YouTube` body is exactly `pairingCode=<UUID v4>&theme=cl&v=2`, without `Origin`,
  `Cookie`, `Authorization`; a fresh UUID per attempt; then `get_screen` is polled every 1 s and stops at the first
  valid screen or after 15 s; a second launch to the same TV within 5 s → `Failed(RateLimited)` without a request.
- AC-S14 End-to-end on loopback: `FakeDialScreen` backed by a real `DefaultRemoteControl` receiver (+
  `FakeLoungeServer`) — the phone's launch makes the receiver call `register_pairing_code`, the receiver emits a
  `PairingRequest` (remote-control P2/P4), and the sender is `Connected(WaitingForTv)`.

### 4.3 Commands, approval and incoming state (PR-S1)

- AC-S15 Each `SenderCommand` produces exactly the Lounge command and fields of §3.5 (one table-driven test);
  `PlayQueue` with > 200 IDs, an invalid ID, `currentIndex` out of range, or `start` < 0 / > 24 h is rejected
  (`Failed(Protocol)`, no request). `SeekBy` is computed from the last position plus elapsed playing time and clamped.
- AC-S16 Static test: the sender package contains no other outgoing command name than those of §3.5 and no API that
  takes a command name as a string; no `ctt`, `params`, `playerParams`, `dpadCommand`, `voiceCommand`, or approval
  command exists in its code.
- AC-S17 **Receiver round-trip** (sender + `DefaultRemoteControl` on one `FakeLoungeServer`): before the TV approves,
  every phone command is dropped by the receiver and the sender stays `WaitingForTv` (no state arrives); after
  `approve`, the sender becomes `Active` on the receiver's `nowPlaying`, and `PlayQueue`/`Play`/`Pause`/`SeekTo`/
  `SetVolume`/`Next`/`Previous`/`Stop` arrive at `FakeRemotePlaybackHub` as the matching `RemoteCommand`s with equal
  values. After `deny` (the receiver rotates its identity) the screen leaves the lounge
  (`screenOnline = false`) and the sender ends in `Lost(ScreenOffline)` once the §3.3 10-min rule fires (virtual
  time), and it does not re-pair on its own.
- AC-S18 Approval state: no state for 60 s → `NoResponse`; at most one `getNowPlaying` per 15 s while waiting;
  commands while not `Active` return `Failed(NotConnected)` and send nothing.
- AC-S19 Rate limits: 50 `Play` in 1 s send at most 10 + 5/s; 10 `PlayQueue` in 1 s send at most 3; 100 volume
  changes in 1 s send ≤ 4 `setVolume`, the last value included.
- AC-S20 Incoming parsing: valid `nowPlaying`/`onStateChange`/`onVolumeChanged`/`onHasPreviousNextChanged` fixtures map
  to `TvPlayback`; invalid `videoId` → null; times outside V5 or volume outside V6 are ignored; framing limits of
  remote-control AC-10 hold for the sender's poll.
- AC-S21 Incoming messages are display-only: a relayed `setPlaylist`, `remoteConnected`, `loungeStatus` with other
  devices, or any unknown message changes nothing but counters; no member ID or name from `loungeStatus` appears in
  `SenderState`, storage or logs.
- AC-S22 `loungeScreenDisconnected` or a `loungeStatus` without a `LOUNGE_SCREEN` → `screenOnline = false`, commands
  return `Failed(NotConnected)`; a later status with the screen → `true`.

### 4.4 Storage, boundaries and logging (PR-S1)

- AC-S23 The screen ID, token, device ID and name are stored only under `remote.sender.screens` in `SecureStorage`
  (fake DataStore/database scanned for the synthetic values); the value is ≤ 8 KiB and keeps at most 8 TVs (oldest
  dropped).
- AC-S24 `UnavailableSecureStorage`: code pairing and control work; `savedScreens` stays empty; nothing is written;
  after restart there is nothing to reconnect to.
- AC-S25 `forget` removes the entry (and its device ID); `forget` of the active TV disconnects first.
- AC-S26 Every sender request goes to `https://www.youtube.com/api/lounge/…` (host guard; `http://` or another host
  fails before the engine) or to a validated same-subnet DIAL address; no request carries `Authorization` or
  `Cookie`; the sender `HttpClient` has no `GoogleAuth` plugin.
- AC-S27 PR-S1/PR-S2: the merged Android manifest of all variants has no new permission, service, receiver, provider
  or exported component compared with `main` (existing manifest test). PR-S3: see AC-S57.
- AC-S28 Logging: a scripted session (discover, launch, get_screen, bind, approve, commands, reconnect, forget) at
  verbose level produces no record with the screen ID, token, pairing code/UUID, `SID`, `gsessionid`, device ID, TV
  name, other members' IDs/names, or any IPv4 address; `Redactor` tests cover added params.
- AC-S29 `:data:remote` still does not depend on `:data:auth*`, `:data:updater*`, `:data:youtube*`, and the sender
  package does not reference `AuthRepository`, cookies or `Settings.edit` (remote-control AC-23 extended).
- AC-S30 `DefaultRemoteSender` on a receiver configuration is never created (`remoteSenderModule` absent) and on a
  phone `RemoteControl` is never created (Koin `verify` + test).

### 4.5 Phone UI and integration (PR-S2, Compose UI tests with `FakeRemoteSender` unless stated)

- AC-S31 Connect screen lists saved TVs (most recent first), discovered TVs while searching, and the code field; a
  12-digit code (pasted with spaces) enables **Connect**; errors show for invalid/not found/network.
- AC-S32 After pairing the screen shows "Allow ‹phone name› on the TV" until `Active` (then `onConnected`), and the
  `NoResponse` message with **Try again**/**Cancel**.
- AC-S33 "Remember this TV" is on by default, disabled with a message when SecureStorage is unavailable, and off →
  the connection is session-only.
- AC-S34 Remote screen: controls disabled unless `Active` and `screenOnline`; play/pause, ±10, seek bar release,
  previous/next (enabled from `hasPrevious`/`hasNext`), volume, mute, Stop, queue tap and Disconnect call the matching
  `send`/`disconnect`; the progress bar advances with the injected clock while `Playing` only.
- AC-S35 `Lost` shows both explanations (TV off or link removed) with **Link again** (opens Connect) and **Forget**.
- AC-S36 Mini-controller: visible on top-level destinations while `Connected`, hidden otherwise and on non-top-level
  routes; it does not cover content (safe-area padding test); tap opens the remote screen.
- AC-S37 Phone player: the cast button is in `OVERLAY_TOP` on Phone only; player-overlay-restyle AC-6 still holds at
  360×640 dp with every optional control; choosing "Play on TV from ‹position›" sends `PlayQueue` with the player's
  `videoId`, playlist IDs (≤ 200) and position, pauses the local player and opens the remote screen; Back returns to
  the paused player.
- AC-S38 Video screen shows "Play on TV" on Phone only; it sends `PlayQueue` of one video from 0.
- AC-S39 Video card item menus on Home, Search, Playlist and Library show "Play on TV" and "Add to TV queue" only
  while `Active`; "Go to channel" stays first; TV and Desktop menus are unchanged (video-card-menu tests still pass).
- AC-S40 Title/thumbnail lookup: one `videoDetails` per new `videoId`, at most one per 2 s, cached; a failed lookup
  shows the fallback; a relayed `nowPlaying` never navigates or starts local playback.
- AC-S41 Settings: "Linked TVs" exists on Phone only; **Forget** and **Forget all TVs** (after confirmation) call the
  sender; the section is absent on TV and Desktop.
- AC-S42 Routes `RemoteSenderConnectRoute`/`RemoteSenderControlRoute` round-trip through navigation serialization and
  are absent from deep-link handling.
- AC-S43 Strings: all new strings exist in en and ru (`remote_sender_*`), `HardcodedUiText` passes; the sender name
  "Telvy (Android)" is a code constant, not a resource (not localized, remote-control §7 decision 4 rationale).
- AC-S44 Lifecycle on Android (Robolectric, before PR-S3 or with the service not running): leaving the app for > 10 s
  cancels the poll; returning reconnects a remembered TV.
- AC-S45 Accessibility: every control has a content description; the status text is a polite live region; touch
  targets ≥ 48 dp.
- AC-S46 `./gradlew prePr` passes (each PR).

### 4.5a Watch on phone (data part PR-S1, UI part PR-S2)

- AC-S47 `takeBack(Stop)`: sends `getNowPlaying`, waits ≤ 2 s (virtual time) for fresh state, sends exactly one
  `stopVideo`, and returns `Open(videoId, playlistId, start)` with `start` = reported position + elapsed playing
  time; `takeBack(LeavePaused)` sends `pause` instead. No state within 2 s → the last state is used.
- AC-S48 Position rules: `Ended` or within the last 5 s → 0; clamped to `0..duration`; unknown duration → the
  reported position. `playlistId` = the sent queue's `listId` iff the TV's `videoId` is in the phone's
  `SenderQueue`, else null. Not `Active`, `!screenOnline` or `videoId == null` → `Failed(NothingPlaying|NotConnected)`
  and nothing is sent.
- AC-S49 A failed or rate-limited TV command still returns `Open(…, tvUpdated = false)`; the connection stays up
  after a take-back.
- AC-S50 UI: **Watch on phone** is enabled only under AC-S48's conditions; the sheet shows the looked-up title and
  **Stop on TV** (default focus, first) / **Leave TV paused** / Cancel; choosing one calls `takeBack` with that value
  and, on `Open`, navigates with `replacePlayer` to `PlayerRoute(videoId, playlistId, start)` (one `PlayerRoute` on
  the stack); `tvUpdated = false` shows the matching notice.
- AC-S51 A relayed (forged) `nowPlaying` alone never opens anything; only the user's tap does (sequence test with a
  relayed state change before and after the tap: the opened video is the one whose title the sheet showed).
- AC-S52 The mini-controller overflow offers the same entry with the same rules.

### 4.5b Background control (PR-S3, Robolectric unless stated)

- AC-S53 The service is started exactly when the sender becomes `Connected(Active)` while an activity is started, with
  `FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE`, and `startForeground` is called within 5 s; it is never started while
  `WaitingForTv`, from the background, from a notification intent, or on a receiver configuration (TV/Desktop
  Koin graph has no sender, test).
- AC-S54 Stop conditions: Disconnect (notification or app), forget, `Idle`/`Lost`/`Unavailable`, 10 min of inactivity
  in the background (each TV state listed in §3.13), and 5 min `Reconnecting`/`!screenOnline` each stop the service
  and release the session; a started activity keeps the connection after the service stops.
- AC-S55 With the service running and no started activity, the bind poll stays open (FakeClock beyond the 10 s
  debounce) and commands from the notification reach the `FakeLoungeServer`.
- AC-S56 Notification content: title/text/large icon equal the remote screen's values; the public version has no
  title; no notification field contains the video ID, screen ID, token, code, device ID or account name (substring
  search with synthetic values); actions are exactly −10 s, Play/Pause, +10 s, Disconnect, all `FLAG_IMMUTABLE` and
  explicit; there is no action that connects, pairs or approves.
- AC-S57 Merged manifest (all variants): compared with `main`, exactly `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS` and one service `RemoteSenderService` with
  `exported="false"`, no intent filter and `foregroundServiceType="connectedDevice"`; still no `WAKE_LOCK`,
  `RECEIVE_BOOT_COMPLETED`, receiver or `MediaSessionService`; `ManifestSecurityRules` and remote-control AC-57 tests
  are updated and pass.
- AC-S58 Service intents: an intent with an unknown action or with extras changes nothing; `…TOGGLE`/`…SEEK_*`/
  `…DISCONNECT` map to `Play|Pause`/`SeekBy(∓10 s)`/`disconnect()`; while not `Active` they send nothing.
- AC-S59 `OPEN_TV_REMOTE` opens `RemoteSenderControlRoute` only while `Connected`; with any extras or data it behaves
  the same and reads nothing.
- AC-S60 MediaSession: available commands are exactly those of the §3.13 table; play/pause and seek back/forward map
  to the sender commands; `setMediaItem`, next, `setDeviceVolume`, seek-to-position are unavailable;
  `DeviceInfo.playbackType == LOCAL`.
- AC-S61 `onConnect` rejects a controller from another package (Media3 test utils) and accepts the media notification
  controller and the app's own controller.
- AC-S62 `POST_NOTIFICATIONS` (API 33+): requested once after the first `Active` connection with the rationale;
  denied → never requested again and the service still starts; API < 33 → no request.
- AC-S63 A notification action while the channel is not bound triggers a reconnect and sends that command after it
  (≤ 10 s, virtual time); a failed reconnect drops it; only the latest command per kind is kept.
- AC-S64 `ForegroundServiceStartNotAllowedException` (simulated) leaves the sender working in the foreground, with a
  log record containing only the exception class name.
- AC-S65 Logging during a background session (notification actions, reconnect, stop) satisfies AC-S28.
- AC-S66 Strings (`remote_sender_notification_*`, the rationale, the channel name) exist in en and ru.

### 4.6 Manual checks (PR-S2 and PR-S3 descriptions, emulators only)

Two emulators on one host network (a phone AVD and a TV AVD, or the phone AVD and Telvy Desktop on the same
machine/LAN): code pairing; DIAL discovery where the emulator network allows multicast (otherwise noted); the TV
prompt appears and nothing plays before Allow; play, pause, seek, ±10, volume, next/previous, Add to TV queue, Stop;
Deny on the TV → the phone ends in `Lost` and Link again prompts again; disconnect/reconnect after backgrounding;
signed-out phone and signed-out TV; `lsof -i`/`ss -tunp` on the host shows no listening socket from the phone app;
Watch on phone with both choices (PR-S2). PR-S3 (phone emulators on API 33, 34 and the current target): notification
and lock-screen controls with the app in the background and with the screen off and on again; notification
permission granted and denied; `adb shell dumpsys activity services tv.telvy` shows the service only while connected
and with type `connectedDevice`; it stops after Disconnect and after the inactivity timeout.
No physical device is used (user rule). Testing against an official YouTube TV app is optional and noted if done.

## 5. §3 security checklist

### 5.1 Plan §3 items

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | Lounge over HTTPS only through `createLoungeHttpClient` (host guard, AC-S26). The only cleartext is the **outbound** DIAL discovery and launch to a validated same-subnet private IPv4 address, required by DIAL; it carries only a one-time random `pairingCode` (AC-S9–AC-S13). No inbound socket on the phone. `network_security_config` unchanged. |
| 3.2 Tokens | Yes | Screen ID, lounge token and per-screen device ID only in `SecureStorage`; unavailable → session-only, no plaintext fallback (AC-S23, AC-S24). |
| 3.3 Auth header isolation | Yes | No `GoogleAuth`, no cookies, no `ctt`, no account data to the Lounge or the TV (AC-S3, AC-S13, AC-S16, AC-S26, AC-S29). |
| 3.4 Backups | Yes | SecureStorage is in `noBackupFilesDir`; nothing in settings exports (AC-S23). |
| 3.5 Android components | Yes | PR-S1/S2: no new component or permission (AC-S27). PR-S3: one **non-exported** `connectedDevice` foreground service without intent filter, started only from the foreground while connected; three permissions (two normal, `POST_NOTIFICATIONS` runtime); no receiver, no exported `MediaSessionService`; immutable explicit PendingIntents; the content-intent action carries no data (AC-S53, AC-S57–AC-S59). MediaSession controllers from other apps are rejected (AC-S61). Routes not deep-linkable (AC-S42). |
| 3.6 Updates | No | The sender cannot reach the updater (AC-S29). |
| 3.7 Remote JS | No | No WebView; Lounge and DIAL data parsed strictly with size limits, XML without DTD/entities (AC-S12, AC-S20). |
| 3.8 Logs | Yes | Redacted identifiers, names never logged, scripted no-leak test (AC-S28). |
| 3.9 Privacy | Yes | Fixed non-identifying sender name; per-TV device IDs (no cross-TV linking, AC-S4); other members' identities not kept (AC-S21); discovery only while the Connect screen is open (AC-S10); background only while connected, with a visible notification, stopped on inactivity (AC-S53, AC-S54); the notification shows only what the remote screen shows, and a private lock-screen version (AC-S56). |
| 3.10 Supply chain | Yes | No new dependency. |
| 3.11 R8 | Yes | New `kotlinx.serialization` models use the existing keep rules (release build in `prePr`). |
| 3.12 DIAL/cast | Yes | The TV side is unchanged: every phone goes through the TV's prompt and cannot bypass Deny (AC-S14, AC-S17); the phone's DIAL use is discovery + launch only, no listener, sockets bound to LAN addresses (AC-S9). |

### 5.2 Threat model (sender side; the receiver's T1–T14 still apply to the TV)

| # | Threat | Mitigation | ACs |
|---|---|---|---|
| S-T1 | The phone gains more than a remote: approves itself, sends D-pad/account/settings commands | Typed command API mapped to the TV allow-list; no approval command exists; the TV gates everything anyway | AC-S15–AC-S17 |
| S-T2 | Malicious LAN device answers SSDP to steer the phone (SSRF to the router admin page, public IP, other ports, redirects) | `LOCATION` host must equal the reply source, same subnet, private IPv4; `Application-URL` same host; no redirects; size/time limits; DIAL client sockets bound to the LAN address | AC-S9, AC-S11, AC-S12 |
| S-T3 | Hostile device description (XXE, billion laughs, huge body, slowloris, spoofed "Telvy" name) | Minimal extractor, DTD/entities rejected, 16 KiB / 5 s limits, V9 name sanitization, name shown as plain text, `ScreenKind` used only for an icon | AC-S12 |
| S-T4 | A fake "TV" on the LAN collects the phone's data | The DIAL launch sends only a random one-time code; the phone then talks only to the Lounge; the fake TV learns nothing about the account | AC-S13 |
| S-T5 | Another lounge member spoofs playback state or tries to drive the phone | Incoming messages are display-only; no navigation, playback, URL or command results from them; other members' IDs/names not kept | AC-S21, AC-S40 |
| S-T6 | Theft of the TV's screen ID / the phone's device ID (logs, backups) → silent control of the TV from anywhere | SecureStorage only, no logs, no export; per-TV device IDs; the TV's Forget/Deny/Reset revokes | AC-S4, AC-S23, AC-S28 |
| S-T7 | Phone account leaks to the TV (`ctt`, cookies) | Never sent | AC-S3, AC-S16, AC-S26 |
| S-T8 | The phone floods the TV or the Lounge (button mashing, slider drags, polling) | Sender rate limits equal to the receiver's, slider coalescing, bounded polling and backoff | AC-S6, AC-S13, AC-S18, AC-S19 |
| S-T9 | Code brute force against other people's TVs | 12-digit codes, codes expire on the TV (4 min); the phone limits `get_screen` by code to 1 per 3 s and 10 per 10 min; and pairing still needs approval on the TV | AC-S1 |
| S-T10 | Silent always-on discovery or listening on hostile networks | Discovery only while the Connect screen is visible, ≤ 30 s, no listener; the background service only keeps an existing connection and stops on inactivity | AC-S8, AC-S10, AC-S54 |
| S-T11 | Another app drives the TV through the phone (MediaSession controller, notification listener, intents to the service or activity) | Session `onConnect` allow-list, restricted player commands, non-exported service, explicit immutable PendingIntents, the activity action carries no data and only opens the remote screen; every path goes through `RemoteSender.send` (allow-list, `Active`, rate limits) | AC-S58–AC-S61 |
| S-T12 | Notification or lock screen leaks secrets or viewing data | Only the title/TV name the user already sees, private lock-screen version, no identifiers | AC-S56 |
| S-T13 | Pairing or approval from the notification / lock screen | No such action or command exists; the service is never started before `Active` | AC-S53, AC-S56, AC-S58 |
| S-T14 | Forged TV state opens content on the phone ("Watch on phone") | Only on the user's tap, title shown first, validated `VideoId` in Telvy's player, no URLs | AC-S50, AC-S51 |
| S-T15 | Battery drain from a forgotten background connection | Inactivity and reconnect timeouts, no wake/Wi-Fi lock, `START_NOT_STICKY` | AC-S54 |

Residual risks (accepted): the Lounge is an undocumented Google API (as for the receiver); DIAL is cleartext and
unauthenticated by design (only a one-time code crosses the LAN, and the TV still prompts); a phone that holds a TV's
screen ID can rejoin it until the TV forgets/denies it or resets pairing (the same property the official YouTube app
has).

## 6. Dependencies

### 6.1 Upstream (merged)

`remote-control` PR-R1/PR-R2 (`:data:remote*`, `:feature:remote`, `LanSockets`, `LanInterfaces`, framing,
validation, rate limiter, `AppVisibility`, `FakeLoungeServer`), `features-public` (player, Video screen,
`PlaylistCursor`), `player-overlay-restyle` (Phone `OVERLAY_TOP`), `video-card-menu` (item menus),
`screens-restyle` (`TelvySheet`, `TelvyDialog`, notices), `navigation-restyle` (phone bottom bar),
`core-modules` (`SecureStorage`, `Redactor`, `DispatcherProvider`).

### 6.2 Changes to other modules and specs (additive)

| Module / spec | Change |
|---|---|
| `:data:remote-api` | `tv.telvy.data.remote.api.sender` (§3.1) |
| `:data:remote` | Sender package, `DialDiscovery`, two `LanSockets` factory methods + `LanSocketKind` entries (§3.2–§3.4) |
| `:data:remote-testing` | Remote-side `FakeLoungeServer` API, `FakeRemoteSender`, `FakeDialScreen`, sender fixtures (§3.10) |
| `:tools:detekt-rules` | `LanSocketApi` also reports `java.net.Socket` construction outside `LanSockets.kt` in the main source sets of `:data:remote` (AC-S9; test helpers that talk to the receiver's server are not covered) |
| `:feature:remote` | Sender UI (§3.7); depends on `:data:youtube-api` for the now-playing title lookup (§3.5) |
| `:feature:player-ui`, `:feature:video`, `:feature:home`, `:feature:search`, `:feature:playlist`, `:feature:library` | Optional slots / menu actions (§3.8) |
| `:feature:settings` | `SettingsSection.LinkedTvs`, slot, `Confirmation.ForgetAllTvs` (§3.11) |
| `:core:navigation` | Two routes (§3.9) |
| `:core:resources` | `remote_sender_*` strings |
| `:core:ui` | PR-S2: `LocalVideoMenuActions` (extra video card menu entries, §3.8) and the icons Cast, CastConnected, Stop, VolumeUp, VolumeOff, MoreVert, Tv (Material Symbols) |
| `:core:common` | `Redactor` params if missing (§3.9) |
| `:app:shared`, `:app:android` | `remoteSenderModule`, `AppVisibility`/`SenderKeepAlive`, slots, mini-controller, Watch on phone navigation (PR-S2); `RemoteSenderService`, `RemoteTvSession`/`RemoteTvPlayer`, notification channel, `OPEN_TV_REMOTE` handling, `media3-session` dependency in `:app:shared` `androidMain` (existing catalog entry), manifest additions (PR-S3) |
| `build-logic` `ManifestSecurityRules` | Three `AllowedPermissions` entries with justifications (PR-S3) |
| `remote-control.md` | §1/§2 cross-reference, §3.6 manifest note, AC-57 amendment, §7 decision 17 (this PR) |
| `fixtures/README.md` | "Sender side" section (PR-S1) |

### 6.3 Implementation PRs

1. **PR-S1** — data layer: `RemoteSender` API (incl. `takeBack`), Lounge remote client, DIAL discovery client, store,
   fakes, recorded sender fixtures, receiver round-trip tests (AC-S1…AC-S30, AC-S47–AC-S49). No UI.
2. **PR-S2** — phone UI and integration: Connect/remote screens, mini-controller, cast button, Video screen button,
   item-menu entries, Watch on phone, Settings section, Koin wiring, manual checks (AC-S31…AC-S46, AC-S50–AC-S52).
   No manifest change.
3. **PR-S3** — background control: `RemoteSenderService`, notification, MediaSession, notification permission,
   manifest and `ManifestSecurityRules` changes, remote-control AC-57 test update, manual checks (AC-S53…AC-S66).

## 7. Resolved decisions

1. **Transport.** — **Decision (user, 2026-12-02):** (A) Telvy phone as a YouTube Lounge remote (§1.1); no custom
   protocol, no Cast SDK. The TV side is reused unchanged.
2. **Desktop as a sender?** — **Decision (user):** later (§8 Q8). The data layer is common code, so a Desktop UI is a
   small follow-up.
3. **Is the phone special for a Telvy TV?** — **Decision:** no. A Telvy TV treats a Telvy phone like any remote:
   prompt, P1–P11, no trust shortcut by `app`, name or `ScreenKind`. Anything else would let any sender claim to be
   Telvy (remote-control §7 decision 17).
4. **Background control.** — **Decision (user, §8 Q4):** now, as PR-S3: media-style notification with play/pause,
   ±10 s and Disconnect, plus lock-screen controls through a MediaSession, while connected (§3.13).
5. **Foreground-service type.** — **Decision:** `connectedDevice` (controlling an external device over the network),
   prerequisite satisfied by the existing `CHANGE_WIFI_MULTICAST_STATE`; not `mediaPlayback`, since the phone plays
   nothing. Fallback to `mediaPlayback` only with a spec update if Play's declaration review requires it.
6. **Swipe from Recents.** — **Decision:** the background connection continues (like cast senders); Disconnect in the
   notification or the inactivity rule ends it (§3.13).
7. **Watch on phone.** — **Decision (user, §8 Q7):** now, in PR-S2: continue on the phone from the TV's position,
   then **Stop on TV** or **Leave TV paused**, chosen each time (§3.12).

## 8. Open questions — all closed (user, 2026-12-02)

1. **Q1 Off-by-default switch for the sender on phones?** **Closed: no switch**; the cast button is visible on phones
   from the start (the sender only makes outbound requests on a user action).
2. **Q2 Use `additionalData` `screenId` from official YouTube TV apps?** **Closed: no**; always pair with a one-time
   `pairingCode` (§3.4).
3. **Q3 Sender name shown in the TV prompt.** **Closed:** fixed "Telvy (Android)", not localized, no model or user
   name (§3.3).
4. **Q4 Control while the phone is in the background / screen off.** **Closed — changed from the draft
   recommendation:** now. Media-style notification (play/pause, ±10 s, Disconnect) and lock-screen controls
   (MediaSession) while connected; `connectedDevice` foreground service, `POST_NOTIFICATIONS`,
   `FOREGROUND_SERVICE_CONNECTED_DEVICE`; stops on disconnect or inactivity; no identifiers in the notification and no
   pairing/approval from it (§3.13, PR-S3).
5. **Q5 SecureStorage unavailable on the phone.** **Closed:** session-only connections, nothing remembered (§3.6).
6. **Q6 Android local-network permission.** **Closed:** requested only when a Wi-Fi search starts; code entry never
   needs it (§3.4).
7. **Q7 "Take back to phone".** **Closed — changed from the draft recommendation:** now. "Watch on phone" continues
   the TV's video on the phone from the same position, then stops the TV or leaves it paused (the user chooses,
   §3.12, PR-S2).
8. **Q8 Desktop sender.** **Closed:** later (§7 decision 2).
9. **Q9 Mini-controller on non-top-level screens.** **Closed:** top-level screens only (§3.7).
10. **Q10 Playlist context.** **Closed:** send up to 200 loaded entries plus `listId` (§3.5).
