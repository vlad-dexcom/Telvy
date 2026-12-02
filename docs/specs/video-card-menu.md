# Spec: video-card-menu

Task `video-card-menu` (user request, 2026-12-01, before the release): "add a 'Go to channel' item to the menu of
video cards on Home", extended by the user in the spec review to Search, Playlist and Library (§7 decision 1).
It builds on `continue-watching` ([spec](continue-watching.md): `Modifier.itemMenu`, `ItemMenu`, `itemMenuKeyGuard`,
the Continue watching row and its focus rules, §3.5–§3.6), `features-public` ([spec](features-public.md): Home §3.4,
Search, Playlist, `ChannelRoute` and AC-48, `YouTubeSource.videoDetails`), `library` ([spec](library.md): Library
sections, guest history), `home-personalized` ([spec](home-personalized.md): personal rows, identity rules),
`innertube` ([spec](innertube.md): 2026 TV tiles, `ChannelRef.id` optional since #71), `screens-restyle`
(`TelvySheet`, `TelvyNotice`, Search/Library/Channel restyle) and `tv-performance` ([spec](tv-performance.md): perf
gates for rows).
Status: **accepted**. The user decided every open question of the spec PR (2026-12-01); decisions are in §7. The
implementation PR must reference the `AC-n` IDs below in test names or KDoc and in its description.

Why a new spec and not an amendment: `continue-watching` is accepted and implemented. This task makes the item menu
a feature of video cards on four screens, adds a menu entry whose target may have to be looked up over the network
(entry states, cancellation, failure) with a shared helper, new strings and icons, and its own acceptance criteria.
`continue-watching` gets small amendments only (§6).

## 1. Goal

Every **video card on Home, Search, Playlist and Library** gets the item menu that the Continue watching row already
has (held OK / Menu key on a TV remote, long tap on a phone, right-click / mouse long press / Shift+F10 on Desktop).
The menu has the entry **Go to channel**, which opens the video's channel (`ChannelRoute`). Continue watching cards
keep **Remove from watch history** as the last entry.

| Screen | Cards with the menu | Menu entries |
|---|---|---|
| Home | Continue watching row | Go to channel, Remove from watch history |
| Home | public sections (guest, fallback); `ContentItem.VideoItem` in personal rows (every chip) | Go to channel |
| Search | `ContentItem.VideoItem` results (every filter) | Go to channel |
| Playlist | the playlist's video entries (public and account playlists, `Slot.Item`) | Go to channel |
| Library | `ContentItem.VideoItem` in every section grid (Subscriptions feed, History, Watch later, Liked; guest and account) | Go to channel |
| all | channel and playlist cards; skeleton/placeholder slots | no menu (unchanged) |
| Channel screen, Video screen related row, player (Up next, end screen) | — | no menu (§2) |

Many cards do not carry their channel ID: the 2026 TV home and history tiles (innertube, #71) expose only the
channel's name, so `Video.channel.id` is `null`. For those cards the ID is **looked up when the menu opens** (§3.2)
with the existing public `YouTubeSource.videoDetails` call, the one the Video screen makes; no request is made for a
card whose menu is never opened.

| Module | Change |
|---|---|
| `:core:ui` | `ItemMenuAction` gains `busy` and `keepsMenuOpen`; `ItemMenu` gains an optional `notice` (§3.1). `ChannelLookup` (shared state holder) and `goToChannelAction` (§3.2). Two icons (§3.6). |
| `:feature:home` | Item menu on every Home video card; the open menu's state generalised from Continue watching to all rows; a `ChannelLookup` in `HomeViewModel`; focus rules (§3.3–§3.5). |
| `:feature:search` | Item menu on video results; a `ChannelLookup` in `SearchViewModel` (§3.3). |
| `:feature:playlist` | Item menu on video entries; a `ChannelLookup` in `PlaylistViewModel` (§3.3). |
| `:feature:library` | Item menu on video cards; `LibraryViewModel` gains a `YouTubeSource` parameter for the lookup (§3.3). |
| `:core:resources` | New en/ru strings (§3.6). |
| `:app:shared` | `LibraryViewModel(…, source = get())` in `libraryModule`; every screen's `onOpenChannel` already opens `ChannelRoute`. |
| docs | `continue-watching` §2, §3.6, AC-17 and §7 decision 8; `library` §2; `telvy-plan.md` §7 task row (§6). |

## 2. Out of scope

- Item menus on the **Channel screen** (it is that channel; user decision, §7 decision 1), the Video screen's related
  row and the player (Up next, end screen, overlay).
- Other menu entries (Add to Watch later, Not interested, Share, Save to playlist), including removing items from
  Library History, Watch later or Liked (continue-watching §7 decision 8 still holds).
- Menus on channel and playlist cards.
- A new InnerTube or NewPipe request for channel lookup: this task reuses `videoDetails`; a lighter lookup is a
  follow-up if it is too slow (§7 decision 2).
- Pre-fetching channel IDs for whole rows, persisting looked-up IDs, or changing how feeds are parsed.
- Visual changes to cards, rows or the menu beyond the entry icons and the in-menu notice.

## 3. Public interfaces

Signatures are normative for names and semantics. Minor shape changes (extra default parameters, helpers, private
names) are allowed if this spec is updated in the same PR. All code uses `explicitApi()`.

### 3.1 Item menu (`:core:ui`, package `tv.telvy.core.ui.component`, additive)

```kotlin
public data class ItemMenuAction(
    val label: String,
    val icon: TelvyIcon? = null,
    /**
     * The entry is working (e.g. looking up its target): it stays focusable and announced, shows a small progress
     * indicator instead of [icon], and presses are ignored.
     */
    val busy: Boolean = false,
    /** Selecting the entry runs [onClick] and leaves the menu open (the caller closes it when done). */
    val keepsMenuOpen: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
public fun BoxScope.ItemMenu(
    title: String,
    actions: List<ItemMenuAction>,
    onDismissRequest: () -> Unit,
    /** Shown between the title and the entries (e.g. a failure); announced as a live region. */
    notice: String? = null,
)
```

- A `busy` entry keeps focus (it is never disabled, so focus does not jump while it works); its button reports
  `stateDescription` = `item_menu_working` for accessibility. Its `onClick` is not invoked. The progress indicator is
  a static open ring reported as an indeterminate progress bar (Telvy animations must be finite, designsystem-v2
  §3.6 M1, detekt `InfiniteAnimation`).
- `keepsMenuOpen = false` keeps today's behaviour (close, then run). `keepsMenuOpen = true` runs `onClick` without
  closing.
- `notice` uses `TelvyNotice(tone = TelvyTone.Error, liveRegion = true)`. Focus stays on the entry that was focused.
- Existing callers compile unchanged (new parameters have defaults; `onClick` stays the last parameter so trailing
  lambdas keep working).

### 3.2 Channel lookup (`:core:ui`, package `tv.telvy.core.ui.component`)

One helper, used by the four screens' view models, so the rules below are implemented and tested once. It lives in
`:core:ui` (every feature already depends on it; it depends on `:core:model`/`:core:common` only, not on
`:data:youtube-api`), so the request is passed in as a function.

```kotlin
/** State of "Go to channel" for the open menu (never logged; toString() prints only the state name). */
public sealed interface ChannelTarget {
    public val video: VideoId
    /** [opening]: the user selected the entry; open as soon as the ID is known. */
    public data class Resolving(override val video: VideoId, val opening: Boolean) : ChannelTarget
    public data class Resolved(override val video: VideoId, val channel: ChannelId) : ChannelTarget
    public data class Failed(override val video: VideoId, val error: AppError) : ChannelTarget
}

/**
 * Owned by a view model ([scope] = viewModelScope). [details] returns the video as the public source sees it
 * (callers pass `{ source.videoDetails(it).map { d -> d.video } }`).
 */
public class ChannelLookup(
    private val scope: CoroutineScope,
    private val details: suspend (VideoId) -> AppResult<Video>,
    timeout: Duration = ChannelLookupTimeout,
) {
    /** Non-null while a menu of an ID-less card is open. */
    public val target: StateFlow<ChannelTarget?>
    /** One-shot: open this channel now (the menu closes first). Cleared by [opened]. */
    public val toOpen: StateFlow<ChannelId?>

    /** The menu of [video] opened: start a lookup if its channel ID is missing and not cached. */
    public fun prepare(video: Video)
    /** "Go to channel" selected: open now, or once resolved; after a failure, retry. */
    public fun open(video: Video)
    /** The menu closed (Back, another entry, row change): cancel the lookup, forget the state. */
    public fun close()
    /** The UI navigated to [toOpen]. */
    public fun opened()
    /** Identity switch (Home, Library): [close] and clear the cache. */
    public fun reset()
}

public val ChannelLookupTimeout: Duration = 15.seconds

/** The "Go to channel" entry for [video] in [target]'s state (label, icon, busy, keepsMenuOpen). */
@Composable
public fun goToChannelAction(video: Video, target: ChannelTarget?, onOpen: () -> Unit): ItemMenuAction
```

Shared screen helpers (same package; added in PR-M1 so the four screens implement §3.3–§3.4 once):

```kotlin
/** Implemented by the four view models; each delegates to its ChannelLookup. */
public interface ChannelMenuHost {
    public fun prepareChannel(video: Video)
    public fun openChannel(video: Video)
    public fun closeChannel()
    public fun channelOpened()
}

/** Saveable open-menu state (container key, video ID, index; CardMenu.Saver) and the cards' focus registry. */
@Stable public class CardMenu { public val open: CardRef?; public fun open(card: CardRef, restoreFocus: Boolean = true); public fun close() }
public data class CardRef(val container: String, val video: String, val index: Int)

/** Modifier.itemMenu with Go to channel (+ extraActions), accessibility actions and focus registration. */
@Composable public fun Modifier.videoCardMenu(menu: CardMenu, host: ChannelMenuHost, container: String, video: Video,
    index: Int, extraActions: List<ItemMenuAction> = emptyList(), restoreFocus: Boolean = true, onOpen: () -> Unit = {}): Modifier

/** The open menu: prepare/close the lookup, consume toOpen once (LaunchedEffect keyed on it), return focus (§3.4). */
@Composable public fun BoxScope.VideoCardMenuOverlay(menu: CardMenu, video: Video?, target: ChannelTarget?,
    toOpen: ChannelId?, host: ChannelMenuHost, onOpenChannel: (ChannelId) -> Unit,
    extraActions: List<ItemMenuAction> = emptyList(), onNavigate: (CardRef?) -> Unit = {},
    fallbackFocus: suspend () -> Unit = {})
```

`ChannelTarget.Failed` carries an `AppError` of the upstream type with a fixed, generic message (never the upstream
text, which may contain the video ID).

Rules:

1. **Known ID**: `video.channel.id != null` → no lookup, no request. `open` sets `toOpen` to that ID immediately;
   the UI closes the menu, calls the screen's `onOpenChannel`, then `opened()`.
2. **Missing ID**: `prepare` checks the in-memory cache (video ID → channel ID, at most 64 entries, LRU, never
   persisted; one cache per `ChannelLookup`, i.e. per screen); on a miss it starts **one** `details(video.id)` call
   (`Resolving(opening = false)`). Nothing is requested for cards whose menu is never opened.
3. **Validation** (§5 3.1): the result counts only if the returned video's ID equals `video.id` and its
   `channel.id` is non-null (a `ChannelId` already matched `UC[A-Za-z0-9_-]{22}` when it was built); otherwise
   `Failed(Parsing)`. `ChannelRoute.channelIdOrNull()` validates again at the destination (features-public AC-48).
4. **Selecting the entry** while `Resolving` → `Resolving(opening = true)`: the entry turns `busy` with the label
   `item_menu_opening_channel`; on success `toOpen` is set and the menu closes. While `Failed` → a new call
   (`Resolving(opening = true)`): the entry is its own Retry (§7 decision 3).
5. **Failure**: `Failed(error)` shows `item_menu_channel_failed` as the menu's `notice`; the entry stays enabled and
   focused. A lookup that does not finish within `ChannelLookupTimeout` (15 s) fails with `AppError.Network`
   (message "Channel lookup timed out"). A video the public source cannot read (private, members-only, age-restricted
   without sign-in, removed) fails the same way: the outcome is known only after the request, so the entry is never
   hidden or disabled.
6. **Lifetime**: one lookup at a time; `close()` and `prepare` of another video cancel the previous call. A result
   for a video that is no longer the open menu's is dropped. The lookup is unauthenticated (`videoDetails` is public),
   so no account data is involved; Home and Library still call `reset()` on an identity switch, which also closes
   their menus (continue-watching AC-14).
7. Successful lookups fill the cache; the NewPipe extraction cache (`StreamInfoCache`) also keeps the details, so
   playing that video right after reuses them.

### 3.3 Screens (`:feature:home`, `:feature:search`, `:feature:playlist`, `:feature:library`)

Common to all four:

- Every video card listed in §1 gets `Modifier.itemMenu(actions = …, onOpen = …)`. The entries, in this order (§7
  decision 5): **Go to channel** (`goToChannelAction`, focused when the menu opens), then, on Home's Continue
  watching cards only, **Remove from watch history** (`continue_watching_remove`, icon `TelvyIcon.Delete`; behaviour
  unchanged, continue-watching §3.5).
- Each view model owns one `ChannelLookup(viewModelScope, { source.videoDetails(it).map { d -> d.video } })` and
  exposes its `target` and `toOpen` in its UI state (`channelTarget`, `channelToOpen`) plus `prepareChannel(video)`,
  `openChannel(video)`, `closeChannel()`, `channelOpened()` delegating to it (`ChannelMenuHost`).
- Search's container key is `"<filter>:g<generation>"`, where `SearchUiState.generation` is incremented by every
  search (new query or filter).
- The **open menu** is screen UI state (saveable, only IDs and indices): the card's video ID, its container key (the
  row key, Search filter + query generation, the playlist ID, the Library section) and its index. The same video in
  two rows is two different menus. The menu closes when its container or its item disappears (reload, new query,
  filter/chip/section change, identity switch, refresh).
- The **menu title** is the branded title (DeArrow when available, `LocalVideoBranding`), as on Home today.
- **Accessibility custom actions** on each card: "More options" and one per entry (continue-watching §3.6). Invoking
  "Go to channel" when the ID is known navigates directly; when it is not, it opens the menu and starts the lookup
  in the *opening* state, so the result is announced in the menu.
- Opening a menu, its lookup and its entries never change the screen's list state; no row or grid recomposes because
  a menu opened (tv-performance: immutable lists, stable keys). A card's `actions` are remembered per card key.

Per screen:

- **Home**: `ContinueWatchingUi` becomes `CardMenuUi` (row key `cw:i<n>`, a section's `category.name`, a personal
  row's `key`); `HomeViewModel` already has `source`; `reset()` on identity switch.
- **Search**: results of every filter; while the menu is open the search field, suggestions and voice input do not
  react to keys (the menu is a modal layer). A new query or filter closes the menu.
- **Playlist**: the playlist's entries (not the header's channel button, which stays as is; the menu opens the
  **video's** channel, which may differ from the playlist owner). Placeholder slots have no menu.
- **Library**: every section's video cards (guest local History included). `LibraryViewModel` gains
  `source: YouTubeSource` (wired in `libraryModule`; `LazyYouTubeSource`, so Koin start still creates no
  `HttpClient`, app-shells AC-11). Guest history rows usually carry the channel ID (no request); account feed tiles
  often do not. `reset()` on identity switch. History removal stays out of scope (§2).

### 3.4 Focus and Back (every screen)

- **Menu open** (TV, Desktop with keyboard focus): focus on "Go to channel" (the first entry).
- **Menu closed with Back** (or Escape, or a tap on the scrim): focus returns to the invoking card. For Home's
  Continue watching cards this is today's rule (continue-watching §3.5). For other cards: the card that opened the
  menu registers its `FocusRequester` while the menu is open; if that card is gone (reload), focus goes to the card now
  at the same index in that container, else its last card, else the screen's own entry/initial-focus rule.
- **Go to channel**: the menu closes, then `ChannelRoute` opens through the screen's existing `onOpenChannel` (one
  navigation per selection); the Channel screen applies its own initial focus (screens-restyle S2).
- **Back from the Channel screen** returns to the screen with focus on the invoking card: Home's Continue watching
  cards use the existing return-from-player mechanism (`playId`/`playIndex`, renamed `routeId`/`routeIndex`) with the
  same fallbacks (continue-watching AC-23); every other card uses its screen's existing "return from another route"
  rule (the last focused element), unchanged.
- On Android 16 Back closes the menu through `ModalStack.handleBack()` once per press (unchanged). A busy entry does
  not block Back: Back closes the menu and cancels the lookup.
- **Phone**: the menu is a bottom sheet (unchanged); no focus rules.

### 3.5 Desktop and phone input

Unchanged from continue-watching §3.6: right-click, mouse long press and Shift+F10 / the context-menu key on Desktop;
long tap with haptics on a phone. On Search, a right-click on a result card opens the menu, never the text field's
context menu.

### 3.6 Strings and icons

| Key | English | Russian |
|---|---|---|
| `item_menu_go_to_channel` | Go to channel | Перейти на канал |
| `item_menu_opening_channel` | Opening channel… | Открываем канал… |
| `item_menu_channel_failed` | Couldn't open the channel. Check your connection and try again. | Не удалось открыть канал. Проверьте подключение и попробуйте ещё раз. |
| `item_menu_working` | Loading | Загрузка |

Plain `'` and `"` in values (Compose resources do not unescape `\'`). `HardcodedUiText` passes.

Icons on both entries (§7 decision 4; `TelvyIcon`, Material Symbols Outlined 24 px, Apache-2.0; NOTICE lists the
icon names and gets the two new ones): `AccountBox` (`account_box`) for Go to channel, `Delete` (`delete`) for Remove
from watch history. `AccountCircle` is not reused: it already means "your account" in the account switcher.

## 4. Acceptance criteria

### 4.0 Implementation PR

One PR, **PR-M1**: §3.1–§3.6 (AC-1…AC-20). Tests run offline: `ChannelLookup` tests in `:core:ui` with a fake
`details` function (gate, call counter) and virtual time; VM tests with `FakeYouTubeSource` (gated `videoDetails`),
`FakeContinueWatchingSource`, `FakeAuthenticatedYouTube`, `FakeAuthRepository` and a `RecordingLogSink`; UI tests in
`desktopTest` with TV/Phone/Desktop windows (1920×1080, 360×640, 1280×800 dp) sized with
`runDesktopComposeUiTest(w, h)`; the Android 16 Back path in `:app:shared` `androidHostTest`.

### 4.1 PR-M1 — `ChannelLookup` and item menu (`:core:ui`)

- AC-1 Known ID: `prepare` + `open` of a video whose `channel.id` is set → `toOpen` is that ID, **zero** `details`
  calls.
- AC-2 Lazy lookup: `prepare` of an ID-less video makes exactly one call; `prepare` of the same video after success
  makes none (cache); `open` while `Resolving` makes none and sets `opening = true`; on success `toOpen` is set; the
  65th distinct video evicts the least recently used entry.
- AC-3 Validation: a result for another video, or with `channel.id == null` → `Failed(Parsing)`, no `toOpen`. A
  `Failure(Network)` → `Failed`; `open` then makes exactly one new call.
- AC-4 Timeout: a held call → `Failed(AppError.Network)` after `ChannelLookupTimeout`, not before.
- AC-5 Lifetime: `close()` during a held call cancels it (the fake sees cancellation) and a late success changes no
  state; `prepare(B)` while A's lookup runs cancels A, and A's late result is dropped; `reset()` clears `target`,
  `toOpen` and the cache.
- AC-6 `ItemMenu`: a `busy` entry keeps focus, ignores Enter/click, shows the progress indicator and has
  `stateDescription` "Loading"; a `keepsMenuOpen` entry runs without closing the menu; `notice` is a live region and
  does not move focus; existing callers (`continue-watching` AC-17…AC-24 tests) pass unchanged.

### 4.2 PR-M1 — screens

- AC-7 (VM, all four) Wiring: each VM's `prepareChannel`/`openChannel` reach `source.videoDetails` only for ID-less
  videos and only after `prepareChannel`; rendering a screen with 20 ID-less cards makes zero `videoDetails` calls;
  Home and Library clear the lookup on identity switch.
- AC-8 (UI, TV) Home: holding OK on a card of a public section, of a personal row (any chip) and of Continue watching
  opens `ItemMenu` with focus on "Go to channel" and does not navigate; a short OK still opens the player; the Menu
  key opens it too. Continue watching shows exactly [Go to channel, Remove from watch history]; feed cards exactly
  [Go to channel]. Channel and playlist cards open no menu.
- AC-9 (UI, TV) Search: a held OK on a video result (filters All and Videos) opens the menu with [Go to channel];
  channel and playlist results open none; while the menu is open, typed keys and the voice key do not reach the
  search field; a new query closes it.
- AC-10 (UI, TV) Playlist: a held OK on an entry opens the menu; "Go to channel" opens the **video's** channel (a
  fixture entry whose channel differs from the playlist owner); placeholder slots open none.
