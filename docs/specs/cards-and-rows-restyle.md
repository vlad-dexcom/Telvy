# Spec: cards-and-rows-restyle

Task `cards-and-rows-restyle` from [`telvy-plan.md`](../../telvy-plan.md) §7: P1 of the design-concept adoption plan.
Depends on [`designsystem-v2`](designsystem-v2.md) (tokens and focus states v2), which itself extends
[designsystem](designsystem.md). Restyles the shared card and collection layer of `:core:ui` specified in
[features-public](features-public.md) §3.2 and extended by [library](library.md) §3.5.

Modules: `:core:ui` (main change), `:core:designsystem` (one additive parameter, §3.5), `:core:resources` (strings),
and empty-state call sites in `:feature:*` (§3.8).

Status: **accepted**. The user accepted all proposals; decisions are in §7. The implementation PR must reference the
`AC-n` IDs below in test names or KDoc and in its description.
*Amended in the TV spacing PR (user, 2026-12-02, approved TV spacing audit)*: rows and grids scroll edge to edge with
the safe area as `contentPadding` and a TV pivot (R7); the TV card width is 224dp (R1); the header→cards gap is small
and the gap between rows larger (R4a).

Inputs: the design concept "Ember Sunset (StreamPulse)" (`design_concept/stitch_cross_platform_video_streaming/`,
`ember_sunset_streampulse/DESIGN.md` §Components 1–2, 4 and the home screens) and the design-concept review
(§4 "P1 — cards-and-rows-restyle": scope, ACs, risks). As in designsystem-v2, the concept's **prose** wins over its
YAML/Tailwind where they disagree. Every colour, type style, shape, stroke, gutter and motion value below is a
**designsystem-v2 token referenced by name**; this spec defines no tokens of its own.

## 1. Goal

Make the most visible surfaces of the app — video, playlist and channel cards and the rows and grids that hold them —
look like the concept on TV, phone and desktop, and replace the text "Loading…" in rows and grids with skeletons,
**without changing what cards say to accessibility services or how D-pad focus moves and is restored**:

- `VideoCard` / `PlaylistCard` / `ChannelCard` restyled per DESIGN.md "Video Thumbnail Cards": tonal `surface` card,
  scrim duration pill, a 3dp gold watched-progress bar, two-level muted metadata, deterministic card height;
- public, reusable badges: `LiveBadge`, `DurationBadge`, `QualityBadge`;
- a section header with an optional "All" action, used by `ContentRow`;
- a public round `TelvyIconButton`;
- skeletons (`SkeletonCard`, `SkeletonRow`) sized exactly like the real cards, exposed as an indeterminate progress
  bar, static (no shimmer) so they are free on TV;
- empty and error states with an icon (`EmptyState`, `ErrorState`);
- rows and grids spaced by `AdaptiveInfo.gutter`.

## 2. Out of scope

- Tokens, fonts, the focus ring, focus scale, `focusBleed`, the state matrix of `TelvyButton`/`TelvyChip`/`TelvyCard`
  and the `HardcodedColor` / `InfiniteAnimation` detekt rules — all `designsystem-v2`.
- D-pad behaviour: `dpadNavigation`, `dpadFocusGroup`, `dpadFocusTrap`, `initialFocus`, `FocusMemory` / `FocusRestore`
  in `Collections.kt`, lazy keys and `rememberSaveable` rules (features-public §3.2.2) are not changed.
- Card **semantics**: the role, click action and content-description text of the three cards (features-public AC-11,
  library AC-24, third-party §3.6.3 branding) are unchanged; no new strings in content descriptions.
- Navigation chrome (`navigation-restyle`), the player overlay, its `ControlButton`s and the player LIVE label
  (`player-overlay-restyle`; it may later adopt `TelvyIconButton` / `LiveBadge`), Home hero (`tv-home-hero`), tabs,
  search field, settings rows, dialogs (`screens-restyle`).
- Wiring "All" to concrete destinations: no "All"/"see more" routes exist today; screens keep passing no `onShowAll`
  (§7 decision 3).
- Full-screen loading states (`TelvyLoading` used by screens, e.g. Home `rowsLoading`, Library auth loading,
  Licenses) — stay as they are; `SkeletonRow` is available for `tv-home-hero` / `screens-restyle` to adopt.
- Vertical (9:16) and cinematic (2.39:1) card variants from the concept (no Shorts, home-personalized §3).
- Hover play overlay on thumbnails, card "glow", animated LIVE pulse (no glow, no infinite animations —
  designsystem-v2 §3.8, M1).
- Quality data on cards: `Video` carries no stream info, so cards do not show `QualityBadge` (§7 decision 5).

## 3. Public interfaces

Package `tv.telvy.core.ui` (`:core:ui`, `commonMain`) unless noted. Existing signatures from features-public §3.2.2 /
§3.2.4 are kept; new parameters are appended and defaulted, so every existing call site compiles unchanged.

