# Spec: player-mpv

Task `player-mpv` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `player-api` ([spec](player-api.md),
implemented in `:player:api` and `:player:testing`). Uses `StreamInfo`/`requestHeaders` from `youtube-newpipe`
([spec](youtube-newpipe.md) §3.1, §7 decision 13) only through `PlaybackItem`. Blocks `features-public` (Desktop
player) and `packaging` (natives in MSI/DMG/DEB/RPM/AppImage).
Status: **implemented** (decisions in §7, prototype results and rendering decision in §8). Plan §6 names libmpv in
Compose Desktop as the main project risk, so the first AC group (§4.1) is a timeboxed prototype whose macOS results
are reported before the rest is implemented. Manual GPU verification on Windows/Linux is deferred to the user and
blocks only `packaging` for those OSes (§7 decision 11); so are the Windows/Linux natives (§7 decision 14).
The implementation PR(s) must reference the acceptance-criteria IDs (`AC-n`) in test names/KDoc and in the
description.

## 1. Goal

Provide `:player:mpv`, the Desktop (Windows, macOS, Linux) implementation of the `player-api` contracts on libmpv:

- `MpvPlayerController : PlayerController` that passes the shared `PlayerControllerContract` (player-api AC-17…AC-23,
  AC-38) against the real libmpv;
- `MpvVideoSurfaceRenderer : VideoSurfaceRenderer` that renders video **inside the Compose scene** so that player-ui
  overlays, subtitle cues and D-pad focus work on top of the video;
- `MpvDecoderCapabilities : DecoderCapabilities` from probing mpv hardware decoding;
- separate video and audio streams (YouTube DASH progressive URLs) played as one item, with the selection done by
  `StreamSelector` (never re-implemented);
- all VOD media bytes fetched by Kotlin through the `core:network` HTTPS-only client and handed to mpv through a
  custom stream protocol, so that `RequestHeaderPolicy` decides headers for **every** request and redirect hop;
- audio tracks, speed (pitch-corrected), volume, subtitle cues exposed via `cues` with mpv OSD/subtitle drawing
  disabled;
- hardware decoding with automatic software fallback;
- pinned, SHA-256-verified libmpv natives for every supported OS/arch, verified again at runtime before loading,
  never downloaded at runtime, built from pinned sources by a recipe in this repo.

Module: `:player:mpv`, package `tv.telvy.player.mpv`, convention `telvy.kmp.library` + `telvy.compose`,
`explicitApi()`. All code lives in `desktopMain`/`desktopTest` (see §7 decision 1). The module is Desktop-only and is
wired only from `:app:shared`'s `desktopMain` (app-shells §7 decision 1).

## 2. Out of scope

- Anything in `:player:api` (selection, AFR, segment skipping, `RequestHeaderPolicy`) — reused as-is. Desktop uses
  `NoOpFrameRateController` (player-api §6.3); display-mode switching on Desktop is not planned.
- Player UI (controls, track menus, subtitle styling, skip button) — `features-public`; this task only exposes
  `cues` and the `VideoSurface` composable.
- HDR output on Desktop: HDR streams are tone-mapped to SDR by mpv; `MpvDecoderCapabilities` reports what can be
  decoded, and `app-shells` passes `preferHdr = false` on Desktop (§7 decision 9).
- Adaptive bitrate switching between DASH representations on Desktop. `VideoQualityPreference.Auto` plays the first
  `Selection.video` candidate (best within the cap) — see §7 decision 7.
- Manual live quality (player-api §7 decision 6) and DVR/post-live seeking beyond what mpv's HLS demuxer offers.
- Resolving/refreshing streams; `SourceExpired` handling is the caller's (player-api §7 decision 4).
- Release packaging, code signing, notarization, installers — task `packaging`. This task delivers the verified
  natives, their manifest and a Gradle hook that `packaging` consumes (AC-33).
- Windows arm64 and Linux arm64 natives (follow-up; the loader fails closed with a clear error, AC-25).
- Inhibiting the OS screensaver/display sleep while playing (player-api `PlayerState.keepsScreenOn`; follow-up: macOS
  `IOPMAssertion`, Windows `SetThreadExecutionState`, Linux `org.freedesktop.ScreenSaver.Inhibit`). mpv's own
  `stop-screensaver` does not apply with the render API.
- Zero-copy GPU texture sharing with Skia (a later optimisation of the chosen rendering path, §7 decision 2).
- Picture-in-picture/always-on-top mini player, background audio, screenshots, casting.
- DI module structure beyond one Koin module (`app-shells` binds it).

## 3. Public interfaces

Signatures are normative for names and semantics; internal classes listed for orientation are not part of the API.
Everything outside this section is `internal`.

### 3.1 Entry points

```kotlin
package tv.telvy.player.mpv

/** Where verified natives live and how mpv is configured. Created once per process. */
public class MpvRuntime private constructor(/* verified MpvNatives + loaded JNA binding */) {
    public val mpvVersion: String                      // e.g. "mpv v0.42.0", the "mpv-version" property
    public val decoders: DecoderCapabilities           // MpvDecoderCapabilities, probed lazily once (§3.4)
    public companion object {
        /**
         * Verifies the natives in [nativeDir] against the build-time manifest (§3.6), then loads libmpv by absolute
         * path. Never searches PATH/LD_LIBRARY_PATH/DYLD_* and never downloads. Fails closed:
         * returns [MpvLoadResult.Unavailable] with a fixed, non-secret reason.
         */
        public fun load(nativeDir: Path = MpvNatives.defaultDir()): MpvLoadResult
    }
}

public sealed interface MpvLoadResult {
    public data class Loaded(val runtime: MpvRuntime) : MpvLoadResult
    public data class Unavailable(val reason: Reason) : MpvLoadResult
    public enum class Reason { UnsupportedPlatform, NativesMissing, NativesTampered, ApiVersionMismatch, InitFailed }
}

/**
 * Creates one controller per player screen. [httpClient] is the core:network client (HTTPS-only, system trust);
 * the controller derives a copy with redirects disabled (it follows them itself, §3.3).
 * [renderMode] defaults to RenderMode.Auto (§3.5). mpv log messages are forwarded to core:common Log after Redactor
 * (they never contain URLs, §3.3), level ≥ warn unless telvy.debug.
 */
public fun MpvRuntime.createController(
    httpClient: HttpClient,
    dispatchers: DispatcherProvider,
    renderMode: RenderMode = RenderMode.Auto,
): MpvPlayerController

public class MpvPlayerController internal constructor(/* … */) : PlayerController {
    /** Diagnostics for tests and the debug overlay; never contains URLs. */
    public val diagnostics: StateFlow<MpvDiagnostics>
}

public data class MpvDiagnostics(
    val renderPath: RenderPath?,           // what VideoSurface actually uses
    val hwdec: String?,                    // mpv "hwdec-current", e.g. "videotoolbox", "d3d11va", "vaapi", "no"
    val droppedFrames: Long,               // "frame-drop-count" + "decoder-frame-drop-count"
    val renderFps: Float?,                 // measured frames presented to Compose per second
)

public enum class RenderMode { Auto, OpenGl, Software }
public enum class RenderPath { OpenGlReadback, Software }

/** VideoSurfaceRenderer for any MpvPlayerController; ignores (no-op box) controllers of another engine. */
public object MpvVideoSurfaceRenderer : VideoSurfaceRenderer

/** Koin bindings for :app:shared desktopMain (§6.3). */
public val mpvPlayerModule: Module
```

