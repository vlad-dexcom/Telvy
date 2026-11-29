# Spec: youtube-newpipe

Task `youtube-newpipe` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `core-modules`
([spec](core-modules.md)). Status: **proposed** (open questions in §7). The implementation PR must reference the
acceptance-criteria IDs (`AC-n`) below in test names/KDoc and in its description.

## 1. Goal

Give every feature module a single, replaceable, unauthenticated source of public YouTube data, and implement it on
NewPipeExtractor with the §3 security requirements enforced and covered by tests:

| Module | Purpose |
|---|---|
| `:data:youtube-api` | `YouTubeSource` interface, its request/response models, `PageToken`, and the `PoTokenProvider` hook. `commonMain` only, no JVM/NewPipe types. |
| `:data:youtube-newpipe` | `NewPipeYouTubeSource` on NewPipeExtractor in the shared `jvmCommon` source set (Android + Desktop): search, suggestions, video details, streams (separate video/audio, AV1/VP9/H.264, audio tracks, subtitles), related, channel and tabs, playlist, trending. Ktor-backed NewPipe `Downloader`, PoToken bridge, Rhino `ClassShutter` (§3.7). |
| `:data:youtube-testing` | `FakeYouTubeSource` for feature tests and the reusable `YouTubeSourceContract` test suite; `FixtureDownloader` for recorded HTTP fixtures. Used only from test source sets. |

Feature modules depend on `:data:youtube-api` only (plan §2 rule); `NewPipeYouTubeSource` is wired in `app/*` via DI.

All modules use the `telvy.kmp.library` convention (Android `minSdk 28`, Desktop JVM 21), `explicitApi()`, and
packages `tv.telvy.data.youtube.api`, `tv.telvy.data.youtube.newpipe`, `tv.telvy.data.youtube.testing`.

## 2. Out of scope

- The PoToken/BotGuard runner (WebView/JCEF) and token caching/refresh — task `potoken`. This task only defines the
  `PoTokenProvider` interface (§3.3) and bridges it into NewPipe.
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
PR (all new properties have defaults, so existing call sites compile unchanged):

```kotlin
// :core:common — new AppError variants
public data class Unavailable(val reason: UnavailableReason, override val message: String) : AppError
public data class Parsing(override val message: String, val cause: Throwable? = null) : AppError
public enum class UnavailableReason {
    NotFound, Private, AgeRestricted, GeoRestricted, Paid, AccountTerminated, BotCheck, Unsupported,
}

// :core:model — additions
public data class ByteRange(val first: Long, val last: Long)                      // inclusive
public enum class AudioTrackType { Original, Dubbed, Descriptive, Secondary }

public data class VideoStream(
    /* existing: */ val url: String, val codec: VideoCodec, val width: Int, val height: Int, val fps: Int,
    val bitrate: Long, val isHdr: Boolean,
    /* new: */ val itag: Int = 0, val mimeType: String? = null, val codecString: String? = null,
    val contentLength: Long? = null, val initRange: ByteRange? = null, val indexRange: ByteRange? = null,
)
public data class AudioStream(
    /* existing: */ val url: String, val codecName: String, val bitrate: Long, val language: String?,
    val isDefault: Boolean,
    /* new: */ val itag: Int = 0, val mimeType: String? = null, val trackId: String? = null,
    val trackName: String? = null, val trackType: AudioTrackType? = null, val sampleRate: Int? = null,
    val channels: Int? = null, val contentLength: Long? = null, val initRange: ByteRange? = null,
    val indexRange: ByteRange? = null,
)
public data class StreamInfo(
    /* existing: */ val videoId: VideoId, val video: List<VideoStream>, val audio: List<AudioStream>,
    val subtitles: List<SubtitleTrack>, val hlsUrl: String?, val dashUrl: String?,
    /* new: */ val isLive: Boolean = false, val duration: Duration? = null, val expiresAt: Instant? = null,
)
public data class Playlist(
    /* existing: */ val id: PlaylistId, val title: String, val owner: ChannelRef?, val videoCount: Int?,
    /* new: */ val thumbnails: List<Thumbnail> = emptyList(),
)
```