### 3.1 Badges

```kotlin
/** Pill on `colors.live` with a static 6dp `onLive` dot and the localized `video_live_badge` text in
 *  `typography.labelSmall`, `onLive`. Standalone it exposes its text; inside a card it is covered by the card's
 *  content description (§3.3). */
@Composable public fun LiveBadge(modifier: Modifier = Modifier)

/** `TelvyFormat.duration(duration)` in `typography.labelMedium.tabularNumbers()`, `onScrim` on `colors.scrim`,
 *  `shapes.pill`. Draws nothing (zero size) when the formatted text is empty (null/negative duration). */
@Composable public fun DurationBadge(duration: Duration?, modifier: Modifier = Modifier)

public enum class QualityBadgeStyle { Standard, Accessibility }

/** Technical badge ("4K", "HDR", "CC"): `shapes.small`, `surfaceVariant` fill, `strokes.hairline` `outline` border,
 *  `typography.labelSmall`; text `primary` for Standard, `onSurfaceVariant` for Accessibility. [text] is caller
 *  supplied (technical tokens are not translated). Intended for non-image surfaces (player menus, details). */
@Composable public fun QualityBadge(
    text: String, modifier: Modifier = Modifier, style: QualityBadgeStyle = QualityBadgeStyle.Standard,
)
```

Rules:

- No badge is focusable or clickable; none animates.
- `LiveBadge` contrast is `onLive`/`live` (designsystem-v2 AC-2); `DurationBadge` is `onScrim`/`scrim`, which holds over
  any thumbnail (scrim composited over white and black, designsystem-v2 §3.2.3).
- The `labelSmall` minimum (12sp phone/desktop, 15sp TV) replaces the concept's 10px badge text; no forced uppercase.

### 3.2 Cards (signatures unchanged)

```kotlin
@Composable public fun VideoCard(video: Video, onClick: () -> Unit, modifier: Modifier = Modifier,
                                 progress: Float? = null)
@Composable public fun ChannelCard(channel: Channel, onClick: () -> Unit, modifier: Modifier = Modifier,
                                   subtitle: String? = null)
@Composable public fun PlaylistCard(playlist: Playlist, onClick: () -> Unit, modifier: Modifier = Modifier)

/** The three card layouts; used to pick a matching skeleton. */
public enum class CardKind { Video, Playlist, Channel }
```

Visual contract (all built on `TelvyCard`, which designsystem-v2 makes `surface` / `shapes.medium` with the v2 focus
ring; cards add no focus or indication of their own):

| Part | VideoCard | PlaylistCard | ChannelCard |
|---|---|---|---|
| Media | 16:9 thumbnail, clipped by the card shape (`TelvyImage`, unchanged loading/branding rules) | 16:9 thumbnail | avatar 56dp, `CircleShape` (unchanged) |
| Bottom-end overlay | `LiveBadge` if `isLive`, else `DurationBadge(duration)`; inset `spacing.xs`; lifted by the progress-bar height when a bar is drawn | count badge: same style as `DurationBadge` with a leading `TelvyIcon.PlaylistPlay` (16dp, `onScrim`) and the `video_count` plural | — |
| Bottom bar | watched progress, **3dp**: `primary` fill over an `outlineStrong` track, full width, clamped 0..1, not drawn for null/0 (library §3.5); test tag `VideoCardTags.PROGRESS` kept | — | — |
| Title | `titleMedium`, `onSurface`, max 2 lines, ellipsis, **always reserves 2 lines**; after a 1-line title, line 1 and line 2 follow its line directly and the unused title line is left at the bottom of the text block (TV Home bugfix) | same | `titleMedium`, 1 line, ellipsis |
| Line 1 | channel name: `labelMedium`, `onSurfaceVariant`, 1 line | owner: `labelMedium`, `onSurfaceVariant`, 1 line (reserved even when empty) | subscribers: `labelMedium`, `onSurfaceMuted` |
| Line 2 | **date only** (user decision, 2026-12-02; was "views · date"): `Video.publishedText` as is when the source gives it localized (the 2026 TV tiles: "3 дня назад"), else the relative `publishedAt`; never the views, which are on the video screen (phone/desktop: `VideoScreen`; TV: the player overlay under the title). `labelMedium`, `onSurfaceMuted`, 1 line (reserved even when empty) | — | `subtitle`: `labelMedium`, `onSurfaceMuted`, 1 line (reserved even when null) |
| Text padding | `spacing.s` | `spacing.s` | `spacing.s` around the row; `spacing.s` avatar–text gap |

- "Reserves" means `minLines` = `maxLines` on the underlying text, so a card's height depends only on its width and the
  typography of the current device type, never on the data. This is what lets skeletons match exactly (§3.4) and
  keeps row heights stable while thumbnails and branding load.
