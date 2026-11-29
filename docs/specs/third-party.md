# Spec: third-party

Task `third-party` from [`telvy-plan.md`](../../telvy-plan.md) §7: SponsorBlock, Return YouTube Dislike (RYD) and
DeArrow. Depends on `features-public` ([spec](features-public.md)), and through it on `player-api`
([spec](player-api.md)) and `core-modules` ([spec](core-modules.md)). The settings screen that renders the keys in
§3.7 is specified in parallel by `settings-feature`.
Status: **accepted** (decisions in §7; the user accepted every proposal). The implementation PR must
reference the acceptance-criteria IDs (`AC-n`) below in test names or KDoc and in its description.

## 1. Goal

Add three optional community services, each private by default as far as its API allows, each with its own on/off
switch, and none of them ever able to receive Google credentials or cookies (plan §3 items 3 and 9):

| Module | Purpose |
|---|---|
| `:data:thirdparty-api` (new, commonMain only) | Contracts used by features, the app and settings: `SponsorBlockSegments`, `SponsorBlockCategories`, `DislikeSource`, `BrandingSource`, their models, and `VideoIdHash` (the 4-character SHA-256 prefix) |
| `:data:sponsorblock` | SponsorBlock segments looked up by hash prefix, category actions (skip / ask / show / off) stored in the existing `sponsorblock_category` table, in-memory cache, and the opt-in "viewed" ping |
| `:data:ryd` | Return YouTube Dislike vote counts (`/votes`), in-memory cache |
| `:data:dearrow` | DeArrow community titles and thumbnails looked up by hash prefix, in-memory cache, and the thumbnail URL builder |
| `:data:thirdparty-testing` (new, test-only) | Fakes and recorded JSON fixtures for the three services |

Integration:

- **Player.** `:app:shared` binds `SegmentSkipSource` (features-public §3.7.1) to SponsorBlock instead of
  `SegmentSkipSource.None`. The player-ui code from features-public PR-C stays unchanged except for the small
  skip-report hook (§3.6.1).
- **Video details.** `:feature:video` shows the RYD dislike count next to the like count.
- **Titles and thumbnails.** One `CompositionLocal` hook in `:core:ui` lets `VideoCard`, the video details header
  and the player overlay show the DeArrow title and, if the user opts in, the DeArrow thumbnail.
- **Settings.** Five `AppSettings` keys (§3.7) and the `SponsorBlockCategories` repository for the per-category
  actions. `settings-feature` renders them.

Each of the three clients is a separate `core:network` `HttpClient`: HTTPS-only, no `GoogleAuth` plugin, no cookie
storage, and pinned to its service's host.

## 2. Out of scope

- Submitting anything: SponsorBlock segments, votes and category votes, DeArrow titles and thumbnails, RYD votes.
  These need a local user ID, and the services forbid automated submissions. The only write is the opt-in
  SponsorBlock "viewed" ping (§3.3.3).
- SponsorBlock action types other than `skip`: `mute`, `full` (whole-video labels), `poi` (highlight) and `chapter`.
  Categories other than the 8 in `SegmentCategory` (`poi_highlight`, `exclusive_access`, `chapter`) are not requested.
- Custom or self-hosted server URLs and API mirrors. The hosts are fixed constants (§7 decision 7).
- A persistent on-disk cache of responses (§7 decision 4). Caches are in memory only.
- DeArrow title auto-formatting (title case, capitalisation styles). Titles are shown as returned, without the `>`
  markers.
