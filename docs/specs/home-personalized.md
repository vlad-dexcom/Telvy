# Spec: home-personalized

Task `home-personalized` from [`telvy-plan.md`](../../telvy-plan.md) §7. User request: "можем подстроить главный
экран под залогиненого юзера? его рекомендации и категории" (personalise Home for a signed-in user, with their
recommendations and categories). It builds on `features-public` ([spec](features-public.md): Home §3.4, AC-14…16,
AC-51), `innertube` ([spec](innertube.md): `AuthenticatedYouTube.recommendations`, TV parser, page tokens), `auth`
([spec](auth.md): `activeAccount`, `loadState`), `library` ([spec](library.md): the `loadState` gating and
account-switch rules, `libraryModule` binding of `AuthenticatedYouTube`) and `settings-feature`
([spec](settings-feature.md): account switching and sign-out UI; the quick switcher in the navigation is
`account-switcher`, [spec](account-switcher.md), which relies on the identity rules here unchanged).
Status: **accepted**. The user accepted all proposals; decisions are in §7. The implementation PRs must reference the
`AC-n` IDs below in test names or KDoc and in their descriptions.

## 1. Goal

When a user is signed in, Home shows **their** YouTube home: the shelves YouTube's TV client returns for the account
("Recommended", "Top channels you watch", topic shelves, rows with watched-progress, …) with paging, and a row of
**categories** (chips) to switch between "For you", the chips YouTube returns, and fixed topic feeds. A guest keeps
the current public trending Home exactly as it is today (features-public §3.4, AC-14/14a/14b).

| Module | Change |
|---|---|
| `:data:youtube-api` | Additive: `homeFeed`/`homeFeedPage`, `HomeFeed`, `FeedChip`, `HomeTopic` on `AuthenticatedYouTube` (§3.1). |
| `:data:youtube-innertube` | Implements them on the TV home browse. Parser fixes found in the real 2025 TV home response (§3.2): shelf titles in `avatarLockup`, channel ID only in `onLongPressCommand`, Shorts shelves, ad slots, chips. |
| `:data:youtube-testing` | `FakeAuthenticatedYouTube` and `AuthenticatedYouTubeContract` gain the new methods. |
| `:feature:home` | `HomeViewModel` follows the auth state: personal feed when signed in, public trending as guest or as fallback, with a notice. `HomeScreen` gains chips, mixed card types and the notice banner. |
| `:core:resources` | New en/ru strings (§3.5). |
| `:app:shared` | Wiring: lazy, off-main-thread resolution of `AuthRepository`/`AuthenticatedYouTube` for Home; new `HomeScreen` callbacks. |

### 1.1 What the TV home browse actually returns (research, 2026-11-30)

Telvy talks to InnerTube as the `TVHTML5` client (innertube §3.3); the TV home is `browse` with
`browseId: "default"`, the ID SmartTube and our `recommendations()` already use. The web `FEwhat_to_watch` (rich grid
+ `feedFilterChipBarRenderer`) is a WEB-client browse and is **not** used: it needs the WEB client identity, and
mixing clients is out of scope (§2). Findings from public TVHTML5 home captures (the
SmartTube project's test resources: a signed-in `2025.07.30_home.json` + continuation, and an older signed-in
`home_signed_V2.json`), compared with our synthetic fixture and `TvParser`:

1. **Root.** `contents.tvBrowseRenderer.content.tvSurfaceContentRenderer.content.sectionListRenderer.contents[]` of
   `shelfRenderer`s, page continuation in `sectionListRenderer.continuations[].nextContinuationData`; the next page
   is `continuationContents.sectionListContinuation` with the same shape. The server logs the browse as `FEtopics`
   (`logged_in=1`). Some A/B variants wrap the surface in `tvSecondaryNavRenderer.sections[0]
   .tvSecondaryNavSectionRenderer.tabs[].tabRenderer` (SmartTube handles both); the first tab is the home.
2. **Shelf titles moved.** 2025: `shelfRenderer.headerRenderer.shelfHeaderRenderer.avatarLockup.avatarLockupRenderer
   .title.runs` ("Recommended", "Shorts", "Top channels you watch"). Older: `shelfRenderer.title` or
   `shelfHeaderRenderer.title`. Our parser only reads the latter two, so every 2025 shelf is untitled today.
3. **Untitled grid rows.** After the titled "Recommended" shelf (5 tiles + a continuation) come many **untitled**
   `TVHTML5_SHELF_RENDERER_TYPE_GRID_XL` shelves with 2 video tiles each and no continuation: they are the rest of the
   recommended grid split into rows.
4. **Shorts shelf.** `tvhtml5ShelfRendererType: TVHTML5_SHELF_RENDERER_TYPE_SHORTS`, tiles with
   `contentType: TILE_CONTENT_TYPE_SHORTS` and `onSelectCommand.reelWatchEndpoint` (no `watchEndpoint`).
5. **Ads.** `horizontalListRenderer.items[]` contains `adSlotRenderer` entries next to `tileRenderer`s, and the root
   has `onResponseReceivedActions[].adsControlFlowOpportunityReceivedCommand`.