- Metadata colours follow DESIGN.md: channel/owner names are "Text Secondary" (`onSurfaceVariant`); counts and dates
  are "Text Tertiary" (`onSurfaceMuted`, allowed on `surface` per designsystem-v2 §3.2.3).
- Content descriptions, `Role.Button`, click handling and the branding rules are byte-for-byte those of v1 (§2).

### 3.3 Section header and rows

```kotlin
/** Row/section title in `typography.titleLarge`, 1 line + ellipsis (Russian titles run 20–30 % longer), and, when
 *  [onShowAll] is set and the device type is not Tv, a trailing "All" action: localized `action_show_all` in
 *  `labelLarge`, `primary`, followed by `TelvyIcon.ChevronRight`; `Role.Button`, `focusHighlight(shapes.pill)`,
 *  `TelvyIndication`. The title is a semantics heading. */
@Composable public fun SectionHeader(title: String, modifier: Modifier = Modifier, onShowAll: (() -> Unit)? = null)

/** Unchanged contract (features-public §3.2.2) plus: header = SectionHeader(title, onShowAll); items spaced by
 *  LocalAdaptiveInfo.gutter; loading shown as skeletons of [skeleton] kind (§3.4); on TV, a non-null [onShowAll]
 *  adds a trailing "All" tile (§3.3 rules). */
@Composable public fun <T> ContentRow(
    title: String, state: PagedList<T>, key: (T) -> Any, onLoadMore: () -> Unit, onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onShowAll: (() -> Unit)? = null,          // new
    skeleton: CardKind = CardKind.Video,      // new
    listState: LazyListState = rememberContentRowState(),  // continue-watching PR-C2; tv-performance AC-30 default
    item: @Composable (T) -> Unit,
)

/** Unchanged contract plus: horizontal and vertical spacing = LocalAdaptiveInfo.gutter; skeleton loading (§3.4). */
@Composable public fun <T> ContentGrid(
    state: PagedList<T>, key: (T) -> Any, onLoadMore: () -> Unit, onRetry: () -> Unit,
    modifier: Modifier = Modifier, header: (@Composable () -> Unit)? = null,
    skeleton: CardKind = CardKind.Video,      // new
    item: @Composable (T) -> Unit,
)
```

Rules (normative):

- **R1 Gutters.** Item spacing in `ContentRow` and both axes of `ContentGrid` = `LocalAdaptiveInfo.current.gutter`
  (Phone 12, Desktop 24, Tv 40dp; designsystem-v2 §3.5), which is ≥ `FocusBleed` (12dp) on every device, so
  designsystem-v2 AC-27 (no ring overlap) keeps holding. Card width stays `minCardWidth` (*amended, TV spacing PR*:
  TV 224dp, so three cards and a 48dp peek of the fourth fit beside the rail; designsystem-v2 §3.5); `gridColumns` is
  applied to the width minus the horizontal `contentPadding` (R7). The `focusBleed` + `contentPadding` that
  designsystem-v2 PR-D2 adds to both containers are kept, per side, as R7 describes.
- **R2 Header focus on TV.** On `DeviceType.Tv` the header contains **no focusable element**, so Up/Down between
  stacked rows still moves card-to-card exactly as in v1. "All" on TV is a trailing tile instead: a `TelvyCard` with
  the `CardKind` bounds of [skeleton] (§3.4), centred `TelvyIcon.ChevronRight` (48dp, `onSurfaceVariant`) and
  `action_show_all` in `titleMedium`; content description = `action_show_all` + ", " + [title]. It is the last item
  after the loaded items and before the skeleton/error item, key `"tv.telvy.core.ui:show_all"`, and takes part in
  `FocusMemory` like any item.
- **R6 Composition cost (tv-performance §4.3, AC-30…AC-32).** No `BoxWithConstraints` per row or per thumbnail:
  the first-page skeleton count is computed from the window width (the `LazyRow` composes only the skeletons that
  fit), and `TelvyImage` passes all thumbnails to Coil, whose `ThumbnailSizeInterceptor` picks `bestFor(resolved
  width)` before the URL policy runs. Lazy items have content types (card, "All" tile, skeleton, error; in `ContentGrid`
  also the header). `rememberContentRowState()` sets `nestedPrefetchItemCount` to the cards that fit the window, so
  a prefetching parent `LazyColumn` (Home) composes a row's visible cards ahead of time. Card content descriptions are
  built inside `semantics {}` from templates resolved in composition (texts unchanged, AC-1/AC-2). Test-only
  composition counters: `LocalRowProbe`.
- **R3 Header focus on phone/desktop.** "All" is a normal focusable after the title; Tab/arrow order is title row →
  items. With `onShowAll == null` the header has no focusable element on any device (v1 parity).