`StreamInfo`, `VideoStream`, `AudioStream`, `SubtitleTrack` `toString()` are overridden to omit `url`/`hlsUrl`/
`dashUrl` (they carry signatures, `pot`, `ip`), so logging a model never leaks a stream URL.

### 3.2 `:data:youtube-api` — `YouTubeSource`

```kotlin
package tv.telvy.data.youtube.api

/** Unauthenticated public YouTube data. All methods are main-safe and never throw except CancellationException. */
public interface YouTubeSource {
    public suspend fun search(query: String, filter: SearchFilter = SearchFilter.All, page: PageToken? = null): AppResult<SearchResult>
    public suspend fun searchSuggestions(query: String): AppResult<List<String>>
    public suspend fun videoDetails(id: VideoId): AppResult<VideoDetails>
    public suspend fun streams(id: VideoId): AppResult<StreamInfo>
    public suspend fun related(id: VideoId): AppResult<List<ContentItem>>
    public suspend fun channel(id: ChannelId): AppResult<ChannelDetails>
    public suspend fun channelTab(id: ChannelId, tab: ChannelTab, page: PageToken? = null): AppResult<Page<ContentItem>>
    public suspend fun playlist(id: PlaylistId): AppResult<PlaylistPage>
    public suspend fun playlistItems(id: PlaylistId, page: PageToken): AppResult<Page<Video>>
    public suspend fun trending(category: TrendingCategory, page: PageToken? = null): AppResult<Page<Video>>
}

/** Opaque continuation. Valid only for the source instance/app version that produced it; never persist it. */
@JvmInline public value class PageToken(public val value: String)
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

### 3.3 `:data:youtube-api` — `PoTokenProvider` (implemented by task `potoken`)

`PoTokenProvider` lives in `:data:youtube-api` (not in `:data:potoken` as plan §2 lists it), so that
`:data:youtube-newpipe` and `:data:potoken` both depend only on the API module and not on each other. `:data:potoken`
implements it (`BotGuardPoTokenProvider`); `app/*` passes that instance to `NewPipeYouTubeSourceFactory.create`.

```kotlin
package tv.telvy.data.youtube.api

public interface PoTokenProvider {
    /**
     * Proof-of-origin tokens for a YouTube WEB-client player request for [videoId].
     *
     * Returns null when no token can be produced (the source then uses clients that do not need one, so some
     * formats may be missing). Must not throw except CancellationException. Must be safe to call concurrently.
     * May suspend; the caller enforces [NewPipeConfig.poTokenTimeout]. Caching/refresh is the provider's job.
     */
    public suspend fun webClientPoToken(videoId: VideoId): PoTokenResult?
}

/** Values are secrets: never logged, never persisted by youtube-newpipe. */
public class PoTokenResult(
    public val visitorData: Secret,
    public val playerRequestPoToken: Secret,
    public val streamingDataPoToken: Secret?,
) {
    override fun toString(): String = "PoTokenResult([REDACTED])"
    // equals/hashCode compare the wrapped values (for tests)
}

public object NoPoTokenProvider : PoTokenProvider {
    override suspend fun webClientPoToken(videoId: VideoId): PoTokenResult? = null
}
```

`Secret` is `tv.telvy.core.security.Secret`; `:data:youtube-api` therefore has an `api` dependency on
`:core:security` (in addition to `:core:common` and `:core:model`).

### 3.4 `:data:youtube-newpipe`

```kotlin
package tv.telvy.data.youtube.newpipe