- AC-11 (UI, TV) Library: a held OK on a video card of each section (guest History and account History, Watch later,
  Liked, Subscriptions feed) opens the menu with [Go to channel]; channel cards of the Subscriptions row open none; a
  section change closes it.
- AC-12 (UI, Phone) On each screen a long tap on a video card opens the bottom sheet with "Go to channel"; a tap
  opens `VideoRoute` (or plays, per that screen's rule).
- AC-13 (UI, Desktop) On each screen right-click, mouse long press and Shift+F10 on a video card open the menu; a
  click keeps its current action; on Search the right-click never opens the text field's context menu.
- AC-14 (UI, `TelvyApp`) Navigation, for one card per screen: with a known ID, selecting "Go to channel" closes the
  menu and shows the Channel screen for that ID (one back-stack entry). With an ID-less card and a gated fake: the
  entry is `busy`, labelled "Opening channel…", pressing it again does nothing; releasing the fake navigates. A
  failure shows the notice (live region), focus stays on the entry, pressing it retries.
- AC-15 (UI, TV) Focus: Back from the menu returns focus to the invoking card on each screen; with the card's
  container reloaded while the menu is open, the menu closes and focus follows §3.4. Back from the Channel screen
  returns focus to the invoking card for a Home feed card, a Continue watching card (also when the source moved it,
  continue-watching AC-23), a Search result, a Playlist entry and a Library card.
- AC-16 (UI) Back while busy closes the menu, cancels the lookup, no navigation afterwards; on the `android16Back`
  path one Back closes the menu only (no screen Back).
- AC-17 (UI) Accessibility: each card with the menu exposes custom actions "More options" and "Go to channel" (plus
  "Remove from watch history" on Continue watching cards); invoking "Go to channel" navigates (known ID) or opens the
  menu in the opening state (missing ID).
- AC-18 Strings and icons: the §3.6 keys exist in `values` and `values-ru` (parity test); the Russian locale shows
  "Перейти на канал"; both entries show their icon; long Russian labels fit the TV side panel and the phone sheet.
- AC-19 Logs and `toString()`: with `Log.minLevel = Verbose`, the screens' menu tests record no video ID, channel ID,
  title or channel name; the four UI states' `toString()` and `ChannelTarget.toString()` contain none of them.
- AC-20 Build and dependencies: no feature adds a module dependency (`verifyFeatureDependencies`), `:core:ui` adds
  none, `verifyYouTubeApiIsolation` passes, no new network endpoint; `./gradlew prePr` passes; Kover thresholds hold
  for `:core:ui`, `:feature:home`, `:feature:search`, `:feature:playlist`, `:feature:library`. **Perf gate**
  (tv-performance; rows and cards are a hot path): `focus`, `focusfast`, `rows`, `rowsfast` and `search` on a TV
  emulator, fossRelease, interleaved with `main`: jank within ~3 pp and p90 frame time within ~3 ms of `main`; the
  numbers and the measured `videoDetails` lookup time (§7 decision 2) go in the PR description.

### 4.3 Manual checks (PR-M1 description)

- TV emulator, phone emulator, Desktop: on Home (a guest trending card, a signed-in personal card without channel ID,
  a Continue watching card), Search, a playlist and Library History → menu → Go to channel opens the right channel;
  Back returns to the card.
- Network off on an ID-less card: the failure notice appears; Retry works after reconnecting.
- Russian locale: the menu fits.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | No new endpoint: the existing public `videoDetails` (NewPipe, `HttpsOnly`, TLS 1.2+), started only when a menu of an ID-less card opens, one at a time per screen, cancelled on close, 15 s timeout. The channel ID from the response is validated (`ChannelId` regex, same video ID, AC-3) and again by `ChannelRoute.channelIdOrNull()`; no server-provided URL is followed. |
| 3.2 Tokens | No | The lookup is unauthenticated; no token is read or sent. |
| 3.3 Auth-header isolation | No (unchanged) | `videoDetails` never carries account auth. Home and Library reset the lookup and its cache on identity switch (AC-5, AC-7). |
| 3.4 Backups | No | Nothing persisted (the cache is in memory). |
| 3.5 Android components | No | No components, intents or permissions. |
| 3.6 Updates | No | — |
| 3.7 Remote JS | No | Titles and labels are plain text. |
| 3.8 Logs | Yes | No video ID, channel ID, title or channel name in logs, `AppError.message` or `toString()` (AC-19); failures are logged by error type only. |
| 3.9 Privacy | Yes | Looking up a video's channel sends the same public request as opening the Video screen, only after the user explicitly opens the menu. The cache is per screen, in memory, and reset on identity switch. |
| 3.10 Supply chain | Yes | No new dependencies; the icon path data is Material Symbols (Apache-2.0, attributed in NOTICE; `account_box` and `delete` are added to its icon list). |
| 3.11 R8 | Yes | No reflection or serialization added; release builds in `prePr`. |
| 3.12 DIAL/cast | No | — |

## 6. Dependencies

- **Merged prerequisites**: `continue-watching` PR-C1/PR-C2 (#79: `itemMenu`, `ItemMenu`, Continue watching row),
  innertube TV tiles without channel ID (#71), features-public PR-D (Channel/Playlist screens, `ChannelRoute`,
  AC-48), `library` PR-L1/L2, screens-restyle S1/S2, navigation-restyle §3.8 (#93).
- **Spec amendments in this spec PR**: `continue-watching` §2 (Go to channel moves out of "out of scope"), §3.6
  (`ItemMenuAction` gains `busy`/`keepsMenuOpen`, `ItemMenu` gains `notice`), AC-17 ("Other Home cards open no menu"
  and "focus on Remove" superseded by AC-8 here), §7 decision 8 (Library gets a menu, still without removal);
  `library` §2 (the menu with Go to channel is in scope via this spec); `telvy-plan.md` §7 (new task row).
- **Shared files**: `ItemMenu.kt`, `TelvyIcons.kt`, `NOTICE` (icon list), `ContinueWatching.kt`, `HomeScreen.kt`,
  `HomeState.kt`, `HomeViewModel.kt`, `SearchScreen.kt`, `SearchViewModel.kt`, `PlaylistScreen.kt`,
  `PlaylistViewModel.kt`, `LibraryScreen.kt`, `LibraryViewModel.kt`, `LibraryModule.kt`, `strings.xml` (en/ru), the
  screens' UI tests.

## 7. Resolved decisions

Decisions of the user on the spec PR's open questions (2026-12-01):

1. **Screens** (user): Home, **Search, Playlist and Library** video cards get the menu now, in the same
   implementation; the Channel screen never does. The lookup is shared (`ChannelLookup`, §3.2) and owned by each
   screen's view model.
2. **Lookup call** (user): `YouTubeSource.videoDetails` for now. A lighter lookup (e.g. InnerTube `next`) is a
   follow-up if the measured lookup time (PR-M1 description) is regularly above ~2 s.
3. **Unresolvable channel** (user): keep the entry, show the error notice, retry on press; never hide or disable it.
4. **Icons** (user): on both entries (`AccountBox`, `Delete`).
5. **Order** (user): Go to channel first, Remove from watch history last.
