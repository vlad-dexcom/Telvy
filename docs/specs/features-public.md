# Spec: features-public

Task `features-public` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `app-shells`
([spec](app-shells.md)), `designsystem` ([spec](designsystem.md)), `youtube-newpipe` ([spec](youtube-newpipe.md)),
`player-api` ([spec](player-api.md)), `player-media3` ([spec](player-media3.md)) and `player-mpv`
([spec](player-mpv.md)). It does **not** depend on `potoken`: the plan's §7 row lists it, but that task was
deprioritised, because NewPipeExtractor v0.27.1 never calls a PoToken provider (youtube-newpipe §7 decision 11).
Status: **accepted**. The coordinator decided on behalf of the user; decisions are in §7.

The task is too big for one PR. It ships as **five implementation PRs** (§4.0), each with its own AC group. Every
implementation PR must reference its `AC-n` IDs in test names or KDoc and in its description.

## 1. Goal

Replace the app-shells placeholder screens with the public, signed-out experience. It must work the same on
Android TV, Android phones/tablets and Desktop:

| Module | Screens and behaviour |
|---|---|
| `:feature:home` | Home: one row per public trending category (Live, Music, Gaming, Movies and trailers, Podcasts), with paging inside each row. |
| `:feature:search` | Search: a text field, debounced suggestions, local search history (add, remove one, clear all), filters (All/Videos/Channels/Playlists), paged results and the "Did you mean" correction. |
| `:feature:video` | Video details: title, channel, counts and date, expandable plain-text description, chapters, related items, and a **Play** button. Phone/Desktop reach it from a card; TV reaches it from the player overlay (§3.1, §7 decision 1). |
| `:feature:player-ui` | Full-window player: video surface, overlay with remote, keyboard, mouse and touch controls, seek bar, menus for quality, codec, audio track, speed and subtitles, subtitle cues drawn in Compose, AFR, re-resolve on `SourceExpired`, "Up next" autoplay, segment-skip prompt UI (provider hook only). |
| `:feature:channel` | Channel: header (avatar, banner, handle, subscribers, verified, description) and tabs Videos/Shorts/Live/Playlists, each paged. |
| `:feature:playlist` | Playlist: header, paged items, **Play all**, and playback in playlist context (next item). |
| `:core:ui` (new) | Shared feature UI: image loading with a host allow-list, video/channel/playlist cards, rows/grids, a generic pager, `AppError`/`PlayerError` messages, locale-aware formatters and player icons. |

Cross-cutting requirements (normative for every PR):

- **Strings**: every user-visible text and every `contentDescription` comes from `:core:resources` (en + ru, the
  `auth` §7 decision 9 convention). Adding a language stays a new `values-<lang>` directory, and that includes number
  abbreviations and the decimal separator (§3.2.5).
- **Focus**: D-pad and arrow-key focus uses only the designsystem FocusSystem (`dpadFocusGroup`, `dpadFocusTrap`,
  `initialFocus`, `focusHighlight`, `TelvyCard`/`TelvyButton`/`TelvyChip`). No screen implements its own key-to-focus
  mapping. One documented exception: the search field forwards Down to `FocusManager.moveFocus` (§3.5, PR-B). The player's key handling (§3.7.4) maps keys to **player commands**, not to focus moves.
- **Adaptive layouts**: every screen reads `LocalAdaptiveInfo` (device type, width class, `contentPadding` with TV
  overscan, `gridColumns`) and has a defined TV, phone (compact and expanded) and desktop layout (§3.9).
- **Dependency rule (plan §2)**: `:feature:*` main code depends only on `:core:*`, `:data:*-api` and `:player:api`.
  Test code may also use `:core:testing`, `:data:youtube-testing` and `:player:testing`. Implementations
  (`:data:youtube-newpipe`, `:player:media3`, `:player:mpv`, `:data:auth`) are wired only in `:app:*`. A build check
  enforces this (AC-1).

## 2. Out of scope

- Signed-in features: subscriptions, subscribe button, likes, Watch later, account history and recommendations
  (`innertube`, `library`). Channel and video screens show no subscribe or like actions.
- PoToken and BotGuard (`potoken`). Nothing in this task references `PoTokenProvider`. `:app:shared` passes
  `UnavailablePoTokenProvider` to NewPipe (the youtube-newpipe default).
- SponsorBlock, Return YouTube Dislike and DeArrow data (`third-party`). The player wires `SegmentSkipper` to a
  `SegmentSkipSource` hook bound to "no segments" (§3.7.6), so `third-party` only adds a binding. Dislike counts and
  DeArrow titles are not shown.
- The settings screen (`settings-feature`). This task adds the `AppSettings` keys it reads (§3.3) and honours them.
  The UI for changing them comes later.
- Deep links (`ACTION_VIEW` filters, Desktop URL arguments). `MainActivity` keeps dropping intents (app-shells §7
  decision 4, §7 decision 9 here).
- Local watch progress, "Continue watching" and resume. The `watch_history` table stays unused (§7 decision 8).
- A persistent user queue (`queue_item`, "Add to queue"). Playlist context comes only from `PlayerRoute.playlistId`
  (§7 decision 10).
- Comments, live chat, subtitle translation, downloads, background audio, mobile PiP, casting, voice search (P2/P3; voice search: [voice-search](voice-search.md)).
- Manual live quality (player-api §7 decision 6). The quality and codec menus are hidden for live items.
- Opening external links. Description URLs are shown as text and are not clickable (§3.6, §5 row 3.7).
- Roborazzi or golden screenshots (designsystem §7 decision 2). UI tests use semantics and focus assertions.

## 3. Public interfaces

Signatures are normative for names and semantics. Minor shape changes (extra default parameters, helpers) are
allowed if this spec is updated in the same PR. All modules use `explicitApi()` and the `telvy.kmp.library` +
`telvy.compose` conventions. Shared code goes in `commonMain`. JVM-only helpers (Android + Desktop) go in
`jvmCommonMain`.

### 3.1 Navigation (`:core:navigation`, additive)

```kotlin
package tv.telvy.core.navigation

// IDs are carried as String (navigation-compose has no NavType for value classes); the destination validates them
// with VideoId/ChannelId/PlaylistId.parseOrNull and shows a "not found" error for invalid input (AC-6).
@Serializable public data class VideoRoute(val videoId: String)
@Serializable public data class PlayerRoute(
    val videoId: String,
    val playlistId: String? = null,     // playlist context for "next" (PR-D)
    val startPositionMs: Long = 0,      // chapter / "play from here"; clamped to [0, duration]
)
@Serializable public data class ChannelRoute(val channelId: String)
@Serializable public data class PlaylistRoute(val playlistId: String)

/** True for destinations drawn without top-level navigation chrome (currently PlayerRoute). */
public fun NavDestination?.isFullWindow(): Boolean

/** Autoplay/"next": navigates to [route], replacing the current PlayerRoute entry (the back stack does not grow). */
public fun NavController.replacePlayer(route: PlayerRoute)

/**
 * Video card selection (§7 decision 1). [directToPlayer] = true (TV): opens PlayerRoute(videoId) via openPlayer;
 * false (Phone/Desktop): navigates to VideoRoute(videoId).
 */
public fun NavController.openVideo(videoId: String, directToPlayer: Boolean)

/**
 * Opens [route] keeping at most one PlayerRoute on the back stack. If the PlayerRoute directly below the current
 * entry has the same videoId and route.startPositionMs == 0, pops back to it (playback resumes where it was).
 * Otherwise any PlayerRoute on the stack is popped (inclusive) and [route] is pushed.
 */
public fun NavController.openPlayer(route: PlayerRoute)

// Argument validation (PR-A, review): destinations use these instead of parsing route strings themselves.
public fun VideoRoute.videoIdOrNull(): VideoId?
public fun PlayerRoute.videoIdOrNull(): VideoId?
public fun PlayerRoute.playlistIdOrNull(): PlaylistId?   // null when absent or invalid (an invalid context only disables "next")
public val PlayerRoute.startPosition: Duration           // startPositionMs clamped to ≥ 0; the player clamps to the duration
public fun ChannelRoute.channelIdOrNull(): ChannelId?
public fun PlaylistRoute.playlistIdOrNull(): PlaylistId?
```

`:core:navigation` gains an `api` dependency on `:core:model` for these (core → core).

Feature screens never see `NavController`. They expose typed callbacks (`onOpenVideo: (VideoId) -> Unit`, …), and
`:app:shared` maps them to routes (the `SignInScreen` pattern). `:app:shared` calls `openVideo(id, directToPlayer =
deviceType == DeviceType.Tv)` for every video card callback (home, search, related, channel and the
`onOpenVideo` of playlists without context), and `openPlayer` for every `onPlay`.

**Per-device video flow (§7 decision 1):**

- **TV**: card → player. From the overlay, **Details** opens `VideoRoute` above the player (description, chapters,
  related). Opening it pauses playback. Back returns to the player, which is still paused with the overlay visible.
  Play on the details screen of the same video goes back to that player (`openPlayer` rule above). A chapter or a
  related card replaces the player.
- **Phone and Desktop**: card → `VideoRoute` → Play → player. Back from the player returns to the details. The
  overlay has no Details button.

Navigation chrome (`TopLevelNavigation`) is shown only while the current destination is a top-level destination.
Detail routes (`Video`, `Channel`, `Playlist`) use the full content area. `PlayerRoute` is full-window (no chrome
and no `safeDrawingPadding`, so video runs edge to edge). Back behaves as in app-shells (system Back, Desktop `Esc`
via `EscapeToBack`), with the player's own Back rules in §3.7.4.

### 3.2 `:core:ui` (new module, package `tv.telvy.core.ui`)

Depends on `:core:designsystem` (api), `:core:resources` (api), `:core:model`, `:core:common`, Coil 3
(`coil-compose`, `coil-network-ktor3`) and Ktor core (the `HttpClient` type only). No `data/*`, `player/*` or
`feature/*` dependencies, so it is a valid `core` module under plan §2.

#### 3.2.1 Images

