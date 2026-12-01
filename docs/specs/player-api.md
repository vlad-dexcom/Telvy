# Spec: player-api

Task `player-api` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `core-modules`
([spec](core-modules.md)). Blocks `player-media3`, `player-mpv` and (through them) `features-public` / `third-party`.
Status: **implemented** (decisions in §7; implementation deviations and additions in §8). The implementation PR must reference the acceptance-criteria
IDs (`AC-n`) below in test names/KDoc and in its description.

## 1. Goal

Provide `:player:api`, a platform-neutral playback API in `commonMain` that:

- lets `feature/*` modules (mainly `player-ui`) drive playback without knowing about Media3, libmpv or NewPipe;
- can be implemented by both `:player:media3` (Android, ExoPlayer) and `:player:mpv` (Desktop, libmpv via JNA);
- moves **all decision logic that does not need the engine** into shared, unit-tested code so that both players behave
  the same:
  - stream selection: video quality, codec (AV1/VP9/H.264, gated by hardware decoder support), audio track,
    subtitles (`StreamSelector`);
  - automatic frame-rate switching policy on TV (`FrameRateMatcher` + `AutoFrameRate` over a `FrameRateController`);
  - segment skipping (`SegmentSkipper` over a `SegmentProvider` hook — SponsorBlock plugs in later);
- exposes player state as `StateFlow`s and one-shot events as a `SharedFlow`;
- ships a fake player and a reusable contract test suite (`:player:testing`) so both engine implementations are
  verified against the same behaviour.

Module: `:player:api`, package `tv.telvy.player.api`, convention `telvy.kmp.library` (Android `minSdk 28` + Desktop
JVM 21), `explicitApi()`. All code lives in `commonMain`. Test helpers live in a new `:player:testing` module
(package `tv.telvy.player.testing`).

## 2. Out of scope

- Engine implementations: ExoPlayer/MediaSession/PiP/HDR output/`Display.Mode` (`player-media3`); libmpv binding,
  rendering, native libraries (`player-mpv`). This includes building DASH manifests, `MergingMediaSource`, mpv
  `--audio-file`/EDL wiring, and probing hardware decoders (`DecoderCapabilities` implementations).
- Resolving streams (`YouTubeSource`, NewPipe, PoToken, URL expiry refresh) — `youtube-newpipe` / `potoken`.
  The player only reports `PlayerError.SourceExpired`; the caller re-resolves and reloads (see §7 decision 4).
- SponsorBlock HTTP API, hash-prefix lookup, caching — `third-party`. This task only defines the hook.
- Player UI (overlay, controls, skip button, track menus, labels like "1080p60") — `features-public` (`player-ui`).
- Persisting player preferences (speed, codec, AFR) — `feature/settings` maps `core:settings` keys to
  `PlaybackPreferences`/`AfrSettings`; `:player:api` never reads `Settings`.
- Playback queue/playlists/autoplay-next — `feature/playlist` (the controller plays one item at a time).
- Watch-history/progress reporting — consumers observe `progress`.
- Background audio, mobile PiP, casting, downloads, live chat (plan P2/P3).
- DI wiring — `app-shells`.

## 3. Public interfaces

Signatures are normative for names and semantics; minor shape changes (extra default parameters, extension helpers)
are allowed if this spec is updated in the same PR. Stream models (`StreamInfo`, `VideoStream`, `AudioStream`,
`SubtitleTrack`, `VideoCodec`, `Segment`, `SegmentCategory`, `VideoId`) come from `:core:model`
([core-modules §3.2](core-modules.md)); required additions are listed in §6.2.

### 3.1 Playback item

```kotlin
package tv.telvy.player.api

public data class MediaMetadata(
    val title: String,
    val artist: String?,          // channel name
    val artworkUrl: String?,      // https only
)

/**
 * One thing to play. Validated on construction (throws IllegalArgumentException):
 * - every URL reachable from it (video/audio/subtitle streams, hlsUrl, dashUrl, artworkUrl) is an absolute `https`
 *   URL with a host and no user info;
 * - `isLive == true` requires `streams.hlsUrl` or `streams.dashUrl`;
 * - `isLive == false` requires at least one video and one audio stream;
 * - `headers` keys are in [ALLOWED_HEADERS] (case-insensitive) — never Authorization/Cookie — and values contain
 *   no CR/LF. They default to `streams.requestHeaders` (youtube-newpipe §7 decision 13).
 * toString() never prints URLs or header values.
 */
public class PlaybackItem(
    public val videoId: VideoId,
    public val streams: StreamInfo,
    public val isLive: Boolean,
    public val metadata: MediaMetadata,
    public val headers: Map<String, String> = streams.requestHeaders,
) {
    public companion object {
        public val ALLOWED_HEADERS: Set<String> = setOf("User-Agent", "Referer", "Origin")
    }
}
```

### 3.1.1 Request headers (engine contract)

```kotlin
/**
 * Headers for one media request: [PlaybackItem.headers] if [requestUrl] is an absolute https URL whose host equals
 * (case-insensitive) the host of one of the item's own stream URLs (video/audio streams, hlsUrl, dashUrl); otherwise
 * empty. Subtitle/artwork requests, other hosts and redirects to other hosts get no item headers.
 */
public object RequestHeaderPolicy {
    public fun headersFor(item: PlaybackItem, requestUrl: String): Map<String, String>
}
```

Engines must apply `PlaybackItem.headers` (= `StreamInfo.requestHeaders`, youtube-newpipe §3.1) **only** to requests
to the stream's own host, by calling `RequestHeaderPolicy.headersFor` for every request including each redirect hop
(normative, like `StreamSelector`). Verified for every engine by the contract suite (AC-38).

### 3.2 Preferences and track identities

