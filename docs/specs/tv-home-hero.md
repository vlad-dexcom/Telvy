# Spec: tv-home-hero

Redesign task `tv-home-hero` (P2) from the design-concept review ("Ember Sunset / StreamPulse", §4 "P2 —
tv-home-hero"). It adds a hero (billboard) to Home on TV and Desktop. It builds on `features-public`
([spec](features-public.md): Home §3.4, §3.9, AC-10, AC-14/14a/14b, AC-15, AC-51), `home-personalized`
([spec](home-personalized.md): personal feed, chips, fallback notice, identity rules, §3.5 focus), `library`
([spec](library.md): resume in the player §3.7, resume thresholds §7 decision 7), `designsystem`
([spec](designsystem.md): overscan AC-3, FocusSystem §3.3) and the two redesign specs written in parallel:
`designsystem-v2` (#55: tokens, fonts, focus states v2, motion), `cards-and-rows-restyle` (#57: cards, badges,
section header, skeletons) and `navigation-restyle` (#56: collapsed TV drawer), all read as of their open spec PRs
(§7 decision 9).
Status: **superseded** by [continue-watching](continue-watching.md) (user request, 2026-12-01): the hero is
removed from Home with its code, tests and strings (continue-watching §3.8), and a Continue watching row on every
platform replaces it. Kept from this spec: the public `FocusMemory` API (§3.4), the single `initialFocusDone` flag
(§8 note 7), Home's `contentPadding` wiring (§3.5, without the backdrop) and the D-pad entry rule (§8 note 6,
retargeted to the first card of the first row). The text below documents the removed implementation (#66).
Previous status: **accepted**. The user accepted every proposal, changing only decision 2 (a guest's hero is the first
non-live video); decisions are in §7. The implementation PR must reference the `AC-n` IDs below in test names or KDoc and in its
description.

## 1. Goal

On TV and Desktop, Home opens on a **hero**: one featured video shown large, so the first screen looks like a
10-foot media app (Google TV, Netflix) instead of a plain list of rows.

- **Hero block** (top of Home, above the rows): a large backdrop image, a gradient scrim, a small label ("Trending
  now", "Continue watching", …), the video title in the display style, one metadata line, an optional progress bar,
  and two buttons: **Play** (primary) and **Details** (secondary). The rows follow below, unchanged.
- **Featured item.** A guest (and a signed-in user whose feed fell back) gets the first **non-live** video of the trending
  rows (fallback: the first video, §3.2). A signed-in user gets the first video with resumable progress in the loaded feed ("Continue
  watching"), else the first video of the feed (§3.2).
- **Backdrop follows focus** (Google TV style). When focus rests on a video card for 300 ms, the backdrop crossfades
  to that card's image. Crossfade only: no blur, no parallax, no layout change. Images are prefetched and size-capped
  for weak TV hardware (Chromecast HD, Mi Box).
- **Backdrop under overscan.** The image fills the Home content area including the TV overscan margin; text and
  focusable elements stay inside the 48/27 dp safe area (designsystem AC-3).
- **Focus.** Initial focus on TV/Desktop moves from the first card of the first row to the hero's **Play**. Returning
  to Home restores the last focused element (hero button or card), as AC-10 does today.
- **Navigation.** Play opens the player directly (features-public AC-51 TV rule, now also on Desktop for this
  button); Details opens `VideoRoute`.
- **Phone keeps the current layout** (no hero), including tablets, which are `DeviceType.Phone` (§7 decision 1).

| Module | Change |
|---|---|
| `:feature:home` | `HeroItem` in `HomeUiState` (selection in `HomeViewModel`); `HomeHero`/`HeroBackdrop` composables; new `HomeScreen` parameters (§3.3). |
| `:core:ui` | Public focus-memory API for non-row containers (§3.4), unless `designsystem-v2` already publishes one. |
| `:core:resources` | New en/ru strings (§3.6). |
| `:app:shared` | `HomeRoute` wiring of the new callbacks and of the overscan padding (§3.5). |
| docs | features-public §3.4/§3.9/AC-15, home-personalized §3.5/AC-22/AC-24 amended (§6). |

The concept itself has no hero mock-up: the TV home starts with a "Recommended For You" row and the responsive
desktop home with a "Continue Watching" row. The review (§3.5 "Hero / billboard — 🆕 `HomeHero`") proposes the hero;
this spec takes the visual language (warm dark canvas, gold primary pill, display title, gradients instead of
blur) from the concept and the review, and the behaviour from Google TV.

## 2. Out of scope

- **Phone** layouts, including tablets and foldables (`DeviceType.Phone`) and compact Desktop windows (< 600 dp):
  Home stays exactly as today (§7 decision 1).
- **Video or trailer autoplay** in the hero, sound, ambient mode, Ken Burns or parallax motion, a rotating carousel
  of several featured items or auto-advance.
- **Blur** of any kind (`Modifier.blur`, haze, RenderEffect): unavailable before API 31 and costly on TV (review
  §2.9).
- **A dedicated "Continue watching" row** or an extra `history()` request for the hero (§7 decision 3). A row is a possible
  follow-up.
- **The backdrop under the TV navigation.** The backdrop fills the Home content area (right of the 72 dp collapsed
  drawer of `navigation-restyle`); the drawer keeps its own `surfaceLow` surface (§7 decision 6).
- **"All" actions** (`onShowAll`, cards-and-rows-restyle §3.3): Home rows pass none; no list routes exist.
- **Tokens, focus ring, card, badge and skeleton visuals.** They come from `designsystem-v2` and
  `cards-and-rows-restyle`; this task defines none.
- **Hero for other screens** (Library, Channel, Search) and Android TV launcher channels / Watch Next.
- **Changing what the feeds return**: section selection, hiding, fallback, chips and identity rules stay as in
  features-public §3.4 and home-personalized §3.4.
- **Deduplicating** the featured video from the first row: it stays in its row as well (§7 decision 8).

## 3. Public interfaces

Signatures are normative for names and semantics. Minor shape changes (extra default parameters, helpers) are
allowed if this spec is updated in the same PR. Token, motion and focus names are those of the `designsystem-v2`
spec (#55): `TelvyTheme.colors.*`, `typography.*`, `shapes.pill`, `spacing.*`, `AdaptiveInfo.gutter`,
`TelvyTheme.motion` (`slowMillis`, `standard`, `reduced`), `focusHighlight` v2 and `focusBleed`. If they change before
#55 merges, the implementation follows the merged names. Cards, badges and skeletons are those of
`cards-and-rows-restyle` (#57): `LiveBadge`, the 3dp watched-progress bar, `SectionHeader`, `SkeletonCard`/
`SkeletonRow` (static, rule S2) and `AdaptiveInfo.gutter` row spacing (rule R1).

### 3.1 State (`:feature:home`, package `tv.telvy.feature.home`)

```kotlin
/** Why the hero shows its video; selects the label above the title (§3.6). */
public enum class HeroKind {
    /** Public Home (guest, or a signed-in user's fallback): first non-live trending video (§3.2). */
    Trending,
    /** Personal feed: a video with resumable progress (§3.2). */
    ContinueWatching,
    /** Personal feed, For you chip: first video of the feed. */
    ForYou,
    /** Personal feed, a server chip or topic: first video of that feed. The label is the chip's label. */
    Chip,
}

/** The featured video. [progress] is non-null only for [HeroKind.ContinueWatching]. */
public data class HeroItem(val video: Video, val kind: HeroKind, val progress: WatchProgress? = null)

public data class HomeUiState(
    val accountLoading: Boolean,
    val personal: PersonalHome?,
    val sections: List<HomeSection>,
    val notice: HomeNotice?,
    /** Featured video for the hero, or null (nothing loaded yet, no video at all, or loading the account). */
    val hero: HeroItem? = null,
)
```

`HomeViewModel` gains no public method: the hero is derived from the data it already loads. It is computed on every
device type (Phone ignores it), so the VM stays device-independent and testable in `commonTest`.

### 3.2 Featured-item rules (normative, `HomeViewModel`)

- **Public Home** (`personal == null`, §7 decision 2): `hero` = the first **non-live** `Video` (`!isLive`) scanning
  `sections` in order and each section's loaded first page in item order, with `kind = Trending`.
  - **Deciding set.** The scan considers the eagerly loaded sections (Live and Music, features-public AC-14) plus any
    lazily loaded section whose first page has already settled. It waits until every section **before** a candidate
    in `DefaultCategories` order has settled (loaded, hidden or failed), so the choice does not depend on which
    request finishes first. A hidden (AC-14a, after the AC-14b search fallback) or failed section is skipped. `hero`
    stays null while the deciding sections load. Lazy sections that have not been requested are not waited for
    (they load only when their row becomes visible, and the hero must not depend on scrolling).
  - **Fallback when no non-live video is loaded.** If every settled section in the deciding set has only live videos
    (typical: Music/Gaming hidden or failing, only the Live chart left), `hero` = the first video (live) of the first
    settled section, still `kind = Trending`. Only when no section has any video is `hero = null`, and Home keeps
    today's first-card initial focus. Rationale: an empty hero slot would change the layout and initial-focus target
    depending on a chart's content; a live stream is still a valid "Trending now" item.
  - **No upgrade.** A non-live video that arrives later (a lazy section loads, a row pages) does not replace a fallback
    live hero: the stability rule below applies. `refresh()` re-runs the scan.
- **Personal Home**: when the first page of the selected chip's feed is applied, `hero` is chosen from **its rows in
  row order, items in item order**, considering only `ContentItem.VideoItem` entries:
  1. the first **non-live** entry whose `progress` is **resumable** → `ContinueWatching` with that `progress`.
     Resumable is library's account-progress rule (library §3.4 step 3, §7 decision 7) on the data the feed has:
     `fraction < 0.95`, the video's `duration` is known, and `p = progress.position ?: fraction × duration`
     satisfies `10 s ≤ p ≤ duration − 20 s`. Unknown duration → not resumable. The values mirror
     `DefaultPlaybackHistory.MinResume`/`CompletedMargin`/`COMPLETED_FRACTION`; `:feature:home` cannot depend on
     `:feature:library`, so they are private constants in `HomeViewModel` with a KDoc link to library §7 decision 7.
     The player still decides the real start (a local row first, then the account, library §3.4 step 3), so in rare
     cases (e.g. a local row says "completed") "Resume" starts at 0 — accepted (§7 decision 3);
  2. else the first entry, **live included** → `ForYou` (For you chip) or `Chip` (server chip, topic).
  If the first page has no video entry at all, `hero = null` (the rows keep the initial focus, AC-6).
- **No extra request.** The hero never causes a `YouTubeSource` or `AuthenticatedYouTube` call of its own (§7 decision 3).
- **Stability.** Once set, `hero` does not change when other sections or rows load, page (`loadMore`,
  `loadMoreInRow`, `loadMoreRows`) or fail, or when the hero's own row pages. It is recomputed only when the content
  it came from is replaced: `refresh()`, `retryPersonal()`, chip selection, fallback to public Home (then `Trending`
  from the public rules), switching from public to personal Home (timeout → `Loaded(A)`, home-personalized AC-13),
  and identity change.
- **Identity change** (home-personalized §3.4): `hero = null` in the **same emission** that clears `personal`, so no
  emission after the change contains the previous identity's featured video. A hero computed from a stale generation
  is never applied.
- **Logging and `toString()`**: `HomeUiState.toString()` prints at most `hero=<kind>` (never title, ID or channel),
  extending home-personalized AC-26.

### 3.3 UI (`:feature:home`)

```kotlin
@Composable public fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenVideo: (VideoId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit,
    onSignIn: () -> Unit,
    /** Hero Play: open the player directly (all device types). */
    onPlay: (VideoId) -> Unit = onOpenVideo,
    /** Hero Details: open the video's details screen. */
    onOpenDetails: (VideoId) -> Unit = onOpenVideo,
    /**
     * Safe-area padding for Home's foreground (TV overscan). The hero backdrop is drawn under it; text, buttons and
     * rows are laid out inside it. Default: none (the caller already padded the screen).
     */
    contentPadding: PaddingValues = PaddingValues(),
    /** Let the backdrop follow the focused card (§3.3.3). False on low-RAM devices (§3.5). */
    backdropFollowsFocus: Boolean = true,
    modifier: Modifier = Modifier,
)
```

#### 3.3.1 When the hero is shown

The hero is shown when `LocalAdaptiveInfo.deviceType` is `Tv`, or `Desktop` with width class `Medium` or
`Expanded`, **and** Home has content (public sections or personal rows, i.e. not `accountLoading`, not the
`home_empty` state, not the personal `ErrorState`/empty content). Otherwise Home renders exactly as today.

#### 3.3.2 Layout

Vertical order inside the Home `LazyColumn` (the hero is a lazy item, so it scrolls away with the rows):

| Mode | Order |
|---|---|
| Public (guest) | hero → rows → Refresh |
| Public with fallback notice | notice → hero → rows → Refresh |
| Personal | chips → hero → rows → (paging item) → Refresh |

Chips stay at the top because they choose the feed the hero comes from (Google TV puts its tabs above the
billboard).

Hero block (key `"tv.telvy.feature.home:hero"`):

- **Height** (fixed per window, independent of content, so geometry never jumps): `HeroHeightFraction` of the Home
  viewport height — **TV 0.60**, **Desktop 0.50** — clamped to **[280 dp, 640 dp]**. While `hero == null` but the
  deciding row is loading, the block is shown at the same height as a non-focusable, **static** placeholder in the
  `SkeletonCard` style (cards-and-rows-restyle S2: `surface` with `surfaceVariant` blocks for title, metadata and
  the two buttons; no shimmer, no animation), so the rows do not move when the hero arrives. It has no progress
  semantics of its own: the loading rows below already expose one indeterminate node each (cards-and-rows S3).
- **Text column** (start-aligned, max width 50 % of the block on TV, 55 % on Desktop, bottom-anchored, inner
  spacing `spacing.s`/`spacing.m`, start inset `spacing.xl` on top of the safe area): label (`labelMedium`,
  `onSurfaceVariant`), title (`displayLarge` — designsystem-v2 reserves it for hero titles — on TV and Desktop
  Expanded, `headlineMedium` on Desktop Medium; `onSurface`, `maxLines = 2`, ellipsis; v2 tracking is 0), metadata
  line (channel · views · relative date, or `LiveBadge` for live items; `bodyMedium`, `onSurfaceVariant`,
  `maxLines = 1`), a progress bar for `ContinueWatching` (cards-and-rows-restyle §3.2 style: 3dp, `primary` over an
  `outlineStrong` track, width of the text column), then the buttons row. `onSurfaceMuted` is not used on the hero (designsystem-v2 forbids it on
  `scrim`).
- **Buttons** in one `dpadFocusGroup(restoreFocus = true)`, spaced `spacing.m` (≥ `FocusBleed`): **Play** =
  `TelvyButton(Primary)` (v2: `pill`, `primary`/`onPrimary`) with the play icon and `home_hero_play` (or
  `home_hero_resume` for `ContinueWatching`); **Details** = `TelvyButton(Secondary)` (v2: `pill`, `surfaceVariant`,
  `outline` hairline) with `home_hero_details`. Focus visuals are the designsystem-v2 state matrix and double ring
  (`focusHighlight`); the Home `LazyColumn` applies `focusBleed(vertical = true)` with matching `contentPadding`
  (v2 §3.7), so the ring around the hero buttons is never clipped.
- **Title and image follow `LocalVideoBranding`** (DeArrow, third-party §3.6.3) exactly as `VideoCard` does.

#### 3.3.3 Backdrop

`HeroBackdrop` is a **separate, non-focusable layer behind** the Home `LazyColumn`, not inside it:

- **Area.** It fills the Home content area **including the overscan padding** (`contentPadding`), top-end aligned;
  the image keeps 16:9 and is cropped (`ContentScale.Crop`) to the larger of the area's width and the hero
  height × 16/9. It is decorative (`contentDescription = null`, no semantics).
- **Scrim.** One `drawWithCache` layer draws both gradients in `colors.background` (`#141210`): horizontal (opaque
  enough under the text column, AC-15 → transparent at ~65 % of the width) and vertical (transparent → opaque
  `background` at the hero's bottom edge). Below the hero's bottom edge the backdrop is fully covered by `background`.
  No other full-screen translucent layer on Home (designsystem-v2 §3.8: no blur, at most one gradient per screen).
- **Fixed position.** The backdrop does not scroll: its image region is the top `hero height` of the area (where
  the hero sits when the list is at the top), and the vertical gradient reaches opaque `background` at that line.
- **Hero scrolled.** As soon as the list scrolls so that rows can overlap the image region (the hero item's top
  offset < 0 or the hero not visible), the backdrop is covered by `background` at `BackdropDimmedAlpha`
  (≥ `colors.scrim`'s 80 %, the minimum that keeps row text contrast, AC-15), animated in the draw phase over
  `motion.fastMillis`; it returns to undimmed when the hero is fully visible again. Rows never sit on a bright image.
- **Target.** The backdrop shows the **featured** video, except when focus is on a **video card** in any Home row and
  `backdropFollowsFocus` is true: then it shows that card's video. Focus on a channel/playlist card, a chip, the
  notice or Refresh keeps the current backdrop. Focus back on a hero button returns it to the featured video. The
  hero's text and buttons always describe the featured video (§7 decision 4).
- **Debounce.** A focus change starts a 300 ms timer (`BackdropDebounce`); only a target that is still focused when
  it fires is loaded. Rapid D-pad traversal therefore loads nothing until it stops. The featured image loads at once
  (no debounce) unless Home is restoring a previous focus, where the first load also waits the debounce so a restored
  card's image is shown without a flash of the featured one.
- **Crossfade only.** Old and new images crossfade (alpha only, applied in the draw phase, designsystem-v2 M2) over
  `TelvyTheme.motion.slowMillis` (300 ms) with `motion.standard`, once the new image is **decoded**; until then the
  old one stays. The old image stays opaque under the new one fading in, so the visible mix is (1 − p) old + p new
  without a dip towards the canvas (§8 note 2). With `motion.reduced` the swap is instant (M4). At most two backdrop images are composed at any
  time; a newer target cancels a pending load and an unfinished crossfade jumps to its end (M3: retarget, never
  queue). No infinite animation anywhere in the hero, including the placeholder (M1, `InfiniteAnimation` rule).
- **Size cap.** The request uses `thumbnails.bestFor(targetPx)` with `targetPx = min(areaWidthPx, 1280)` and an
  explicit Coil `size(targetPx, targetPx * 9 / 16)` so decoded bitmaps are never larger than 1280 × 720 (≈ 3.7 MB
  ARGB_8888). Through the singleton `ImageLoader` (allow-list, memory and disk cache unchanged).
- **Prefetch.** When `hero` becomes non-null, its backdrop image is enqueued at once (memory + disk cache). When the
  backdrop settles on a card, the backdrop-size images of its left and right neighbours in that row are prefetched.
  At most 2 prefetches in flight; a newer settle cancels unfinished ones. Prefetch never runs while
  `backdropFollowsFocus` is false (only the featured image is loaded).
- **Failure.** A failed or rejected image leaves the canvas color (and the scrim) — no error UI, no retry loop.
- **Identity change.** When `hero` becomes null because of an identity change (§3.2), the backdrop drops its focus
  target, both composed images and every pending load/prefetch in the same frame and shows only `background`; it
  never crossfades from a previous identity's image to the new one. The next backdrop starts from the new `hero`.
- **Draw-phase only.** Focus tracking writes a snapshot state read only by `HeroBackdrop`; backdrop changes never
  recompose or re-measure the hero block, the chips or any row (AC-13).

#### 3.3.4 Focus

- **Initial focus** (TV, Desktop): once, when the hero first appears with a featured video, on **Play**. It replaces
  the "first card of the first row" rule (features-public AC-15, home-personalized §3.5/AC-22) whenever the hero is
  shown. If the hero is not shown, or `hero == null` once the content is there (no video), the old rule applies
  (first card of the first row). Initial focus never runs again after the user has focused anything on Home (the
  existing `initialFocusDone` saveable flag).
- **D-pad** (designsystem FocusSystem only, no custom key mapping):
  - Play → Right → Details; Details → Left → Play; Left from Play → the navigation, as from any content element
    (navigation-restyle #56: Left lands on the selected item and expands the TV drawer as an overlay; the hero never
    moves because the drawer does not reflow the content).
  - Entering Home from the navigation (Right, or navigation-restyle's `contentFocusRequester`) when no Home
    container has a remembered focus (§3.4) is redirected to Play explicitly (`focusProperties { enter = … }` on
    Home's root group), not left to geometric search — chips or the notice action precede the hero in layout order.
    With a remembered element, entry restores it as usual.
  - Down from either button → the first card of the first row; the `LazyColumn` scrolls the row into view.
  - Up from any card of the first row → the hero button focused last (Play by default), and the hero is scrolled
    fully into view (offset 0).
  - Up from a hero button → the chips (personal), the notice action (fallback), nothing (guest).
- **Restore.** Returning to Home restores the element focused when Home was left: a hero button, or a card (AC-10
  unchanged). The hero buttons group joins the same "most recently focused container wins" restore as the rows, through
  the public focus-memory API (§3.4). Backdrop and hero are re-derived on return (no flash of a stale target: the
  backdrop starts on the restored card's video if a video card is restored).

### 3.4 Focus memory (`:core:ui`, package `tv.telvy.core.ui`)

The row/grid restore in `Collections.kt` (`FocusMemory`, `FocusRestore`) is private; the hero buttons need the same
behaviour. `designsystem-v2` keeps `FocusMemory` unchanged and private (its §2), so this task makes the existing one
public, behaviour unchanged:

```kotlin
/** Last focused key of one container, saved across navigation; the most recently focused container restores. */
@Stable public class FocusMemory
@Composable public fun rememberFocusMemory(): FocusMemory
/** Container side: tracks whether focus is inside this container. */
public fun Modifier.focusMemory(memory: FocusMemory): Modifier
/** Item side: registers a focusable child under [key] and records it when focused. */
@Composable public fun Modifier.rememberFocus(memory: FocusMemory, key: String): Modifier
```

`ContentRow` and `ContentGrid` (and cards-and-rows-restyle's "All" tile) keep using it internally; this task does
not change their signatures.

### 3.5 Wiring (`:app:shared`)

- `composable<HomeRoute>`: `onPlay = { navController.openVideoCard(it, directToPlayer = true) }`,
  `onOpenDetails = { navController.openVideoCard(it, directToPlayer = false) }`; cards keep
  `onOpenVideo = openVideoCard(id, directToPlayer = deviceType == Tv)` (AC-51 unchanged). Play passes no start
  position: the player resumes through `PlaybackHistory` (library §3.7), so "Continue watching" resumes without a new
  argument.
- **Overscan.** For `HomeRoute` only, `TelvyApp` does not apply `LocalAdaptiveInfo.contentPadding` around the
  destination; it passes it to `HomeScreen(contentPadding = …)`, which pads its foreground (chips, notice, hero
  text/buttons and rows, as `Modifier.padding`) while the backdrop fills the whole area. The update banner keeps its
  start/top/end padding; when it is shown above Home it takes the top inset and Home's top padding is 0. Every other
  destination keeps today's padding (§7 decision 5).
- `backdropFollowsFocus = !isLowRamDevice` on Android (`ActivityManager.isLowRamDevice()`), `true` on Desktop
  (§7 decision 7).

### 3.6 Strings (`:core:resources`, en / ru)

| Key | English | Russian |
|---|---|---|
| `home_hero_label_trending` | Trending now | Сейчас в тренде |
| `home_hero_label_continue` | Continue watching | Продолжить просмотр |
| `home_hero_label_for_you` | Recommended for you | Рекомендуем вам |
| `home_hero_play` | Play | Смотреть |
| `home_hero_resume` | Resume | Продолжить |
| `home_hero_details` | Details | Подробнее |
| `home_hero_play_description` | Play %1$s | Смотреть: %1$s |
| `home_hero_details_description` | Details: %1$s | Подробнее: %1$s |

`HeroKind.Chip` uses the selected chip's label (`home_topic_*`, or the server chip title as returned). Metadata uses
the existing `TelvyFormat`/`CountFormatter`/`relativeTimeText` and `library_watched_percent`.

## 4. Acceptance criteria

### 4.0 Implementation PR

One PR, `tv-home-hero: hero on TV and Desktop Home`, after `designsystem-v2` and `cards-and-rows-restyle` are merged
(§6). Tests run offline: VM tests in `commonTest` with `FakeYouTubeSource`, `FakeAuthRepository`,
`FakeAuthenticatedYouTube`, `TestDispatcherProvider` and a `RecordingLogSink`; UI tests with `runComposeUiTest` in
`desktopTest`, TV/Phone/Desktop windows as features-public §4.0 (1920×1080, 360×640, 1280×800 dp), English locale
unless stated. Image loading in UI tests uses a test `ImageLoader` with a recording fake fetcher (no network).

### 4.1 Featured item (VM)

- AC-1 Guest (§7 decision 2): with Live and Music loading, `hero == null`. Live's first page = [live L1, VOD V1,
  live L2] → `hero = V1`, `kind = Trending`. Live = [L1, L2] (all live) and Music = [VOD M1, …] → `hero = M1`; if
  Music answers first, `hero` stays null until Live settles, then `M1`. Live = [L1, L2] and Music hidden (AC-14a,
  after its AC-14b fallback) or failed → fallback `hero = L1` (first video, live), `kind = Trending`. A lazy section
  (Gaming) that has not been requested is not waited for; if it later loads with VOD, a fallback `hero = L1` is kept
  (AC-2), and `refresh()` then picks the first non-live video across the reloaded sections. Live hidden and Music =
  [M1] → `M1`. No video in any section → `hero == null` and initial focus on the first card (AC-8). While
  `accountLoading`, `hero == null`. A fallback public Home of a signed-in user (home-personalized AC-19) follows the
  same rules.
- AC-2 Stability: after `hero` is set, `loadMore`/`retry` of any section, a failing other section and further pages
  of the hero's own section do not change it (Turbine: no emission with a different `hero`). `refresh()` recomputes
  it from the reloaded first pages.
- AC-3 Personal (all videos 600 s unless stated): for a For-you first page whose rows contain, in order, a channel,
  a live video with progress, a video with `fraction = 0.97`, a video with `fraction = 0.4, position = 5 s`, a video
  with `position = 590 s`, a video with progress but unknown duration, and a video with `fraction = 0.4` and no
  position (→ 240 s), `hero` is the last one with `kind = ContinueWatching` and that `progress`. Without any
  resumable entry, `hero` is the first video **including live** (the live one here) with `kind = ForYou` and
  `progress = null`; an all-live first page features its first live video. A first page with only
  channels/playlists gives `hero == null`.
- AC-4 No extra request: in AC-1 and AC-3, `FakeYouTubeSource`/`FakeAuthenticatedYouTube.calls` contain exactly the
  calls the existing tests expect (home-personalized AC-12): no `history`, `videoDetails` or other call caused by the
  hero.
- AC-5 Chips and fallback: selecting a topic sets `hero` from that topic's first page with `kind = Chip` (or
  `ContinueWatching` per §3.2); selecting For you again gives `ForYou`. A For-you first-page failure (fallback,
  home-personalized AC-19) gives `kind = Trending` from the public rules. Timeout → public → `Loaded(A)` replaces a
  `Trending` hero with the personal one.
- AC-6 Identity: switch A → B (home-personalized AC-17 setup, A's call released late) and sign-out
  (home-personalized AC-18): `hero` is null in the same emission that clears `personal`, and no later emission
  contains A's featured video. (UI) Switching identity while A's backdrop image is decoding or mid-crossfade: from
  the next frame no node draws A's image, the pending request is cancelled (fake fetcher), and B's backdrop fades in
  from `background`. `HomeUiState.toString()` contains `hero=<kind>` and no title, video ID or channel
  name of the fixtures (extends home-personalized AC-26).

### 4.2 Hero UI and focus

- AC-7 (UI, TV and Desktop 1280×800) Visibility: with content loaded, the hero block shows the label, title,
  metadata, Play and Details for the featured video; `ContinueWatching` shows the progress bar and `home_hero_resume`;
  a live hero shows the LIVE badge and no progress. On Phone (360×640) and on Desktop at 500×800 dp there is no hero
  node, and the existing Phone tests of `HomeScreenTest`/`HomePersonalScreenTest` pass without changes made by
  this task.
- AC-8 (UI, TV) **Initial focus** is on Play (replaces the initial-focus clause of features-public AC-15 and
  home-personalized AC-22, which the PR updates). With a personal first page without videos, initial focus is on the
  first card of the first row, as before. If the user has already focused another element when the hero appears,
  focus is not moved.
- AC-9 (UI, TV) **D-pad**: Right from Play → Details; Down from Details → first card of the first row; Up from the
  2nd card of the first row → Details (last focused hero button) and the hero is fully visible (its top at the
  list's top); Up from Play → a chip (personal) / the notice action (fallback mode) / Play stays focused (guest).
  Left from Play reaches the side menu in `TelvyApp` (app-shells rule unchanged). Existing row navigation
  (features-public AC-15 Down/Right/Left, home-personalized AC-22 chips) still passes with the hero above the rows.
- AC-10 (UI, `TelvyApp` with fakes) **Navigation** (extends features-public AC-51):
  - TV: Enter on Play pushes `PlayerRoute(id)` (no `VideoRoute` on the stack, `startPosition = 0`); Enter on Details
    pushes `VideoRoute(id)`. Cards still open `PlayerRoute` directly.
  - Desktop: Play pushes `PlayerRoute(id)`; Details pushes `VideoRoute(id)`; cards still open `VideoRoute`.
  - For a `ContinueWatching` hero with `FakePlaybackHistory.resume[id] = 125 s`, the player `load`s with
    `startPosition = 125 s` (library AC-28 path; no new argument).
- AC-11 (UI, `TelvyApp`, TV) **Focus restore**: Play → player → Back: Play is focused. Details → `VideoRoute` →
  Back: Details is focused. Card 4 of row 2 → player → Back: card 4 of row 2 is focused and its row's scroll is
  restored (features-public AC-10 holds with the hero present), and the hero does not take focus. In none of these
  cases does initial focus run again.
- AC-12 (UI) **Placeholder**: while the deciding row's first page loads, a hero placeholder of the final height is
  present and not focusable; when the featured item arrives, the bounds of the first row do not change (asserted
  before/after).

### 4.3 Backdrop

- AC-13 (UI, TV) **Debounce and target**: with a recording fake fetcher, focusing cards 1→2→3→4 of a row at 100 ms
  intervals (virtual clock) and then waiting 300 ms requests exactly one backdrop-size image, card 4's; focusing a
  channel card leaves the backdrop on the previous target; focusing Play again switches back to the featured image
  after 300 ms. During all of this the bounds of the hero block, the chips and every row node are unchanged.
  Moving focus down to row 3 (the hero scrolls) dims the backdrop: with a white test image, a pixel of the image
  region not covered by a row equals `background` composited at `BackdropDimmedAlpha` over white after
  `motion.fastMillis`; Up back to the hero restores the undimmed pixel.
- AC-14 (UI) **Crossfade, no blur, size**: the transition changes only alpha (both images visible mid-transition,
  mixed (1 − p) old + p new; final from `motion.slowMillis` + one frame, `mainClock.autoAdvance = false`); with
  `TelvyMotion(reduced = true)` no intermediate frame exists. At most
  two backdrop image nodes exist at any time. Every backdrop request has `size ≤ 1280 × 720` and uses
  `bestFor(min(widthPx, 1280))`. A source scan of `:feature:home` main code finds no `blur(`, `RenderEffect` or
  `BlurEffect`.
- AC-15 **Contrast** (unit test with the designsystem-v2 AC-2 WCAG helper on the token values): with `background`
  composited at the scrim's alpha over a pure-white image, (a) under the whole hero text column (the horizontal
  gradient's alpha at the column's end edge) `onSurface` and `onSurfaceVariant` are ≥ 4.5:1 and `focusRing` is
  ≥ 3:1 (designsystem-v2 focus rule for backdrops); (b) at `BackdropDimmedAlpha`, the text drawn directly on the
  backdrop by rows (`SectionHeader` title, `onSurface`; the inline `ErrorState`/notice texts) is ≥ 4.5:1 and
  `focusRing` ≥ 3:1. Card metadata (`onSurfaceMuted`) sits on the card's own `surface` fill and is covered by
  designsystem-v2 AC-2. The constants used by the test are the ones the backdrop draws with.
- AC-16 **Prefetch**: when `hero` is set, the featured image is requested once before any focus change; after the
  backdrop settles on card 3, cards 2 and 4 are prefetched at backdrop size (≤ 2 in flight); settling on card 7 before
  they finish cancels them. With `backdropFollowsFocus = false`, focus never triggers a request and the backdrop
  stays on the featured image.
- AC-17 (UI, TV) **Overscan**: the backdrop's bounds equal the Home content area including the 48/27 dp overscan
  (a pixel inside the top-end overscan corner differs from the canvas color with a solid-colour test image); the
  hero text, both buttons and every row are inside the safe area (bounds ≥ 48 dp from start/end and ≥ 27 dp from
  top of the window content area). Other destinations keep today's padding (an existing `TelvyApp` padding test
  passes unmodified).
- AC-18 **Failure and policy**: a hero whose thumbnails are all rejected by `YouTubeImagePolicy` or fail to load
  shows the canvas color and scrim with title and buttons usable; no request reaches the fake fetcher for a rejected
  URL; no retry loop (one attempt per target). With a DeArrow branding provider, title and image follow it (as
  features-public AC-11 / third-party for `VideoCard`).

### 4.4 Cross-cutting

- AC-18a (UI, TV) **Focus ring**: focused Play and focused Details show `focusRing` pixels on all four sides (not
  clipped by the `LazyColumn`, designsystem-v2 AC-26 pattern), and the hero block's bounds equal its unfocused
  bounds.
- AC-19 Accessibility: Play and Details have `Role.Button` and content descriptions `home_hero_play_description` /
  `home_hero_details_description` with the (branded) title; the hero title has heading semantics; the backdrop has no
  semantics node.
- AC-20 Strings: all §3.6 keys exist in `values` and `values-ru` (designsystem AC-17 parity test); `HardcodedUiText`
  passes; with the Russian locale the hero shows "Сейчас в тренде" / "Смотреть" / "Подробнее".
- AC-20a (UI, `TelvyApp`, TV) Entry from the navigation: in guest, fallback (notice) and personal (chips) modes,
  with no remembered focus, Right from the selected Home navigation item focuses Play; after focusing card 2 of row
  1 and going Left to the navigation, Right restores card 2. With navigation-restyle merged, the hero's bounds do not
  change while the drawer is expanded.
- AC-21 Dependencies and build: `:feature:home` adds no module or third-party dependency
  (`verifyFeatureDependencies` passes); this task does not change the `ContentRow`/`ContentGrid` signatures; Kover thresholds hold for
  `:feature:home` and `:core:ui`; `./gradlew prePr` passes.
- AC-22 Logs: with `Log.minLevel = Verbose` and a `RecordingLogSink` over the hero tests, no entry contains a fixture
  title, video ID, channel name or thumbnail URL.

### 4.5 Manual checks (PR description)

On Chromecast with Google TV (HD if available, else the weakest TV device at hand), a Shield or emulator, and
Desktop (macOS):

- Hold Right on a long row for 5 s: no visible jank, the backdrop changes only after you stop; no OOM.
- Home → hero Play → Back; Home → Details → Back; card → Back: focus as AC-11.
- Signed in with a partly watched video: hero says "Continue watching" and resumes; guest: "Trending now".
- Russian locale: long titles ellipsize in two lines; nothing overlaps the buttons.
- Overscan on a real TV: image reaches the screen edges, text and focus ring stay inside the safe area.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | No new client, host or request type. Hero images go through the singleton Coil `ImageLoader` with `YouTubeImagePolicy` (https only; `*.ytimg.com`, `*.ggpht.com`, `yt<N>`/`lh<N>.googleusercontent.com`; other `googleusercontent.com` hosts, `http`, user info, non-default ports, `data:`/`file:`/relative URLs rejected, also on every redirect hop) and, for DeArrow branding, `DeArrowThumbnailPolicy` (`dearrow-thumb.ajay.app` only). `bestFor` skips disallowed URLs; a rejected URL never reaches the network (AC-18). No new allow-list entry. |
| 3.2 Tokens | No | The hero uses data already loaded; it never calls an authenticated API (AC-4). |
| 3.3 Auth-header isolation | Yes | Images use the plain image client (no `Authorization`/`Cookie`, features-public AC-5); personal feed data stays in the VM per generation (AC-6). |
| 3.4 Backups | Yes (unchanged) | Prefetched backdrop images enter the existing bounded image disk cache in the app's private cache dir (excluded from backups). Same shared-TV note as home-personalized §5: not partitioned per account; never shown to another identity because `hero` and rows are dropped on identity change (AC-6). Prefetch is limited to the featured item and two neighbours. |
| 3.5 Android components | No | No components, intents or permissions. `isLowRamDevice` needs none. |
| 3.6 Updates | No | — |
| 3.7 Remote JS | No | Titles shown as plain text. |
| 3.8 Logs | Yes | No titles, IDs, channel names or image URLs in logs or `toString()` (AC-6, AC-22). |
| 3.9 Privacy | Yes | "Continue watching" uses only the active account's already-loaded feed progress; never shown to a guest or another identity (AC-6). |
| 3.10 Supply chain | Yes | No new dependencies (AC-21). |
| 3.11 R8 | Yes | No reflection or serialization added; release builds in `prePr`. |
| 3.12 DIAL/cast | No | — |

## 6. Dependencies

- **Merged prerequisites**: `features-public` (Home, `ContentRow`, `VideoCard`, image loader and policy, AC-51
  navigation), `home-personalized` PR-H1/PR-H2 (#47, #52), `library` PR-L2 (resume in the player), `third-party`
  (`LocalVideoBranding`).
- **Parallel redesign specs (must merge before the implementation PR)**:
  - `designsystem-v2` (spec PR #55, both implementation PRs PR-D1/PR-D2) — `colors.background`/`onSurface`/
    `onSurfaceVariant`/`scrim`/`focusRing`, `displayLarge`/`headlineMedium`/`labelMedium`/`bodyMedium`,
    `TelvyButton` pill styles and the state matrix, `focusBleed`/`FocusBleed`, `TelvyMotion` (`slowMillis`,
    `standard`, `reduced`, M1–M4), `AdaptiveInfo.gutter` and the WCAG contrast helper (its AC-2).
  - `cards-and-rows-restyle` (spec PR #57 and its implementation) — `LiveBadge`, the 3dp progress style,
    `SectionHeader`, static skeleton style (S2) for the hero placeholder, `gutter` row spacing, exact-size skeleton
    rows (S1/S6) that keep the first row's bounds stable when content arrives (AC-12).
  - `navigation-restyle` (spec PR #56) — only for AC-20a (Left/Right between Home and the collapsed TV drawer). If it
    merges after this task, AC-20a moves to its implementation PR and AC-9's "Left reaches the side menu" stands.
- **Spec amendments made by the implementation PR**: features-public §3.4 (Home overscan sentence, hero pointer),
  §3.9 (Home TV row: "hero, then rows; focus on the hero's Play"), AC-15 (initial-focus clause), AC-51 (hero
  buttons); home-personalized §3.5 (initial focus, Up order) and AC-22/AC-24 (initial focus on Play when the hero is
  shown, Up from the first row reaches the hero, then the chips); designsystem/`core:ui` docs if §3.4 makes
  `FocusMemory` public.
- **Shared files**: `HomeScreen.kt`, `HomeState.kt`, `HomeViewModel.kt`, `Collections.kt` (`:core:ui`),
  `TelvyApp.kt`, `strings.xml` (en/ru), the Home UI tests.
- **Consumers**: none. A full-bleed backdrop under the collapsed drawer can follow later (§7 decision 6).

## 7. Resolved decisions

The user accepted every proposal below as written, except decision 2, which the user changed.

1. **Hero on phones and tablets?** *Decision:* no. Phone keeps today's layout (as requested); tablets are
   `DeviceType.Phone` and also keep it. Desktop windows narrower than 600 dp drop the hero too. A compact
   "featured card" for phones can be a separate follow-up if wanted.
2. **Hero source for a guest when Live is first.** Live is first in `DefaultCategories`, so "first video" would usually
   be a live stream. *Decision (user):* a guest's hero is the **first non-live video** from the trending feed (§3.2).
   When no non-live video is loaded in the deciding sections, the hero falls back to the first video (live) rather
   than disappearing, so the layout and initial focus do not depend on chart contents; with no video at all there is
   no hero (AC-1).
3. **"Continue watching" source.** Options: (a) the first resumable video in the already-loaded personal feed (no
   extra request; YouTube's TV home often has progress overlays, but not always); (b) the first page of `history()`
   (one more authenticated request on every Home open, reliable); (c) also the local `watch_history` (exact
   seconds, but owned by `:feature:library`, which Home cannot depend on). *Decision:* (a); when nothing is
   resumable the hero shows "Recommended for you". The player's own resume lookup still decides the real start. A
   real "Continue watching" row (account + local history) can be a separate task.
4. **Should the hero text follow the focused card too** (Google TV updates title/metadata)? *Decision:* no — only the
   backdrop follows focus; the text and Play/Details always describe the featured video, so the buttons never act on
   something the user cannot see as the target, and the hero block never re-lays out during D-pad traversal.
5. **How the backdrop gets under the overscan.** *Decision:* `TelvyApp` stops padding the Home destination and passes
   `contentPadding` to `HomeScreen`, which pads its foreground. Alternative: a negative-offset "bleed" modifier that
   draws outside the padded box — rejected because it depends on no ancestor (NavHost transitions) clipping.
6. **Backdrop under the TV navigation** (full-bleed like Google TV)? navigation-restyle (#56) reserves a 72 dp
   collapsed drawer and expands it as an overlay. *Decision:* not in this task; the backdrop starts right of the
   72 dp column and the drawer keeps `surfaceLow`. Making the collapsed column translucent over the backdrop is a
   small follow-up once both have landed and been seen on a TV.
7. **Low-end TV mode.** *Decision:* `backdropFollowsFocus = !ActivityManager.isLowRamDevice()`; the static hero (one
   image) stays on every device. No user setting for now; a "reduce animations" settings toggle could control it
   later together with `designsystem-v2` reduced motion.
8. **Remove the featured video from its row?** *Decision:* no. Keeping it avoids index shifts, keeps paging and
   AC-14/AC-15 untouched, and matches Netflix/Google TV.
9. **Parallel specs not merged yet.** `designsystem-v2` (#55), `cards-and-rows-restyle` (#57) and
   `navigation-restyle` (#56) were read as open spec PRs and their names are used here. *Decision:* the
   implementation PR uses the identifiers they merge with and updates this spec's wording in the same PR. Both
   designsystem-v2 and cards-and-rows-restyle keep `FocusMemory` private and unchanged, so §3.4 makes it public here
   (no conflict: neither touches its API). A missing piece is reported back, not defined here.
10. **Hero height and debounce values** (TV 0.60 / Desktop 0.50 of the viewport, [280, 640] dp; 300 ms).
    *Decision:* use them as written and tune after the manual check on a real TV; changes are spec updates.

## 8. Implementation notes (implementation PR)

Decisions taken while implementing, within the spec; none adds public API beyond §3.

1. **Constants.** `HeroDefaults` (internal): heights TV 0.60 / Desktop 0.50 of the Home viewport, clamped to
   [280, 640] dp; text column 50 % (TV) / 55 % (Desktop) of the block; `SCRIM_TEXT_ALPHA = 0.90` (horizontal
   gradient under the whole text column), transparent at 65 % of the width (later if the column ends later);
   vertical gradient from 35 % of the image region to opaque `background` at the hero's bottom edge;
   `BACKDROP_DIMMED_ALPHA = 0.85` (≥ `scrim`'s 0.80). AC-15 checks these constants.
2. **Crossfade drawing.** Alpha is applied when drawing the painter (`Painter.draw(alpha)`), not with
   `graphicsLayer`, because `graphicsLayer` adds a semantics node and the backdrop must have none (AC-19). The old
   image stays opaque under the fading-in new one (no dip to the canvas colour mid-way).
3. **Prefetch** runs `ImageLoader.execute` in the backdrop's own coroutine scope (cancelled on the next settle and when
   the backdrop leaves), instead of `enqueue`, so cancellation is structured and needs no main dispatcher.
4. **Failure of a card's image** shows the canvas colour (and scrim) for that target, as for the featured video.
5. **Image loader.** The backdrop resolves Coil's singleton (the app's allow-listed loader) lazily, on its first real
   request; tests provide a recording loader through an internal composition local.
6. **Focus.** The hero buttons join `FocusMemory` (§3.4). D-pad entry into Home (a focus change with a direction, not
   a programmatic request) goes to the last focused hero button group or card, else to Play, through
   `focusProperties { onEnter }` on Home's root group; `focusRestorer` is not used there because it also redirects
   programmatic restores. Up from a first-row card goes to the buttons group (restoring the last focused button);
   if the hero is scrolled out of composition, the list's beyond-bounds search composes it. A bring-into-view request
   from a hero button is widened to the whole hero (Android TV's default pivot `BringIntoViewSpec` would otherwise
   place the button at 30 % of the viewport and cut the title off), and the hero is scrolled back to offset 0 once
   that scroll ends.
7. **Initial focus flag.** One saveable `initialFocusDone` for the whole Home (set when anything on Home gains
   focus), so a chip change no longer moves focus to the new feed's first card.
8. **AC-20a** runs against the merged navigation-restyle (#64): Left from Play lands on the selected Home item with
   the hero's bounds unchanged, and Right enters Home on Play or on the remembered card (`TelvyAppHeroUiTest`).
   navigation-restyle's `NavHostContainer` wraps the NavHost; for Home it gets zero padding (§3.5).
9. **AC-15 helper.** The WCAG formula of designsystem-v2 AC-2 is test-internal to `:core:designsystem`; the hero test
   uses the same formula locally.
10. **Low-RAM.** `rememberBackdropFollowsFocus()` (internal expect/actual in `:app:shared`): Android
    `!ActivityManager.isLowRamDevice`, Desktop `true`.
