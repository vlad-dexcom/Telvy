# Spec: player-media3

Task `player-media3` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `player-api`
([spec](player-api.md), implemented in `:player:api` + `:player:testing`). Consumes `StreamInfo` as produced by
`youtube-newpipe` ([spec](youtube-newpipe.md) §3.1, §3.4). Blocks `features-public` (Android playback).
Status: **approved** — decisions in §7 (accepted by the coordinator on behalf of the user). The implementation PR must
reference the acceptance-criteria IDs (`AC-n`) below in test names/KDoc and in its description.

## 1. Goal

Provide `:player:media3`, the Android engine behind the `:player:api` contracts, built on Media3 ExoPlayer, which:

- implements `PlayerController`, `DecoderCapabilities`, `FrameRateController` and `VideoSurfaceRenderer` exactly as
  specified in player-api §3, calling `StreamSelector` and `RequestHeaderPolicy` and not re-implementing them;
- plays YouTube's **separate video-only and audio streams** together: a locally generated DASH manifest
  (`SegmentBase` with `initRange`/`indexRange`, core-modules M2) for adaptive bitrate and fast seeking, with a
  `MergingMediaSource` fallback for streams without ranges; HLS/DASH URLs for live;
- sends `PlaybackItem.headers` (= `StreamInfo.requestHeaders`) **only** to the stream's own host, checked on every
  redirect hop, over the hardened HTTPS-only OkHttp stack from `:core:network`;
- selects codecs by **hardware decoder support** (`MediaCodecList`), with software AV1/VP9 decoding impossible on TV
  even if selection were bypassed;
- plays HDR (HDR10/HLG) when the decoder and the display support it, and reports what is actually rendered;
- switches the display refresh rate on TV (AFR) through `FrameRateController` (refresh rate only, player-api §7
  decision 5);
- exposes audio-track, speed and subtitle control, delivering subtitle cues as `SubtitleCue`s with native subtitle
  rendering disabled (player-api §7 decision 7);
- publishes a `MediaSession` (remote/Assistant/Bluetooth transport controls) and offers Picture-in-Picture;
- passes the shared `PlayerControllerContract` (player-api AC-17…AC-23, AC-38) as a Robolectric host test inside
  `./gradlew prePr`.

Module: `:player:media3`, package `tv.telvy.player.media3`, Android target only (§7 decision 1), `minSdk 28`,
`explicitApi()`. Everything above API 28 is behind `Build.VERSION.SDK_INT` checks (lint `NewApi` = error).

## 2. Out of scope

- Shared decision logic (stream/codec/quality/audio/subtitle selection, frame-rate matching, `AutoFrameRate`,
  `SegmentSkipper`, header policy) — already in `:player:api`; this task only calls it.
- Desktop playback (`player-mpv`).
- Player UI: overlay, controls, track menus, subtitle drawing (Compose, `player-ui` in `features-public`). This module
  only provides the video surface and the cue stream.
- Resolving/re-resolving streams and PoTokens — on `PlayerError.SourceExpired` the caller re-resolves
  (player-api §7 decision 4).
- DI bindings, TV detection, `AndroidManifest.xml` of the app (`supportsPictureInPicture`, `configChanges`) —
  `app-shells`; this task documents what the app must declare (§6.3).
- Background audio, `MediaSessionService`, media notification, mobile PiP, casting, downloads, offline cache
  (plan P2/P3; §7 decisions 6, 7).
- Manual quality for live streams (player-api §7 decision 6), OTF/post-live DVR streams (youtube-newpipe §7
  decision 4), SABR.
- Media3 extension decoders (`decoder-av1`/`dav1d`, `decoder-vp9`, `decoder-ffmpeg`) and tunneled playback (§7 decision 11).
- Resolution switching in AFR (player-api §7 decision 5); `Surface.setFrameRate` hints (§7 decision 5).

## 3. Public interfaces

Signatures are normative for names and semantics; minor shape changes (extra default parameters) are allowed if this
spec is updated in the same PR. All `:player:api` types are used as defined in player-api §3.

### 3.1 Configuration and controller

```kotlin
package tv.telvy.player.media3

public data class Media3Config(
    /** Device is a TV (leanback). Enables the TV-only renderer guard (AC-12) and AFR support (AC-14). */
    val isTv: Boolean,
    /** Media3's global log level stays LOG_LEVEL_OFF unless true (debug builds only; §5 row 3.8). */
    val verboseLogging: Boolean = false,
)

/**
 * ExoPlayer-backed [PlayerController]. Must be created, used and released on the main thread
 * (player-api §7 decision 8); any command from another thread throws IllegalStateException.
 *
 * [callFactory] must be the hardened media client from :core:network (§3.6); it is the only transport used for
 * media, manifests, subtitles and session artwork. [decoders] is normally [MediaCodecDecoderCapabilities].
 */
public class Media3PlayerController(
    context: Context,
    callFactory: okhttp3.Call.Factory,
    decoders: DecoderCapabilities,
    config: Media3Config,
) : PlayerController
```

Behaviour (normative):

- **Selection**: `load` and every `set*` preference change call `StreamSelector.select(item, prefs, decoders)`.
  `NoPlayableVideo`/`NoPlayableAudio` → status `Error` with `PlayerError.UnsupportedFormat` (player-api AC-14).