- **R4 Header height** is fixed per device type (one `titleLarge` line + `spacing.s` top and bottom, and at least the
  "All" action height when present), so adding or removing "All" never moves the row's items.
- **R4a Header rhythm on TV** (*amended again in the TV spacing PR, user rule 2026-12-02: "the header→cards gap is
  too large and the header loses its link to its row; make it small, a slight overlap with the glow is acceptable,
  and make the gap between rows/groups clearly larger"* — Gestalt proximity). On TV, `ContentRow` and `SkeletonRow`
  add an 8dp spacer below the header, so the bottom of the title's line box is **16dp** above the cards
  (`HeaderCardGap`). Vertical lists that stack rows (Home) space them by `contentGroupGap()` = `spacing.xl` (32dp),
  so a row's cards end **40dp** above the next title's line box (with the header's 8dp top slack): 2.5× the header
  gap. A focused card's glow may slightly overlap its own title and never reaches the next row's (designsystem-v2
  §3.7.1, G-8, AC-44). Phone and desktop have no glow and keep the R4 layout and `spacing.m` between rows unchanged.
  *PR-D3 had a 48dp header gap (`FocusGlowBleed` + 8dp); it detached the title from its row.*
- **R7 Edge to edge and TV pivot** (*amendment, TV spacing PR*; designsystem-v2 §3.5a). `ContentRow` and
  `ContentGrid` gain `contentPadding: PaddingValues = safeContentPadding` (appended, defaulted). The row spans its
  parent's full width: the start/end of `contentPadding` inset the header and the first/last card (TV 48dp); its
  `LazyRow` takes `padding.withFocusBleed(containerFocusBleed)` and `focusBleed(padding, bleed)` — on TV 48dp ≥ 35dp
  needs no horizontal bleed, the vertical bleed stays. The grid fills its area with `contentPadding` on all sides
  (callers pass 0 on a pane's inner edge and on the top below padded chrome, where the bleed keeps the glow).
  On TV both wrap their scroller in `TvPivot` (leading = the scroller's start/top padding) and mark items with
  `pivotItem`, so the focused card is pinned at the start padding (rows) or its line at the top padding (grids); the
  row itself is a `pivotItem`, so a parent list pins the whole row, header included.

### 3.4 Skeletons

```kotlin
/** Static placeholder with exactly the bounds a [kind] card has at the same width (§3.2): `TelvyCard`-shaped
 *  `surface` box with `surfaceVariant` blocks for media, title lines and metadata lines. Not focusable. Exposes
 *  `progressBarRangeInfo = Indeterminate` and the localized `state_loading` content description. */
@Composable public fun SkeletonCard(kind: CardKind = CardKind.Video, modifier: Modifier = Modifier)

/** A header placeholder (SectionHeader height) and a non-scrollable row of SkeletonCards of `minCardWidth` spaced by
 *  `gutter`, filling the available width (last one may be cut). One indeterminate progress node for the whole row;
 *  the child cards' semantics are cleared. */
@Composable public fun SkeletonRow(kind: CardKind = CardKind.Video, modifier: Modifier = Modifier)
```

Rules (normative):

- **S1 Exact size.** For any width `w` and device type, `SkeletonCard(kind)` has the same measured size as the real
  card of that kind at width `w`, for every data shape (short/long/empty title and metadata, live or not,
  with/without progress). This follows from the reserved lines in §3.2 and is tested (AC-14).
- **S2 Static.** No shimmer and no animation on any device: designsystem-v2 M1 bans infinite animations and a finite
  sweep adds frames for no information (§7 decision 1). Skeletons therefore cost nothing on TV and never block `waitForIdle`.
- **S3 Rows.** `ContentRow` with `isLoading`:
  - no items yet → as many `SkeletonCard(skeleton)` lazy items as fit the viewport width plus one (keys
    `"tv.telvy.core.ui:skeleton:<i>"`), each in the same `Box(width = minCardWidth)` slot real items use;
  - items present (next page) → one trailing `SkeletonCard(skeleton)` replacing the v1 `TelvyLoading` status item.
  The whole row exposes exactly one indeterminate progress node while loading (the first skeleton's; the others are
  cleared).
- **S4 Grids.** `ContentGrid` with `isLoading`: no items → `2 × columns` skeleton cells; items present → `columns`
  skeleton cells (one full grid line) instead of the v1 full-span `TelvyLoading`. Same single-progress-node rule.
- **S5 Inline error.** The row/grid error item (`ErrorState` + Retry, v1 key `ErrorKey`) is laid out in a slot with
  the `SkeletonCard(skeleton)` bounds (row) or a full-span line of that height (grid), using the compact layout of
  §3.5.
- **S6 Focus.** Skeletons are never focusable, so a row that shows only skeletons is skipped by D-pad exactly like the
  v1 loading item. When items replace skeletons they occupy the same slots, so row height and item x/y do not change
  and geometric focus search (Up/Down between rows, `dpadFocusGroup(restoreFocus = false)`) sees the same layout.

### 3.5 Empty and error states

```kotlin
// :core:designsystem, .component — additive, defaulted slot (designsystem §3.5 TelvyMessage)
@Composable public fun TelvyMessage(
    text: String, modifier: Modifier = Modifier, actionLabel: String? = null, onAction: (() -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,   // new: drawn above the text
)

// :core:designsystem, .component — visibility internal → public (added by the implementation PR): the "All" action
// and TelvyIconButton live in :core:ui and must use the same hover/press overlays as TelvyButton/TelvyCard
// (designsystem-v2 §3.7 state matrix); exposing the existing class is smaller than a second implementation.
public data class TelvyIndication(val overlay: Color, val states: TelvyStates) : IndicationNodeFactory

// :core:ui
/** TelvyMessage with a decorative icon (default `TelvyIcon.Info`, tint `onSurfaceMuted`) above [text]. */
@Composable public fun EmptyState(
    text: String, modifier: Modifier = Modifier, icon: TelvyIcon = TelvyIcon.Info,
    actionLabel: String? = null, onAction: (() -> Unit)? = null,
)

/** Signature unchanged. Adds a decorative icon tinted `colors.error` chosen by [AppError.stateIcon]. */
@Composable public fun ErrorState(error: AppError, onRetry: () -> Unit, modifier: Modifier = Modifier)

/** Network → WifiOff; AuthRequired → Login; everything else → Error. */
public val AppError.stateIcon: TelvyIcon
```

- Icon size: 48dp on Phone/Desktop, 64dp on TV; icons are decorative (`contentDescription = null`), so the
  semantics of both states stay text + optional Retry/action button (v1 parity).
- Text stays `titleMedium` centred (`onSurface`); the action stays `TelvyButton` (Primary), which gets the pill shape and
  v2 focus from designsystem-v2.
- **Compact layout** (used by S5): when the available height is below icon + 2 text lines + button, the icon is
  omitted and the text is limited to 2 lines with ellipsis; Retry is always shown when retryable.

### 3.6 Icon button and icons

```kotlin
/** Round icon-only button (concept: 40px circle). Visual circle 40dp (Phone/Desktop) / 48dp (TV); on Phone the
 *  layout bounds are at least 48dp (touch target) with the circle centred. Fill `surface`, icon tint
 *  `onSurfaceVariant` (24dp; 28dp TV); `focusHighlight(CircleShape)`, `TelvyIndication` (hover/press per
 *  designsystem-v2 §3.7), `Role.Button`, [contentDescription] required (icon-only control). Disabled: not
 *  focusable, `states.disabledAlpha`. */
@Composable public fun TelvyIconButton(
    icon: TelvyIcon, contentDescription: String, onClick: () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true,
)

public enum class TelvyIcon { /* existing … */ ChevronRight, PlaylistPlay, Info, Error, WifiOff, Login }
```

New entries use Material Symbols Outlined path data (`chevron_right`, `playlist_play`, `info`, `error`, `wifi_off`,
`login`), Apache-2.0, already attributed in `NOTICE` (no new licence entry).

### 3.7 Resources

New keys in `values/strings.xml` and `values-ru/strings.xml` (designsystem AC-17 parity): `action_show_all`
("All" / «Все»). `state_loading`, `video_live_badge`, `video_count`, `library_watched_percent` and the card
description strings are reused unchanged.

### 3.8 Call-site migration

Existing empty-state `TelvyMessage` calls switch to `EmptyState` with the **same text, test tag, action label and
action**: Home `home_empty` (both, `HomeTags.EMPTY`), Playlist `playlist_empty`, Library per-section `library_empty_*`
(`LibraryTags.EMPTY`), Search `search_no_results` (`SearchTags.NO_RESULTS`), Channel `channel_tab_empty` and
`channel_no_tabs`, Settings licences `licenses_empty`. Icons: History for Library history, Search for no results,
Info elsewhere. Sign-in prompts and `PlaceholderScreen` stay `TelvyMessage`. Library's Subscriptions channel row
passes `skeleton = CardKind.Channel`; other rows/grids keep the default.

## 4. Acceptance criteria

Each AC is covered by at least one test whose name or KDoc references `cards-and-rows-restyle AC-n`. Compose UI tests
live in `:core:ui` `desktopTest` (as `CardsAndRowsTest`), pure tests in `commonTest`. Pixel samples compare against
the token values of designsystem-v2 under `TelvyTheme` defaults; geometry is measured with `getBoundsInRoot()`.

**Cards and badges**

1. **AC-1** `VideoCard` keeps features-public AC-11 and library AC-24 green **unchanged** (badge/title/channel/meta
   texts, `Role.Button`, resource-built content description incl. the watched percentage, TV `focusHighlight`), and
   the content description is identical to the v1 string for the same inputs (en and ru; live, VOD, with progress,
   branded title).
2. **AC-2** `ChannelCard` and `PlaylistCard` expose the same `Role.Button`, click action and content description as v1
   for the same inputs (subscriber count null/non-null, subtitle null/non-null, video count null/non-null).
3. **AC-3** No card adds a focusable or semantics node with actions: in a `ContentRow` of each card kind, the number of
   focusable nodes equals the number of items (plus the TV "All" tile when set); Enter/DirectionCenter on a focused
   card calls `onClick` exactly once (designsystem AC-13 style).
4. **AC-4** `VideoCard` pixels: card fill = `surface`; a VOD video shows `DurationBadge` whose fill = `scrim` and text
   pixels = `onScrim`; a live video shows `LiveBadge` with `live` fill and no duration badge; with `progress = 0.4`
   the bottom 3dp of the thumbnail are `primary` over the left 40 % and `outlineStrong`-composited track over the
   rest, and the bar is exactly 3dp high; with `null`/`0f` there is no bar and the badge sits `spacing.xs` above the
   thumbnail bottom.
5. **AC-5** Metadata colours: in `VideoCard` the channel line is drawn in `onSurfaceVariant` and the views/date line in
   `onSurfaceMuted`; in `ChannelCard` the subscriber line is `onSurfaceMuted`; titles are `onSurface` in
   `titleMedium` (verified via text-layout styles captured by a test `TextStyle` probe or pixel sample).
6. **AC-6** Deterministic height: for each card kind, at a fixed width and device type, cards built from a 1-line and a
   5-line title, empty and non-empty metadata, live/VOD and with/without progress all have equal height; on TV the
   height is larger than on Phone (TV typography).
7. **AC-7** `LiveBadge` standalone shows the localized `video_live_badge` (en "LIVE", ru per `values-ru`), draws a
   static `onLive` dot, and two captures 500ms apart with `autoAdvance = true` are identical (no animation).
8. **AC-8** `DurationBadge`: 4:05, 1:02:03 render the `TelvyFormat.duration` text; `null` and a negative duration
   have zero size and no text node; the text style has `fontFeatureSettings = "tnum"` (designsystem-v2
   `tabularNumbers()`).
9. **AC-9** `QualityBadge`: Standard text pixels = `primary`, Accessibility = `onSurfaceVariant`; fill =
   `surfaceVariant`; corner radius = `shapes.small` (pixel at the corner differs from an unrounded box); no focusable
   node.
10. **AC-10** `PlaylistCard` with `videoCount = 12` shows the `video_count` plural text and the PlaylistPlay icon in a
    `scrim` badge; with `null` no badge.

**Section header and rows**

11. **AC-11** `SectionHeader`: title is a heading (`SemanticsProperties.Heading`), 1 line with ellipsis for a 200-char
    ru title; with `onShowAll` on Phone/Desktop an "All" node with `Role.Button` and text `action_show_all` exists and
    clicking it (touch, Enter) calls `onShowAll` once; with `onShowAll = null`, or on TV, the header has no focusable
    node; the header height is the same with and without "All" (R4).
12. **AC-12** TV "All" tile (R2): in a TV `LazyColumn` with two `ContentRow`s, row 2 having `onShowAll`: Down from
    card k of row 1 lands on a card of row 2 (never on a header), Up from row 2 lands on row 1; Right from the last
    loaded item of row 2 focuses the "All" tile, whose bounds equal `SkeletonCard(skeleton)` bounds and whose
    content description contains `action_show_all` and the row title; Enter on it calls `onShowAll` once.
13. **AC-13** Gutters (R1): adjacent item bounds in `ContentRow`, and both axes of `ContentGrid`, are spaced by exactly
    12 / 24 / 40dp for Phone / Desktop / Tv; designsystem-v2 AC-26 (ring not clipped at row edges) and AC-27 (no
    overlap) pass on rows and grids after the change.

**Skeletons**

14. **AC-14** Exact size (S1): for each `CardKind`, for Phone and TV, at widths 160, 240 and 320dp, `SkeletonCard`
    bounds equal the bounds of the real card at the same width for every data shape of AC-6.
15. **AC-15** Semantics: a standalone `SkeletonCard` has `ProgressBarRangeInfo.Indeterminate` and content description
    `state_loading`, and is not focusable; a `SkeletonRow`, a loading `ContentRow` and a loading `ContentGrid` each
    expose exactly one node with `progressBarRangeInfo` (first page and next page); no "Loading…" text node is shown
    in rows or grids.
16. **AC-16** Static (S2): a loading `ContentRow` captured twice 1s apart with `autoAdvance = true` renders identical
    pixels, and `waitForIdle()` returns while skeletons are shown (no perpetual frames) — on TV and Phone.
17. **AC-17** Row first load (S3): with `PagedList(items = [], isLoading = true)` the row shows `SkeletonCard`s in
    `minCardWidth` slots spaced by `gutter` filling the viewport; after the state changes to 5 items, item 0..k bounds
    equal the skeleton bounds they replaced and the row's height is unchanged.
18. **AC-18** Next page (S3/S4): with items and `isLoading = true`, a row shows exactly one trailing `SkeletonCard` and
    a grid exactly one line of `columns` skeleton cells; `onLoadMore` is not called while loading (features-public
    AC-8 rules unchanged).
19. **AC-19** Focus with skeletons (S6, TV): in a two-row `LazyColumn` where row 2 shows only skeletons, Down from row
    1 keeps focus in row 1 (nothing focusable below), and after row 2 loads, Down from card k of row 1 focuses the
    row-2 card whose horizontal centre is nearest — the same card as in a control layout where row 2 was loaded from
    the start; row 1's focused bounds do not change when row 2 switches from skeletons to items.
20. **AC-20** Inline error (S5): a row in error shows `ErrorState` with Retry in a slot of `SkeletonCard` bounds;
    Retry is focusable and calls `onRetry`; the message is ≤ 2 lines; non-retryable errors show no Retry
    (features-public AC-12 rules).

**States, icon button, migration, regressions**

21. **AC-21** `ErrorState` shows the icon of `stateIcon` (Network → WifiOff, AuthRequired → Login, Http/Unknown/
    Unavailable → Error; unit test over every `AppError` subtype) tinted `error`; `EmptyState` shows its icon tinted
    `onSurfaceMuted`; in both the icon has no semantics node, and the semantics (text, Retry/action button) equal
    v1's `TelvyMessage` output; icon size is 48dp Phone / 64dp TV.
22. **AC-22** `TelvyIconButton`: `Role.Button` with the given content description; Enter/DirectionCenter/touch/click
    call `onClick` once; disabled → not focusable and not clickable; focused in Remote mode it renders the v2 ring
    (designsystem-v2 AC-16 style sample on a `CircleShape`); visual circle 40dp Phone/Desktop, 48dp TV, Phone layout
    bounds ≥ 48dp.
23. **AC-23** New icons: every new `TelvyIcon` entry builds an `ImageVector` with non-empty path data (parameterised
    over `TelvyIcon.entries`); `action_show_all` exists in every locale (designsystem AC-17 covers it).
24. **AC-24** Call-site migration (§3.8): each listed screen's empty state is found by its existing test tag and
    shows the same text and action as before; the existing tests of those screens pass **unchanged**.
25. **AC-25** Focus restore unchanged: features-public AC-10 tests (`ac10RowRestoresFocusAndScrollAfterBack`,
    `ac10RowScrolledBackIntoViewDoesNotStealFocus`), designsystem AC-8…AC-10, home-personalized and library focus
    tests and app-shells navigation focus tests pass **unchanged**; additionally AC-10's scenario passes with row 1
    having `onShowAll` on TV and with the focused item being the "All" tile.
26. **AC-26** Tokens only: `:core:ui` main code passes designsystem-v2 `HardcodedColor` and `InfiniteAnimation` rules;
    `./gradlew prePr` passes.

## 5. §3 security checklist

| §3 item | Applies? | How |
|---|---|---|
| 1 Network / TLS | Yes (negative) | No new network use. Thumbnails/avatars still go through `TelvyImage` / `ImageUrlPolicy` (features-public AC-5); skeletons and badges load nothing; icons are bundled path data. |
| 2 Tokens | No | — |
| 3 Auth-header isolation | No | No HTTP code touched. |
| 4 Backups | No | Stores nothing; no new saved state beyond the existing `rememberSaveable` focus memory (the "All" tile key is a constant). |
| 5 Android components | Yes (negative) | No new components or permissions. |
| 6 Updates | No | — |
| 7 Remote JS / WebView | No | — |
| 8 Logs | Yes (negative) | No logging added; error states keep never showing `AppError.message` (features-public AC-12). |
| 9 Privacy | Yes (negative) | Content descriptions unchanged (AC-1, AC-2): no extra personal data (e.g. watch progress) is exposed beyond what library §3.5 already announces. |
| 10 Supply chain | No | No new dependencies; icon path data from the already-attributed Material Symbols (Apache-2.0). |
| 11 R8 / debuggable | Yes (indirect) | No reflection; `prePr` builds release variants. |
| 12 DIAL / cast | No | — |

## 6. Dependencies

- **Tasks**: `designsystem-v2` **both** implementation PRs merged first — PR-D1 (tokens: `surface`, `surfaceVariant`,
  `onSurfaceVariant`, `onSurfaceMuted`, `primary`, `live`/`onLive`, `scrim`/`onScrim`, `outline`, `outlineStrong`,
  `error`; `shapes.small`/`medium`/`pill`; `strokes.hairline`; `labelSmall`, `labelMedium`, `titleMedium`,
  `titleLarge`, `tabularNumbers()`; `AdaptiveInfo.gutter`; `states.disabledAlpha`; `HardcodedColor`) and PR-D2
  (`focusHighlight` v2, `FocusBleed`, `focusBleed()` on `ContentRow`/`ContentGrid`, `TelvyCard` = `surface`,
  `InfiniteAnimation`). Merged: `features-public` (cards, rows, `ErrorState`), `library` (`VideoCard` progress),
  `third-party` (branding), `home-personalized`.
- **Libraries**: none new.
- **Downstream**: `player-overlay-restyle` (may adopt `TelvyIconButton`, `LiveBadge`, `QualityBadge`),
  `tv-home-hero` and `screens-restyle` (`SkeletonRow`, `SectionHeader`, `EmptyState`).
- **Implementation**: one PR, `cards-and-rows-restyle: cards, badges, skeletons, states (AC-1…AC-26)`, with
  before/after screenshots of Home, Library and a channel on the TV emulator, a phone emulator and Desktop.
- Module rule unchanged: `:core:ui` depends on `:core:designsystem`, `:core:model`, `:core:resources`,
  `:core:common`; `:core:designsystem` gains no dependency (the `TelvyMessage` icon is a slot).

## 7. Resolved decisions

The user accepted every proposal below as written.

1. **Shimmer at all?** The task allows "no shimmer or a draw-phase-only one on TV", but designsystem-v2 M1 /
   `InfiniteAnimation` bans infinite animations everywhere. — *Decision: static skeletons on every device* (S2). A
   draw-phase shimmer on phone/desktop would need an M1 exception for a loading-only `infiniteRepeatable`; we can
   revisit if static skeletons feel dead in review.
2. **Progress-bar track token.** The concept uses `rgba(250,248,245,.2)`; designsystem-v2 has no "track" role. —
   *Decision: `outlineStrong`* (`Stone50` @ 16 %, "borders that must stay visible over images"). If it reads too weak
   over bright thumbnails, designsystem-v2 adds a `progressTrack` role rather than this task defining one.
3. **Which rows get "All", and where does it go?** No list routes exist (Home trending categories are already paged
   rows). — *Decision: ship the API only; no screen passes `onShowAll` in this task.* Candidates (Library sections on
   Home, channel tabs) are decided by `screens-restyle` / `tv-home-hero` with their own routes.
4. **"All" on TV: header button or trailing tile?** A focusable in the header sits between rows and makes Up/Down
   between rows unpredictable. — *Decision: trailing tile on TV, header action on phone/desktop* (R2/R3), keeping
   v1 Up/Down behaviour on TV.
5. **`QualityBadge` data.** `Video` has no resolution/HDR. — *Decision: badge component only;* no card shows it.
   `player-overlay-restyle` uses it in the quality menu (height/fps/HDR from `VideoStream`). Adding quality to
   `Video` would need parser work in `data/*` and is not worth it for a card badge.
6. **Duration badge shape.** DESIGN.md prose says "Duration pill", Tailwind uses a 4px radius. — *Decision: pill*
   (prose wins, as in designsystem-v2), keeping 4px `shapes.small` for technical `QualityBadge`s so the two read
   differently.
7. **TV metadata size (designsystem-v2 Q9).** `labelMedium` is 15sp on TV; the review asks for ≥ 16sp. —
   *Decision: keep `labelMedium`* and check on the TV emulator in the PR screenshots; switching card metadata to
   `bodySmall`(15sp)/`bodyMedium`(17.5sp) later is a one-line style change and AC-14 keeps skeletons in sync.
8. **Section title style.** Concept headline-lg (24/32, w700) maps to `titleLarge` (22/28, Manrope 700); v1 rows use
   `titleMedium`. — *Decision: `titleLarge`* for `SectionHeader`. Rows move down by ~6dp (Phone) / ~7dp (TV); this is
   an accepted layout change of this task, not a designsystem-v2 AC-26 regression (that AC's "positions equal v1"
   applies to the designsystem-v2 PRs).
9. **TV gutter 40dp.** Fewer cards fit per TV row (cards keep `minCardWidth`). — *Decision: accept*, as the review
   recommends the concept's TV gutter; if the TV emulator screenshots show too few cards, lower the TV `gutter` in
   designsystem-v2 rather than here.
10. **Card title lines.** Reserving 2 title lines makes cards with short titles taller than in v1. — *Decision:
    accept*; it is required for exact skeletons (S1) and stable row heights, and matches the concept's fixed card
    grid.
11. **LIVE badge position.** — *Decision: bottom-end, where the duration would be* (the two are mutually exclusive),
    so the thumbnail overlay stays in one corner and the progress bar lift rule covers both.
