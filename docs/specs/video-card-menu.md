# Spec: video-card-menu

Task `video-card-menu` (user request, 2026-12-01, before the release): "add a 'Go to channel' item to the menu of
video cards on Home". It builds on `continue-watching` ([spec](continue-watching.md): `Modifier.itemMenu`,
`ItemMenu`, `itemMenuKeyGuard`, the Continue watching row and its focus rules, §3.5–§3.6), `features-public`
([spec](features-public.md): Home §3.4, `ChannelRoute` and AC-48, `YouTubeSource.videoDetails`), `home-personalized`
([spec](home-personalized.md): personal rows, identity rules), `innertube` ([spec](innertube.md): 2026 TV tiles,
`ChannelRef.id` optional since #71), `screens-restyle` (`TelvySheet`, `TelvyNotice`) and `tv-performance`
([spec](tv-performance.md): perf gates for Home rows).
Status: **draft**. Open questions are in §7; the implementation PR must reference the `AC-n` IDs below in test names
or KDoc and in its description.

Why a new spec and not an amendment: `continue-watching` is accepted and implemented. This task makes the item menu
a feature of **every** Home video card, adds a menu entry whose target may have to be looked up over the network
(entry states, cancellation, failure), new strings and icons, and its own acceptance criteria. `continue-watching`
gets small amendments only (§6).

## 1. Goal

Every **video card on Home** gets the item menu that the Continue watching row already has (held OK / Menu key on a
TV remote, long tap on a phone, right-click / mouse long press / Shift+F10 on Desktop). The menu has a new first
entry **Go to channel**, which opens the video's channel (`ChannelRoute`). Continue watching cards keep **Remove from
watch history** as the second entry.

| Card | Where | Menu entries |
|---|---|---|
| Continue watching | first Home row (continue-watching §3.5) | Go to channel, Remove from watch history |
| Public feed video | trending sections (guest, fallback) | Go to channel |
| Personal feed video | `ContentItem.VideoItem` in personal rows (every chip) | Go to channel |
| Channel and playlist cards in personal rows | — | no menu (unchanged) |

Many cards do not carry their channel ID: the 2026 TV home and history tiles (innertube, #71) expose only the
channel's name, so `Video.channel.id` is `null`. For those cards the ID is **looked up when the menu opens** (§3.3)
with the existing public `YouTubeSource.videoDetails` call, the one the Video screen makes; no request is made for a
card whose menu is never opened.

| Module | Change |
|---|---|
| `:core:ui` | `ItemMenuAction` gains `busy` and `keepsMenuOpen`; `ItemMenu` gains an optional `notice` (§3.1). Two icons (§3.5). |
| `:feature:home` | Item menu on every Home video card; the open menu's state generalised from Continue watching to all rows; `ChannelLookup` in `HomeViewModel`; focus rules (§3.2–§3.4). |
| `:core:resources` | New en/ru strings (§3.5). |
| `:app:shared` | None: `HomeScreen.onOpenChannel` already opens `ChannelRoute` (`NavController.openChannel`). |
| docs | `continue-watching` §2, §3.6 and AC-17 amended; `telvy-plan.md` §7 task row (§6). |

## 2. Out of scope

- Item menus on **other screens**: Search results, Channel screen tabs, Playlist entries, Library (History, Watch
  later, Liked, Subscriptions) and the Video screen's related row. Recommended as a post-release follow-up for
  Search, Playlist and Library (§7 Q1); the Channel screen never gets "Go to channel" (it is that channel).
- Other menu entries (Add to Watch later, Not interested, Share, Save to playlist).
- Menus on channel and playlist cards.
- A new InnerTube or NewPipe request for channel lookup: this task reuses `videoDetails` (§7 Q2).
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
  `stateDescription` = `item_menu_working` for accessibility. Its `onClick` is not invoked.
- `keepsMenuOpen = false` keeps today's behaviour (close, then run). `keepsMenuOpen = true` runs `onClick` without
  closing.
- `notice` uses `TelvyNotice(tone = TelvyTone.Error, liveRegion = true)`. Focus stays on the entry that was focused.
- Existing callers compile unchanged (new parameters have defaults; `onClick` stays the last parameter so trailing
  lambdas keep working).

### 3.2 Home cards (`:feature:home`)

- Every `VideoCard` on Home gets `Modifier.itemMenu(actions = …, onOpen = …)`: the Continue watching cards (as today),
  the public sections' cards (`PublicContent`) and the personal rows' `ContentItem.VideoItem` cards (`Entry`).
  Channel and playlist cards do not.
- The **entries**, in this order:
  1. **Go to channel** (`item_menu_go_to_channel`, icon `TelvyIcon.AccountBox`) on every video card, focused when the
     menu opens.
  2. **Remove from watch history** (`continue_watching_remove`, icon `TelvyIcon.Delete`) on Continue watching cards
     only; behaviour unchanged (continue-watching §3.5, the confirm dialog).
- **Accessibility custom actions** on each card: "More options" and one per entry (as continue-watching §3.6).
  Invoking "Go to channel" when the ID is known navigates directly; when it is not, it opens the menu and starts the
  lookup in the *opening* state (§3.3), so the result is announced in the menu.
- The **menu state** (`ContinueWatchingUi`, renamed `CardMenuUi`; saveable, only IDs and indices): the open card's
  video ID, the row key it was opened in (Continue watching `cw:i<n>`, a section's `category.name`, a personal row's
  `key`) and the return target (video ID + index in that row). The same video in two rows is two different menus. The
  menu closes when its row or its item disappears (row reload, chip change, identity switch, refresh), as today.
- The **menu title** is the branded title (`brandedTitle`, DeArrow when available), as today.
- Opening a menu, its lookup, and its entries never change `HomeUiState.sections`, personal rows or the Continue
  watching row; no row recomposes because a menu opened (tv-performance: rows hold immutable lists, stable keys).
  The `actions` list of a card is remembered per card key and depends only on the card's video and row.

### 3.3 Channel lookup (`HomeViewModel`)

```kotlin
/** The "Go to channel" target of the open menu (never logged; toString() prints only the state name). */
public sealed interface ChannelLookup {
    public val video: VideoId
    /** [opening]: the user selected the entry; navigate as soon as the ID is known. */
    public data class Resolving(override val video: VideoId, val opening: Boolean) : ChannelLookup
    public data class Resolved(override val video: VideoId, val channel: ChannelId) : ChannelLookup
    public data class Failed(override val video: VideoId, val error: AppError) : ChannelLookup
}

public class HomeViewModel(…) {
    /** The menu of [video] opened: start a lookup if its channel ID is missing and not cached. */
    public fun prepareChannel(video: Video)
    /** "Go to channel" selected: navigate now, or once resolved; after a failure, retry. */
    public fun openChannel(video: Video)
    /** The menu closed (Back, another entry, row change): cancel the lookup, forget the state. */
    public fun closeChannel()
    /** The UI navigated to [HomeUiState.channelToOpen]: clear it. */
    public fun channelOpened()
}

public data class HomeUiState(
    …,
    /** Lookup of the open menu's channel; null when no menu is open or its card carries the ID. */
    val channelLookup: ChannelLookup? = null,
    /** One-shot: open this channel now (the menu closes first). */
    val channelToOpen: ChannelId? = null,
)
```

Rules:

1. **Known ID**: `video.channel.id != null` → no lookup, no request. Selecting the entry sets `channelToOpen` to that
   ID immediately; the UI closes the menu and calls `onOpenChannel`, then `channelOpened()`.
2. **Missing ID**: `prepareChannel` checks the in-memory cache (video ID → channel ID, at most 64 entries, LRU,
   cleared on identity switch, never persisted); on a miss it starts **one** `source.videoDetails(video.id)` call
   (`Resolving(opening = false)`). Nothing is requested for cards whose menu is never opened.
3. **Validation** (§5 3.1): the result counts only if `details.video.id == video.id` and `details.video.channel.id`
   is non-null (a `ChannelId` already matched `UC[A-Za-z0-9_-]{22}` when it was built); otherwise `Failed(Parsing)`.
   `ChannelRoute.channelIdOrNull()` validates again at the destination (features-public AC-48).
4. **Selecting the entry** while `Resolving` → `Resolving(opening = true)`: the entry turns `busy` with the label
   `item_menu_opening_channel`; on success `channelToOpen` is set and the menu closes. While `Failed` → a new call
   (`Resolving(opening = true)`), i.e. the entry is its own Retry.
5. **Failure**: `Failed(error)` shows `item_menu_channel_failed` as the menu's `notice`; the entry stays enabled.
   A lookup that does not finish within `ChannelLookupTimeout` (15 s) fails with `AppError.Network` (message "Channel lookup timed out").
   A video the public source cannot read (private, members-only, age-restricted without sign-in, removed) fails the
   same way: there is no hidden or disabled state, because the outcome is known only after the request.
6. **Lifetime**: one lookup at a time; `closeChannel()` (menu closed for any reason) and `prepareChannel` of another
   video cancel the previous call. A result for a video that is no longer the open menu's is dropped. An identity
   switch closes the menu (continue-watching AC-14) and therefore cancels the lookup; `videoDetails` is public, so no
   account data is involved either way.
7. **Successful lookups fill the cache**; the NewPipe extraction cache (`StreamInfoCache`) also keeps the details, so
   playing that video right after reuses them.

### 3.4 Focus and Back

- **Menu open** (TV, Desktop with keyboard focus): focus on "Go to channel" (the first entry).
- **Menu closed with Back** (or Escape, or a tap on the scrim): focus returns to the invoking card. For Continue
  watching cards this is today's rule (continue-watching §3.5). For feed cards: the card that opened the menu
  registers its `FocusRequester` in `HomeFocus` while the menu is open; if that card is gone (row reloaded), focus
  goes to the card now at the same index in that row, else the row's last card, else Home's entry rule
  (`HomeFocus.enter`).
- **Go to channel**: the menu closes, then `ChannelRoute` opens through the existing `onOpenChannel` (one
  navigation per selection); the Channel
  screen applies its own initial focus (screens-restyle S2).
- **Back from the Channel screen** returns to Home with focus on the invoking card: Continue watching cards use the
  existing return-from-player mechanism (`playId`/`playIndex`, renamed `routeId`/`routeIndex`) with the same
  fallbacks (continue-watching AC-23); feed cards use Home's existing "return from another route" rule (the last
  focused element, `HomeFocus.entryTarget`), unchanged.
- On Android 16 Back closes the menu through `ModalStack.handleBack()` once per press (unchanged). A busy entry does
  not block Back: Back closes the menu and cancels the lookup.
- **Phone**: the menu is a bottom sheet (unchanged); no focus rules.

### 3.5 Strings and icons

| Key | English | Russian |
|---|---|---|
| `item_menu_go_to_channel` | Go to channel | Перейти на канал |
| `item_menu_opening_channel` | Opening channel… | Открываем канал… |
| `item_menu_channel_failed` | Couldn't open the channel. Check your connection and try again. | Не удалось открыть канал. Проверьте подключение и попробуйте ещё раз. |
| `item_menu_working` | Loading | Загрузка |

Plain `'` and `"` in values (Compose resources do not unescape `\'`). `HardcodedUiText` passes.

Icons (`TelvyIcon`, Material Symbols Outlined 24 px, Apache-2.0; NOTICE lists the icon names and gets the two new ones): `AccountBox` (`account_box`) for
Go to channel, `Delete` (`delete`) for Remove from watch history. `AccountCircle` is not reused: it already means
"your account" in the account switcher.

## 4. Acceptance criteria

### 4.0 Implementation PR

One PR, **PR-M1**: §3.1–§3.5 (AC-1…AC-16). Tests run offline: VM tests with `FakeYouTubeSource` (gated
`videoDetails`, call counter), `FakeContinueWatchingSource`, `FakeAuthenticatedYouTube`, virtual time and a
`RecordingLogSink`; UI tests in `desktopTest` with TV/Phone/Desktop windows (1920×1080, 360×640, 1280×800 dp) sized
with `runDesktopComposeUiTest(w, h)`; the Android 16 Back path in `:app:shared` `androidHostTest`.

### 4.1 PR-M1

- AC-1 (VM) Known ID: `prepareChannel` + `openChannel` of a video whose `channel.id` is set → `channelToOpen` is that
  ID, **zero** `videoDetails` calls.
- AC-2 (VM) Lazy lookup: rendering Home with 20 ID-less cards makes zero `videoDetails` calls; `prepareChannel` makes
  exactly one; a second `prepareChannel` of the same video (menu reopened) after success makes none (cache);
  `openChannel` while `Resolving` makes none and sets `opening = true`; on success `channelToOpen` is set.
- AC-3 (VM) Validation: details of another video, or with `channel.id == null` → `Failed(Parsing)`, no
  `channelToOpen`. A `Failure(Network)` → `Failed`; `openChannel` then makes exactly one new call.
- AC-4 (VM) Timeout: a held `videoDetails` → `Failed(AppError.Network)` after `ChannelLookupTimeout`, not before.
- AC-5 (VM) Lifetime: `closeChannel()` during a held call cancels it (the fake sees cancellation) and a late
  success changes no state; `prepareChannel(B)` while A's lookup runs cancels A, and A's late result is dropped; an
  identity switch clears `channelLookup`, `channelToOpen` and the cache.
- AC-6 (UI, TV) Menus everywhere: holding OK on a card of a public section, of a personal row (any chip) and of
  Continue watching opens `ItemMenu` with focus on "Go to channel" and does not navigate; a short OK still opens the
  player; the Menu key opens it too. Channel and playlist cards open no menu. Continue watching shows exactly
  [Go to channel, Remove from watch history]; feed cards exactly [Go to channel].
- AC-7 (UI, Phone) Long tap on a feed card opens the bottom sheet with "Go to channel"; a tap opens `VideoRoute`.
- AC-8 (UI, Desktop) Right-click, mouse long press and Shift+F10 on a feed card open the menu; a click opens
  `VideoRoute`.
- AC-9 (UI, `TelvyApp`) Navigation: with a known ID, selecting "Go to channel" closes the menu and shows the Channel
  screen for that ID (one back-stack entry). With an ID-less card and a gated fake: the entry is `busy`, labelled
  "Opening channel…", pressing it again does nothing; releasing the fake navigates. A failure shows the notice (live
  region), focus stays on the entry, pressing it retries.
- AC-10 (UI, TV) Focus: Back from the menu returns focus to the invoking card (feed and Continue watching); with the
  card's row reloaded while the menu is open, the menu closes and focus follows §3.4. Back from the Channel screen
  returns focus to the invoking card for a feed card and a Continue watching card (the latter also when the source
  moved it, continue-watching AC-23).
- AC-11 (UI) Back while busy: closes the menu, cancels the lookup, no navigation afterwards; on the `android16Back`
  path one Back closes the menu only (no screen Back).
- AC-12 (UI) Accessibility: each Home video card exposes custom actions "More options" and "Go to channel" (plus
  "Remove from watch history" on Continue watching cards); invoking "Go to channel" navigates (known ID) or opens the
  menu in the opening state (missing ID). A busy entry has `stateDescription` "Loading".
- AC-13 Strings: the §3.5 keys exist in `values` and `values-ru` (parity test); the Russian locale shows
  "Перейти на канал"; long Russian labels fit the TV side panel and the phone sheet without clipping.
- AC-14 Logs and `toString()`: with `Log.minLevel = Verbose`, Home and menu tests record no video ID, channel ID,
  title or channel name; `HomeUiState.toString()` and `ChannelLookup.toString()` contain none of them.
- AC-15 Dependencies: `:feature:home` and `:core:ui` add no module dependency (`verifyFeatureDependencies`);
  `verifyYouTubeApiIsolation` passes; no new network endpoint.
- AC-16 `./gradlew prePr` passes; Kover thresholds hold for `:feature:home` and `:core:ui`. **Perf gate**
  (tv-performance, Home rows are a hot path): `focus`, `focusfast`, `rows` and `rowsfast` on a TV emulator, fossRelease,
  interleaved with `main`: jank within ~3 pp and p90 frame time within ~3 ms of `main`; numbers in the PR description.

### 4.2 Manual checks (PR-M1 description)

- TV emulator, phone emulator, Desktop: a guest trending card, a signed-in personal card without channel ID and a
  Continue watching card → menu → Go to channel opens the right channel; Back returns to the card.
- Airplane mode on an ID-less card: the failure notice appears, Retry works after reconnecting.
- Russian locale: the menu fits.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | No new endpoint: the existing public `videoDetails` (NewPipe, `HttpsOnly`, TLS 1.2+), started only when a menu of an ID-less card opens, one at a time, cancelled on close, 15 s timeout. The channel ID from the response is validated (`ChannelId` regex, same video ID, AC-3) and again by `ChannelRoute.channelIdOrNull()`; no server-provided URL is followed. |
| 3.2 Tokens | No | The lookup is unauthenticated; no token is read or sent. |
| 3.3 Auth-header isolation | No (unchanged) | `videoDetails` never carries account auth. An identity switch closes the menu and clears the cache (AC-5). |
| 3.4 Backups | No | Nothing persisted (the cache is in memory). |
| 3.5 Android components | No | No components, intents or permissions. |
| 3.6 Updates | No | — |
| 3.7 Remote JS | No | Titles and labels are plain text. |
| 3.8 Logs | Yes | No video ID, channel ID, title or channel name in logs, `AppError.message` or `toString()` (AC-14); failures are logged by error type only. |
| 3.9 Privacy | Yes | Looking up a video's channel reveals nothing beyond what opening the Video screen already does (same request); it happens only on the user's explicit menu open. The cache is cleared on identity switch. |
| 3.10 Supply chain | Yes | No new dependencies; the icon path data is Material Symbols (Apache-2.0, already attributed in NOTICE; `account_box` and `delete` are added to its icon list). |
| 3.11 R8 | Yes | No reflection or serialization added; release builds in `prePr`. |
| 3.12 DIAL/cast | No | — |

## 6. Dependencies

- **Merged prerequisites**: `continue-watching` PR-C1/PR-C2 (#79: `itemMenu`, `ItemMenu`, Continue watching row),
  innertube TV tiles without channel ID (#71), features-public PR-D (Channel screen, `ChannelRoute`, AC-48),
  screens-restyle S1/S2, navigation-restyle §3.8 (#93).
- **Spec amendments in this spec PR**: `continue-watching` §2 (Go to channel moves out of "out of scope"), §3.6
  (`ItemMenuAction` gains `busy`/`keepsMenuOpen`, `ItemMenu` gains `notice`), AC-17 ("Other Home cards open no menu"
  and "focus on Remove" superseded by AC-6 here); `telvy-plan.md` §7 (new task row).
- **Shared files**: `ItemMenu.kt`, `TelvyIcons.kt`, `NOTICE` (icon list),
  `ContinueWatching.kt`, `HomeScreen.kt`, `HomeState.kt`, `HomeViewModel.kt`, `strings.xml` (en/ru), the Home UI tests.

## 7. Open questions (with recommendations)

1. **Other screens.** Add the menu with "Go to channel" to Search, Playlist and Library video cards **now**, or
   **after the release**? *Recommendation: after the release*, as one follow-up that reuses §3.1/§3.3 (the lookup
   would move into a small shared helper in `:core:ui` or a feature-neutral module). Home is where ID-less tiles
   come from; Search and Library results already carry the channel ID in most cases, and the Video screen already
   has a channel button. Never on the Channel screen.
2. **Lookup call.** Reuse `YouTubeSource.videoDetails` (NewPipe stream extraction, ~1–3 s, may fail for
   age-restricted or members-only videos) or add a light `channelOf(video)` (InnerTube `next`, TV client, could use the
   signed-in account)? *Recommendation: `videoDetails` for the release* (no new API or parser, already validated and
   cached, and the lookup starts when the menu opens, so it usually finishes before the user presses the entry).
   PR-M1 records the measured lookup time on the TV emulator; if it is regularly above ~2 s, a follow-up spec adds
   `channelOf`.
3. **Unresolvable channel.** Keep the entry with a failure notice and press-to-retry (**recommended**: the outcome is
   known only after the request, and hiding an entry under the user's focus is disorienting), or remove the entry
   after a failure?
4. **Icons.** Icons on both entries (`AccountBox`, `Delete`; **recommended**, the menu reads better on TV with
   icons), or text-only as today?
5. **Entry order** on Continue watching cards: Go to channel first (**recommended**: harmless and frequent; the
   destructive Remove stays last and still needs the confirm dialog), or Remove first as today?