public data class NewPipeConfig(
    val languageTag: String,                  // BCP-47, e.g. "ru-RU" → NewPipe Localization
    val country: String,                      // ISO 3166-1 alpha-2 → NewPipe ContentCountry
    val poTokenTimeout: Duration = 25.seconds,
    val cacheTtl: Duration = 5.minutes,
    val cacheSize: Int = 16,
    val maxResponseBytes: Long = 16L * 1024 * 1024,
    val scriptTimeout: Duration = 5.seconds,  // Rhino wall-clock budget per JS call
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
        poTokenProvider: PoTokenProvider = NoPoTokenProvider,
        dispatchers: DispatcherProvider = DefaultDispatcherProvider,
        clock: Clock = Clock.System,
    ): NewPipeYouTubeSource
}

public class NewPipeYouTubeSource internal constructor(/* … */) : YouTubeSource {
    /** Changes NewPipe Localization/ContentCountry for subsequent requests and clears the cache. */
    public fun updateLocale(languageTag: String, country: String)
}
```

Internal components (names informative, behaviour normative):

- **`KtorDownloader : org.schabi.newpipe.extractor.downloader.Downloader`** — executes NewPipe `Request`s on the
  supplied Ktor `HttpClient` (`runBlocking` on the extractor's IO thread), forwarding method, headers and body and
  returning code, headers, body and final URL. Before sending it enforces the host allow-list (§7 Q3):
  `youtube.com`, `*.youtube.com`, `youtube-nocookie.com`, `*.youtube-nocookie.com`, `*.googleapis.com`,
  `*.googlevideo.com`, `*.google.com`; other hosts fail with `IOException` (host logged, URL not). Bodies larger
  than `maxResponseBytes` are aborted. HTTP 429 → `ReCaptchaException` (NewPipe convention). No cookie storage
  (`HttpCookies` is not installed): only `Cookie` headers NewPipe sets on a request are sent.
- **`PoTokenBridge : org.schabi.newpipe.extractor.services.youtube.PoTokenProvider`** — installed with
  `YoutubeStreamExtractor.setPoTokenProvider`. Converts the `String` video ID with `VideoId.parseOrNull` (invalid →
  `null` without calling the provider), calls `webClientPoToken` under `withTimeoutOrNull(poTokenTimeout)` inside
  `runBlocking`, maps to NewPipe `PoTokenResult`, and turns any exception other than cancellation into `null` with a
  `Log.w` that contains no token values.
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
    is dropped. `isHdr` = VP9 profile 2 (`vp09.02.*`) or AV1 with 10-bit depth and HDR itag (YouTube HDR itags
    330–337, 694–702).
  - `video` contains only progressive (`DeliveryMethod.PROGRESSIVE_HTTP`) video-only streams; muxed streams and
    OTF/post-live streams that need a generated manifest are excluded. `audio` contains progressive audio streams.
  - Audio: `trackId`, `trackName`, `language` (BCP-47 from `audioLocale`), `trackType` from NewPipe
    `AudioTrackType`. `isDefault` is true for the original track (`ORIGINAL`, or the only track when there is no
    track info); all streams of one track share the flag.
  - `expiresAt` = minimum `expire` query parameter of the returned stream URLs.
  - Counts/durations reported as `-1` or unknown → `null`; thumbnail URLs starting with `//` get `https:`, other
    non-`https` thumbnail URLs are dropped; NewPipe unknown width/height → `0`.
  - Description: NewPipe HTML/Markdown → plain text (no markup is passed to the UI).
- **`PageToken` codec** — NewPipe `Page` (`url`, `id`, `ids`, `body`, `cookies`) serialised with
  kotlinx.serialization JSON and Base64url, prefixed with a format version. Malformed/unknown tokens →
  `Failure(AppError.Parsing)` without a network request. Continuation URLs still pass the downloader's allow-list.
- **Cache** — in-memory LRU (`cacheSize` entries, `cacheTtl`, via `Clock`) of NewPipe `StreamInfo` per `VideoId`,
  shared by `videoDetails`, `streams` and `related`, so opening a video performs one extraction. Failures and
  entries whose `expiresAt` is within `cacheTtl` are not served from cache. Nothing is written to disk.