```kotlin
public sealed interface VideoQualityPreference {
    /** Engine may adapt between candidates; [maxHeight] caps them (e.g. display/window height). */
    public data class Auto(val maxHeight: Int? = null) : VideoQualityPreference
    public data class Fixed(val quality: VideoQuality) : VideoQualityPreference
}

public sealed interface CodecPreference {
    /** Quality-first; ties broken by AV1 > VP9 > H264. */
    public data object Auto : CodecPreference
    /** Use [codec] if it has any playable stream within the quality cap, otherwise behave as Auto. */
    public data class Prefer(val codec: VideoCodec) : CodecPreference
}

public sealed interface AudioPreference {
    public data object Default : AudioPreference
    /** BCP-47 tag; matched on the primary language subtag, case-insensitive. */
    public data class Language(val tag: String) : AudioPreference
    public data class Track(val id: AudioTrackId) : AudioPreference
}

public sealed interface SubtitlePreference {
    public data object Off : SubtitlePreference
    public data class Language(val tag: String, val allowAutoGenerated: Boolean = true) : SubtitlePreference
    public data class Track(val id: SubtitleId) : SubtitlePreference
}

public data class PlaybackPreferences(
    val quality: VideoQualityPreference = VideoQualityPreference.Auto(),
    val codec: CodecPreference = CodecPreference.Auto,
    val allowSoftwareDecoding: Boolean,   // no default: TV passes false, phone/desktop pass true (see §7 decision 3)
    val preferHdr: Boolean = false,
    val audio: AudioPreference = AudioPreference.Default,
    val subtitles: SubtitlePreference = SubtitlePreference.Off,
    val speed: Float = 1.0f,              // validated like setSpeed
)

public data class VideoQuality(val height: Int, val fps: Int, val isHdr: Boolean)
@JvmInline public value class AudioTrackId(public val value: String)
@JvmInline public value class SubtitleId(public val value: String)

public data class AudioTrackOption(val id: AudioTrackId, val language: String?, val displayName: String?, val isDefault: Boolean)
public data class SubtitleOption(val id: SubtitleId, val language: String, val isAutoGenerated: Boolean)

/** What the user can choose from for the current item. Contains no URLs. */
public data class AvailableTracks(
    val codecs: List<VideoCodec>,          // codecs with ≥1 playable stream, in AV1, VP9, H264 order
    val qualities: List<VideoQuality>,     // distinct, for the selected codec, sorted height desc, fps desc, HDR first
    val audioTracks: List<AudioTrackOption>,
    val subtitles: List<SubtitleOption>,
) { public companion object { public val Empty: AvailableTracks } }
```

Track IDs: `AudioTrackId` = `AudioStream.trackId` (§6.2) or, if absent, `language ?: "und"`; `SubtitleId` =
`"$language:${if (isAutoGenerated) "auto" else "manual"}"`. Exposed as extension properties so engines and UI derive
them identically: `public val AudioStream.audioTrackId: AudioTrackId`, `public val SubtitleTrack.subtitleId: SubtitleId`.
`PlaybackPreferences` validates `speed` on construction like `setSpeed`.

### 3.3 Decoder capabilities and stream selection (pure, shared)

```kotlin
public enum class DecoderSupport { Hardware, Software, Unsupported }

/** Implemented per engine (MediaCodecList on Android, mpv hwdec probing on Desktop). Must be cheap and pure. */
public interface DecoderCapabilities {
    public fun video(codec: VideoCodec, width: Int, height: Int, fps: Int, hdr: Boolean): DecoderSupport
    public fun audio(codecName: String): DecoderSupport
}

public data class Selection(
    val codec: VideoCodec?,                // null for live (the engine picks from the manifest)
    /** Candidates best-first. Fixed → exactly one; Auto → all eligible streams of [codec] (ABR set). Empty for live. */
    val video: List<VideoStream>,
    val audio: AudioStream?,               // null for live (muxed in the manifest)
    val subtitle: SubtitleTrack?,
    val tracks: AvailableTracks,
)                                          // toString() redacts URLs

public sealed interface SelectionResult {
    public data class Success(val selection: Selection) : SelectionResult
    public data object NoPlayableVideo : SelectionResult
    public data object NoPlayableAudio : SelectionResult
}

public object StreamSelector {
    public fun select(item: PlaybackItem, prefs: PlaybackPreferences, decoders: DecoderCapabilities): SelectionResult
}
```

Selection algorithm (normative; engines must call `StreamSelector` and not re-implement it):

1. **Playable video stream**: `decoders.video(...) == Hardware`, or `== Software` and `allowSoftwareDecoding`.
2. **HDR filter**: if `preferHdr` is false, drop HDR streams unless no SDR stream is playable. If true, HDR streams
   win over SDR at the same height and fps.
3. **Cap**: `Auto(maxHeight)` → `maxHeight` (or unbounded); `Fixed(q)` → `q.height`. If no playable stream is within
   the cap, the cap becomes the lowest playable height.
4. **Codec**: `Prefer(c)` → `c` if it has a playable stream within the cap. Otherwise (and for `Auto`) choose the
   codec whose best playable stream within the cap has the greatest height; ties: (if `preferHdr`) a codec whose best
   stream is HDR, then Hardware over Software, then AV1 > VP9 > H264.
5. **Video candidates** of the chosen codec within the cap, sorted height desc, fps desc, HDR rule (2), bitrate desc.
   `Fixed(q)`: the first candidate with `height == q.height && fps == q.fps && isHdr == q.isHdr`; else the first
   with `height == q.height && fps == q.fps`; else the first with
   `height == q.height`; else the first candidate (nearest lower height).
6. **Audio**: candidate tracks grouped by `AudioTrackId`; tracks without any stream whose
   `decoders.audio(codecName) != Unsupported` are dropped (also from `tracks.audioTracks`). `Track(id)` → that track;
   `Language(tag)` → first track whose primary subtag matches; fallback (and `Default`) → track with `isDefault`, else
   the first track. Within the track: highest-bitrate supported stream. If no track remains → `NoPlayableAudio`.