```kotlin
/** Decides whether an image URL may be fetched. Fail-closed. */
public fun interface ImageUrlPolicy { public fun isAllowed(url: String): Boolean }

/**
 * https only, no user info, default port; host == or *.ytimg.com, == or *.ggpht.com, or exactly
 * (yt|lh)<digit>.googleusercontent.com. Other googleusercontent.com hosts are rejected: that domain also serves
 * arbitrary user content (Cloud Storage, Sites, App Engine sandboxes), so a wildcard would not be an allow-list.
 */
public object YouTubeImagePolicy : ImageUrlPolicy

/**
 * Coil ImageLoader for the whole app (installed by :app:shared via setSingletonImageLoaderFactory).
 * [httpClient] must be a plain core:network client (HTTPS-only, no auth plugin, no cookies).
 * Requests rejected by [policy] fail before any network I/O. Memory cache 20 % of the app heap;
 * disk cache [diskCacheDir] (Android: cacheDir/images, Desktop: AppDirectories.cacheDir/images — added to
 * core:common by PR-A, core-modules §3.1) capped at 128 MiB,
 * or none if null. Bitmap decoders only (no SVG/GIF/video-frame decoders).
 */
// The policy is enforced on every request the client sends, including each redirect hop (PR-A review): a redirect
// from an allowed host to a rejected one fails without requesting it (AC-4).
public fun createTelvyImageLoader(
    context: PlatformContext,
    httpClient: HttpClient,
    diskCacheDir: okio.Path?,
    policy: ImageUrlPolicy = YouTubeImagePolicy,
): ImageLoader

/** Failure of a request rejected by the policy; the message never contains the URL. */
public class ImageUrlRejectedException : IllegalArgumentException

/**
 * Smallest thumbnail with width ≥ [widthPx] (else the largest). Ignores entries that neither [YouTubeImagePolicy] nor
 * DeArrowThumbnailPolicy (third-party §3.6.3) allows; the loader's policy still decides whether a DeArrow URL is fetched.
 */
public fun List<Thumbnail>.bestFor(widthPx: Int): Thumbnail?

/**
 * AsyncImage over bestFor(measured width). Placeholder: surfaceVariant box (on TV only until the image is loaded,
 * tv-performance AC-33). No crossfade on TV.
 * [fallback] (third-party §3.6.3) is shown if loading [thumbnails] fails (e.g. HTTP 204 from DeArrow).
 */
@Composable public fun TelvyImage(
    thumbnails: List<Thumbnail>, contentDescription: String?, modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop, shape: Shape = RectangleShape,
    fallback: List<Thumbnail> = emptyList(),
)
```

Video branding (third-party §3.6.3): `VideoBranding(title, thumbnail)`, `VideoBrandingProvider` (+ `None`),
`LocalVideoBranding` (default `None`, provided over DeArrow by `TelvyApp`) and `DeArrowThumbnailPolicy` (https, host
exactly `dearrow-thumb.ajay.app`, default port, path exactly `/api/v1/getThumbnail`). `VideoCard`, the `VideoScreen`
header and the player overlay show `branding.title ?: video.title` and `branding.thumbnail` (with
`fallback = video.thumbnails`) or else `video.thumbnails`; the YouTube values are shown until the branding arrives.

#### 3.2.2 Cards and collections

```kotlin
/**
 * TelvyCard: 16:9 thumbnail with duration or LIVE badge, title (2 lines), channel name, "views · date" line. Title,
 * thumbnail and content description follow LocalVideoBranding (§3.2.1, third-party §3.6.3).
 * library §3.5: [progress] draws a watched-progress bar along the bottom of the thumbnail (clamped to 0..1, not drawn
 * when null or 0) and adds `library_watched_percent` to the content description.
 */
@Composable public fun VideoCard(video: Video, onClick: () -> Unit, modifier: Modifier = Modifier,
                                 progress: Float? = null)
/** Round avatar, name, subscriber count (+ optional description/video count line). */
@Composable public fun ChannelCard(channel: Channel, onClick: () -> Unit, modifier: Modifier = Modifier,
                                   subtitle: String? = null)
/** Thumbnail (`Playlist.thumbnails`, switched from the placeholder box by PR-B) with video-count badge, title, owner. */
@Composable public fun PlaylistCard(playlist: Playlist, onClick: () -> Unit, modifier: Modifier = Modifier)

/**
 * Titled horizontal LazyRow wrapped in dpadFocusGroup(restoreFocus = true). Card width = LocalAdaptiveInfo.minCardWidth.
 * Calls [onLoadMore] when the last 3 items become visible and [state] can load more. Shows TelvyLoading or an
 * inline error item with Retry at the end. Its LazyListState and last focused key are saved (rememberSaveable)
 * so returning from a detail route restores scroll and focus (AC-10). Focus is restored only while no other row/grid
 * holds focus, so a row scrolled back into view (LazyColumn) never steals it. Lazy keys are `key(item).toString()`
 * (Android saves them in a Bundle; `VideoId` is not Bundle-able).
 */
@Composable public fun <T> ContentRow(
    title: String, state: PagedList<T>, key: (T) -> Any, onLoadMore: () -> Unit, onRetry: () -> Unit,
    modifier: Modifier = Modifier, item: @Composable (T) -> Unit,
)

/** Vertical LazyVerticalGrid with columns = LocalAdaptiveInfo.gridColumns(width); same paging/error/focus rules. */
@Composable public fun <T> ContentGrid(
    state: PagedList<T>, key: (T) -> Any, onLoadMore: () -> Unit, onRetry: () -> Unit,
    modifier: Modifier = Modifier, header: (@Composable () -> Unit)? = null, item: @Composable (T) -> Unit,
)
```

#### 3.2.3 Paging (no Compose dependency)

```kotlin
public data class PagedList<out T>(
    val items: List<T>,
    val isLoading: Boolean,
    val error: AppError?,          // error of the last load; items loaded so far are kept
    val endReached: Boolean,
) { public val canLoadMore: Boolean get() = !isLoading && error == null && !endReached
    public companion object { public fun <T> initial(): PagedList<T> } }

public data class PageResult<out T, out C>(val items: List<T>, val next: C?)

/**
 * Sequential pager over an opaque cursor [C] (features use PageToken). One load at a time; loadNext() while loading
 * is ignored; refresh() cancels an in-flight load and starts from the first page. Items are de-duplicated by [key]
 * across pages (YouTube continuations sometimes repeat items). CancellationException is never stored as error.
 */
public class Pager<T, C>(
    scope: CoroutineScope,
    key: (T) -> Any,
    load: suspend (cursor: C?) -> AppResult<PageResult<T, C>>,
) {
    public val state: StateFlow<PagedList<T>>
    public fun loadNext()
    public fun retry()      // repeats the failed load with the same cursor
    public fun refresh()
}
```

#### 3.2.4 Errors

```kotlin
/** Localized title/body for an AppError (one string per AppError type and per UnavailableReason). Never shows
 *  AppError.message (it is developer text, possibly English, possibly technical). */
@Composable public fun AppError.localizedMessage(): String
/** TelvyError with localizedMessage(); Retry hidden for non-retryable errors (Unavailable except BotCheck,
 *  AuthRequired — added by the innertube PR). */
@Composable public fun ErrorState(error: AppError, onRetry: () -> Unit, modifier: Modifier = Modifier)
public val AppError.isRetryable: Boolean
/** Route-argument guard (AC-6): content for a valid value, else ErrorState(Unavailable(NotFound)) without Retry. */
@Composable public fun <T : Any> ValidArgument(value: T?, modifier: Modifier = Modifier, content: @Composable (T) -> Unit)
```

`PlayerError.localizedMessage()` is **not** in `:core:ui`: `PlayerError` lives in `:player:api`, and `:core:ui` must
not depend on `player/*` (above, plan §2). It moves to `:feature:player-ui` (PR-C, §3.7), with its `error_player_*`
strings added there. (PR-A change.)

#### 3.2.5 Formatting (pure, unit-tested; locale-aware via resources)

```kotlin
public object TelvyFormat {
    /** "4:05", "12:34", "1:02:03"; null/negative → "". */
    public fun duration(d: Duration?): String
}
/** Locale data loaded from :core:resources (decimal separator, K/M/B suffix patterns), so a new language needs
 *  only strings. Thresholds: < 1 000 exact with grouping; then 1 decimal below 10 units ("1.2K", "1,2 тыс."),
 *  no decimals from 10 units ("12K", "12 тыс."), never rounding up into the next unit wrongly (999 999 → "999K"). */
@Composable public fun rememberCountFormatter(): CountFormatter
public class CountFormatter internal constructor(/* resource values */) {
    public fun compact(n: Long): String
}
/** "1.2M views" / "1,2 млн просмотров" (plural chosen by the exact n), "12K subscribers", "3 days ago" (minutes,
 *  hours, days, weeks, months, years; under one minute → "Just now" (`time_just_now`); future/unknown instant →
 *  ""), "Streamed live"/"LIVE". */
@Composable public fun viewCountText(n: Long?): String
@Composable public fun subscriberCountText(n: Long?): String
@Composable public fun relativeTimeText(instant: Instant?, now: Instant): String
/** Language display name in the UI locale (java.util.Locale on both JVM targets); unknown tag → the tag itself. */
public expect fun displayLanguageName(tag: String, uiLanguage: String): String
```

#### 3.2.6 Icons

`TelvyIcons` (internal to `:core:ui` plus a public `enum class TelvyIcon` and `@Composable fun TelvyIcon(icon:
TelvyIcon, contentDescription: String?, modifier, size: Dp = 24.dp, tint: Color = onSurface)`): play, pause, replay 10, forward 10, skip next, settings, subtitles, audio track, speed, quality,
fullscreen, fullscreen exit, picture-in-picture, search, history, close, clear. They are hand-written `ImageVector`s
(path data from Material Symbols, Apache-2.0, attribution in `NOTICE`). No icon artifact is added (§7 decision 5).

### 3.3 Settings keys (`:core:settings` `AppSettings`, additive)

| Key | Type, default | Read by |
|---|---|---|
| `SearchSuggestionsEnabled` | Boolean, `true` | search: no suggestion requests when false (privacy, youtube-newpipe §5 row 3.9) |
| `SearchHistoryEnabled` | Boolean, `true` | search: nothing written when false; existing entries still shown and clearable |
| `PreferredMaxHeight` | Int, `0` (= no cap) | player: `VideoQualityPreference.Auto(maxHeight)` |
| `PreferredAudioLanguage` | String, `""` (= track default) | player: `AudioPreference.Language` |
| `SubtitleLanguage` | String, `""` (= off) | player: `SubtitlePreference.Language` |
| `AfrEnabled` | Boolean, `false` | player: `AfrSettings.enabled` |
| `AfrPauseMs` | Int, `0` | player: `AfrSettings.pauseDuringSwitch` |
| `AutoplayNext` | Boolean, `true` | player: "Up next" |

Existing keys used: `PlaybackSpeed` (invalid → 1.0), `PreferredCodec` (`"auto"` or `VideoCodec.name`, anything else →
`Auto`). Menu choices in the player apply to the current session only and are not written back (§7 decision 7).

### 3.4 Home (`:feature:home`, package `tv.telvy.feature.home`)

> Since [home-personalized](home-personalized.md) (PR-H2), `HomeViewModel` also takes the `auth`/`youtube` resolvers,
> `HomeUiState` gained `accountLoading`, `personal` and `notice`, and `HomeScreen` gained `onOpenChannel`,
> `onOpenPlaylist` and `onSignIn` (home-personalized §3.4). The trending sections below are what a guest sees, and
> what a signed-in user sees when the personal feed falls back; their behaviour is unchanged, except that Live and
> Music load when the public Home is first shown rather than on creation.