`mpvPlayerModule` binds `MpvLoadResult` (single, `MpvRuntime.load()`), and — when `Loaded` —
`DecoderCapabilities`, a `PlayerController` factory and `VideoSurfaceRenderer`. When `Unavailable`, it binds an
`UnavailablePlayerController` whose every `load` moves to `Error(UnsupportedFormat("Video player unavailable"))`
(AC-26), so the app still starts without natives.

### 3.2 mpv options (normative)

Set before `mpv_initialize`, from Kotlin constants only (`MpvOptions`; no file, environment variable, system property
or remote source can change them; `telvy.debug` may only raise the log level). The list is **pinned to the locked mpv
version (0.42.0, `MpvOptions.PINNED_MPV`)**: AC-12 reads every value back after init, so an mpv bump that renames or
drops an option fails prePr and forces this table to be reviewed.

| Area | Options |
|---|---|
| No external config/scripts | `config=no`, `input-default-bindings=no`, `input-builtin-bindings=no`, `input-vo-keyboard=no`, `input-cursor=no`, `input-ipc-server=` (empty), `use-filedir-conf=no`, `save-position-on-quit=no`, `resume-playback=no`, `watch-later-options=` (empty), `terminal=no`. The script options `load-scripts`, `ytdl`, `osc`, `load-stats-overlay`, `load-console`, `load-commands`, `load-select`, `load-positioning`, `load-auto-profiles`, `load-osd-console` **do not exist** in our build (no Lua/JavaScript); AC-12 asserts that setting them fails with `MPV_ERROR_OPTION_NOT_FOUND` |
| No implicit file access | `sub-auto=no`, `audio-file-auto=no`, `cover-art-auto=no`, `autoload-files=no`, `access-references=no`, `demuxer-cache-dir=` (empty), `cache-on-disk=no`, `screenshot-directory=` (empty), `log-file=` (empty) |
| Network (live HLS only, §3.3) | `tls-verify=yes`, `tls-ca-file=` the distro CA bundle on Linux only (first existing of `/etc/ssl/certs/ca-certificates.crt`, `/etc/pki/tls/certs/ca-bundle.crt`, `/etc/ssl/ca-bundle.pem`, `/etc/ssl/cert.pem`), `network-timeout=15`, `demuxer-lavf-o=protocol_whitelist=[https,tls,tcp,crypto,hls]` (no `data`, `http` or `file`), `load-unsafe-playlists=no`, `user-agent` = `NetworkConfig.userAgent`, `http-header-fields=` (empty) |
| Rendering | `vo=libmpv`, `osd-level=0`, `sub-visibility=no` (cues via `sub-text`, AC-15), `video-sync=audio`, `keep-open=yes` (Ended without unloading), `idle=yes`, `hr-seek=yes`, `tone-mapping=auto`, `target-colorspace-hint=no` |
| Decoding | `hwdec=auto-safe` (GL path) / `auto-copy-safe` (software path), `hwdec-codecs=h264,vp9,av1`, `vd-lavc-dr=yes` |
| Audio | `audio-pitch-correction=yes`, `volume-max=100`, `audio-client-name=Telvy` |
| Tests only | `ao=null`, `hwdec=no` (AC-21, AC-23); video is rendered by a headless software render context |

