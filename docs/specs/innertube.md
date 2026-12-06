# Spec: innertube

Task `innertube` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `auth` ([spec](auth.md), implementation
PR #13), and through it on `core-modules` ([spec](core-modules.md)). It adds to `:data:youtube-api` and
`:data:youtube-testing`, which are created by `youtube-newpipe` ([spec](youtube-newpipe.md)).
Status: **implemented** (decisions in §7; implementation notes and deviations in §8). The implementation PR must
reference the acceptance-criteria IDs (`AC-n`) below in test names or KDoc, and in its description.

## 1. Goal

Give feature modules (`library`, `home`, `video`, `channel`, `playlist`, `player-ui`) one replaceable contract for
the signed-in user's YouTube data and actions. Implement it with authenticated InnerTube requests over Ktor as the
YouTube TV client, with the plan §3 requirements enforced in code and tests.

| Module | Purpose |
|---|---|
| `:data:youtube-api` (additions) | `AuthenticatedYouTube` interface, `WatchSession`, and account-scoped models (`FeedEntry`, `WatchProgress`, `Rating`, …). This code goes in `commonMain` only, with no Ktor or JSON types. |
| `:data:youtube-innertube` | `InnerTubeAuthenticatedYouTube` implements the following: subscriptions feed, subscribed channels, recommendations, watch history with progress, writing playback progress (history pings), like/dislike/remove rating, user playlists and their contents, Watch Later, add/remove video to a playlist, subscribe/unsubscribe, and the per-video account state. |
| `:data:youtube-testing` (additions) | `FakeAuthenticatedYouTube` for feature tests, and the reusable `AuthenticatedYouTubeContract` suite. |

Key properties:

- **Single credential path.** The module sends requests only through a client built with `createGoogleApiClient`
  (auth spec §3.2). The `GoogleAuth` plugin attaches `Authorization`, and it gets the token only from
  `AccessTokenProvider.accessToken()` / `refreshAfterRejection()`. That provider is implemented by
  `DefaultAuthRepository`. This module never reads tokens, builds `Authorization` headers, or stores cookies. It
  never passes its client to anything else.
- **Fixed hosts.** Every request goes to `https://www.youtube.com/youtubei/v1/*` or to the playback-stats host
  `https://s.youtube.com/api/stats/*`. Both are inside the §3.3 allow-list. URLs supplied by the server are used
  only after they pass the same check (§3.2 "Server-provided URLs").
- **No silent guest data.** A call made with no signed-in account fails with `AppError.AuthRequired` and sends no
  request. The same holds when the token cannot be obtained. A response is never returned as account data if the
  account was signed out or switched while the request was in flight.
- **No persistence.** Results are held in memory only. Nothing is written to disk, DataStore or SQLDelight.

All new code uses the `telvy.kmp.library` convention (Android `minSdk 28`, Desktop JVM 21) and `explicitApi()`.
Packages are `tv.telvy.data.youtube.api` (additions), `tv.telvy.data.youtube.innertube` and
`tv.telvy.data.youtube.testing`.

## 2. Out of scope

- OAuth, token storage, refresh, account switching UI, the `GoogleAuth` plugin and the host allow-list. These belong
  to task `auth`. This task consumes them and must not reimplement or weaken them.
- Replacing `InnerTubeAccountProfileSource` (auth §7 decision 3). It stays in `:data:auth`.
- Public, unauthenticated data such as search, video details, streams, channel, public playlists and trending. These
  stay in `YouTubeSource` (`youtube-newpipe`). This task does **not** fetch stream URLs. The `/player` call made by
  `WatchSession` reads only `playbackTracking` and discards `streamingData`.
- Creating, renaming, or deleting playlists, and changing playlist privacy or order (§7 decision 5).
- Clearing history or pausing history on the server (§7 decision 6). Removing a single item from watch history was
  added later by [continue-watching](continue-watching.md) §3.1–3.2 (`removeFromHistory`, `feedback` endpoint).
- Notifications bell or subscription notification level, comments, community posts, Shorts feed, "Not interested" or
  "Don't recommend channel" feedback, and the YouTube Music library.
- Brand accounts / channel switching inside one Google account (also excluded by auth §2).
- The local `watch_history` table in `:core:database`. Whether and how the player mirrors progress locally is up to
  `library`/`player-ui`. This module does not touch `:core:database`.
- PoToken / BotGuard. Authenticated TV-client `browse`/`next`/`player` calls do not need it (§7 decision 8).
- UI, view models, a "record history" setting toggle (§7 decision 7), and DI wiring in `app/*` (§6).

## 3. Public interfaces

Signatures are normative for names and semantics. Minor shape changes, such as extra default parameters or extension
helpers, are allowed if this spec is updated in the same PR. `AppResult`/`AppError`, `DispatcherProvider` and `Log`
come from `:core:common`. `VideoId`, `ChannelId`, `PlaylistId`, `Video`, `Channel`, `Playlist` and `Thumbnail` come
from `:core:model`. `PageToken`, `Page` and `ContentItem` come from `:data:youtube-api` (youtube-newpipe §3.2).
`AuthRepository` and `AccessTokenProvider` come from `:data:auth-api`. `GoogleAuth`, `AuthAccountKey` and
`createGoogleApiClient` come from `:data:auth`.

### 3.1 Additive change to `:core:common`

`AppError` is sealed, so the new variant can only be added there. The implementation PR adds it and updates
[`core-modules.md`](core-modules.md) §3.1 in the same PR. No other `core:*` type changes. Account-scoped models live
in `:data:youtube-api` (§3.2), not in `:core:model`, so this task does not touch the models that `youtube-newpipe` is
changing in parallel.

```kotlin
// :core:common — new AppError variant (additive)
public data class AuthRequired(val reason: AuthRequiredReason, override val message: String) : AppError
public enum class AuthRequiredReason {
    /** No active account (guest), or the active account changed or was signed out during the call. */
    NotSignedIn,
    /** Refresh token rejected (auth TokenResult.ReauthRequired) or 401 persisted after one refresh-and-retry. */
    ReauthRequired,
    /** SecureStorage unavailable (auth TokenResult.SecureStorageUnavailable). */
    SecureStorageUnavailable,
}
```

Exhaustive `when` over `AppError` in existing code needs a branch for the new variant. The implementation PR fixes
every such site it finds; at the time of writing that is only the tests of the merged modules.

### 3.2 `:data:youtube-api` — `AuthenticatedYouTube` (new file, package `tv.telvy.data.youtube.api`)

```kotlin
/**
 * YouTube data and actions of the active signed-in account. Every call snapshots
 * AuthRepository.activeAccount at its start and runs entirely as that account.
 * All methods are main-safe and never throw, except CancellationException.
 * Without an active account they return Failure(AppError.AuthRequired(NotSignedIn)) and send no request.
 */
public interface AuthenticatedYouTube {
    // Feeds
    public suspend fun subscriptionsFeed(page: PageToken? = null): AppResult<Page<FeedEntry>>
    public suspend fun recommendations(page: PageToken? = null): AppResult<Page<FeedSection>>
    // homeFeed(topic) / homeFeedPage(page), HomeFeed, FeedChip, HomeTopic: see home-personalized §3.1.
    /** Continuation of one recommendation shelf ([FeedSection.next]). */
    public suspend fun sectionItems(page: PageToken): AppResult<Page<FeedEntry>>
    public suspend fun history(page: PageToken? = null): AppResult<Page<FeedEntry>>
    public suspend fun subscribedChannels(page: PageToken? = null): AppResult<Page<Channel>>

    // Playlists ("WL" = Watch Later, "LL" = Liked videos; both are valid PlaylistIds)
    public suspend fun myPlaylists(page: PageToken? = null): AppResult<Page<Playlist>>
    /** Contents as seen by the account, so private/unlisted playlists and WL/LL work. */
    public suspend fun playlistEntries(id: PlaylistId, page: PageToken? = null): AppResult<Page<FeedEntry>>
    /** Playlists the user can add [video] to, each with whether it already contains it ("Save to…" dialog). */
    public suspend fun saveTargets(video: VideoId): AppResult<List<PlaylistMembership>>
    /** For "LL" (Liked videos) this likes [video]: YouTube only changes that list through ratings. */
    public suspend fun addToPlaylist(playlist: PlaylistId, video: VideoId): AppResult<Unit>
    /** For "LL" (Liked videos) this removes the like of [video] (same as `setRating(video, Rating.None)`). */
    public suspend fun removeFromPlaylist(playlist: PlaylistId, video: VideoId): AppResult<Unit>

    // Per-video account state and actions
    public suspend fun videoState(video: VideoId): AppResult<VideoAccountState>
    public suspend fun setRating(video: VideoId, rating: Rating): AppResult<Unit>
    public suspend fun subscribe(channel: ChannelId): AppResult<Unit>
    public suspend fun unsubscribe(channel: ChannelId): AppResult<Unit>

    // Watch history / progress
    /**
     * Starts reporting playback of [video] to the account's watch history. Fails with no further requests when
     * the account has no playback-tracking URLs for the video. The session is bound to the account snapshotted here.
     */
    public suspend fun startWatchSession(video: VideoId): AppResult<WatchSession>

    /**
     * Added by [signed-in-streams](signed-in-streams.md) §3.2: an age-gated [video] resolved for the active account
     * through the TV `player` response, with that player's `signatureTimestamp`; URLs deobfuscated and checked by
     * [deobfuscator]. Failure(AuthRequired(NotSignedIn)) for a guest, before any request.
     */
    public suspend fun ageGatedPlayback(video: VideoId, deobfuscator: StreamDeobfuscator): AppResult<AgeGatedPlayback>
}

public interface WatchSession {
    public val video: VideoId
    /**
     * Player position update; may be called as often as the player likes (for example every second).
     * Requests are throttled internally (see §3.3 "Watch history writes").
     */
    public suspend fun onProgress(position: Duration, isPlaying: Boolean): AppResult<Unit>
    /** Called after a seek; closes the current watched segment and starts a new one at [to]. */
    public suspend fun onSeek(from: Duration, to: Duration): AppResult<Unit>
    /** Sends the final report; later calls are no-ops returning Success. Idempotent. */
    public suspend fun finish(position: Duration): AppResult<Unit>
}

/** Fraction is clamped to 0f..1f; [position] is present only when YouTube reports seconds, not just a percentage. */
public data class WatchProgress(val fraction: Float, val position: Duration? = null)

/** One item of an account feed with its account-specific state. */
public data class FeedEntry(val item: ContentItem, val progress: WatchProgress? = null)

/** A recommendation shelf. [title] is null for an untitled top shelf; [next] continues the shelf horizontally. */
public data class FeedSection(val title: String?, val items: List<FeedEntry>, val next: PageToken?)

public data class PlaylistMembership(val playlist: Playlist, val containsVideo: Boolean)

public enum class Rating { Like, Dislike, None }

public data class VideoAccountState(
    val video: VideoId,
    val rating: Rating,
    /** Null when the response does not include the channel (e.g. a deleted channel). */
    val channel: ChannelId?,
    val isSubscribed: Boolean?,
    val isInWatchLater: Boolean?,
    val progress: WatchProgress?,
)
```

`PageToken`s produced by this interface follow the youtube-newpipe rule: they are opaque, never persisted, and valid
only for the producing instance. In addition, they are **bound to the account** that produced them (§3.3 "Page
tokens").

### 3.3 `:data:youtube-innertube` (package `tv.telvy.data.youtube.innertube`)

```kotlin
/** Embedded YouTube TV client identity. Source constants: never fetched or overridden at runtime. */
internal object TvClient {
    const val NAME: String = "TVHTML5"
    const val VERSION: String = "7.20260707.07.00"   // as sent by the yt-dlp `tv` client, July 2026
    const val USER_AGENT: String = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold " +
        "(unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)"
    const val BASE_URL: String = "https://www.youtube.com/youtubei/v1/"

    /** Identity of the `player` call only (the yt-dlp `tv_samsung` client, Nov 2026); also `cver` of pings. */
    object Player {
        const val VERSION: String = "5.20260707"
        const val DEVICE_MAKE: String = "Samsung"
        const val DEVICE_MODEL: String = "UKS9800"
        const val OS_NAME: String = "Tizen"
        const val OS_VERSION: String = "2.4.0"
        const val USER_AGENT: String = "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 " +
            "(KHTML, like Gecko) Version/2.4.0 TV Safari/538.1"
        fun signatureTimestamp(now: Instant): Long  // UTC day number of `now`
    }
}

public data class InnerTubeConfig(
    val languageTag: String,                    // BCP-47 → context.client.hl
    val country: String,                        // ISO 3166-1 alpha-2 → context.client.gl
    val maxResponseBytes: Long = 8L * 1024 * 1024,
    /** Minimum interval between watch-time pings while playing (§3.3 "Watch history writes"). */
    val watchtimeInterval: Duration = 10.seconds,
)

public object InnerTubeFactory {
    /**
     * Builds the module's own HttpClient with auth's createGoogleApiClient(engine, networkConfig, tokenProvider,
     * defaultAccountId = { null }). Every request sets AuthAccountKey explicitly, so the default is never used.
     * [engine] = null selects the production OkHttp engine; tests pass a MockEngine.
     * The client is private to the returned instance; it is never exposed or shared.
     */
    public fun create(
        engine: HttpClientEngine?,
        networkConfig: NetworkConfig,
        config: InnerTubeConfig,
        authRepository: AuthRepository,
        tokenProvider: AccessTokenProvider,     // the same DefaultAuthRepository instance in production
        dispatchers: DispatcherProvider = DefaultDispatcherProvider,
        clock: Clock = Clock.System,
        scope: CoroutineScope? = null,          // app scope: drops signed-out accounts' progress (§8 note 6)
    ): InnerTubeAuthenticatedYouTube
}

public class InnerTubeAuthenticatedYouTube internal constructor(/* … */) : AuthenticatedYouTube {
    /** Changes hl/gl for subsequent requests. */
    public fun updateLocale(languageTag: String, country: String)
}
```

Internal behaviour. Component names are informative; the behaviour is normative.

**Call lifecycle (every method):**

1. Snapshot `accountId = authRepository.activeAccount.value?.id`. If it is `null`, return
   `AuthRequired(NotSignedIn)` and send no request.
2. Pre-flight: `tokenProvider.accessToken(accountId)`. The map is `Token` → continue (the plugin then reuses the
   cached token); `NotSignedIn` → `AuthRequired(NotSignedIn)`; `ReauthRequired` → `AuthRequired(ReauthRequired)`;
   `SecureStorageUnavailable` → `AuthRequired(SecureStorageUnavailable)`; `Failure(e)` → `Failure(e)`. Only
   `Token` sends a request. The token value is not used by this module; it only proves that the plugin will attach
   one.
3. Send the request with `attributes[AuthAccountKey] = accountId`. The module never sets `Authorization`, `Cookie`,
   `X-Goog-AuthUser` or `X-Goog-Visitor-Id` itself.
4. After the response, if `activeAccount.value?.id != accountId`, discard the result and return
   `AuthRequired(NotSignedIn)`. This covers sign-out or switch during the call, and the case where the plugin found
   no token and sent the request without credentials. Writes that already reached the server are not undone; the
   failure tells the UI to refresh. The check replaces only a `Success`: a `Failure` is returned as is (it carries no
   account data, and e.g. a refresh rejected with `invalid_grant` makes the account inactive while the right answer
   is `AuthRequired(ReauthRequired)`).

**Known race (accepted, tracked in §8).** If the account is signed out between the pre-flight (step 2) and the
send, `GoogleAuth` finds no token and sends the request *without* `Authorization` (auth spec: the plugin never fails
a request). For reads this is harmless: the guest answer is discarded by step 4. A write sent bare is rejected by
YouTube (401, nothing is written to any account) and also fails step 4. No request ever carries another account's
token, because `AuthAccountKey` pins the account. The clean fix is a `RequireAuth` request attribute in `GoogleAuth`
that fails such a request instead of sending it bare; it changes the auth plugin and is a follow-up (§8).

**Requests.** Each request is a `POST {BASE_URL}{endpoint}?prettyPrint=false` with a JSON body
`{"context":{"client":{"clientName":NAME,"clientVersion":VERSION,"hl":…,"gl":…}}, …}` and `User-Agent: USER_AGENT`.
`player` is the exception: it goes out as `TvClient.Player`, with `clientVersion`, `deviceMake`, `deviceModel`,
`osName`, `osVersion` and `userAgent` from `TvClient.Player` in `context.client`, `User-Agent: TvClient.Player.USER_AGENT`,
and `playbackContext.contentPlaybackContext.signatureTimestamp`. Since mid-2026 YouTube answers the Cobalt identity's
authenticated `player` (and any `player` without a recent `signatureTimestamp`) with `UNPLAYABLE` "The page needs to be
reloaded" and no `playbackTracking` (yt-dlp issue 17389, fixed there by the `tv_samsung` client); this was the reason
Telvy's watch progress never reached the account's YouTube history. `signatureTimestamp` is the UTC day number of
the current time: the player JS carries the day number of its build, and YouTube rejects stale values (one 2 years
old was refused) but accepts recent and slightly future ones (checked: 48 days old to 32 days ahead, Dec 2026). The
value is computed rather than read from the TV player JS, so nothing is fetched at runtime (§7 decision 9).
`hl` is `languageTag` mapped to YouTube's language list (`youTubeHl`): the plain language ("ru-US" → "ru"), except
YouTube's regional variants (`en-GB`, `en-IN`, `es-419`, `es-US`, `fr-CA`, `pt-BR`, `pt-PT`, `sr-Latn`, `zh-CN`/`-HK`/`-TW`;
`zh` → `zh-CN`) and its legacy codes (`he` → `iw`, `nb`/`nn` → `no`); empty/invalid → `en`. YouTube answers any other
`<language>-<region>` with HTTP 400 INVALID_ARGUMENT.
No API `key` parameter is sent. Endpoints and payloads are listed below. They are provisional, as used by the
SmartTube and yt-dlp TV clients. The implementation PR confirms them by recording fixtures, and updates this table if
YouTube needs a different browse ID.

| Method | Endpoint | Payload |
|---|---|---|
| `subscriptionsFeed` | `browse` | `browseId: "FEsubscriptions"` |
| `recommendations` | `browse` | `browseId: "default"` (TV home); same request and sections as `homeFeed(ForYou)` |
| `homeFeed(ForYou)` / `homeFeed(Music…Sports)` | `browse` | `browseId: "default"` / `"FEtopics_music"`, `"FEtopics_gaming"`, `"FEtopics_news"`, `"FEtopics_sports"` ([home-personalized](home-personalized.md) §3.2) |
| `homeFeedPage` | `browse` | `continuation: <token>` (a `HomeFeed`, `HomeChip` or `Recommendations` token) |
| `history` | `browse` | `browseId: "FEhistory"` |
| `subscribedChannels` | `browse` | `browseId: "FEchannels"` |
| `myPlaylists` | `browse` | `browseId: "FEplaylist_aggregation"` |
| `playlistEntries` | `browse` | `browseId: "VL" + id` |
| any `next` page / `sectionItems` | `browse` | `continuation: <token>` |
| `saveTargets` | `playlist/get_add_to_playlist` | `videoIds: [id]` |
| `addToPlaylist` / `removeFromPlaylist` | `browse/edit_playlist` | `playlistId`, `actions: [{action: ACTION_ADD_VIDEO, addedVideoId}]` / `[{action: ACTION_REMOVE_VIDEO_BY_VIDEO_ID, removedVideoId}]` |
| `videoState` | `next` | `videoId` |
| `setRating` | `like/like`, `like/dislike`, `like/removelike` | `target: {videoId}` |
| `subscribe` / `unsubscribe` | `subscription/subscribe`, `subscription/unsubscribe` | `channelIds: [id]` |
| `ageGatedPlayback` | `player` | `videoId`, `contentCheckOk`/`racyCheckOk: true`, `signatureTimestamp` of the deobfuscator's player JS, as `TvClient.Player` ([signed-in-streams](signed-in-streams.md) §3.2) |
| `startWatchSession` | `player` | `videoId`, `playbackContext.contentPlaybackContext.signatureTimestamp`, as `TvClient.Player` (see above); only `playbackTracking` is read |
| `removeFromHistory` | `feedback` | `feedbackTokens: [token]`, `isFeedbackTokenUnencrypted: false`, `shouldMerge: false` ([continue-watching](continue-watching.md) §3.2) |

Read endpoints (`browse`, `next`, `player`, `get_add_to_playlist`) are marked with `retryNonIdempotent()` (core
network retry policy). Mutations are never retried automatically. Playback-stats pings are `GET`s, which the core
policy would retry; they opt out per request (`retry { noRetry() }`), so an `IOException` or 5xx never repeats a
ping and watch time is never counted twice (AC-24).

"LL" (Liked videos) cannot be edited with `edit_playlist`: `addToPlaylist(LL, v)` is `setRating(v, Like)` and
`removeFromPlaylist(LL, v)` is `setRating(v, None)` (`like/removelike`), under the rating lock of `v` (AC-19).

**Mutations.** Mutations of the same target are serialised in call order (the account snapshot and the lock are
taken in the caller's context, before switching to `dispatchers.io`, so the order also holds on a multi-threaded
pool): one `Mutex` per (account, video) for
ratings, per (account, channel) for subscriptions, and per (account, playlist, video) for playlist edits. A quick
Like → None from the UI therefore always ends in the last requested state. A 2xx response counts as success only if
the JSON body has no `error` object and, for `edit_playlist`, has `status: "STATUS_SUCCEEDED"`. Anything else is
`Failure`.

**Parsing.** The module parses kotlinx.serialization `JsonElement` trees with lenient navigation. It does not use
generated renderer classes, because TV renderers are deeply nested and change often. It recognises TV renderers
(`tvBrowseRenderer`, `tvSurfaceContentRenderer`, `sectionListRenderer`, `shelfRenderer`, `horizontalListRenderer`,
`gridRenderer`, `tileRenderer`, `continuationItemRenderer`/`nextContinuationData`, and others found in fixtures). It
maps them to §3.2 models:

- IDs are validated with the `core:model` parsers. Items with a missing or invalid ID are dropped with a debug log
  that names only the renderer type. They never fail the call. Unknown renderers are skipped.
- `WatchProgress` comes from `thumbnailOverlayResumePlaybackRenderer.percentDurationWatched` (fraction = percent/100,
  clamped). `position` is set only when the response has seconds.
- Thumbnails: URLs starting with `//` get `https:`; other non-https URLs are dropped (same rule as youtube-newpipe).
  Counts and durations that cannot be parsed become `null`.
- `Video.publishedText`: the tile's relative publish date as the server localized it for `hl`. The lines after the
  channel line read `[badge]*, views, "•", date` (recorded 2026 TV home; badges are `metadataBadgeRenderer` items
  without text): the date is the text after the last `•` (a separate item, or inside one text). Without a `•` the
  parts cannot be told apart, so there is no date (a lone item is the views). The card shows only the date
  (cards-and-rows-restyle §3.2); the views are not kept (an exact English "1,234 views" still fills `viewCount`).
- `Video.channel` is required by `core:model`, its `ChannelRef.id` is optional. A video tile without a channel ID
  (the 2026 TV home has none anywhere in the tile) keeps the first line text as the channel name with `id = null`;
  such a channel is shown but cannot be opened. A playlist owner without an ID is `null`.
- A response with HTTP 200 whose root does not contain the expected renderer → `Failure(AppError.Parsing)`. The
  message contains no response text. Expected roots: `contents.tvBrowseRenderer` (initial `browse`),
  `continuationContents` or `onResponseReceivedActions` (continuations), `contents` (`next`), an
  `addToPlaylistRenderer` (`get_add_to_playlist`).
- Page continuation of a flat feed: the first `nextContinuationData`/trailing `continuationItemRenderer`, in
  breadth-first order, of a `sectionListRenderer`, `gridRenderer`, `playlistVideoListRenderer` (or their
  `…Continuation`/`appendContinuationItemsAction`); per-shelf `horizontalListRenderer` continuations are only used by
  `FeedSection.next`. `WatchProgress.position` comes from the tile's `watchEndpoint.startTimeSeconds`.
- Home feeds (`recommendations`, `homeFeed*`) follow [home-personalized](home-personalized.md) §3.2: the section list
  of `tvSurfaceContentRenderer` or of the first `tvSecondaryNavRenderer` tab, shelf titles from `avatarLockup` /
  `shelfHeaderRenderer` / `shelfRenderer.title`, chips from `headerRenderer.chipCloudRenderer`, and a flat chip
  reload (`horizontalListContinuation`/`gridContinuation`) as one untitled section.
- Shorts tiles (`TILE_CONTENT_TYPE_SHORTS` or `reelWatchEndpoint`) are dropped everywhere, and so are Shorts shelves.
  The tile search never descends into ad subtrees (`adSlotRenderer`, `promoShelfRenderer`,
  `adsControlFlowOpportunityReceivedCommand`, any `ad` + uppercase key).
- A video tile's channel is the first channel-linked line run, else the `menu` "Go to channel" entry, else the
  `onLongPressCommand` `menuNavigationItemRenderer` whose `browseId` starts with `UC` (2025 TV home).
- `videoState` reads `videoMetadataRenderer` (channel, `subscribeButtonRenderer.subscribed`), `likeButtonRenderer`
  (`LIKE`/`DISLIKE`/other), the `toggleButtonRenderer` whose endpoint edits `WL` (`isToggled`) and the first
  `thumbnailOverlayResumePlaybackRenderer`, all outside related-video tiles. When the response has no such overlay
  (the real TV `next` never has one for the requested video), `progress` is the one remembered from that video's
  feed tile (§8 note 6).

**Page tokens.** The token format is `v1.` + Base64url(JSON `{acct, kind, continuation}`; `HomeFeed` tokens also
carry `topic`). `acct` is the first
16 hex characters of SHA-256(`"pt:" + accountId`). `kind` is the method that produced the token. If a token is
malformed, has an unknown version, or comes from another method → `Failure(AppError.Parsing)`. If it comes from
another account → `Failure(AuthRequired(NotSignedIn))`. In both cases no request is sent. The continuation string
is never logged.

**Watch history writes (`startWatchSession`).**

1. The module calls `player` as the account (as `TvClient.Player`, see "Requests") and reads `playbackTracking.videostatsPlaybackUrl.baseUrl` and
   `playbackTracking.videostatsWatchtimeUrl.baseUrl`. Missing → `Failure(Unavailable(Unsupported))`. If a URL fails
   validation (below) → `Failure(AppError.Security)`. Neither case sends any further request.
2. It generates `cpn` as 16 characters from `[A-Za-z0-9_-]`, from `Crypto.randomBytes` (one per session).
3. On the first `onProgress(isPlaying = true)` it sends one GET to the playback URL with `ver=2`, `cpn`, `cmt`
   (seconds) and the client name/version parameters the TV client sends (`c=TVHTML5`, `cver=TvClient.Player.VERSION`,
   the client the tracking URLs were issued to).
4. While playing, it sends a GET to the watch-time URL with `ver=2`, `cpn`, `cmt`, `st`/`et` (the watched segment
   since the last ping), `state=playing`, and `len` when known. Pings go at most every `watchtimeInterval` of virtual
   time. There is also an immediate ping on a pause transition, on `onSeek`, and from `finish` (`final=1`). Nothing
   is sent while paused with no new watched time.
5. Ping failures are logged at Warn and returned as `Failure`, but they never end the session. The next ping carries
   the cumulative segment. `finish` is idempotent; calls after `finish` return `Success` and send nothing.
   The `watchtimeInterval` throttle applies to attempts, not only to successes (a failing host is not pinged on
   every player tick; a failed playback ping is retried by the next `onProgress` after the interval). A seek always
   starts the new segment at its target, even if the seek ping failed: a segment never spans a seek (the unsent
   pre-seek time is dropped). Pause/seek/finish send nothing before the playback ping has succeeded.
6. Every call checks that the session's account is still active. If not, it sends nothing and returns
   `AuthRequired(NotSignedIn)`, so progress is never attributed to an account that was switched in during playback.

**Server-provided URLs.** These are the tracking `baseUrl`s and any URL the parser would request. A URL is accepted
only if all of the following hold: the scheme is `https`, the host is exactly `s.youtube.com` or `www.youtube.com`,
the port is the default, and there is no user-info. The module appends its own parameters and never forwards
parameters from other responses. This is a second, narrower layer on top of the `GoogleAuth` allow-list, so a
manipulated response cannot steer the authenticated client to another `*.youtube.com` / `*.googleapis.com` service.

**Errors** (most specific first):

| Condition | `AppError` |
|---|---|
| pre-flight / account check (lifecycle steps 1, 2, 4) | `AuthRequired(…)` |
| HTTP 401 (returned by `GoogleAuth` after its one refresh-and-retry) | `AuthRequired(ReauthRequired)` |
| HTTP 429, or a body with a "confirm you're not a bot" error | `Unavailable(BotCheck)` |
| HTTP 404, or `playlistEntries`/`videoState` for a missing or private target | `Unavailable(NotFound)` / `Unavailable(Private)` (missing: 404, an `ERROR` alert instead of content, or `next` without `videoMetadataRenderer`; private: HTTP 403 on these two methods) |
| other non-2xx | `Http(status)` |
| server-URL validation failure, `CleartextRequestException` | `Security` |
| body > `maxResponseBytes` (read is aborted), malformed JSON, missing renderer, `error` object in a 2xx body | `Parsing` |
| other `IOException` | `Network` |
| anything else | `Unknown` |

`AppError.message` never contains URLs with queries, continuation tokens, `cpn`, request or response bodies, titles or
channel names. It is built from the endpoint name and status only.

**Threading.** Every call runs on `dispatchers.io`. `CancellationException` is rethrown and never wrapped. Cancelling
a call cancels its in-flight request.

**Logging.** The module logs only endpoint names, HTTP status codes, durations and renderer types. It never logs
bodies, continuation tokens, `cpn`, tracking URLs, video titles, channel names, or account identifiers. Ping requests
(marked by a request attribute, and any `/api/stats/` path on either allowed host) are excluded from core-network
HTTP logging (a filter added to its `Logging` plugin), because their URLs carry `cpn` and tracking parameters. The client's `User-Agent` is `TvClient.USER_AGENT`, except `player`
(`TvClient.Player.USER_AGENT`).

### 3.4 `:data:youtube-testing` additions (package `tv.telvy.data.youtube.testing`)

```kotlin
/** Configurable in-memory implementation; records calls; has a settable "signed in" flag. */
public class FakeAuthenticatedYouTube : AuthenticatedYouTube {
    public var signedIn: Boolean
    public val calls: List<String>
    public var subscriptionsFeedResult: AppResult<Page<FeedEntry>>   // … one settable result per method
    public val watchReports: List<WatchReport>                          // recorded WatchSession calls
}

/** Invariants for every AuthenticatedYouTube implementation (signed-out failure, IDs valid, https thumbnails,
 *  pages chain until next == null, errors are Failure not exceptions, WatchSession.finish idempotent, …). */
public abstract class AuthenticatedYouTubeContract {
    // suspend + TestScope: signing in (device flow) suspends and must share the test's virtual time.
    protected abstract suspend fun TestScope.createSignedIn(): AuthenticatedYouTube
    protected abstract suspend fun TestScope.createSignedOut(): AuthenticatedYouTube
    protected abstract val scenario: AuthenticatedScenario   // videoId, channelId, playlistId, maxPages
    protected open fun onContractTest(name: String) {}        // e.g. select the test's fixtures
    protected open fun afterContractTest(name: String) {}     // e.g. assert no unexpected request
    protected open val timeout: Duration
}

public sealed interface WatchReport { Progress(video, position, isPlaying), Seek(video, from, to), Finish(video, position) }
```

**Fixtures.** Recorded exchanges live in
`data/youtube-innertube/src/jvmCommonTest/resources/fixtures/<scenario>/`, one gzipped JSON file per exchange with
`method`, `url` without query values, the endpoint, a request-body digest, `status` and `body`. A `MockEngine`
replays them in order and matches on endpoint plus `browseId`/`continuation`/`videoId`/action. Any unexpected request
fails the test. Playback-stats pings are answered by the test's scripted handler, not by fixtures. Fixtures are produced only by a developer task, `./gradlew :data:youtube-innertube:recordFixtures`.
It requires a **dedicated test Google account** (never a personal one) that the developer signs in through the
normal device flow. Its scrubber removes `Authorization`, `Cookie`/`Set-Cookie`, `visitorData`, `cpn`, `ei`, `plid`,
`trackingParams`/`clickTrackingParams`, `serializedShareEntity`, emails, the account's own name, avatar URLs and
channel ID. These are replaced with fixed placeholders (`SCRUBBED`; a channel ID becomes the valid-shaped
`UCSCRUBBED00000000000000`). The account's name, e-mail and avatar are taken from the signed-in account; its channel
ID and other identifying strings come from `TELVY_FIXTURE_PRIVATE_TERMS` (never committed), which the AC-31 scan also
reads. `liveSmokeTest` runs the contract against real YouTube with the test account. Neither task is part of
`check`/`prePr`. Until a test account records them, the fixtures are **synthetic** (§8).

## 4. Acceptance criteria

Each AC maps to at least one test named or annotated with its ID. Unless noted, tests run offline in `jvmCommonTest`
(Desktop and Android host). They use the real `DefaultAuthRepository` from `:data:auth`, test-only dependency, with
`InMemorySecureStorage`, signed in through a fake device flow on one `MockEngine` that serves both the OAuth
endpoints and the InnerTube fixtures. They also use `RecordingLogSink`, `TestDispatcherProvider` and `FakeClock`.

**API and module boundaries**
- AC-1 `:data:youtube-api` gains only the §3.2 types and no new dependency. `:feature:*` and `:data:youtube-api` do
  not resolve `:data:youtube-innertube`, `:data:auth` or Ktor. `:data:youtube-innertube` does not depend on
  `:data:youtube-newpipe`, `:core:database` or `:core:settings`. A build check wired into `check` enforces this.
- AC-2 `AppError.AuthRequired` with its three reasons exists in `:core:common`, and `core-modules.md` §3.1 is
  updated.

**Credential path (§3.3)**
- AC-3 Every request recorded by the engine for every public method goes to `https://www.youtube.com/youtubei/v1/…`
  or `https://s.youtube.com/api/stats/…`. Each one carries `Authorization: Bearer <token of the active account>`,
  and that token was issued by the fake OAuth token endpoint. The production code of `:data:youtube-innertube` has no
  occurrence of `HttpHeaders.Authorization`, `"Authorization"`, `Bearer`, `Cookie`, `HttpCookies` or `AuthAccountKey`
  outside the request helper that sets the account attribute (source scan test).
- AC-4 Guest (no active account): every public method returns `Failure(AuthRequired(NotSignedIn))` and the engine
  receives zero requests.
- AC-5 Token pre-flight: when the provider reports `ReauthRequired`, `SecureStorageUnavailable` or `NotSignedIn`, the
  method returns the matching `AuthRequired` reason with zero InnerTube requests. `Failure(Network)` passes through.
- AC-6 HTTP 401 on a browse fixture: exactly one refresh request plus one retry (done by `GoogleAuth`). A second 401
  → `Failure(AuthRequired(ReauthRequired))`, with no loop.
- AC-7 Account switch: two accounts are signed in. A call started as A whose response arrives after
  `switchTo(B)` returns `Failure(AuthRequired(NotSignedIn))`. A call started as B carries B's token. No request
  started as A carries B's token, or the reverse.
- AC-8 Server-URL validation: tracking URLs with `http:`, host `youtube.com.evil.com`, `studio.youtube.com`,
  `youtubei.googleapis.com`, a non-default port, or user-info → `startWatchSession` fails with `Security`, and the
  engine sees no request to that URL. `https://s.youtube.com/...` and `https://www.youtube.com/...` are accepted.
- AC-9 A third-party client from `core:network` `createHttpClient` running side by side, with an account signed in,
  never carries `Authorization`. The innertube instance exposes no `HttpClient` through its public API (explicit-API
  surface review).

**Feeds and parsing (recorded fixtures)**
- AC-10 `subscriptionsFeed` returns `FeedEntry`s with valid IDs, titles, channel refs, https thumbnails and a
  non-null `next`. The next page returns further items, and paging ends with `next == null` on the last fixture page.
- AC-11 `recommendations` returns `FeedSection`s with titles and items. `sectionItems(section.next)` returns more
  items for that shelf. A shelf with playlists or channels maps to `PlaylistItem`/`ChannelItem`.
- AC-12 `history` returns entries with `WatchProgress.fraction` equal to the fixture's
  `percentDurationWatched / 100` (clamped to 0..1). Entries without the overlay have `progress == null`.
- AC-13 `subscribedChannels` returns `Channel`s with valid `ChannelId`, name and avatar.
- AC-14 `myPlaylists` returns the user's playlists, including a private one. `playlistEntries` works for a private
  playlist, for `WL` and for `LL`, and follows `next` until `null`.
- AC-15 `saveTargets` returns memberships with `containsVideo` true exactly for the fixture playlists that contain
  the video.
- AC-16 `videoState` maps `rating` for liked, disliked and unrated fixtures, `isSubscribed` true and false,
  `channel`, `isInWatchLater` when present, and `progress`.
- AC-17 Items with a missing or invalid video/channel/playlist ID (a video's channel ID excepted, §3.3) and unknown
  renderers are dropped without failing
  the call. `//` thumbnails become `https:` and `http:` thumbnails are dropped. A 200 response without the expected
  root renderer → `Failure(Parsing)`.
- AC-18 Page tokens are bound to the account and the method. A token from account A used while B is active →
  `AuthRequired(NotSignedIn)`. A token from `history` passed to `subscriptionsFeed`, or a malformed, truncated or
  wrong-version token → `Parsing`. Both cases send zero requests.

**Actions**
- AC-19 `setRating(Like|Dislike|None)` sends one POST to `like/like` / `like/dislike` / `like/removelike` with
  `target.videoId`. `subscribe`/`unsubscribe` send `channelIds: [id]`. `addToPlaylist`/`removeFromPlaylist` send the
  `edit_playlist` action with the video ID, and a response without `STATUS_SUCCEEDED` → `Failure`.
  The same calls with `PlaylistId("WL")` add a video to and remove it from Watch Later (`playlistId: "WL"` in the
  request); after the add fixture, `videoState(v).isInWatchLater` is `true`, and after the remove fixture it is `false`.
- AC-20 Mutations are never retried automatically: one 503 or `IOException` → one request, then `Failure`. Read
  endpoints are retried per the core-network policy.
- AC-21 Serialisation: `setRating(v, Like)` and `setRating(v, None)` launched concurrently in that order reach the
  engine in the same order, and the second is sent only after the first completes. Ratings for different videos run
  concurrently.

**Watch history writes**
- AC-22 `startWatchSession` sends one `player` request (as the account) and nothing else until the first
  `onProgress`. Missing `playbackTracking` → `Unavailable(Unsupported)`. The `player` request carries the
  `TvClient.Player` client fields and User-Agent and the UTC day number as `signatureTimestamp`; other endpoints keep
  the Cobalt identity.
- AC-23 With virtual time: `onProgress` every second for 35 s of playing sends one playback ping and watch-time pings
  no more often than `watchtimeInterval`. Pause, then `onSeek`, then `finish`, each sends one immediate ping.
  `finish` carries `final=1`, and a second `finish` sends nothing. All pings share one 16-character `cpn` of the
  allowed alphabet. `st`/`et`/`cmt` match the reported positions in seconds, and the watched segments do not overlap
  across the seek.
- AC-24 A failed ping returns `Failure`, keeps the session usable, and the next ping covers the cumulative segment.
- AC-25 After `switchTo` another account or `signOut`, `onProgress`/`finish` return
  `AuthRequired(NotSignedIn)` and send nothing.

**Errors, threading, limits**
- AC-26 Each row of the §3.3 error table is covered. No public method throws anything except
  `CancellationException`.
- AC-27 A response body larger than `maxResponseBytes` is aborted while reading → `Parsing`.
- AC-28 Cancelling a call blocked in `MockEngine` cancels the engine request within 1 s and propagates
  `CancellationException`. All work runs on `DispatcherProvider.io`.
- AC-29 `updateLocale` changes `hl`/`gl` in subsequent request bodies (`hl` mapped by `youTubeHl`, e.g. "ru-US" → "ru"). `clientName`/`clientVersion` equal
  `TvClient` constants (`TvClient.Player` for `player`). No public API, constructor or config field accepts a client name, version, host or base URL.

**Logs, fixtures, fakes (§3.8)**
- AC-30 Running the whole suite with `Log.minLevel = Verbose` and network `HttpLogLevel.Headers`, `RecordingLogSink`
  contains none of the access token, refresh token, `cpn`, any continuation string, tracking-URL query, response body
  excerpt, video title or channel name from the fixtures.
- AC-31 A test scans all fixture files and fails if any contains `Authorization`, `Cookie`/`Set-Cookie`, a
  non-placeholder `visitorData`/`cpn`/`ei`, an email address, or the test account's real name or channel ID (the
  list of the latter is kept in the recorder config, not in the repo).
- AC-32 `InnerTubeAuthenticatedYouTube` passes `AuthenticatedYouTubeContract`, and so does a configured
  `FakeAuthenticatedYouTube`.

**Build**
- AC-33 `./gradlew prePr` passes. No new third-party artifacts are needed beyond those already in the catalog, and
  dependency verification stays green. `recordFixtures`/`liveSmokeTest` are not dependencies of `check`.

## 5. Plan §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | Only two fixed https hosts through a `core:network`-based client (`HttpsOnly`, TLS 1.2/1.3, system trust). Server-provided URLs are validated against a narrower list (AC-8). There is a response-size cap (AC-27). |
| 3.2 Tokens | Yes | The module never sees or stores tokens. `GoogleAuth` obtains them from `AccessTokenProvider` (backed by `SecureStorage`). The pre-flight only inspects the result type (AC-3…5). Nothing is persisted. |
| 3.3 Auth header isolation | Yes | The only client is `createGoogleApiClient` with the auth allow-list. A per-request `AuthAccountKey` prevents cross-account mixing (AC-7). The client is not exposed (AC-9), so third-party clients stay plain. The module never sets `Authorization`/`Cookie` itself (AC-3). |
| 3.4 Backups | Yes | No disk writes: no cache, no DataStore, no database (AC-1). Account data (history, subscriptions) lives only in memory. |
| 3.5 Android components | No | No components. |
| 3.6 Updates | No | TV client constants change only through a signed release. |
| 3.7 Remote JS | No | No JS is executed; responses are parsed as JSON only. |
| 3.8 Logs | Yes | Logs hold only endpoint, status and renderer type. No tokens, `cpn`, continuations, tracking URLs or personal content (AC-30). Error messages are body-free (§3.3). Fixtures are scrubbed and scanned (AC-31). |
| 3.9 Privacy | Yes | Watch history is written only through an explicit `WatchSession`, and only for the account active at start (AC-25). Callers can skip it entirely (§7 decision 7). Fixtures come from a dedicated test account. No third-party services. |
| 3.10 Supply chain | Yes | No new dependencies (AC-33). |
| 3.11 R8/debuggable | Yes (indirect) | `JsonElement` parsing needs no keep rules. The page-token JSON uses `@Serializable` classes covered by the plugin's rules. Verified by the app release build in `prePr`. |
| 3.12 DIAL/cast | No | — |

## 6. Dependencies

Prerequisites, which must be merged before the implementation PR:

- the `auth` implementation (PR #13): `:data:auth-api`, `:data:auth` (`createGoogleApiClient`, `GoogleAuth`,
  `AuthAccountKey`, `DefaultAuthRepository`);
- the `youtube-newpipe` implementation: `:data:youtube-api` (`PageToken`, `Page`, `ContentItem`) and
  `:data:youtube-testing`;
- `core-modules` (merged): `core:network`, `core:security` `Crypto`, `core:testing`.

Module graph (`implementation` unless noted):

```
:data:youtube-api       ← (unchanged deps) + new AuthenticatedYouTube types
:data:youtube-innertube ← :data:youtube-api (api), :data:auth-api (api), :data:auth, :core:network,
                          :core:security, :core:common, :core:model, ktor, kotlinx-serialization
:data:youtube-testing   ← (unchanged) + FakeAuthenticatedYouTube / AuthenticatedYouTubeContract
tests                   ← :core:testing, :data:youtube-testing, ktor-client-mock, turbine
```

`:data:youtube-innertube` → `:data:auth` is an implementation-to-implementation dependency. This is required
because `createGoogleApiClient`/`AuthAccountKey` live there (auth §6 "Consumers: innertube builds its client with
`createGoogleApiClient`"). Feature modules still see only `:data:youtube-api`.

Shared-file changes (append-only): `settings.gradle.kts` (include `:data:youtube-innertube`); `:core:common`
(`AuthRequired`) together with `docs/specs/core-modules.md` §3.1; new files in `:data:youtube-api` and
`:data:youtube-testing`; the plan §2 line for `youtube-innertube`, updated to list the history writes and
"Watch later". No catalog or `build-logic` changes are expected.

Consumers:

- `app-shells` (or whichever task lands later): calls `InnerTubeFactory.create(null, networkConfig, config,
  authRepository, authRepository)` once, with the single `DefaultAuthRepository`; binds `AuthenticatedYouTube` in
  Koin; and passes locale/country from settings. It must not pass this client or engine to any other service.
- `library`: subscriptions, history, Watch Later, liked videos (`LL`), and playlists. On `AuthRequired` it shows the
  sign-in prompt (`ReauthRequired` → re-sign-in). Its `libraryModule` (`:app:shared`, library §3.8) binds the single
  `AuthenticatedYouTube`, and it owns the player's `WatchSession` through `PlaybackHistory` (`DefaultPlaybackHistory`,
  library §3.4): `player-ui` only forwards playback events to it.
- `features-public` (`video`, `channel`, `home`): like/dislike, subscribe, "Save to…", recommendations when signed in.
  The guest home keeps using `YouTubeSource.trending`.
- `player-ui`: creates a `WatchSession` per playback when signed in and history recording is enabled, and forwards
  position, pause, seek and stop.
- `security-tests`: reuses AC-3, AC-7, AC-8 and AC-9 as innertube's part of the §3.3 regression suite.

## 7. Resolved decisions

All proposals below were accepted by the coordinator on behalf of the user.

1. **Where does `AuthenticatedYouTube` live?** Options are `:data:youtube-api` (as plan §2 lists it) or a new
   `:data:youtube-account-api`. *Decision:* `:data:youtube-api`, as new files only. It reuses `PageToken`/`Page`/
   `ContentItem`, features already depend on that module, and the dependency rule holds. The only cost is touching a
   module that `youtube-newpipe` is creating now. That is handled by landing after it (§6) with additive files.
2. **New `AppError.AuthRequired` vs. reusing `Http(401)`/`Unknown`.** *Decision:* add `AuthRequired` with three
   reasons (§3.1). The UI needs to tell "show the sign-in prompt" apart from network errors without string matching.
   It is additive, but exhaustive `when`s need a new branch.
3. **Which account does a call use?** Options are an explicit `accountId` parameter or the active account.
   *Decision:* use the active account, snapshotted per call and pinned with `AuthAccountKey`, plus the post-response
   check (§3.3 lifecycle). Features never handle account IDs, and auth §7 decision 5 makes the active account the
   single identity. An explicit-account overload can be added later if multi-account UI needs it.
4. **Pre-flight token check.** `GoogleAuth` silently sends requests *without* a header when no token is available,
   and YouTube may answer 200 with guest content. *Decision:* keep the cheap pre-flight (cached token, no request)
   plus the post-response account check. This avoids changing the auth plugin. The alternative is a `RequireAuth`
   request attribute in `GoogleAuth` that fails the request instead of sending it bare. That is cleaner, but it
   changes the auth spec and PR #13. It could be a follow-up in `security-tests`.
5. **Playlist management scope.** *Decision:* MVP covers reading playlists, "Save to…" (add/remove), Watch Later and
   Liked. Adding to and removing from Watch Later stay in MVP scope (plan §7; AC-19). Creating, renaming, deleting and
   reordering playlists are deferred: they are uncommon on TV and each adds
   an endpoint and fixtures. They can be added to `AuthenticatedYouTube` later without breaking changes.
6. **History management (remove item, clear, pause).** *Decision:* out of scope for MVP. It is not in the plan §7
   description, and it is destructive and hard to test safely against a live account. Users can manage it on
   youtube.com. *Amended by [continue-watching](continue-watching.md) §7 decision 1 (user, 2026-12-01):* removing a
   **single** item is in scope (`removeFromHistory` with the item's history feedback token, continue-watching §3.2);
   clearing and pausing stay out.
7. **"Record watch history" toggle.** YouTube history writes are a privacy-relevant side effect of playback.
   *Decision:* this module stays stateless, and `settings-feature` adds a non-secret `AppSettings` key
   (`record_watch_history`, default **on** to match YouTube behaviour). `player-ui` checks it before
   `startWatchSession`.
8. **PoToken for authenticated TV-client calls.** *Decision:* not used. With OAuth the TV client's `browse`/`next`/
   `player` work without BotGuard tokens (SmartTube does this), and `player` is used only for `playbackTracking`. If
   recording shows `player` refusing without a PoToken, `startWatchSession` returns `Unavailable(BotCheck)`, and
   integrating `PoTokenProvider` is raised as a follow-up instead of being added silently.
9. **TV client version and browse IDs drift.** *Decision:* pin `TvClient.VERSION`/`USER_AGENT`, `TvClient.Player` and the browse IDs as
   source constants (like the OAuth client in auth §7.1). Update them only by release, after `liveSmokeTest` with the
   test account detects breakage. There is no remote configuration.
10. **Read progress as seconds.** TV responses expose a watched percentage, not a resume position. *Decision:*
    `WatchProgress.fraction` is authoritative and `position` is optional. Resume-from-position in the player uses the
    local `watch_history` (`:core:database`, owned by `player-ui`/`library`) first, then
    `fraction × duration` as a fallback.
11. **Fixture privacy.** Account feeds contain personal data. *Decision:* recording is allowed only with a dedicated
    test account (documented in the task's README section of the PR). The scrubber and the AC-31 scan are mandatory,
    and fixture budget is ≤ 5 MB gzipped.

## 8. Implementation notes

Changes and clarifications made by the implementation PR (allowed by §3 "minor shape changes" when recorded here):

1. **Synthetic fixtures.** No dedicated test account was available, so the fixtures under
   `data/youtube-innertube/src/jvmCommonTest/resources/fixtures/` are built from documented TVHTML5 response shapes
   (SmartTube/yt-dlp) by `data/youtube-innertube/tools/generate_synthetic_fixtures.py`. They contain no real account
   data; IDs are `synthVidNNN`, `UCx1Synthetic0Channel00N`, `PLsynthetic…`, and their `requestBodySha256` is `null`
   (replay matches on endpoint + key only, as specified). The endpoint table above is therefore **not yet confirmed
   by recording**. `recordFixtures` re-records the read-only scenarios; mutating scenarios (`actions`, `watch-later`)
   and edge cases (`player-*`) stay synthetic. Recording and `liveSmokeTest` are **pending** the owner's test account.
2. **`RequireAuth` follow-up** (§3.3 "Known race"): add a request attribute to `GoogleAuth` that fails a request when
   no token is available instead of sending it bare; then innertube sets it on every request. Owner: `auth` /
   `security-tests`.
3. **AC-1 build check.** The existing `verifyYouTubeApiIsolation` task in `build-logic` (wired into `check`) now also
   forbids `:data:youtube-innertube` and `:data:auth` for `:data:youtube-api`, `:data:youtube-testing` and
   `:feature:*`; `io.ktor:*` for `:data:youtube-api` and `:data:youtube-testing`; and `:data:youtube-newpipe`,
   `:core:database`, `:core:settings` and NewPipe for `:data:youtube-innertube` (the only `build-logic` change; §6
   expected none). **Deviation:** AC-1's "`:feature:*` do not resolve Ktor" cannot hold, not even for compile
   classpaths: `:core:ui` exposes Ktor's `HttpClient` type in its API for image loading (features-public §3.2, Coil's
   Ktor fetcher), and every feature depends on `:core:ui`. Features are still kept away from the authenticated
   client by the `:data:auth`/`:data:youtube-innertube` ban.
4. **`AppError.AuthRequired`.** Exhaustive `when`s over `AppError` are updated: `:core:ui` `Errors.kt`
   (`messageResource()`, one en/ru string per `AuthRequiredReason`: "sign in to continue", "sign in again", "sign-in
   unavailable without secure storage"), and `isRetryable` is false for `AuthRequired`, so `ErrorState` hides Retry
   (features-public AC-12 updated, covered by `:core:ui` `ErrorsTest`). `AppError.toUpdateError()` in `:data:updater`
   has an `else` and needs no change.
5. **Contract shape.** `createSignedIn`/`createSignedOut` are `suspend` extensions on `TestScope` (§3.4), and
   `FakeAuthenticatedYouTube` records watch-session calls as `WatchReport`s.
6. **Progress from feed tiles.** A live TV `next` response (checked on a device, 2026-12) carries
   `thumbnailOverlayResumePlaybackRenderer` only on related-video tiles, never for the requested video, so
   `videoState(video).progress` was always null and library resume never used the account's progress although Home
   and History cards showed it. `InnerTubeAuthenticatedYouTube` now remembers, in memory only, the `WatchProgress` of
   every video tile with progress returned by a feed (`browse` pages, home and recommendations), keyed by (account ID,
   video), at most 1 000 entries, oldest dropped first. A tile without progress changes nothing. `videoState` uses the
   response's own overlay when present, else the remembered progress of the same account. Nothing is persisted or
   logged. The entries of an account are dropped as soon as it is signed out or otherwise removed from
   `AuthRepository.accounts` (library §3.3): `InnerTubeFactory.create` takes an optional `scope` (the app scope in
   Koin) on which the instance observes `loadState`/`accounts` and, once `Loaded`, keeps only the listed accounts'
   entries; a feed answered for an account that is no longer listed is not remembered.