- **Media source** for a `Selection` (VOD):
  - If every stream in `selection.video` and `selection.audio` has `initRange`, `indexRange` and `mimeType`, the
    controller builds a DASH MPD in memory (`type="static"`; `mediaPresentationDuration` from
    `StreamInfo.duration` when set (youtube-newpipe), otherwise probed once per item from the selected audio stream's
    index through `StreamDataSource` — fMP4 `sidx` (sum of subsegment durations) or WebM `Segment/Info` duration in the
    init range — before the MPD is built; Media3's `DashManifestParser` rejects a static MPD without a duration. If the
    probe fails, the progressive fallback below is used. Status stays `Loading` while probing) with one video
    `AdaptationSet` containing exactly the `selection.video` candidates in order (`Fixed` → one representation, `Auto` → the ABR set), one audio `AdaptationSet` containing
    only `selection.audio`, each `Representation` with `codecs`, `mimeType`, `bandwidth`, `width`/`height`,
    `frameRate`, `SegmentBase indexRange` + `Initialization range` and an XML-escaped `BaseURL` (`codecs` = the
    `codecs` parameter of `mimeType` if present, else the RFC 6381 family of `VideoStream.codec` — `av01`/`vp9`/`avc1`
    — or `AudioStream.codecName`; `mimeType` without parameters); it is parsed with
    `DashManifestParser` and played with `DashMediaSource.Factory.createMediaSource(manifest, mediaItem)`.
    The MPD never contains header values and is never logged.
  - Otherwise a `MergingMediaSource` of one `ProgressiveMediaSource` for `selection.video.first()` and one for
    `selection.audio` (no ABR).
  - The selected subtitle (WebVTT, core-modules M4) is merged as a side-loaded `text/vtt` source: a
    `ProgressiveMediaSource` whose only extractor is Media3's `SubtitleExtractor` (subtitles parsed during extraction,
    Media3's default since 1.4; `SingleSampleMediaSource` would need the deprecated legacy text decoding).
- **Live**: `HlsMediaSource` for `streams.hlsUrl`, else `DashMediaSource` for `streams.dashUrl` (§7 decision 10); adaptive
  only; no subtitles in MVP.
- **Re-selection** (`setVideoQuality`/`setCodecPreference`/`setAudio`/`setSubtitles`): rebuild the source and
  `setMediaSource(source, currentPosition)` + `prepare()`, keeping `playWhenReady` (§7 decision 8).
- **Renderers**: `DefaultRenderersFactory` with `EXTENSION_RENDERER_MODE_OFF`, decoder fallback enabled, and a
  `TelvyMediaCodecSelector` (§3.3). `setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)` so
  ExoPlayer never fights `AutoFrameRate` over the display mode.
- **Speed / volume**: `PlaybackParameters(speed, pitch = 1f)` (pitch preserved); `player.volume`.
- **State**: `PlayerState`/`PlaybackProgress`/`PlayerEvent` are derived from `Player.Listener` +
  `AnalyticsListener` callbacks on the main looper. `CurrentFormat` comes from the rendered video `Format`
  (`codecs` → `VideoCodec`, size, `frameRate`, `isHdr` = `colorInfo.colorTransfer` ∈ {ST2084, HLG}), the decoder name
  reported by `onVideoDecoderInitialized` (→ `DecoderKind` with the same classification as §3.3) and the selected
  audio/subtitle IDs. Progress is refreshed by a handler created from the player's `Clock` every 250 ms while
  playing, and immediately after load/seek/discontinuity.
- **Seeks**: `seekTo` emits `PositionDiscontinuity(reason)` before `progress` changes (player-api §8 note 5);
  discontinuities reported by ExoPlayer itself for seeks it did not originate (e.g. from the `MediaSession`) are
  emitted with `SeekReason.User`.
- **Errors** (`PlaybackException` → `PlayerError`):

  | Cause | `PlayerError` |
  |---|---|
  | `InvalidResponseCodeException` 403/410 for a request to a stream host (the host of one of the item's own stream URLs: video/audio, `hlsUrl`, `dashUrl`) | `SourceExpired` (position kept) |
  | Other HTTP status, `ERROR_CODE_IO_*`, timeouts, cleartext/redirect rejections (§3.6) | `Network` |
  | `ERROR_CODE_DECODER_*`, `ERROR_CODE_DECODING_*` except format-unsupported | `Decoder` |
  | `ERROR_CODE_PARSING_*`, `ERROR_CODE_DECODING_FORMAT_*` | `UnsupportedFormat` |
  | anything else | `Unknown` |

  `detail` is built only from `PlaybackException.errorCodeName`, the HTTP status code and the request host — never
  from exception messages, `DataSpec`s or URIs.
- **Decoder recovery** (`DecoderRecovery`): a video-renderer error with `ERROR_CODE_DECODER_INIT_FAILED` or
  `ERROR_CODE_DECODING_FAILED` on a non-live item is not surfaced at once. The first failure of the selected codec
  re-prepares the same selection at the current position (some TV SoCs restart a crashed codec process, e.g. the
  MediaTek Codec2 HAL dying while another app holds the hardware encoder). A second failure of that codec excludes
  it: `StreamSelector` runs again with that codec reported `Unsupported`, and playback resumes at the position with
  another codec. When no codec is left the error maps to `Decoder` as in the table. The budget is per `load()`;
  re-selections keep it. Audio decoder errors are not recovered.

### 3.2 Video surface

```kotlin
/** SurfaceView-based (HDR-capable, secure-output-capable) surface; no PlayerView, no SubtitleView. */
public object Media3VideoSurfaceRenderer : VideoSurfaceRenderer   // controller must be a Media3PlayerController

/** Pure layout helper used by the renderer (unit-tested). */
internal fun videoLayoutSize(video: IntSize, container: IntSize, scaleMode: ScaleMode): IntSize
```

`VideoSurface` hosts a `SurfaceView` through `AndroidView`, calls `setVideoSurfaceView` on attach and
`clearVideoSurfaceView` on detach. `Fit` letterboxes, `Fill` stretches to the container, `Zoom` scales to cover and
crops (clipped).

Screen wake: the controller sets the attached `SurfaceView`'s `keepScreenOn` to `PlayerState.keepsScreenOn` on every
state publish, so the window holds `FLAG_KEEP_SCREEN_ON` while playing, loading or buffering with play intent (also in
PiP and on phones) and lets the device sleep/start the screensaver when paused, ended, failed or idle. A replaced,
detached or released view is reset to `false`. No `setWakeMode` (CPU/Wi-Fi locks are for background playback, which
is out of scope; they do not stop the screensaver).

Surface loss: when the attached `SurfaceView`'s surface is destroyed (the activity stopped: TV standby, app in the
background, a screen pushed over the player) while an item is loaded and not ended, the controller pauses and
`stop()`s ExoPlayer, which releases every decoder; item, selection and position are kept. A new surface or `play()`
prepares again at that position, still paused unless `play()` asked. Hardware decoders kept across a TV's suspend
are unsafe: on a Philips/MediaTek TV (0.1.2), decoding again after DDR standby panicked the kernel
(`miup_hit_panic`) and rebooted the TV (AC-32).