```kotlin
public data class HomeSection(val category: TrendingCategory, val items: PagedList<Video>)
/** Visible sections in category order; hidden categories (below) are left out. */
public data class HomeUiState(val sections: List<HomeSection>)

public class HomeViewModel(
    source: YouTubeSource,
    categories: List<TrendingCategory> = DefaultCategories,
    /** Search query used when a category's chart is unusable (AC-14b); null = no fallback. Default: resources. */
    fallbackQuery: suspend (TrendingCategory) -> String? = ::localizedFallbackQuery,
) : ViewModel() {
    public val state: StateFlow<HomeUiState>
    /** Called when a section becomes visible; first call loads page 1, later calls load the next page. */
    public fun loadMore(category: TrendingCategory)
    public fun retry(category: TrendingCategory)
    public fun refresh()    // reloads every section loaded at least once, including hidden ones
    public companion object {
        /** Live and Music first (youtube-newpipe §7 decision 8), then Gaming, MoviesAndTrailers, Podcasts (§7 decision 2). */
        public val DefaultCategories: List<TrendingCategory>
    }
}

@Composable public fun HomeScreen(viewModel: HomeViewModel, onOpenVideo: (VideoId) -> Unit,
                                  modifier: Modifier = Modifier)
```

Live and Music load on creation. The other sections load when their row first becomes visible. A failing section
shows an inline error with Retry and does not affect the other sections.

**Hidden categories (PR-B).** The youtube-newpipe implementation found that NewPipe v0.27.1 returns no items for
`trending_music`/`trending_movies_and_shows` and cannot parse `trending_podcasts_episodes` (youtube-newpipe §8.4).
So that Home never shows empty or permanently broken rows, a category whose **first** page is empty, or fails with an
error that retrying cannot fix (`AppError.Parsing`, or `Unavailable` other than `BotCheck`, i.e. `!isRetryable`), and
whose search fallback (below, AC-14b) does not help either, is removed from `HomeUiState.sections`; `loadMore` ignores it. Transient errors (`Network`, `Http`, `Unknown`, `BotCheck`,
…) keep the row with the inline error and Retry (AC-14). `refresh()` also re-checks hidden categories, so a chart that
YouTube fills again comes back. It is reachable at any time: a **Refresh** button (`action_refresh`) ends the row
list, and when no section is left Home shows a localized empty state (`home_empty`) with the same action. A new app
start (new `HomeViewModel`) checks every category again. The order stays `DefaultCategories` (Live and Music first). TV overscan comes from
the app's content padding: for Home, `TelvyApp` passes it to `HomeScreen(contentPadding = …)`, which pads its
foreground (tv-home-hero §3.5). On every device type a Continue watching row (unfinished videos of the current
identity) is the first row when non-empty ([continue-watching](continue-watching.md) §3.5); the tv-home-hero hero is
removed.

**Search fallback (AC-14b, Home trending fix).** A live probe (2026-11-30, NewPipe v0.27.1, still the latest release)
gave Live 8 videos, Gaming 50, Music 0, Movies and trailers 0 and Podcasts `Parsing`, so with hiding alone Home shows
only two rows. Before hiding a category, the section tries a fixed, localized search instead:
`source.search(query, SearchFilter.Videos)` with the query from `fallbackQuery(category)`. The default reads
`core/resources` strings, resolved at load time in the app language:

| Category | Resource | English | Russian |
|---|---|---|---|
| Music | `home_fallback_query_music` | popular music | популярная музыка |
| Gaming | `home_fallback_query_gaming` | gaming | игры |
| MoviesAndTrailers | `home_fallback_query_movies` | official movie trailers | официальные трейлеры фильмов |
| Podcasts | `home_fallback_query_podcasts` | podcast full episode | подкаст полный выпуск |
| Live | — (search cannot guarantee live streams) | | |

Only `ContentItem.VideoItem`s are kept (search may mix in channels and playlists), and the row pages through
`search(query, Videos, next)`. The row keeps its category title and position; the UI does not distinguish it. The
fallback result is judged like a chart: a first page without videos, `Parsing` or non-retryable `Unavailable` hides
the category (AC-14a); a transient error keeps the row with Retry, and Retry or `refresh()` start again from the
chart, so a chart that YouTube fills again replaces the search row. A category whose chart fails transiently does
not fall back (the chart is expected to come back with Retry). No new API, setting or dependency.

### 3.5 Search (`:feature:search`, package `tv.telvy.feature.search`)

```kotlin
public interface SearchHistoryRepository {
    /** Most recent first; at most [limit]. */
    public fun observe(limit: Int = 20): Flow<List<String>>
    public suspend fun add(query: String)        // upsert with Clock.now(); the table keeps the latest 100
    public suspend fun remove(query: String)
    public suspend fun clear()
}
/** SQLDelight search_history from :core:database; all I/O on DispatcherProvider.io. */
public class DatabaseSearchHistoryRepository(db: TelvyDatabase, clock: Clock, dispatchers: DispatcherProvider)
    : SearchHistoryRepository

public data class SearchCorrection(val text: String, val isCorrected: Boolean)  // "Showing results for" vs "Did you mean"
public data class SearchUiState(
    val query: String,
    val filter: SearchFilter,
    val suggestions: List<String>,     // empty when disabled, failed, or query blank
    val history: List<String>,         // filtered by the query prefix (case-insensitive)
    val submittedQuery: String?,
    val results: PagedList<ContentItem>?,   // null before the first submit
    val correction: SearchCorrection?,
)

public class SearchViewModel(
    source: YouTubeSource, history: SearchHistoryRepository, settings: Settings,
) : ViewModel() {
    public val state: StateFlow<SearchUiState>
    public fun onQueryChange(query: String)
    public fun submit(query: String = state.value.query)
    public fun setFilter(filter: SearchFilter)    // re-runs the submitted query
    public fun loadMore()
    public fun retry()
    public fun removeFromHistory(query: String)
    public fun clearHistory()
    public companion object {
        public val SuggestionDebounce: Duration   // 300 ms
        public const val MAX_QUERY_LENGTH: Int = 200
    }
}

@Composable public fun SearchScreen(
    viewModel: SearchViewModel, onOpenVideo: (VideoId) -> Unit, onOpenChannel: (ChannelId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit, modifier: Modifier = Modifier,
)
```

Rules:

- The query is normalized (trimmed, whitespace collapsed, truncated to `MAX_QUERY_LENGTH`). A blank query is not
  submitted.
- Suggestions are requested only when the setting is enabled and the normalized query is non-blank, after
  `SuggestionDebounce` of no typing. A newer keystroke cancels the stale request. A failure gives an empty list,
  never an error state.
- The search text is never logged. `Log` calls in this module carry the error type only. `SearchUiState.toString()`
  omits the query, submitted query, suggestions and history (counts only), so the state cannot leak them either
  (PR-B).
- Correction: if `isCorrected`, the screen shows "Showing results for X", otherwise "Did you mean X?". Selecting it
  submits X.
- TV: the text field opens the system IME. Enter/Search on the IME submits. Down from the field moves to
  suggestions/history, then filters, then results (designsystem `dpadNavigation`). The field has `initialFocus` on
  TV and Desktop when there are no results yet. The Down targets are focus properties chosen from what is composed:
  the field's `down` is the first suggestion/history entry if that list is shown, else the selected filter chip if
  the chips are shown; the last entry's `down` is the selected chip only when the chips are composed (on compact
  phones the list and the chips are never shown together). **Exception to §1 (PR-B):** a single-line Compose text
  field consumes Down (cursor to the end) before the root `dpadNavigation` sees it, so the field's
  `onPreviewKeyEvent` forwards Down to `FocusManager.moveFocus(Down)`, the same call `dpadNavigation` makes, and
  consumes the key only if focus moved. It names no target; the targets stay in focus properties.
- On Desktop, `Esc` does not leave Search while the query field is focused (app-shells AC-8 text-field rule).
- Compact phones show the suggestion/history list until a query is submitted and while the field text differs from
  the submitted query; otherwise the filters and results. A submitted query with no results shows `search_no_results`.

### 3.6 Video details (`:feature:video`, package `tv.telvy.feature.video`)

```kotlin
public sealed interface VideoUiState {
    public data object Loading : VideoUiState
    public data class Error(val error: AppError) : VideoUiState
    public data class Content(
        val details: VideoDetails,
        val related: List<ContentItem>,
        val relatedError: AppError?,       // details still shown if only related failed
        val descriptionExpanded: Boolean,
        val votes: VideoVotes? = null,     // third-party §3.6.2: RYD estimate; null until loaded and on failure
    ) : VideoUiState
}

public class VideoViewModel(
    videoId: VideoId, source: YouTubeSource,
    dislikes: DislikeSource = DislikeSource.None,   // third-party §3.6.2
) : ViewModel() {
    public val state: StateFlow<VideoUiState>
    public fun retry()
    public fun retryRelated()
    public fun toggleDescription()
}

@Composable public fun VideoScreen(
    viewModel: VideoViewModel,
    onPlay: (VideoId, startPosition: Duration) -> Unit,
    onOpenVideo: (VideoId) -> Unit, onOpenChannel: (ChannelId) -> Unit, onOpenPlaylist: (PlaylistId) -> Unit,
    modifier: Modifier = Modifier,
)
```

- `videoDetails` and `related` run concurrently. The youtube-newpipe cache makes this one extraction.
- The description is plain text (`VideoDetails.description`). Collapsed it shows 3 lines. URLs are not clickable,
  no `UriHandler` is used, and nothing leaves the app (§5 row 3.7).
- Chapters are a focusable list. Selecting one calls `onPlay(id, chapter.start)`.
- Upcoming videos (`isUpcoming`) show a "Premieres soon" label instead of Play.
- Counts row (third-party §3.6.2): the YouTube like count (`video_likes`) and, when `votes != null`, the compact
  dislike count (`video_dislikes`) whose content description is `video_dislikes_estimate`. The dislike request runs
  concurrently with `videoDetails`/`related` and never delays or fails the screen. The title and header thumbnail
  follow `LocalVideoBranding` (§3.2.1).
- TV and Desktop: **Play** has `initialFocus`. On TV, Play returns to the player it was opened from (§3.1).

### 3.7 Player (`:feature:player-ui`, package `tv.telvy.feature.player`)

#### 3.7.1 Engine hook (bound by `:app:*`)