- **Threading/cancellation** — every NewPipe call runs in `runInterruptible(dispatchers.io)`; coroutine
  cancellation interrupts the extractor thread, which aborts the in-flight Ktor call (`runBlocking` throws
  `InterruptedException`), and `CancellationException` is rethrown, never wrapped in `Failure`.
- **Error mapping** (most specific first):

  | NewPipe / JVM exception | `AppError` |
  |---|---|
  | `AgeRestrictedContentException` | `Unavailable(AgeRestricted)` |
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
    // tests: IDs valid, URLs https, pages chain until next == null, errors are Failure not exceptions, …
}

/** Replays recorded HTTP exchanges (in order) for NewPipe; fails the test on any unexpected request. */
public class FixtureDownloader(resourceDir: String) : Downloader      // jvm only
```

Fixtures live in `data/youtube-newpipe/src/jvmCommonTest/resources/fixtures/<scenario>/` as one gzipped JSON file
per exchange (`method`, `url`, request body hash, `status`, response headers, body). They are produced by a
developer-only `./gradlew :data:youtube-newpipe:recordFixtures` task, which passes everything through a scrubber
(removes `Set-Cookie`/`Cookie`, `visitorData`, `VISITOR_INFO1_LIVE`, `ip=`/`pot=` values, `Authorization`).
`./gradlew :data:youtube-newpipe:liveSmokeTest` runs the contract against real YouTube; neither task is part of
`check`/`prePr` (plan §5 nightly smoke run is triggered manually/locally, as there is no CI).

## 4. Acceptance criteria

Each AC maps to at least one test named/annotated with its ID. Unless noted, tests run offline in
`jvmCommonTest` (executed for Desktop and Android host tests) against `FixtureDownloader` or a Ktor `MockEngine`
that fails on unexpected requests.

**API module**
- AC-1 `:data:youtube-api` and every `:feature:*` module resolve no `com.github.TeamNewPipe*` or `org.mozilla:rhino*`
  artifact; a build check (`verifyYouTubeApiIsolation`, wired into `check`) fails otherwise.
- AC-2 `PageToken` round-trips NewPipe `Page` (url, id, ids, body, cookies); malformed, truncated and wrong-version
  tokens yield `Failure(AppError.Parsing)` with no request sent to the engine.
- AC-3 `PoTokenResult.toString()` and string templates containing it reveal none of the three token values.
- AC-4 `StreamInfo`/`VideoStream`/`AudioStream`/`SubtitleTrack` `toString()` contain no URL.

**Contract (recorded fixtures)**
- AC-5 `search(query, All)` returns a mix of `VideoItem`/`ChannelItem`/`PlaylistItem` with valid IDs and a non-null
  `next`; the next page returns further items; `Videos`/`Channels`/`Playlists` filters return only that item type.
- AC-6 A misspelled-query fixture maps `suggestion`/`isCorrected`; `searchSuggestions` returns the recorded list.
- AC-7 `videoDetails` maps title, channel (id, name, avatar, subscriber count), duration, view and like counts,
  `publishedAt`, plain-text description (no HTML tags), tags, chapters and https thumbnails; an upcoming-premiere
  fixture sets `isUpcoming`.
- AC-8 `streams` returns only progressive video-only streams: AV1, VP9 and H.264 entries mapped from codec strings,
  unknown codecs dropped, width/height/fps/bitrate/itag/mimeType/content length/init and index ranges filled, `isHdr`
  true only for the HDR fixture's HDR itags. Stream URLs in the result are deobfuscated (expected `n`/signature
  values from the fixture's player JS) with the Rhino `ClassShutter` active.
- AC-9 A multi-audio-track fixture yields audio streams with distinct `trackId`s, BCP-47 `language`, `trackType`
  (`Original`/`Dubbed`/`Descriptive`), Opus and AAC codecs, and `isDefault` true exactly for the original track.
- AC-10 Subtitles are mapped with language and `isAutoGenerated`; all URLs are https.
- AC-11 A live fixture sets `isLive` and `hlsUrl`/`dashUrl`; OTF/post-live streams are excluded; a video with no
  playable stream and no manifest URL yields `Failure(Unavailable(Unsupported))`.
- AC-12 `expiresAt` equals the smallest `expire` parameter of returned stream URLs; `duration` is set for VOD.
- AC-13 `related` returns valid `ContentItem`s from the same extraction as AC-7.
- AC-14 `channel` maps name, handle, avatar, banners, subscriber count, verified flag and available `tabs`;
  `channelTab` returns items for `Videos`, `Shorts`, `Live`, `Playlists` and follows `next` to a second page; a tab
  the channel does not have yields `Failure(Unavailable(Unsupported))`.
- AC-15 `playlist` returns details, thumbnails and the first page; `playlistItems` follows `next` until `null`; a mix
  (`RD…`) playlist fixture works.
- AC-16 `trending` for each `TrendingCategory` requests the matching NewPipe kiosk (`live`, `trending_music`,
  `trending_gaming`, `trending_movies_and_shows`, `trending_podcasts_episodes`) and returns videos.
- AC-17 Items with missing/invalid IDs are dropped without failing the call; `-1` counts/durations become `null`;
  `//` thumbnails become `https:`, `http:` thumbnails are dropped.