### 3.3 Decoder capabilities and the TV renderer guard

```kotlin
/** MediaCodecList-backed DecoderCapabilities; results are cached per argument tuple (player-api §3.3: cheap, pure). */
public class MediaCodecDecoderCapabilities(context: Context) : DecoderCapabilities
```

Rules:

- MIME: `AV1` → `video/av01`, `VP9` → `video/x-vnd.on2.vp9`, `H264` → `video/avc`; audio `codecName` `opus` →
  `audio/opus`, `mp4a.*` → `audio/mp4a-latm`, anything else → `Unsupported`.
- A decoder qualifies if `VideoCapabilities.areSizeAndRateSupported(width, height, fps)` (audio: any decoder for the
  MIME). For `hdr = true` it must also advertise the HDR profile (`VP9Profile2HDR`/`VP9Profile2HDR10Plus`,
  `AV1ProfileMain10HDR10`/`HDR10Plus`), **and** the default display must report HDR10 or HLG in
  `Display.getHdrCapabilities()`; otherwise `Unsupported` (no washed-out tone-mapped HDR).
- `Hardware` if any qualifying decoder is hardware: API 29+ `MediaCodecInfo.isHardwareAccelerated`; API 28 name
  heuristic — names starting with `OMX.google.`, `c2.android.`, `c2.google.` or containing `ffmpeg`/`.sw.` are
  software. Else `Software` if a software decoder qualifies, else `Unsupported`.

```kotlin
/** Internal MediaCodecSelector installed in DefaultRenderersFactory. */
internal class TelvyMediaCodecSelector(isTv: Boolean) : MediaCodecSelector
```

On TV it drops software decoders (same classification) for `video/av01` and `video/x-vnd.on2.vp9`, so neither
decoder fallback nor a selection bug can start software AV1/VP9 on a TV SoC. H.264 and all audio decoders are not
filtered. Together with `allowSoftwareDecoding = false` that `app-shells` passes on TV (player-api §7 decision 3),
selection and rendering agree.

### 3.4 Frame-rate control (AFR)

```kotlin
/** Window-scoped FrameRateController for TV; phones use NoOpFrameRateController (bound by app-shells). */
public class DisplayFrameRateController(window: Window, config: Media3Config) : FrameRateController, AutoCloseable
```

- `supportedModes` = `display.supportedModes` mapped to `DisplayMode(modeId, physicalWidth, physicalHeight,
  refreshRate)`; `currentMode` = `display.mode`; both updated from a `DisplayManager.DisplayListener`.
- `isSupported` = `config.isTv` and at least two distinct refresh rates exist at the current resolution.
- `switchTo(mode)`: sets `window.attributes.preferredDisplayModeId = mode.id` and suspends until the listener reports
  that mode (→ `true`) or 5 s pass (→ `false`). The first successful call remembers the mode active before it.
- `restore()`: sets `preferredDisplayModeId` back to the remembered original mode id, then forgets it; no-op if
  nothing was switched. `close()` unregisters the listener.
- `AutoFrameRate` (from `:player:api`) is the only caller; matching uses `CurrentFormat.frameRate`
  (`Format.frameRate`, e.g. 23.976).

### 3.5 MediaSession and Picture-in-Picture

```kotlin
/**
 * Activity-scoped Media3 MediaSession over the controller (no service, §7 decision 7). Connected controllers get
 * transport commands only; every command is routed through the PlayerController.
 */
public class Media3MediaSession(
    context: Context,
    controller: Media3PlayerController,
    sessionActivity: PendingIntent?,        // must be FLAG_IMMUTABLE (checked on API 31+, where isImmutable exists)
) : AutoCloseable

public class PictureInPictureHelper(activity: ComponentActivity, controller: Media3PlayerController) : AutoCloseable {
    /** FEATURE_PICTURE_IN_PICTURE present. */
    public val isSupported: Boolean
    public val isInPictureInPicture: StateFlow<Boolean>
    /** Updates PictureInPictureParams (aspect ratio, actions, API 31+ auto-enter) from the controller state. */
    public fun setAutoEnterEnabled(enabled: Boolean)
    /** Returns false if unsupported or the system refused. */
    public fun enter(): Boolean
    /** Call from Activity.onPictureInPictureModeChanged. */
    public fun onModeChanged(isInPictureInPicture: Boolean)
}
```

MediaSession rules:

- The session player is a `ForwardingPlayer` whose available commands are exactly: play/pause, prepare, stop,
  seek to default position / in current item / back / forward, get current media item, get metadata, get timeline;
  playlist, media-item, speed, volume, track-selection and custom commands are removed. Each forwarded command calls
  the matching `PlayerController` method (seeks via `seekTo(…, SeekReason.User)` so `SegmentSkipper`/`AutoFrameRate`
  observe them).
- `Callback.onConnect` accepts every controller with that command set and no custom commands; `onAddMediaItems`,
  `onSetMediaItems` and `onPlaybackResumption` return a failed future (`ERROR_NOT_SUPPORTED`).
- Session metadata: title, artist and artwork URI from `PlaybackItem.metadata`. Artwork is loaded by a
  `BitmapLoader` on the same media transport (§3.6), so it gets no item headers (artwork host ≠ stream host).
- Released on `close()` and when the controller is released.

PiP rules: aspect ratio = current video aspect clamped to [1 : 2.39, 2.39 : 1] (default 16:9); actions are
play/pause `RemoteAction`s whose `PendingIntent`s are `FLAG_IMMUTABLE` with an explicit package, delivered to a
receiver registered at runtime with `ContextCompat.RECEIVER_NOT_EXPORTED`; `setAutoEnterEnabled` uses
`PictureInPictureParams.Builder.setAutoEnterEnabled` only on API 31+ (on 28–30 the app calls `enter()` from
`onUserLeaveHint`). MVP enables PiP on TV only (§7 decision 6).

### 3.6 Media transport (internal) and `:core:network` addition