`:player:api` has no controller factory, and engines differ in how controllers are created (Media3 needs the
activity's main thread and `Window` for AFR, mpv needs a loaded runtime). The feature therefore declares a small
hook that the app implements (§7 decision 6):

```kotlin
public interface PlayerEngine {
    /** New controller per player screen; released by PlayerViewModel.onCleared on the main thread. */
    public fun createController(): PlayerController
    public val surfaceRenderer: VideoSurfaceRenderer
    /** DisplayFrameRateController on Android TV, NoOpFrameRateController elsewhere. */
    public val frameRateController: FrameRateController
    public val defaults: PlaybackDefaults
    /** Non-null only where PiP is enabled (Android TV in MVP, player-media3 §7 decision 6). */
    public val pictureInPicture: PictureInPictureControl? get() = null
    /** Desktop: window fullscreen; TV and phone: null (phones go immersive automatically, §3.10). */
    public val fullscreen: FullscreenControl? get() = null
}
public data class PlaybackDefaults(val allowSoftwareDecoding: Boolean, val preferHdr: Boolean)
public interface PictureInPictureControl { public val isSupported: Boolean; public fun enter(): Boolean }
public interface FullscreenControl { public val isFullscreen: StateFlow<Boolean>; public fun setFullscreen(value: Boolean) }

/** Used when no engine is available (engine not merged yet, mpv natives missing): every load → Error(UnsupportedFormat). */
public object UnavailablePlayerEngine : PlayerEngine

/** Segment hook; `:app:shared` binds SponsorBlock (third-party §3.6.1). None = SegmentProvider.None + empty actions. */
public interface SegmentSkipSource {
    public val provider: SegmentProvider
    public val actions: StateFlow<Map<SegmentCategory, SegmentAction>>
    /** Called by PlayerViewModel on SegmentEvent.Skipped and after skipSegment(). Default no-op. */
    public fun onSkipped(videoId: VideoId, segment: Segment) {}
    public companion object { public val None: SegmentSkipSource }
}
```

#### 3.7.2 State and ViewModel

```kotlin
public data class PlayerArgs(val videoId: VideoId, val playlistId: PlaylistId?, val startPosition: Duration)

public enum class PlayerMenu { Main, Quality, Codec, AudioTrack, Speed, Subtitles }

public sealed interface PlayerScreenError {
    public data class Resolve(val error: AppError) : PlayerScreenError      // videoDetails/streams failed
    public data class Playback(val error: PlayerError) : PlayerScreenError  // incl. SourceExpired after one re-resolve
    public data object EngineUnavailable : PlayerScreenError                // UnavailablePlayerEngine bound (AC-38; PR-C)
}

public data class UpNext(val video: Video, val countdown: Duration?)   // countdown null = shown, not counting;
                                                                      // toString() prints only the video ID (AC-40)

public data class PlayerUiState(
    val videoId: VideoId,
    val title: String?,
    val channel: ChannelRef?,
    val player: PlayerState,                 // mirrored from PlayerController.state
                                             // (progress: PlayerViewModel.progress, tv-performance F3)
    val cues: List<SubtitleCue>,
    val overlayVisible: Boolean,
    val menu: PlayerMenu?,
    val segments: List<Segment>,             // timeline markers
    val segmentPrompt: Segment?,             // "Skip" button for SegmentEvent.Prompt
    val upNext: UpNext?,
    val error: PlayerScreenError?,
    val isResolving: Boolean,
    val hasNext: Boolean = false,            // a next video exists: overlay "next" button, Media Next (PR-C)
    val skipped: Segment? = null,            // transient "Skipped: <category>" after SegmentEvent.Skipped (PR-C)
    val resumedFrom: Duration? = null,       // library §3.7: resume position; shows "Start over" while non-null
    val chapters: List<Chapter> = emptyList(), // player-overlay-restyle §3.2: sanitised chapters for the seek bar
)

public class PlayerViewModel(
    args: PlayerArgs,
    source: YouTubeSource,
    engine: PlayerEngine,
    settings: Settings,
    segments: SegmentSkipSource,
    clock: Clock,
    history: PlaybackHistory = PlaybackHistory.None,   // library §3.7 (PR-L2)
) : ViewModel() {
    public val controller: PlayerController            // for VideoSurface
    public val state: StateFlow<PlayerUiState>
    public val progress: StateFlow<PlaybackProgress>   // controller progress, apart from state (tv-performance F3)
    public fun onUserActivity()                        // shows overlay, restarts auto-hide timer
    public fun hideOverlay()
    public fun togglePlayPause()
    public fun seekBy(offset: Duration)
    public fun seekTo(position: Duration)
    public fun openMenu(menu: PlayerMenu); public fun closeMenu()
    public fun selectQuality(preference: VideoQualityPreference)
    public fun selectCodec(preference: CodecPreference)
    public fun selectAudio(preference: AudioPreference)
    public fun selectSpeed(speed: Float)
    public fun selectSubtitles(preference: SubtitlePreference)
    public fun skipSegment()
    public fun startOver()                             // library §3.7: seek to 0, clear resumedFrom
    public fun playUpNext(); public fun cancelUpNext()
    public fun retry()
    /** Result for the screen: navigate to this route (replacing the player) when autoplay fires. */
    public val navigateTo: SharedFlow<PlayerRoute>
    public companion object {
        public val OverlayTimeout: Duration          // 5 s
        public val SeekStep: Duration                // 10 s
        public val UpNextCountdown: Duration         // 5 s
        public val Speeds: List<Float>               // 0.25, 0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, 2.5, 3, 4 (player-api §7 decision 9)
    }
}

@Composable public fun PlayerScreen(viewModel: PlayerViewModel, surfaceRenderer: VideoSurfaceRenderer,
                                    onNavigate: (PlayerRoute) -> Unit, onOpenChannel: (ChannelId) -> Unit,
                                    onBack: () -> Unit,
                                    modifier: Modifier = Modifier,   // first optional parameter (Compose lint; PR-C)
                                    /** Non-null on TV only (§3.1): the overlay's Details button; pauses first. */
                                    onOpenDetails: ((VideoId) -> Unit)? = null,
                                    /** From the bound PlayerEngine (AC-41; PR-C: the screen does not see the engine). */
                                    pictureInPicture: PictureInPictureControl? = null,
                                    fullscreen: FullscreenControl? = null)
```

PR-C notes: `PlayerError.localizedMessage()` is `internal` to `:feature:player-ui` (only the screen uses it). With
`UnavailablePlayerEngine` the VM makes no data request and shows `EngineUnavailable` (localized "player unavailable",
Back only), because `Playback(UnsupportedFormat)` would wrongly blame the video format.

#### 3.7.3 Playback flow (normative)

1. **Resolve**: `videoDetails(id)` and `streams(id)` run concurrently. Either failure gives
   `error = Resolve(error)` with Retry. On success the VM builds
   `PlaybackItem(id, streams, isLive = streams.isLive, MediaMetadata(title, channel.name, artworkUrl))`. The artwork
   is the `bestFor(1280)` thumbnail allowed by `YouTubeImagePolicy`, or null.
2. **Preferences** come from settings and `engine.defaults`:
   - quality: `Auto(maxHeight = PreferredMaxHeight.takeIf { it > 0 })`
   - codec: from `PreferredCodec`
   - `allowSoftwareDecoding` and `preferHdr`: from `defaults`
   - audio: `Language(PreferredAudioLanguage)` if non-blank, else `Default`
   - subtitles: `Language(SubtitleLanguage)` if non-blank, else `Off`
   - speed: `PlaybackSpeed`, or 1.0 if outside 0.25..4

   Then `controller.load(item, prefs, startPosition, playWhenReady = true)`. *library PR-L2:* with
   `startPosition == 0` and a non-live item, `startPosition` is `history.resumePosition(...)` (bounded by
   `PlaybackHistory.ResumeLookupTimeout` in the VM too), and playback is recorded through `PlaybackHistory`
   ([library §3.7](library.md)).
3. **AFR**: the VM creates `AutoFrameRate(controller, engine.frameRateController, afrSettings, viewModelScope)`.
   `afrSettings` maps `AfrEnabled` and `AfrPauseMs` to a `StateFlow<AfrSettings>`. It is closed in `onCleared`
   before `controller.release()`. Display-mode restore relies on `AutoFrameRate` (player-api §3.6).
4. **SourceExpired**: on `PlayerError.SourceExpired` the VM records `progress.position` and calls
   `streams(id, refresh = true)`, then `load(newItem, current preferences, startPosition = position,
   playWhenReady = previous playWhenReady)`. If another `SourceExpired` arrives within 30 s of that reload, or the
   refresh fails, the VM shows `error = Playback(SourceExpired)` with Retry and does not loop. Retry repeats the
   refresh.
5. **Proactive refresh**: when `togglePlayPause()` resumes and `StreamInfo.expiresAt` is within 60 s of
   `clock.now()`, the VM first refreshes as in step 4 and does not send a play command to the stale item.
6. **Menus** call the matching `PlayerController.set*` method. They change `state.preferences` for this session
   only (§3.3). Quality and codec menus are hidden for live items and when only one choice exists.
7. **End of item**: on `ItemEnded`, if `AutoplayNext` is on and a next video exists, the VM sets
   `upNext.countdown = UpNextCountdown` and emits `navigateTo(PlayerRoute(next))` when it reaches zero. Any user
   input cancels the countdown (the card stays, countdown `null`). The next video is the next item of the playlist
   (PR-D, via `playlistItems` paging) or else the first `VideoItem` of `related(id)`. The app navigates with
   `replacePlayer`.
8. **Segments**: `SegmentSkipper(controller, segments.provider, segments.actions, viewModelScope)`.
   `SegmentEvent.Prompt` sets `segmentPrompt` (cleared when the position leaves it). `Skipped` shows a transient
   localized "Skipped: <category>" message.
9. **Lifecycle**: `onCleared` closes `SegmentSkipper` and `AutoFrameRate`, then calls `controller.release()` on the
   main dispatcher. When the screen leaves composition but the VM survives (configuration change, or `VideoRoute`
   pushed above it on TV), the VM stays alive. Playback continues on a configuration change. Opening Details pauses
   it first (§3.1): `pauseForDetails()` = `pause()` plus `cancelUpNext()`, so nothing plays or navigates under the
   details screen. `pause()` (Details, Media Pause) only pauses: unlike `togglePlayPause()` it never replays an
   ended item, and it stops an "Up next" countdown like any user input.

#### 3.7.4 Input (normative; the same keys work on TV remotes and Desktop keyboards)

| Input | Overlay hidden | Overlay visible (no menu) | Menu open |
|---|---|---|---|
| Center / Enter | show overlay, focus play/pause | activate focused control | select item |
| Left / Right | `seekBy(∓SeekStep)` and show the seek bar briefly (a hold scrubs, [progressive-seek](progressive-seek.md) §3.3) | move focus (FocusSystem) | move focus |
| Up / Down | show overlay | move focus; Down from the controls row focuses the seek bar row | move focus inside the trapped menu |
| Back / `Esc` (on KeyUp after its KeyDown; auto-repeat ignored) | leave the player (`onBack`) | hide overlay | close menu (submenu → Main → closed) |
| Media Play/Pause, Play, Pause, Space, `K` | `togglePlayPause`/play/`pause()` | same | same |
| Media Fast-forward / Rewind, `L` / `J` | `seekBy(±SeekStep)` (a hold scrubs, [progressive-seek](progressive-seek.md) §3.3) | same | ignored |
| Media Next | `playUpNext()` if a next video exists | same | ignored |
| `F` (Desktop), fullscreen button | toggle `FullscreenControl` | same | ignored |
| Touch tap | toggle overlay | toggle overlay (outside controls) | close menu (outside) |
| Touch double-tap left/right third | `seekBy(∓SeekStep)` | same | — |
| Mouse move | show overlay | restart timer | — |

The overlay auto-hides after `OverlayTimeout` without input, but only while playing and no menu is open. The
overlay is a `dpadFocusGroup`. A menu uses `dpadFocusTrap(Up, Down, Left, Right)` with `initialFocus` on the
selected entry. On TV the overlay opens with focus on play/pause. Key handlers consume only the keys in the table,
so other keys still reach the FocusSystem.

*Amended by [progressive-seek](progressive-seek.md):* a seek key (Left/Right where they seek, Fast-forward/Rewind, `L`/`J`) seeks on release. A
tap still sends one `seekBy(±SeekStep)`; a hold moves a preview with an accelerating step and sends one `seekTo` on
release. Auto-repeats never seek. Live items keep one `seekBy` per press.

#### 3.7.5 Overlay, menus and cues

- **Overlay** (look: [player-overlay-restyle](player-overlay-restyle.md) §3.3): one warm gradient scrim
  (`colors.scrim` at the top and bottom edges, clear between the panels; no blur). Top: title (`LocalVideoBranding`
  title once it arrives, third-party §3.6.3) and channel. Bottom: a large gold circular play/pause, Start over (skip-to-start icon),
  −10 s, +10 s, next (when available), **Details** (when `onOpenDetails` is non-null, i.e. TV: pauses, then opens
  `VideoRoute` with description, chapters and related), then at the end settings, subtitles, PiP and fullscreen
  when the hooks are non-null (round icon buttons). Under it the chapter/time line (current chapter title, LIVE
  badge for live items, time label "position / duration", duration hidden for live), the seek bar (buffered range,
  SponsorBlock segments, chapter markers, thumb; thicker while focused) and on TV a non-focusable key-hint bar. On
  Phone −10 s / play / +10 s are centred over the video, settings is top-end and subtitles/PiP/fullscreen sit at
  the end of the chapter/time line.
- **Main menu** rows: Quality, Codec, Audio track, Speed, Subtitles. Each row shows its current value.
  - Quality labels: `"{height}p"`, plus fps when > 30, plus `" HDR"`, plus "Auto (current)".
  - Codec labels: "AV1", "VP9", "H.264", "Auto".
  - Audio labels: `displayName ?: displayLanguageName(language) ?: localized "Track N"`, with a "(default)"
    suffix.
  - Speed labels: localized decimal with "×".
  - Subtitle labels: language name, with an "(auto-generated)" suffix, plus "Off".
  - The TV/Desktop menu is a side panel, the phone menu a bottom sheet (player-overlay-restyle §3.7): rows with
    the current value and a chevron in Main, a back header and ✓ on the selected entry in submenus.
- **Cues** (player-api §7 decision 7): `controller.cues` is drawn bottom-center as `TelvyText` on `colors.scrim`,
  `titleLarge` on TV and `bodyLarge` otherwise, at most 3 lines, placed above the measured bottom panel, prompts and
  menus while they are visible (player-overlay-restyle §3.9). Cue text is plain text and is not parsed as markup. Cues have `liveRegion = Polite` semantics.
- **Loading/Buffering** shows `TelvyLoading` over the video. **Error** shows `ErrorState` over a black background
  with Retry and Back.

#### 3.7.6 Settings and segment wiring summary

The VM reads only the §3.3 keys. Segment skipping is fully implemented against `SegmentSkipSource`; `:app:shared`
binds `SponsorBlockSegmentSkipSource` (third-party §3.6.1, replacing the earlier `None` binding of §7 decision 11).

### 3.8 Channel and playlist

```kotlin
// :feature:channel, package tv.telvy.feature.channel
public data class ChannelUiState(
    val header: LoadState<ChannelDetails>,
    val selectedTab: ChannelTab?,                          // first of details.tabs once loaded
    val tabs: Map<ChannelTab, PagedList<ContentItem>>,     // loaded lazily on first selection
)
public sealed interface LoadState<out T> {
    public data object Loading : LoadState<Nothing>
    public data class Loaded<T>(val value: T) : LoadState<T>
    public data class Failed(val error: AppError) : LoadState<Nothing>
}   // lives in :core:ui (shared by channel/playlist/video)
public class ChannelViewModel(channelId: ChannelId, source: YouTubeSource) : ViewModel() {
    public val state: StateFlow<ChannelUiState>
    public fun selectTab(tab: ChannelTab); public fun loadMore(); public fun retry()
}
@Composable public fun ChannelScreen(viewModel: ChannelViewModel, onOpenVideo: (VideoId) -> Unit,
                                     onOpenPlaylist: (PlaylistId) -> Unit, modifier: Modifier = Modifier)

// :feature:playlist, package tv.telvy.feature.playlist
public data class PlaylistUiState(
    val header: LoadState<PlaylistHeader>,
    val items: PagedList<Video>,
)
public data class PlaylistHeader(val playlist: Playlist, val description: String?)
public class PlaylistViewModel(playlistId: PlaylistId, source: YouTubeSource) : ViewModel() {
    public val state: StateFlow<PlaylistUiState>
    public fun loadMore(); public fun retry()
}
@Composable public fun PlaylistScreen(
    viewModel: PlaylistViewModel,
    onPlay: (VideoId, PlaylistId) -> Unit,          // Play all (first item) and item click
    onOpenChannel: (ChannelId) -> Unit, modifier: Modifier = Modifier,
)
```

Channel tabs (screens-restyle §3.7, S2): the tab row is the shared `TelvyTabs`; a tab is selected on Enter/click
only, never by moving focus onto it (as before with the chips; now formalised, screens-restyle AC-32). The playlist
items show their 1-based position before each card.

Playlist context in the player (PR-D): with `PlayerArgs.playlistId` set, the player keeps a `PlaylistCursor`
(internal) that pages `playlist`/`playlistItems` until it finds the current `VideoId`. The next item is
`upNext.video`. At the end of the playlist it falls back to no autoplay (not to related). Mixes (`RD…`) work the same
way. (PR-D clarifications:) the "next" route keeps the context (`PlayerRoute(next, playlistId)`), so autoplay continues
through the playlist; a failed `playlist`/`playlistItems` request also gives no "next"; the cursor pages at most 20
pages looking for the current video, so an endless or very long list cannot keep the player loading.

### 3.9 Adaptive layouts (normative)

| Screen | TV | Phone compact (< 600 dp) | Phone medium/expanded, Desktop |
|---|---|---|---|
| Home | vertical list of `ContentRow`s, Continue watching first when non-empty (continue-watching §3.5); overscan padding; focus on the first card of the first row | same rows, smaller cards (`minCardWidth`) | same rows |
| Search | field on top, suggestion/history column on the left, results grid on the right | field, then a suggestions/history list replaced by the results grid after submit | field, two columns as TV |
| Video | two columns: details + Play on the left, related column on the right | single column: thumbnail, Play, details, description, chapters, related | two columns as TV |
| Player | full window, overlay, side-panel menus | full window, bottom-sheet menus, double-tap seek | full window, side-panel menus |
| Channel | header + tabs (`TelvyTabs`) + grid | collapsing header + tabs + grid | as TV |
| Playlist | header column on the left, item list on the right | header, then items | as TV |

### 3.10 Koin wiring (`:app:shared`)

`featuresModule` declares:

- `viewModel { HomeViewModel(get(), …) }` (resolvers: home-personalized §3.6), `SearchViewModel`, `viewModel { (id: VideoId) -> VideoViewModel(id, get()) }`,
  and likewise for `ChannelViewModel`, `PlaylistViewModel` and `PlayerViewModel(args, …)`;
- `single<SearchHistoryRepository> { DatabaseSearchHistoryRepository(...) }`;
- `single<SegmentSkipSource> { SegmentSkipSource.None }`;
- the Coil singleton loader from a dedicated plain `createHttpClient` (no auth) — not the `GoogleApiHttpClient`.
  PR-A binds that client as `HttpClient` qualified `ImageHttpClient` in `featuresModule`; the `ImageLoader` is bound
  in `platformModule()` (it needs the platform context and cache directory) and installed by `TelvyApp` with
  `setSingletonImageLoaderFactory`.

`YouTubeSource` comes from the youtube-newpipe wiring (§6.2): `youtubeModule` in `:app:shared` (PR-B), the single
binding shared by every feature PR. `PlayerEngine` is bound per platform:
`androidMain` uses Media3 (`MainActivity`-scoped holder for `Window`/`MediaSession`/PiP), `desktopMain` uses mpv
(`UnavailablePlayerEngine` when `MpvLoadResult.Unavailable`).

PR-C/PR-E (Android) wiring: `:app:shared` `androidMain` has `public class PlayerActivityHolder` (bound in Koin) with
`attach(activity)`/`detach(activity)` (called from `MainActivity.onCreate`/`onDestroy`),
`onPictureInPictureModeChanged(Boolean)` and `onUserLeaveHint()` (API 28–30 enter PiP while playing). Each controller
the Media3 engine creates gets a `Media3MediaSession` and, on TV, a `PictureInPictureHelper`; both are closed when
that controller is released and rebuilt when a re-created activity (locale, font scale) is attached while it lives.
`TelvyApp` reports whether a `PlayerRoute` is the visible destination (`setPlayerVisible`); PiP auto-enter (API 31+)
and the API 28–30 `onUserLeaveHint` entry are on only while it is and the controller is playing (`playWhenReady`,
`Ready`/`Buffering`), so Home on Details, on a paused player or outside the player never enters PiP. On phones the
holder hides the system bars (transient on swipe) while a `PlayerRoute` is visible (§7 decision 12). AFR uses a
holder-backed `FrameRateController` that forwards to a `DisplayFrameRateController` on the currently attached window
(TV only), so a surviving `PlayerViewModel` never drives a destroyed window. `MainActivity` declares `supportsPictureInPicture` and
`resizeableActivity`; the merged manifest drops Media3's exported `BluetoothValidationActivity` (no
`MediaSessionService`; added to `ManifestSecurityRules.RemovedComponents`) and `WAKE_LOCK` (no ExoPlayer wake mode), and
`foss` drops `ACCESS_NETWORK_STATE` (Media3 then reports an unknown network type; `full` allows it for Firebase). *Amended by
remote-control ([spec](remote-control.md) AC-57):* `foss` keeps `ACCESS_NETWORK_STATE`, which remote control needs in every variant.