- Rendering DeArrow thumbnails locally from the video stream (the extension's fallback). An unavailable thumbnail
  falls back to the YouTube thumbnail.
- Dislikes on cards, in search results or in the player overlay. They appear on the video details screen only.
- Replacing `MediaMetadata.title` (MediaSession, PiP) with the DeArrow title.
- SegmentSkipper behaviour (merging, min length, suppression after user seeks). It is fixed by player-api §3.7.
- The settings screen, its layout and its strings. These belong to `settings-feature`; this spec fixes only the keys,
  defaults, repository API and the attribution/disclosure text IDs (§3.7) it must show.
- Signed-in like/dislike actions (`innertube`). RYD is read-only.

## 3. Public interfaces

Signatures are normative for names and semantics. Minor shape changes (extra default parameters, helpers) are
allowed if this spec is updated in the same PR. All new modules use `telvy.kmp.library` and `explicitApi()`. Code
lives in `commonMain` unless noted.

### 3.1 `:data:thirdparty-api` (package `tv.telvy.data.thirdparty.api`)

```kotlin
public enum class ThirdPartyService { SponsorBlock, ReturnYouTubeDislike, DeArrow }

/** The privacy primitive shared by SponsorBlock and DeArrow (plan §3 item 9). */
public object VideoIdHash {
    public const val PREFIX_LENGTH: Int = 4
    /** Lower-case hex SHA-256 of the UTF-8 bytes of [id].value (Crypto.sha256), first [PREFIX_LENGTH] characters. */
    public fun prefix(id: VideoId): String
}

// ---- SponsorBlock -------------------------------------------------------------------------------------------------

/** Implements the player-api hook: segments of one video for the categories whose action is not Off. */
public interface SponsorBlockSegments : SegmentProvider {
    /**
     * Returns [] without a network request when SponsorBlock is disabled or every category is Off. Throws on network
     * or parse errors (SegmentProvider contract: the skipper treats a failure as "no segments").
     */
    override suspend fun segments(videoId: VideoId): List<Segment>
    /**
     * Called by the player when [segment] (possibly a merged skip target) was skipped automatically or by the user.
     * Sends the "viewed" ping only if SponsorBlockSendViews is on (§3.3.3). It never throws and never suspends the
     * caller (fire-and-forget on the service scope).
     */
    public fun reportSkipped(videoId: VideoId, segment: Segment)
    public companion object { public val None: SponsorBlockSegments }
}

/** Per-category actions (core:database sponsorblock_category). Read by the player and by settings-feature. */
public interface SponsorBlockCategories {
    /** Every SegmentCategory has an entry: the stored action, or the §3.3.2 default when no row exists. */
    public val actions: StateFlow<Map<SegmentCategory, SegmentAction>>
    public suspend fun setAction(category: SegmentCategory, action: SegmentAction)
    /** Deletes all rows, so every category is back to its default. */
    public suspend fun resetToDefaults()
    public companion object {
        public val Defaults: Map<SegmentCategory, SegmentAction>   // §3.3.2
    }
}

// ---- Return YouTube Dislike ---------------------------------------------------------------------------------------

/** RYD estimates. Counts are ≥ 0; [dislikes] is an estimate, not YouTube's data (the UI says so, §3.6.2). */
public data class VideoVotes(val videoId: VideoId, val likes: Long?, val dislikes: Long)

public interface DislikeSource {
    /** null when RYD is disabled, the video is unknown to RYD, or the request fails. Never throws (except cancellation). */
    public suspend fun votes(videoId: VideoId): VideoVotes?
    public companion object { public val None: DislikeSource }   // always null
}

// ---- DeArrow ------------------------------------------------------------------------------------------------------

public sealed interface BrandingThumbnail {
    /** The community picked the original YouTube thumbnail: show it unchanged. */
    public data object Original : BrandingThumbnail
    /** A frame at [timestamp] of the video, rendered by the DeArrow thumbnail service (§3.5.2). */
    public data class Frame(val timestamp: Duration) : BrandingThumbnail
}

/** Trusted community branding for one video; a null field means "keep the YouTube value". */
public data class VideoBrandingData(val videoId: VideoId, val title: String?, val thumbnail: BrandingThumbnail?)

public interface BrandingSource {
    /** null when DeArrow is disabled, the video has no trusted branding, or the request fails. Never throws. */
    public suspend fun branding(videoId: VideoId): VideoBrandingData?
    /** https URL of the rendered frame, or null when thumbnails are disabled (DeArrowThumbnailsEnabled = false). */
    public fun thumbnailUrl(videoId: VideoId, frame: BrandingThumbnail.Frame): String?
    public companion object { public val None: BrandingSource }
}
```

`:data:thirdparty-api` depends on `:core:model`, `:core:common`, `:core:security` (`Crypto.sha256`, in commonMain)
and `:player:api` (`SegmentProvider`, `SegmentAction`). It has no Ktor, serialization or database dependency, so
`:feature:*` may depend on it (it matches `:data:*-api`, features-public AC-1).

### 3.2 Shared HTTP rules (normative for the three implementations)

```kotlin
// In each implementation module (internal); the hosts are constants, not configuration.
internal const val SPONSORBLOCK_HOST = "sponsor.ajay.app"
internal const val DEARROW_HOST = "sponsor.ajay.app"          // same server, separate client (§7 decision 6)
internal const val DEARROW_THUMB_HOST = "dearrow-thumb.ajay.app"
internal const val RYD_HOST = "returnyoutubedislikeapi.com"
```

1. **Client.** Each service gets its own `HttpClient` from `createHttpClient(config)` (core-modules §3.3), so it has
   `HttpsOnly`, TLS 1.2+, the system trust store and the core retry policy. Each implementation module builds it in its
   public factory (`createSponsorBlockHttpClient`, `createRydHttpClient`, `createDeArrowHttpClient`, below), because
   `ThirdPartyHostPin` is internal to the module. Nothing else adds
   headers. `GoogleAuth` (auth spec) is never installed, and the Ktor `HttpCookies` plugin is never installed, so
   `Set-Cookie` from RYD/Cloudflare is ignored. The only identifying header is the shared `User-Agent: Telvy/<version>`.
2. **Host pinning.** Each client installs `ThirdPartyHostPin(host)`, an internal Ktor plugin in each module (≈20
   lines, duplicated on purpose so the modules stay independent). It fails any request whose host is not exactly
   the pinned host, including every redirect hop, with `ThirdPartyHostException` before the engine sees it.
3. **Timeouts and limits.** `requestTimeout` = 10 s. The core retry policy's exponential backoff ignores a 5xx
   `Retry-After` on these clients (a `503` with `Retry-After: 86400` must not stall a call or hold a DeArrow slot). Response bodies are read with a byte cap: SponsorBlock 2 MiB,
   DeArrow 2 MiB, RYD 16 KiB. A larger body is a failure. JSON is decoded with `ignoreUnknownKeys = true`.
4. **Rate limiting.** HTTP 429 suspends that service for 60 s, or for `Retry-After` seconds if present (capped at
   10 min). While suspended, calls return "no data" without a request. 429 is never retried.
5. **Disabled means silent.** If the service's toggle is off, no client is created and no request is made. Clients
   are created lazily on the first request, on `DispatcherProvider.io`, as `LazyYouTubeSource` does (app-shells
   AC-11). Turning a service off clears its cache.
6. **Logs.** Failures are logged at `Warn` with the service and the error type only: no video ID, no hash prefix, no
   segment UUID, no title, no URL. Plan §3 item 8 does not cover video IDs; this rule protects viewing history. The
   client factories force `HttpLogLevel.None` whatever the app's `NetworkConfig` says, so a debug build with header
   logging never logs RYD or DeArrow URLs (they contain the full video ID) or prefix URLs.
7. **Concurrency.** Concurrent calls for the same cache key share one request (single-flight). DeArrow allows at
   most 4 requests in flight, because a card grid triggers many lookups. The limit counts requests: callers that join
   an in-flight request of the same key wait for it without taking a slot.

```kotlin
// One public factory per implementation module (tv.telvy.data.sponsorblock / .ryd / .dearrow). Each returns
// createHttpClient(config.copy(requestTimeout = 10.seconds, logLevel = HttpLogLevel.None)) { install(ThirdPartyHostPin);
// install(HttpRequestRetry) { exponentialDelay(respectRetryAfterHeader = false) } } with its service's host. [engine] is for tests (MockEngine); null = the production OkHttp engine.
public fun createSponsorBlockHttpClient(config: NetworkConfig, engine: HttpClientEngine? = null): HttpClient
public fun createRydHttpClient(config: NetworkConfig, engine: HttpClientEngine? = null): HttpClient
public fun createDeArrowHttpClient(config: NetworkConfig, engine: HttpClientEngine? = null): HttpClient
```

### 3.3 `:data:sponsorblock` (package `tv.telvy.data.sponsorblock`)

```kotlin
public class SponsorBlockService(
    httpClient: () -> HttpClient,                          // lazy, SponsorBlock-qualified (§3.8)
    settings: Settings,
    categories: SponsorBlockCategories,
    dispatchers: DispatcherProvider,
    clock: Clock,
    scope: CoroutineScope,                                 // app scope for the viewed ping
) : SponsorBlockSegments

public class DatabaseSponsorBlockCategories(
    database: TelvyDatabase, dispatchers: DispatcherProvider, scope: CoroutineScope,
) : SponsorBlockCategories
```

#### 3.3.1 Lookup

`GET https://sponsor.ajay.app/api/skipSegments/{prefix}?categories=[…]&actionTypes=["skip"]`

- `prefix = VideoIdHash.prefix(videoId)`. The full video ID and the full hash never appear in the URL, the headers
  or a body (AC-5).
- `categories` is a JSON array of the API names of the categories whose action is not `Off`, sorted. Mapping:
  `Sponsor`→`sponsor`, `SelfPromo`→`selfpromo`, `Interaction`→`interaction`, `Intro`→`intro`, `Outro`→`outro`,
  `Preview`→`preview`, `MusicOfftopic`→`music_offtopic`, `Filler`→`filler`. The query is URL-encoded by Ktor.
- No `trimUUIDs`, `requiredSegments` or `service` parameters (the defaults apply).
- `404` means that no video in the bucket has segments: the result is `[]` and it is cached like a 200.
- From the response array the service picks **only** the entry whose `videoID` equals `videoId.value`. Every other
  entry is discarded (it is another video in the same bucket).
- Each segment is kept only if `actionType == "skip"`, `category` maps to a `SegmentCategory`, both bounds are finite
  and `0 ≤ start < end`. Seconds become `Duration`s. UUIDs are kept internally for the ping and are not part of
  `Segment`. Merging and the minimum length are the skipper's job (player-api §3.7).
- **Cache**: key `(prefix, sorted categories)`, the parsed bucket (all videos) for 1 h, LRU of 64 buckets, in memory.
  Errors are not cached. A category change creates a new key; old entries age out.

#### 3.3.2 Category actions

Stored in `sponsorblock_category(category, action)` (core-modules §3.6). `category` holds the API name above;
`action` is `skip|ask|show|off` = `SegmentAction` lower-cased. Rows with an unknown category or action are ignored.
A missing row means the default:

| Category | Default | Category | Default |
|---|---|---|---|
| Sponsor | Skip | Outro | Show |
| SelfPromo | Ask | Preview | Show |
| Interaction | Ask | MusicOfftopic | Off |
| Intro | Show | Filler | Off |

(§7 decision 2.) `Show` only draws timeline markers, so it still requests that category.

#### 3.3.3 "Viewed" ping (opt-in)

`POST https://sponsor.ajay.app/api/viewedVideoSponsorTime?UUID={uuid}`, no body. It is sent only when
`SponsorBlockEnabled` **and** `SponsorBlockSendViews` are both true at the moment of the skip. For a reported
(possibly merged) segment, it pings each fetched UUID of that video whose segment lies within
`[segment.start − 0.5 s, segment.end + 0.5 s]` and whose category's action is `Skip` or `Ask`. Each UUID is pinged at
most once per `segments()` call (so once per playback of a video). There is no retry, failures are only logged, and
the request carries no video ID or hash. The settings description must say that the ping tells SponsorBlock which
segment was watched (§3.7).

### 3.4 `:data:ryd` (package `tv.telvy.data.ryd`)

```kotlin
public class RydService(
    httpClient: () -> HttpClient, settings: Settings, dispatchers: DispatcherProvider, clock: Clock,
    scope: CoroutineScope,                                 // app scope: observes ReturnDislikeEnabled (cache clearing)
) : DislikeSource
```

- `GET https://returnyoutubedislikeapi.com/votes?videoId={id}`. **RYD has no hash-prefix endpoint**, so this is the
  only third-party request that carries the full video ID. Because of that, RYD is off by default (§3.7, §7 decision 1), it
  is only called from the video details screen (one request per opened video, never for cards), and the settings
  description must say that the video ID is sent.
- The response must have `id == videoId.value` and `dislikes ≥ 0`; `likes` < 0 or missing → `null`. Otherwise
  `votes()` returns `null`. Response fields other than `id`, `likes`, `dislikes` are ignored. `deleted == true` → `null`.
- `404`/`400` → `null` (cached). Other failures → `null` (not cached).
- **Cache**: by `VideoId`, 10 min TTL (the API itself sends `max-age=180`), LRU 64, in memory.

### 3.5 `:data:dearrow` (package `tv.telvy.data.dearrow`)

```kotlin
public class DeArrowService(
    httpClient: () -> HttpClient, settings: Settings, dispatchers: DispatcherProvider, clock: Clock,
    scope: CoroutineScope,                                 // app scope: observes the two DeArrow toggles
) : BrandingSource
```

`scope` was added during implementation: §3.2 rule 5 clears the cache when the service is turned off, which needs
an observer (the UI adapter does not call a disabled source), and `thumbnailUrl()` is not `suspend`, so it reads the
toggles from a `StateFlow` (fail-closed: `null` until the settings are loaded).

#### 3.5.1 Branding lookup

`GET https://sponsor.ajay.app/api/branding/{prefix}` with `prefix = VideoIdHash.prefix(videoId)` and no other
parameters (no `returnUserID`, no `fetchAll`).

- The response is a map from `videoID` to branding. Only the entry whose key equals `videoId.value` is used.
- **Title**: the first element of `titles` is used only if `locked == true || votes >= 0` (API rule for "trusted")
  **and** `original == false`. Otherwise the title is `null` (keep YouTube's). The title is cleaned: control characters (Unicode `Cc`, bidi overrides U+202A–U+202E and U+2066–U+2069) removed
  first (so they cannot hide a marker), then `>` markers removed, whitespace collapsed, trimmed, and truncated to 200
  characters. A blank result → `null`.
- **Thumbnail**: the first element of `thumbnails` with the same trust rule. `original == true` → `Original`;
  otherwise a finite `timestamp ≥ 0` → `Frame(timestamp)`; anything else → `null`.
- If both are `null`, `branding()` returns `null`.
- `404` → no branding (cached). **Cache**: by prefix, the parsed bucket for 1 h, LRU 256, in memory.

#### 3.5.2 Thumbnails (opt-in, full video ID)

The DeArrow thumbnail service renders a frame for `(videoID, time)` and has **no hash-prefix endpoint**. So
`thumbnailUrl()` returns `null` unless `DeArrowEnabled` and `DeArrowThumbnailsEnabled` are both true (§7 decision 3). When
enabled it returns
`https://dearrow-thumb.ajay.app/api/v1/getThumbnail?videoID={id}&time={seconds}&redirectUrl={ytimg}`, where
`seconds` is formatted locale-independently with `.` as the separator (up to 3 decimals) and `redirectUrl` is
`https://i.ytimg.com/vi/{id}/hqdefault.jpg` (the API requires that prefix). On failure the service redirects (307)
there, and that hop passes the image policy because `i.ytimg.com` is allowed.

These images are fetched by the existing Coil loader on the plain `ImageHttpClient` (features-public §3.2.1), not by
the DeArrow client. That client has no auth plugin and no cookies either. The image policy is widened only by
`DeArrowThumbnailPolicy` (§3.6.3).

### 3.6 UI hooks (minimal; in modules owned by features-public)

#### 3.6.1 Player (`:feature:player-ui`, `:app:shared`)

Additive change to the features-public interface:

```kotlin
public interface SegmentSkipSource {
    public val provider: SegmentProvider
    public val actions: StateFlow<Map<SegmentCategory, SegmentAction>>
    /** New: called by PlayerViewModel on SegmentEvent.Skipped and after skipSegment(). Default no-op. */
    public fun onSkipped(videoId: VideoId, segment: Segment) {}
    public companion object { public val None: SegmentSkipSource }
}
```

`:app:shared` binds `SponsorBlockSegmentSkipSource(segments: SponsorBlockSegments, categories, settings, appScope)`
(internal to `:app:shared`): `provider = segments`, and `actions = combine(SponsorBlockEnabled, categories.actions)`,
which is all `Off` while disabled. `onSkipped` delegates to `segments.reportSkipped`. Toggling SponsorBlock off during
playback sets every action to `Off`, so the skipper stops acting on the next position update (player-api AC-34).

#### 3.6.2 Dislikes (`:feature:video`)

- `VideoViewModel(videoId, source, dislikes: DislikeSource = DislikeSource.None)`.
  `VideoUiState.Content` gains `val votes: VideoVotes?`, which is null until loaded and stays null on failure.
- The request starts concurrently with `videoDetails`/`related`, but its result never delays or fails the screen.
- The counts row shows the YouTube like count (`VideoDetails.likeCount`, as today) and, when `votes != null`,
  `CountFormatter.compact(dislikes)` with a dislike label. The content description says that this is an estimate
  from Return YouTube Dislike (string `video_dislikes_estimate`, en + ru). The visible like and dislike labels use
  the strings `video_likes` and `video_dislikes` (en + ru).

#### 3.6.3 Branding (`:core:ui`, consumed by `:feature:video` and `:feature:player-ui`)

```kotlin
package tv.telvy.core.ui

/** UI-level branding; null fields keep the YouTube value. */
public data class VideoBranding(val title: String?, val thumbnail: Thumbnail?)

public fun interface VideoBrandingProvider {
    /** Main-safe; returns quickly from cache. Never throws. */
    public suspend fun branding(videoId: VideoId): VideoBranding?
    public companion object { public val None: VideoBrandingProvider }
}
public val LocalVideoBranding: ProvidableCompositionLocal<VideoBrandingProvider>   // default None

/** Fail-closed: https, host exactly dearrow-thumb.ajay.app, default port, path exactly /api/v1/getThumbnail. */
public object DeArrowThumbnailPolicy : ImageUrlPolicy

// TelvyImage gains an additive parameter:
@Composable public fun TelvyImage(
    thumbnails: List<Thumbnail>, contentDescription: String?, modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop, shape: Shape = RectangleShape,
    fallback: List<Thumbnail> = emptyList(),    // new: shown if loading [thumbnails] fails (e.g. HTTP 204)
)
```

- `VideoCard`, the `VideoScreen` title and the player overlay title read `LocalVideoBranding.current` through
  `produceState(initial = null, key = videoId)`. They show `branding.title ?: video.title`, and
  `branding.thumbnail` (with `fallback = video.thumbnails`) or else `video.thumbnails`. The original title is shown
  until the branding arrives. The card's content description uses the displayed title.
- `:app:shared` provides `LocalVideoBranding` in `TelvyApp` with an adapter over `BrandingSource`: title → `title`;
  `Frame` → `Thumbnail(thumbnailUrl(id, frame), 1280, 720)` when the URL is non-null; `Original` or null → no
  thumbnail. When `DeArrowEnabled` is false the adapter returns `null` without calling the source.
- `createTelvyImageLoader` is given `policy = { YouTubeImagePolicy.isAllowed(it) || (thumbnailsOn.value &&
  DeArrowThumbnailPolicy.isAllowed(it)) }`, where `thumbnailsOn` is a `StateFlow` of `DeArrowEnabled &&
  DeArrowThumbnailsEnabled`. The policy is still checked on every redirect hop (features-public AC-4).
- `bestFor` (features-public §3.2.1) also keeps thumbnails that `DeArrowThumbnailPolicy` allows, so a branded
  thumbnail can be selected at all; whether it is fetched is still decided by the loader policy above.

### 3.7 Settings keys (`:core:settings` `AppSettings`) — contract for `settings-feature`

| Key | Name | Type, default | Meaning |
|---|---|---|---|
| `SponsorBlockEnabled` | `sponsorblock_enabled` | Boolean, **`true`** (existing) | Segment lookups by hash prefix |
| `SponsorBlockSendViews` (new) | `sponsorblock_send_views` | Boolean, **`false`** | Opt-in "viewed" ping (§3.3.3) |
| `ReturnDislikeEnabled` | `return_dislike_enabled` | Boolean, **`false`** (changed from `true`) | RYD; sends the full video ID |
| `DeArrowEnabled` | `dearrow_enabled` | Boolean, **`false`** (changed from `true`) | DeArrow titles (and thumbnail choice) by hash prefix |
| `DeArrowThumbnailsEnabled` (new) | `dearrow_thumbnails_enabled` | Boolean, **`false`** | Rendered frames from `dearrow-thumb.ajay.app`; sends the full video ID |

The defaults were decided in §7 decision 1 and are normative for `settings-feature`. Exact declarations in
`AppSettings`:

```kotlin
public val SponsorBlockEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("sponsorblock_enabled", true)
public val SponsorBlockSendViews: SettingKey.BooleanKey = SettingKey.BooleanKey("sponsorblock_send_views", false)
public val ReturnDislikeEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("return_dislike_enabled", false)
public val DeArrowEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("dearrow_enabled", false)
public val DeArrowThumbnailsEnabled: SettingKey.BooleanKey =
    SettingKey.BooleanKey("dearrow_thumbnails_enabled", false)
```

Parent toggles: `SponsorBlockSendViews` and the category actions depend on `SponsorBlockEnabled`, and
`DeArrowThumbnailsEnabled` depends on `DeArrowEnabled`. Sub-options are shown disabled while their parent is off, and
they keep their stored value. The services read both keys and act only when both are true.

Category actions are **not** settings keys. `settings-feature` reads and writes them through
`SponsorBlockCategories` (§3.1): it observes `actions`, calls `setAction`, and its "Reset" calls `resetToDefaults()`.
There are 8 categories (§3.3.2 table), and each can be set to `Skip`, `Ask`, `Show` or `Off`.

`settings-feature` must show these strings, which this task adds to `:core:resources` (en + ru):
`thirdparty_sponsorblock_desc`, `thirdparty_sponsorblock_views_desc`, `thirdparty_ryd_desc` (says that the video ID is
sent), `thirdparty_dearrow_desc`, `thirdparty_dearrow_thumbs_desc` (says that the video ID is sent),
`thirdparty_attribution_sponsorblock` ("Segment and branding data from SponsorBlock / DeArrow, sponsor.ajay.app, CC
BY-NC-SA 4.0"), `thirdparty_attribution_ryd` ("Dislike estimates from returnyoutubedislike.com"), and the category
names `sponsorblock_category_*` and action names `sponsorblock_action_*`. Attribution also goes into `NOTICE`.

### 3.8 Koin wiring (`:app:shared`, new `thirdPartyModule`)

```kotlin
public val SponsorBlockHttpClient: Qualifier = named("sponsorblock")
public val DeArrowHttpClient: Qualifier = named("dearrow")
public val RydHttpClient: Qualifier = named("ryd")
```

- Each qualified `single<HttpClient>` is the module's factory (§3.2), e.g. `createSponsorBlockHttpClient(get())`, with
  `onClose { close() }`. The services receive
  `{ koin.get(qualifier) }` lambdas, so the client exists only after the first enabled request (§3.2 rule 5).
- `single<SponsorBlockCategories> { DatabaseSponsorBlockCategories(...) }`, `single<SponsorBlockSegments>`,
  `single<DislikeSource>`, `single<BrandingSource>`, `single<SegmentSkipSource> { SponsorBlockSegmentSkipSource(...) }`
  replacing the `SegmentSkipSource.None` binding, and `VideoViewModel` receives `get<DislikeSource>()`.
- None of these clients is `GoogleApiHttpClient`, `OAuthHttpClient`, `YouTubeHttpClient` or `ImageHttpClient`.

### 3.9 `:data:thirdparty-testing` (package `tv.telvy.data.thirdparty.testing`)

```kotlin
public class FakeSponsorBlockSegments(segments: Map<VideoId, List<Segment>> = emptyMap()) : SponsorBlockSegments {
    public val calls: List<VideoId>; public val reported: List<Pair<VideoId, Segment>>
}
public class FakeSponsorBlockCategories(initial: Map<SegmentCategory, SegmentAction> = SponsorBlockCategories.Defaults)
    : SponsorBlockCategories
public class FakeDislikeSource(public var votes: Map<VideoId, VideoVotes> = emptyMap()) : DislikeSource {
    public val calls: List<VideoId>
}
public class FakeBrandingSource(public var branding: Map<VideoId, VideoBrandingData> = emptyMap(),
                                public var thumbnailsEnabled: Boolean = false) : BrandingSource

/** Recorded responses, stored once in this module's resources (jvmCommonMain) and shared by all three modules. */
public object ThirdPartyFixtures {
    public val videoId: VideoId                    // a video present in all three recordings
    public fun sponsorBlockBucket(): String        // /api/skipSegments/{prefix} 200 body (several videos)
    public fun deArrowBucket(): String             // /api/branding/{prefix} 200 body (several videos)
    public fun rydVotes(): String                  // /votes 200 body
}
/**
 * MockEngine wrapper that records every request (URL, headers, body) for the privacy assertions (AC-5, AC-7).
 * [dispatcher] (e.g. a test dispatcher) runs the engine, so `runTest` controls requests, delays and timeouts.
 */
public class RecordingEngine(handler: MockRequestHandler, dispatcher: CoroutineDispatcher? = null) {
    public val engine: MockEngine
    public val requests: List<HttpRequestData>
}
```

Fixture tests run in `jvmCommonTest` with `MockEngine`. Each implementation module registers `recordFixtures` and
`liveSmokeTest` Gradle tasks like `:data:youtube-newpipe`. They talk to the real services and are **not** part of
`check`/`prePr`. Recorded files are stored without response headers (no `Set-Cookie`, no Cloudflare IDs).
Hand-written edge-case fixtures (untrusted first title, `>` markers, bidi characters, non-finite segment bounds,
unknown categories, `deleted: true`) are kept next to the recorded ones and named `*.synthetic.json`. Oversize bodies
are generated by the tests instead of being stored.

## 4. Acceptance criteria

Each AC maps to at least one test named or annotated with its ID. Unless noted, tests are in `commonTest` (or
`jvmCommonTest` for fixtures) and use `MockEngine`, `FakeClock`, an in-memory `Settings` and `TestDispatcherProvider`.

**Hash prefix and privacy**
- AC-1 `VideoIdHash.prefix(VideoId("dQw4w9WgXcQ")) == "5f6b"` and `prefix(VideoId("jNQXAC9IVRw")) == "6745"` (from
  SHA-256 `5f6b0b4e…` / `67454704…`); the result is always 4 lower-case hex characters.
- AC-2 SponsorBlock lookup for `ThirdPartyFixtures.videoId` requests exactly
  `https://sponsor.ajay.app/api/skipSegments/{prefix}` with the sorted `categories` array and `actionTypes=["skip"]`,
  and nothing else.
- AC-3 DeArrow lookup requests exactly `https://sponsor.ajay.app/api/branding/{prefix}` with no query parameters.
- AC-4 The "viewed" ping requests `POST /api/viewedVideoSponsorTime?UUID=…` with no body and no video ID.
- AC-5 **Privacy test** (`:app:shared` `desktopTest`, where all three modules meet; one parameterised test over 50 valid IDs generated from a fixed seed, including ones with `-` and `_`, and the
  fixture ID): across all SponsorBlock lookups, DeArrow lookups and "viewed" pings, no recorded request URL (raw and
  percent-decoded), header value or body contains the video ID, the full 64-character hash, or any hash prefix
  longer than 4 characters. The same test asserts that RYD requests and DeArrow thumbnail URLs are the only
  places that contain the ID, and that they are produced only when their toggles are on.
- AC-6 With every toggle off (`SponsorBlockEnabled`, `ReturnDislikeEnabled`, `DeArrowEnabled` false), calling
  `segments`, `reportSkipped`, `votes`, `branding` and `thumbnailUrl` makes zero requests, and the client factory
  lambdas are never invoked.

**Client isolation (plan §3 item 3)**
- AC-7 (`:app:shared` `desktopTest`) The three qualified clients have no `GoogleAuth` plugin and no `HttpCookies`
  plugin (`client.pluginOrNull(...) == null`), and each is a different instance from `GoogleApiHttpClient`,
  `OAuthHttpClient`, `YouTubeHttpClient` and `ImageHttpClient`. With a signed-in fake account, a request through each
  client carries no `Authorization`, `Cookie` or `X-Goog-*` header.
- AC-8 A response with `Set-Cookie` followed by a second request on the same client: the second request has no
  `Cookie` header.
- AC-9 `ThirdPartyHostPin` rejects a request to any other host (including `sponsor.ajay.app.evil.com`,
  `evil.com/sponsor.ajay.app` and an `http://` URL) and a redirect from the pinned host to another host. The other
  host never reaches the engine.

**SponsorBlock**
- AC-10 (fixture) From the recorded bucket, `segments(videoId)` returns only the target video's segments, as
  `Segment`s with the mapped categories and bounds in seconds; the other videos' segments are not returned.
- AC-11 Segments with `actionType != "skip"`, an unknown category, `start >= end`, a negative start or a
  non-finite bound are dropped; `404` gives `[]`; a 5xx, a timeout, malformed JSON or a body above 2 MiB makes
  `segments` throw. With `SegmentSkipper` this means no segments and no crash (player-api AC-29).
- AC-12 Only categories whose action is not `Off` are requested. If all are `Off`, no request is made and the result
  is `[]`.
- AC-13 Cache: a second call within 1 h for the same video, or for another video with the same prefix and the same
  categories, makes no request. After 1 h (`FakeClock`), or with a different category set, it requests again. Errors
  are not cached. Two concurrent calls share one request. Disabling SponsorBlock clears the cache.
- AC-14 429 with `Retry-After: 30`: calls within 30 s make no request and give `[]`; after 30 s a request is made.
- AC-15 `DatabaseSponsorBlockCategories` (in-memory SQLite, `desktopTest`): with an empty table `actions` equals
  §3.3.2 `Defaults` and covers all 8 categories. `setAction` persists the API name and lower-case action and updates
  `actions`. Unknown rows are ignored. `resetToDefaults` deletes all rows.
- AC-16 "Viewed" ping: with `SponsorBlockSendViews = false` (the default) `reportSkipped` sends nothing. With it
  true, a merged skip covering two fetched segments pings both UUIDs once. Reporting the same segment again in the
  same playback sends nothing new, and a failed ping is not retried and does not throw.

**RYD**
- AC-17 (fixture) `votes(videoId)` returns the recorded `likes`/`dislikes` and sends
  `GET https://returnyoutubedislikeapi.com/votes?videoId={id}` only.
- AC-18 An `id` mismatch, negative or missing `dislikes`, `deleted: true`, 400/404, 5xx, malformed JSON or a body
  above 16 KiB give `null` without throwing. Results are cached for 10 min and 404 is cached, but errors are not.

**DeArrow**
- AC-19 (fixture) From the recorded bucket, `branding(videoId)` returns only the target video's data.
- AC-20 Title rules: an untrusted first title (`votes < 0`, not locked) → `null` title, even when a later title is
  trusted. An `original: true` first title → `null`. `>` markers, bidi overrides and control characters are removed,
  whitespace is collapsed, and a 300-character title is cut to 200.
- AC-21 Thumbnail rules: `original: true` → `Original`; a trusted timestamp → `Frame`; a negative/NaN/missing
  timestamp or an untrusted first entry → `null`. Both null → `branding()` returns `null`.
- AC-22 `thumbnailUrl` returns `null` unless `DeArrowEnabled` and `DeArrowThumbnailsEnabled` are both true. Otherwise
  it returns the §3.5.2 URL with the time formatted with `.` under a `ru` default locale (`12.5`, not `12,5`) and a
  `redirectUrl` on `i.ytimg.com`.
- AC-23 Cache by prefix for 1 h, single-flight, at most 4 concurrent requests (20 simultaneous calls for different
  prefixes never have more than 4 in the engine at once), 404 cached, errors not cached. Callers waiting for an
  in-flight request of the same prefix do not count against the limit and make no request of their own.

**Integration and UI** (UI tests in `desktopTest` with `runComposeUiTest`, as in features-public §4.0)
- AC-24 `SponsorBlockSegmentSkipSource`: `actions` equals `categories.actions` while enabled and all `Off` while
  disabled, and it follows toggles without re-creating the player. With `FakePlayerController` and
  `FakeSponsorBlockSegments`, a `Skip` segment is skipped and `onSkipped` reaches `reportSkipped` once. `skipSegment()`
  after a `Prompt` also reports it.
- AC-25 `:app:shared` binds `SegmentSkipSource` to SponsorBlock (no longer `None`), and Koin `verify()` passes for the
  Desktop and Android graphs including `thirdPartyModule`.
- AC-26 (UI) Video screen: with `FakeDislikeSource` returning 1 234 dislikes the counts row shows "1.2K" with the
  localized estimate content description. With `null` the dislike item is absent. A slow or failing source never
  delays or replaces the details content. `DislikeSource` is not called for cards (Home/Search/related).
- AC-27 (UI) Branding: with `LocalVideoBranding` returning a title, `VideoCard`, the `VideoScreen` header and the
  player overlay show it, and the card's content description uses it. With `None` they show the YouTube title. With
  a `Frame` thumbnail whose request fails (MockEngine 204) the card shows the YouTube thumbnail (`fallback`).
- AC-28 Image policy: a `dearrow-thumb.ajay.app/api/v1/getThumbnail` URL is rejected while thumbnails are off and
  allowed when on. Other paths/hosts on that domain are always rejected. A 307 to `i.ytimg.com` is followed and a
  307 to any other host is not requested.
- AC-29 With `RecordingLogSink` at `Verbose` and a `NetworkConfig` that asks for `HttpLogLevel.Headers` (as innertube
  AC-30), the success, error, rate-limit and ping paths of each data module log no video ID, hash prefix, segment
  UUID, DeArrow title or service URL, and no `HTTP` entry at all (the factories force `HttpLogLevel.None`).

**Settings and resources**
- AC-30 `AppSettings` has the §3.7 names and defaults (`sponsorblock_enabled = true`,
  `sponsorblock_send_views = false`, `return_dislike_enabled = false`, `dearrow_enabled = false`,
  `dearrow_thumbnails_enabled = false`), and every name passes the `SettingKey` secret-name guard.
- AC-31 Every new string exists in `values` and `values-ru` (designsystem AC-17 parity test). `NOTICE` contains the
  SponsorBlock/DeArrow (CC BY-NC-SA 4.0) and RYD attributions.

**Module boundaries and build**
- AC-32 `:data:thirdparty-api` has only `commonMain` code and no Ktor, serialization or SQLDelight dependency. The
  `:feature:*` dependency check (features-public AC-1) passes with `:feature:video` depending on it, and its test
  allow-list accepts `:data:thirdparty-testing`.
- AC-33 `./gradlew prePr` passes, including the Android release R8 builds (kotlinx.serialization DTOs kept) and
  dependency verification for every new artifact. `recordFixtures`/`liveSmokeTest` are not dependencies of `check`.

## 5. Plan §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | All three clients come from `createHttpClient` (HTTPS-only, TLS 1.2+, system trust, no custom TrustManager). Host pinning per client, including redirects (AC-9). DeArrow thumbnails go through the existing HTTPS-only image client with a fail-closed exact-host policy (AC-28). |
| 3.2 Tokens | No | No credentials. The services' user IDs are not used, because submissions are out of scope. |
| 3.3 Auth-header isolation | Yes | Separate qualified clients without `GoogleAuth` and without cookie storage; tests with a signed-in account show no `Authorization`/`Cookie` (AC-7, AC-8). |
| 3.4 Backups | Yes | Only category actions are persisted, in the existing non-secret `TelvyDatabase` (backups disabled by app-shells). Response caches are memory-only, so no viewing history is written to disk (§7 decision 4). |
| 3.5 Android components | No | No components, intents or permissions. |
| 3.6 Updates | No | — |
| 3.7 Remote JS / content | Yes | No WebView or JS. DeArrow titles are untrusted text: cleaned (control and bidi characters) and rendered as plain text (AC-20). Thumbnails use only Coil bitmap decoders. |
| 3.8 Logs | Yes | No video IDs, prefixes, UUIDs, titles or URLs in logs (AC-29). Errors are logged by type through `Redactor`. |
| 3.9 Privacy | Yes | SponsorBlock and DeArrow branding use only the 4-character SHA-256 prefix (AC-1…AC-5). Each service has its own toggle, and a disabled service sends nothing (AC-6). The two endpoints that need the full ID (RYD, DeArrow thumbnails) default to off, say so in settings, and are tested to be the only ones with the ID (AC-5). The "viewed" ping is opt-in (AC-16). |
| 3.10 Supply chain | Yes | No new third-party artifacts: Ktor, kotlinx.serialization, SQLDelight and Coil are already in the catalog. No `sponsorblock-kt`/`dearrow-kt` libraries (§7 decision 8). Verification metadata is updated if new variants resolve (AC-33). |
| 3.11 R8 / debuggable | Yes | Release builds with R8 in `prePr`. Serializable DTOs are kept (AC-33). |
| 3.12 DIAL / cast | No | — |

## 6. Dependencies

### 6.1 Upstream

| Needed | Status | Contract |
|---|---|---|
| `core-modules` | merged | `createHttpClient`, `Crypto.sha256` (commonMain), `Settings`/`AppSettings`, `TelvyDatabase.sponsorblock_categoryQueries`, `RecordingLogSink`, `FakeClock` |
| `player-api` | merged | `SegmentProvider`, `SegmentAction`, `SegmentSkipper`, `FakeSegmentProvider`, `FakePlayerController` |
| `features-public` PR-A, PR-B | merged | `:core:ui` (`VideoCard`, `TelvyImage`, `ImageUrlPolicy`, `createTelvyImageLoader`, `CountFormatter`), `ImageHttpClient`, `verifyFeatureDependencies` |
| `features-public` PR-C (video and player) | **not merged yet** | `:feature:video` (`VideoViewModel`, `VideoUiState`), `:feature:player-ui` (`SegmentSkipSource`, `PlayerViewModel`, overlay title). The implementation can land the three data modules first; the UI hooks (§3.6) and AC-24…AC-27 need PR-C on `main`. |
| `auth` / `innertube` | merged | `GoogleApiHttpClient`/`OAuthHttpClient` qualifiers and the `GoogleAuth` plugin, used only for the negative assertions in AC-7 |
| `settings-feature` | parallel | Renders §3.7 keys, `SponsorBlockCategories` and the §3.7 strings. It does not block this task: until it lands, the defaults apply. |

### 6.2 Changes to other modules (additive unless noted)

- `settings.gradle.kts`: include `:data:thirdparty-api`, `:data:sponsorblock`, `:data:ryd`, `:data:dearrow`,
  `:data:thirdparty-testing`.
- `:core:settings` `AppSettings`: add `SponsorBlockSendViews` and `DeArrowThumbnailsEnabled`. **Change** the
  defaults of `ReturnDislikeEnabled` and `DeArrowEnabled` to `false` (§7 decision 1). Update
  `core-modules.md` §3.5 and any default assertions in `DataStoreSettingsTest`. No migration is needed, because the
  app is unreleased and defaults only apply to unset keys.
- `:core:ui`: `VideoBranding`, `VideoBrandingProvider`, `LocalVideoBranding`, `DeArrowThumbnailPolicy`, the
  `TelvyImage(fallback)` parameter, and `VideoCard` reading the branding. Update `features-public.md` §3.2.
- `:feature:player-ui`: `SegmentSkipSource.onSkipped` (default no-op) and the two call sites in `PlayerViewModel`;
  the overlay title reads `LocalVideoBranding`. Update `features-public.md` §3.7.1.
- `:feature:video`: `DislikeSource` parameter, `VideoUiState.Content.votes`, the dislike item and the branded title.
  Update `features-public.md` §3.6.
- `build-logic` `verifyFeatureDependencies`: add `:data:thirdparty-testing` to the test allow-list (features-public
  AC-1).
- `:core:resources`: the §3.7 strings, `video_dislikes_estimate`, `video_likes` and `video_dislikes` (en + ru). `NOTICE`: attributions.
- `:app:shared`: `thirdPartyModule`, `SponsorBlockSegmentSkipSource`, `LocalVideoBranding` provider in `TelvyApp`,
  the widened image policy, and `VideoViewModel` wiring.
- No database schema change: `sponsorblock_category` already exists with the needed `CHECK`.

Module graph (main code):

```
data:thirdparty-api → core:model, core:common, core:security, player:api
data:sponsorblock   → data:thirdparty-api, core:network, core:database, core:settings, core:common
data:ryd            → data:thirdparty-api, core:network, core:settings, core:common
data:dearrow        → data:thirdparty-api, core:network, core:settings, core:common
data:thirdparty-testing → data:thirdparty-api, core:testing, ktor-client-mock      (test source sets only)
feature:video, feature:player-ui → data:thirdparty-api (video only), core:ui
app:shared → data:sponsorblock, data:ryd, data:dearrow
```

## 7. Resolved decisions

The user accepted every proposal below as written (decision 1 confirmed explicitly).

1. **Default of each toggle.** *Decision*: SponsorBlock **on**; the "viewed" ping, RYD, DeArrow and DeArrow
   thumbnails **off**. SponsorBlock sends only a 4-character prefix (about 1 in 65 536 buckets, which hold dozens to
   hundreds of videos) and only when a video is played, and skipping sponsors is a core reason people use
   SmartTube-like clients. RYD can only be queried by the full video ID, so enabling it by default would send part
   of every user's viewing history to a third party without consent. DeArrow is prefix-based, but it changes
   YouTube's titles (surprising if the user did not choose it) and makes one request per visible card bucket, so it
   should be opt-in. Its thumbnails need the full ID. This changes the current `true` defaults of
   `ReturnDislikeEnabled` and `DeArrowEnabled` (§6.2). Rejected alternative: all three on, as in core-modules today.
2. **Default category actions.** *Decision*: the §3.3.2 table: Sponsor = Skip, SelfPromo and Interaction = Ask,
   Intro/Outro/Preview = Show (markers only), MusicOfftopic and Filler = Off. Auto-skipping only paid promotion is
   the least surprising behaviour. The others are one click away, and filler is subjective and often wrong.
3. **DeArrow thumbnails.** The branding lookup is prefix-based, but rendering a chosen frame needs
   `dearrow-thumb.ajay.app` with the full video ID, once per card. *Decision*: implement them behind a separate
   opt-in `DeArrowThumbnailsEnabled` (default off, with a disclosure), with `redirectUrl` to the YouTube thumbnail
   and a `fallback` on 204. Rejected alternatives: titles only (drop thumbnails), or thumbnails on whenever DeArrow is on.
4. **Persistent cache.** *Decision*: memory only, for all three services. A disk cache keyed by video ID or prefix
   would record viewing history on disk. The data changes with votes, and the hit rate across app restarts is low.
   TTLs: SponsorBlock and DeArrow 1 h, RYD 10 min. The existing `sponsorblock_category` table is used only for
   category actions.
5. **Prefix length 4 vs 5.** The SponsorBlock docs recommend 5 characters. Plan §3 item 9 says 4, and both endpoints
   accepted 4 in a manual check on 2026-11-29 (200 with 45 videos in the bucket for SponsorBlock and 143 for DeArrow).
   *Decision*: 4, a single constant `VideoIdHash.PREFIX_LENGTH`. If the server ever rejects 4 (400), the service
   returns no data. It never falls back to a longer prefix or the full ID without a spec change.
6. **One client per service, even though SponsorBlock and DeArrow share `sponsor.ajay.app`?** *Decision*: yes, three
   clients (the task requirement). Each service can be disabled and closed independently, and a bug in one cannot
   share connection state with the other. The cost is one extra connection pool. Rejected alternative: one shared
   `sponsor.ajay.app` client.
7. **Custom SponsorBlock/DeArrow server URL** (SmartTube allows an alternative server). *Decision*: not in MVP. Fixed
   hosts keep the host pin and the image policy exact. It can be added later as a validated https-only setting.
8. **Use `sponsorblock-kt` / `dearrow-kt` client libraries?** *Decision*: no. Each client is two GET endpoints and a
   small DTO. A library would bring its own HttpClient configuration (bypassing the pinned, auth-free client), plus
   new supply-chain surface for very little code.
9. **Where does the "viewed" report come from?** The ping needs to know when a skip happened, but `SegmentSkipSource`
   only exposes provider + actions. *Decision*: the additive `SegmentSkipSource.onSkipped` hook with a default no-op
   (§3.6.1), called by `PlayerViewModel`. This is a two-line change in features-public code, recorded in its spec.
   Rejected alternative: drop the ping from MVP.
10. **Where are dislikes shown?** *Decision*: only on the video details screen (on TV via the overlay's Details
    button). Cards and the overlay would multiply full-ID RYD requests. A later task could show them in the overlay.
11. **Licence of the community data.** The SponsorBlock/DeArrow database and API are CC BY-NC-SA 4.0 and "free to use
    for non-browser-extensions" with attribution. *Decision*: Telvy is non-commercial GPL-3.0 software, so it qualifies.
    Attribution goes in settings and `NOTICE` (AC-31). Telvy does not redistribute the database; the recorded test
    fixtures are small excerpts and keep the attribution in a `README` next to them. If Telvy is ever monetised,
    this must be revisited.