**TLS for live HLS** (VOD never uses ffmpeg's network stack): ffmpeg is built per OS with the platform TLS backend
and the platform trust store, never below TLS 1.2 — Windows: Schannel + Windows certificate store (patched to TLS
1.2/1.3); macOS: Secure Transport + system keychain trust (patched to ≥ TLS 1.2); Linux: OpenSSL 3.5 LTS (static,
built without SSL 3/TLS 1.0/1.1) + the distro CA bundle above. Details in `tools/libmpv/README.md`.

### 3.3 Media I/O: the `telvy://` stream bridge

```kotlin
// internal
internal class StreamBridge(httpClient: HttpClient, item: PlaybackItem, recorder: RequestRecorder)
```

- VOD: the `telvy` protocol is registered with `mpv_stream_cb_add_ro`; the item is loaded as
  `loadfile telvy://v/<n>` with the option `audio-files-append=telvy://a/<n>` (separate audio, selected), and audio
  or quality switches use `audio-add`/`audio-remove` and `video-add`/`video-remove` on new `telvy://` URLs. `<n>` is
  an opaque per-load counter; the real URL never reaches mpv, its logs or its properties.
- Reads are served by Ktor `GET` with `Range: bytes=a-b` in chunks of at most 10 MiB (avoids googlevideo
  throttling on unbounded requests), with `size_fn` from `Content-Range`/`contentLength`, `seek_fn` restarting the
  chunk, and `cancel_fn` aborting the in-flight call.
- Headers for **every** request are `RequestHeaderPolicy.headersFor(item, url)`; redirects are not followed by the
  client but by the bridge (≤ 5 hops, https only, headers recomputed per hop, a non-https hop fails with
  `Network`). Every request/hop is recorded as a `RecordedRequest` for the contract (player-api AC-38).
- Subtitles are fetched the same way (policy gives no item headers on the subtitle host) and passed to mpv as a
  `telvy://s/<n>` stream with `sub-add … select`.
- HTTP 403/410 on a stream URL → `PlayerError.SourceExpired`; other HTTP/IO failures → `Network`; demuxer/decoder
  failures → `UnsupportedFormat`/`Decoder` (mapped from `mpv_end_file_reason` + `MPV_ERROR_*`).
- Live (HLS manifest) cannot go through the bridge because ffmpeg opens nested segment URLs itself.
  `loadfile <hlsUrl>` is used with the network options of §3.2, and **no item headers** are sent to any
  host (`http-header-fields` stays empty), see §7 decision 4. The live URL is passed as a command argument, never logged.
  Our ffmpeg has no DASH demuxer (it would add libxml2 as another parser of untrusted input); a live item with only
  `dashUrl` ends in `Error(UnsupportedFormat)`. YouTube live always offers HLS.
- The bridge uses its own Ktor client on the core:network engine (same TLS stack and system trust) with the
  `HttpsOnly` plugin and no redirect following, because core:network installs `HttpRedirect` explicitly (a
  `config { followRedirects = false }` copy would still follow). Redirect targets are resolved per RFC 3986.

### 3.4 Decoder capabilities

`MpvDecoderCapabilities` probes once per process, lazily, off the main thread: for AV1, VP9 and H.264 it plays a
bundled 1-second 1080p fixture with `vo=null`, `ao=null`, `hwdec=auto-safe` and reads `hwdec-current`.
`video(codec, w, h, fps, hdr)` = `Hardware` if the probe used hwdec, `Software` if the bundled ffmpeg has the decoder
(`decoder-list`), else `Unsupported`; heights above 2160 → `Software` at most. `audio(codecName)` = `Software` for
`opus`/`mp4a*`/`aac`/`vorbis` if present in `decoder-list`, else `Unsupported`. Until the probe finishes, video
answers are `Software` for codecs in `decoder-list` (Desktop passes `allowSoftwareDecoding = true`, player-api §7
decision 3). `CurrentFormat.decoder` comes from `hwdec-current` at render time.

### 3.5 Rendering (normative choice: render API → offscreen GL texture → Skia image)

Options compared during design (the prototype, §4.1, confirms or overturns this):

| Option | How | Compose overlays/focus on top | GPU/hwdec | Extra natives | Risk |
|---|---|---|---|---|---|
| A. OpenGL render API → FBO texture, PBO readback into a Skia `Image`, drawn by a Compose `Canvas` | private offscreen GL context created via JNA (CGL / WGL with a hidden window / EGL, GLX fallback) | **Yes** (normal Compose node) | mpv scaling/tone-mapping on GPU; hwdec interop where the platform supports it, else copy | none (system GL) | readback bandwidth at 4K; GL context bootstrap per OS |
| B. Software render API (`MPV_RENDER_API_TYPE_SW`) into a direct `ByteBuffer`, wrapped as a Skia image | no GL | **Yes** | decode on hwdec with copy-back; scaling on CPU (zimg) | none | CPU cost at 1080p60+ |
| C. `SwingPanel` + heavyweight AWT `Canvas`, mpv `wid` | mpv owns a native child window, `vo=gpu-next` | **No**: heavyweight surface covers Compose overlays, cues and focus rings; macOS `wid` embedding is fragile | best (zero-copy, HDR possible) | none | breaks player-ui design (one Compose overlay + Compose cues, player-api §7 decision 7) |
| D. Render API into Skiko's own GL context, wrap the texture with `Image.adoptTextureFrom` | requires forcing `skiko.renderApi=OPENGL` on all OSes and internal Skiko access | Yes | zero-copy | none | internal APIs, Metal/Direct3D lost app-wide |

*Choice*: **A as the default path, B as the automatic runtime fallback** (no GPU/GL context, context loss, driver
errors, `RenderMode.Software`); both feed the same Compose node, so overlays, cues and focus behave identically.
C is not implemented unless the prototype gate fails (§7 decision 2); D is a follow-up optimisation of A.

Normative behaviour of `MpvVideoSurfaceRenderer.VideoSurface`:
- renders on a dedicated render thread driven by `mpv_render_context_set_update_callback`; Compose only swaps in
  the latest completed frame (double/triple buffered), never blocks the UI thread on mpv;
- the render target size follows the composable's pixel size (capped at the video size) so readback cost scales
  with the window, not the source; `ScaleMode.Fit` = `keepaspect=yes, panscan=0` (letterbox), `Zoom` =
  `keepaspect=yes, panscan=1` (crop to fill), `Fill` = `keepaspect=no` (stretch);
- leaving composition frees the render context; the controller keeps playing audio (player-ui decides pause);
  disabling video and freeing the context happen on the controller's engine thread, so neither composition nor
  the UI thread ever waits for mpv (scale-mode changes use async commands as well);
- a GL failure after the context was created (driver error, lost context, failed render) frees the GL context and
  continues on path B with the same composable; whenever the path in use is B, `hwdec` is switched to
  `auto-copy-safe` (§3.2);
- libmpv is never called from inside the `telvy://` stream callbacks or from the render thread: failures detected
  there are handed to the engine thread;
- `mpv_render_context_report_swap` is called per presented frame so mpv's frame timing and drop counters stay valid;
- `mpv_render_context_render` is called with `MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME = 0`: the default blocks until the
  VO thread flips the frame, and a VO uninit in between (`vid=no`, file end, `stop`) never wakes it, so the render
  thread could not free its context (pacing stays with mpv's VO thread and the update callback).

Lifecycle (teardown order; libmpv calls `abort()` in `mpv_terminate_destroy` if a render context still exists —
"Broken API use: mpv_render_context_free() not called."):
- every render context is created through `MpvHandle` (only while it is alive) and registered there with a
  non-blocking "please close" hook; it is freed on its render thread, update callback unregistered first;
- `MpvRenderer.close()` waits (no timeout) until its context is freed, for every caller, not only the first;
  `requestClose()` only signals and is what the UI thread uses;
- `MpvHandle.destroy()` (on the engine thread, the last task of `release()`): (1) mark destroyed, so every later
  client call and context creation is a no-op; (2) `mpv_wakeup`; (3) wait for in-flight client calls, including
  `mpv_wait_event`, which runs under the same guard; (4) ask every live render context's owner to close and wait
  until all are freed, including renderers the controller does not track; (5) join the event thread; (6)
  `mpv_terminate_destroy`. None of these waits has a timeout or retry: proceeding early would abort the process.

### 3.6 Natives

```kotlin
// internal
internal object MpvNatives {
    fun defaultDir(): Path            // packaged app: <app>/natives/mpv; dev/tests: Gradle-provided dir (system property set by the build)
    fun verify(dir: Path, manifest: NativesManifest): Boolean // every listed file with the right SHA-256, no extra files, no symlinks
}
```

- `player/mpv/natives.lock.toml` lists, per platform (`windows-x64`, `macos-arm64`, `macos-x64`, `linux-x64`):
  artifact URL (a release asset of `vlad-dexcom/Telvy`, tag `natives-libmpv-<mpv>-<rev>`), SHA-256, size, mpv/ffmpeg
  versions, the source-recipe commit, the licenses dir and the corresponding-sources archive + its SHA-256. Currently
  locked: `macos-arm64`, `macos-x64`; `windows-x64` and `linux-x64` are pending (§7 decision 14).
- While the repository is private, release assets need a token: `prepareMpvNatives` retries a 404 through the GitHub
  API with `GH_TOKEN`/`GITHUB_TOKEN` (e.g. `GH_TOKEN=$(gh auth token)`); the token goes only to `api.github.com`, is
  never logged, and the download is SHA-256-verified like any other.
- `:player:mpv:prepareMpvNatives` downloads the current OS/arch artifact over HTTPS at build time (Gradle cache),
  verifies SHA-256 **before** extraction, extracts into `build/natives/<platform>`, rejects archive entries with `..`,
  absolute paths or links, and writes `mpv-natives.sha256` (one line per file). Mismatch fails the build.
- At runtime `MpvRuntime.load` reads the manifest from the module's resources (generated at build time, so it is
  inside the signed app jar), calls `verify`, sets `jna.nosys=true`, and loads libmpv by absolute path. Dependent
  libraries resolve only from the same directory (Windows: `LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR |
  LOAD_LIBRARY_SEARCH_SYSTEM32`; macOS: `@loader_path`; Linux: `RUNPATH=$ORIGIN`). `mpv_client_api_version()` major
  must equal the pinned one.
- `tools/libmpv/` contains the build recipe: pinned source tarballs (mpv, ffmpeg, libplacebo, dav1d, and libass +
  its deps, which mpv requires even though Telvy never draws subtitles natively) each with SHA-256; minimal ffmpeg
  (`--disable-everything`, then only the decoders h264/vp9/av1 (dav1d + hwaccel wrapper)/opus/aac/vorbis/webvtt,
  demuxers mov/matroska/hls/webvtt/mpegts/aac/ogg, parsers, protocols https/tls/tcp/crypto/hls — no `data`, `http`
  or `file`); everything linked statically into one libmpv; mpv with `-Dlua=disabled
  -Djavascript=disabled -Dlibarchive=disabled -Dcdda=disabled -Ddvdnav=disabled -Dlibbluray=disabled -Dcplugins=disabled
  -Dlibmpv=true`; Windows via MinGW cross build in a pinned container image, macOS via Xcode CLT + meson, Linux via a
  pinned container (old glibc baseline, §7 decision 6). The license texts and the exact sources are published next to the
  artifacts (GPL corresponding source).

## 4. Acceptance criteria

Each AC maps to at least one test named/annotated with its ID, or — for **Manual** ACs — to a checklist entry in the
implementation PR description with OS, CPU/GPU and result. "prePr" = `./gradlew prePr` on the developer's OS,
headless-capable, without a GPU guarantee (§4.7). Fixtures = small generated media in `player/mpv/src/desktopTest/
resources` (§7 decision 8).

### 4.1 Milestone 0 — prototype (timeboxed: 5 working days; gate for everything else)

Delivered in the same PR as the implementation (coordinator decision for the user, §7 decision 12); the prototype
harness lives in the test source set (`./gradlew :player:mpv:runMpvPrototype`). The PR description contains the
measurement table for AC-1…AC-6 and the rendering decision (also in §8). Per §7
decisions 11–12: the author measures on **macOS arm64** and reports the table to the coordinator as soon as the macOS
results are in, before continuing; Windows x64 and Linux x64 (Wayland and X11) columns read "pending manual
verification by the user" — not a merge blocker, but a blocker for `packaging` on that OS. The prototype still builds
natives for all three OSes.

- AC-1 *Manual (macOS arm64; Windows x64 and Linux x64 Wayland/X11 pending user verification)*: a debug Desktop
  window plays a local 1080p60 VP9 + Opus fixture pair via path A inside a Compose layout, with a Compose `Box` (semi-transparent overlay +
  focused button) drawn **on top of** the video and receiving keyboard focus.
- AC-2 *Manual*: same with `RenderMode.Software` (path B), on the same OSes as AC-1.
- AC-3 *Manual*: performance on the reference machines (listed in the PR): 1080p60 VP9 and 1080p30 AV1 in a
  1920×1080 window with ≤ 1 % dropped frames over 60 s (`MpvDiagnostics.droppedFrames`) on path A; path B 1080p30
  ≤ 1 %. 4K60 is measured and recorded, not gated.
- AC-4 *Manual*: hardware decoding is active (`hwdec-current != "no"`) for H.264 and VP9 on every reference machine
  that has the hardware, and AV1 where available; disabling it falls back to software without error.
- AC-5 *Manual*: window resize, minimise/restore, moving between monitors with different DPI and toggling fullscreen
  for 2 minutes cause no crash, no GL error and no leaked render context (`diagnostics.renderPath` stays set).
- AC-6 Decision gate: if path A fails AC-1/AC-3 on an OS and path B passes AC-2, B becomes that OS's default; if
  both fail on an OS, the prototype PR stops and the coordinator decides on option C for that OS (§7 decision 2). The
  decision is written into §8 of this spec in the prototype PR. For Windows/Linux the gate is evaluated when the user
  records their results, before `packaging` for that OS.

### 4.2 Natives and loading (prePr)

- AC-7 `prepareMpvNatives` fails the build when the downloaded artifact's SHA-256 or size differs from
  `natives.lock.toml`, or when the archive contains `..`, absolute paths or links (unit-tested on crafted archives
  served by a local fixture, no network).
- AC-8 `MpvNatives.verify` returns false if any file is missing, extra, a symlink, or has a different SHA-256;
  `MpvRuntime.load` then returns `Unavailable(NativesTampered|NativesMissing)` without calling into JNA's loader
  (verified with a spy loader).
- AC-9 `MpvRuntime.load` loads by absolute path only: with a decoy `libmpv` placed first on
  `PATH`/`java.library.path`/`jna.library.path` and natives missing, it returns `NativesMissing` and the decoy is not
  loaded. `jna.nosys` is `true` after load.
- AC-10 API version mismatch (stubbed `mpv_client_api_version`) → `Unavailable(ApiVersionMismatch)`.
- AC-11 On the prePr OS, `MpvRuntime.load()` with the Gradle-prepared natives returns `Loaded`, and `mpvVersion`
  contains the version in `natives.lock.toml`.
- AC-12 The option set of §3.2 is applied: a test reads back every listed option via `mpv_get_property_string`
  after init and compares with the table; a test asserts that a `mpv.conf` and a `scripts/x.lua` placed in a
  temporary `MPV_HOME`/`XDG_CONFIG_HOME`/`~/.config/mpv` are **not** read (their side effect is absent).

### 4.3 Controller behaviour (prePr, real libmpv, `vo=null`/software, `ao=null`)

- AC-13 `MpvPlayerControllerContractTest` subclasses `PlayerControllerContract` and passes all of player-api
  AC-17…AC-23 and AC-38, with fixtures served by a Ktor `MockEngine` (two hosts: stream and subtitle) through the
  bridge; `runPlayerTest`/`awaitReady`/`advancePlayback`/`now` are overridden for real time (monotonic clock), each
  test bounded by a 30 s timeout.
- AC-14 Separate streams: a VOD item plays video and audio from two different `telvy://` streams; `state.current`
  reports the codec/height of the selected video stream and the `AudioTrackId` of the selected audio stream;
  switching audio track (player-api AC-21) changes the audio without reloading video (no `ItemEnded`, no
  `Loading`), and quality/codec switches keep the position within 1 s.
- AC-15 Subtitle cues: with the fixture WebVTT selected, `cues` emits the fixture cue texts at their times (±250 ms)
  and an empty list between cues and on `Off`; with mpv's native subtitle and OSD drawing disabled, a software-path
  frame grabbed while a cue is active is pixel-identical to the same frame with subtitles `Off`.
- AC-16 Speed: `setSpeed(2.0f)` makes `progress.position` advance 2 s ± 0.3 s per real second; mpv `speed` and
  `audio-pitch-correction=yes` are set; volume 0..1 maps to mpv `volume` 0..100.
- AC-17 Errors: a 403 and a 410 from the stream host → `Error(SourceExpired)` with the position preserved in
  `progress`; connection reset → `Network`; a corrupted fixture → `UnsupportedFormat` or `Decoder`; no
  `PlayerError.detail` contains `://`, `sig=` or `pot=` values (fixture URLs carry them).
- AC-18 Request policy beyond the contract: a 302 from the stream host to another https host gets **no** item
  headers on the second hop; a redirect to `http://` fails with `Network` and is never requested; > 5 hops fails;
  every chunk request carries a bounded `Range` (≤ 10 MiB).
- AC-19 Privacy: mpv properties `path`, `stream-open-filename`, `filename` and the captured mpv log (all levels, whole
  contract run) contain no fixture stream URL, `sig`/`pot` value or header value; only `telvy://<kind>/<n>`.
- AC-20 Threading: commands called on the main thread return within 50 ms each (measured over the contract run);
  JNA callbacks are strongly referenced for the controller's lifetime (a test forces GC during playback and playback
  continues); `release()` stops the event thread, frees the stream callbacks and calls `mpv_terminate_destroy`;
  50 create/load/release cycles do not grow the number of live threads.