Desktop (PR-C, as PR-E): `desktopMain` includes `mpvPlayerModule` and binds an mpv `PlayerEngine` when
`MpvLoadResult.Loaded` (controllers from its `PlayerController` factory, `MpvVideoSurfaceRenderer`,
`NoOpFrameRateController`, `allowSoftwareDecoding = true, preferHdr = false`, `fullscreen` = `DesktopFullscreenControl`,
which the window applies to `WindowPlacement`; it is reset when no `PlayerRoute` is visible any more), else
`UnavailablePlayerEngine`. The player route gets its engine through `PlayerEngineLoader`: synchronous by default, but
the Desktop app binds a loader that creates the engine on `DispatcherProvider.io` and starts it at startup, because
`MpvRuntime.load()` hashes the natives, loads libmpv and runs the decoder probe. Composition never blocks on it; until
it is ready the route shows `TelvyLoading`. `:app:desktop` syncs the
`mpvNativesElements` directory into `appResources` as `common/natives/mpv` (player-mpv AC-33).

Back keys (PR-C): an unconsumed remote/system `Back` key event (and `Esc` on Desktop) pops the back stack in
`TelvyApp`, on the KeyUp that follows a KeyDown it saw; the remote's auto-repeated KeyDowns of a held Back are ignored,
so holding Back pops one screen (the player screen handles its Back the same way). Without it Compose on Android spends unconsumed `Back` presses moving focus out of nested focus groups,
so leaving a detail screen with a remote took several presses. On Android 16+ with targetSdk ≥ 36 Back arrives
only through `OnBackPressedDispatcher`, never as a key event; the player then applies the same §3.7.4 order through
a `ScreenBackHandler` (close menu → hide overlay → leave fullscreen, else the NavHost pops), see screens-restyle §3.1
"Screen Back steps".