6. **Channel ID only in the long-press menu.** Recommended video tiles' channel line is a plain run without
   `navigationEndpoint`; the channel `browseId` (`UC…`) is only in `onLongPressCommand.showMenuCommand.menu
   .menuRenderer.items[].menuNavigationItemRenderer.navigationEndpoint.browseEndpoint`. Our parser looks in
   `tile.menu` only, so it **drops these tiles** (`Video.channel` is required) — most of the real home would be empty.
7. **Mixed tiles.** Shelves of `TILE_CONTENT_TYPE_CHANNEL` ("Top channels you watch", with its own continuation) and
   playlists/mixes appear between video shelves. Progress overlays (`thumbnailOverlayResumePlaybackRenderer`) appear
   on rows like "Continue watching"/"Watch again" when YouTube shows them; they are not guaranteed.
8. **Chips (categories).** The older signed-in variant puts a `chipCloudRenderer` in the **first shelf's**
   `headerRenderer` (`chips[].chipCloudChipRenderer`: `text` "Recommended", "Explore", "Recently Uploaded", "Live",
   "Search Related", "Listen Again", …; each with `content.horizontalListRenderer.continuations[]
   .reloadContinuationData.continuation`, a `FEfiltered_browse` token). The 2025 capture has **no** chips. Chips are
   therefore optional and A/B-dependent.
9. **Topic feeds.** The TV app's left-nav categories are separate browses: `FEtopics_music`, `FEtopics_gaming`,
   `FEtopics_news`, `FEtopics_sports` (SmartTube constants; signed-in responses are personalised), same root shape.

The design follows the real response: shelves with a title (nullable) and items, per-shelf horizontal continuation,
vertical page continuation, optional server chips, and fixed topics. Endpoint details are **provisional** until the
implementation records anonymised fixtures (§7 decision 1).

## 2. Out of scope

- The WEB home (`FEwhat_to_watch`) and any non-TV client identity (innertube §7 decision 9).
- Shorts (shelves and tiles are dropped, innertube §2), ads (never parsed or shown), "Not interested"/"Don't
  recommend channel" feedback, and the home's long-press menus.
- A Subscriptions row on Home (§7 decision 4: stays in Library).
- Persisting the personal feed (disk, DataStore, database) or prefetching it for other accounts.
- Android TV Watch Next / launcher channels (plan §4 P2) and remote-control.
- A setting to turn personalisation off (§7 decision 5).
- Changing public trending behaviour: guest Home stays as specified by features-public §3.4.
- Account actions on Home cards (`account-actions`).

## 3. Public interfaces

Signatures are normative for names and semantics. Minor shape changes (extra default parameters, helpers) are
allowed if this spec is updated in the same PR.

### 3.1 `:data:youtube-api` (additive, package `tv.telvy.data.youtube.api`)

```kotlin
/** Fixed topic feeds of the TV app's categories. ForYou is the account's home. */
public enum class HomeTopic { ForYou, Music, Gaming, News, Sports }

/** A category chip returned by YouTube with the home feed (optional, A/B dependent). [page] selects it. */
public data class FeedChip(val title: String, val page: PageToken)

/**
 * One page of a home/topic feed. [chips] are only present on the first page of HomeTopic.ForYou (empty otherwise).
 * [sections] keep the server order; [next] continues the feed vertically.
 */
public data class HomeFeed(val chips: List<FeedChip>, val sections: List<FeedSection>, val next: PageToken?)

public interface AuthenticatedYouTube {
    // … existing members unchanged …
    /** First page of the account's home ([HomeTopic.ForYou]) or a topic feed. */
    public suspend fun homeFeed(topic: HomeTopic = HomeTopic.ForYou): AppResult<HomeFeed>
    /** Next vertical page ([HomeFeed.next]) or the first page of a chip ([FeedChip.page]). */
    public suspend fun homeFeedPage(page: PageToken): AppResult<HomeFeed>
}
```

`recommendations(page)` stays and becomes `homeFeed(ForYou)` / `homeFeedPage(page)` without chips (same tokens,
same `FeedSection.next` for `sectionItems`). All innertube lifecycle rules apply unchanged: active-account snapshot,
pre-flight, `AuthAccountKey`, post-response account check, account- and method-bound page tokens (innertube §3.3).

### 3.2 `:data:youtube-innertube` (behaviour)

| Method | Endpoint | Payload |
|---|---|---|
| `homeFeed(ForYou)` | `browse` | `browseId: "default"` |
| `homeFeed(Music/Gaming/News/Sports)` | `browse` | `browseId: "FEtopics_music"` / `"FEtopics_gaming"` / `"FEtopics_news"` / `"FEtopics_sports"` |
| `homeFeedPage(next)`, `homeFeedPage(chip.page)` | `browse` | `continuation: <token>` |

