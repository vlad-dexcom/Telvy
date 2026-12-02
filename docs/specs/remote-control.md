# Spec: remote-control

Task `remote-control` (P2) from [`telvy-plan.md`](../../telvy-plan.md) §7 ("DIAL + YouTube Lounge pairing, LAN only,
confirmation on the device, off by default"), with the security requirements of plan §3 item 12 ("binding only to a
LAN interface, explicit pairing confirmation on the TV, off by default, pairing token in SecureStorage"). Depends on
`library` ([spec](library.md)); also uses `player-api` ([spec](player-api.md)), `features-public`
([spec](features-public.md), player-ui), `auth` ([spec](auth.md)), `core-modules` ([spec](core-modules.md)) and
`settings-feature` ([spec](settings-feature.md)).
Status: **accepted** (decisions in §7). The implementation PRs must reference the
acceptance-criteria IDs (`AC-n`) below in test names/KDoc and in their descriptions.

## 1. Goal

Let a user control playback on Telvy from the official YouTube mobile app ("Cast" / "Watch on TV" and "Link with TV
code"), the way a YouTube TV screen is controlled, without giving anyone on the network or on the internet more power
than "play this public video, pause, seek, change the volume, skip".

Two transports, one control channel:

| Part | What it does | Where it talks |
|---|---|---|
| **YouTube Lounge** (screen side) | Telvy registers as a *screen* (`screen_id`), keeps a *lounge token*, and holds a long-poll *bind* channel to YouTube. The phone app sends commands to the lounge; YouTube relays them to Telvy; Telvy reports its state back. | Outbound HTTPS to `www.youtube.com/api/lounge/*` only |
| **Link with TV code** | Telvy asks the Lounge for a 12-digit pairing code and shows it; the user types it on the phone. | Lounge (HTTPS) |
| **DIAL discovery** (optional sub-feature) | SSDP responder + DIAL REST app endpoint so the phone on the same Wi-Fi shows Telvy in its Cast list. The phone's `POST /apps/YouTube` carries a one-time `pairingCode` that Telvy registers with the Lounge. | Inbound, LAN only: UDP 1900 multicast + one HTTP listener bound to the LAN address |

Receivers: **Android TV** and **Desktop** (§7 decision 1). Android phones/tablets are not receivers; they can be
**senders** (Telvy on the phone as a Lounge remote), specified in [remote-sender](remote-sender.md) (§7 decision 17).

Supported remote commands (allow-list, §3.3): play a video or a queue of videos, update the queue, play, pause, seek,
volume and mute, next, previous, stop. Telvy reports now-playing, play state, position, volume and has-previous/next.

Security model in one paragraph: the feature is **off by default** (`remote_control_enabled = false`) and cannot be
turned on by an imported settings file. All pairing secrets (`screen_id`, lounge token, approved remotes) live only
in `SecureStorage`; if it is unavailable the feature cannot be enabled. The DIAL listener binds only to private LAN
IPv4 addresses, never to the wildcard address, accepts only same-subnet peers, checks `Host` and `Origin`, never
exposes the `screen_id`, and is rate limited; the SSDP socket is bound to the multicast group address, never the
wildcard, and Windows Desktop has no DIAL discovery at all. Every **new** remote device must be approved on the Telvy
screen before any command is executed; while an unapproved device is in the lounge, all commands are ignored. Device
IDs are chosen by senders and visible to other lounge members, so a known ID alone never skips the prompt after a new
pairing registration or after any unapproved join, and Deny rotates the screen identity (§3.4). Commands are parsed
strictly, validated, rate limited, and can never touch accounts, settings, updates, sign-in or anything except the
player. Logs never contain screen IDs, tokens, pairing codes, session IDs, device IDs, device names or IP addresses.

The feature runs only while Telvy is in the foreground (Android: no foreground service, no wake lock; Desktop: while
the app runs) (§7 decision 2).

All new modules use the existing conventions (`telvy.kmp.library`, `telvy.compose` for UI, `explicitApi()`), packages
`tv.telvy.data.remote.*` and `tv.telvy.feature.remote`. Cross-cutting requirements from features-public §1 apply:
every string comes from `:core:resources` (en + ru, prefix `remote_*`), focus uses only the designsystem
FocusSystem, feature modules depend only on `:core:*`, `:data:*-api` and `:player:api` (`verifyFeatureDependencies`).

## 2. Out of scope

- **Android phones and tablets as receivers**, and Google Cast sending from Telvy (to a Chromecast). Google Cast
  (CASTV2 / Cast SDK receiver) is not implemented; only DIAL + Lounge. *Amended:* Telvy on a phone acting as a Lounge
  **remote** for a Telvy (or YouTube) screen is a separate task, [remote-sender](remote-sender.md); it changes nothing
  in this spec's receiver (§7 decision 17).
- **Background operation on Android**: no foreground service, no `WAKE_LOCK`, no boot receiver, no starting an
  activity from the background (§7 decision 2). Remote control works while a Telvy activity is started.
- **Using the phone user's YouTube credentials.** The `ctt` (credential transfer token) and any other credential-like
  parameter sent by the phone are dropped unread. Playback uses Telvy's own active account (or guest) exactly as if
  the user had opened the video on the TV. Private/unlisted videos that only the phone's account can see fail with the
  normal player error.
- **Account switching, sign-in/out, settings changes, update installation, opening arbitrary URLs/deep links, D-pad
  injection (`dpadCommand`), voice commands (`voiceCommand`), subtitle/audio-track/quality/speed changes, autoplay-mode
  changes, live chat, and any other command not in §3.3.** They are ignored (and counted, §3.3).
- System (OS) volume. `setVolume` changes the player volume only (`PlayerController.setVolume`), not the TV or
  Desktop master volume.
- A persistent cross-restart remote queue. The queue lives in memory for the current remote session.
- IPv6 LAN binding and DIAL over IPv6 (§7 decision 6). Lounge traffic may use IPv6 like any other HTTPS request.
- DIAL apps other than `YouTube`; DIAL `allowStop` / `DELETE` of a running instance (Telvy answers but never stops
  itself, §3.6).
- Wake-on-LAN, UPnP AV/DLNA MediaRenderer, mDNS/Bonjour advertisement.
- Showing the phone's queue as a UI list on the TV (the player shows "Up next" as today, §3.7).
- Changing `:core:network`'s client rules (HTTPS-only) — the Lounge client uses them unchanged.

## 3. Public interfaces

New modules:

| Module | Source sets | Contents |
|---|---|---|
| `:data:remote-api` | `commonMain` | Interfaces and models below (§3.1–§3.2) |
| `:data:remote` | `commonMain` (Lounge, command validation, pairing policy, rate limiters — pure Kotlin + Ktor client); `jvmCommonMain` shared by `androidMain` + `desktopMain` (SSDP, DIAL HTTP, interface selection); `androidMain` (multicast lock, network callback) | Implementation |
| `:data:remote-testing` | `commonMain` (+ `jvmCommonMain` for the LAN test harness) | `FakeLoungeServer`, `FakeRemoteControl`, `FakeRemotePlaybackHub`, recorded fixtures (§3.10) |
| `:feature:remote` | `commonMain` | Pairing prompt, connected notice, link-code screen and the "Remote control" settings section content (§3.8) |

### 3.1 `:data:remote-api` — control surface (package `tv.telvy.data.remote.api`)

```kotlin
/** Process-wide singleton. Starts/stops itself from settings + foreground state (§3.5); never throws to callers. */
public interface RemoteControl {
    public val state: StateFlow<RemoteControlState>

    /** Pending approvals, oldest first, at most [MAX_PENDING_REQUESTS]. Shown by the pairing prompt (§3.8). */
    public val pairingRequests: StateFlow<List<PairingRequest>>

    /** Approve: the device is stored in the approved list (SecureStorage) and commands are unblocked (§3.4). */
    public suspend fun approve(requestId: PairingRequestId): RemoteResult

    /**
     * Deny (§3.4 rule P8): the device ID is added to the persistent denied list, and the screen identity is rotated
     * (new screen ID, lounge token and lounge device ID; approved list, registration counter and taint cleared), which
     * disconnects every remote. Approved phones have to link again.
     */
    public suspend fun deny(requestId: PairingRequestId): RemoteResult

    /** Back / 60 s timeout on the prompt (§3.4 rule P9): commands stay blocked while the device is connected. */
    public suspend fun dismiss(requestId: PairingRequestId): RemoteResult

    /** Fetches a fresh "Link with TV code" while the caller collects; completes when the collector cancels. */
    public fun linkCodes(): Flow<LinkCodeState>

    public suspend fun forgetDevice(id: RemoteDeviceId): RemoteResult

    /** Deletes all pairing data (incl. the denied list) from SecureStorage; a new screen identity on next start. */
    public suspend fun resetPairing(): RemoteResult

    public companion object {
        public const val MAX_PENDING_REQUESTS: Int = 3
        public const val MAX_APPROVED_DEVICES: Int = 16
    }
}

public sealed interface RemoteControlState {
    public data object Disabled : RemoteControlState                // setting off (default)
    public data class Unavailable(val reason: UnavailableReason) : RemoteControlState
    public data object Paused : RemoteControlState                  // enabled, app in background (§3.5)
    public data object Starting : RemoteControlState
    public data class Running(
        val lounge: LoungeStatus,
        val discovery: DiscoveryStatus,
        val connected: List<RemoteDevice>,   // devices currently in the lounge
        val approved: List<RemoteDevice>,    // persisted approvals
        val commandsBlocked: Boolean,        // true while any connected device is not approved (§3.4)
        val tainted: Boolean,                // an unapproved device joined this screen identity (§3.4 P4)
    ) : RemoteControlState
}

public enum class UnavailableReason { NotAReceiver, SecureStorageUnavailable }
public enum class LoungeStatus { Connecting, Connected, Reconnecting, Offline }
public enum class DiscoveryStatus { Off, UnsupportedPlatform, NoLanInterface, Advertising, Error }

public data class RemoteDevice(
    val id: RemoteDeviceId,
    /** Sanitized display name (§3.3 rule V9); untrusted, shown as text only. */
    val name: String,
    val kind: RemoteDeviceKind,
) { override fun toString(): String = "RemoteDevice(kind=$kind)" }  // no id/name in logs

@JvmInline public value class RemoteDeviceId(public val value: String) { override fun toString(): String = "RemoteDeviceId(***)" }
public enum class RemoteDeviceKind { Phone, Tablet, Desktop, Unknown }

public data class PairingRequest(
    val id: PairingRequestId,
    val device: RemoteDevice,
    val via: PairingVia,
    /** The joining device uses an ID from the approved list; the prompt shows a spoofing warning (§3.8). */
    val claimsApprovedId: Boolean,
)
@JvmInline public value class PairingRequestId(public val value: String)
public enum class PairingVia { Discovery, LinkCode, Unknown }

public sealed interface LinkCodeState {
    public data object Loading : LinkCodeState
    /** 12 digits, displayed grouped "123 456 789 012"; refreshed before [expiresAt]. */
    public data class Code(val digits: String, val expiresAt: Instant) : LinkCodeState {
        override fun toString(): String = "Code(***)"
    }
    public data class Failed(val error: RemoteError) : LinkCodeState
}

public sealed interface RemoteResult {
    public data object Ok : RemoteResult
    public data class Failed(val error: RemoteError) : RemoteResult
}

public enum class RemoteError { Network, SecureStorageUnavailable, NotRunning, NotFound, RateLimited, Protocol }
```

### 3.2 `:data:remote-api` — playback bridge (package `tv.telvy.data.remote.api`)

The player is route-scoped (`PlayerViewModel` per `PlayerRoute` entry, features-public §3.7), so remote commands reach
it through a hub that the current player registers with, and new videos are started by navigation (§3.7).

```kotlin
/** Validated, approved, rate-limited commands only (§3.3, §3.4). */
public sealed interface RemoteCommand {
    /** `setPlaylist` / `setVideo`: start [queue] at its current index from [start]. */
    public data class PlayQueue(val queue: RemoteQueue, val start: Duration) : RemoteCommand
    /** `updatePlaylist`: replace the queue, keep the current video playing. */
    public data class UpdateQueue(val queue: RemoteQueue) : RemoteCommand
    public data object Play : RemoteCommand
    public data object Pause : RemoteCommand
    public data class SeekTo(val position: Duration) : RemoteCommand
    /** [volume] 0..100; [muted] null when the remote did not send it. */
    public data class SetVolume(val volume: Int, val muted: Boolean?) : RemoteCommand
    public data object Next : RemoteCommand
    public data object Previous : RemoteCommand
    public data object Stop : RemoteCommand
}

/** Immutable, validated queue; construct only through [of]. */
public class RemoteQueue private constructor(
    public val videoIds: List<VideoId>,
    public val currentIndex: Int,
    public val playlistId: PlaylistId?,
) {
    public val current: VideoId get() = videoIds[currentIndex]
    public fun next(): VideoId? ; public fun previous(): VideoId?
    public fun moveTo(videoId: VideoId): RemoteQueue?
    public companion object {
        public const val MAX_SIZE: Int = 200
        /** Null if empty, larger than [MAX_SIZE], any ID invalid, or [currentIndex] out of range (§3.3 V2–V4). */
        public fun of(videoIds: List<VideoId>, currentIndex: Int, playlistId: PlaylistId?): RemoteQueue?
    }
}

public interface RemotePlaybackHub {
    /** Commands for the app coordinator (§3.7). Hot, no replay, buffer 16, DROP_OLDEST. */
    public val commands: SharedFlow<RemoteCommand>
    /** The current remote queue, or null when no remote session started playback. */
    public val queue: StateFlow<RemoteQueue?>
    /** Called by the coordinator after it navigated for Next/Previous/end-of-video. */
    public fun moveTo(videoId: VideoId)

    /** The player on screen registers itself; the last registration wins; [Registration.close] unregisters. */
    public fun register(target: RemotePlaybackTarget): Registration
    public fun interface Registration : AutoCloseable
}

/** Implemented by an adapter around the route's PlayerViewModel (§3.7). Main thread only. */
public interface RemotePlaybackTarget {
    public val status: StateFlow<RemotePlaybackStatus>
    public fun play()
    public fun pause()
    public fun seekTo(position: Duration)
    public fun setVolume(volume: Float)   // 0f..1f, player volume
    public fun stop()
}

public data class RemotePlaybackStatus(
    val videoId: VideoId?,
    val state: RemotePlayState,
    val position: Duration,
    val duration: Duration?,
    val buffered: Duration,
    val volume: Int,          // 0..100
    val muted: Boolean,
)

public enum class RemotePlayState { Unstarted, Playing, Paused, Buffering, Ended, Idle }

/** Foreground signal bound by :app:shared (§3.5). */
public interface AppVisibility { public val isForeground: StateFlow<Boolean> }
```

### 3.3 Lounge protocol and command validation (`:data:remote`, `commonMain`, internal)

Endpoints, all `https://www.youtube.com/api/lounge/…`, called through a dedicated client (§3.9):

| Purpose | Request | Notes |
|---|---|---|
| New screen identity | `GET pairing/generate_screen_id` | Body is the screen ID (plain text); validated by V1 |
| Lounge token | `POST pairing/get_lounge_token_batch` form `screen_ids=<id>` | JSON `screens[0].{screenId, loungeToken, expiration}`; refreshed 1 h before `expiration` and on HTTP 401/403 from `bind` |
| Link code | `POST pairing/get_pairing_code?ctx=pair` form `access_type=permanent, app, lounge_token, screen_id, screen_name, device_id` | Body: 12 digits (V7); new code every 4 min while displayed |
| DIAL launch registration | `POST pairing/register_pairing_code` form `access_type=permanent, app, pairing_code, screen_id, screen_name, device_id` | Only from a DIAL POST that passed §3.6 |
| Bind channel | `POST bc/bind?RID=…&VER=8&CVER=1&device=LOUNGE_SCREEN&id=<device_id>&name=<screen_name>&app=…&theme=cl&capabilities=…&loungeIdToken=…` then long-poll `GET bc/bind?…&SID=…&gsessionid=…&AID=…&RID=rpc&CI=0&TYPE=xmlhttp` | Outgoing messages are `POST bc/bind` with `count`, `ofs`, `req<N>_*` form fields. `AID` = last processed incoming array ID; `RID` increments per outgoing POST |

Exact query values (`app`, `capabilities`, `mdxVersion`, `theme`) are taken from recorded fixtures (§3.10) and are
constants in code (not settings, not remote config): `app=lb-v4`, `theme=cl`, `mdxVersion=2`, `VER=8`, `v=2`, `t=1`
and `capabilities=dsp` only (the Lounge adds `que,mus` itself; `mic` and `dpa` are not advertised because voice and
D-pad commands are not supported). Recorded facts: the chunk length counts bytes after the length line including the
trailing `\n`; `register_pairing_code` answers `200` with an empty body even for an unknown code (so a "successful"
registration means any 2xx); an unknown `SID` gets `410`; an invalid `loungeIdToken` gets `401` with an HTML body that
echoes the token, so Lounge response bodies are never kept, logged or put into exception messages. `screen_name` and `device_id` are defined in §7 decision 4.

**Channel framing.** The bind response is a stream of chunks `<decimal byte length>\n<JSON array>`. Parser limits: the
length line ≤ 8 digits and ≤ 65 536; JSON depth ≤ 16; strict `kotlinx.serialization` parsing of each command's
`args` into a per-command data class (`ignoreUnknownKeys = true` for the outer array only, because YouTube adds
fields; unknown *commands* are ignored). A chunk that violates a limit ends the poll and reconnects with backoff
(1 s, 2 s, 4 s … max 60 s, ±20 % jitter); after 5 consecutive protocol errors the lounge goes `Offline` until the
next foreground or settings change. `400 Unknown SID` / `404` / `410` → new bind session (same screen, same token).

**Command allow-list** (everything else is ignored, counted in `ignoredCommands` and logged at debug as the command
*name* only):

| Lounge command | Maps to | Validation |
|---|---|---|
| `setPlaylist`, `setVideo` | `PlayQueue` | V2 `videoId`/`videoIds`, V3 `currentIndex`, V4 `listId`, V5 `currentTime`; `ctt`, `params`, `playerParams`, `audioOnly`, `prioritizeMobileSenderPlaybackStateOnConnection` and any other field are dropped |
| `updatePlaylist` | `UpdateQueue` | V2–V4; if the current video is not in the new list, the queue is replaced but playback continues |
| `play`, `pause`, `next`, `previous`, `stopVideo` | `Play`/`Pause`/`Next`/`Previous`/`Stop` | No arguments read |
| `seekTo` | `SeekTo` | V5 `newTime` |
| `setVolume` | `SetVolume` | V6 `volume`, `muted` |
| `getNowPlaying`, `getVolume` | Answered from the last `RemotePlaybackStatus` (no command emitted) | — |
| `remoteConnected`, `remoteDisconnected`, `loungeStatus` | Pairing policy (§3.4) | V8 device id, V9 name, V10 device count |
| `noop`, `c`, `S` (session control) | Channel bookkeeping | — |

Validation rules:

- **V1** Screen ID: `[A-Za-z0-9_-]{8,128}`; lounge token: printable ASCII, 16..1024 chars; anything else is a
  protocol error and nothing is stored.
- **V2** Video IDs through `VideoId.parseOrNull`; `videoIds` is a comma-separated list of at most
  `RemoteQueue.MAX_SIZE` IDs; any invalid ID rejects the whole command.
- **V3** `currentIndex`: integer, `0 ≤ i < size`; missing → index of `videoId` in `videoIds`, else 0.
- **V4** `listId`: `PlaylistId.parseOrNull`; invalid → null (the queue still plays, like an invalid route playlist).
- **V5** Times: decimal seconds, finite, `0 ≤ t ≤ 86 400`; out of range rejects the command.
- **V6** `volume`: integer 0..100; `muted`: `"true"`/`"false"` only.
- **V7** Link code: exactly 12 ASCII digits.
- **V8** Remote device ID: `[A-Za-z0-9_-]{1,128}`; a device without a valid ID is treated as unapproved.
- **V9** Device name: Unicode NFC, control/format characters (`Cc`, `Cf`, incl. bidi overrides) removed, trimmed,
  max 40 code points; an empty result stays empty and the UI shows the localized "Unknown device". Shown only as plain
  text.
- **V10** At most 16 devices are tracked per lounge session; more → `commandsBlocked` stays true until the count drops.

**Rate limits** (token buckets, injected clock): incoming commands 10/s, burst 20, excess dropped (`getNowPlaying` and
`getVolume` count too, since each answer is an outgoing POST); `PlayQueue` / `UpdateQueue` 1/s, burst 3;
`remoteConnected` handling 1 prompt per device per 60 s and at most `MAX_PENDING_REQUESTS` pending; link-code requests
1 per 30 s, failed attempts included; `register_pairing_code` 1 per 5 s and 20 per hour. The lounge token is refreshed
1 h before `expiration`, checked before every poll.
Outgoing state: `onStateChange`/`nowPlaying` on every change (coalesced to ≤ 4/s) plus a position report every 5 s
while playing.

**Outgoing messages**: `nowPlaying` (`videoId`, `currentTime`, `duration`, `state`, `listId`, `currentIndex`,
`loadedTime`), `onStateChange` (`currentTime`, `duration`, `state`, `loadedTime`), `onVolumeChanged` (`volume`,
`muted`), `onHasPreviousNextChanged` (`hasPrevious`, `hasNext`). `state` codes: Unstarted `-1`, Ended `0`, Playing `1`,
Paused `2`, Buffering `3`, Idle `0` with empty `videoId` (codes confirmed against fixtures). Nothing else about the
device, the account, history or settings is ever sent.

### 3.4 Pairing policy (`:data:remote`, `commonMain`, internal, pure)

Two facts shape this policy:

- The Lounge does not tell the screen *which* remote sent a command, so approval gates the whole lounge.
- The remote device ID is **chosen by the sender**, and lounge members may see other members' devices in
  `loungeStatus`. This spec assumes the worst case (IDs and names visible to every member). PR-R1 records
  `loungeStatus` / `remoteConnected` fixtures from the current Android and iOS YouTube apps and documents in the
  fixture README which device fields members see; the rules below do not depend on the answer. An ID is therefore
  only a hint, never proof of identity. Once a sender has joined a screen's lounge its pairing is permanent
  (`access_type=permanent`), so it can rejoin later without a new registration; only rotating the screen identity
  removes it.

Persistent state per screen identity, in `SecureStorage` (`remote.approved_devices`, one JSON value ≤ 4 KiB): the
approved list (≤ 16), `pendingRegistrations` (0..20) and `tainted` (boolean). The denied list
(`remote.denied_devices`, ≤ 32 IDs, oldest dropped) survives identity rotation and is cleared only by the user's
**Reset pairing** in Settings. Both lists also drop their oldest entries when the value would exceed 4 KiB (a device
ID may have 128 characters and a name 40 code points, so 16/32 entries do not always fit). The screen identity is
`remote.screen_id` plus `remote.device_id` (the lounge `device_id`), and the token `remote.lounge_token`
(`{token, expiration}`).

Rules:

- **P1 Tracking.** The set of devices in the lounge comes from the `loungeStatus` of a **bind-open response** (the
  `POST bc/bind` without `SID` that starts a bind session; full list, authoritative), plus additions from
  `remoteConnected` and from any later `loungeStatus`. A *join* is a device ID appearing in that set. The PR-R2
  recordings showed that the Lounge relays a sender's `loungeStatus`, `remoteConnected` and `remoteDisconnected`
  (with any fields, e.g. `queueId`) to the screen verbatim, without sender attribution, on the long poll; it never
  put a relayed message into a bind-open response, which the Lounge server writes itself (§7 decision 16).
  Therefore only the bind-open `loungeStatus` removes members. A `remoteDisconnected`, or a later `loungeStatus` that
  no longer lists a member (or lists it fewer times), removes nobody: it only makes the screen open a new bind
  session (at once, then at most one requested re-bind per 3 s), whose open response is authoritative. A later
  `loungeStatus` still adds the devices it lists (adding can only block more). Tracking fails
  closed: a `loungeStatus` whose `devices` list is missing, unparsable or too long, or has any entry that does not
  decode, is rejected as a whole (current members are kept); a bind-open response without a valid `loungeStatus`
  keeps the session blocked (P6) and the screen re-binds. Exactly **one** entry with this screen's own lounge
  `device_id` is excluded. Members can read that ID from `loungeStatus`, so any further entry with it, and any
  `remoteConnected` carrying it, is an impostor: tracked under a fixed key without a usable ID, never prompted or
  approvable, tainting (P4) and blocking (P6) while present; the `type` field (the `device=` value a sender chooses when it binds) is never trusted, so a
  sender binding as `LOUNGE_SCREEN` is tracked like any other member. Joins are counted per ID (one leave cannot hide a
  second session with the same ID); a device without a valid ID gets its own key per join and leaves only through a
  bind-open `loungeStatus`; joins beyond the internal tracking cap block until a valid bind-open `loungeStatus`.
- **P2 Registration counter.** Every successful pairing registration (an accepted DIAL `POST /apps/YouTube` whose
  `register_pairing_code` succeeded, and every link-code display session, i.e. one `linkCodes()` collection that
  obtained at least one new code from `get_pairing_code`) increments `pendingRegistrations` (capped at 20). The
  4-minute refreshes of a displayed code and a second collector reusing the cached code do not increment it again, so
  the counter cannot run away while the code screen stays open (PR-R1 review). The new value is persisted before the
  HTTP `201` is sent or the code is shown. For DIAL the increment is persisted **before** `register_pairing_code` is
  called and taken back if that call fails, so there is no window in which a registered sender meets a zero counter.
- **P3 Silent joins.** A join of an approved ID produces **no** prompt (only the non-modal notice, §3.8) only if, at
  the moment of the join, `pendingRegistrations == 0` **and** `tainted == false` **and** no other unapproved, pending,
  dismissed or denied device is in the lounge. Otherwise it produces a `PairingRequest` with `claimsApprovedId = true`.
- **P4 Unknown joins.** A join of an ID that is neither approved nor denied produces a `PairingRequest` (subject to
  §3.3 rate limits) and sets `tainted = true` (persisted before the request is emitted), so that a later rejoin under a
  copied approved ID is prompted too (P3).
- **P5 Denied IDs.** A join of an ID in the denied list produces no prompt; `commandsBlocked` is true while it is in
  the lounge.
- **P6 Blocking.** `commandsBlocked` is true while any device in the lounge is not a silent approved join (P3), has a
  pending request, was dismissed, or is denied, and from the start of every bind session until the valid
  `loungeStatus` of its bind-open response has been processed (P1). While it is true, **every** incoming command except channel bookkeeping and
  device tracking is dropped (including `getNowPlaying`/`getVolume` and commands that approved remotes may have
  sent), and no playback state is reported to the lounge; a fresh `nowPlaying` follows when blocking ends.
- **P7 Allow** adds or refreshes `{id, name, kind, approvedAt}` in the approved list (oldest removed beyond
  `MAX_APPROVED_DEVICES`), decrements `pendingRegistrations` by one (not below 0), and recomputes `commandsBlocked`.
  It clears `tainted` if, at that moment, no other unapproved device is in the lounge (no other pending, dismissed,
  denied, ID-less or untracked member, and the session's member list is known); otherwise `tainted` stays (§7
  decision 15).
- **Persistence order (P2, P4, P7–P10).** Every policy change that touches the persisted state is computed, written
  to `SecureStorage`, and only then committed and acted on (request emitted, commands unblocked, `201` sent, code
  shown). If the write fails, the change is rolled back in memory and the runtime stops as
  `Unavailable(SecureStorageUnavailable)` (§3.5); it never retries with an unpersisted state.
- **P8 Deny** adds the ID to the denied list and **rotates the screen identity**: the bind channel is closed; a new
  screen ID, lounge token and lounge `device_id` are created; the approved list, `pendingRegistrations` and `tainted`
  are reset. Every remote is out, including the denied one, which held a permanent pairing to the old screen.
  Approved phones link again. This is the only way to evict a lounge member.
- **P9 Dismiss** (Back, or 60 s without input) keeps the device blocked while it is connected and keeps
  `tainted = true`, without rotation (so an attacker cannot force repeated rotations while nobody is watching). The
  Settings section then shows "An unrecognized device tried to connect" with **Reset pairing** as the recommended
  action.
- **P10 Reset pairing** (Settings, with confirmation) = the P8 rotation plus clearing the denied list.
- **P11** There is no other way to approve a device: no auto-approve, no settings key, no remote command, no "trust
  this network" option.

Accepted consequences: phones that cast through the Cast button (DIAL) are prompted on every DIAL launch, because
each launch is a new registration. The first pairing of a phone is an unknown join and taints the identity (P4); if
the user allows it while no other unapproved device is present, the taint is cleared (P7), so later rejoins of that
phone through its existing link, with no new registration, are silent. If another unapproved device was present at
that approval (or has joined since), the identity stays tainted and every approved phone is prompted on each rejoin
until a later clean approval or **Reset pairing**. An attacker who copies an approved ID can provoke a Deny that blocks that ID until
**Reset pairing** (denial of service only).

### 3.5 Lifecycle and runtime (`:data:remote`)

`DefaultRemoteControl` is a single instance created by Koin (§3.9). It runs when **all** hold:
`AppSettings.RemoteControlEnabled` is true, the platform is a receiver (§7 decision 1), `SecureStorage.isAvailable()`, and
`AppVisibility.isForeground` is true. Otherwise it is `Disabled`, `Unavailable` or `Paused`, and in those states no
socket is open, no multicast lock is held and no Lounge request is in flight.

- Turning the setting off, going to background (Android: no started activity for 10 s; Desktop: never), or a
  `SecureStorage` failure (including any failed write of pairing state, §3.4) stops everything within 2 s: the bind poll is cancelled (no goodbye message; the Lounge
  times the screen out), sockets are closed, the multicast lock released, pending prompts
  cleared. Pairing data in `SecureStorage` is kept (§7 decision 7).
- `DiscoveryEnabled` (§3.11) off → Lounge only (link code still works), no inbound socket at all.
- Network changes (Android `ConnectivityManager.NetworkCallback`; all receivers: interface poll every 30 s) re-run
  interface selection (§3.6). The DIAL/SSDP sockets are restarted on the new addresses only when the selected
  address/prefix list differs from the one being advertised; an unchanged re-check leaves the open sockets alone.
  If a DIAL listener or the SSDP receive socket closes while still advertising, everything is closed and the status
  is `DiscoveryStatus.Error` (never a stale `Advertising`) until the next interface change or restart.
- All work runs on `dispatchers.io` in one supervisor scope owned by `DefaultRemoteControl`; no `GlobalScope`.

### 3.6 DIAL and SSDP (`:data:remote`, `jvmCommonMain`, internal)

**Interface selection (`LanInterfaces`).** Eligible: `isUp`, not loopback, not virtual, not point-to-point (VPN `tun`
/ `ppp` / `utun` / `wg` excluded), supports multicast, with an IPv4 address in `10.0.0.0/8`, `172.16.0.0/12` or
`192.168.0.0/16` and a prefix length 8..30. Link-local `169.254/16`, CGNAT `100.64/10`, public addresses and IPv6
are never eligible. At most 4 addresses. None eligible → `DiscoveryStatus.NoLanInterface`, nothing is bound.

**Platforms.** DIAL discovery (SSDP + DIAL HTTP) runs on Android TV, macOS and Linux. On **Windows** it is not
available: discovery is `DiscoveryStatus.UnsupportedPlatform`, the "Show on my Wi-Fi network" switch is hidden, and
no inbound socket is created. Windows cannot bind a UDP socket to a multicast group address, and the alternative, a
wildcard bind on UDP 1900, would accept unicast on every interface (§7 decision 13). Windows uses the Lounge and
"Link with TV code" only.

**Binding.** Only `LanSockets.kt` may create `ServerSocket`, `DatagramSocket`, `MulticastSocket`,
`ServerSocketChannel` or `DatagramChannel`, and only with an explicit, non-wildcard local address (detekt rule,
AC-41). Exactly these sockets exist while discovery runs:

| Socket | Local address | Purpose |
|---|---|---|
| HTTP listener, one per eligible address | `ServerSocket(0, 8, <LAN address>)`, OS-assigned port | DIAL REST |
| SSDP receive, one | `MulticastSocket(InetSocketAddress(239.255.255.250, 1900))`, then `joinGroup(group, nif)` only for eligible interfaces; loopback mode off | Receives only datagrams addressed to the SSDP group on the joined interfaces; unicast to the host on port 1900 is not delivered to it |
| SSDP reply, one per eligible address | `DatagramSocket(InetSocketAddress(<LAN address>, 0))` | Sends the unicast `M-SEARCH` replies from the LAN address (only to same-subnet sources; `java.net` cannot set a unicast TTL, so the subnet check is the scope limit) |

None of them is ever bound to `0.0.0.0`, `::` or a public, VPN or hotspot address. On a bind failure discovery goes
to `Error`; Telvy never falls back to another address or to the wildcard.

**Peer filter.** Every accepted TCP connection and every SSDP datagram whose source address is not inside the subnet
of an eligible interface is dropped without a reply (defence in depth against routed or forwarded traffic). Replies go
only to a source address inside the subnet of the reply socket's LAN address.

**SSDP.** Answers `M-SEARCH` with `MAN: "ssdp:discover"` and `ST` = `urn:dial-multiscreen-org:service:dial:1` (or
`ssdp:all`) by a unicast `HTTP/1.1 200 OK` with `CACHE-CONTROL: max-age=1800`, `EXT:`,
`LOCATION: http://<lan-ip>:<port>/dd.xml`, `SERVER`, `ST`, `USN: uuid:<udn>::urn:dial-multiscreen-org:service:dial:1`,
`BOOTID.UPNP.ORG`. Datagrams > 2 KiB, non-UTF-8 or without the exact start line are ignored. Max 10 replies/s total,
2/s per source address; `MX` is honoured up to 5 s with random delay. No `NOTIFY` advertisements (§7 decision 8).

**HTTP server (`DialHttpServer`)** — a minimal HTTP/1.1 server written for this purpose (§7 decision 3):

| Request | Response |
|---|---|
| `GET /dd.xml` | `200`, UPnP device description (DIAL device type, `friendlyName` = screen name, `manufacturer` "Telvy", `modelName` "Telvy", `UDN`), header `Application-URL: http://<lan-ip>:<port>/apps/` |
| `GET /apps/YouTube` | `200`, DIAL app XML: `name` YouTube, `options allowStop="false"`, `state` `running`/`stopped`, **no** `additionalData`, no screen ID, no token |
| `POST /apps/YouTube` | Body `application/x-www-form-urlencoded`. If `pairingCode` passes V11 and the rate limit, Telvy calls `register_pairing_code` and answers `201 Created`, `Location: http://<lan-ip>:<port>/apps/YouTube/run`; otherwise `400`/`429` (a failed `register_pairing_code` is `400`). Other limit violations answer `411` (no `Content-Length`), `413`, `417` (`Expect`), `431` or `505`, or close without a response. All other fields (`theme`, `v`, `t`, `dialLaunch`, …) are ignored |
| `DELETE /apps/YouTube/run` | `200`, no effect (Telvy is not stopped remotely) |
| `OPTIONS` (CORS preflight) | `403` |
| anything else | `404` / `405` |

- **V11** `pairingCode`: `[A-Za-z0-9-]{8,64}` (exact shape confirmed by fixtures).
- Limits: request line ≤ 1 KiB, headers ≤ 8 KiB and ≤ 32 lines, body ≤ 4 KiB with mandatory `Content-Length`; no
  `Transfer-Encoding`, no keep-alive (`Connection: close`), no pipelining, no HTTP/2, no `Expect: 100-continue`.
  Read timeout 5 s total per request. At most 4 concurrent connections; the rest are closed immediately.
- `Host` must equal `<lan-ip>:<port>` of the listener (DNS-rebinding protection), else `403`.
- `Origin`: absent, or one of `https://www.youtube.com`, `package:com.google.android.youtube`,
  `package:com.google.ios.youtube` (list confirmed by fixtures, §7 decision 5); anything else → `403`. Browser-originated
  form posts from a web page therefore cannot register a pairing code.
- Rate limit: 10 requests/s per source address, 60/min; `POST /apps/YouTube` 1 per 5 s and 20 per hour globally.
- Responses carry `Content-Type`, `Content-Length`, `Connection: close`, `Cache-Control: no-store` and no
  `Access-Control-Allow-*` headers.
- A successful DIAL registration does **not** grant control: the phone then joins the lounge and goes through §3.4.
  On Android it does not start or bring an activity to the front.

**Android specifics (`androidMain`).** While discovery runs, a `WifiManager.MulticastLock` (reference-counted, tag
`telvy-remote`) is held and released on every stop path. Manifest additions (all `normal` protection level):
`ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`. No service, receiver or provider is added;
nothing new is exported. *Amended (remote-sender PR-S3, §7 decision 17):* the same APK later declares the phone-only,
non-exported `RemoteSenderService` (`connectedDevice`) with `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`
and `POST_NOTIFICATIONS`; the receiver never starts or uses them. `network_security_config` is unchanged (it governs outbound traffic; the Lounge stays HTTPS).

### 3.7 Player integration (`:feature:player-ui`, `:core:navigation`, `:app:shared`)

- `PlayerRoute` gains `val remoteQueue: Boolean = false` (additive; serializable default). `PlayerArgs` gains
  `remoteQueue: Boolean = false`.
- `PlayerViewModel` takes an optional `RemotePlaybackHub` (null when the feature is not wired, e.g. phones). While its
  route is the visible entry (lifecycle `STARTED`; PR-R2: not `RESUMED`, because an unfocused Desktop window is only
  `STARTED`, and a NavHost entry covered by another one, e.g. `VideoRoute` on TV, is `CREATED`) it registers a
  `RemotePlaybackTarget` adapter that maps `play`/`pause`/`seekTo`/`stop` to its existing commands (`stop` →
  `PlayerController.stop()`) and `setVolume` to `PlayerController.setVolume`, and publishes `RemotePlaybackStatus` from
  `PlayerState` + `PlaybackProgress`. It unregisters in `onCleared` and when the route stops being started.
- With `remoteQueue = true`, "next" and autoplay come from `hub.queue.next()` instead of `PlaylistCursor`/related; at
  the end of the remote queue the player ends without autoplay (§7 decision 9). Autoplay at the end of an item plays
  the next queue item at once (no "Up next" countdown, regardless of `AutoplayNext`: the phone's queue decides), and
  the player itself calls `hub.moveTo` for this end-of-video step and for a local "next". The user's own actions on the TV keep working
  and win: a local D-pad play/pause/seek is applied immediately; the next remote command is applied after it. A remote
  command that arrives while a local seek key is held cancels the local preview first ([progressive-seek](progressive-seek.md) §3.3); the status
  reports the real position, never the preview.
- `RemoteControlCoordinator` (`:app:shared`, internal) collects `hub.commands` on the main dispatcher:
  `PlayQueue` → `navController.replacePlayer(PlayerRoute(queue.current, queue.playlistId, startMs, remoteQueue =
  true))`; `UpdateQueue` → hub only; `Next`/`Previous` → `replacePlayer` with the neighbour and `hub.moveTo`, or no-op
  when there is none; `Play`/`Pause`/`SeekTo`/`SetVolume`/`Stop` → the registered target, or dropped when no player
  is registered (`Play` without a player re-opens `queue.current` if a queue exists). Navigation never pops below the
  start destination, never opens Settings, SignIn, Update or any non-player route. It navigates with
  `popUpTo<PlayerRoute> { inclusive = true }`, so one `PlayerRoute` stays on the stack and entries above the current
  player (e.g. `VideoRoute`, Settings) are replaced. `RemotePlaybackHub` has no getter for the registered target, so
  `:app:shared` binds an `AppRemotePlaybackHub` decorator around `DefaultRemotePlaybackHub` that forwards everything
  and remembers the registered target for the coordinator (PR-R2).
- While `SignInRoute`, `UpdateRoute` or the settings import/export flow is on top, `PlayQueue`/`Next`/`Previous` are
  held (latest one only, discarded after 5 min) and applied when that flow is left, so a remote cannot abort a
  security-sensitive flow (§7 decision 10). If `AuthRepository.activeAccount` changed while the command was held
  (sign-in, account switch or sign-out), the held command is dropped, not applied; the coordinator in `:app:shared`
  observes the account, `:data:remote` still does not depend on auth. PR-R2: "the settings import/export flow" is the
  Settings screen while its Backup section is selected, an export/import runs or the import confirmation is open (the
  Settings destination reports this to the coordinator); the account is read only when a command is held, so no auth
  repository is created at app start.
- `SetVolume` with `muted = true` sets volume 0 and remembers the last level; `muted = false` restores it (the sent
  level, or the remembered one when the sent level is 0). Player
  volume is not persisted.

### 3.8 UI (`:feature:remote`, package `tv.telvy.feature.remote`)

```kotlin
/** Rendered once at the root of TelvyApp, above the NavHost; shows the oldest pending request as a modal dialog. */
@Composable public fun RemotePairingPrompt(remote: RemoteControl, modifier: Modifier = Modifier)

/** Non-modal, auto-hiding (5 s) notice "‹name› connected" / "‹name› disconnected"; never takes focus. */
@Composable public fun RemoteConnectionNotice(remote: RemoteControl, modifier: Modifier = Modifier)

/** Full-screen "Link with TV code" page (route `RemoteLinkCodeRoute`, `:core:navigation`, additive). */
@Composable public fun RemoteLinkCodeScreen(remote: RemoteControl, onBack: () -> Unit)

/** Content of the Settings "Remote control" section (§3.11); passed by :app:shared into :feature:settings as a slot. */
@Composable public fun RemoteControlSettingsContent(state: RemoteSettingsUiState, actions: RemoteSettingsActions)
public class RemoteSettingsViewModel(
    remote: RemoteControl,
    settings: Settings,
    secureStorage: SecureStorage,   // PR-R2: only isAvailable(), so the toggle can be disabled while remote control is off
    discoverySupported: Boolean,    // PR-R2: false on Windows (§3.6); the switch is hidden
) : ViewModel() {
    public val state: StateFlow<RemoteSettingsUiState>
    public fun setEnabled(enabled: Boolean)          // turning on is refused while SecureStorage is unavailable
    public fun setDiscoveryEnabled(enabled: Boolean)
    public fun forget(id: RemoteDeviceId)
}
public data class RemoteSettingsUiState(
    val enabled: Boolean, val secureStorageUnavailable: Boolean, val discoveryEnabled: Boolean,
    val discoverySupported: Boolean, val control: RemoteControlState, val pending: Set<RemoteDeviceId>,
)
/** :app:shared implements it: openLinkCode navigates, resetPairing asks Confirmation.ResetRemotePairing first. */
public interface RemoteSettingsActions {
    public fun setEnabled(enabled: Boolean); public fun setDiscoveryEnabled(enabled: Boolean); public fun openLinkCode()
    public fun forget(id: RemoteDeviceId); public fun resetPairing()
}
```

PR-R2 justification for the extra parameters: with remote control off the runtime is `Disabled` whatever the storage,
so the section needs `SecureStorage.isAvailable()` itself to show the AC-54 message; the Windows rule (§3.6) is a
platform fact the view model cannot learn from `RemoteControlState` while remote control is off.

Pairing prompt: title "Allow ‹name› to control Telvy?", body explaining that it will be able to play videos and control
playback on this screen, buttons **Allow** and **Deny** (Deny's caption: "Other linked phones will need to link
again", §3.4 P8). With `claimsApprovedId` the prompt adds a warning: "This device uses the identity of a device you
approved earlier. If you did not just connect it, choose Deny." Initial focus is on **Deny**; Allow
needs a deliberate move + confirm (on TV: D-pad), and it is not accepted within the first 1 s after the dialog appears
(prevents a key press already in flight from approving). The prompt is shown above any screen, including the player
(playback continues, overlay input is blocked while the dialog is open). PR-R2: keys other than D-pad moves never
reach the screen below, focus taken by the screen below (e.g. the player overlay) returns to the prompt, and Back
before the 1 s guard does nothing. This holds for Back as a key event **and** for Back delivered only through
`OnBackPressedDispatcher` (Android 16+ with targetSdk ≥ 36 sends the remote's Back that way, never as
`KEYCODE_BACK`): the prompt is a `TelvyDialog`, and while it is shown the app's modal back handler routes a dispatcher
Back to it, never to the NavHost below, and also never to a screen's own Back step below it (e.g. the player
hiding its overlay; modals are asked first, screens-restyle §3.1 "Screen Back steps"). D-pad focus never leaves
the prompt (0.1.1 fix): Left/Right move between Deny and Allow, Up/Down stay inside, and while focus is outside it
(on the app root or the screen below, e.g. the "Link with TV code" Back button just below the dialog) no key acts
there: the app root's modal key guard consumes it and returns focus to Deny, and Back dismisses the prompt only
(screens-restyle §3.1 "Focus outside the top layer"). The connection notice announces only devices that joined silently (P3): an approved ID that
arrived while `Running.commandsBlocked` was true (this also covers joins that get no request because of the 60 s
prompt limit or the pending-request cap) or that had a pairing request at any time during its current stay (allowed,
or dismissed and possibly an impostor using an approved ID, T5) is never announced until it has left and rejoined
while commands were not blocked.

`:feature:remote` depends only on `:data:remote-api`, `:core:*` (incl. `:core:settings`).

### 3.9 Wiring (`:app:shared`, `:app:android`, `:app:desktop`)

- New Koin `remoteModule`, loaded only on receivers: `DefaultRemoteControl` (single), `RemotePlaybackHub` (single,
  same instance family), `LoungeClient` with its own `HttpClient` from `createHttpClient(NetworkConfig(...))` plus a
  host guard plugin allowing only `www.youtube.com` (any other host fails before sending). The `GoogleAuth` plugin is
  **not** installed: no `Authorization` header and no cookies are ever sent to the Lounge.
  On non-receivers `RemotePlaybackHub` is not bound and `PlayerViewModel` gets null. PR-R2: `remoteModule` is public
  in `:app:shared` and not part of `appModules()`; the Android app adds it only when `isRemoteControlReceiver()` (the
  `DeviceType.Tv` rule), Desktop always. It also binds `RemotePairingResetter` (Settings "Reset pairing", §3.11) and
  `RemoteSettingsViewModel`. `TelvyApp` resolves `RemoteControl` off the main thread on its first composition (creating
  it builds the Lounge `HttpClient`, qualifier `LoungeHttpClient`).
- `AppVisibility`: Android from `ProcessLifecycleOwner` (`ON_START`/`ON_STOP`, 10 s stop debounce); Desktop: always
  true while the application runs.
- `TelvyApp` renders `RemotePairingPrompt` and `RemoteConnectionNotice` above the NavHost and starts
  `RemoteControlCoordinator` with its `NavController`.
- `:app:desktop`: no new JDK module is expected (`java.net` is in `java.base`); `verifyRuntimeModules` must stay green.
- PR-R1 public entry points of `:data:remote` for this wiring (implementation types stay `internal`):
  `DefaultRemoteControl(settings, secureStorage, visibility, hub, httpClient, discovery, platform, dispatchers,
  clock, random)` (also `AutoCloseable`), `DefaultRemotePlaybackHub`, `createLoungeHttpClient(config, engine?)` (the
  Lounge client of this section; HTTP logging forced off because bind URLs carry the lounge `id`),
  `RemotePlatform(isReceiver, screenName)` with the §7 decision 4 names, `RemoteDiscovery` (`None` = no listener) and
  `DialLaunchResult`; `jvmCommonMain`: `LanDiscovery(dispatchers, interfaces, osName, networkChanges, multicastLock,
  socketObserver, clock, random)`, `LanInterfaces()`, `MulticastLock`; `androidMain`: `AndroidMulticastLock(context)`
  and `androidNetworkChanges(context)`. Test-only, behind the error-level opt-in `@LoopbackForTestsOnly`:
  `LanInterfaces.loopbackForTests()` and `openLoopbackTestSender()`; `LanSocketObserver`/`LanSocketKind` and
  `LanDatagramSocket` exist so the harness can record sockets without touching socket types outside `LanSockets.kt`.
- `Redactor` (`:core:common`) adds sensitive params `screen_id`, `screenId`, `screen_ids`, `lounge_token`,
  `loungeToken`, `loungeIdToken`, `pairing_code`, `pairingCode`, `SID`, `gsessionid`, `AID`, `ctt`, `device_id`
  (`token` is already present).

### 3.10 `:data:remote-testing` (package `tv.telvy.data.remote.testing`)

```kotlin
/** In-process Lounge on a Ktor MockEngine: scripted streaming bind responses, request recording, fault injection. */
public class FakeLoungeServer(clock: Clock, dispatcher: CoroutineDispatcher? = null) {  // test dispatcher → virtual time
    public val engine: HttpClientEngine
    public val requests: List<RecordedLoungeRequest>            // path, method, redacted form/query
    public fun connectRemote(id: String, name: String, kind: String = "REMOTE_CONTROL")
    public fun disconnectRemote(id: String)
    public fun sendCommand(name: String, args: Map<String, String>)   // delivered on the open bind stream
    public fun sendRaw(chunk: String)                                 // malformed framing / oversized chunks
    public fun expireSession()          // next poll → 400 Unknown SID
    public fun expireToken()            // next bind → 401
    public fun failNext(status: Int, times: Int = 1)
    public val outgoing: List<OutgoingMessage>                         // nowPlaying, onStateChange, …
    public var issuedLinkCode: String
    // Added in PR-R1 for AC-6/7/8/31: V1 overrides, token lifetime, normal end of a poll, open-poll count,
    // a loungeStatus with the current members. Lounge members are kept per screen ID (rotation empties the lounge),
    // one entry per remote session (PR-R2: the same ID may be listed twice).
    public var screenIdOverride: String?
    public var tokenOverride: String?
    public var tokenLifetime: Duration
    public fun endPoll()
    public val openPolls: Int
    public fun sendLoungeStatus()
    public var omitLoungeStatusOnBind: Boolean   // the session must stay blocked until a valid status (P6)
}
public class FakeRemoteControl : RemoteControl            // settable state/requests for UI tests
public class FakeRemotePlaybackHub : RemotePlaybackHub    // emit commands, inspect registrations
/** jvmCommonMain: runs DialHttpServer/SSDP on loopback via an injected LanInterfaces (tests only). */
public class LanTestHarness
```

Fixtures (`src/commonMain/resources/fixtures/lounge/*.txt`, `fixtures/dial/*.txt`) are recorded once from real
traffic with all identifiers replaced by synthetic values, and reviewed for secrets before commit. PR-R1 recorded the
screen side (session open, poll, token batch); the phone side (`remoteConnected`/`loungeStatus` from the Android and
iOS apps, DIAL `M-SEARCH`/`POST` and their `Origin`) needs a phone and the user, so those files are `.synthetic` and
the recording moves to the PR-R2 manual checks (§4.8); `fixtures/README.md` lists both. Loopback is accepted only
through `LanInterfaces.loopbackForTests()` (error-level opt-in `@LoopbackForTestsOnly`; a test asserts that no main
source outside `LanInterfaces.kt`/`LanSockets.kt` uses it); production code cannot select loopback. Real-socket
tests run in `desktopTest` only, because a second test JVM joined to `239.255.255.250:1900` would answer them.
PR-R2's Robolectric test of the multicast lock (AC-58) gives `LanDiscovery` a synthetic LAN address that is not on the
host, so every bind fails (`DiscoveryStatus.Error`) and no socket is opened.

### 3.11 Settings (`:core:settings`, `:feature:settings`)

```kotlin
// AppSettings (additive)
public val RemoteControlEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("remote_control_enabled", false)
public val RemoteDiscoveryEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("remote_discovery_enabled", true)
```

- `SettingsSection` gains `RemoteControl`, placed after `Privacy`, shown only on receivers. `:feature:settings` does not
  depend on `:feature:remote`: `SettingsScreen` gets an optional slot `remoteControlSection: (@Composable () -> Unit)?`
  that `:app:shared` fills with `RemoteControlSettingsContent`; null hides the section.
- Section contents: "Allow control from phone" (master toggle, default off, with a one-line explanation); when on:
  status line (lounge status, "Visible on your network" / "No local network"), "Show on my Wi-Fi network"
  (`RemoteDiscoveryEnabled`; hidden on Windows, §3.6), the "unrecognized device" warning when `tainted` (§3.4 P9), "Link with TV code" (opens `RemoteLinkCodeRoute`), "Connected devices", "Approved
  devices" (each with **Forget**), "Reset pairing" (with confirmation, `Confirmation.ResetRemotePairing`).
- If `SecureStorage` is unavailable the toggle is disabled with the message "Secure storage is unavailable on this
  device".
- `SettingsRegistry`: both keys are **edited but never exported or imported** (same row as crash consent). "Reset all
  settings" sets `RemoteControlEnabled` to false and keeps pairing data.
- PR-R2 additions to `:feature:settings` (public, for the slot and the confirmation): `SettingsScreen(…,
  remoteControlSection: (@Composable () -> Unit)? = null)`; `Confirmation.ResetRemotePairing`;
  `fun interface RemotePairingResetter { suspend fun reset() }` (bound by `remoteModule` to
  `RemoteControl.resetPairing()`, like `SearchHistoryCleaner`); `SettingsViewModel(…, remotePairing:
  RemotePairingResetter? = null)` with `requestResetRemotePairing()` (no-op when null), which asks the confirmation and
  only then resets. "Reset all settings" writes `RemoteControlEnabled = false` in the same edit.

## 4. Acceptance criteria

Implementation is split into **PR-R1** (`:data:remote-api`, `:data:remote`, `:data:remote-testing`, Redactor, detekt
rule: AC-1…AC-41, AC-65, AC-66, AC-68, AC-70) and **PR-R2** (`:feature:remote`, player integration, settings, wiring, manifests: AC-42…AC-64, AC-67, AC-69; their data-layer parts land in PR-R1).
Unless stated otherwise, tests are `commonTest` with `FakeLoungeServer`, `InMemorySecureStorage` /
`UnavailableSecureStorage`, `FakeClock`, a test dispatcher and `RecordingLogSink`.

### 4.1 Lifecycle, defaults and storage

- AC-1 `AppSettings.RemoteControlEnabled` is `remote_control_enabled` with default `false`; `RemoteDiscoveryEnabled`
  is `remote_discovery_enabled` with default `true`; both are in `AppSettings.all`.
- AC-2 With default settings, `RemoteControl.state` is `Disabled`, `FakeLoungeServer.requests` is empty, and
  `LanTestHarness` reports no open socket.
- AC-3 Enabling the setting with `UnavailableSecureStorage` gives `Unavailable(SecureStorageUnavailable)`, sends no
  Lounge request and opens no socket.
- AC-4 On a non-receiver (`isReceiver = false`), enabling the setting gives `Unavailable(NotAReceiver)` and no request.
- AC-5 Enabled + foreground: first start calls `generate_screen_id`, then `get_lounge_token_batch`, stores the screen
  ID and `{token, expiration}` in `SecureStorage` under `remote.screen_id` / `remote.lounge_token`, and opens a bind
  channel; nothing of this is written to DataStore or the database (asserted by scanning the fake stores).
- AC-6 A second start reuses the stored screen ID (no `generate_screen_id`); a token within 1 h of `expiration`, or a
  `401` from `bind`, triggers exactly one `get_lounge_token_batch` and the new token is stored.
- AC-7 A screen ID or token failing V1 is not stored and the state shows `LoungeStatus.Offline`.
- AC-8 `AppVisibility.isForeground` false (or setting off) → within 2 s of virtual time the bind poll is cancelled,
  `state` is `Paused` (or `Disabled`), no request is in flight, all sockets are closed, and the Android multicast lock
  is released (Android part: AC-58). Pairing data remains in `SecureStorage`.
- AC-9 `resetPairing()` removes `remote.screen_id`, `remote.device_id`, `remote.lounge_token`,
  `remote.approved_devices`, `remote.denied_devices` and `remote.dial_udn`; the next start generates a new screen ID.

### 4.2 Lounge channel

- AC-10 Chunk parser: valid recorded fixtures parse into the expected commands; a length line > 8 digits or > 65 536,
  a length mismatch, non-JSON, or JSON depth > 16 ends the poll with a protocol error and no command is emitted.
- AC-11 Reconnect: protocol/network errors back off 1, 2, 4 … 60 s (±20 %); after 5 consecutive protocol errors the
  state is `Offline` and no further request is made until the next start.
- AC-12 `400 Unknown SID` and `410` start a new bind session with the same screen ID and token.
- AC-13 `AID` sent on the next poll equals the last processed array ID; `RID` strictly increases per outgoing POST.
- AC-14 Outgoing `nowPlaying`/`onStateChange` carry exactly the fields listed in §3.3, state codes match the table,
  are coalesced to ≤ 4/s, and a position report is sent every 5 s while playing and never while paused.
- AC-15 `getNowPlaying` and `getVolume` are answered from the last status without emitting a `RemoteCommand`.
- AC-16 Every request goes to `https://www.youtube.com/api/lounge/…`; a request to any other host (or `http://`) fails
  before reaching the engine; no request carries `Authorization` or `Cookie`.
- AC-17 Link code: `linkCodes()` emits `Loading` then `Code` with 12 digits; a new code is fetched every 4 min while
  collected; collection cancel stops refreshing; a non-12-digit body gives `Failed(Protocol)`; a second collector
  within 30 s gets the same code (rate limit) without a new request.

### 4.3 Command validation and allow-list

- AC-18 `setPlaylist` with valid `videoId`, `videoIds`, `currentIndex`, `listId`, `currentTime` emits one
  `PlayQueue` with those values; `ctt`, `params` and `playerParams` are not read (fixture includes them; the emitted
  command and logs do not contain their values).
- AC-19 Any invalid video ID in `videoIds`, more than 200 IDs, `currentIndex` out of range, or `currentTime`
  negative / non-finite / > 86 400 rejects the command (no emission); an invalid `listId` yields `playlistId = null`.
- AC-20 `seekTo` with valid `newTime` emits `SeekTo`; invalid → nothing. `setVolume` 0..100 with `muted`
  `true`/`false` emits `SetVolume`; 101, -1, `"loud"` or `muted = "yes"` → nothing.
- AC-21 `play`, `pause`, `next`, `previous`, `stopVideo`, `updatePlaylist` map as in §3.3.
- AC-22 `dpadCommand`, `voiceCommand`, `setSubtitlesTrack`, `setAudioTrack`, `setAutoplayMode`, an unknown name, and a
  command named like an account action (`switchAccount`, `signOut`) emit nothing, increment `ignoredCommands`, and
  produce a debug log containing only the command name.
- AC-23 A static test asserts that `:data:remote` main code does not reference `AuthRepository.switchTo`,
  `switchToGuest`, `signIn`, `signOut`, `Settings.edit`, or any updater API, and that `:data:remote` does not depend
  on `:data:auth`, `:data:auth-api` or `:data:updater-api` (Gradle dependency check).
- AC-24 Rate limits: 50 `play` commands in 1 s of virtual time emit at most 20 (burst) + 10/s; 10 `setPlaylist` in
  1 s emit at most 3; dropped commands are counted, not logged individually.
- AC-25 V9: a device name with bidi overrides, zero-width and control characters and 100 letters becomes the cleaned,
  40-code-point string; a name of only such characters becomes "" (the UI then shows "Unknown device").

### 4.4 Pairing policy

- AC-26 An unknown device in `remoteConnected` creates one `PairingRequest`, sets `commandsBlocked = true` and
  persists `tainted = true` before the request is emitted; a following `setPlaylist` and `play` emit nothing.
- AC-27 `approve` stores the device in `remote.approved_devices` (`SecureStorage`), clears `commandsBlocked` when no
  other unapproved device is connected, and subsequent valid commands are emitted.
- AC-28 With one approved and one unapproved device connected, commands are blocked (the Lounge cannot attribute
  commands); when the unapproved device disconnects, commands flow again once the next bind-open `loungeStatus` no
  longer lists it (P1); a relayed `remoteDisconnected` or `loungeStatus` alone keeps commands blocked.
- AC-29 `deny`: the ID is stored in `remote.denied_devices`; the bind channel is closed; a new screen ID, lounge token
  and `device_id` are created (new `generate_screen_id` request); the approved list is empty, `pendingRegistrations`
  is 0 and `tainted` is false. A later join of the denied ID (on the new identity) produces no prompt and keeps
  `commandsBlocked = true` while it is present, also after a process restart; only `resetPairing()` clears the
  denied list. `dismiss` keeps the device blocked, `tainted` stays true and no rotation happens.
- AC-30 An approved device reconnecting (after process restart, read from `SecureStorage`) with
  `pendingRegistrations == 0`, `tainted == false` and no other unapproved device present creates no request and is
  reported through `RemoteConnectionNotice` state only.
- AC-31 The bind-open `loungeStatus` is authoritative: a device missing from it is removed from `connected`. A
  mid-session `loungeStatus` or `remoteDisconnected` (which a sender can relay, §7 decision 16) removes nobody and
  starts a new bind session; a device that really left is gone after that session's open response.
- AC-32 More than 3 pending requests → the 4th is not queued; the same device produces at most one prompt per 60 s;
  more than 16 tracked devices keep `commandsBlocked = true`.
- AC-33 The approved list keeps at most 16 entries (oldest dropped), the denied list at most 32; each serialized
  value is ≤ 4 KiB.
- AC-65 Spoofing scenario: approved phone `P` is in the lounge; attacker `A` registers via DIAL `POST` (P2), joins
  with an unknown ID, reads `P`'s ID from `loungeStatus`, is dismissed, disconnects and rejoins with `P`'s ID → a
  `PairingRequest` with `claimsApprovedId = true` is created and commands stay blocked. Variants that must all prompt:
  (a) `A` joins directly with `P`'s ID right after its DIAL registration (no unknown join first); (b) `A` rejoins with
  `P`'s ID 24 h later without any new registration (taint from its first join); (c) `A` joins with `P`'s ID while
  another unapproved device is present. After `deny` in any variant, `A` is out of the lounge (identity rotated).
- AC-66 Registration counter: each successful `register_pairing_code` and each link-code display session (one
  increment per `linkCodes()` collection, however often its code is refreshed) increments `pendingRegistrations`
  (persisted before the `201` / before the code is emitted, capped at 20); a failed registration does not; each Allow
  decrements it by one; with the counter > 0 an approved ID joining is prompted;
  after the counter returns to 0 on an untainted identity, an approved ID joins silently.
- AC-70 Taint clear (§7 decision 15): approving a device while no other unapproved device is in the lounge clears
  `tainted` (persisted), and the next reconnect of that known phone is silent; approving while another unapproved
  device is present (pending or dismissed) keeps `tainted`; when the write fails, nothing is committed (the policy is
  rolled back, the stored state stays tainted) and the runtime stops as `Unavailable`.
- AC-67 `PairingRequest.claimsApprovedId` is true exactly for prompts about an ID in the approved list; the prompt
  shows the spoofing warning in that case (UI test in PR-R2).

### 4.5 DIAL / SSDP (`desktopTest` with `LanTestHarness`, plus pure unit tests)

- AC-34 `LanInterfaces` (fed synthetic interface descriptions) selects only up, non-loopback, non-virtual,
  non-point-to-point, multicast-capable interfaces with private IPv4 (`10/8`, `172.16/12`, `192.168/16`); rejects
  `169.254/16`, `100.64/10`, public IPv4, IPv6, `tun*`/`utun*`/`wg*`/`ppp*`, and returns at most 4.
- AC-35 With no eligible interface, discovery is `NoLanInterface` and no `ServerSocket`/`MulticastSocket` is created.
- AC-68 SSDP sockets (`LanTestHarness` on Linux/macOS): the receive socket's `localSocketAddress` is
  `239.255.255.250:1900`; each reply socket's local address is the selected LAN address; no socket created by
  `:data:remote` has a wildcard (`0.0.0.0` / `::`) local address (the harness records every socket `LanSockets`
  creates); a unicast datagram sent to the host on port 1900 gets no reply; a reply to a source outside the subnet is
  never sent.
- AC-69 With the platform reported as Windows (injected OS name), discovery is `UnsupportedPlatform`, `LanSockets`
  creates no socket, Lounge and link code still work, and the Settings discovery switch is hidden (PR-R2 UI test).
- AC-36 The HTTP listener's local address equals the selected LAN address (never `0.0.0.0` / `::`); the port is
  OS-assigned; a connection from an address outside the subnet is closed without a response.
- AC-37 SSDP: a valid `M-SEARCH` for the DIAL ST gets one unicast reply with the §3.6 headers and `LOCATION` pointing
  to the listener; `ssdp:all` also replies; other STs, datagrams > 2 KiB, or malformed start lines get none; more than
  2 searches/s from one address get at most 2 replies.
- AC-38 `GET /dd.xml` returns the description and `Application-URL`; `GET /apps/YouTube` returns XML without
  `additionalData`, and no DIAL response (headers or body) contains the screen ID, the lounge token or the lounge
  `device_id` (asserted by substring search).
- AC-39 `POST /apps/YouTube` with a valid `pairingCode` → `201` + `Location` and exactly one `register_pairing_code`
  request containing that code; invalid code → `400` and no request; a second valid POST within 5 s → `429`; wrong
  `Host` → `403`; `Origin: https://evil.example` → `403`; `OPTIONS` → `403`; no response contains
  `Access-Control-Allow-*`. A successful POST alone does not unblock commands (AC-26 still applies).
- AC-40 Robustness: request line > 1 KiB, headers > 8 KiB or > 32 lines, body > 4 KiB, missing `Content-Length` on
  POST, `Transfer-Encoding`, or a client that sends one byte per second → the connection is closed within 5 s and the
  server keeps serving; a 5th concurrent connection is closed immediately; 20 requests/s from one address get `429`
  after the 10th.
- AC-41 A detekt rule (in `:tools:detekt-rules`, `ForbiddenSecurityApi` or a new rule) reports, in any file except
  `data/remote/.../LanSockets.kt`, every use of `ServerSocket`, `DatagramSocket`, `MulticastSocket`,
  `ServerSocketChannel`, `DatagramChannel`; and in **every** file, including `LanSockets.kt`, the wildcard-binding
  forms: the no-argument and port-only constructors `ServerSocket()`, `ServerSocket(int)`, `ServerSocket(int, int)`,
  `DatagramSocket()`, `DatagramSocket(int)`, `MulticastSocket()`, `MulticastSocket(int)`, `InetSocketAddress(port)`
  (single argument), `bind(null)`, `InetAddress.anyLocalAddress`, and the literals `"0.0.0.0"` / `"::"`. Rule tests
  cover each case and the allowed explicit-address forms of §3.6. PR-R1: rule `LanSocketApi` in `telvy-security`;
  without type resolution, a one-argument `DatagramSocket(…)`/`MulticastSocket(…)` is accepted only with an inline
  two-argument `InetSocketAddress(address, port)`, and star imports of `java.net`/`java.nio.channels` are reported
  outside `LanSockets.kt`.

### 4.6 Player, navigation and UI (PR-R2)

- AC-42 `PlayerRoute(… remoteQueue = true)` round-trips through navigation serialization; old routes without the
  field decode with `false`.
- AC-43 Coordinator: `PlayQueue` while on Home navigates to `PlayerRoute(current, playlistId, startMs, remoteQueue =
  true)`; while a player is shown it replaces it (one `PlayerRoute` on the stack); it never navigates to Settings,
  SignIn, Update or any non-player route (test drives every `RemoteCommand` and checks the visited destinations).
  With `SignInRoute` (or `UpdateRoute`, or the settings import flow) on top, `PlayQueue` is held, only the latest is
  kept, it is applied after that route is popped, and dropped after 5 min; if the active account changed while it was
  held (sign-in, switch or sign-out via a fake `AuthRepository`), it is dropped and not applied.
- AC-44 `Play`/`Pause`/`SeekTo`/`Stop` reach the registered `PlayerViewModel` (via `FakePlayerController`) and are
  dropped when none is registered; `Play` with a queue and no player reopens the current video.
- AC-45 `SetVolume(40, null)` → `PlayerController.setVolume(0.4f)`; `muted = true` → `0f`; `muted = false` restores
  `0.4f`; nothing is written to settings.
- AC-46 `Next`/`Previous` follow the queue; at the first/last item they are no-ops and `onHasPreviousNextChanged`
  reports `false` accordingly; autoplay in a `remoteQueue` route plays the next queue item and ends at the last one
  without opening a related video.
- AC-47 `RemotePlaybackStatus` mirrors `PlayerState`/`PlaybackProgress` (videoId, state mapping incl. Buffering and
  Ended, position, duration, volume, muted).
- AC-48 The `PlayerViewModel` registration is closed in `onCleared` and when the route stops being started (e.g.
  `VideoRoute` pushed above it on TV); a newer player registration replaces an older one.
- AC-49 Local input wins: after a local `togglePlayPause`, a remote `Play` that was queued before it is still applied
  in order, and no command is lost or reordered (sequence test).
- AC-50 Pairing prompt (Compose UI test): shows the sanitized name, initial focus on **Deny**; pressing confirm within
  1 s of appearance does nothing; **Allow** after moving focus calls `approve`; **Deny** calls `deny`; Back and 60 s
  without input call `dismiss`; the spoofing warning is shown iff `claimsApprovedId`.
- AC-51 The prompt appears above the player and blocks overlay input while open; playback state is unchanged.
- AC-52 `RemoteConnectionNotice` shows "‹name› connected"/"disconnected" for 5 s, never takes focus (focus test), and
  is not shown for unapproved devices (they get the prompt instead).
- AC-53 `RemoteLinkCodeScreen` shows the code grouped in 4 groups of 3 digits, refreshes when `LinkCodeState`
  changes, shows an error with retry on `Failed`, and stops collecting when left.
- AC-54 Settings: the "Remote control" section is present on TV and Desktop and absent on phones; the master toggle is
  off by default; with `UnavailableSecureStorage` it is disabled with the message; "Forget" calls `forgetDevice`;
  "Reset pairing" asks `Confirmation.ResetRemotePairing` first.
- AC-55 `SettingsRegistry` lists `RemoteControlEnabled` and `RemoteDiscoveryEnabled` as edited-but-not-exportable; an
  import file containing `remote_control_enabled: true` is rejected as `InvalidContent` and changes nothing; "Reset all
  settings" turns remote control off.
- AC-56 All new strings exist in en and ru (`remote_*`), no hard-coded UI text (`HardcodedUiText` passes).

### 4.7 Platform, logging and wiring

- AC-57 Android manifest (merged, all variants): adds exactly `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`,
  `CHANGE_WIFI_MULTICAST_STATE`; no new service, receiver, provider or exported component; no `FOREGROUND_SERVICE*`,
  `WAKE_LOCK` or `RECEIVE_BOOT_COMPLETED` (manifest test). *Amended by remote-sender PR-S3 (remote-sender AC-S57):*
  the only allowed additions are the non-exported `RemoteSenderService` (`foregroundServiceType="connectedDevice"`, no
  intent filter), `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE` and `POST_NOTIFICATIONS`, used only by
  the phone sender; `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, receivers and other `FOREGROUND_SERVICE_*` stay forbidden,
  and a test asserts that the receiver code path never starts the service. PR-R2: the `foss` flavor
  used to remove `ACCESS_NETWORK_STATE` (merged from Media3); it is now requested in every variant, and the build's
  manifest allow-list (`ManifestSecurityRules`) has the three permissions for all variants.
- AC-58 Android (Robolectric): the multicast lock is acquired only while discovery runs and released on disable,
  background (after the 10 s debounce) and network loss.
- AC-59 `AppVisibility` on Android follows `ProcessLifecycleOwner` with a 10 s stop debounce; on Desktop it is always
  true.
- AC-60 Koin: on a phone configuration `RemotePlaybackHub` is not bound and `PlayerViewModel` receives null; on TV and
  Desktop exactly one `DefaultRemoteControl` exists (koin `verify` + test).
- AC-61 The Lounge `HttpClient` has the HTTPS-only plugin and the `www.youtube.com` host guard and does not have the
  `GoogleAuth` plugin.
- AC-62 Logging: a full scripted session (start, DIAL launch, link code, connect, approve, commands, reset) run with
  `RecordingLogSink` at verbose level produces no record containing the screen ID, lounge token, pairing/link code,
  `SID`, `gsessionid`, any remote device ID or name, the `ctt` value, or any IPv4 address (synthetic values are
  unique strings searched for); `Redactor` tests cover the new params.
- AC-63 Release builds log the remote module only at warn+ (existing logger policy), verified by the existing release
  log test extended with the `Remote` tag.
- AC-64 `./gradlew prePr` passes, including `verifyRuntimeModules` on Desktop without adding a JDK module (or the
  added module is justified in the PR) and dependency verification for any new artifact.

### 4.8 Manual checks (PR-R2 description)

> **Status: PENDING** (user decision, 2026-11-30: PR-R2 is merged without them; they follow in a separate change).
> Still open: (1) recording the phone side with the official YouTube app on Android (and iOS where available):
> `remoteConnected`/`loungeStatus` fields, the commands it sends, DIAL `M-SEARCH`/`POST /apps/YouTube` and their real
> `Origin` values (§7 decision 5; the allow-list in §3.6 stays exactly as specified until then, and any change needs a
> spec update), and replacing the `.synthetic` fixtures; (2) every manual check below. The relay question of P1 is
> already settled by a recording with a scripted sender (§7 decision 16). Remote control stays off by default.

On the plan §5 device matrix where available (at least one Android TV device and one Desktop OS), with the official
YouTube app on Android and iOS: Cast-button discovery on the same Wi-Fi; "Link with TV code"; first connection shows the
prompt and nothing plays before Allow; play, pause, seek, volume, next/previous, adding to queue; Deny removes
the phone (identity rotated) and a second phone re-joining with a copied ID is prompted; disabling the toggle makes Telvy disappear from the phone's Cast list; `ss -ltnup` / `netstat -an` /
`lsof -i` shows the TCP listener only on the LAN address and UDP 1900 only on `239.255.255.250` (never `*:1900` /
`0.0.0.0:1900`); with a VPN active no listener on the VPN interface; on Windows no inbound socket at all.

## 5. §3 security checklist

### 5.1 Plan §3 items

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | All outbound traffic is the Lounge over HTTPS through `createHttpClient` (HTTPS-only plugin, no downgrade redirects) with a `www.youtube.com` host guard (AC-16, AC-61). The only cleartext is the **inbound** DIAL/SSDP endpoint required by the DIAL protocol; it is LAN-only (§3.6), carries no secrets (AC-38), and its responses only trigger an HTTPS registration. `network_security_config` and `cleartextTrafficPermitted=false` are unchanged. No custom TLS code. |
| 3.2 Tokens | Yes | Screen ID (a bearer-like secret: whoever has it can obtain a lounge token), lounge token and approved remotes are stored only in `SecureStorage` (AC-5, AC-9, AC-27); unavailable storage → feature cannot start (AC-3), no plaintext fallback. Values are small (AC-33). |
| 3.3 Auth header isolation | Yes | Lounge client has no `GoogleAuth` plugin, no cookies (AC-16, AC-61); `ctt` from the phone is never read or used (AC-18). |
| 3.4 Backups | Yes | Pairing data only in `SecureStorage` (Android `noBackupFilesDir` / OS keyring). Both settings keys are not exportable and rejected on import, so a backup cannot switch on a network listener (AC-55). |
| 3.5 Android components | Yes | No new component; nothing exported; only three normal-level permissions (AC-57). DIAL launch never starts an activity. Remote commands can do nothing an exported deep link could not, and less: no account switch, no settings, no URLs (AC-22, AC-23, AC-43). |
| 3.6 Updates | No | Remote commands cannot reach the updater (AC-23, AC-43). |
| 3.7 Remote JS | No | No WebView/JS; Lounge payloads are parsed as data with strict limits (AC-10). |
| 3.8 Logs | Yes | New `Redactor` params; identifiers wrapped in types with redacting `toString`; scripted no-leak test (AC-62); command names only (AC-22); release warn+ (AC-63). |
| 3.9 Privacy | Yes | Off by default (AC-1, AC-2); only playback state of the current video is reported to the lounge (AC-14); runs only in the foreground (AC-8); the user sees every connection (AC-52) and every new device must be approved (AC-26). |
| 3.10 Supply chain | Yes | No new server library (§7 decision 3); the only new artifact is `androidx.lifecycle:lifecycle-process`, added with dependency-verification metadata (AC-64). |
| 3.11 R8 | Yes | Unchanged; `kotlinx.serialization` models for Lounge commands keep the existing keep rules (release build in `prePr`). |
| 3.12 DIAL/cast | Yes | LAN-only binding: TCP on the LAN address, SSDP on the group address, replies from the LAN address, no discovery on Windows, detekt rule on wildcard forms (AC-34–AC-36, AC-41, AC-68, AC-69); explicit on-device confirmation of new pairings that cannot be bypassed by reusing a known device ID (AC-26–AC-30, AC-50, AC-65–AC-67); off by default (AC-1, AC-2, AC-54); pairing token in SecureStorage (AC-5). |

### 5.2 Threat model

Assets: the right to control playback on the screen; the screen ID and lounge token (they *are* that right); what the
user watches; the user's Telvy account session (must stay out of reach); device stability.

| # | Attacker / threat | Mitigation | ACs |
|---|---|---|---|
| T1 | Internet / VPN / hotspot attacker reaches the DIAL or SSDP port (port forwarding, UPnP IGD, public IP, 0.0.0.0 bind — SmartTube's bug) | TCP bound only to private LAN addresses with an OS-assigned port; SSDP bound to the group address and joined only on LAN interfaces; replies from the LAN address; same-subnet peer filter; no discovery on Windows; detekt rule on wildcard forms | AC-34–AC-36, AC-41, AC-68, AC-69 |
| T2 | Device on the LAN (guest Wi-Fi, IoT) posts `pairingCode`s to take over | Registration does not grant control; every new device needs approval on the screen; rate limits; validation | AC-26, AC-39, AC-40 |
| T3 | Malicious web page in a LAN browser posts to the DIAL endpoint (CSRF) or uses DNS rebinding | `Origin` allow-list, `OPTIONS` refused, no CORS headers, strict `Host` check | AC-39 |
| T4 | Screen ID / lounge token theft (logs, backups, DIAL `additionalData`) → remote control from anywhere | Never in DIAL responses, logs or exports; only in `SecureStorage`; "Reset pairing" rotates the identity | AC-9, AC-38, AC-55, AC-62 |
| T5 | Approved-device spoofing. (a) An unapproved remote in the lounge sends commands that look like an approved one's. (b) Device IDs are sender-chosen and visible to lounge members: a LAN host joins via DIAL, learns an approved phone's ID from `loungeStatus`, and rejoins with it, right away or later through its permanent pairing | (a) Commands are unattributed, so any unapproved device blocks all commands (P6). (b) A known ID is silent only on an untainted identity with no pending registration and no other unapproved member (P3); any unknown join taints the identity (P4); a member reusing the screen's own `device_id` (also visible in `loungeStatus`) is an impostor that blocks and is never approvable (P1); Deny persistently blocks the ID and rotates the screen identity, evicting the attacker's permanent pairing (P8); the prompt warns when a known ID is claimed | AC-28–AC-30, AC-65–AC-67 |
| T6 | Prompt fatigue / approval by accident (pressing OK during playback) | Focus starts on Deny, 1 s input guard, ≤ 1 prompt/device/min, ≤ 3 pending, timeout = dismiss (commands stay blocked) | AC-32, AC-50 |
| T7 | Remote command escalates (account switch, sign-out, settings, update, URL, D-pad injection to drive the UI) | Command allow-list; only player and player navigation; no dependency on auth/updater; static test | AC-22, AC-23, AC-43 |
| T8 | Phone user's credentials (`ctt`) silently used on the TV, leaking their private videos/history into the TV account | `ctt` and similar fields dropped unread; playback uses Telvy's own account context | AC-18 |
| T9 | Malformed/oversized input (Lounge chunks, HTTP, SSDP) → crash, OOM, slowloris | Hard size/time/concurrency limits; strict parsing; reconnect backoff | AC-10, AC-11, AC-19, AC-20, AC-37, AC-40 |
| T10 | Command/request flooding drains battery or freezes UI | Token buckets on commands, HTTP, SSDP, registrations; output coalescing; work off the main thread | AC-14, AC-24, AC-37, AC-40 |
| T11 | Spoofed device name (bidi tricks, very long, look-alike "Telvy System") in the prompt | V9 sanitization, length cap, shown as plain text, prompt copy says it is an external device | AC-25, AC-50 |
| T12 | Silent always-on listener (battery, privacy) | Off by default; foreground only; no service/wake lock; multicast lock released | AC-2, AC-8, AC-57, AC-58 |
| T13 | Settings backup or reset re-enables the listener | Keys not exportable; reset turns it off | AC-55 |
| T14 | VPN / hotspot / cellular interface exposure | Point-to-point and non-private interfaces excluded | AC-34 |

Residual risks (accepted): the Lounge protocol is an undocumented Google API (may change or be shut off; same ToS
stance as auth); LAN traffic of DIAL is cleartext and unauthenticated by protocol design (it carries only a one-time
pairing code, and pairing still needs approval); an approved device can control playback whenever Telvy is in the
foreground until it is forgotten.

## 6. Dependencies

### 6.1 Upstream (merged)

`core-modules` (`SecureStorage`, `createHttpClient`, `Redactor`, `Log`, `DispatcherProvider`, `Settings`), `player-api`
(`PlayerController.setVolume`, `PlayerState`, `PlaybackProgress`), `features-public` (`PlayerViewModel`,
`PlayerRoute`, `replacePlayer`, `LocalAdaptiveInfo`), `library` (task dependency per plan §7; history/resume apply to
remote-started playback unchanged), `settings-feature` (`SettingsSection`, `SettingsRegistry`, `Confirmation`),
`auth` (only as a boundary: remote code must not depend on it), `app-shells` (manifest checks, Koin, `TelvyApp`).

### 6.2 Changes to other modules (additive)

| Module | Change |
|---|---|
| `:core:settings` | `RemoteControlEnabled`, `RemoteDiscoveryEnabled` (§3.11) |
| `:core:common` | `Redactor` params (§3.9) |
| `:core:navigation` | `PlayerRoute.remoteQueue`, `RemoteLinkCodeRoute` |
| `:core:resources` | `remote_*` strings en/ru |
| `:feature:player-ui` | Optional `RemotePlaybackHub`, target adapter, remote-queue next (§3.7); depends on `:data:remote-api` |
| `:feature:settings` | `SettingsSection.RemoteControl`, registry rows, `Confirmation.ResetRemotePairing`, the optional section slot (§3.11); no dependency on `:feature:remote` |
| `:app:shared` | `remoteModule`, `RemoteControlCoordinator`, `AppVisibility`, prompt/notice in `TelvyApp`, settings slot |
| `:app:android` / `:app:shared` | Three permissions; `ProcessLifecycleOwner` needs `androidx.lifecycle:lifecycle-process` (new catalog entry, same AndroidX lifecycle family; dependency verification updated) |
| `:tools:detekt-rules` | Socket/wildcard rule (AC-41) |
| `settings.gradle.kts` | `:data:remote-api`, `:data:remote`, `:data:remote-testing`, `:feature:remote` |

No new third-party library is planned besides `androidx.lifecycle:lifecycle-process` (Ktor client and
`kotlinx.serialization` are already used; sockets come from `java.net`).

## 7. Resolved decisions

1. **Which platforms are receivers?** — **Decision:** Android TV (as detected by `FEATURE_LEANBACK` /
   `UI_MODE_TYPE_TELEVISION`, the same rule as `DeviceType.Tv`) and Desktop. Not Android phones/tablets: they are the
   *senders* in practice, are on untrusted networks more often, and a phone screen as a cast target has little value.
   The setting section and Koin module are absent there.
2. **Android: foreground service or not? Battery?** — **Decision:** no foreground service. Remote control runs only while
   Telvy has a started activity (10 s debounce for configuration changes/PiP transitions); background → everything
   stops (no sockets, no long poll, no multicast lock, no wake lock). Reasons: Android 10+ forbids starting the player
   activity from the background anyway, Android 14 foreground-service types would require a `connectedDevice`/
   `mediaPlayback` justification for an idle listener, and a permanent multicast lock + long poll costs battery on TV
   boxes that stay on. Consequence: the phone cannot wake Telvy from the background or home screen; revisit after user
   feedback. Desktop keeps it running while the app is open (also minimized).
3. **DIAL HTTP server: hand-written or `ktor-server-cio`?** — **Decision:** a minimal hand-written HTTP/1.1 handler (four
   routes, `Content-Length` only, `Connection: close`, strict limits, AC-40). It avoids a new server dependency tree
   and dependency-verification surface, and every limit is explicit and tested. If review prefers a library,
   `ktor-server-cio` 3.6.2 (same Ktor version) with the same limits is the fallback.
4. **Screen name and device ID sent to the Lounge.** — **Decision:** `screen_name` = "Telvy (Android TV)" / "Telvy
   (Windows|macOS|Linux)", fixed English strings that are **not** localized (so they cannot reveal the UI language),
   no device model or user name (privacy); not user-editable in
   this task. `device_id` = random UUID generated with the screen ID, stored with it in `SecureStorage`, rotated by
   reset. The DIAL UDN is a separate random UUID (`remote.dial_udn`), also rotated by reset, so DIAL observers cannot
   link to the Lounge identity.
5. **Which `Origin` values does the YouTube app send to DIAL?** — **Decision:** accept absent `Origin` plus the three
   values in §3.6, then adjust the allow-list from recorded traffic of current Android and iOS YouTube apps in PR-R1
   (the list is a constant; changes need a spec update).
6. **IPv6 for DIAL?** — **Decision:** no. YouTube senders discover over IPv4 SSDP; IPv6 link-local/ULA scoping adds
   risk without benefit. Revisit only if a sender is found that needs it.
7. **What does turning the toggle off do with pairing data?** — **Decision:** keep it (approved phones work again after
   re-enabling), since nothing runs while off. "Reset pairing" is the explicit wipe and is offered next to the toggle.
8. **SSDP `NOTIFY ssdp:alive` / `byebye`?** — **Decision:** do not send; answer `M-SEARCH` only. YouTube senders search
   actively; periodic multicast advertisements only increase exposure and traffic.
9. **What happens at the end of the remote queue?** — **Decision:** the player ends without autoplaying a related video
   (the phone controls what plays next; reports `Ended`). If the user navigates manually to another video on the TV,
   it is a normal (non-remote-queue) route and the usual `AutoplayNext` applies.
10. **Should a remote `PlayQueue` interrupt what the user is doing on the TV (e.g. a settings dialog, sign-in)?** —
    **Decision:** yes for normal screens (it only navigates to the player, as if the user chose the video), but **not**
    while the SignIn route, the settings import/export flow or the update flow is on top: then the command is held
    (latest one only) and applied when that flow is left, so a remote cannot abort a security-sensitive flow.
11. **Approve "once" vs "always"?** — **Decision:** only "always" (stored) plus "Forget" in Settings; a session-only
    approval adds UI complexity and, with unattributed Lounge commands, gives no extra safety.
12. **Is the Lounge usable without a Google account in Telvy?** — **Decision:** yes; the screen never signs in to the
    Lounge and remote control works for guests. Playback uses whatever account (or guest) is active in Telvy.
13. **Windows DIAL discovery?** *(added after review, blocker B1; accepted by the user)* — **Decision:** none. Windows cannot bind a UDP
    socket to the SSDP group address, and a wildcard bind on UDP 1900 would also accept unicast on public, VPN and
    hotspot interfaces. Windows uses the Lounge and "Link with TV code" only (§3.6, AC-69). Revisit only with a
    design that keeps every socket off the wildcard address.
14. **How is approval protected against sender-chosen device IDs?** *(added after review, blocker B2; accepted by the user)* —
    **Decision:** §3.4 P2–P10. A pending-registration counter and a persistent taint flag force the prompt even for
    approved IDs. Deny persistently blocks the ID and rotates the screen identity, which is the only way to evict a
    permanent lounge pairing. Back or a timeout only dismisses, so nobody can force rotations while the screen is
    unattended. The costs are accepted: a prompt on every Cast-button (DIAL) launch, and re-linking all phones after a
    Deny.
15. **When is the taint cleared?** *(added after the PR-R1 review; accepted by the user)* — **Decision:** when the user
    approves a device while no other unapproved device is present in the lounge (§3.4 P7). If any other unapproved
    device is present at the time of the approval, the taint is kept. Rotation (Deny, Reset pairing) also clears it.
    The clear is persisted before it takes effect, like every policy change. Without this rule P3 silent joins could
    never happen after the first device, since every first pairing is an unknown join (AC-70).
16. **Can a sender relay `loungeStatus` / `remoteConnected` / `remoteDisconnected`?** *(recorded in PR-R2, required
    by the PR-R1 review)* — **Finding:** yes. A scripted sender, linked to a throw-away screen with a link code, sent
    `loungeStatus` (`devices=[]`, also with `queueId` and `connectionEventDetails`), `remoteConnected` with an invented
    ID and `remoteDisconnected` with its own ID through its `POST bc/bind`; the screen's long poll received each of
    them verbatim, indistinguishable from the Lounge's own messages. Messages relayed while the screen had no poll
    open were not in the next bind-open response, which listed the real members (the sender included). After the
    sender's session ended, the Lounge itself sent `loungeStatus` without it and `remoteDisconnected`, and the next
    bind-open `loungeStatus` no longer listed it. **Decision:** P1 as amended: members are removed only by the
    `loungeStatus` of a bind-open response; relayed-capable messages only add members or trigger a re-bind (fail
    closed, AC-28, AC-31). The fixture is `fixtures/lounge/relayed-by-sender.txt`.
17. **Telvy phones as senders** *(added with the [remote-sender](remote-sender.md) spec, 2026-12-02)* — **Decision:**
    the receiver is unchanged and treats a Telvy phone exactly like any other Lounge remote: it joins through a link
    code (`get_screen`) or a DIAL launch (`POST /apps/YouTube` with a one-time `pairingCode`, no `Origin` header, which
    §3.6 already accepts, and a UUID that passes V11), counts as a new registration (P2), gets the pairing prompt, and
    is subject to P1–P11 and the §3.3 allow-list. There is no trust shortcut by `app`, device name or any other field a
    sender chooses, since any sender could claim to be Telvy. A Deny or **Reset pairing** revokes the phone like any
    remote (it then shows "link again", remote-sender §3.3). The receiver's foreground-only rule (decision 2) is
    unchanged; the phone-only foreground service of remote-sender §3.13 is declared in the same APK but never used by
    the receiver (AC-57 as amended).