## 4. Acceptance criteria

### 4.0 Implementation PRs

| PR | Title | Content | Can start when |
|---|---|---|---|
| **PR-A** | `features-public: foundation and navigation` | `:core:ui` (§3.2), routes and chrome rules (§3.1), `AppSettings` keys (§3.3), the dependency-rule check, the hardcoded-string detekt rule, shared strings | now (needs only merged modules) |
| **PR-B** | `features-public: home and search` | `:feature:home`, `:feature:search`; replaces the Home/Search placeholders; NewPipe wiring if youtube-newpipe did not add it | PR-A and `:data:youtube-api` + `:data:youtube-testing` merged |
| **PR-C** | `features-public: video and player` | `:feature:video`, `:feature:player-ui`; `VideoRoute`/`PlayerRoute` destinations; `PlayerEngine` bindings for every merged engine, else `UnavailablePlayerEngine` | PR-B |
| **PR-D** | `features-public: channel and playlist` | `:feature:channel`, `:feature:playlist`, playlist context in the player | PR-C |
| **PR-E** | `features-public: engine wiring and device checks` | only if an engine merged after PR-C: its `PlayerEngine` binding, MediaSession/PiP holder, the manual matrix (§4.6) | the remaining engine(s) merged |

Each PR runs `./gradlew prePr`. Tests: unit tests in `commonTest`. UI tests use `runComposeUiTest` in `desktopTest`
(designsystem §7 decision 6) with `FakeYouTubeSource`, `FakePlayerController`, `InMemory` fakes and the English
locale unless a test states otherwise. "TV"/"Phone"/"Desktop" in a UI test means
`TelvyRoot(deviceType = …)` with a window of 1920×1080, 360×640 or 1280×800 dp.

### 4.1 PR-A — foundation and navigation

- AC-1 `verifyFeatureDependencies` (build-logic, wired into `check`; pure rules unit-tested on fixtures) fails if any
  `:feature:*` main configuration depends on a project other than `:core:*`, `:data:*-api` or `:player:api`, or if a
  test configuration adds anything beyond `:core:testing`, `:data:youtube-testing` or `:player:testing`. It passes
  for every current feature module, including `:feature:auth`.
- AC-2 A detekt rule `HardcodedUiText` (in `tools/detekt-rules`, active for `:feature:*` and `:core:ui` main code)
  reports a string literal (other than `""`) passed to `TelvyText(text=…)`, `TelvyMessage(text=…)`, `label`,
  `actionLabel`, `message`, `title` or `contentDescription` parameters, named or positional (positional arguments are
  matched through a table of the designsystem/`:core:ui` component signatures and Compose `Image`; PR-A review). It
  is unit-tested with positive and negative snippets.
- AC-3 Every new string/plural key exists in `values` and `values-ru` (the existing designsystem AC-17 parity test
  passes). Russian plurals `view_count`/`video_count`/`time_ago_*` render correctly for 1, 3, 5, 21.
- AC-4 `YouTubeImagePolicy` allows `https://i.ytimg.com/…`, `https://yt3.ggpht.com/…`,
  `https://lh3.googleusercontent.com/…` and `https://yt3.googleusercontent.com/…`. It rejects other
  `*.googleusercontent.com` hosts, `http://`, user info, `evilytimg.com`, `ytimg.com.evil.com`,
  `data:`, `file:` and relative URLs. A Coil request for a rejected URL fails with no request reaching a `MockEngine`.
- AC-5 `createTelvyImageLoader` loads an allowed fixture image through the supplied `MockEngine` client. The request
  carries no `Authorization`/`Cookie` header. The disk cache lives in the given directory and is bounded.
  `bestFor` picks the smallest thumbnail ≥ the width, else the largest, and skips disallowed URLs.
- AC-6 Routes round-trip through a `NavHost` (UI test). An invalid ID (`VideoRoute("x")`, `ChannelRoute("abc")`,
  `PlaylistRoute("")`) shows the localized "not found" error, and no `YouTubeSource` call is made.
- AC-7 (UI) Navigation chrome is visible on the four top-level destinations, hidden on Video/Channel/Playlist and on
  `PlayerRoute`. `replacePlayer` keeps the back-stack size unchanged. Back from a detail route returns to the
  previous destination. `openVideo(id, directToPlayer = true)` pushes `PlayerRoute(id)`, and with `false` pushes
  `VideoRoute(id)`. `openPlayer` keeps at most one `PlayerRoute` on the stack and pops back to the existing player
  when it plays the same video from position 0 directly above it (stack sequences asserted in a `NavHost` test).
- AC-8 `Pager`: sequential pages, ignores `loadNext` while loading, keeps items on error, `retry` repeats the same
  cursor, `refresh` cancels and restarts, de-duplicates by key, `endReached` when `next == null`, cancellation is not
  an error.
- AC-9 `TelvyFormat.duration`: 0:05, 4:05, 59:59, 1:00:00, 1:02:03. `CountFormatter.compact`: en 999 → "999",
  1 234 → "1.2K", 12 345 → "12K", 999 999 → "999K", 1 200 000 → "1.2M"; ru 1 234 → "1,2 тыс.", 1 200 000 →
  "1,2 млн". `relativeTimeText` buckets minutes to years, and a future or null instant gives "".
- AC-10 (UI, TV) In a screen with two `ContentRow`s, focus card 4 of row 1, navigate to a detail route and back:
  focus returns to card 4 of row 1 and the row's scroll position is restored.
- AC-11 (UI) `VideoCard` shows duration or a LIVE badge, title, channel and the views/date line. It has
  `Role.Button` and a content description built from resources. On TV it renders `focusHighlight` (designsystem
  AC-15 style pixel check).
- AC-12 `AppError.localizedMessage()` has a distinct resource for every `AppError` subtype, every
  `UnavailableReason` and every `AuthRequiredReason`. It never contains `AppError.message`. `isRetryable` is false
  for `Unavailable` except `BotCheck`, and for `AuthRequired` (the user has to sign in; innertube PR).
- AC-13 The new `AppSettings` keys have the §3.3 names and defaults, and their names pass the `SettingKey`
  secret-name guard.

### 4.2 PR-B — home and search

- AC-14 `HomeViewModel` loads Live and Music on creation and the other categories only on `loadMore`. Each section
  pages independently through `trending(category, page)`. One failing section has an error and Retry, the others are
  unaffected. `refresh` reloads all loaded sections.
- AC-14a (PR-B) A category whose first page is empty or fails with `Parsing`/non-retryable `Unavailable` is hidden
  (absent from `sections`, not requested again by `loadMore`); a transient error keeps the row. Live and Music stay
  first. `refresh` re-checks hidden categories and shows the ones that have videos again; it is reachable from the
  Refresh action at the end of the rows while other rows are visible, and from the empty state when none is left.
- AC-14b (Home trending fix) When a category's first chart page would hide it (AC-14a) and the category has a
  fallback query (§3.4: all but Live), the section loads `search(query, SearchFilter.Videos)` instead, shows only its
  videos in the same row and position, and pages through the search continuation. The category is hidden only if the
  fallback would also hide it (empty, `Parsing`, non-retryable `Unavailable`); a transient fallback error keeps the
  row with Retry. Retry and `refresh` re-check the chart first. The default queries come from localized resources.
- AC-15 (UI) Home on TV: rows titled from resources, focus starts on the first card of the first row (the Continue
  watching row when shown, continue-watching AC-22; the tv-home-hero Play rule is removed), Down reaches the next row,
  Down/Right/Left move between rows/cards, and Enter on a card calls `onOpenVideo` with its ID. Phone and Desktop
  render the same rows without overscan padding.
- AC-16 (UI) Reaching the last 3 cards of a row requests the next page exactly once. Rows show inline loading and
  error items.
- AC-17 Search normalization: trims, collapses whitespace, truncates to 200 characters, and never submits a blank
  query.
- AC-18 Suggestions: none before `SuggestionDebounce` (virtual time); a newer keystroke cancels the older request
  (one `searchSuggestions` call for "ab" typed quickly); none when `SearchSuggestionsEnabled = false` (no call at
  all); a failure gives an empty list and no error state.
- AC-19 Submit: calls `search(query, filter)`, writes history only when `SearchHistoryEnabled`, and `setFilter`
  re-runs the query with the new filter. `loadMore` uses `next`. The correction is mapped to "Showing results
  for"/"Did you mean", and selecting it submits the corrected text.
- AC-20 `DatabaseSearchHistoryRepository` (JDBC in-memory SQLite in `desktopTest`): `add` upserts with the clock
  time, `observe` returns the latest first with the limit, the table keeps at most 100 entries, and `remove`/`clear`
  work. All I/O runs on `dispatchers.io`.
- AC-21 (UI) Search on TV: the field has initial focus, Enter submits, Down moves to history/suggestions then filter
  chips then results. A history entry offers remove, and "Clear history" empties the list. Results render video,
  channel and playlist cards, and their clicks call the matching callback.
- AC-22 With a `RecordingLogSink` at `Verbose` over the search tests, no log entry contains the typed query.
- AC-23 `:app:shared` destinations: Home and Search show the real screens (the placeholders for them are deleted).
  Koin `verify()` passes for the Desktop and Android graphs including `featuresModule`. The NewPipe client is a plain
  `createHttpClient` (not the `GoogleApiHttpClient`), and NewPipe gets `UnavailablePoTokenProvider` (asserted in the
  wiring test). Until PR-C registers `VideoRoute`/`PlayerRoute`, card callbacks in `:app:shared` are no-ops.