Browse IDs are source constants (innertube §7 decision 9). `hl`/`gl` come from the instance locale, `hl` always
through `youTubeHl` (#45: "ru-US" → "ru"; never a `<language>-<region>` that YouTube rejects with 400).

New page-token kinds: `HomeFeed` (vertical continuation, also stores the topic) and `HomeChip` (chip reload).
`recommendations` keeps `Recommendations`; `homeFeedPage` accepts `HomeFeed`, `HomeChip` and `Recommendations`
tokens, anything else → `Parsing`, another account → `AuthRequired(NotSignedIn)` (zero requests).

Parser (`TvParser`, additive; applies to `recommendations`, `homeFeed*`, and wherever the rule is shared):

1. **Root.** Initial: `contents.tvBrowseRenderer` → `tvSurfaceContentRenderer.content.sectionListRenderer`, or the
   first `tabRenderer` of `tvSecondaryNavRenderer.sections[0].tvSecondaryNavSectionRenderer.tabs[]` and its
   `sectionListRenderer`. Continuation: `continuationContents.sectionListContinuation`. A chip reload answered with
   a flat `horizontalListContinuation`/`gridContinuation` becomes **one** section with `title = null`. Missing root →
   `Parsing` (innertube AC-17).
2. **Title.** First non-blank of `headerRenderer.shelfHeaderRenderer.avatarLockup.avatarLockupRenderer.title`,
   `headerRenderer.shelfHeaderRenderer.title`, `shelfRenderer.title` (`simpleText` or joined `runs`).
3. **Shorts.** A shelf with `tvhtml5ShelfRendererType == TVHTML5_SHELF_RENDERER_TYPE_SHORTS`, or whose tiles are
   all `TILE_CONTENT_TYPE_SHORTS`/`reelWatchEndpoint`, is dropped. Shorts tiles in other shelves are dropped.
4. **Ads.** Nothing under `adSlotRenderer`, `promoShelfRenderer`, `adsControlFlowOpportunityReceivedCommand` or any
   key starting with `ad` + uppercase is searched for tiles (the tile search skips those subtrees).
5. **Channel ID.** `channelRef` also searches `onLongPressCommand` (`menuNavigationItemRenderer` →
   `browseEndpoint.browseId` starting with `UC`), after the line runs and `menu`. The channel name is the first line
   text. Since 2026 the long-press opens an engagement panel (`showEngagementPanelEndpoint`) and the tile carries no
   channel ID at all: the tile is kept with `ChannelRef(id = null, name)` (fixture `home-2026`).
   An initial page that has non-Shorts tiles but none of them is parsed → `MalformedResponseException` (→ `Parsing`,
   Home shows `PersonalUnavailable` with Retry), never an empty feed shown as `PersonalEmpty` (fixture
   `home-unknown-tiles`).
6. **Chips.** `headerRenderer.chipCloudRenderer.chips[].chipCloudChipRenderer` of any shelf on the first page:
   `text` → `title`, the first `reloadContinuationData.continuation` (or `nextContinuationData`) under its `content`
   → `page` (kind `HomeChip`). Chips without a title or token are skipped. A shelf that only carries chips is not a
   section. Only `ForYou` reports chips.
7. Empty shelves without a continuation are dropped (existing rule). Item mapping, thumbnails, progress and ID
   validation are unchanged (innertube §3.3 "Parsing").

Logging stays as innertube §3.3: endpoint, status, renderer type only — never shelf or chip titles, topics' contents,
tokens or IDs.

### 3.3 `:data:youtube-testing` (additive)

`FakeAuthenticatedYouTube` gains settable `homeFeedResults: Map<HomeTopic, AppResult<HomeFeed>>` and
`homeFeedPageResult: (PageToken) -> AppResult<HomeFeed>`, records `homeFeed(<topic>)`/`homeFeedPage` in `calls`,
and can **suspend** a call until released (a `CompletableDeferred` gate) so feature tests can race an account switch.
`AuthenticatedYouTubeContract` adds: signed-out `homeFeed`/`homeFeedPage` fail with `AuthRequired(NotSignedIn)`;
`homeFeed(ForYou)` returns ≥ 1 section with valid IDs and https thumbnails; paging `next` ends with `null` within
`scenario.maxPages`.

### 3.4 `:feature:home` (package `tv.telvy.feature.home`)

```kotlin
/** Unchanged public trending section (features-public §3.4). */
public data class HomeSection(val category: TrendingCategory, val items: PagedList<Video>)

public sealed interface HomeChipUi {
    public data object ForYou : HomeChipUi
    public data class Server(val chip: FeedChip) : HomeChipUi
    public data class Topic(val topic: HomeTopic) : HomeChipUi   // Music, Gaming, News, Sports
}

/** A personal row. [key] is unique within one feed generation (it embeds the generation, see rules). */
public data class PersonalRow(val key: String, val title: String?, val items: PagedList<FeedEntry>)

public data class PersonalHome(
    val chips: List<HomeChipUi>,          // ForYou first, then server chips, then visible topics
    val selected: HomeChipUi,
    val rows: List<PersonalRow>,
    val rowsLoading: Boolean,             // first page or next vertical page in flight
    val rowsError: AppError?,             // vertical paging or chip first-page error (Retry); never AuthRequired
    val endReached: Boolean,
)

public enum class HomeNotice {
    /** AuthRequired(ReauthRequired) / 401: "Sign in again to see your recommendations" + Sign in. */
    SignInAgain,
    /** Any other failure of the For-you first page (400, Parsing, Network, BotCheck, …): + Retry. */
    PersonalUnavailable,
    /** For-you first page has no usable section (e.g. history paused on YouTube): + Retry. */
    PersonalEmpty,
}

public data class HomeUiState(
    /** True while waiting for auth (bounded, see rules); the screen shows TelvyLoading and nothing is requested. */
    val accountLoading: Boolean,
    /** Non-null while showing the account's feed. */
    val personal: PersonalHome?,
    /** Public trending sections; shown when [personal] is null. Same semantics as features-public §3.4. */
    val sections: List<HomeSection>,
    /** Shown above the public sections when a signed-in user's feed fell back to public Home. */
    val notice: HomeNotice?,
)

public class HomeViewModel(
    source: YouTubeSource,
    /** Resolved once, off the main thread (wiring, §3.6). Throwing → treated as guest (logged by type). */
    auth: suspend () -> AuthRepository,
    /** Resolved once, the first time an account's feed is needed (a guest never creates it). Throwing → guest. */
    youtube: suspend () -> AuthenticatedYouTube,
    categories: List<TrendingCategory> = DefaultCategories,
    fallbackQuery: suspend (TrendingCategory) -> String? = ::localizedFallbackQuery,
    topics: List<HomeTopic> = DefaultTopics,
    accountLoadTimeout: Duration = AccountLoadTimeout,
) : ViewModel() {
    public val state: StateFlow<HomeUiState>
    // Public (unchanged)
    public fun loadMore(category: TrendingCategory)
    public fun retry(category: TrendingCategory)
    // Personal
    public fun selectChip(chip: HomeChipUi)
    public fun loadMoreRows()                      // next vertical page
    public fun loadMoreInRow(key: String)          // sectionItems(row.next)
    public fun retryRow(key: String)
    public fun retryRows()
    public fun retryPersonal()                     // notice Retry: try the For-you feed again
    public fun refresh()                           // personal: reload selected chip from page 1; public: as today
    public companion object {
        public val DefaultCategories: List<TrendingCategory>              // unchanged
        public val DefaultTopics: List<HomeTopic>                         // Music, Gaming, News, Sports
        public val AccountLoadTimeout: Duration                           // 3.seconds
    }
}

@Composable public fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenVideo: (VideoId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit,
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
)
```

**Rules (normative).**

- **Identity source.** The VM resolves `auth()` and `youtube()` once on `dispatchers.io`-backed wiring (§3.6). Until
  `auth.loadState` leaves `Loading`, `accountLoading = true`, and the VM calls neither `YouTubeSource` nor
  `AuthenticatedYouTube` (library §3.5 lesson: no guest flash, no wasted requests). If it stays `Loading` longer than
  `accountLoadTimeout`, the VM shows the public Home; when `loadState` later becomes `Loaded` with an active account
  it switches to the personal feed (no notice). `StorageUnavailable`, or a resolver that throws (#40 lesson: never
  load forever), behaves as guest.
- **Trigger.** Like `LibraryViewModel`: `combine(loadState, activeAccount)` is a trigger only; the current values are
  read load-state first. The identity is `activeAccount?.id` (null = guest).
- **Identity change** (sign-in, switch, sign-out, `ReauthRequired` making the account inactive): synchronously, in
  the same emission, the VM cancels every personal job (first page, vertical pager, row pagers), increments the feed
  **generation**, sets `personal = null` and `notice = null`. No state emitted after the change contains an item, row
  title or chip of the previous identity. Then: guest → public Home; account → `homeFeed(ForYou)` for the new
  identity. A result is applied only if its generation is current (in addition to innertube's post-response check
  and account-bound tokens). Row keys are `"g<generation>:<index>"`, so focus/scroll restore never targets a previous
  identity's rows.
- **Caches.** Personal data lives only in the VM's memory, per generation; it is never written anywhere and never
  shared with public sections. Public trending sections are identity-independent (plain NewPipe client, no
  `Authorization`) and are loaded lazily the first time public Home is shown (Live/Music eagerly at that moment,
  as today); they are kept across identity changes. `refresh()` while public reloads them as today.
- **Personal first page** (`ForYou`): success with ≥ 1 non-empty row → personal Home. Failures map to fallback:
  `AuthRequired(ReauthRequired)` → `SignInAgain`; `AuthRequired(SecureStorageUnavailable)` → `PersonalUnavailable`;
  `AuthRequired(NotSignedIn)` → if the identity changed, nothing (the change handler reloads), else
  `PersonalUnavailable`; any other error (`Http(400)`, `Parsing`, `Network`, `Unavailable(BotCheck)`, …) →
  `PersonalUnavailable`; success without rows → `PersonalEmpty`. In every fallback case `personal = null`, the
  public Home is shown with the notice — **never** an empty screen or a bare error. `retryPersonal()` clears the notice
  and loads `homeFeed(ForYou)` again (public sections stay visible while it loads).
- **Rows.** Sections map to rows in server order. An **untitled** section without its own `next` is merged into the
  previous row (items appended, de-duplicated by item ID), across vertical pages too; if there is no previous row it
  becomes a row with `title = null` (shown as `home_personal_recommended`). Untitled sections with a `next` become
  their own row with that title. Rows that end up empty are dropped. Each row pages horizontally through
  `sectionItems(next)` with the `:core:ui` `Pager` (de-dup by item ID; one load at a time).
- **Vertical paging.** `loadMoreRows()` (called when the last 2 rows become visible) loads `homeFeedPage(next)`;
  one load at a time; a failure sets `rowsError` (Retry → `retryRows`), rows stay. `AuthRequired` during paging is
  handled like an identity check: if the account is unchanged → `SignInAgain`/`PersonalUnavailable` fallback as above.
- **Chips.** `chips = [ForYou] + server chips of the ForYou first page (dedup by title, case-insensitive, max 10) +
  Topic(t) for t in topics not hidden`. `selectChip` is on Enter/click only (library §7 decision 9); selecting the
  selected chip does nothing. Selection cancels the current personal jobs, keeps the chips, clears rows, and loads
  `homeFeed(ForYou)` / `homeFeedPage(chip.page)` / `homeFeed(topic)`. A server-chip or topic failure does **not**
  fall back to public Home: the content area shows `ErrorState` with Retry (`AuthRequired` → as above). A topic whose
  first page is empty or fails with `Parsing`/non-retryable `Unavailable` is hidden from `chips` (selection returns
  to `ForYou`); `refresh()` while on `ForYou` re-checks hidden topics (AC-14a pattern). The selected chip is
  remembered only for the VM lifetime and resets to `ForYou` on identity change.
- **Items.** `VideoItem` → `VideoCard(video, progress = entry.progress?.fraction)` → `onOpenVideo`; `ChannelItem` →
  `ChannelCard` → `onOpenChannel`; `PlaylistItem` → `PlaylistCard` → `onOpenPlaylist`.
- **Implementation notes (PR-H2).** `youtube()` is resolved lazily, on the first personal request, so a guest never
  creates the InnerTube instance (library AC-27 keeps holding). The feed generation is also incremented when a new
  feed starts for the same identity (chip selection, `refresh`, `retryPersonal`), so row keys never repeat. A row's
  items are its section's items, then the items merged from following untitled sections, then its horizontal
  continuation pages (all de-duplicated by item ID). While a vertical page loads, a "Loading…" item
  (`state_loading`) ends the rows; a vertical paging error shows `ErrorState` there.
- **Logging.** Errors by type only. No titles, chip names, IDs, tokens, account data. `HomeUiState.toString()` and
  `PersonalHome.toString()` print counts, the selected chip kind and the notice only.

### 3.5 Layout, focus and strings

| Part | TV | Phone compact (< 600 dp) | Phone medium/expanded, Desktop |
|---|---|---|---|
| Notice (fallback) | `TelvyMessage`-style banner above the rows with one action button (Sign in / Retry) | same, full width | as TV |
| Chips (personal only) | `TelvyChip` row in `dpadFocusGroup(restoreFocus = true)` above the rows | horizontally scrollable chip row | as TV |
| Rows | `ContentRow` per row (`LazyColumn`), mixed cards, Refresh button at the end | same, smaller cards | as TV |
| Loading | `TelvyLoading` while `accountLoading` or the first personal page loads | same | same |

- Initial focus (TV/Desktop) is the first card of the first row, as AC-15; the first row is Continue watching when
  it is shown (amended by [continue-watching](continue-watching.md) §3.5, which removes the tv-home-hero hero). The
  Continue watching row sits below the chips (personal) / the notice (fallback) and above the feed rows, on every
  chip. Up from the first row reaches the chips in personal mode and the notice action in fallback mode (no chips).
  Only designsystem FocusSystem; no custom key mapping.
- TV cards open the player directly (features-public AC-51) through `onOpenVideo` → `openVideoCard(id,
  directToPlayer = deviceType == Tv)`; Phone/Desktop open `VideoRoute`.
- New strings (en / ru), all in `:core:resources`:

| Key | English | Russian |
|---|---|---|
| `home_chip_for_you` | For you | Для вас |
| `home_topic_music` | Music | Музыка |
| `home_topic_gaming` | Gaming | Игры |
| `home_topic_news` | News | Новости |
| `home_topic_sports` | Sports | Спорт |
| `home_personal_recommended` | Recommended | Рекомендации |
| `home_notice_sign_in_again` | Sign in again to see your recommendations. Showing popular videos. | Войдите снова, чтобы видеть свои рекомендации. Показаны популярные видео. |
| `home_notice_unavailable` | Your recommendations couldn't be loaded. Showing popular videos. | Не удалось загрузить ваши рекомендации. Показаны популярные видео. |
| `home_notice_empty` | YouTube has no recommendations for this account yet. Showing popular videos. | У YouTube пока нет рекомендаций для этого аккаунта. Показаны популярные видео. |

  Buttons reuse `library_sign_in`, `action_retry`, `action_refresh`. Server chip and shelf titles are shown as
  returned by YouTube (already in the `hl` language).

### 3.6 Wiring (`:app:shared`)

- `featuresModule`: `viewModel { HomeViewModel(get(), auth = { io { get<AuthRepository>() } }, youtube = { io {
  get<AuthenticatedYouTube>() } }) }` where `io { }` is `withContext(get<DispatcherProvider>().io)`. Koin start and the
  first composition still create no `SecureStorage`/`HttpClient`/database (app-shells AC-11); the repository and the
  InnerTube instance are created by Home's first coroutine on `io`. app-shells AC-11 / features-public §6.2 notes
  are updated accordingly.
- `TelvyApp` `composable<HomeRoute>`: `onOpenChannel`/`onOpenPlaylist` → existing `openChannel`/`openPlaylist`,
  `onSignIn` → `navigate(SignInRoute) { launchSingleTop = true }` (as Library).
- The single `AuthenticatedYouTube` from `libraryModule` is reused; no new client. Its locale is the existing
  `ContentLocale` → `InnerTubeConfig` → `youTubeHl`.

## 4. Acceptance criteria

### 4.0 Implementation PRs

- **PR-H1 — data**: §3.1–3.3 (AC-1…AC-10).
- **PR-H2 — home**: §3.4–3.6 (AC-11…AC-29). Depends on PR-H1.

Tests run offline. Data tests use the innertube test environment (real `DefaultAuthRepository`, `MockEngine`,
fixtures). Feature tests use `FakeAuthRepository` (holdable at `Loading`), `FakeAuthenticatedYouTube`,
`FakeYouTubeSource`, `TestDispatcherProvider` and a `RecordingLogSink` (installed in every commonTest that may log).

### 4.1 PR-H1 — data

- AC-1 `:data:youtube-api` gains only the §3.1 types and members; the build isolation checks
  (`verifyYouTubeApiIsolation`, innertube AC-1) stay green.
- AC-2 `homeFeed(ForYou)` sends one `browse` with `browseId: "default"`; each topic sends its `FEtopics_*` ID;
  `homeFeedPage` sends `continuation`. Bodies carry `TvClient` name/version and `hl` mapped by `youTubeHl`
  (`ru-US` → `ru`, `en-GB` kept) — never a rejected `<language>-<region>`.
- AC-3 Synthetic **2025-shape** fixture (`home-2025`): avatarLockup titles are read; untitled GRID_XL shelves are
  returned as untitled sections in order; the Shorts shelf and Shorts tiles are absent; tiles nested in
  `adSlotRenderer` are never returned; recommended tiles whose channel ID exists only in `onLongPressCommand` are
  returned with that `ChannelId`; a channel shelf maps to `ChannelItem`s with its `next`.
- AC-4 Synthetic **chips-shape** fixture (`home-chips`): `chips` lists title + token for each chip with a reload
  continuation, in order; the chip-only shelf is not a section; `homeFeedPage(chip.page)` sends that continuation and
  maps a `sectionListContinuation` to sections and a flat `horizontalListContinuation` to one untitled section.
- AC-5 `tvSecondaryNavRenderer` variant: sections come from the first tab.
- AC-6 Vertical paging: `homeFeedPage(next)` parses `sectionListContinuation`, chips are empty on later pages, paging
  ends with `next == null`. Topic pages report no chips.
- AC-7 Tokens: `HomeFeed`/`HomeChip` tokens from account A used while B is active → `AuthRequired(NotSignedIn)`;
  a `history` token passed to `homeFeedPage` → `Parsing`; zero requests in both cases. `recommendations` returns the
  same sections as `homeFeed(ForYou)` for the same fixture.
- AC-8 innertube AC-3/4/5/6/7/26/30 extended to `homeFeed`/`homeFeedPage`: every request carries the active
  account's token via `GoogleAuth` only; guest → zero requests; 401 twice → `AuthRequired(ReauthRequired)`; HTTP 400
  → `Http(400)`; a switch during the call → `AuthRequired(NotSignedIn)`; logs contain no shelf/chip titles, tokens or
  IDs from the fixtures.
- AC-9 Fixture privacy: the new fixtures are synthetic (generator script) or recorded with a dedicated test account
  and scrubbed; the innertube AC-31 scan covers them. No third-party capture is committed.
- AC-10 `FakeAuthenticatedYouTube` and `InnerTubeAuthenticatedYouTube` pass the extended contract (§3.3).

### 4.2 PR-H2 — home

- AC-11 Dependencies: `:feature:home` main code adds only `:data:auth-api` (api module);
  `verifyFeatureDependencies` passes; no dependency on `:data:youtube-innertube`, `:data:auth` or Ktor auth types.
- AC-12 Loading gate: with auth held at `Loading`, `accountLoading == true` and neither `FakeYouTubeSource` nor
  `FakeAuthenticatedYouTube` records a call. `Loading → Loaded(guest)` loads public Live/Music only;
  `Loading → Loaded(A)` calls `homeFeed(ForYou)` only.
- AC-13 Timeout: held at `Loading` beyond `accountLoadTimeout` (virtual time) → public Home; then `Loaded(A)` →
  personal feed, public sections no longer shown, no notice. A throwing `auth`/`youtube` resolver → public Home,
  log entry contains only the exception type.
- AC-14 Guest Home is unchanged: the existing features-public AC-14/14a/14b tests pass unmodified (apart from
  constructor arguments) with a guest repository, and the personal API is never called.
- AC-15 Personal Home: sections map to rows in server order; untitled sections without `next` are merged into the
  previous row with de-duplication, also across a vertical page; a leading untitled section becomes a
  `home_personal_recommended` row; empty rows are dropped; `FeedEntry.progress` reaches `VideoCard`.
- AC-16 Row paging: reaching the end of a row calls `sectionItems(row.next)` once; a failing row shows inline Retry
  and other rows are unaffected. `loadMoreRows` calls `homeFeedPage(next)` once; a failure keeps rows and sets
  `rowsError`; `retryRows` repeats it.
- AC-17 Switch A → B: with A's `homeFeed` suspended in the fake gate, `switchTo(B)`; then A's call is released with
  A's sections. Every `state` emission after the switch (Turbine) contains no row, title or chip of A; B's feed is
  shown; row keys use the new generation.
- AC-18 Sign-out: personal state is cleared in the same emission as `activeAccount = null`, then the public Home is
  shown; no `AuthenticatedYouTube` call happens after sign-out. Sign-in again → personal feed for that account,
  chip selection reset to `ForYou`.
- AC-19 Fallback: first-page `AuthRequired(ReauthRequired)` → public Home + `SignInAgain`; `Http(400)`, `Parsing`,
  `Network`, `Unavailable(BotCheck)`, `AuthRequired(SecureStorageUnavailable)` → public Home +
  `PersonalUnavailable`; success with no rows → `PersonalEmpty`. In every case `sections` is non-empty or loading
  (never an empty screen); `retryPersonal` clears the notice and re-requests `homeFeed(ForYou)`.
- AC-20 `AuthRequired(NotSignedIn)` caused by a switch is not shown as a notice; the new identity's feed loads.
- AC-21 Chips: `[ForYou] + server chips (deduped, max 10) + topics`; selection on Enter/click only (focus alone
  requests nothing); selecting a server chip calls `homeFeedPage(chip.page)`, a topic calls `homeFeed(topic)`; a
  failing chip shows `ErrorState` with Retry and no public fallback; an empty/`Parsing`/non-retryable topic is hidden
  and selection returns to `ForYou`; `refresh` on `ForYou` re-checks hidden topics.
- AC-22 (UI, TV) Initial focus on the first card of the first row (the Continue watching row when shown,
  continue-watching AC-22); Up from the first row reaches the chip row; Enter on a chip
  selects it; Down/Left/Right move between rows/cards; Enter on a video card calls `onOpenVideo`, on a channel card
  `onOpenChannel`, on a playlist card `onOpenPlaylist`.
- AC-23 (UI, `TelvyApp` with fakes) TV: a personal Home video card opens `PlayerRoute` directly (AC-51 rule);
  Phone/Desktop: opens `VideoRoute`. The notice's Sign in navigates to `SignInRoute`; after sign-in Home shows the
  personal feed.
- AC-24 (UI) Layouts per §3.5 for TV, Phone compact and Desktop: chips present only in personal mode, notice banner
  only in fallback mode with its action reachable by D-pad (Up from the first row), TV overscan from the app padding
  (passed to `HomeScreen`, tv-home-hero §3.5); every device type shows the Continue watching row, when non-empty,
  between the chips/notice and the feed rows (continue-watching §3.5; the hero is removed).
- AC-25 Strings: all §3.5 keys exist in `values` and `values-ru`; `HardcodedUiText` passes; Russian locale shows the
  Russian chip and notice texts.
- AC-26 Logs: running the home tests with `Log.minLevel = Verbose` and a `RecordingLogSink`, no entry contains a
  fixture title, chip title, video/channel ID, token or account name/e-mail; `HomeUiState.toString()` contains none
  of them.
- AC-27 No persistence: `:feature:home` main code references no `:core:database`, `:core:settings` write API or file
  API (source scan), and the personal feed is not restored by a new `HomeViewModel`.
- AC-28 Wiring: Koin `verify()` passes; AC-11 of app-shells still holds (Koin start + first composition create no
  `SecureStorage`, `HttpClient` or database); the auth repository and InnerTube instance are created off the main
  thread by Home's first coroutine (`TelvyAppKoinUiTest`).
- AC-29 `./gradlew prePr` passes; no new third-party artifacts; Kover thresholds hold for `:feature:home`.

### 4.3 Manual checks (PR-H2 description; need the user's own account, not automatable)

On a TV device (Chromecast GTV or Shield), a phone and Desktop (macOS), signed in with the user's account:

- Home shows the account's shelves ("Recommended", channels, topic shelves) with real titles and thumbnails; no
  Shorts and no ads; horizontal and vertical paging work.
- Chips: topics load; server chips (if YouTube returns them in that session) load.
- Switch to a second account in Settings → Home shows only the second account's feed; sign out → public trending.
- Revoke the app's access at myaccount.google.com → Home falls back with "Sign in again".
- App language Russian with system country US (`ru-US`) → no HTTP 400; shelf titles in Russian.
- TV: card → player directly; remote only.
- Record which shapes were seen (titles, chips present or not) in the PR, without any personal content.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | No new client or host. Personal data via the existing `AuthenticatedYouTube` (HTTPS `www.youtube.com/youtubei/v1`); public via the plain NewPipe client; images via the plain Coil client with its host allow-list. |
| 3.2 Tokens | Yes (indirect) | Home never sees tokens; authorization only through `createGoogleApiClient`/`GoogleAuth` inside `:data:youtube-innertube` (AC-8). |
| 3.3 Auth-header isolation | Yes | `:feature:home` depends only on `:data:youtube-api`/`:data:auth-api` (AC-11); public trending stays on the unauthenticated client, so guest data and account data never share a client or a cache (AC-17, AC-18). |
| 3.4 Backups | Yes | Nothing persisted (AC-27). Only public `i.ytimg.com` thumbnails enter the existing image disk cache (accepted, as in library). Note for shared TVs: the disk cache is not partitioned per account and is not cleared on sign-out or switch, so thumbnails of a previous account's recommendations may stay on disk (in the app's private cache directory, excluded from backups) until evicted; they are never shown to another identity, because rows are dropped on every identity change (AC-17, AC-18). Clearing the cache on identity change is a possible follow-up. |
| 3.5 Android components | No | No components, intents or permissions. |
| 3.6 Updates | No | Browse IDs and parser rules change only by release. |
| 3.7 Remote JS | No | JSON only; titles shown as plain text. |
| 3.8 Logs | Yes | No titles, chips, IDs, tokens or account data in logs or `toString()` (AC-8, AC-26). |
| 3.9 Privacy | Yes | Personal feed only for the active account, dropped on every identity change, never shown to a guest or another account (AC-17, AC-18); fixtures synthetic/scrubbed (AC-9); live checks manual with the user's account (§4.3). |
| 3.10 Supply chain | Yes | No new dependencies (AC-29). |
| 3.11 R8 | Yes | New page-token kinds use the existing `@Serializable` classes; verified by release builds in `prePr`. |
| 3.12 DIAL/cast | No | — |