- AC-18 `NewPipeYouTubeSource` passes `YouTubeSourceContract`, and so does a configured `FakeYouTubeSource`.

**Errors, threading, cache**
- AC-19 Each row of the §3.4 error-mapping table is covered (exception thrown via `FixtureDownloader`/fake extractor
  → expected `AppError`); no public method throws anything but `CancellationException`.
- AC-20 Cancelling a call whose request is blocked in `MockEngine` cancels the engine request within 1 s and
  propagates `CancellationException` (not a `Failure`).
- AC-21 All extractor work runs on `DispatcherProvider.io` (verified with `TestDispatcherProvider`).
- AC-22 `videoDetails` + `streams` + `related` for one ID within `cacheTtl` cause one player extraction; after the
  TTL (advanced `FakeClock`) or `updateLocale` a new extraction happens; the cache never exceeds `cacheSize`;
  failures are not cached.
- AC-23 `create` applies `languageTag`/`country` to NewPipe `Localization`/`ContentCountry` (visible in request
  `hl`/`gl`); a second `create` throws `IllegalStateException`.

**Downloader / network (§3.1, §3.3)**
- AC-24 `KtorDownloader` forwards method, headers and body and maps status, headers, body and final URL; HTTP 429
  maps to `Unavailable(BotCheck)`.
- AC-25 Requests to hosts outside the allow-list and to `http://` URLs fail before reaching the engine.
- AC-26 A response body larger than `maxResponseBytes` is aborted and the call fails.
- AC-27 No request sent by the downloader carries `Authorization`; a `Set-Cookie` from one response is not sent on a
  later request unless NewPipe adds that `Cookie` header itself.

**PoToken hook**
- AC-28 After `create`, NewPipe's static provider is the bridge: tokens from a fake `PoTokenProvider` reach
  NewPipe unchanged; `null` stays `null`; a throwing provider and one exceeding `poTokenTimeout` produce `null`;
  an invalid video ID returns `null` without calling the provider; the default is `NoPoTokenProvider`.
- AC-29 With a fake provider returning tokens, the recorded player request carries the player-request token and
  returned stream URLs carry `pot=<streamingDataPoToken>`.