```kotlin
// :core:network, jvmCommonMain (new public API, §7 decision 2)
/**
 * OkHttp client for media. Built from the same `applyTelvyPolicy()` as the Ktor engine's client (TLS 1.2/1.3
 * MODERN_TLS spec only — no CLEARTEXT, system trust store and hostname verifier), plus: followRedirects(false),
 * followSslRedirects(false), retryOnConnectionFailure(false); no interceptors/network interceptors, no
 * Authenticator/proxy Authenticator (NONE), CookieJar.NO_COOKIES, no Cache. Redirects are followed and re-validated
 * (https only, per hop) by the caller — StreamDataSource below.
 */
public fun createMediaOkHttpClient(): OkHttpClient

// :player:media3, internal
internal class StreamDataSource(
    upstream: HttpDataSource.Factory,          // OkHttpDataSource.Factory(callFactory) in production
    item: () -> PlaybackItem?,                 // the item currently loaded
    recorder: RequestRecorder? = null,         // test hook (AC-38 RecordedRequest)
) : DataSource
```

Every media request (segments, ranges, manifests, HLS playlists, subtitles, session artwork) goes through
`StreamDataSource`:

1. The `DataSpec` URI must be `https` with a host and no user info, else `HttpDataSourceException` (→ `Network`).
2. Request headers are **replaced** by `RequestHeaderPolicy.headersFor(item, url)`.
3. OkHttp never follows redirects (client policy); on 301/302/303/307/308 `StreamDataSource` resolves `Location`,
   re-applies steps 1–2 for the new URL (so a cross-host hop loses the item headers) and retries, at most 5 hops;
   more → `Network` error.
4. Each hop (URL + headers actually sent) is reported to `recorder` when set.

No `DefaultHttpDataSource`, `DefaultDataSource.Factory(context)` or Media3 default `BitmapLoader` is used anywhere
in the module.

## 4. Acceptance criteria

Each AC maps to at least one test named/annotated with its ID. **Host** = `androidHostTest` run by `./gradlew prePr`
under Robolectric (offline, §6.1) with Media3 `FakeClock` and `ShadowMediaCodecConfig`; **Unit** = plain JVM
`androidHostTest` without Android framework behaviour. **Manual** = device checks from §4.1, not part of `prePr`,
results stated in the implementation PR.

**Contract (Host)**
- AC-1 `Media3PlayerControllerContractTest` subclasses `PlayerControllerContract` and passes every inherited test
  (player-api AC-17…AC-23, AC-38) against a real `Media3PlayerController` under Robolectric:
  - `playableItem()` points to committed fixture media (§6.1: ≥ 10 s, H.264 + VP9 video-only at two heights each
    with `initRange`/`indexRange`, two audio tracks `en` default / `de`, one `en` WebVTT subtitle), served by a fake
    `HttpDataSource.Factory` below `StreamDataSource` that maps fixture `https://` URLs to test resources;
  - `itemWithRequestHeaders()` uses the same media on `PlayerFixtures.STREAM_HOST` with headers and the subtitle on
    `www.youtube.com`, and includes one stream URL that redirects to a second googlevideo-like host;
  - `recordedRequests` returns the `RequestRecorder` log; `induceFailure` makes the fake upstream fail the next
    read with an `IOException`;
  - the main looper and `FakeClock` are driven in lockstep with the test scheduler (§7 decision 9), so the suite runs on
    virtual time in under 60 s for the module.
- AC-2 No test in the module (contract included) opens a real socket: the Robolectric run passes with networking
  disabled (`robolectric.offline=true`, and the fake upstream throws on unknown URLs).

**Media sources (Host)**
- AC-3 For a VOD selection whose streams all have ranges, the generated MPD (captured before parsing) has one video
  `AdaptationSet` with exactly the `Selection.video` candidates in order (1 for `Fixed`, all for `Auto(maxHeight)`),
  one audio `AdaptationSet` with exactly `Selection.audio`, and per representation the stream's `codecs`, `mimeType`,
  `bandwidth`, `width`, `height`, `frameRate`, `indexRange`, `Initialization range` and its URL XML-escaped (fixture
  URL with `&` and `"`); it contains no header value; the player's source is a `DashMediaSource`.
- AC-4 If any selected stream lacks `initRange`/`indexRange`, the source is a `MergingMediaSource` of progressive
  sources for `selection.video.first()` and `selection.audio` and playback of the fixture still reaches `Ready`. A
  selected subtitle is added as a `text/vtt` side-loaded source in both cases; `SubtitlePreference.Off` adds none.
- AC-5 Live items use `HlsMediaSource` when `hlsUrl` is set (even if `dashUrl` is too), else `DashMediaSource` for
  `dashUrl`; `state.tracks.qualities` is empty.
- AC-6 Each re-selection command rebuilds the source with the new `Selection` (asserted via the captured MPD: new
  codec / height / audio stream / subtitle) at the previous position (±1 s) with the previous `playWhenReady`.

**Request headers and transport (Host + Unit)**
- AC-7 `StreamDataSource` (Unit, fake upstream): sends exactly `RequestHeaderPolicy.headersFor(item, url)` on every
  request, replacing any headers on the incoming `DataSpec`; a redirect from the stream host to another host is
  followed **without** the item headers; a redirect back to the stream host carries them again; a redirect to
  `http://`, to a URL with user info or with an unparsable `Location` fails without contacting that URL; the 6th
  redirect fails; a non-`https` `DataSpec` fails before reaching the upstream. Each hop is recorded once.
- AC-8 During AC-1 playback with subtitles and a `Media3MediaSession` showing artwork, the recorder contains requests
  for video, audio, subtitle and artwork URLs, i.e. all of them went through `StreamDataSource`; a source scan check
  (wired into `check`) fails if `:player:media3` main code references `DefaultHttpDataSource`,
  `DefaultDataSource`, `DataSourceBitmapLoader` or `CacheBitmapLoader`.
- AC-9 `createMediaOkHttpClient()` (`:core:network` `jvmCommonTest`): its `connectionSpecs` equal those of the core
  client built by `buildOkHttpClient()` (TLS 1.3/1.2 `MODERN_TLS` only, no `CLEARTEXT`), and it uses the platform
  default `sslSocketFactory`/`hostnameVerifier` (same as the core client); `followRedirects`, `followSslRedirects`
  and `retryOnConnectionFailure` are `false`; `interceptors` and `networkInterceptors` are empty; `authenticator` and
  `proxyAuthenticator` are `Authenticator.NONE`; `cookieJar` is `CookieJar.NO_COOKIES`; `cache` is `null`.
  `ForbiddenSecurityApi` passes on both modules.