7. **Subtitles**: `Off` → null; `Track(id)` → that track or null; `Language(tag, allowAuto)` → manual track whose
   primary subtag matches, else auto-generated if `allowAuto`, else null.
8. **Live** (`isLive`): no per-stream selection — `video` empty, `audio` null, `tracks.qualities` empty; quality is
   always adaptive in MVP (§7 decision 6).
9. Deterministic: identical inputs produce identical output (stable sort, input order as last tiebreaker).

### 3.4 Player controller and state

```kotlin
public enum class PlaybackStatus { Idle, Loading, Buffering, Ready, Ended, Error }

public sealed interface PlayerError {
    /** Free text from the engine, sanitized at construction: URLs replaced by "[URL]", then Redactor.redact. */
    public val detail: String
    // Each subtype is a data class with a private constructor and `operator fun invoke(detail: String)` on its
    // companion, so `Network("…")` call syntax works and no instance can bypass sanitization (copy() is private too).
    public data class SourceExpired(override val detail: String) : PlayerError   // HTTP 403/410 on a stream URL
    public data class Network(override val detail: String) : PlayerError
    public data class UnsupportedFormat(override val detail: String) : PlayerError // incl. NoPlayable* selections
    public data class Decoder(override val detail: String) : PlayerError
    public data class Unknown(override val detail: String) : PlayerError
}

public enum class DecoderKind { Hardware, Software, Unknown }

/** What the engine is actually rendering right now (may differ from the preference under Auto). */
public data class CurrentFormat(
    val codec: VideoCodec?, val width: Int, val height: Int,
    val frameRate: Float?,                 // engine-reported, e.g. 23.976; falls back to stream fps
    val isHdr: Boolean, val decoder: DecoderKind,
    val audioTrack: AudioTrackId?, val subtitle: SubtitleId?,
)

public data class PlayerState(
    val status: PlaybackStatus,
    val playWhenReady: Boolean,
    val videoId: VideoId?,
    val isLive: Boolean,
    val speed: Float,
    val volume: Float,
    val preferences: PlaybackPreferences?,
    val tracks: AvailableTracks,
    val current: CurrentFormat?,
    val error: PlayerError?,
) {
    val isPlaying: Boolean get() = status == PlaybackStatus.Ready && playWhenReady
    /** playWhenReady && status in {Loading, Buffering, Ready}: the engine keeps the display awake (no screensaver). */
    val keepsScreenOn: Boolean
    public companion object { public val Initial: PlayerState }   // Idle, nothing loaded, speed 1, volume 1
}                                                                 // contains no URLs by construction

public data class PlaybackProgress(val position: Duration, val bufferedPosition: Duration, val duration: Duration?)

public enum class SeekReason { User, SegmentSkip }

public sealed interface PlayerEvent {
    public data class PositionDiscontinuity(val from: Duration, val to: Duration, val reason: SeekReason) : PlayerEvent
    public data class ItemEnded(val videoId: VideoId) : PlayerEvent
}

/** Subtitle text currently on screen; rendered by player-ui in Compose (engines disable native rendering). */
public data class SubtitleCue(val text: String)

/**
 * Commands are non-blocking and must be called on the main thread. All commands after [release] throw
 * IllegalStateException; [release] itself is idempotent and first moves the state to Idle with no item (like
 * [stop]), which is how AutoFrameRate observes it.
 * A seek emits PositionDiscontinuity before [progress] reflects the new position (SegmentSkipper relies on it).
 */
public interface PlayerController {
    public val state: StateFlow<PlayerState>
    /** While isPlaying: updated at least every 500 ms; immediately after load/seek/discontinuity. */
    public val progress: StateFlow<PlaybackProgress>
    public val events: SharedFlow<PlayerEvent>      // replay = 0
    public val cues: StateFlow<List<SubtitleCue>>

    public fun load(item: PlaybackItem, preferences: PlaybackPreferences,
                    startPosition: Duration = Duration.ZERO, playWhenReady: Boolean = true)
    public fun play()
    public fun pause()
    /** Clamped to [0, duration]; ignored for live outside the seekable window. */
    public fun seekTo(position: Duration, reason: SeekReason = SeekReason.User)
    public fun seekBy(offset: Duration)
    /** Back to Idle; keeps no item. Display mode restore is handled by AutoFrameRate (status Idle). */
    public fun stop()
    public fun release()

    /** 0.25..4.0 inclusive, pitch preserved; otherwise IllegalArgumentException. */
    public fun setSpeed(speed: Float)
    /** 0.0..1.0 inclusive; otherwise IllegalArgumentException. */
    public fun setVolume(volume: Float)
    public fun setVideoQuality(preference: VideoQualityPreference)
    public fun setCodecPreference(preference: CodecPreference)
    public fun setAudio(preference: AudioPreference)
    public fun setSubtitles(preference: SubtitlePreference)
}
```

Changing quality/codec/audio/subtitles re-runs `StreamSelector` with the updated `preferences`, keeps the position
and `playWhenReady`, and updates `state.preferences`, `state.tracks` and (once rendering) `state.current`.

### 3.5 Video surface

```kotlin
package tv.telvy.player.api.ui

public enum class ScaleMode { Fit, Fill, Zoom }

/** Provided by each engine module through DI; player-ui only knows this interface. */
public interface VideoSurfaceRenderer {
    @Composable
    public fun VideoSurface(controller: PlayerController, modifier: Modifier, scaleMode: ScaleMode)
}
```

(Requires `compose.runtime` + `compose.ui` in `:player:api`; see §7 decision 1.)

### 3.6 Frame-rate control (AFR)