## 6. Dependencies

- Merged prerequisites: `features-public` (Home, `ContentRow`, cards, `Pager`, AC-51 navigation), `innertube`
  (#26, plus the `hl` fix in #45), `auth` with `loadState` (library §3.9), `library` (`libraryModule` binding of
  `AuthenticatedYouTube`, `FakeAuthRepository` with `Loading`), `settings-feature` (account switch/sign-out UI).
- Shared-file changes (additive): `AuthenticatedYouTube.kt`, `FakeAuthenticatedYouTube`,
  `AuthenticatedYouTubeContract`, `TvParser`, `PageTokens` kinds, `tools/generate_synthetic_fixtures.py` + new
  fixture scenarios, `:feature:home` build file (`:data:auth-api`), `:core:resources` strings,
  `FeaturesModule.kt`, `TelvyApp.kt`, and doc updates: innertube §3.2/§3.3 table (new methods, parser rules),
  features-public §3.4 (guest-only trending + pointer here), library §2 ("Recommendations on Home" now this task),
  app-shells AC-11 note.
- Consumers: none new. `remote-control` and `voice-search` are unaffected.

## 7. Resolved decisions

The user accepted every proposal below as written.

1. **Are the endpoints and shapes right?** Captures are third-party and partly from 2021. *Decision:* implement
   against synthetic fixtures modelled on the shapes in §1.1, and confirm with `recordFixtures` on a dedicated test
   account when one exists; until then, the manual checks of §4.3 on the user's account are the confirmation, and any
   difference is fixed in PR-H2 with a spec update (no personal data committed).