- AC-29 Redirects with the real media client (`:player:media3` Unit): `StreamDataSource` over
  `OkHttpDataSource.Factory(createMediaOkHttpClient())`, with responses supplied by a test interceptor added to a
  `newBuilder()` copy of that client, receives each 3xx unfollowed by OkHttp; it issues the next hop only for an
  `https` `Location` without user info (plan §3.1); an `http://` `Location` fails with `PlayerError.Network` and
  nothing is requested from it; a `Set-Cookie` on the first hop produces no `Cookie` header on the second.

**Codecs and HDR (Host, `ShadowMediaCodecList` + `ShadowDisplay`, run with `@Config(sdk = [28, 34])`)**
- AC-10 `MediaCodecDecoderCapabilities.video` returns `Hardware` for a hardware decoder (API 34:
  `isHardwareAccelerated`; API 28: e.g. `OMX.amlogic.vp9.decoder`), `Software` when only `c2.android.*`/
  `OMX.google.*` decoders exist, `Unsupported` for no decoder or when `areSizeAndRateSupported` is false (e.g.
  2160p60 on a 1080p decoder); `audio("opus")`/`audio("mp4a.40.2")` map to their MIME types and unknown names are
  `Unsupported`. Repeated calls return the cached result without querying `MediaCodecList` again.
- AC-11 `hdr = true` is `Hardware`/`Software` only when the decoder lists the HDR profile **and** the display reports
  HDR10 or HLG; an HDR-capable decoder on an SDR display → `Unsupported`, so `StreamSelector` with
  `preferHdr = true` picks SDR there.
- AC-12 With `Media3Config(isTv = true)`, `TelvyMediaCodecSelector` returns no software decoder for `video/av01` and
  `video/x-vnd.on2.vp9` (also with decoder fallback / secure variants requested) and returns software H.264 and audio
  decoders unchanged; with `isTv = false` software AV1/VP9 decoders are returned. The renderers factory uses
  `EXTENSION_RENDERER_MODE_OFF`.
- AC-13 `state.current` after AC-1's fixture reaches `Ready` reports the rendered codec, size, `frameRate` from the
  `Format`, `decoder` classified from the initialized decoder name, the selected `AudioTrackId`/`SubtitleId`, and
  `isHdr = true` only for a fixture `Format` with `colorTransfer` ST2084 or HLG.

**AFR (Host, `ShadowDisplay`/`ShadowDisplayManager`)**
- AC-14 `DisplayFrameRateController` maps display modes to `DisplayMode`s; `isSupported` is false with
  `isTv = false`, false with a single refresh rate at the current resolution, true on a TV with
  {1920×1080 @ 50, 59.94, 60, 23.976}.
- AC-15 `switchTo` sets `preferredDisplayModeId`, returns `true` once the display reports the mode, `false` after 5 s
  of virtual time without it; `restore()` sets the original mode id exactly once after one or more switches and is a
  no-op without a switch; `close()` unregisters the listener.
- AC-16 End-to-end: `AutoFrameRate(enabled)` + `DisplayFrameRateController` + `Media3PlayerController` playing a
  25 fps fixture on the AC-14 TV switches to 50 Hz once; `release()` of the controller restores the original mode;
  ExoPlayer's `videoChangeFrameRateStrategy` is `OFF`.

**Audio, speed, subtitles (Host)**
- AC-17 `setSpeed(s)` results in `player.playbackParameters == PlaybackParameters(s, 1f)`; `setVolume(v)` in
  `player.volume == v`; both also applied from `PlaybackPreferences.speed` on `load`.
- AC-18 `setAudio(Track(de))` plays the `de` stream (captured MPD / merging source) and `state.current.audioTrack`
  becomes `de`; `tracks.audioTracks` equals the selector's list.
- AC-19 With `SubtitlePreference.Language("en")`, `cues` emits the fixture's WebVTT cue texts (plain text, styling
  dropped, lines joined with `\n`) while their time ranges are playing and `emptyList()` between cues, after
  `setSubtitles(Off)` and after `stop()`; the module never creates a `SubtitleView`/`PlayerView` (source scan as in
  AC-8).

**Errors, logging, threading (Host)**
- AC-20 Error mapping per §3.1 table, one test per row (fake upstream 403, 410, 500, `IOException`, decoder-init
  failure via `ShadowMediaCodec`, unparsable media, unknown); `SourceExpired` keeps `progress.position`. With an
  upstream exception whose message contains `https://…googlevideo.com/…&sig=SIG&pot=POT`, neither
  `PlayerError.detail` nor `state.toString()` contains `://`, `SIG` or `POT`.
- AC-21 After constructing a controller with default `Media3Config`, `androidx.media3.common.util.Log.getLogLevel()`
  is `LOG_LEVEL_OFF`; with `verboseLogging = true` it is `LOG_LEVEL_ALL`. No `EventLogger` is attached.
- AC-22 Every `PlayerController` command called from a background thread throws `IllegalStateException`;
  `release()` releases the ExoPlayer and an attached `Media3MediaSession`, and no `progress` update happens after it.

**MediaSession and PiP (Host)**
- AC-23 A `MediaController` connected to `Media3MediaSession` (Robolectric, same process, plus a second
  `ControllerInfo` with a foreign package name) sees exactly the §3.5 command set; play/pause/seek from it change
  `state`/`progress` and the seek emits `PositionDiscontinuity(reason = User)`; `setMediaItem`, `addMediaItems`,
  `setPlaybackSpeed` are unavailable; `onAddMediaItems`/`onSetMediaItems` fail; metadata title/artist/artwork match
  `PlaybackItem.metadata`. A mutable `sessionActivity` `PendingIntent` is rejected with `IllegalArgumentException`.