- AC-21 Live: a live item loads `hlsUrl` through mpv with the §3.2 network options, sends no `PlaybackItem.headers`
  (`http-header-fields` empty, asserted via property read-back), and `demuxer-lavf-o` contains the https-only
  protocol whitelist. Actual live playback is *Manual* (AC-31).

### 4.4 Decoders (prePr + Manual)

- AC-22 `MpvDecoderCapabilities` maps a stubbed probe (`hwdec-current` values, `decoder-list`) to
  `Hardware`/`Software`/`Unsupported` as in §3.4, answers `Software` before the probe completes, probes once per
  process and never on the main thread.
- AC-23 With `hwdec=no` (prePr) the contract still passes and `CurrentFormat.decoder == Software`.
- AC-24 *Manual*: on each reference machine `CurrentFormat.decoder == Hardware` for H.264/VP9 (and AV1 where
  supported) on real YouTube streams, and a forced hwdec failure falls back to software without `Error`.

### 4.5 Rendering (prePr headless parts + Manual)

- AC-25 Platform resolution: unsupported OS/arch (e.g. Linux aarch64) → `Unavailable(UnsupportedPlatform)` without
  touching JNA.
- AC-26 With `Unavailable`, `mpvPlayerModule` binds `UnavailablePlayerController`; `load` → `Error(UnsupportedFormat)`
  with a fixed message, and the Desktop app starts (Koin `verify()` for the desktop module graph passes).