**Rhino (§3.7)**
- AC-30 After `create`, `ContextFactory.getGlobal()` is `TelvyRhinoContextFactory`; scripts evaluated in any
  `Context.enter()` context and via NewPipe `JavaScript.run` cannot reach Java: `java.lang.System.exit(1)`,
  `Packages.java.io.File`, `java.lang.Runtime.getRuntime()`, `''.getClass()`, `importPackage(java.io)` all fail and
  the JVM keeps running.
- AC-31 A non-terminating script (`while(true){}`) run through `JavaScript.run` is aborted within
  `scriptTimeout` + 1 s with an error mapped to `AppError.Security`.
- AC-32 If a different global `ContextFactory` is already installed, `create` fails with `SecurityException` and
  NewPipe is not initialised.

**Logs and fixtures (§3.8)**
- AC-33 With `Log.minLevel = Verbose` and a `RecordingLogSink` across the whole fixture suite (incl. AC-28/29
  tokens), no log entry contains a `googlevideo.com` URL, `pot=`, `sig=`, any PoToken or visitorData value, or a
  response body.
- AC-34 A test scans all fixture files and fails if they contain `Set-Cookie`/`Cookie`/`Authorization` headers,
  `VISITOR_INFO1_LIVE`, a non-placeholder `visitorData`, or `ip=`/`pot=` values other than the scrubber placeholder.

**Build (§3.10, §3.11)**
- AC-35 JitPack is declared once in `settings.gradle.kts` inside `exclusiveContent` restricted to the
  `com.github.TeamNewPipe` groups; all new artifacts are in `verification-metadata.xml`; `recordFixtures` and
  `liveSmokeTest` are not dependencies of `check`.
- AC-36 `./gradlew prePr` passes, including Android release (R8) builds of `app/android` with the module's consumer
  rules and core library desugaring (`desugar_jdk_libs_nio`, required by NewPipeExtractor below API 33).

## 5. Plan §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | All NewPipe traffic goes through a `core:network` client (`HttpsOnly`, TLS 1.2/1.3, system trust); plus a Google/YouTube host allow-list and response-size cap in the downloader (AC-24…26). |
| 3.2 Tokens | Partially | No OAuth tokens here. PoTokens/visitorData are wrapped in `Secret`, held only in memory by NewPipe for one request, never persisted (AC-3). |
| 3.3 Auth header isolation | Yes | `create` requires a dedicated client without the auth plugin; no `Authorization`, no cookie jar (AC-27). `app-shells` must not pass the authenticated client (§6). |
| 3.4 Backups | Yes | Nothing written to disk; cache is in memory only. |
| 3.5 Android components | No | Library declares no components. |
| 3.6 Updates | No | — |
| 3.7 Remote JS | Yes | YouTube player JS runs only inside NewPipe's Rhino with a deny-all `ClassShutter`, safe standard objects, no JS bridges, interpreted mode, time budget, installed both as global `ContextFactory` and as NewPipe's external interpreter; fail closed on a foreign factory (AC-8, AC-30…32). BotGuard is not executed here (task `potoken`). |
| 3.8 Logs | Yes | Models' `toString` omit URLs; no stream URLs, tokens, visitorData or bodies logged; error messages redacted (AC-4, AC-33); fixtures scrubbed (AC-34). |
| 3.9 Privacy | Partially | No third-party services; unauthenticated requests only. Search suggestions send typed text to YouTube — `features-public` may expose a toggle. |
| 3.10 Supply chain | Yes | NewPipeExtractor pinned to a release tag from JitPack restricted by `exclusiveContent`, Rhino pinned, checksums in `verification-metadata.xml` (AC-35). |
| 3.11 R8/debuggable | Yes | Consumer R8 rules shipped; release builds verified in `prePr` (AC-36). |
| 3.12 DIAL/cast | No | — |

## 6. Dependencies and impact on other modules