- AC-24 `PictureInPictureHelper`: `isSupported` follows `FEATURE_PICTURE_IN_PICTURE`; `enter()` returns false when
  unsupported; params aspect ratio is the video aspect clamped to [1:2.39, 2.39:1] (21:9 stays, 1:3 → 1:2.39); action
  `PendingIntent`s are immutable with an explicit package; the receiver is registered not-exported and toggles
  play/pause; `setAutoEnterEnabled` sets `autoEnterEnabled` on API 31+ only (`@Config(sdk = [28, 31])`).

**Module, build, surface**
- AC-25 The merged library manifest of `:player:media3` declares no activity, service, receiver or provider, and the
  module's own manifest adds no permission beyond `INTERNET`.
- AC-26 `verifyPlayerMedia3Boundaries` (wired into `check`) fails if the module has non-Android source sets or if
  its runtime classpath contains `org.jetbrains.compose.material*`, `newpipe`, `mpv`/`jna`, Media3 `decoder-*`
  extensions, `media3-ui` or `media3-cast` (and the source scan of AC-8/AC-19 runs in the same task).
- AC-27 `videoLayoutSize` (Unit): 16:9 video in a 4:3 container → `Fit` letterboxed to full width, `Fill` = container,
  `Zoom` covers the container (full height, cropped width); a 0×0 video size returns the container.
- AC-30 Decoder recovery (§3.1, `DecoderRecoveryTest`, Robolectric `ShadowMediaCodec`): a VP9 decoder whose
  `configure` fails once plays VP9 at the start position with no error; one that always fails ends `Ready` on H.264
  at the start position with VP9 gone from `tracks.codecs`; the next `load()` tries VP9 again. A live item whose video
  decoder fails reports `Decoder` with no retry and no re-selection, even when its selection names a codec. With every
  video decoder failing, AC-20's decoder row still reports `Decoder`.
- AC-31 Keep screen on (§3.2, `KeepScreenOnTest`, Robolectric): the attached `SurfaceView` has `keepScreenOn` while
  loading and playing with play intent, not after `pause()`, again after `play()`, not after `stop()`/`release()`; a
  replaced or detached view is reset and no longer updated.
- AC-32 Surface loss (§3.2, `SurfaceParkingTest`, Robolectric): a destroyed surface leaves ExoPlayer `IDLE` (decoders
  released) and paused at the same position; a new surface prepares it to `Ready`, still paused; `play()` without a
  surface prepares and plays.
- AC-28 `./gradlew prePr` passes with dependency verification metadata updated for every new artifact, including the
  Robolectric `android-all-instrumented` jar resolved through Gradle (§6.1).

### 4.1 Manual checks (implementation PR, device matrix from plan §5)

Run on Chromecast GTV, Nvidia Shield, Fire TV Stick 4K and one phone; report per device:

1. The contract suite on device: `Media3PlayerControllerContractTest` also exists in `androidDeviceTest` with the
   same fixtures and fake upstream, run with `./gradlew :player:media3:connectedAndroidDeviceTest` (real decoders,
   real surface).
2. Real YouTube VOD (via `youtube-newpipe`): 1080p/2160p, AV1 vs VP9 vs H.264 chosen by hardware support; no
   software AV1/VP9 on TV (`state.current.decoder == Hardware`); ABR switches under throttling; seek latency.
3. visionOS `User-Agent` reaches googlevideo and nothing else (proxy log on a debug build with user CA installed
   *only on the test device*; no app trust change).
4. HDR10/HLG on an HDR TV (correct output, no tone-mapped SDR), SDR fallback on a non-HDR display.
5. AFR: 23.976/24/25/29.97/50/59.94 content switches refresh rate at the current resolution and restores on exit;
   `pauseDuringSwitch` on a TV that drops audio.
6. PiP enter/exit/actions on Google TV/Shield; MediaSession: remote play/pause, Google Assistant "pause",
   Bluetooth headset buttons on the phone.
7. Live stream (HLS) playback and `SourceExpired` → re-resolve path after URL expiry (≥ 6 h or forced 403).

## 5. Plan §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | All media/manifest/subtitle/artwork traffic uses `createMediaOkHttpClient()` (TLS 1.2+, system trust store, no cleartext spec, no redirects) through `StreamDataSource`, which rejects non-`https` URLs and validates every redirect hop as HTTPS-only (AC-7, AC-8, AC-9, AC-29); the client shares the core:network TLS/cleartext policy and never retries on connection failure (AC-9). No `DefaultHttpDataSource` (AC-8); `ForbiddenSecurityApi` detekt rule covers the module, tests included. |
| 3.2 Tokens | No | The player handles no credentials. |
| 3.3 Auth header isolation | Yes | No auth interceptor, authenticator, cookie jar or cache on the media client (AC-9, AC-29). Item headers (`User-Agent`/`Referer`/`Origin` only, enforced by `PlaybackItem`) are sent only to the stream host, per hop, via `RequestHeaderPolicy` (AC-1/player-api AC-38, AC-7); subtitle/artwork hosts get none. |
| 3.4 Backups | No | Nothing persisted (no media cache in MVP). |
| 3.5 Android components | Yes | Library manifest declares no components (AC-25); no `MediaSessionService`; MediaSession exposes transport commands only and rejects media-item injection (AC-23); PiP/session `PendingIntent`s immutable with explicit package, runtime receiver not exported (AC-23, AC-24). |
| 3.6 Updates | No | — |
| 3.7 Remote JS | No | No JS or WebView; no extension decoders or native code shipped by this module (AC-26). |
| 3.8 Logs | Yes | Media3 logging off by default (AC-21), no `EventLogger`; `PlayerError.detail` built from error codes/status/host only (AC-20); generated MPDs and `DataSpec`s never logged. |
| 3.9 Privacy | Partially | Only YouTube hosts from `StreamInfo` are contacted; MediaSession metadata is visible to system controllers (title/channel/artwork) — expected platform behaviour. |
| 3.10 Supply chain | Yes | New artifacts pinned in the catalog and verification metadata (AC-28); Robolectric runtime jars resolved by Gradle, not downloaded at test time (AC-2, AC-28). |
| 3.11 R8/debuggable | Partially | Media3 ships consumer ProGuard rules; release builds of `app-shells` must keep passing `prePr` `assemble*Release` with R8. |
| 3.12 DIAL/cast | No | Future remote control drives `PlayerController`; no cast artifacts (AC-26). |