- AC-27 Software path in prePr: a Compose desktop UI test (`runComposeUiTest`, offscreen) shows a fixture frame in
  `VideoSurface` with `RenderMode.Software`; the sampled center pixel matches the fixture's solid colour within
  tolerance, for `ScaleMode.Fit` the letterbox area is black, for `Zoom` there is none.
- AC-28 `RenderMode.Auto` falls back to `Software` when GL context creation fails (forced through a test seam) and
  reports it in `diagnostics.renderPath`; it never falls back to option C.
- AC-29 Leaving composition frees the render context (`mpv_render_context_free` called once, verified by a spy);
  re-entering creates a new one while playback continues.
- AC-30 *Manual (macOS arm64; Windows/Linux pending user verification), path A and B*: AC-1/AC-5 scenarios with the real `features-public` overlay once
  available; until then with the prototype harness. Result recorded in each PR that touches rendering.

### 4.6 End-to-end and packaging

- AC-31 *Manual (macOS arm64; Windows/Linux pending user verification)*: real YouTube VOD (via `youtube-newpipe`, WEB and visionOS clients so both
  header kinds occur) plays with separate video/audio; audio track, quality, codec, speed 0.25…4 and subtitles switch;
  a live stream plays; a 403 after URL expiry produces `SourceExpired` and the re-resolve path recovers.