2. **Chips are A/B-dependent; are fixed topics enough as "categories"?** *Decision:* yes — always show
   `For you` + topics (Music, Gaming, News, Sports), and add server chips when YouTube returns them. A topic that
   does not work for an account is hidden (AC-21), so the row never shows dead chips.
3. **Untitled grid shelves: merge into one row, or render as a grid?** *Decision:* merge into the previous row
   (AC-15). It matches the existing row-based Home and D-pad model; a grid block can be revisited after device
   testing.
4. **Subscriptions row on Home?** *Decision:* no; Subscriptions stay in Library. YouTube's own home already mixes in
   subscription uploads, a second feed doubles requests on every Home open, and Library already has the full
   paged feed with the channel row. Revisit if users ask for it.
5. **A "Personalised Home" privacy toggle (shared TVs)?** *Decision:* not now. Signing out (or switching) already
   returns to the public Home, and the account is visible in Settings. It can be a `settings-feature` follow-up
   (`PersonalizedHomeEnabled`, default on) without API changes.
6. **Fall back to public Home on transient errors (Network/5xx), not only on 400/401?** *Decision:* yes, for the
   For-you first page — a signed-in user always sees content, with Retry in the notice. Chip/topic failures show an
   inline error instead, because the user chose that category.
7. **Account loading timeout value.** *Decision:* 3 s (keyring access on Desktop/Linux can be slow); after it the
   public Home is shown and replaced once the account loads (AC-13).
8. **Keep `recommendations()`?** *Decision:* keep it (implemented on top of `homeFeed`) for API stability; it has no
   other consumer and can be removed later.