### 4.3 PR-C — video and player

- AC-24 `VideoViewModel`: `videoDetails` and `related` run concurrently, a related failure keeps the details with
  `relatedError`, a details failure gives `Error` with Retry, and `toggleDescription` flips the flag.
- AC-25 (UI) Video screen: Play has initial focus on TV and Desktop and calls `onPlay(id, 0)`. A chapter calls
  `onPlay(id, chapter.start)`. A channel row calls `onOpenChannel`. Related items open video/channel/playlist. An
  upcoming video shows "Premieres soon" and no Play. Description URLs have no link semantics and no `UriHandler` call
  happens on click.
- AC-26 Player resolve: a successful resolve calls `load` once with an item built from `streams` and the details
  (title, channel name, https artwork from the allow-list) and with the §3.7.3 step 2 preferences. Test settings
  cover each `AppSettings` key, including an invalid `PreferredCodec` → `Auto`, `PlaybackSpeed = 9` → 1.0, and blank
  languages → `Default`/`Off`. `startPosition` comes from `PlayerArgs`.
- AC-27 Resolve failure (details or streams) gives `Resolve(error)`, and Retry re-requests both.
- AC-28 SourceExpired: `FakePlayerController.fail(SourceExpired)` at position 42 s causes exactly one
  `streams(id, refresh = true)` and a `load(..., startPosition = 42 s)` that keeps `playWhenReady`. A second
  `SourceExpired` within 30 s shows `Playback(SourceExpired)` with no further refresh, and Retry refreshes again.
  A refresh failure also shows the error.
- AC-29 Proactive refresh: with `expiresAt = now + 30 s` while paused, resuming triggers a refresh and a reload at
  the current position before any `play` command reaches the old item. With `expiresAt` far ahead there is no
  refresh.
- AC-30 Menus: each `select*` calls the matching controller method once. `state.player.preferences` reflects it.
  Settings are not written. Quality and codec entries are hidden for a live item and when only one choice exists.
  Speed offers exactly `Speeds`.
- AC-31 Menu labels from resources: 1080p60 → "1080p60", 2160p HDR at 30 fps → "2160p HDR", H264 → "H.264", audio
  falls back to `displayLanguageName`, an auto subtitle has "(auto-generated)", speed 1.25 in ru is "1,25×".