## 6. Dependencies

### 6.1 Build changes

- `settings.gradle.kts`: `include(":player:media3")`.
- Convention: new `telvy.kmp.android` plugin (Android-only KMP library target, same lint/detekt/Kover settings as
  `telvy.kmp.library` — both call one shared `configureTelvyKmp()` — host tests with `isIncludeAndroidResources = true`)
  — §7 decision 1. Robolectric config: `robolectric.offline=true` and
  `robolectric.dependency.dir` pointing at a directory filled from Gradle configurations (one per API level) resolving
  `org.robolectric:android-all-instrumented` for the SDK levels used by tests (28, 31, 34), so the jars are covered
  by dependency verification (§7 decision 3). The SDK set is pinned in one place: the block of Robolectric versions in
  the version catalog (`robolectric-sdk<API>` for library host tests, next to app-shells' `robolectric-android-all`); tests without `@Config(sdk)` run on the highest of them (host-test `targetSdk`), and any
  other level fails offline instead of downloading.
- `:player:media3` applies only the Compose compiler plugin (for `Media3VideoSurfaceRenderer`), not the Compose
  Multiplatform plugin: it has no Compose resources.
- `:player:media3` dependencies:
  - `api(projects.player.api)`, `implementation(projects.core.common)`, `implementation(projects.core.network)`;
  - catalog (new, one `media3` version ref, latest stable at implementation time): `androidx.media3:media3-exoplayer`,
    `media3-exoplayer-dash`, `media3-exoplayer-hls`, `media3-datasource-okhttp`, `media3-session`;
  - `androidx.core:core-ktx` / `androidx.activity` (already used by the app) for `ContextCompat`/`ComponentActivity`;
  - `androidHostTest`: `projects.player.testing`, `media3-test-utils`, `media3-test-utils-robolectric`,
    `org.robolectric:robolectric`, `androidx.test:core`, `androidx.test.ext:junit`, Turbine;
  - `androidDeviceTest` (manual): `projects.player.testing`, `androidx.test:runner`.
- `:core:network`: new public `createMediaOkHttpClient()` (§3.6) reusing `applyTelvyPolicy()`; OkHttp becomes an
  `api` dependency of its `jvmCommonMain` (§7 decision 2). The implementation PR updates
  [`core-modules.md`](core-modules.md) (`:core:network` public API and its acceptance criteria) accordingly.
- Fixture media (≤ 2 MB total, CC0, generated with a committed `tools/player-fixtures/generate.sh` using ffmpeg:
  test pattern + tone, fMP4/WebM with `sidx`/`Cues`, ranges recorded in a JSON next to them) under
  `player/media3/src/androidSharedTest/resources/fixtures/`, shared (with the fake upstream) by `androidHostTest` and
  `androidDeviceTest`.

### 6.2 Upstream contracts used

- player-api §3 (all of it), §3.1.1 `RequestHeaderPolicy`, §3.8 `PlayerControllerContract`/`PlayerFixtures`/
  `RecordedRequest`. If driving Robolectric needs extra hooks (§7 decision 9), they are added to `:player:testing` as
  additive `open` members with defaults that keep `FakePlayerController` passing, and player-api §3.8/§8 is updated in
  the same PR.
- core-modules M2 (`mimeType`, `initRange`, `indexRange`, `contentLength`), M4 (WebVTT), M5 (redacted `toString`);
  `StreamInfo.requestHeaders` (youtube-newpipe decision 13); optional `StreamInfo.duration` (added by youtube-newpipe,
  #20). No new `:core:model` fields.

### 6.3 Consumers

- `app-shells`: binds `Media3PlayerController` (with `createMediaOkHttpClient()`, `MediaCodecDecoderCapabilities`,
  `Media3Config(isTv = leanback)`), `Media3VideoSurfaceRenderer`, `DisplayFrameRateController` on TV /
  `NoOpFrameRateController` on phones; passes `allowSoftwareDecoding = !isTv`. The player activity declares
  `android:supportsPictureInPicture="true"`, `resizeableActivity` and `configChanges` for PiP
  (`screenSize|smallestScreenSize|screenLayout|orientation`), and creates `Media3MediaSession`/`PictureInPictureHelper`.
- `features-public` (`player-ui`): only `:player:api` types; renders `cues`; shows PiP entry where supported.
- `third-party`: unchanged (`SegmentSkipper` observes the controller).

```
player:api ← player:media3 → core:network (createMediaOkHttpClient), androidx.media3
player:testing ← player:media3 (androidHostTest / androidDeviceTest only)
app:android → player:media3        (features never depend on it)
```

## 7. Resolved decisions

All proposals below were accepted by the coordinator on behalf of the user; decision 2 carries an additional
constraint.

1. **Module shape.** `telvy.kmp.library` always adds a Desktop target, which would compile an empty jar here.
   *Decision:* add `telvy.kmp.android` (Android-only KMP library, extracted from the existing convention so lint/
   detekt/Kover settings stay identical); code in `androidMain`, tests in `androidHostTest`. Alternative: keep
   `telvy.kmp.library` with an empty `desktopMain` (simpler, but `:player:media3` would then be resolvable from
   Desktop).
2. **Where does the OkHttp client come from?** Media3 needs an `okhttp3.Call.Factory`; `core:network` only exposes
   Ktor. *Decision:* public `createMediaOkHttpClient()` in `:core:network` `jvmCommonMain`, sharing
   `applyTelvyPolicy()` (TLS, no redirects, no replay) and adding no interceptors; redirects are followed by
   `StreamDataSource` so headers are re-decided per hop. Rejected: OkHttp redirect following + network interceptor
   (cannot be exercised in tests without a TLS `MockWebServer`, which needs a custom trust store that
   `ForbiddenSecurityApi` forbids).
   *Constraint (coordinator):* the media client must share the hardened TLS/cleartext settings of the core:network
   client, carry no auth interceptor, cookies or credential cache, set `retryOnConnectionFailure(false)`, and every
   redirect must be re-validated as HTTPS-only per plan §3.1 — specified in §3.6 and verified by AC-9, AC-29 and AC-7.
3. **How does the contract suite run in `prePr`?** *Decision:* Robolectric host test (`androidHostTest`) with real
   ExoPlayer, Media3 `FakeClock`, `ShadowMediaCodecConfig` fake codecs and a fake `HttpDataSource` upstream — this
   exercises source building, `StreamDataSource`, state mapping and the header policy, but not real decoding or
   rendering. Robolectric runs offline with Gradle-resolved, verified `android-all-instrumented` jars. The same
   test class runs on a device via `androidDeviceTest` as a **manual** step (§4.1); emulators are not part of
   `prePr` (consistent with designsystem §7 decision 6 and potoken Q6).
4. **DASH manifest vs `MergingMediaSource`.** *Decision:* generated local DASH MPD whenever ranges are known (ABR,
   fast seeks, one source for all qualities of a codec); `MergingMediaSource` of progressive sources only as a
   fallback without ranges. Building the MPD as XML and parsing it with `DashManifestParser` is preferred over
   constructing `DashManifest` objects by hand (Media3's parser is well tested; the XML is easy to assert).
5. **AFR mechanism.** *Decision:* `WindowManager.LayoutParams.preferredDisplayModeId` only (works on API 28+, Fire
   TV and Google TV, refresh rate at the current resolution); ExoPlayer's own `Surface.setFrameRate` strategy OFF.
   `Surface.setFrameRate(…, FIXED_SOURCE, CHANGE_FRAME_RATE_ALWAYS)` on API 31+ is a follow-up if the device matrix
   shows TVs that ignore `preferredDisplayModeId`.
6. **PiP scope.** Plan P3 lists "PiP on mobile". *Decision:* `PictureInPictureHelper` is device-agnostic, but
   `app-shells` enables it on TV only in MVP; enabling it on phones later is a configuration change.
7. **MediaSession lifetime.** *Decision:* activity-scoped session, no `MediaSessionService` (background audio is P3,
   and a service would be an exported component); all controllers are accepted with transport-only commands so
   Assistant, remotes and Bluetooth work, while no controller can inject media items.
8. **Track switching cost.** *Decision:* every quality/codec/audio/subtitle change rebuilds the source at the
   current position (short rebuffer, simple and identical for VOD paths); optimising `Auto(maxHeight)` changes via
   `TrackSelectionParameters.setMaxVideoSize` without rebuilding is a later improvement.
9. **Driving Robolectric from the contract's coroutine tests.** The contract waits with `Flow.first` (e.g. duration,
   rendered `state.current`) outside the overridable hooks. *Decision:* `runPlayerTest` is overridden to start a
   "looper pump" in `backgroundScope` that, every 10 ms of virtual time, advances `FakeClock` by 10 ms and idles the
   main and playback loopers; virtual time then drives ExoPlayer too, so the default `awaitReady`/
   `advancePlayback`/`now()` keep working. If that proves insufficient, add additive hooks to `:player:testing`
   (§6.2) rather than forking the suite.
10. **Live: HLS or DASH first?** *Decision:* HLS when both exist (YouTube live HLS is the more widely used path and
    supports Media3 ABR well); DASH otherwise.
11. **Tunneled playback.** Lower latency AV sync on some TVs, but breaks on several SoCs and complicates cues/speed.
    *Decision:* off in MVP; revisit with the device matrix.
12. **Decoder fallback.** *Decision:* enable `setEnableDecoderFallback(true)` (helps flaky hardware decoders) — safe
    on TV because `TelvyMediaCodecSelector` never offers software AV1/VP9 there (AC-12).
13. **HDR on SDR displays.** *Decision:* treat HDR as `Unsupported` unless the display reports HDR10/HLG (AC-11), so
    `preferHdr` never yields tone-mapped HDR on SDR TVs; a "force HDR" option is not offered.

## 8. Implementation notes (implementation PR)

Deviations from the approved text above, each reflected in §3/§6 and justified here:

1. **MPD duration probe** (§3.1): Media3's `DashManifestParser` throws "Unable to determine duration of static
   manifest" for a static MPD without `mediaPresentationDuration`, so "omitted" is not possible. The MPD
   uses `StreamInfo.duration` when youtube-newpipe sets it (#20); otherwise the duration is read from the audio stream's index over the same
   `StreamDataSource` (same header/redirect rules, one small range request per item). The range is capped at
   512 KiB (larger: not read, progressive fallback), the parser is bounds-checked and honours interruption, a probe
   superseded by `load`/`stop`/`release`/re-selection is cancelled, and commands issued while probing keep the
   pending start position.
2. **Side-loaded subtitles** (§3.1): `ProgressiveMediaSource` + `SubtitleExtractor` instead of
   `SingleSampleMediaSource`; Media3 ≥ 1.4 parses subtitles during extraction and rejects raw `text/vtt` samples
   unless the deprecated legacy decoding is enabled. Still a side-loaded `text/vtt` source (AC-4).
3. **`codecs` attribute** (§3.1): `VideoStream` has no codec string, so it is derived (mimeType parameter or codec
   family) — no profile/level is claimed that the stream may not have.
4. **Session activity check** (§3.5): `PendingIntent.isImmutable()` exists from API 31; below it the flag cannot be
   inspected, so the check applies on API 31+.
5. **Test seams**: `Media3PlayerController` has an `internal` constructor taking an `HttpDataSource.Factory` and
   `Media3Hooks` (Media3 `Clock`, playback looper, `RequestRecorder`, MPD capture, codec list); no public API beyond
   §3 was added.
6. **Session `prepare`**: `prepare` is part of the §3.5 command set; Media3 issues it before "play" on an idle
   player. It is routed to the controller (re-selection at the current position, clearing an error; no-op while
   probing) instead of reaching ExoPlayer directly.
7. **MPD escaping**: control characters that XML 1.0 cannot carry are rejected (no silent dropping); such a
   selection uses the progressive path.
8. **AC-29**: OkHttp application interceptors run before redirect/cookie handling, so the canned responses prove that
   `StreamDataSource` (not OkHttp) decides every hop; a socket-level check would need a TLS `MockWebServer` (§7
   decision 2).