```kotlin
public data class DisplayMode(val id: Int, val width: Int, val height: Int, val refreshRate: Float)

/** Implemented by player-media3 on TV; Desktop and phones use NoOpFrameRateController. */
public interface FrameRateController {
    public val isSupported: Boolean
    public val currentMode: StateFlow<DisplayMode?>
    public val supportedModes: StateFlow<List<DisplayMode>>
    /** Suspends until the switch is reported done or a 5 s timeout; returns success. */
    public suspend fun switchTo(mode: DisplayMode): Boolean
    /** Restores the mode active before the first switchTo; no-op if nothing was switched. */
    public suspend fun restore()
}
public object NoOpFrameRateController : FrameRateController   // isSupported = false, never switches

public object FrameRateMatcher {
    /** Relative tolerance between refresh rate and k × frame rate. */
    public const val TOLERANCE: Float = 0.0005f
    /**
     * Best mode for [frameRate] among modes with the current resolution (all modes if current is null):
     * refreshRate ≈ k × frameRate (k ∈ 1..5, within TOLERANCE), smallest k wins.
     * Integer metadata rates 24/30/60 also try the NTSC variant (×1000/1001) after the exact rate.
     * Returns null if nothing matches (caller keeps the current mode).
     */
    public fun bestMode(frameRate: Float, modes: List<DisplayMode>, current: DisplayMode?): DisplayMode?
}

public data class AfrSettings(
    val enabled: Boolean = false,
    val pauseDuringSwitch: Duration = Duration.ZERO,   // some TVs drop the first seconds after a switch
)

/** Observes the player and switches the display mode when the content frame rate becomes known. */
public class AutoFrameRate(
    player: PlayerController,
    display: FrameRateController,
    settings: StateFlow<AfrSettings>,
    scope: CoroutineScope,
) { public fun close() }
```