- AC-32 (UI) Key table §3.7.4 (TV and Desktop): with the overlay hidden, Left/Right seek ±10 s (asserted on the
  fake's `commands`), Center shows the overlay with focus on play/pause, and media and letter keys act as listed.
  With the overlay visible, arrows move focus and do not seek. Back closes menu → hides overlay → calls `onBack`. A
  menu traps focus. The overlay hides after 5 s of virtual time while playing, but not while paused or with a menu
  open. Details button: shown with `onOpenDetails` (TV) and absent without it (Phone/Desktop). Activating it calls
  `pause` on the controller, then `onOpenDetails(id)`. After the end, Details and Media Pause send no command (no
  replay) and Details drops "Up next". A held Back (repeated KeyDowns) acts once, on KeyUp.
- AC-33 (UI, Phone) Tap toggles the overlay, double-tap on the left/right third seeks ∓/±10 s, and menus open as a
  bottom sheet.
- AC-34 Cues: `FakePlayerController` cues render as text (a cue containing `<b>x</b>` is shown literally), at most 3
  lines, with polite live-region semantics, and the cue is lifted when the overlay is visible.
- AC-35 AFR: with `AfrEnabled = true` and a `FakeFrameRateController`, `becomeReady(CurrentFormat(frameRate = 25f))`
  switches once. With `AfrEnabled = false` there is no switch. Clearing the VM calls `restore()` after a switch and
  then `release()` on the controller.
- AC-36 Up next: on `finish()`, with `AutoplayNext` on and related videos available, a 5 s countdown emits
  `navigateTo(PlayerRoute(firstRelatedVideo))`. User activity cancels the countdown. `AutoplayNext = false` shows
  nothing. Media Next plays it immediately. The app uses `replacePlayer` (AC-7).
- AC-37 Segments: with a `SegmentSkipSource` backed by `FakeSegmentProvider` and `Ask`, a Prompt shows the localized
  Skip button. `skipSegment()` seeks to the segment end. `Skip` shows the transient "Skipped" message. The default
  binding was `SegmentSkipSource.None` until third-party, which binds SponsorBlock (third-party AC-25).
- AC-38 `UnavailablePlayerEngine`: the player screen shows the localized "player unavailable" error, and the app
  does not crash (Desktop Koin `verify()` with mpv `Unavailable`).
- AC-39 Lifecycle: clearing the `PlayerViewModel` releases the controller exactly once, on the main dispatcher. No
  command reaches the controller after release.
- AC-40 `PlayerUiState.toString()`, `PlayerArgs.toString()` and all player-ui log entries (`RecordingLogSink`,
  `Verbose`) contain no stream URL, no `sig=`/`pot=` values and no header value (fixtures from `PlayerFixtures`).
- AC-41 (UI) PiP and fullscreen buttons appear only when the corresponding hook is non-null and supported, and call
  `enter()`/`setFullscreen(!current)`. `F` toggles fullscreen on Desktop.
- AC-42 `:app:shared`: `VideoRoute` and `PlayerRoute` are registered. `PlayerEngine` is bound for each merged
  engine, otherwise `UnavailablePlayerEngine`. Android passes `allowSoftwareDecoding = !isTv`. Desktop passes
  `allowSoftwareDecoding = true, preferHdr = false`. Koin `verify()` passes.
- AC-51 (UI, `TelvyApp` with fakes, per device type, §7 decision 1):
  - **TV**: Enter on a Home card opens `PlayerRoute` directly (no `VideoRoute` on the stack). Details in the overlay
    pauses and opens `VideoRoute`. Back returns to the same paused player (same `PlayerViewModel` instance, one
    `load`). Play there returns to it without a new `load`. A related card replaces the player (one `PlayerRoute`
    on the stack).
  - **Phone and Desktop**: a card opens `VideoRoute`, and Play opens `PlayerRoute`. Back returns to `VideoRoute`.
    The overlay has no Details button.
  - The same rules hold for search results and related items (PR-C) and for channel/playlist cards (PR-D, AC-48).
  - Home Continue watching cards follow the rules above (continue-watching §3.5); the tv-home-hero Play/Details
    buttons are removed.

### 4.4 PR-D — channel and playlist

- AC-43 `ChannelViewModel`: the header loads, `selectedTab` = the first of `details.tabs`, a tab loads lazily on
  first selection and pages with `next`, a tab failure is isolated with Retry, and a header failure shows `ErrorState`.
- AC-44 (UI) Channel on TV: tab chips are a `dpadFocusGroup`, switching tabs keeps each tab's scroll position, and
  grid items open video/playlist. Shorts open the player like any video. No subscribe control exists.
- AC-45 `PlaylistViewModel`: header and first page from `playlist(id)`, then `playlistItems` until `next == null`.
  Errors are handled as in AC-43.
- AC-46 (UI) Playlist: Play all calls `onPlay(firstVideo, playlistId)`, an item calls `onPlay(item, playlistId)`, and
  the owner row calls `onOpenChannel`.
- AC-47 Player in playlist context: up next is the next playlist item (also across a page boundary of
  `playlistItems`), and the last item gives no up next. Without a `playlistId`, related is used (AC-36). A mix
  playlist fixture works.
- AC-48 `:app:shared` registers `ChannelRoute`/`PlaylistRoute`, and channel/playlist callbacks from every screen
  (search, video, player) navigate there. Koin `verify()` passes.

### 4.5 Cross-cutting (verified in every PR for its modules)

- AC-49 Adaptive layouts: per screen, a UI test for TV, Phone compact and Desktop asserts the §3.9 structure (for
  example the Video screen has two columns on TV/Desktop and one on Phone, menus are a side panel or a bottom sheet).
  TV content respects the overscan `contentPadding`.
- AC-50 `./gradlew prePr` passes, including Android release R8 builds (navigation routes, Coil) and dependency
  verification for every new artifact. AC-1 and AC-2 run in `check`.

### 4.6 Manual checks (PR-C/PR-E description, device matrix from plan §5)

Chromecast GTV, Nvidia Shield or Fire TV Stick 4K, one phone, and macOS arm64 (Windows/Linux "pending user
verification" as in player-mpv §7 decision 11). Check each of the following:

- home → video → player with the remote only;
- search with the system IME;
- quality, codec, audio, speed and subtitle switches;
- AFR switch and restore (TV);
- PiP (TV);
- a URL expiry re-resolve (forced 403 or after ≥ 6 h);
- autoplay next;
- channel and playlist navigation;
- Russian system locale.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | No new network stack: data goes through `YouTubeSource` (NewPipe on a plain HTTPS-only `core:network` client). Images go through Coil on a plain `createHttpClient` (HTTPS-only, system trust) with a fail-closed host allow-list (AC-4, AC-5). Media goes through the engines' own hardened transports. No `TrustManager`/`HostnameVerifier` code (detekt `ForbiddenSecurityApi`). |
| 3.2 Tokens | No | Signed-out screens. No access to `AuthRepository`/`SecureStorage`. |
| 3.3 Auth-header isolation | Yes | The image and NewPipe clients are the unqualified plain clients, never `GoogleApiHttpClient` (AC-5, AC-23). `PlaybackItem` headers stay limited to `User-Agent`/`Referer`/`Origin` (player-api). |
| 3.4 Backups | Yes | Search history is non-secret, in the existing `TelvyDatabase` (backups already disabled by app-shells). The image disk cache is in the cache directory. Nothing secret is stored. |
| 3.5 Android components | Yes (negative) | No new components, intent filters, deep links or permissions. PiP/MediaSession come from `player-media3` with its immutable `PendingIntent`s and are wired in the app holder (PR-C/E). The app-shells manifest checks keep passing (AC-50). |
| 3.6 Updates | No | — |
| 3.7 Remote JS / content | Yes | No WebView. Descriptions, titles and cues are rendered as plain text, not HTML/markup (AC-25, AC-34). Links are not clickable, so no external intent or browser is launched. Only bitmap decoders are installed in Coil (no SVG). |
| 3.8 Logs | Yes | Search queries, stream URLs, `sig`/`pot`, header values and image URLs are never logged (AC-22, AC-40). Errors are logged by type through `Redactor`. UI messages never show `AppError.message` (AC-12). |
| 3.9 Privacy | Yes | The suggestion and history toggles (`SearchSuggestionsEnabled`, `SearchHistoryEnabled`) are honoured (AC-18, AC-19). History can be removed per entry and cleared. Thumbnails come only from YouTube image hosts. No third-party services are called. Segment skipping is off (no provider). |
| 3.10 Supply chain | Yes | New artifacts: Coil 3 (`coil-compose`, `coil-network-ktor3`, transitive `coil-core`), pinned in the catalog and in `verification-metadata.xml` (AC-50). Icons are in-repo vectors (no icon artifact). |
| 3.11 R8 / debuggable | Yes | Release builds with R8 in `prePr`. Serializable routes and Coil rules are verified there (AC-50). |
| 3.12 DIAL / cast | No | — |

## 6. Dependencies

### 6.1 Upstream (must be merged before the PR that needs it)

| Needed by | Contract |
|---|---|
| PR-A | `:core:designsystem`, `:core:resources`, `:core:navigation`, `:core:model`, `:core:common`, `:core:settings`, `:core:network`, `:app:shared` (merged) |
| PR-B | `:data:youtube-api` (`YouTubeSource`, `ContentItem`, `PageToken`, `TrendingCategory`, …), `:data:youtube-testing` (`FakeYouTubeSource`), `:core:database` `search_history` (merged), the youtube-newpipe `:core:model` additions (`StreamInfo.isLive`, `Playlist.thumbnails`) |
| PR-C | `:player:api` and `:player:testing` (merged); `:player:media3` and `:player:mpv` only for app wiring (else `UnavailablePlayerEngine`, then PR-E) |
| PR-D | PR-C |

`potoken` is not needed by any PR.

### 6.2 Changes to other modules (additive)

- `settings.gradle.kts`: include `:core:ui`, `:feature:home`, `:feature:search`, `:feature:video`,
  `:feature:player-ui`, `:feature:channel`, `:feature:playlist`.
- `gradle/libs.versions.toml` and `verification-metadata.xml`: Coil 3 (latest stable compatible with Compose
  Multiplatform 1.12 and Ktor 3.6).
- `:core:navigation`: routes and helpers from §3.1. `:core:settings`: keys from §3.3. `:core:resources`: strings
  (`home_*`, `search_*`, `video_*`, `player_*`, `channel_*`, `playlist_*`, `error_*`, `format_*`, plurals). The
  docs `core-modules.md`, `app-shells.md` and `designsystem.md` (the "locale formatting deferred" note) are updated
  in the PR that changes them.
- `build-logic`: `verifyFeatureDependencies` (AC-1). `tools/detekt-rules`: `HardcodedUiText` (AC-2).
- `:app:shared`: `featuresModule`, real destinations, the chrome rule, Coil singleton, and the `PlayerEngine`
  bindings (`androidMain` Media3 holder scoped to `MainActivity`; `desktopMain` mpv). If the youtube-newpipe
  implementation PR does not wire `YouTubeSource`, PR-B adds `youtubeModule`: a dedicated plain HTTP client,
  `NewPipeConfig(languageTag, country)` from the system locale (country fallback `US`), and
  `UnavailablePoTokenProvider`. *As implemented (PR-B)*: `youtubeModule` (`commonMain/YouTubeModule.kt`, included
  by `appModules()` before `featuresModule`) binds `HttpClient` qualified `YouTubeHttpClient` (`createHttpClient`,
  closed with Koin), `PoTokenProvider` → `UnavailablePoTokenProvider`, an internal `YouTubeSourceFactory` (the
  `jvmCommonMain` actual calls `NewPipeYouTubeSourceFactory.create`; tests replace it because NewPipe is
  process-global) and `YouTubeSource` → an internal `LazyYouTubeSource`. That wrapper creates the client and NewPipe
  on the **first request**, on `DispatcherProvider.io`, once (a failed creation is returned as `AppError.Unknown` and
  retried on the next call). So Koin start and the first composition do no I/O and touch no NewPipe state; Home's
  eager Live/Music load (AC-14) then creates them off the main thread. The NewPipe locale is the app (system) locale,
  with `en-US` when it has no language (`Locale.ROOT` gives "und") and country `US` when it has none. Most UI tests
  bind `FakeYouTubeSource`; one AC-11 test uses the real module with a recording factory and client. Until PR-C/PR-D register `VideoRoute`/`PlayerRoute`/`ChannelRoute`/`PlaylistRoute`, the card callbacks
  check `NavGraph.findNode<Route>()` and do nothing (AC-23); once registered they use `openVideo(id, directToPlayer =
  deviceType == Tv)` and `navigate(ChannelRoute/PlaylistRoute)` unchanged. app-shells tests adjusted by PR-B: AC-7
  checks Up/Down in the menu before opening Search (the Search field then takes focus, AC-21); AC-8's `Esc` tests
  use Library (the Search field keeps `Esc`); AC-11 still asserts that Koin start and composing the app create no
  `SecureStorage`, unqualified `HttpClient` or database. The YouTube client and source are created by Home's first
  request, off the main thread (`TelvyAppKoinUiTest.ac11YouTubeSourceIsCreatedOffTheMainThread`, real module), and
  visiting Search opens only the database (search history).
- `:app:android`: `MainActivity` gains `supportsPictureInPicture` and the PiP `configChanges` (player-media3 §6.3)
  in the PR that wires Media3 (PR-C or PR-E). The manifest checks (app-shells AC-15/16) keep passing.

Module graph (main code):

```
core:ui → core:designsystem, core:resources, core:model, core:common, coil
feature:home     → data:youtube-api, core:ui, core:designsystem, core:resources, core:common
feature:search   → data:youtube-api, core:ui, core:database, core:settings, core:*
feature:video    → data:youtube-api, core:ui, core:*
feature:player-ui→ data:youtube-api, player:api, core:ui, core:settings, core:*
feature:channel  → data:youtube-api, core:ui, core:*
feature:playlist → data:youtube-api, core:ui, core:*
app:shared → all feature modules + implementations (data:youtube-newpipe, player:media3 | player:mpv)
```

## 7. Resolved decisions

The coordinator decided on behalf of the user: proposals 2–19 were accepted as written, and decision 1 was changed.

1. **What does selecting a video card open?** *Decision (changed by the coordinator)*: it depends on the device.
   On **TV**, a card opens the **player directly**, as SmartTube does: TV users expect it, and it saves one click on a
   remote. Details (description, chapters) and related are reached from the overlay's **Details** button. On
   **Phone and Desktop**, a card opens `VideoRoute` first, then Play. This is specified in §3.1 (`openVideo`,
   `openPlayer`), §3.6, §3.7.5 and tested by AC-7, AC-32 and AC-51. The originally proposed "details first
   everywhere" was rejected.
2. **Home sections.** youtube-newpipe §7 decision 8 says "Live and Music by default". *Decision*: show all five
   categories, Live and Music first and loaded eagerly, the other three loaded lazily when visible (AC-14). This
   keeps Home useful when one chart is empty. This extends youtube-newpipe §7 decision 8.
3. **Image loading.** designsystem excluded it. *Decision*: Coil 3 with `coil-network-ktor3` on a plain
   `core:network` client, a host allow-list and only bitmap decoders (§3.2.1). Alternative: a hand-written loader on
   Ktor + Skia/BitmapFactory (no dependency, but caching, sizing and memory pressure handling are significant work).
4. **Where shared feature UI lives.** Plan §2 forbids feature→feature dependencies. *Decision*: a new `:core:ui`
   module (cards, rows, pager, errors, formatters, icons, image loader). It has no data/player dependencies. The
   alternative, `:feature:common`, would break the stated rule.
5. **Icons.** *Decision*: ~17 hand-written `ImageVector`s (Material Symbols path data, Apache-2.0, compatible with
   GPL-3.0, attribution in `NOTICE`). Rejected: `material-icons-extended` (large, Material coupling), text-only
   buttons (poor on TV).
6. **How does player-ui obtain a controller?** *Decision*: the `PlayerEngine` hook in `:feature:player-ui` (§3.7.1),
   implemented in `:app:shared`. `:player:api` stays unchanged. Alternative: add a `PlayerControllerFactory` to
   `:player:api` (touches a merged module and its spec, and still does not cover PiP/fullscreen).
7. **Are player menu changes persisted?** *Decision*: no. Menus change the current session only, and the settings
   screen (`settings-feature`) edits the defaults. This matches player-api's note that `:player:api` never reads
   `Settings` and avoids surprising global changes from one video.
8. **Local watch progress and resume.** *Decision*: out of scope. `library` owns history and decides between local
   `watch_history` and account history.
9. **Deep links.** *Decision*: not in this task. They need validated intent handling in `MainActivity` (app-shells
   AC-22) and a separate security review. They can be a small follow-up task now that the routes exist.
10. **Persistent queue.** *Decision*: only playlist context (`PlayerRoute.playlistId`) and related-based autoplay
    now. "Add to queue" with `queue_item` is a follow-up (P1/P2).
11. **Segment skipping without a provider.** *Decision*: implement and test the UI now against
    `SegmentSkipSource` (AC-37), and bind `None`. `third-party` then only binds SponsorBlock.
12. **Fullscreen.** *Decision*: `FullscreenControl` hook. Desktop toggles `WindowPlacement.Fullscreen` (button and
    `F`; `Esc` first leaves fullscreen, then goes back; leaving the player resets it). Phone hides the system bars
    while the player is shown, automatically through the Android holder (no hook, no button). TV: none.
13. **Timing of PR-B vs youtube-newpipe.** The youtube-newpipe implementation is in progress. *Decision*: PR-B waits
    for `:data:youtube-api` + `:data:youtube-testing` on main. If the NewPipe implementation is delayed, ask that
    task to land the two API/testing modules first as their own PR (they are pure Kotlin with no NewPipe), so
    features are not blocked. The coordinator endorsed this and will make the request if needed.
14. **Clickable links and timestamps in descriptions.** *Decision*: not clickable in MVP (no external intents, no
    in-app parsing of untrusted links). Timestamp links may later seek within the same video only.
15. **Number and date formatting without ICU in `commonMain`.** *Decision*: a resource-driven formatter (§3.2.5),
    so formatting follows the app's resource languages, and a language added later needs only strings. Language
    names use `java.util.Locale` via `jvmCommonMain` (both targets are JVM).
16. **Overlay timing and seek step.** *Decision*: auto-hide after 5 s, seek step 10 s, up-next countdown 5 s,
    constants in `PlayerViewModel.Companion`. They can become settings later. The 10 s step is the tap step; holding
    accelerates it ([progressive-seek](progressive-seek.md) §3.1).
17. **SourceExpired loop protection.** *Decision*: one automatic refresh per 30 s window, then a user-visible error
    with Retry (§3.7.3 step 4), plus a proactive refresh on resume near `expiresAt`.
18. **Media3 activity-scoped objects** (`Window` for AFR, `MediaSession`, PiP). *Decision*: `:app:shared`
    `androidMain` keeps a `MainActivity`-scoped holder that `MainActivity` attaches and detaches in
    `onCreate`/`onDestroy`. The Android `PlayerEngine` reads it, and MediaSession lives while a `PlayerRoute` is on
    screen. Done in PR-C if Media3 is merged, else PR-E.
19. **Search on TV without a keyboard.** *Decision*: rely on the system IME (Leanback/Gboard TV). No custom
    on-screen keyboard in MVP. Voice search stays P2.