New catalog entries (final versions recorded in the implementation PR): NewPipeExtractor
`com.github.TeamNewPipe:NewPipeExtractor` **v0.27.1** (latest release, 2026-11-10; transitively nanojson from
JitPack, jsoup, protobuf-javalite, jsr305, Rhino **1.8.1** — pinned to what NewPipe uses), Android
`desugar_jdk_libs_nio`. Ktor, kotlinx-serialization, coroutines, Turbine come from `core-modules`.

Requires `core-modules` to be implemented (`AppResult`/`AppError`, `Log`/`Redactor`, `core:model` IDs, `core:network`
`createHttpClient`/`MockEngine` factory, `core:security` `Secret`, `jvmCommon` source set, `core:testing`).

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
core:common, core:model, core:security (api) ← data:youtube-api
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
- `player-*`: consume `StreamInfo` (separate video/audio, codec, HDR, audio tracks, byte ranges, `expiresAt` for
  re-fetching streams).
- A future InnerTube-based source can implement `YouTubeSource` and reuse `YouTubeSourceContract`.

## 7. Open questions (with proposed answers)

1. **Where does `PoTokenProvider` live?** Plan §2 puts it in `data/potoken` `commonMain`.
   *Proposal:* in `:data:youtube-api` (§3.3) — `youtube-newpipe` needs the type and should not depend on the
   WebView/JCEF module; `potoken` only implements it. The implementation PR updates the plan §2 module descriptions accordingly.
2. **`core:model`/`core:common` additions (§3.1).** *Proposal:* accept the additive, defaulted fields and the two
   new `AppError` variants, implemented in this task's implementation PR together with the `core-modules.md` update.
   If `core-modules` implementation has not merged yet, the core-modules implementer may include them directly.
3. **Downloader host allow-list.** Fail-closed on unknown hosts could break when NewPipe starts using a new Google
   host. *Proposal:* keep the allow-list (§3.4); a rejection logs the host at `warn` so the nightly/manual smoke test
   reveals it, and the list is updated by release.
4. **OTF / post-live streams and muxed streams.** *Proposal:* MVP exposes only progressive video-only + audio streams
   and YouTube's HLS/DASH URLs; OTF/DVR (need NewPipe's `YoutubeOtfDashManifestCreator`/`YoutubePostLiveStreamDvr…`)
   are deferred to `player-media3`, which can request an additive `StreamInfo` field later. Muxed (itag 18) is not
   exposed.
5. **JitPack as a repository.** NewPipeExtractor releases are published only on JitPack (Maven Central has snapshots
   only). *Proposal:* use JitPack restricted with `exclusiveContent` to TeamNewPipe groups + dependency verification
   checksums; building NewPipe from source (git submodule/included build) is the fallback if JitPack becomes
   unreliable.
6. **`rhino-engine` (javax.script provider).** NewPipe declares it but extraction only uses Rhino core.
   *Proposal:* exclude `org.mozilla:rhino-engine` if AC-8/AC-30 still pass, to remove an extra script entry point.
7. **PoToken timeout and rejection feedback.** *Proposal:* `poTokenTimeout = 25 s` (first BotGuard run on slow TV
   boxes); no `onTokenRejected` callback in MVP — `potoken` handles TTL/refresh. Can be added additively later.
8. **Trending categories.** YouTube removed the general Trending page; NewPipe's deprecated `Trending` kiosk is not
   exposed. *Proposal:* `TrendingCategory` covers the five remaining kiosks; `features-public` home uses `Live` and
   `Music` by default.
9. **Redaction of googlevideo `ip`/`n` parameters.** *Proposal:* not needed in `Redactor` because this module never
   logs stream URLs (AC-33) and models omit URLs from `toString` (AC-4); add `ip` to `Redactor` if another module
   starts logging such URLs.
10. **Fixture size.** Player JS is ~2–3 MB. *Proposal:* gzip fixtures, share one player-JS fixture across scenarios,
    budget ≤ 15 MB in the repo; re-record with `recordFixtures` when YouTube changes break the live smoke test.