Behaviour: when `enabled` and `state.current.frameRate` becomes known for a new `videoId`, compute `bestMode`; if it
differs from `currentMode`: if `pauseDuringSwitch > 0` and the player is playing → `pause()`, `switchTo`, wait
`pauseDuringSwitch`, then `play()` only if the same item is still `Ready` and paused (no resume after the user
pressed play, or after the item ended/failed/stopped); otherwise just `switchTo`. On status `Idle`, on `release()`,
on `close()` and when `scope` is cancelled → `restore()` if a switch happened (run under `NonCancellable` from the
collector's `finally`, so a scope cancelled before `close()` still restores). Settings changes apply to the next item.

### 3.7 Segment skipping hook

```kotlin
public enum class SegmentAction { Skip, Ask, Show, Off }   // same values as core:database sponsorblock_category.action

public fun interface SegmentProvider {
    /** May throw; failures are treated as "no segments". */
    public suspend fun segments(videoId: VideoId): List<Segment>
    public companion object { public val None: SegmentProvider }
}

public sealed interface SegmentEvent {
    public data class Skipped(val segment: Segment) : SegmentEvent
    public data class Prompt(val segment: Segment) : SegmentEvent      // for Ask
}

public class SegmentSkipper(
    player: PlayerController,
    provider: SegmentProvider,
    actions: StateFlow<Map<SegmentCategory, SegmentAction>>,  // missing category = Off
    scope: CoroutineScope,
) {
    /** Segments of the current item whose action is not Off (for timeline markers). */
    public val segments: StateFlow<List<Segment>>
    public val events: SharedFlow<SegmentEvent>
    /** User accepted a Prompt (or pressed "skip"): seeks to the segment end. */
    public fun skip(segment: Segment)
    public fun close()
}
```

Rules:
- Segments are fetched once per loaded `videoId`; a new item clears the previous state. Live items are ignored.
- Segments with `end - start < 1 s` are ignored. Overlapping `Skip`/`Ask` segments, or ones separated by < 0.5 s, are
  merged into one skip target ending at the largest `end`; the target is `Skip` if any member is `Skip`, and its events
  carry one `Segment` spanning the merged range with the category of its first member.
- **Skip**: when `progress.position` enters `[start, end)` while playing, call
  `seekTo(min(end, duration), SeekReason.SegmentSkip)` and emit `Skipped` once per entry.
- **Ask**: emit `Prompt` once per entry; no seek unless `skip()` is called.
- **Show**: no events; only listed in `segments`.
- A `PositionDiscontinuity` with reason `User` landing inside a segment suppresses auto-skip/prompt for that segment
  until the position leaves it; re-entering it later by normal playback triggers again.

### 3.8 `:player:testing`

```kotlin
package tv.telvy.player.testing

/** Scriptable in-memory PlayerController; uses StreamSelector like a real engine. */
public class FakePlayerController(
    decoders: DecoderCapabilities = FakeDecoderCapabilities(),
    scheduler: TestCoroutineScheduler? = null,       // advances position with virtual time when playing
) : PlayerController {
    public val commands: List<String>                // recorded command log
    public fun becomeReady(current: CurrentFormat? = null)
    public fun emitBuffering()
    public fun advanceTo(position: Duration)         // as normal playback (no discontinuity)
    public fun finish()
    public fun fail(error: PlayerError)
    public fun setDuration(duration: Duration?)
}
public class FakeDecoderCapabilities(
    public var video: (VideoCodec, Int, Int, Int, Boolean) -> DecoderSupport = { _, _, _, _, _ -> DecoderSupport.Hardware },
    public var audio: (String) -> DecoderSupport = { DecoderSupport.Hardware },
) : DecoderCapabilities
public class FakeFrameRateController(
    modes: List<DisplayMode>, current: DisplayMode?, override val isSupported: Boolean = true,
) : FrameRateController {
    public val switches: List<DisplayMode>
    public val restoreCount: Int
}
public class FakeSegmentProvider(
    public var segments: Map<VideoId, List<Segment>> = emptyMap(), public var failure: Throwable? = null,
) : SegmentProvider { public val calls: List<VideoId> }
/** AV1/VP9/H264 at 2160/1440/1080/720/480/360 × 30/60 fps, SDR (+HDR for AV1/VP9), 2 audio tracks (en default, de)
 *  in opus+mp4a, en manual + en/de auto subtitles on www.youtube.com; stream URLs carry sig=/pot= on STREAM_HOST. */
public object PlayerFixtures {
    public const val STREAM_HOST: String
    public const val SIG_VALUE: String; public const val POT_VALUE: String   // for redaction assertions
    public val videoId: VideoId
    public fun streamUrl(itag: Int): String
    public fun video(codec: VideoCodec, height: Int, fps: Int, hdr: Boolean = false, bitrate: Long? = null): VideoStream
    public fun audio(language: String, codecName: String, bitrate: Long, isDefault: Boolean,
                     trackId: String? = "$language.${if (isDefault) 4 else 3}"): AudioStream
    public val videoStreams: List<VideoStream>; public val audioStreams: List<AudioStream>
    public val subtitles: List<SubtitleTrack>; public val metadata: MediaMetadata
    public fun streamInfo(videoId = this.videoId, video = videoStreams, audio = audioStreams, subtitles = this.subtitles,
                          hlsUrl: String? = null, dashUrl: String? = null, requestHeaders = emptyMap()): StreamInfo
    public fun vodItem(streams: StreamInfo = streamInfo(), headers = streams.requestHeaders): PlaybackItem
    public fun liveItem(videoId: VideoId = this.videoId): PlaybackItem
    public fun itemWithHeaders(): PlaybackItem          // User-Agent/Referer on the stream host (AC-2, AC-38)
    public val preferences: PlaybackPreferences         // allowSoftwareDecoding = true
}

/** A media request an engine issued (toString() hides the URL and header values). */
public data class RecordedRequest(val url: String, val headers: Map<String, String>)
// PlayerFixtures members are public because the tests that use them (:player:api, engine modules) live in other
// modules; everything else in it is private.
// FakePlayerController additionally exposes `public val requests: List<RecordedRequest>` (selected video/audio/
// manifest/subtitle URLs with RequestHeaderPolicy headers, recorded on load and on re-selection).

/** Engine-agnostic behaviour checks; subclassed by FakePlayerController tests, player-media3 and player-mpv. */
public abstract class PlayerControllerContract {
    protected val testScheduler: TestCoroutineScheduler             // fresh per test
    protected abstract fun createController(): PlayerController
    // engine-specific local/fixture media, ≥ 10 s, ≥ 2 playable codecs with ≥ 2 qualities, ≥ 2 audio tracks, ≥ 1 subtitle
    protected abstract fun playableItem(): PlaybackItem
    protected abstract fun itemWithRequestHeaders(): PlaybackItem   // headers; subtitle on another host (AC-38)
    protected abstract fun recordedRequests(controller: PlayerController): List<RecordedRequest>
    protected abstract suspend fun induceFailure(controller: PlayerController)   // AC-17 error path
    protected open fun preferences(): PlaybackPreferences
    protected open fun runPlayerTest(body: suspend TestScope.() -> Unit): TestResult   // runTest on testScheduler
    protected open suspend fun awaitReady(controller: PlayerController)              // default: state Ready
    protected open suspend fun advancePlayback(controller: PlayerController, by: Duration)   // default: delay
    protected open fun now(): Duration      // AC-19 clock: virtual by default, monotonic for real-time engines
    // public @Test methods for AC-17…AC-23 and AC-38
}
```

The contract declares `@Test` methods in main code, so `:player:testing` adds `kotlin-test-junit` (same Kotlin
version, already verified) to `jvmCommonMain`; `kotlin-test` alone resolves the JUnit annotations only for test
compilations.

`:player:testing` depends on `:player:api`, `:core:testing` (api) and is used only from test source sets.

## 4. Acceptance criteria

Each AC maps to at least one test named/annotated with its ID; all run in `commonTest` (both platforms) unless noted.
"Fixtures" = `PlayerFixtures`.

**Playback item and privacy**
- AC-1 `PlaybackItem` throws `IllegalArgumentException` if any stream, subtitle, `hlsUrl`, `dashUrl` or `artworkUrl`
  URL is not `https://` (checked for each field separately, incl. `http://`, `file://`, `content://`, relative).
- AC-2 `PlaybackItem` accepts `User-Agent`/`Referer`/`Origin` headers (any case) and rejects `Authorization`,
  `Cookie`, `Proxy-Authorization` and any other name.
- AC-3 `PlaybackItem` throws for `isLive` without `hlsUrl`/`dashUrl`, and for VOD without video or audio streams.
- AC-4 `toString()` of `PlaybackItem`, `Selection`, `PlayerState` (with every field populated from Fixtures whose
  URLs contain `sig=`/`pot=`) contains no `://`, no `sig=` value, no `pot=` value and no header value.
- AC-5 Every `PlayerError` subtype sanitizes `detail`: URLs become `[URL]` and `Redactor` patterns are masked.

**Stream selection**
- AC-6 Codec `Auto`: picks the codec with the highest playable height within the cap; at equal height Hardware beats
  Software, then AV1 > VP9 > H264.
- AC-7 With `allowSoftwareDecoding = false` a codec with only `Software` support is never selected; with `true` it is
  eligible. `Unsupported` streams are never selected.
- AC-8 `Prefer(codec)` selects that codec when it has a playable stream within the cap, even at a lower height than
  another codec; otherwise the result equals `Auto`.
- AC-9 `Auto(maxHeight)` candidates contain only streams of the chosen codec with `height ≤ maxHeight`, sorted
  height desc, fps desc, bitrate desc; if nothing fits the cap, the lowest playable height is used.
- AC-10 `Fixed(q)`: exact height+fps+HDR match (an SDR quality listed next to HDR stays selectable); else
  height+fps; else same height other fps; else nearest lower height.
- AC-11 HDR: `preferHdr = false` selects SDR whenever an SDR stream is playable, HDR only if no SDR exists;
  `preferHdr = true` selects HDR over SDR at the same height/fps when the decoder supports HDR, also across codecs
  (VP9 HDR beats AV1 SDR at the same height).
- AC-12 Audio: `Default` → default track (else first); `Language("de-DE")` matches track `de`; unknown language falls
  back to default; `Track(id)` exact; within a track the highest-bitrate supported codec wins; unsupported audio
  codecs are skipped; no supported audio → `NoPlayableAudio`.
- AC-13 Subtitles: `Off` → null; `Language` prefers manual over auto-generated; `allowAutoGenerated = false` excludes
  auto tracks; `Track(id)` exact; unknown → null.
- AC-14 No playable video stream → `NoPlayableVideo`; the controller then enters `Error` with
  `PlayerError.UnsupportedFormat` (same for `NoPlayableAudio`).
- AC-15 `AvailableTracks`: `codecs` lists only codecs with ≥1 playable stream in AV1, VP9, H264 order; `qualities`
  are distinct and sorted for the selected codec; audio/subtitle options are distinct by ID; IDs follow §3.2.
- AC-16 Live items produce empty `video`, null `audio`, empty `qualities`; selection is deterministic for repeated
  calls with identical inputs (also for VOD).

**Controller contract** (`PlayerControllerContract`, run against `FakePlayerController` here; reused by engine tasks)
- AC-17 State machine: `Initial` is `Idle`; `load` → `Loading` → `Ready`; `play`/`pause` toggle `playWhenReady` and
  `isPlaying`; reaching the end → `Ended` + `ItemEnded`; `stop` → `Idle` with `videoId = null`; an engine failure →
  `Error` with the `PlayerError`; `load` after `Error`/`Ended` works.
- AC-18 `seekTo` clamps to `[0, duration]`, updates `progress` immediately and emits `PositionDiscontinuity` with the
  given reason; `seekBy` is relative and clamped.
- AC-19 While playing at speed 1, `progress.position` increases monotonically without discontinuity events and
  `progress` is updated at least every 500 ms (virtual time).
- AC-20 `setSpeed` accepts 0.25 and 4.0, rejects 0.24, 4.01, NaN and ±Infinity; `setVolume` accepts 0..1 and rejects
  outside values/NaN; `state.speed`/`state.volume` reflect accepted values.
- AC-21 `setVideoQuality`/`setCodecPreference`/`setAudio`/`setSubtitles` during playback update `state.preferences`
  and `state.tracks`, keep `playWhenReady` and keep the position within 1 s.
- AC-22 `load` applies `preferences.speed`, `startPosition` and `playWhenReady`; `state.preferences` equals the
  passed preferences.
- AC-23 After `release()` every command throws `IllegalStateException`; calling `release()` twice does not throw.

**Frame rate**
- AC-24 `FrameRateMatcher` with modes {23.976, 24, 25, 29.97, 30, 50, 59.94, 60} at the current resolution:
  23.976→23.976, 24→24, 25→25, 29.97→29.97, 59.94→59.94, 60→60; with modes {50, 59.94, 60} only: 25→50,
  29.97→59.94, 30→60, 24→null; with {23.976, 60}: 24 (integer metadata)→23.976 via the NTSC variant.
- AC-25 Matcher only returns modes with the current resolution; empty list or no match → null.
- AC-26 `AutoFrameRate` with `enabled = false` never calls `switchTo`; with `enabled = true` it switches once when the
  frame rate becomes known, and does not switch if the current mode already matches.
- AC-27 With `pauseDuringSwitch = 2 s` and a playing player: `pause()` before `switchTo`, `play()` after 2 s of virtual
  time; when the player was paused it stays paused.
- AC-28 `restore()` is called on `Idle`, on `release()` and on `close()` only if a switch happened;
  `NoOpFrameRateController.isSupported` is false and `AutoFrameRate` never switches with it.

**Segments**
- AC-29 The provider is called once per loaded `videoId`; a throwing provider yields no segments, no crash and no
  change to playback; `segments` excludes `Off` categories and segments shorter than 1 s.
- AC-30 `Skip`: entering a segment by playback seeks to `min(end, duration)` with `SeekReason.SegmentSkip` and emits
  one `Skipped`.
- AC-31 A user seek into a segment suppresses its skip/prompt until the position leaves it; seeking before it and
  playing into it again triggers the skip.
- AC-32 `Ask` emits one `Prompt` per entry and does not seek; `skip(segment)` seeks to its end; `Show` emits nothing.
- AC-33 Overlapping or < 0.5 s-apart segments are skipped in one seek to the largest end.
- AC-34 Changing `actions` affects the next entry; loading another item resets segments and suppression; live items
  are ignored.

**Module boundaries and build**
- AC-35 `:player:api` has only `commonMain` code and depends only on `:core:common`, `:core:model`,
  kotlinx-coroutines and Compose runtime/ui; a test (or Gradle check wired into `check`) fails if its resolved
  runtime classpath contains `androidx.media3`, `mpv`/`jna` or `newpipe` artifacts.
- AC-36 `FakePlayerController` passes `PlayerControllerContract`, and the contract class is public in
  `:player:testing` so engine modules can subclass it.
- AC-37 `./gradlew prePr` passes with dependency verification metadata updated for every new artifact.

**Request headers (added by the implementation PR, youtube-newpipe §7 decision 13)**
- AC-38 `RequestHeaderPolicy` returns `PlaybackItem.headers` only for https requests to the host of one of the item's
  own stream URLs (case-insensitive, any port) and nothing for subtitle/artwork hosts, look-alike hosts, `http`, user
  info or items without headers; `PlaybackItem.headers` defaults to `StreamInfo.requestHeaders`. Contract: after
  loading `itemWithRequestHeaders()` with English subtitles, every recorded request to a stream host carries the
  item's headers and no request to another host carries any of the item's header values.

## 5. Plan §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | `PlaybackItem` rejects non-`https` URLs at the API boundary (AC-1). Engines must load media through an HTTPS-only stack (Media3 `OkHttpDataSource` on a `core:network`-style OkHttp client without `CLEARTEXT`; mpv with `tls-verify=yes` and an https-only protocol whitelist) — enforced in `player-media3`/`player-mpv`. |
| 3.2 Tokens | No | The player handles no credentials. |
| 3.3 Auth header isolation | Yes | Only `User-Agent`/`Referer`/`Origin` can be passed; `Authorization`/`Cookie` are rejected (AC-2). Media requests never carry OAuth tokens. |
| 3.4 Backups | No | Nothing persisted by this module. |
| 3.5 Android components | No | Library module; MediaSession service belongs to `player-media3`/`app-shells`. |
| 3.6 Updates | No | — |
| 3.7 Remote JS | No | No JS execution; signature/n-param deciphering stays in NewPipe. |
| 3.8 Logs | Yes | State, items, selections and errors never render URLs (with `sig`/`pot`) or header values (AC-4, AC-5). Engines must log only `PlayerError.detail`. |
| 3.9 Privacy | Partially | `SegmentProvider` receives only a `VideoId`; hash-prefix lookup and the per-service toggle are in `third-party`. |
| 3.10 Supply chain | Yes | Only Compose runtime/ui (already in the catalog via designsystem) and coroutines; verification metadata updated (AC-37). |
| 3.11 R8/debuggable | No | App-level. |
| 3.12 DIAL/cast | No | Future; a remote-control session would drive `PlayerController` like player-ui. |

## 6. Dependencies and impact on other modules

### 6.1 Build changes

- `settings.gradle.kts`: add `:player:api`, `:player:testing`.
- `:player:api`: `api(project(":core:model"))`, `implementation(project(":core:common"))`,
  `api(libs.kotlinx.coroutines.core)`, `api(compose.runtime)`, `api(compose.ui)`.
- `:player:testing`: `api(project(":player:api"))`, `api(project(":core:testing"))`, and `api(libs.kotlin.test.junit)`
  in `jvmCommonMain` (new catalog alias for `org.jetbrains.kotlin:kotlin-test-junit`, same Kotlin version as
  `kotlin-test`; see §3.8).
- `:player:api` applies `telvy.compose` (compiler plugin for `@Composable`) and registers `verifyPlayerApiBoundaries`
  (AC-35).
- No new third-party artifacts beyond those already in the catalog (Compose from `designsystem`, coroutines/Turbine
  from `core-modules`); `gradle/verification-metadata.xml` gains the Compose desktop/android variants newly resolved
  by these modules (`jbr-api` jar, `androidx.core:core-ktx:1.1.0` pom, `androidx.emoji2:emoji2:1.2.0` module).

### 6.2 Stream models — check against core-modules, overlap with youtube-newpipe

*Landed in the implementation PR:* M1–M6, `StreamInfo.requestHeaders` and the `AppError.Unavailable`/`Parsing`
variants from youtube-newpipe §3.1 are in `:core:model`/`:core:common` ([core-modules](core-modules.md) §3.1/§3.2,
AC-37/AC-38 there). The rest of youtube-newpipe §3.1 (`AudioTrackType`, `StreamInfo.isLive`/`duration`,
`Playlist.thumbnails`) is left to that task.

`core-modules` §3.2 defines `StreamInfo`, `VideoStream`, `AudioStream`, `SubtitleTrack`, `VideoCodec`, `Segment`,
`SegmentCategory`. `player-api` reuses them **as-is** and does not define parallel stream types. The following gaps
must be closed in `:core:model`; they are populated by `youtube-newpipe`, whose spec is being written in parallel and
adopts them verbatim (authoritative):

| # | Addition to `:core:model` | Needed for | Required by player-api? |
|---|---|---|---|
| M1 | `AudioStream.trackId: String?`, `AudioStream.displayName: String?` | Dubbed/descriptive tracks share a language (`en` original vs `en` descriptive); `AudioTrackId` | Yes (falls back to language if null) |
| M2 | `VideoStream`/`AudioStream`: `mimeType: String`, `itag: Int?`, `initRange: LongRange?`, `indexRange: LongRange?`, `contentLength: Long?` | Media3 needs DASH SegmentBase ranges to build a local manifest for ABR and fast seeking; mpv ignores them | Not by `:player:api`; required by `player-media3` |
| M3 | `StreamInfo.expiresAt: Instant?` | Proactive re-resolve before URLs expire (`SourceExpired` handling) | Optional |
| M4 | `SubtitleTrack` URLs point to WebVTT (`fmt=vtt`) | One format both engines parse into `SubtitleCue` | Yes (contract) |
| M5 | `toString()` of `VideoStream`/`AudioStream`/`SubtitleTrack`/`StreamInfo` redacts `url`/`hlsUrl`/`dashUrl` | §3.8: data-class `toString()` currently prints signed URLs | Yes (AC-4 relies on it or on own wrappers) |
| M6 | `VideoStream.fps` stays integer metadata; the precise rate (23.976) comes from the engine (`CurrentFormat.frameRate`) | AFR | No change |

Overlap to coordinate with the youtube-newpipe spec: (a) whoever lands first adds M1/M2/M3/M5 to `:core:model` and
the other rebases; (b) youtube-newpipe states whether googlevideo URLs need a specific `User-Agent`/`Referer`
(`PlaybackItem.headers`); (c) PoToken (`pot`) is appended to stream URLs by the data layer, the player treats URLs as
opaque; (d) live/post-live items expose `hlsUrl`/`dashUrl` and `Video.isLive`.

### 6.3 Consumers

- `player-media3`: implements `PlayerController`, `DecoderCapabilities`, `FrameRateController` (Display.Mode /
  `Surface.setFrameRate` on API 30+ behind `SDK_INT` checks), `VideoSurfaceRenderer`; subclasses
  `PlayerControllerContract` (instrumented or Robolectric).
- `player-mpv`: implements `PlayerController`, `DecoderCapabilities`, `VideoSurfaceRenderer`; uses
  `NoOpFrameRateController`; subclasses `PlayerControllerContract`.
- `features-public` (`player-ui`): uses `PlayerController`, `VideoSurfaceRenderer`, `SegmentSkipper` events for the
  skip button, `AvailableTracks` for menus; maps `core:settings` (`AppSettings.PlaybackSpeed`,
  `AppSettings.PreferredCodec` = `VideoCodec.name` or `"auto"`) to `PlaybackPreferences`.
- `third-party`: implements `SegmentProvider` with SponsorBlock; actions from `core:database` `sponsorblock_category`.
- `app-shells`: binds engine implementations and `NoOpFrameRateController` on non-TV devices in DI.

```
core:common ← player:api → core:model
player:api ← player:testing → core:testing         (test source sets only)
player:api ← player:media3, player:mpv, feature/player-ui, data/sponsorblock
```

## 7. Resolved decisions

All proposals below were accepted by the coordinator on behalf of the user. The `:core:model` additions M1–M6 in
§6.2 are authoritative; the youtube-newpipe spec adopts them verbatim.

1. **Compose in `:player:api`?** `VideoSurfaceRenderer` needs `@Composable`/`Modifier`.
   *Decision*: yes — depend on `compose.runtime` + `compose.ui` only (no material/foundation); a separate
   `:player:api-compose` module is not worth it since every consumer is a Compose module anyway.
2. **Where do fakes and the contract suite live?** KMP has no `testFixtures`.
   *Decision*: new `:player:testing` module (§3.8), test-only, mirroring `:core:testing`; not in `:core:testing`
   (would invert layering).
3. **Software decoding default.** AV1/VP9 software decoding is too slow on most TV SoCs.
   *Decision*: no default in `PlaybackPreferences`; `app-shells` passes `false` on TV (leanback feature), `true` on
   phones and Desktop. H.264 is hardware-decoded everywhere we target, so a TV always has a fallback. Expose a
   user toggle later in settings.
4. **Expired stream URLs.** Who re-resolves on HTTP 403?
   *Decision*: the engine reports `PlayerError.SourceExpired` and keeps `progress.position`; the player-ui
   ViewModel re-fetches `StreamInfo` once and calls `load(..., startPosition = position)`. No resolver lambda in
   `PlaybackItem`, so `:player:api` stays independent of the data layer.
5. **AFR resolution switching.** SmartTube can also switch resolution.
   *Decision*: MVP switches refresh rate only at the current resolution (fewer HDMI re-syncs); resolution switching
   can be added later as an `AfrSettings` flag without API breaks.
6. **Live quality selection.** HLS variants are only known to the engine.
   *Decision*: live is `Auto` only in MVP (`qualities` empty, UI hides the menu); manual live quality is a follow-up.
7. **Subtitle rendering.** Native (ExoPlayer `SubtitleView` / mpv OSD) or Compose?
   *Decision*: engines expose `cues` and disable native rendering; player-ui renders them in Compose, giving one
   TV-sized style on all platforms. Requires WebVTT URLs (M4).
8. **Threading of commands.** *Decision*: main thread only (ExoPlayer and MediaSession require the application
   looper; mpv is thread-safe so it does not care). Flows may be collected anywhere.
9. **Default speed set and range.** *Decision*: range 0.25–4.0 (both engines support it with pitch correction); the
   UI offers 0.25, 0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, 2.5, 3, 4 — a UI concern, not part of the API.
10. **Should `SegmentSkipper` mark segments as viewed (SponsorBlock "viewed" ping)?** *Decision*: no in this task;
    `third-party` can observe `SegmentEvent.Skipped` and send it if the user opted in.

## 8. Implementation notes

Deviations/additions made by the implementation PR (each also reflected in the sections above):

1. `Selection.codec` is nullable: live items have no per-stream selection, so there is no honest codec to report.
2. `RequestHeaderPolicy` (§3.1.1, AC-38) — the engine contract for `StreamInfo.requestHeaders`, kept as shared code so
   both engines decide identically; `PlaybackItem.headers` defaults to `streams.requestHeaders`; header values with
   CR/LF are rejected (header injection).
3. `AudioStream.audioTrackId` / `SubtitleTrack.subtitleId` extension properties encode the §3.2 ID rules once.
4. `PlayerError` subtypes use private constructors + companion `invoke` so sanitization cannot be bypassed.
5. Ordering guarantees in `PlayerController`: `release()` passes through Idle; a seek's `PositionDiscontinuity` is
   emitted before `progress` changes (both needed by `AutoFrameRate`/`SegmentSkipper`, which only observe flows).
6. `:player:testing` shapes in §3.8 (contract hooks, `RecordedRequest`, fake parameters) so real engines, whose
   playback runs in real time and cannot be scripted, can run the same suite.
7. AC-35 is enforced by `:player:api:verifyPlayerApiBoundaries` (wired into `check`): only `commonMain`/`commonTest`
   source directories, and no `androidx.media3`, `mpv`, `net.java.dev.jna` or `newpipe` component in the resolved
   Desktop/Android runtime dependency graphs.
8. Review round 1: `StreamInfo`/`PlaybackItem` keep defensive copies of their lists/maps, so validated headers and URLs
   cannot be changed later through a caller's mutable collection (AC-2, core-modules AC-38); codec choice honours
   `preferHdr` (step 4, AC-11) and `Fixed(q)` matches `isHdr` first (step 5, AC-10); `AutoFrameRate` restores from
   the collector's `finally` (scope cancellation) and resumes only its own pause; the contract checks AC-19 gaps on an
   overridable `now()` clock including the first/last gap, proves AC-21 re-selection through `state.current`, and
   asserts that `release()` passes through Idle (AC-23).
