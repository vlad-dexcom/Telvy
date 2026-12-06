# Spec: youtube-newpipe

Task `youtube-newpipe` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `core-modules`
([spec](core-modules.md)). Status: **accepted** (decisions in §7). The implementation PR must reference the
acceptance-criteria IDs (`AC-n`) below in test names/KDoc and in its description.

Cross-spec contracts adopted verbatim (coordinator decision): the PoToken types from `potoken` spec §3.1 (PR #8) and
the stream-model additions M1–M6 from `player-api` spec §6.2 (PR #7).

## 1. Goal

Give every feature module a single, replaceable, unauthenticated source of public YouTube data, and implement it on
NewPipeExtractor with the §3 security requirements enforced and covered by tests:

| Module | Purpose |
|---|---|
| `:data:youtube-api` | `YouTubeSource` interface, its request/response models, `PageToken`, and the `PoTokenProvider` hook. `commonMain` only, no JVM/NewPipe types. |
| `:data:youtube-newpipe` | `NewPipeYouTubeSource` on NewPipeExtractor in the shared `jvmCommon` source set (Android + Desktop): search, suggestions, video details, streams (separate video/audio, AV1/VP9/H.264, audio tracks, subtitles), related, channel and tabs, playlist, trending. Ktor-backed NewPipe `Downloader`, PoToken bridge, Rhino `ClassShutter` (§3.7). |
| `:data:youtube-testing` | `FakeYouTubeSource` for feature tests and the reusable `YouTubeSourceContract` test suite. NewPipe-free; used only from test source sets. The NewPipe-specific `FixtureDownloader` lives in `:data:youtube-newpipe`'s test sources (§8.11). |

Feature modules depend on `:data:youtube-api` only (plan §2 rule); `NewPipeYouTubeSource` is wired in `app/*` via DI.

All modules use the `telvy.kmp.library` convention (Android `minSdk 28`, Desktop JVM 21), `explicitApi()`, and
packages `tv.telvy.data.youtube.api`, `tv.telvy.data.youtube.newpipe`, `tv.telvy.data.youtube.testing`.

## 2. Out of scope

- The PoToken/BotGuard runner (WebView/JCEF) and token caching/refresh — task `potoken`. This task hosts the
  `PoTokenProvider` contract from the `potoken` spec in `:data:youtube-api` (§3.3) and bridges it into NewPipe.
- Authenticated requests (subscriptions, history, likes, recommendations, "Watch later") — tasks `auth`/`innertube`.
  This module never sends `Authorization` headers or account cookies.
- Comments, live chat, subtitle translation, downloads, music-specific search filters, SABR — plan P3 / later.
- DASH manifest generation for OTF / post-live DVR streams and for players that need a manifest — `player-media3`
  (see open question 4). This task only exposes progressive video-only/audio streams plus the HLS/DASH URLs that
  YouTube supplies.
- URL / deep-link resolution (`youtube.com/watch?v=…` → `VideoId`) — `app-shells` deep links; ID validation already
  exists in `core:model`.
- DI wiring and choice of `Localization`/`ContentCountry` from settings — `app-shells`.
- UI, view models — `features-public`.

## 3. Public interfaces

Signatures are normative for names and semantics; minor shape changes (extra default parameters, extension
helpers) are allowed if this spec is updated in the same PR.

### 3.1 Required additions to `core-modules` types (additive, defaulted)

The `core-modules` types cannot represent what players and screens need from this source, and `AppError` is a
`sealed interface`, so new variants can only be added in `:core:common`. The implementation PR of this task adds
the following to `:core:common`/`:core:model` and updates [`core-modules.md`](core-modules.md) §3.1/§3.2 in the same
PR.

**Stream models: M1–M6 adopted verbatim from [`player-api.md`](player-api.md) §6.2** (spec PR #7). Whoever lands
first (`player-api`, `player-media3` or this task) adds them; the others rebase:

| # | Addition to `:core:model` | Populated by youtube-newpipe from |
|---|---|---|
| M1 | `AudioStream.trackId: String?`, `AudioStream.displayName: String?` | NewPipe `AudioStream.audioTrackId` / `audioTrackName` (`null` when the video has a single track) |
| M2 | `VideoStream`/`AudioStream`: `mimeType: String`, `itag: Int?`, `initRange: LongRange?`, `indexRange: LongRange?`, `contentLength: Long?` | NewPipe `MediaFormat.mimeType`, `ItagItem` id, `initStart..initEnd`, `indexStart..indexEnd`, `contentLength` (`-1`/`≤0` → `null`) |
| M3 | `StreamInfo.expiresAt: Instant?` | minimum `expire` query parameter of the returned URLs, further capped by `PoTokenResult.expiresAt` when a `pot` was used |
| M4 | `SubtitleTrack` URLs point to WebVTT (`fmt=vtt`) | NewPipe timed-text URLs with the `fmt` parameter rewritten to `vtt` (see §3.4) |
| M5 | `toString()` of `VideoStream`/`AudioStream`/`SubtitleTrack`/`StreamInfo` redacts `url`/`hlsUrl`/`dashUrl` | — (model change; URLs carry `sig`, `n`, `pot`, `ip`) |
| M6 | `VideoStream.fps` stays integer metadata | NewPipe `VideoStream.fps` |

Additional additions owned by this task (additive, defaulted, so existing call sites compile unchanged):

```kotlin
// :core:common — new AppError variants
public data class Unavailable(val reason: UnavailableReason, override val message: String) : AppError
public data class Parsing(override val message: String, val cause: Throwable? = null) : AppError
public enum class UnavailableReason {
    NotFound, Private, AgeRestricted, GeoRestricted, Paid, AccountTerminated, BotCheck, Unsupported,
}

// :core:model
public enum class AudioTrackType { Original, Dubbed, Descriptive, Secondary }
// AudioStream += val trackType: AudioTrackType? = null
// StreamInfo  += val isLive: Boolean = false, val duration: Duration? = null,
//                 val requestHeaders: Map<String, String> = emptyMap()   // see constraints below
// Playlist    += val thumbnails: List<Thumbnail> = emptyList()
```

`StreamInfo.requestHeaders` constraints (§7 decision 13): keys are limited to `User-Agent`, `Referer` and `Origin`
(case-insensitive); `Authorization`, `Cookie` and any other header are never allowed (the mapper rejects them, and the
`StreamInfo` constructor throws `IllegalArgumentException`). Player engines apply these headers only to requests to
the host of the stream URL they belong to; the matching engine requirement is added to the player-api spec by the
player-api implementation PR.

### 3.2 `:data:youtube-api` — `YouTubeSource`

```kotlin
package tv.telvy.data.youtube.api

/** Unauthenticated public YouTube data. All methods are main-safe and never throw except CancellationException. */
public interface YouTubeSource {
    public suspend fun search(query: String, filter: SearchFilter = SearchFilter.All, page: PageToken? = null): AppResult<SearchResult>
    public suspend fun searchSuggestions(query: String): AppResult<List<String>>
    public suspend fun videoDetails(id: VideoId): AppResult<VideoDetails>
    /**
     * [refresh] = true bypasses the cache (used after PlayerError.SourceExpired); if the previous result for [id]
     * carried a `pot`, the source first calls PoTokenProvider.invalidate().
     */
    public suspend fun streams(id: VideoId, refresh: Boolean = false): AppResult<StreamInfo>
    public suspend fun related(id: VideoId): AppResult<List<ContentItem>>
    public suspend fun channel(id: ChannelId): AppResult<ChannelDetails>
    public suspend fun channelTab(id: ChannelId, tab: ChannelTab, page: PageToken? = null): AppResult<Page<ContentItem>>
    public suspend fun playlist(id: PlaylistId): AppResult<PlaylistPage>
    public suspend fun playlistItems(id: PlaylistId, page: PageToken): AppResult<Page<Video>>
    public suspend fun trending(category: TrendingCategory, page: PageToken? = null): AppResult<Page<Video>>
}

/** Opaque continuation. Valid only for the source instance/app version that produced it; never persist it. */
@JvmInline public value class PageToken(public val value: String) {
    override fun toString(): String = "PageToken([REDACTED])"   // §8.1: continuations embed visitorData
}
public data class Page<out T>(val items: List<T>, val next: PageToken?)

public enum class SearchFilter { All, Videos, Channels, Playlists }
public data class SearchResult(
    val items: List<ContentItem>, val next: PageToken?,
    /** "Did you mean" / "Showing results for" text, if YouTube offered one. */
    val suggestion: String?, val isCorrected: Boolean,
)

public sealed interface ContentItem {
    public data class VideoItem(val video: Video) : ContentItem
    public data class ChannelItem(val channel: Channel, val description: String?, val videoCount: Long?) : ContentItem
    public data class PlaylistItem(val playlist: Playlist) : ContentItem
}

public data class VideoDetails(
    val video: Video,
    /** Plain text: HTML from YouTube is converted to text; link targets are kept as visible URL text. */
    val description: String,
    val likeCount: Long?,
    val channel: Channel?,                    // avatar + subscriber count when available
    val tags: List<String>,
    val category: String?,
    val chapters: List<Chapter>,
    val isUpcoming: Boolean,
)
public data class Chapter(val start: Duration, val title: String)

public enum class ChannelTab { Videos, Shorts, Live, Playlists }
public data class ChannelDetails(
    val channel: Channel,
    val handle: String?,                      // "@name"
    val description: String,
    val banners: List<Thumbnail>,
    val isVerified: Boolean,
    val tabs: List<ChannelTab>,               // only tabs present on the channel and in ChannelTab
)

public data class PlaylistPage(val playlist: Playlist, val description: String?, val items: Page<Video>)

/** YouTube removed the general Trending page (July 2025); these are the remaining public charts/kiosks. */
public enum class TrendingCategory { Live, Music, Gaming, MoviesAndTrailers, Podcasts }
```

### 3.3 `:data:youtube-api` — PoToken contract (adopted from `potoken` spec §3.1, implemented by task `potoken`)

The types below are copied **verbatim** from [`potoken.md`](potoken.md) §3.1 (spec PR #8). They live in
`:data:youtube-api` (not in `:data:potoken` as plan §2 lists it), so that `:data:youtube-newpipe` and
`:data:potoken` both depend only on the API module and not on each other. `:data:potoken` implements
`PoTokenProvider` (`BotGuardPoTokenProvider`) and fetches `visitorData` itself; `app/*` passes that instance (or
`UnavailablePoTokenProvider`) to `NewPipeYouTubeSourceFactory.create`.

```kotlin
package tv.telvy.data.youtube.api

public enum class PoTokenClient { Web, WebEmbedded }

public interface PoTokenProvider {
    /**
     * Tokens for an InnerTube player request of [videoId] made by [client].
     * Never throws (except CancellationException); Failure when BotGuard is disabled or unavailable.
     */
    public suspend fun poToken(videoId: VideoId, client: PoTokenClient = PoTokenClient.Web): AppResult<PoTokenResult>

    /** Drops all cached tokens, e.g. after HTTP 403 on a streaming URL that carried a token. */
    public suspend fun invalidate()
}

public data class PoTokenResult(
    /** Visitor ID the tokens are bound to; the caller must send the same value in its InnerTube context. */
    val visitorData: String,
    val playerRequestPoToken: PoToken,
    /** Session-bound token appended as `pot=` to streaming URLs. */
    val streamingDataPoToken: PoToken,
    val expiresAt: Instant,
) {
    /** Redacts visitorData and both tokens (potoken spec Q13). */
    override fun toString(): String
}

/** Base64url token; toString() is "[REDACTED]" so it cannot leak through logs or string templates. */
@JvmInline public value class PoToken(public val value: String) {
    override fun toString(): String = "[REDACTED]"
    public companion object { public fun parseOrNull(value: String): PoToken? }   // see potoken AC-9
}

/** Used when BotGuard is unsupported/disabled; always Failure(AppError.Unknown("PoToken unavailable")). */
public object UnavailablePoTokenProvider : PoTokenProvider
```

How `youtube-newpipe` uses it (§3.4 `PoTokenBridge`): NewPipe's provider interface has a single method,
`getWebClientPoToken(videoId)`, so the bridge always calls `poToken(id, PoTokenClient.Web)`; `Failure` → `null`.
When NewPipe uses the provider, it puts `visitorData` and `playerRequestPoToken` into the WEB player request context
itself and appends `pot=<streamingDataPoToken>` to the streaming URLs it returns. `invalidate()` is called from
`streams(id, refresh = true)` (§3.2), because the 403 on a stream URL is seen by the player, not by this module.

> **Compatibility note (§7 decision 11):** in NewPipeExtractor **v0.27.1** `YoutubeStreamExtractor.setPoTokenProvider` is a
> documented no-op ("the extractor doesn't use any client supporting poTokens until SABR support is added"). Streams
> come from the visionOS InnerTube client, which needs no PoToken, and metadata from WEB without a token. The
> contract can be implemented and the bridge installed, but with v0.27.1 NewPipe **never calls** it: no `pot` is
> appended, `visitorData` from `potoken` is not sent, and `invalidate()` is never triggered by this module.

### 3.4 `:data:youtube-newpipe`

```kotlin
package tv.telvy.data.youtube.newpipe

public data class NewPipeConfig(
    val languageTag: String,                  // BCP-47, e.g. "ru-RU" → NewPipe Localization
    val country: String,                      // ISO 3166-1 alpha-2 → NewPipe ContentCountry
    val poTokenTimeout: Duration = 35.seconds,  // hard cap above potoken's mintTimeout (30 s)
    val cacheTtl: Duration = 5.minutes,
    val cacheSize: Int = 16,
    val maxResponseBytes: Long = 16L * 1024 * 1024,
    val scriptTimeout: Duration = 5.seconds,  // Rhino wall-clock budget per JS call
    val playerIdTtl: Duration = 1.hours,      // signed-in-streams §3.3: iframe_api player id / remembered failures
    val playerJsHeapHeadroom: Long = …,       // signed-in-streams §3.3 "Budgets": free heap needed to evaluate
    val maxPlayerJsBytes: Long = 6L * 1024 * 1024, // signed-in-streams §3.3 step 2: player JS download cap
)

public object NewPipeYouTubeSourceFactory {
    /**
     * Installs NewPipe's process-global state (Downloader, localization, PoTokenProvider, Rhino ContextFactory and
     * JavaScriptInterpreter) and returns the source. NewPipe is a global singleton, so a second call throws
     * IllegalStateException. Fails with SecurityException if a foreign Rhino global ContextFactory is installed.
     *
     * [httpClient] must be a dedicated client from core:network createHttpClient WITHOUT any auth plugin (§3.3).
     */
    public fun create(
        httpClient: HttpClient,
        config: NewPipeConfig,
        poTokenProvider: PoTokenProvider = UnavailablePoTokenProvider,
        dispatchers: DispatcherProvider = DefaultDispatcherProvider,
        clock: Clock = Clock.System,
        streamUserAgent: String = BrowserUserAgent, // User-Agent of streamDeobfuscator.verify (signed-in-streams)
    ): NewPipeYouTubeSource
}

public class NewPipeYouTubeSource internal constructor(/* … */) : YouTubeSource {
    /** Changes NewPipe Localization/ContentCountry for subsequent requests and clears the cache. */
    public fun updateLocale(languageTag: String, country: String)

    /**
     * Telvy's own n/sig extractor (`PlayerJsDeobfuscator`, signed-in-streams §3.3) on this source's downloader and
     * Rhino factory. Used only by the signed-in age-gated path; the anonymous path never prepares a player.
     */
    public val streamDeobfuscator: StreamDeobfuscator
}
```

Internal components (names informative, behaviour normative):

- **`KtorDownloader : org.schabi.newpipe.extractor.downloader.Downloader`** — executes NewPipe `Request`s on the
  supplied Ktor `HttpClient` (`runBlocking` on the extractor's IO thread), forwarding method, headers and body and
  returning code, headers, body and final URL. Before sending, and again for every redirect hop, it enforces the
  host allow-list (§7 decision 3): `youtube.com`, `*.youtube.com`, `youtube-nocookie.com`, `*.youtube-nocookie.com`,
  `*.googleapis.com`, `*.googlevideo.com`; other hosts fail with a `SecurityException` subclass (not an
  `IOException`, so the client's retry policy never repeats it; host logged, URL not). `*.google.com`
  is not allowed (§8.2). A `User-Agent` set by NewPipe replaces the client's default agent (visionOS needs its own);
  every other request is sent with a fixed desktop Firefox agent, never the app's `Telvy/<version>`: NewPipe expects a
  browser agent, and with a non-browser one the suggestion endpoint answers in ISO-8859-1 with non-Latin text as HTML
  numeric entities (Cyrillic suggestions became `&#1082;&#1086;…`). Bodies larger
  than `maxResponseBytes` are aborted. HTTP 429 → `ReCaptchaException` (NewPipe convention). No cookie storage
  (`HttpCookies` is not installed): only `Cookie` headers NewPipe sets on a request are sent.
- **`PoTokenBridge : org.schabi.newpipe.extractor.services.youtube.PoTokenProvider`** — installed with
  `YoutubeStreamExtractor.setPoTokenProvider`. Converts the `String` video ID with `VideoId.parseOrNull` (invalid →
  `null` without calling the provider), calls `poToken(id, PoTokenClient.Web)` under
  `withTimeoutOrNull(poTokenTimeout)` inside `runBlocking`, and maps `Success` to NewPipe
  `PoTokenResult(visitorData, playerRequestPoToken.value, streamingDataPoToken.value)`. `Failure`, timeout and any
  exception other than cancellation become `null` (NewPipe then uses clients that need no token) with a `Log.w` that
  contains no token or `visitorData` value. The last successful `expiresAt` per video is remembered for M3, and
  whether the result carried a `pot` is remembered for `streams(refresh = true)`. With v0.27.1 the bridge is
  installed but not invoked by NewPipe (§3.3 note); it is kept so that a NewPipe upgrade that re-enables PoTokens
  needs no API change.
- **Playback headers** — URLs from the visionOS client (`YoutubeParsingHelper.isVisionOsStreamingUrl`) must be
  fetched with the visionOS `User-Agent` (`YoutubeParsingHelper.getVisionOsUserAgent(localization)`); WEB URLs
  (`isWebStreamingUrl`) with `Origin`/`Referer: https://www.youtube.com`. These are exposed as
  `StreamInfo.requestHeaders` (§3.1, §7 decision 13), answering player-api §6.2 (b).
- **`TelvyRhinoContextFactory : org.mozilla.javascript.ContextFactory`** — installed with
  `ContextFactory.initGlobal` (before any NewPipe call). `onContextCreated` sets a `ClassShutter` that returns
  `false` for every class name, interpreted mode, an instruction observer that aborts the script once
  `scriptTimeout` elapses, and a bounded interpreter stack depth.
- **`TelvyJavaScriptInterpreter : org.schabi.newpipe.extractor.utils.JavaScriptInterpreter`** — installed with
  `JavaScript.setExternalJavaScriptInterpreter`; runs NewPipe's deobfuscation functions in a context from
  `TelvyRhinoContextFactory` with `initSafeStandardObjects()` (no `Packages`/`java` globals), string parameters only.
  Together with the global factory, every Rhino context NewPipe can create is shut.
- **Mapping** — NewPipe `StreamInfo`/`InfoItem`/`ChannelInfo`/`ChannelTabInfo`/`PlaylistInfo`/`KioskInfo` →
  §3.1/§3.2 models:
  - IDs extracted through NewPipe link handlers and validated with `core:model` parsers; items with missing or
    invalid IDs are dropped (debug log with item type only), never a failure of the whole call.
  - Video codec from the codec string: `av01*` → `AV1`, `vp9`/`vp09*` → `VP9`, `avc1*` → `H264`; any other codec
    is dropped. `isHdr` = VP9 profile 2 (`vp09.02.*`, or NewPipe's bare `vp9` codec string on the VP9.2 HDR itags
    330–337) or AV1 with 10-bit depth and HDR itag (YouTube HDR itags 330–337, 694–702).
  - `video` contains only progressive (`DeliveryMethod.PROGRESSIVE_HTTP`) video-only streams; muxed streams and
    OTF/post-live streams that need a generated manifest are excluded. `audio` contains progressive audio streams.
  - Stream fields M1/M2 as in the §3.1 table; `mimeType` from NewPipe `MediaFormat` (streams without a known format
    are dropped with a `Log.d` naming the itag only, never the URL, since M2 makes it non-null); `initRange`/`indexRange` only when both bounds are ≥ 0.
  - Audio: `trackId`, `displayName` (M1), `language` (BCP-47 from `audioLocale`), `trackType` from NewPipe
    `AudioTrackType`. `isDefault` is true for the original track (`ORIGINAL`, or the only track when there is no
    track info); all streams of one track share the flag.
  - `expiresAt` (M3) = minimum `expire` query parameter of the returned stream URLs, capped by the
    `PoTokenResult.expiresAt` used for this extraction.
  - Subtitles (M4): NewPipe's `StreamInfo` carries TTML timed-text URLs (`getSubtitlesDefault()`); the mapper sets
    the URL's `fmt` query parameter to `vtt` (the same URL NewPipe's `getSubtitles(MediaFormat.VTT)` builds), keeps
    language and `isAutoGenerated`, and drops subtitle URLs that are not `https://www.youtube.com/api/timedtext`.
  - Counts/durations reported as `-1` or unknown → `null`; thumbnail URLs starting with `//` get `https:`, other
    non-`https` thumbnail URLs are dropped; NewPipe unknown width/height → `0`.
  - Description: NewPipe HTML/Markdown → plain text (no markup is passed to the UI).
- **`PageToken` codec** — NewPipe `Page` (`url`, `id`, `ids`, `body`, `cookies`) serialised with
  kotlinx.serialization JSON and Base64url, prefixed with a format version. Malformed/unknown tokens →
  `Failure(AppError.Parsing)` without a network request. Continuation URLs still pass the downloader's allow-list.
- **Cache** — in-memory LRU (`cacheSize` entries, `cacheTtl`, via `Clock`) of NewPipe `StreamInfo` per `VideoId`,
  shared by `videoDetails`, `streams` and `related`, so opening a video performs one extraction. Failures and
  entries whose `expiresAt` is within `cacheTtl` are not served from cache. `streams(id, refresh = true)` evicts the
  entry, calls `PoTokenProvider.invalidate()` if that entry's URLs carried a `pot`, then extracts again. Nothing is written to disk.
- **Threading/cancellation** — every NewPipe call runs in `runInterruptible(dispatchers.io)`; coroutine
  cancellation interrupts the extractor thread, which aborts the in-flight Ktor call (`runBlocking` throws
  `InterruptedException`), and `CancellationException` is rethrown, never wrapped in `Failure`.
- **Error mapping** (most specific first):

  | NewPipe / JVM exception | `AppError` |
  |---|---|
  | `AgeRestrictedContentException`; a `ContentNotAvailableException` whose first player response is the age gate (`playabilityStatus.status` `AGE_CHECK_REQUIRED`/`AGE_VERIFICATION_REQUIRED`, or `LOGIN_REQUIRED` with `desktopLegacyAgeGateReason`; NewPipe v0.27.1 does not recognise the current "Sign in to confirm your age") | `Unavailable(AgeRestricted)` |
  | `GeographicRestrictionException`, `UnsupportedContentInCountryException` | `Unavailable(GeoRestricted)` |
  | `PrivateContentException` | `Unavailable(Private)` |
  | `PaidContentException`, `YoutubeMusicPremiumContentException` | `Unavailable(Paid)` |
  | `AccountTerminatedException` | `Unavailable(AccountTerminated)` |
  | `SignInConfirmNotBotException`, `ReCaptchaException` | `Unavailable(BotCheck)` |
  | `ContentNotSupportedException`, `UnsupportedTabException`, no playable streams/URLs | `Unavailable(Unsupported)` |
  | other `ContentNotAvailableException` | `Unavailable(NotFound)` |
  | `HttpResponseException` | `Http(status)` |
  | `CleartextRequestException`, allow-list rejection, Rhino `ClassShutter`/timeout abort | `Security` |
  | other `ParsingException`/`ExtractionException` | `Parsing` |
  | other `IOException` | `Network` |
  | anything else | `Unknown` |

  `AppError.message` never contains URLs with query strings or token values (it passes through `Redactor`).
  `Network`/`Parsing`/`Security`/`Unknown` keep the original throwable as `cause` (logged only through `Log`, which
  redacts throwable messages).
- **Channel handle** — NewPipe v0.27.1 parses but does not expose the `@handle`; it is read from the channel browse
  response NewPipe fetched (`metadata.channelMetadataRenderer.vanityChannelUrl`, else the page header) through a
  response tap in the installed downloader; `null` if absent.
- **Upcoming premieres/streams** — NewPipe fails their extraction (`LIVE_STREAM_OFFLINE`). `videoDetails` then
  maps the `videoDetails` object of the player response NewPipe fetched (`isUpcoming = true`, `publishedAt` =
  scheduled start, no channel avatar/subscriber count); `streams`/`related` return `Unavailable(Unsupported)`.

Module also ships `consumer-rules.pro` (R8 keep/dontwarn rules for NewPipeExtractor, Rhino, jsoup, protobuf-lite)
so `app/android` release builds work without app-level rules.

### 3.5 `:data:youtube-testing`

```kotlin
package tv.telvy.data.youtube.testing

/** Configurable in-memory source for feature tests; records calls. */
public class FakeYouTubeSource : YouTubeSource {
    public val calls: List<String>
    public var searchResult: AppResult<SearchResult>       // … one settable result per method
    // …
}

/** Generic invariants every YouTubeSource implementation must satisfy, given a scenario description. */
public abstract class YouTubeSourceContract {
    protected abstract fun createSource(): YouTubeSource
    protected abstract val scenario: ContractScenario   // IDs/queries known to the fixtures (or to the fake)
    protected open fun onContractTest(name: String) {}   // called before createSource(), e.g. to pick a recording
    protected open val timeout: Duration = 1.minutes     // per contract test; the live run raises it
    // tests: IDs valid, URLs https, pages chain until next == null, errors are Failure not exceptions, …
}
public data class ContractScenario(
    val searchQuery: String, val videoId: VideoId, val missingVideoId: VideoId, val channelId: ChannelId,
    val playlistId: PlaylistId, val trendingCategory: TrendingCategory = TrendingCategory.Live, val maxPages: Int = 5,
)

```

Internal to `:data:youtube-newpipe`'s `jvmCommonTest` (not public API, §8.11):

```kotlin
/**
 * Replays recorded HTTP exchanges (in order) for NewPipe; fails the test on any unexpected request. A request is
 * matched to the first unused exchange with the same FixtureRequestKey (method, URL reduced to significant query
 * parameters, normalised body hash); once those are used the last one is replayed again (tests sharing a scenario
 * record each distinct exchange once). `recordedAt` is the earliest response `Date` header of the scenario.
 */
internal class FixtureDownloader(resourceDir: String) : Downloader
/** Recorder used by `recordFixtures`; answers already-recorded requests from the recording. */
internal class FixtureRecorder(delegate: Downloader, scenarioDir: File) : Downloader
/** The scrubber applied when recording (and to requests before matching on replay). */
internal object FixtureScrubber
/** Request matching key shared by FixtureDownloader and FixtureRecorder (fixture policy below). */
internal object FixtureRequestKey
```

Fixtures live in `data/youtube-newpipe/src/jvmCommonTest/resources/fixtures/<scenario>/` as one gzipped JSON file
per exchange (`method`, `url`, request body hash, `status`, response headers, body); bodies above 256 KiB (player JS,
large InnerTube responses) are stored once, content-addressed, in `fixtures/_shared/`. Before each scenario the tests
reset NewPipe's static caches and seed its random generator, so recording and replay send identical requests. They are produced by a
developer-only `./gradlew :data:youtube-newpipe:recordFixtures` task, which passes everything through a scrubber
(removes `Set-Cookie`/`Cookie`, `Authorization`, `VISITOR_INFO1_LIVE`, `ip=`/`pot=` values, and visitor IDs in every
form: keyed `visitorData`/`VISITOR_DATA`, `serviceTrackingParams` `{"key":"visitor_data","value":…}` pairs, and any
standalone `Cgt…` base64 token, plain, JSON-escaped or URL-encoded).

**Fixture policy (replay is time-independent).** Replay must give the same result on any date, so nothing in a
fixture test may depend on the wall clock or on per-request nonces:
- *Matching.* Requests are matched on `FixtureRequestKey`: method; scheme, host, path and only an explicit allow-list
  of significant query parameters (`prettyPrint`, `alt`, `$fields`, `id`, `key`, `client`, `ds`, `gl`, `hl`, `q`,
  `xhr`, `v`, `lang`, `tlang`, `kind`, `fmt`, `caps`); and the SHA-256 of the scrubbed request body with the content
  playback nonce `cpn` normalised. Everything else (the player request's random `t`, `expire`, `signature`, `ei`,
  `ip`, `pot`, …) is ignored. A parameter that starts selecting different content must be added to the allow-list.
- *Clock.* On replay `FixtureSupport.source` gives the source a fixed clock at the scenario's `recordedAt` (unless a
  test passes its own), because recorded stream URLs carry an `expire` a few hours after recording and the
  `StreamInfoCache` compares it with the clock. Recording and live runs use `Clock.System`.
- `FixtureReplayTest` replays a scenario with a clock 180 days after recording and asserts every request is served.
Re-record only when NewPipe's request shape or YouTube's responses change, never because fixtures "aged".
`./gradlew :data:youtube-newpipe:liveSmokeTest` runs the contract against real YouTube; neither task is part of
`check`/`prePr` (plan §5 nightly smoke run is triggered manually/locally, as there is no CI).

## 4. Acceptance criteria

Each AC maps to at least one test named/annotated with its ID. Unless noted, tests run offline in
`jvmCommonTest` (executed for Desktop and Android host tests) against `FixtureDownloader` or a Ktor `MockEngine`
that fails on unexpected requests.

**API module**
- AC-1 `:data:youtube-api`, `:data:youtube-testing` and every `:feature:*` module resolve no `com.github.TeamNewPipe*`
  or `org.mozilla:rhino*` artifact on their main **or test** compile/runtime classpaths; a build check
  (`verifyYouTubeApiIsolation`, wired into `check`) fails otherwise.
- AC-2 `PageToken` round-trips NewPipe `Page` (url, id, ids, body, cookies); malformed, truncated and wrong-version
  tokens yield `Failure(AppError.Parsing)` with no request sent to the engine.
- AC-3 `PoToken.toString()`, `PoTokenResult.toString()` and string templates containing them reveal neither token
  value (the contract's `PoToken` wrapper; `visitorData` is covered by AC-35).
- AC-4 (M5) `StreamInfo`/`VideoStream`/`AudioStream`/`SubtitleTrack` `toString()` contain no URL.

**Contract (recorded fixtures)**
- AC-5 `search(query, All)` returns a mix of `VideoItem`/`ChannelItem`/`PlaylistItem` with valid IDs and a non-null
  `next`; the next page returns further items; `Videos`/`Channels`/`Playlists` filters return only that item type.
- AC-6 A misspelled-query fixture maps `suggestion`/`isCorrected`; `searchSuggestions` returns the recorded list.
- AC-7 `videoDetails` maps title, channel (id, name, avatar, subscriber count), duration, view and like counts,
  `publishedAt`, plain-text description (no HTML tags), tags, chapters and https thumbnails; an upcoming-premiere
  fixture sets `isUpcoming`.
- AC-8 `streams` returns only progressive video-only streams: AV1, VP9 and H.264 entries mapped from codec strings,
  unknown codecs dropped, width/height/fps/bitrate and the M2 fields (`mimeType`, `itag`, `contentLength`, `initRange`, `indexRange` as
  `LongRange`) filled, `isHdr`
  true only for the HDR fixture's HDR itags. Stream URLs in the result are deobfuscated (expected `n`/signature
  values from the fixture's player JS) with the Rhino `ClassShutter` active.
- AC-9 A multi-audio-track fixture yields audio streams with distinct `trackId`s and their `displayName` (M1), BCP-47 `language`, `trackType`
  (`Original`/`Dubbed`/`Descriptive`), Opus and AAC codecs, and `isDefault` true exactly for the original track.
- AC-10 (M4) Subtitles are mapped with language and `isAutoGenerated`; every URL is an https timed-text URL with
  `fmt=vtt`, and the fixture response for it is WebVTT (`WEBVTT` header).
- AC-11 Every `StreamInfo` whose URLs are visionOS streaming URLs has `requestHeaders["User-Agent"]` equal to
  NewPipe's visionOS user agent; WEB URLs get `Origin`/`Referer` `https://www.youtube.com`; `requestHeaders` never
  contains a key other than `User-Agent`/`Referer`/`Origin`, and constructing a `StreamInfo` with `Authorization`,
  `Cookie` or any other key throws `IllegalArgumentException`. A stream with an unknown `MediaFormat` is dropped with a
  debug log that contains no URL.
- AC-12 A live fixture sets `isLive` and `hlsUrl`/`dashUrl`; OTF/post-live streams are excluded; a video with no
  playable stream and no manifest URL yields `Failure(Unavailable(Unsupported))`.
- AC-13 (M3) `expiresAt` equals the smallest `expire` parameter of returned stream URLs, or the
  `PoTokenResult.expiresAt` used for the extraction if that is earlier; `duration` is set for VOD.
- AC-14 `related` returns valid `ContentItem`s from the same extraction as AC-7.
- AC-15 `channel` maps name, handle, avatar, banners, subscriber count, verified flag and available `tabs`;
  `channelTab` returns items for `Videos`, `Shorts`, `Live`, `Playlists` and follows `next` to a second page; a tab
  the channel does not have yields `Failure(Unavailable(Unsupported))`.
- AC-16 `playlist` returns details, thumbnails and the first page; `playlistItems` follows `next` until `null`; a mix
  (`RD…`) playlist fixture works.
- AC-17 `trending` for each `TrendingCategory` requests the matching NewPipe kiosk (`live`, `trending_music`,
  `trending_gaming`, `trending_movies_and_shows`, `trending_podcasts_episodes`) and returns videos (see §8.4 for the
  kiosks NewPipe v0.27.1 currently cannot parse).
- AC-18 Items with missing/invalid IDs are dropped without failing the call; `-1` counts/durations become `null`;
  `//` thumbnails become `https:`, `http:` thumbnails are dropped.
- AC-19 `NewPipeYouTubeSource` passes `YouTubeSourceContract`, and so does a configured `FakeYouTubeSource`.

**Errors, threading, cache**
- AC-20 Each row of the §3.4 error-mapping table is covered (exception thrown via `FixtureDownloader`/fake extractor
  → expected `AppError`); no public method throws anything but `CancellationException`.
- AC-21 Cancelling a call whose request is blocked in `MockEngine` cancels the engine request within 1 s and
  propagates `CancellationException` (not a `Failure`); after cancellation no further request of that extraction
  reaches the engine, even if NewPipe catches the failure and continues (the downloader keeps the thread interrupted
  and fails every later request with `InterruptedIOException`).
- AC-22 All extractor work runs on `DispatcherProvider.io` (verified with `TestDispatcherProvider`).
- AC-23 `videoDetails` + `streams` + `related` for one ID within `cacheTtl` cause one player extraction; after the
  TTL (advanced `FakeClock`) or `updateLocale` a new extraction happens; the cache never exceeds `cacheSize`;
  failures are not cached.
- AC-24 `streams(id, refresh = true)` performs a new extraction even within `cacheTtl`; it calls
  `PoTokenProvider.invalidate()` exactly once before re-extracting if the previous result's URLs carried `pot`, and
  not at all otherwise.
- AC-25 `create` applies `languageTag`/`country` to NewPipe `Localization`/`ContentCountry` (visible in request
  `hl`/`gl`); a second `create` throws `IllegalStateException`.

**Downloader / network (§3.1, §3.3)**
- AC-26 `KtorDownloader` forwards method, headers and body and maps status, headers, body and final URL; HTTP 429
  maps to `Unavailable(BotCheck)`. A request without a NewPipe `User-Agent` carries the browser agent, not the
  client's default; a Cyrillic query (`котики`) returns results and UTF-8 suggestions (fixture `search-cyrillic`).
- AC-27 Requests to hosts outside the allow-list and to `http://` URLs fail before reaching the engine.
- AC-28 A response body larger than `maxResponseBytes` is aborted and the call fails.
- AC-29 No request sent by the downloader carries `Authorization`; a `Set-Cookie` from one response is not sent on a
  later request unless NewPipe adds that `Cookie` header itself.

**PoToken hook**
- AC-30 After `create`, NewPipe's static provider is the bridge: it calls `poToken(id, PoTokenClient.Web)`;
  `Success` reaches NewPipe as `PoTokenResult(visitorData, playerRequestPoToken.value, streamingDataPoToken.value)`;
  `Failure`, a throwing provider and one exceeding `poTokenTimeout` produce `null`; an invalid video ID returns
  `null` without calling the provider; the default provider is `UnavailablePoTokenProvider`.
- AC-31 (conditional, §7 decision 11) With a fake provider returning tokens **and a NewPipe version that invokes the
  provider**, the recorded WEB player request carries the provider's
  `visitorData` in its context and the player-request token, and
  returned stream URLs carry `pot=<streamingDataPoToken>`. With v0.27.1 this AC is replaced by a canary test: a
  full `streams` extraction succeeds with `UnavailablePoTokenProvider`, and with a token-returning fake provider no
  request contains its tokens; the canary fails once NewPipe starts calling the provider, prompting re-enablement of
  the full AC.

**Rhino (§3.7)**
- AC-32 After `create`, `ContextFactory.getGlobal()` is `TelvyRhinoContextFactory`; scripts evaluated in any
  `Context.enter()` context and via NewPipe `JavaScript.run` cannot reach Java: `java.lang.System.exit(1)`,
  `Packages.java.io.File`, `java.lang.Runtime.getRuntime()`, `''.getClass()`, `importPackage(java.io)` all fail and
  the JVM keeps running.
- AC-33 A non-terminating script (`while(true){}`) run through `JavaScript.run` is aborted within
  `scriptTimeout` + 1 s with an error mapped to `AppError.Security`.
- AC-34 If a different global `ContextFactory` is already installed, `create` fails with `SecurityException` and
  NewPipe is not initialised.

**Logs and fixtures (§3.8)**
- AC-35 With `Log.minLevel = Verbose` and a `RecordingLogSink` across the whole fixture suite (incl. AC-30/31
  tokens), no log entry contains a `googlevideo.com` URL, `pot=`, `sig=`, any PoToken or visitorData value, or a
  response body.
- AC-36 A test scans all fixture files — raw, with each exchange body decoded (JSON-unescaped) and URL-decoded — and
  fails if they contain `Set-Cookie`/`Cookie`/`Authorization` headers, `VISITOR_INFO1_LIVE`, a non-placeholder
  `visitorData`/`visitor_data` value, any standalone `Cgt…` visitor-ID token, or `ip=`/`pot=` values other than the
  scrubber placeholder.

**Build (§3.10, §3.11)**
- AC-37 JitPack is declared once in `settings.gradle.kts` inside `exclusiveContent` restricted to the
  `com.github.TeamNewPipe` groups; all new artifacts are in `verification-metadata.xml`; `recordFixtures` and
  `liveSmokeTest` are not dependencies of `check`.
- AC-38 `./gradlew prePr` passes, including Android release (R8) builds of `app/android` with the module's consumer
  rules and core library desugaring (`desugar_jdk_libs_nio`, required by NewPipeExtractor below API 33).

## 5. Plan §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | All NewPipe traffic goes through a `core:network` client (`HttpsOnly`, TLS 1.2/1.3, system trust); plus a Google/YouTube host allow-list and response-size cap in the downloader (AC-26…28). |
| 3.2 Tokens | Partially | No OAuth tokens here. PoTokens are `PoToken` values (redacted `toString`), held only in memory for one extraction, never persisted or logged (AC-3, AC-35). |
| 3.3 Auth header isolation | Yes | `create` requires a dedicated client without the auth plugin; no `Authorization`, no cookie jar (AC-29). `app-shells` must not pass the authenticated client (§6). |
| 3.4 Backups | Yes | Nothing written to disk; cache is in memory only. |
| 3.5 Android components | No | Library declares no components. |
| 3.6 Updates | No | — |
| 3.7 Remote JS | Yes | YouTube player JS runs only inside NewPipe's Rhino with a deny-all `ClassShutter`, safe standard objects, no JS bridges, interpreted mode, time budget, installed both as global `ContextFactory` and as NewPipe's external interpreter; fail closed on a foreign factory (AC-8, AC-32…34). BotGuard is not executed here (task `potoken`). |
| 3.8 Logs | Yes | Models' `toString` omit URLs; no stream URLs, tokens, visitorData or bodies logged; error messages redacted (AC-4, AC-35); fixtures scrubbed (AC-36). |
| 3.9 Privacy | Partially | No third-party services; unauthenticated requests only. Search suggestions send typed text to YouTube — `features-public` may expose a toggle. |
| 3.10 Supply chain | Yes | NewPipeExtractor pinned to a release tag from JitPack restricted by `exclusiveContent`, Rhino pinned, checksums in `verification-metadata.xml` (AC-37). |
| 3.11 R8/debuggable | Yes | Consumer R8 rules shipped; release builds verified in `prePr` (AC-38). |
| 3.12 DIAL/cast | No | — |

## 6. Dependencies and impact on other modules

New catalog entries (final versions recorded in the implementation PR): NewPipeExtractor
`com.github.TeamNewPipe:NewPipeExtractor` **v0.27.1** (latest release, 2026-11-10; transitively nanojson from
JitPack, jsoup, protobuf-javalite, jsr305, Rhino **1.8.1** — pinned to what NewPipe uses), Android
`desugar_jdk_libs_nio`. Ktor, kotlinx-serialization, coroutines, Turbine come from `core-modules`.

Requires `core-modules` to be implemented (`AppResult`/`AppError`, `Log`/`Redactor`, `core:model` IDs, `core:network`
`createHttpClient`/`MockEngine` factory, `jvmCommon` source set, `core:testing`). Shares the M1–M6 `core:model`
additions with `player-api` (spec PR #7) and the `PoTokenProvider` contract with `potoken` (spec PR #8).

Shared-file changes:
- `settings.gradle.kts`: include `:data:youtube-api`, `:data:youtube-newpipe`, `:data:youtube-testing`; JitPack
  repository inside `exclusiveContent { filter { includeGroupByRegex("com\\.github\\.TeamNewPipe(\\..*)?") } }`.
- `gradle/libs.versions.toml`: append-only entries above.
- `gradle/verification-metadata.xml`: regenerated (additive).
- `:core:common`, `:core:model` and `docs/specs/core-modules.md`: additive changes from §3.1.
- `build-logic` `AndroidApplicationConventionPlugin`: enable `isCoreLibraryDesugaringEnabled` with
  `desugar_jdk_libs_nio` (needed by NewPipeExtractor on API < 33).

Module dependency graph:

```
core:common, core:model (api) ← data:youtube-api
data:youtube-api (api), core:network, core:common ← data:youtube-newpipe   (jvmCommon; NewPipeExtractor implementation)
data:youtube-api (api), core:testing ← data:youtube-testing                 (test source sets only)
```

Consumers:
- `potoken`: implements `PoTokenProvider` from `:data:youtube-api` (§3.3); depends on `:data:youtube-api`, not on
  `:data:youtube-newpipe`.
- `app-shells`: creates a dedicated `HttpClient` for NewPipe (no auth plugin), calls
  `NewPipeYouTubeSourceFactory.create` once at startup with the `potoken` provider and locale/country from settings,
  binds `YouTubeSource` in Koin; enables desugaring.
- `features-public`: depends on `:data:youtube-api` only and tests with `FakeYouTubeSource`.
- `player-*`: consume `StreamInfo` (separate video/audio, codec, HDR, audio tracks M1, DASH ranges M2, `expiresAt`
  M3, WebVTT M4, `requestHeaders`, applied only to the stream's own host); on `PlayerError.SourceExpired` the caller re-resolves with
  `streams(id, refresh = true)`.
- A future InnerTube-based source can implement `YouTubeSource` and reuse `YouTubeSourceContract`.

## 7. Resolved decisions

All proposals below were accepted by the coordinator on behalf of the user during review of this spec.

1. **Where does `PoTokenProvider` live?** *Decided by coordinator:* in `:data:youtube-api`, contract verbatim from
   `potoken` §3.1 (§3.3). The implementation PR updates the plan §2 module descriptions accordingly.
2. **`core:model`/`core:common` additions (§3.1).** M1–M6 are adopted from `player-api` §6.2. *Decision* for the
   rest: accept `AppError.Unavailable`/`Parsing`, `AudioTrackType`, `StreamInfo.isLive`/`duration`/
   `requestHeaders` (decision 13) and `Playlist.thumbnails` as additive, defaulted changes, made by whichever of `player-api`/`player-media3`/this
   task lands first, together with the `core-modules.md` update.
3. **Downloader host allow-list.** Fail-closed on unknown hosts could break when NewPipe starts using a new Google
   host. *Decision:* keep the allow-list (§3.4); a rejection logs the host at `warn` so the nightly/manual smoke test
   reveals it, and the list is updated by release.
4. **OTF / post-live streams and muxed streams.** *Decision:* MVP exposes only progressive video-only + audio streams
   and YouTube's HLS/DASH URLs; OTF/DVR (need NewPipe's `YoutubeOtfDashManifestCreator`/`YoutubePostLiveStreamDvr…`)
   are deferred to `player-media3`, which can request an additive `StreamInfo` field later. Muxed (itag 18) is not
   exposed.
5. **JitPack as a repository.** NewPipeExtractor releases are published only on JitPack (Maven Central has snapshots
   only). *Decision:* use JitPack restricted with `exclusiveContent` to TeamNewPipe groups + dependency verification
   checksums; building NewPipe from source (git submodule/included build) is the fallback if JitPack becomes
   unreliable.
6. **`rhino-engine` (javax.script provider).** NewPipe declares it but extraction only uses Rhino core.
   *Decision:* exclude `org.mozilla:rhino-engine` if AC-8/AC-32 still pass, to remove an extra script entry point.
7. **PoToken timeout.** *Decision:* bridge hard cap `poTokenTimeout = 35 s`, above `potoken`'s `mintTimeout`
   (30 s), so the provider's own timeout normally fires first. Rejection feedback is `invalidate()` via
   `streams(refresh = true)`.
8. **Trending categories.** YouTube removed the general Trending page; NewPipe's deprecated `Trending` kiosk is not
   exposed. *Decision:* `TrendingCategory` covers the five remaining kiosks; `features-public` home uses `Live` and
   `Music` by default.
9. **Redaction of googlevideo `ip`/`n` parameters.** *Decision:* not needed in `Redactor` because this module never
   logs stream URLs (AC-35) and models omit URLs from `toString` (AC-4); add `ip` to `Redactor` if another module
   starts logging such URLs.
10. **Fixture size.** Player JS is ~2–3 MB. *Decision:* gzip fixtures, share one player-JS fixture across scenarios,
    budget ≤ 15 MB in the repo; re-record with `recordFixtures` when YouTube changes break the live smoke test.
11. **PoToken contract vs. NewPipeExtractor v0.27.1 (the contract cannot work end-to-end with this NewPipe version).** NewPipe's
    `YoutubeStreamExtractor.setPoTokenProvider` is a no-op in v0.27.1: NewPipe dropped PoToken-using clients until it
    supports SABR, and fetches streams through the visionOS client. Consequences: (a) `potoken` tokens and its
    `visitorData` are never used by `youtube-newpipe`; (b) no `pot=` in stream URLs, so `invalidate()` is never
    triggered from here; (c) `PoTokenClient.WebEmbedded` is never requested (NewPipe's interface only has a WEB
    method). *Decision:* keep the contract and install the bridge (forward-compatible, zero cost); make AC-31
    conditional with a canary test (§4); MVP playback must not depend on `potoken`. Alternative (rejected): have
    `youtube-newpipe` call InnerTube WEB with PoTokens itself — that duplicates NewPipe's player parsing and SABR work.
12. **`PoTokenResult.visitorData` is a plain `String` in a data class.** Its generated `toString()` prints
    `visitorData`, which `core-modules` treats as sensitive (`X-Goog-Visitor-Id` is redacted). *Decision (updated in
    review of the implementation PR):* this task, which owns the type in `:data:youtube-api`, overrides
    `PoTokenResult.toString()` to redact `visitorData` and both tokens (AC-3; potoken spec Q13). `youtube-newpipe`
    never logs the object either way (AC-35).
13. **Playback request headers (answers player-api §6.2 (b)).** visionOS streaming URLs need the visionOS
    `User-Agent`, which only the data layer knows (it depends on NewPipe's client version constants). *Decision:* one
    more additive `core:model` field, `StreamInfo.requestHeaders: Map<String, String> = emptyMap()`, populated as in
    §3.4 and copied by the player into `PlaybackItem.headers`. Only `User-Agent`, `Referer`, `Origin` are allowed;
    `Authorization`/`Cookie` never; engines apply them only to the stream's own host (§3.1); covered by AC-11.
14. **M2 `mimeType: String` is non-null.** NewPipe's `MediaFormat` can be `null` for unknown itags. *Decision:* drop
    such streams (they cannot be described in a DASH manifest anyway) rather than make `mimeType` nullable; the drop
    is logged at debug level without URLs (AC-11).

## 8. Implementation notes (implementation PR)

Deviations found while implementing against NewPipeExtractor v0.27.1 and live YouTube (2026-11-29), with the tests
that pin them:

1. **`PageToken.toString()` is redacted.** NewPipe continuations carry `visitorData` (kiosk `Page.id`, request
   bodies); printing a token would leak it into logs (plan §3.8). No API change.
2. **`*.google.com` removed from the allow-list** (review finding). No request of NewPipe v0.27.1 goes to a
   `google.com` host: the full fixture recording and the live smoke test ran through `KtorDownloader` with the
   narrowed list. If NewPipe starts needing one, add that exact host (fail-closed; AC-27 asserts `www.google.com`,
   `accounts.google.com` and `consent.google.com` are rejected).
3. **Interface language (AC-25).** `YoutubeService.getSupportedLocalizations()` in v0.27.1 contains only `en-GB`, so
   NewPipe always sends `hl=en-GB`; `create`/`updateLocale` still set NewPipe's preferred `Localization` (asserted)
   and `gl` follows `country` (asserted in the recorded request).
4. **Trending (AC-17).** With the current YouTube responses NewPipe v0.27.1 returns no items for
   `trending_music`/`trending_movies_and_shows` and fails to parse `trending_podcasts_episodes` (`Parsing`). The
   kiosk mapping is asserted for all five categories with a fake gateway; the fixture test requires videos from
   `Live` and `Gaming` and a `Success` or `Parsing` result (never an exception) for the other three.
   *Re-checked 2026-11-30 (Home trending fix):* a live probe still gives Live 8 videos, Gaming 50, Music 0, Movies
   and trailers 0 and Podcasts `ParsingException: Could not get channel name`. v0.27.1 is still the latest
   NewPipeExtractor release, and `dev` after it has no kiosk/trending fix (open upstream PR TeamNewPipe/NewPipeExtractor#1402
   only removes the old combined Trending kiosk), so the dependency is not upgraded. Home covers the gap with a
   search fallback per category (features-public §3.4, AC-14b); this module's behaviour is unchanged.
5. **Deobfuscation (AC-8).** v0.27.1 returns only visionOS streaming URLs, which need no signature/`n`
   deobfuscation, and NewPipe's own n/sig function extraction does not match the current player JS (it fails the
   same way in NewPipe's default Rhino). AC-8 therefore asserts that (a) recorded player JS gives the same result in
   the sandbox as in NewPipe's unmodified Rhino (run in a child JVM without any global `ContextFactory`), and (b) deobfuscation-style JS (closures, splice/reverse,
   try/catch) returns the same value through `JavaScript.run` in the sandbox as in an unsandboxed context.
6. **HDR (AC-8).** The visionOS client returns no HDR formats for the HDR fixture video (asserted: no `isHdr`);
   HDR itag/codec-string mapping (VP9.2, bare `vp9` on 330–337, AV1 10-bit on 694–702) is tested on NewPipe stream
   objects.
7. **AC-30 "NewPipe's static provider".** `YoutubeStreamExtractor.setPoTokenProvider` is a no-op without a getter in
   v0.27.1; the test asserts the bridge installed by the factory (and the AC-31 canary covers NewPipe's use).
8. **AC-38.** `app/android` is wired to this module by `app-shells`; this PR enables core library desugaring in the
   Android application convention plugin and verified an R8 release build and lint of `app/android` with the module
   added temporarily.
9. **Fixture recording.** The upcoming-premiere scenario (`video-upcoming`) cannot be re-recorded at will;
   `recordFixtures` keeps it.
10. **`NewPipeConfig` validates its values** (non-blank `languageTag`, 2-letter `country`, positive timeouts, sizes)
    and throws `IllegalArgumentException` otherwise, so a misconfiguration fails at startup, not on first use.
11. **Fixture replay moved out of `:data:youtube-testing`** (review finding). `FixtureDownloader` extends NewPipe's
    `Downloader`, so keeping it in `:data:youtube-testing` would put NewPipe and Rhino on every feature test classpath
    (AC-1 gap). It now lives, `internal`, in `:data:youtube-newpipe`'s test sources together with `FixtureRecorder` and
    `FixtureScrubber`; `:data:youtube-testing` has no NewPipe dependency and is itself checked by AC-1.
12. **`streams(refresh = true)`** wraps `PoTokenProvider.invalidate()` like every other call: a provider that throws
    yields a `Failure` (cancellation is rethrown).
13. **Time-independent fixture replay** (fix after main broke on 2026-11-30). Fixtures recorded on 2026-11-29 stopped
    matching once their stream URLs' `expire` passed: the fixture tests used `Clock.System`, so the cache judged the
    first extraction stale and re-extracted, sending new random `t`/`cpn` values that were part of the match key.
    Replay now pins the clock to the recording time and ignores nonces and other non-allow-listed parameters (fixture
    policy, §3.5). The stored player-request body hashes were migrated to the `cpn`-normalised hash; no fixture
    content was re-recorded.