- AC-32 `prepareMpvNatives` has inputs/outputs declared (configuration-cache compatible, up-to-date on the second
  run) and makes no network request when the artifact is in the Gradle cache; prePr never downloads at test time.
- AC-33 `:player:mpv` exposes the verified natives directory as the consumable configuration `mpvNativesElements`
  (built by `prepareMpvNatives`), and the packaged layout (`<compose.application.resources.dir>/natives/mpv`) is
  smoke-tested in prePr on the current OS: a fresh JVM loads it (`Loaded`), and a tampered copy is rejected. Adding
  that directory to `:app:desktop`'s `appResources` and `mpvPlayerModule` to `:app:shared` is done by `packaging`
  / app-shells, because this task does not edit `app/*` (coordinator instruction for parallel sessions); then
  `createDistributable` contains `natives/mpv/`. Other OSes: *Manual*, pending (§7 decisions 11, 14).
- AC-34 `./gradlew prePr` passes; JNA and every new artifact are recorded in `gradle/verification-metadata.xml`;
  `:player:api:verifyPlayerApiBoundaries` still passes (mpv/JNA never on `:player:api`'s classpath).
- AC-35 License/source: the distributable contains the license texts for mpv, ffmpeg and each bundled library, and
  `natives.lock.toml` links the published corresponding sources for every pinned artifact (checked by a unit test
  over the lock file: every entry has `sources` + `licenses` + `sha256`).

### 4.7 What runs where

| Check | prePr (one OS, headless OK, no GPU) | Manual (real GPU; macOS arm64 by the author, Windows/Linux by the user) |
|---|---|---|
| Natives lock/verification/loader security (AC-7…AC-12, AC-25) | Yes | — |
| Contract suite on real libmpv with `vo=null`, `ao=null`, `hwdec=no` (AC-13…AC-21, AC-23) | Yes (current OS only) | other OSes: pending user verification; blocks `packaging` for that OS, not the merge |
| Decoder mapping (AC-22) | Yes (stubbed probe) | real probe (AC-24) |
| Software render path in offscreen Compose (AC-27…AC-29) | Yes | — |
| GL path, overlays, hwdec, performance, resize/DPI (AC-1…AC-6, AC-30) | No (no GPU guarantee) | Yes |
| Real YouTube VOD/live (AC-31) | No (no network in tests) | Yes |
| Distributable smoke (AC-33) | current OS | other OSes |

Manual results on Windows x64 and Linux x64 (and macOS x64 without an Intel Mac) are recorded in the PR as
"pending manual verification by the user". They do not block merging the implementation PR; they block the
`packaging` task, i.e. any public release, for that OS until recorded (§7 decision 11).

If prePr runs on a platform without published natives (currently Windows and Linux, §7 decision 14), every test that
needs libmpv (AC-11…AC-21, AC-23, AC-27…AC-29, AC-33, AC-35 natives part) is skipped with an explicit message and the
PR must name another OS where they ran; the skip is never silent.

## 5. Plan §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | VOD bytes are fetched by the `core:network` Ktor client (HTTPS-only, TLS 1.2+, system trust store, no custom TrustManager) through the bridge; redirects followed manually and https-only (AC-18). Live HLS goes through ffmpeg with `tls-verify=yes`, a protocol whitelist without `http`/`file`, and `load-unsafe-playlists=no` (AC-21). `PlaybackItem` already rejects non-https URLs. |
| 3.2 Tokens | No | No credentials handled. |
| 3.3 Auth header isolation | Yes | Only `PlaybackItem.headers` (UA/Referer/Origin) are ever added, decided per request and redirect hop by `RequestHeaderPolicy` (player-api AC-38, AC-13, AC-18); live sends none (AC-21). Never `Authorization`/`Cookie`. |
| 3.4 Backups | No | Nothing persisted; mpv watch-later, disk cache and screenshots disabled (AC-12). |
| 3.5 Android components | No | Desktop only. |
| 3.6 Updates | Partially | libmpv is updated only by a new lock entry in a reviewed PR; never fetched or updated at runtime. |
| 3.7 Remote JS | Yes | mpv built without Lua/JavaScript/cplugins; `load-scripts=no`, `ytdl=no` (no youtube-dl/yt-dlp execution); no script or config from disk (AC-12). |
| 3.8 Logs | Yes | mpv sees only `telvy://` URLs for VOD; mpv log lines go through `Redactor`, level warn+ in release; errors carry sanitized `PlayerError.detail` (AC-17, AC-19). |
| 3.9 Privacy | Yes | No requests besides the item's media and subtitles; no stats/telemetry; `user-agent` is Telvy's unless the item's policy header applies. |
| 3.10 Supply chain — **native code** | **Core** | (1) libmpv built by the in-repo recipe from pinned, SHA-256-checked sources with a minimal feature set; (2) artifacts published as Telvy release assets and pinned by SHA-256 + size in `natives.lock.toml`; (3) verified before extraction at build time (AC-7) and every file re-verified against a manifest inside the app jar before loading (AC-8); (4) loaded by absolute path only, `jna.nosys=true`, dependent libraries only from the verified dir (AC-9); (5) no runtime downloads, no system libmpv fallback; (6) JNA pinned and covered by Gradle dependency verification (AC-34); (7) CVE tracking: ffmpeg/mpv/dav1d/libplacebo versions listed in the lock file and reviewed on each Renovate/Dependabot or OSV alert; (8) GPL corresponding sources and licenses shipped (AC-35); (9) code signing/notarization of the natives — `packaging`. |
| 3.10 No remote config | Yes | All mpv options are compiled constants (§3.2); `config=no` and no `MPV_HOME`/env/conf/scripts influence (AC-12); no remote flag can switch render path, hwdec or URLs. |
| 3.11 R8/debuggable | No | Desktop: `telvy.debug` only raises log level (app-shells §7 decision 6). |
| 3.12 DIAL/cast | No | — |

Residual risks: ffmpeg demuxers/decoders parse untrusted media (mitigated by the minimal build, prompt updates,
no Lua/JS); GPU drivers run in-process; live HLS uses ffmpeg's TLS stack rather than the JVM's.

## 6. Dependencies

### 6.1 Build

- `settings.gradle.kts`: `include(":player:mpv")`.
- `gradle/libs.versions.toml`: `jna = "<latest 5.x>"`, `net.java.dev.jna:jna` and `jna-platform` (Windows/macOS/
  Linux GL context helpers); `ktor-client-mock` already exists for tests. `koin-core` from app-shells.
- `:player:mpv` `desktopMain`: `api(projects.player.api)`, `implementation(projects.core.common)`,
  `implementation(projects.core.network)`, `implementation(libs.jna)`, `implementation(libs.jna.platform)`,
  `implementation(libs.compose.foundation)`, `implementation(libs.koin.core)`; `desktopTest`:
  `implementation(projects.player.testing)`, `libs.ktor.client.mock`, `libs.compose.ui.test`.
- Gradle: `prepareMpvNatives` (§3.6) wired into `desktopTest` (system property with the natives dir) and into
  `processDesktopMainResources` (manifest); `:app:desktop` adds the natives dir to `compose.desktop` `appResources`
  (AC-33).
- `gradle/verification-metadata.xml`: JNA artifacts. The libmpv archives are not Maven artifacts, so they are pinned
  by `natives.lock.toml` instead (§7 decision 5).
- `tools/libmpv/`: build recipe (shell + Dockerfiles), not part of the Gradle build.

### 6.2 Upstream contracts used

- `PlayerController`, `PlaybackItem`, `StreamSelector`, `RequestHeaderPolicy`, `VideoSurfaceRenderer`,
  `PlayerControllerContract`, `PlayerFixtures` from player-api (no changes expected). If the real-time engine needs
  another hook in `PlayerControllerContract`, it is added there in the same PR and player-api §3.8 is updated.
- `StreamInfo.requestHeaders` semantics from youtube-newpipe §7 decision 13 via `PlaybackItem.headers`.
- `core:network` `createHttpClient(NetworkConfig)`; the bridge builds its own client on that client's engine with
  `HttpsOnly` and redirects disabled (§3.3).
- `core:common` `Redactor`, `Log`, `DispatcherProvider`.

### 6.3 Consumers

- `app-shells`/`:app:shared` `desktopMain`: includes `mpvPlayerModule`; binds `NoOpFrameRateController`;
  `PlaybackPreferences(allowSoftwareDecoding = true, preferHdr = false)` on Desktop.
- `features-public` (player-ui): uses `VideoSurfaceRenderer` and `cues`; only through `:player:api`.
- `packaging`: consumes the natives dir + manifest, signs dylibs/DLLs (macOS hardened runtime needs the dylibs signed
  with the app's team ID), and ships licenses/sources.

```
player:api ← player:mpv → core:network, core:common, JNA, libmpv natives (verified)
player:testing ← player:mpv (desktopTest only)
app:shared (desktopMain) → player:mpv
```

## 7. Resolved decisions

All proposals were accepted by the coordinator on behalf of the user, except decision 11 (changed: only macOS
hardware is available) and decision 12 (rephrased: report after macOS results, before continuing).

1. **Module shape: KMP library with only `desktopMain`, or a plain Kotlin/JVM module?** `telvy.kmp.library` always
   adds an Android target. *Decision*: keep `telvy.kmp.library` with code only in `desktopMain`/`desktopTest` (same
   shape as potoken's Desktop runner; one convention, one detekt/Kover setup); the Android target compiles empty and
   no Android dependency is added. A JVM-only convention can be introduced later if more Desktop-only modules appear.
2. **Rendering path.** *Decision*: §3.5 — A (GL render API → offscreen texture → readback → Compose) by default, B
   (software render API) as automatic fallback, both inside the Compose tree; C (`SwingPanel` + `wid`) only if the
   prototype gate (AC-6) fails on an OS, in which case player-ui overlays on that OS would need a separate
   transparent overlay window — a coordinator decision at that point. D (zero-copy into Skiko) is a follow-up.
3. **GL context bootstrap: own JNA code (CGL/WGL/EGL+GLX) or LWJGL?** *Decision*: own small JNA bootstrap — no
   extra native jars (LWJGL ships its own natives per OS, more supply chain) and no GLFW main-thread issue on macOS;
   switch to LWJGL only if the prototype shows WGL/EGL bootstrap is unreliable.
4. **Request headers for live HLS/DASH.** ffmpeg fetches nested playlists/segments itself, so per-host header
   control is impossible without a local proxy. *Decision*: send no item headers for live (policy-safe: nothing can
   leak); if YouTube live requires them, follow up with a Kotlin-side manifest bridge rather than a loopback HTTP
   proxy. A loopback proxy is rejected (local attack surface).
5. **Where do the libmpv binaries come from?** *Decision*: built by `tools/libmpv/` from pinned sources and published
   as `vlad-dexcom/Telvy` release assets, pinned by SHA-256 in `natives.lock.toml`. For the prototype only, a pinned
   third-party prebuild (e.g. shinchiro's Windows `libmpv-2.dll`, a pinned Homebrew-bottle-derived macOS bundle) is
   allowed behind the same SHA-256 lock and is replaced before the impl PR merges. System libmpv is never used.
6. **Linux baseline.** *Decision*: build in a pinned container with glibc 2.31 (Ubuntu 20.04 equivalent), bundle
   everything except GL/VA-API/PipeWire/PulseAudio/ALSA client libraries, which come from the system (drivers must
   match the system). DEB/RPM may later switch to a distro `libmpv2` dependency — a `packaging` decision.
7. **ABR on Desktop.** *Decision*: no ABR in MVP; `Auto` plays the best candidate within the cap (cap = window/
   screen height). On sustained buffering (> 3 rebuffers in 60 s) the controller steps down one candidate in
   `Selection.video` without changing `state.preferences`. Real ABR is a follow-up.
8. **Test fixtures.** *Decision*: generated by the committed script `player/mpv/fixtures/generate.sh` with a
   developer ffmpeg (libx264, libvpx-vp9, libsvtav1, libopus; the bundled minimal ffmpeg has no encoders) from lavfi
   `testsrc2`/`sine`/`color` (synthetic, CC0). `generate.sh test` writes `src/desktopTest/resources/fixtures`: 12 s
   160×90 and 320×180 for H.264 and VP9, one 320×180 AV1, a solid-colour 320×180 VP9 clip (AC-27), two Opus audio
   tracks (en/de), one WebVTT; < 1 MB total, pinned by `SHA256SUMS`. `generate.sh probe` writes the three 1-second
   1080p decoder-probe clips into the main resources (§3.4). `generate.sh prototype` writes the 1080p/4K media for
   the manual ACs into `build/` (not committed). Encoders are not bit-reproducible across versions, so the committed
   files are the reference and are regenerated only in a reviewed PR.
9. **HDR on Desktop.** *Decision*: tone-map to SDR (`tone-mapping=auto`, `target-colorspace-hint=no`); Desktop sets
   `preferHdr = false`. HDR passthrough is a post-MVP item (it needs option C or Skia HDR surfaces).
10. **Supported Desktop arches in MVP.** *Decision*: `windows-x64`, `macos-arm64`, `macos-x64`, `linux-x64`.
    Windows/Linux arm64 later; unsupported platforms degrade gracefully (AC-25, AC-26).
11. **Who runs the Manual ACs?** *Decision (changed by the coordinator)*: the only available GPU hardware is the
    user's macOS arm64 machine; there are no Windows or Linux GPU machines. Therefore:
    - the author runs the Manual ACs (prototype AC-1…AC-6, and AC-24, AC-30, AC-31, AC-33 for other OSes) on
      **macOS arm64** and records machine, OS version, GPU and results per AC in the PR description; VMs do not
      count for GPU ACs;
    - on **Windows x64 and Linux x64** these ACs are recorded as **"pending manual verification by the user"**. This
      does **not** block merging the prototype or implementation PRs, but it **does block the `packaging` task**
      for that OS, i.e. any public release (MSI / DEB / RPM / AppImage) until the user has run them and recorded the
      results (and, if AC-6 then fails on that OS, the rendering decision for it is taken first);
    - the implementation PR must still build and package natives for **all three OSes** (`windows-x64`,
      `macos-arm64`, `macos-x64`, `linux-x64`) with SHA-256 entries in `natives.lock.toml`; only the runtime/GPU
      verification of Windows and Linux is deferred. `macos-x64` runs under the same rule as Windows/Linux unless an
      Intel Mac is available.
12. **Prototype timebox.** *Decision (rephrased by the coordinator)*: the prototype keeps a 5-working-day timebox.
    As soon as the macOS AC-1…AC-6 results are in, the author reports the AC-1…AC-6 table (macOS measured;
    Windows/Linux "pending manual verification by the user") to the coordinator **before continuing** with the
    rest of the implementation. The coordinator then decides between continuing, option C on a failing OS, or
    reducing scope (e.g. software path only). If the timebox runs out before macOS results exist, the partial table
    is reported the same way.
13. **Cue source.** mpv's `sub-text` must update while `sub-visibility=no` (AC-15) — *confirmed with mpv 0.42*. *Decision*: use `sub-text`
    (one subtitle parser, mpv's); the prototype verifies it with the pinned mpv. If it does not update while hidden,
    keep `sub-visibility=yes` with `sub-ass-override=force` + fully transparent style (`sub-color`/`sub-border-color`
    alpha 0) so nothing is drawn, still asserted by the pixel check in AC-15.
14. **Windows/Linux natives.** *Decision (user, via the coordinator)*: no container runtime is installed on the
    only available machine, so for now only `macos-arm64` and `macos-x64` natives are built and locked (both built
    from source by `tools/libmpv/build-macos.sh`; no third-party prebuild is used). `windows-x64` and `linux-x64` stay
    pending: their recipe (`build-windows.sh`/`build-linux.sh` + pinned `Dockerfile.*`) and lock-file slots are ready.
    This blocks `packaging` for Windows and Linux, not this merge; until then the loader reports `NativesMissing`
    there and the app binds `UnavailablePlayerController`.

## 8. Prototype results and rendering decision (AC-1…AC-6)

Measured on macOS 26.6, MacBook Pro Apple M3 Pro (18-core GPU, Metal 4), 36 GB, 3456×2234 Retina display, with
`./gradlew :player:mpv:runMpvPrototype` (VP9/AV1/H.264 testsrc2 media from `generate.sh prototype`, separate Opus
audio file). The machine was shared with several parallel Gradle builds (load average 87–103 on 12 cores) during the
measurements.

| AC | macOS arm64 | Windows x64 | Linux x64 (Wayland/X11) |
|---|---|---|---|
| AC-1 path A in Compose, overlay + focus on top | Pass | pending manual verification by the user | pending |
| AC-2 path B | Pass | pending | pending |
| AC-3 drops / 60 s | A: VP9 1080p60 0 %, AV1 1080p30 0 %, H.264 1080p30 0 %, VP9 2160p60 0 % (recorded). B: AV1 1080p30 28.8 %, H.264 1080p30 11.3 %, VP9 1080p60 1.9 %, 2160p60 82.5 % — fails ≤ 1 % under the load above | pending | pending |
| AC-4 hwdec | Pass: `videotoolbox` for H.264, VP9 and AV1; `hwdec=no` plays all three without error (B uses `videotoolbox-copy`) | pending | pending |
| AC-5 resize/fullscreen/hide-show 2 min | Pass on A and B (no crash, no GL error, one render thread, path never lost); single display, so no DPI move; real minimise not automatable from a non-active process — manual | pending | pending |

**Decision (AC-6):** on macOS path A (OpenGL render API → offscreen FBO → PBO readback → Compose `Canvas`) is the
default and path B (software render API) the automatic fallback; option C is not used. Path B's AC-3 result does
not change that and is re-measured on an idle machine. For Windows and Linux the gate is evaluated when the user
records their results (they currently fall back to path B, because their GL bootstraps — WGL, EGL/GLX — are part
of that verification).

Implementation notes from the prototype: the render thread never calls the client API (it deadlocks with the core
during video reconfiguration); `vo=libmpv` needs a render context before a file opens, so files load with `vid=no`
until a `VideoSurface` (or a headless renderer) exists, and every render context is freed before
`mpv_terminate_destroy`; libmpv needs `LC_NUMERIC=C`; mpv does not auto-select an external audio file (`aid=1`).
