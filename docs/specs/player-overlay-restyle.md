# Spec: player-overlay-restyle

Redesign task `player-overlay-restyle` (P1) from the design-concept review ("Ember Sunset / StreamPulse", §4 "P1 —
player-overlay-restyle"). It restyles the player overlay of `:feature:player-ui` (features-public
[§3.7](features-public.md)) to the concept's TV video player and watch-page screens
(`design_concept/stitch_cross_platform_video_streaming/streampulse_android_tv_10_foot_video_player`,
`…_android_mobile_watch_page`, `…_unified_responsive_watch_desktop_tablet`).

It builds on `designsystem-v2` (tokens and focus states, spec PR #55, open) and `cards-and-rows-restyle`
(`TelvyIconButton`, `LiveBadge`, `TelvyIcon.ChevronRight`; spec PR #57, open). This spec **uses** their APIs and
defines no tokens of its own. Names are those of designsystem-v2 §3 (#55) and cards-and-rows-restyle §3 (#57); until
both merge they may still be renamed (§6.1, §7 decision 1).

It keeps every behaviour contract of features-public §3.7 (key table §3.7.4, AC-30…AC-41, AC-49, AC-51),
library §3.7 (Start over, AC-31), third-party §3.6 (SponsorBlock skip through `SegmentSkipSource`, branded title)
and remote-control §3.7 (remote queue, approval dialog above the player). This task changes **how** the overlay
looks, not **what** it does.

Status: **accepted**. The user accepted all proposals; decisions are in §7.
The implementation PR must reference the `AC-n` IDs below in test names or KDoc (for example
`restyleAc7SeekBarGrowsOnFocus`) and in its description.

## 1. Goal

Make the player look like the concept on TV, Desktop and Phone without blur and without changing input behaviour:

| Area | Today | After this task |
|---|---|---|
| Scrims | flat black 60 % boxes behind the top and bottom panels (`ScrimAlpha`) | one warm vertical gradient layer (`colors.scrim` at the top and bottom edges, transparent in the middle); no blur anywhere |
| Play/pause | a `TelvyButton(Secondary)` like the others | a large gold circular `PlayPauseButton` (internal, built from tokens), still first in the row and the default focus |
| Other controls | private `ControlButton` (`TelvyButton` + icon) | `TelvyIconButton` (round, 40 dp; 48 dp on TV), including Start over (skip-to-start icon); the text action Details uses a pill `TelvyButton` |
| Seek bar | 6 dp flat track, buffered, played, yellow segment ranges | track 4 dp → 8 dp when focused, buffered, gold played, a thumb, **chapter markers** next to the SponsorBlock segment ranges, current chapter title above the bar |
| LIVE | a private `LiveRed` text box | the public `LiveBadge` from `cards-and-rows-restyle` |
| Menus | a column of full-width `TelvyButton`s, selected = Primary fill | side panel (TV/Desktop) or bottom sheet (Phone) of menu rows: label, current value, ✓ on the selected entry, a back header in submenus |
| SponsorBlock | Skip = `TelvyButton(Primary)`, Skipped = text on a black box | Skip = pill with an icon; Skipped = toast with a ✓ |
| Up next | title + two buttons on `surface` | card with a 16:9 thumbnail, title, a gold countdown bar and the two buttons |
| Key hints (TV) | none | a non-focusable hint bar under the seek bar (OK / ◀▶ / BACK) |
| Phone layout | same single row as TV (overflows on 360 dp) | concept watch page: −10 / Play / +10 centred over the video, Settings top-right, Subtitles / PiP / Fullscreen next to the time label |

### 1.1 Invariants (normative, from the review's risk list)

1. The AC-32 key table tests stay green **and unchanged** (§4, AC-1).
2. Menus keep `dpadFocusTrap(Up, Down, Left, Right)` and `initialFocus` on the selected entry.
3. The overlay, prompts, hints and menus never cover cues (AC-34 extended, AC-12).
4. Every existing `PlayerTags` constant keeps its value and stays on an element with the same role (AC-2).
5. On TV and Desktop the overlay opens with focus on play/pause, and play/pause stays the **first** focusable element
   of the controls row (Right from play/pause reaches the next control, as asserted by
   `ac32VisibleOverlayAndBackOrder`).
6. No new focusable element is placed between the controls row and the seek bar: Down from any control focuses the
   seek bar (features-public §3.7.4). The chapter title, time label, LIVE badge and key hints are not focusable.
7. Visual changes happen in the draw phase or in a stable layout: focusing the seek bar or a control does not change
   any element's bounds (no reflow that could break focus restore).

## 2. Out of scope

- Any change to the key table, `PlayerKeyHandler`, `PlayerViewModel` behaviour, auto-hide timing, Back order,
  playback flow, menus' content or labels (features-public §3.7.3–§3.7.5, AC-30/AC-31). The only VM change is the
  additive `chapters` field (§3.2).
- New tokens, colours, typography, shapes or focus visuals: they come from `designsystem-v2` (§6.1). New shared
  components other than those named in §6.1 (`TelvySidePanel`/`TelvyBottomSheet`/`TelvyToast` stay internal to
  `:feature:player-ui` unless a dependency already provides them, §7 decision 4).
- Blur, glass or backdrop effects of any kind (review §2.9: no backdrop blur in Compose, video is a `SurfaceView`/mpv
  surface, `Modifier.blur` needs API 31).
- Overlay show/hide animations and screen transitions (a later motion task). This task adds no layout animation
  (§1.1 invariant 7); only the seek-bar growth animates, in the draw phase and honouring `motion.reduced` (§3.4).
- A "previous" button, a bookmark/save button, a "Queue & in this broadcast" row, Cast, Wi-Fi indicators, chapter
  list or chapter navigation in the overlay (chapters stay on the Details screen, features-public §3.6). Seeking to a
  chapter from the seek bar is not added.
- Showing the remote-control queue as a list or any remote indicator in the overlay (remote-control §2: the player
  shows "Up next" as today). The remote approval dialog (remote-control §3.8) is not restyled here.
- Tech badges (4K/HDR/codec) in the overlay. The current quality is already shown in the Quality menu row.
- Error and loading screens of the player (`ErrorOverlay`, `TelvyLoading`), the "Resumed at" message's text and
  timing (library §3.7), and cue typography/size (features-public §3.7.5); cues only get the warm scrim colour.
- The Details screen (`:feature:video`) and the Desktop/Phone watch page around the player.

## 3. Public interfaces

### 3.1 Module boundaries

| Module | Change |
|---|---|
| `:feature:player-ui` | Restyled `Overlay`, `SeekBar`/`TimelineBar`, `PlayerMenuPanel`, `SidePrompts`, `Cues`; new internal composables (§3.3–§3.9); `PlayerUiState.chapters` (§3.2); new `PlayerTags` (§3.10). Uses only `designsystem-v2` tokens and `cards-and-rows-restyle` components; the private `LiveRed`, `ScrimAlpha` colour use, `TrackColor`/`BufferedColor`/`SegmentColor` and `ControlButton` are removed. |
| `:core:ui` | `TelvyIcon` gains `Check` and `ArrowBack` (`ChevronRight` comes from cards-and-rows-restyle) (Material Symbols Outlined path data, Apache-2.0, already in `NOTICE`). Additive. |
| `:core:resources` | New en/ru strings (§3.11). Additive. |
| everything else | unchanged |

No public signature of `:feature:player-ui` changes except the additive `PlayerUiState.chapters`. `PlayerScreen`,
`PlayerViewModel`'s functions, `PlayerEngine`, `SegmentSkipSource`, `PlayerMenu` and `PlayerScreenError` are
unchanged.

### 3.2 State (additive)

```kotlin
public data class PlayerUiState(
    // … all existing fields unchanged (features-public §3.7.2, library §3.7) …
    /** Chapters of the current video for the seek bar (sorted, sanitised, §3.4); empty for live items and until resolved. */
    val chapters: List<Chapter> = emptyList(),   // tv.telvy.data.youtube.api.Chapter(start, title)
)
```

- `PlayerViewModel` fills `chapters` from the `VideoDetails` it already loads in resolve step 1 (features-public
  §3.7.3); no extra request. Sanitising is pure:
  `internal fun sanitizeChapters(chapters, duration: Duration?, isLive: Boolean): List<Chapter>`. It
  drops entries with `start < 0` or `start >= duration`, sorts by `start`, keeps the first of equal `start`s, caps
  at `MaxChapters = 100`, and returns empty when `duration` is null/zero, the item is live, or fewer than 2 chapters
  remain (a single chapter is not a chapter list).
- `PlayerUiState.toString()` keeps the features-public AC-40 guarantee; chapter titles are not secrets but are not
  logged by player-ui either.
- `internal fun currentChapter(chapters: List<Chapter>, position: Duration): Chapter?` — the last chapter with
  `start <= position`, or null.

### 3.3 Overlay layout (normative)

All sizes below are base (phone/desktop) dp; on TV, sizes that come from tokens or components (typography × 1.25,
`TelvyIconButton` 40 → 48 dp) scale as those define. Spacing uses `TelvyTheme.spacing`, content padding uses
`LocalAdaptiveInfo.current.contentPadding` (TV overscan 48×27 dp, designsystem AC-3). Text and icons drawn over the
video use `colors.onScrim`; `onSurfaceMuted` is never used over the scrim or on `surfaceActive` (designsystem-v2
§3.2.3 disallowed pairs).

**Panel inset** (*amended, TV spacing PR, 2026-12-02*): the top and bottom panels, the seek flash, the Skipped toast
and the side prompts sit inside the content padding plus `overlayInset()`: **0 on TV**, so they sit exactly on the
48 × 27 dp safe area (they were inset 64 × 43 dp, about 16 dp of seek bar lost per side), `spacing.m` on phone and
desktop (unchanged). Menus and cues keep their `spacing.m` inside the safe area.

**Scrim** (amended by tv-performance F5, §7 decision 3). Two gradient bands, one per panel, and nothing between
them (designsystem-v2 §3.8: `colors.scrim` plus vertical gradients; no blur): `OVERLAY_TOP` draws a
`Brush.verticalGradient` from `colors.scrim` at its top edge (the window top) to transparent at its bottom edge, and
`OVERLAY` one from transparent at its top edge to `colors.scrim` at its bottom edge (the window bottom). Each band is
the panel's own background, so it is sized by the panel's layout (including content padding) and the area between
the panels is not drawn at all. The gradients equal the former full-window gradient within the bands; it only drew
transparent pixels in between, over 4K video, on every frame. While the overlay is hidden there is no scrim except
under `SEEK_FLASH` (§3.4) and the cue background. No `Modifier.blur`, `RenderEffect` or `dropShadow` is used anywhere in `:feature:player-ui`.

**Focus room.** Every focusable overlay element has at least `FocusBleed` (12 dp, designsystem-v2 §3.7) of free
space to the panel and window edges, so the double ring and focus scale are never clipped; the menu's scrolling
column uses `focusBleed(vertical = true)` with the matching `contentPadding`.

**Top panel** (`OVERLAY_TOP`): title (`OverlayTitle`, branded title as today) in `headlineMedium`, max 2 lines with
ellipsis, `onScrim`; below it the view count of the video details (`VIEWS`, `labelLarge`, `onScrim`, 1 line, omitted
when unknown; added 2026-12-02: cards show only the date, cards-and-rows-restyle §3.2); the channel button (`CHANNEL`)
below it as `TelvyButton(Secondary)` (pill in v2). On Phone, the
Settings `TelvyIconButton` (`SETTINGS`) sits at the top-end of this panel (§3.3.2).

**Bottom panel** (`OVERLAY`), top to bottom:

1. the controls row (`CONTROLS`, a `dpadFocusGroup`) — TV/Desktop layout §3.3.1, Phone layout §3.3.2;
2. the chapter/time line (not focusable): current chapter title (`CHAPTER_TITLE`, 1 line, ellipsis) at
   the start (`labelLarge`, `onScrim`), `LiveBadge` (`LIVE`, live items only) and the time label (`TIME`,
   `labelLarge.tabularNumbers()`, `onScrim`) at the end;
   hidden on TV/Desktop while a seek gesture is active, when the preview cluster above the bar shows the preview's
   chapter and time instead ([progressive-seek](progressive-seek.md) §3.7);
3. the seek bar row (`SEEK_BAR`, §3.4);
4. TV only: the key-hint bar (`KEY_HINTS`, §3.8), not focusable.

The order controls → seek bar keeps "Down from the controls row focuses the seek bar" (§1.1 invariant 6). Item 2
sits between them but has no focusable node.

#### 3.3.1 Controls row on TV and Desktop

```
[ ◉ Play/Pause ] [⏮]? [⟲10] [⟳10] [⏭]? [Details]?   ……spacer……   [⚙] [CC] [PiP]? [⛶]?
  └ PlayPauseButton (gold)      └ TelvyIconButton (round)                  └ TelvyIconButton (round)
```

- Focus order is exactly today's: play/pause, Start over (when `resumedFrom != null`), replay, forward, next (when
  `hasNext`), Details (when `onOpenDetails != null`), settings, subtitles, PiP, fullscreen. The non-focusable spacer
  only pushes the tool cluster to the end; `dpadNavigation` moves across it.
- **Play/pause** (`PLAY_PAUSE`): internal `PlayPauseButton` — the `TelvyIconButton` recipe (#57 §3.6) with a
  `colors.primary` fill, `onPrimary` icon (32 dp; 40 dp on TV), `CircleShape`, `focusHighlight(CircleShape)`,
  `TelvyIndication`, `Role.Button`, large size
  (64 dp; 80 dp on TV), icon Play/Pause with the existing content descriptions. It keeps
  `Modifier.focusRequester(playPauseFocus)`. Its focus is the designsystem-v2 double ring (`focusRingInner` 2 dp +
  `focusRing` 3 dp, Remote mode only, designsystem-v2 AC-17: the vermilion ring alone has 1.9:1 against gold).
- **Icon controls** (`START_OVER`, `REPLAY`, `FORWARD`, `NEXT`, `SETTINGS`, `SUBTITLES`, `PIP`, `FULLSCREEN`):
  `TelvyIconButton`, as defined by cards-and-rows-restyle (`surface` fill, `onSurfaceVariant` icon, 40 dp circle;
  48 dp on TV; ≥ 48 dp touch bounds on Phone; `focusHighlight`, the D2 ring), same icons and content descriptions
  as today. Start over uses `TelvyIcon.SkipPrevious` (Material Symbols `skip_previous`) with the `player_start_over`
  description ("Play from the beginning" / "Смотреть с начала"); it has no text (decision 12).
- **Text action** (`DETAILS`): `TelvyButton(Secondary)` with the `designsystem-v2` pill shape and `labelLarge`,
  height equal to the standard icon button.
- All controls are vertically centred on the play/pause button.

#### 3.3.2 Controls on Phone (concept mobile watch page)

- Centre of the video: replay, play/pause (large gold circle), forward — `CONTROLS` is this centred cluster; next
  (`NEXT`, when `hasNext`) follows forward.
- Top-end of `OVERLAY_TOP`: settings (`SETTINGS`).
- End of the chapter/time line: subtitles (`SUBTITLES`), PiP (`PIP`) and fullscreen (`FULLSCREEN`) when available.
- Start over and Details: Start over is the icon button at the start of the chapter/time line; Details is never shown
  on Phone (`onOpenDetails` is null there, features-public §3.1).
- On a 360×640 dp window with every optional control present, every control is fully inside the window (AC-6).
- The overlay still opens with focus on play/pause (keyboards/D-pads attached to phones); the D-pad order on Phone
  is not normative.

### 3.4 Seek bar (`SEEK_BAR`, `TimelineBar`)

The seek bar keeps its role and contract: it is focusable, Left/Right on it call `seekBy(∓SeekStep)`, a tap/click
seeks to the fraction, and it exposes `progressBarRangeInfo(played, 0..1)` and the `player_seek_bar` content
description. *Amended by [progressive-seek](progressive-seek.md):* Left/Right seek on release, a hold scrubs, and while a gesture is
active the played range, thumb and `TIME` follow the preview and a `SEEK_DELTA` pill sits above it (§3.7 there).

- **Container**: fixed height `SeekBarHeight = 24 dp` (× 1.25 on TV); the drawn track is vertically centred. Focusing
  the bar changes nothing but the drawing (§1.1 invariant 7).
- **Track**: 4 dp thick, 8 dp while the seek bar is focused (D-pad/keyboard) or a touch/mouse press is on it. The
  change animates in the draw phase only, with `motion.fastMillis` + `motion.standard`, retargeted on focus change
  and snapped when `motion.reduced` (designsystem-v2 M2–M4); tests advance `mainClock`. Track ends are rounded
  (pill). The seek bar does not use `focusHighlight` (no ring, no scale): the growth and the larger thumb are its
  focus indicator, so the overlay's Remote-mode focus is always visible.
- **Layers**, bottom to top: track (`colors.outlineStrong`), buffered range (`colors.onScrim.copy(alpha = 0.4f)`),
  SponsorBlock segment ranges (`colors.segmentMarker`, §3.5), played range (`colors.primary`, gold), chapter
  markers, thumb.
- **Thumb**: a circle at the played fraction, diameter 12 dp (16 dp while focused), `onScrim` (warm white) with a
  `primary` centre dot of 6 dp. Drawn only in the overlay seek bar, not in `SEEK_FLASH` and not for live items.
- **Chapter markers**: for each chapter with `start > 0`, a 2 dp gap in every layer of the track (the layers are drawn as
  separate pieces, so the video shows through), full track thickness. Markers sit
  above segment ranges, so a chapter boundary inside a segment stays visible.
- **Current chapter**: `CHAPTER_TITLE` shows `currentChapter(chapters, position)?.title` as plain text; it is absent
  when there are no chapters or before the first chapter's start.
- **Live**: no thumb, no markers, no chapter title; the time label shows the position only (as today) and the
  `LiveBadge` precedes it.
- `SEEK_FLASH` (overlay hidden, after a seek) uses the same `TimelineBar` without thumb, 4 dp track, plus the time
  label; it sits on the bottom scrim gradient's strong end only (no full panel).

### 3.5 SponsorBlock: segment ranges, Skip, Skipped

- **Segment ranges** on the seek bar: one range per `state.segments` entry, full track thickness, in
  `colors.segmentMarker` (designsystem-v2: green `#4ADE80`, distinct from gold played; designsystem-v2 AC-14).
  One colour for all categories (§7 decision 5).
- **Skip** (`SKIP`, for `segmentPrompt`): `TelvyButton(Secondary)` (pill in v2) with `TelvyIcon.SkipNext` leading
  icon and the existing `player_skip_segment` label; position unchanged (end of the screen, vertically centred,
  inside content padding, in the existing `dpadFocusGroup` column with Up next). Activating it still calls
  `skipSegment()` and counts as user activity.
- **Skipped** (`SKIPPED`): toast — a pill with `telvyElevation(Level3)` (`surfaceActive` + `outline` hairline, no
  shadow on TV), `TelvyIcon.Check` in `primary` followed by the existing `player_skipped` text in `onSurface`;
  top-centre inside content padding; `liveRegion = Polite`. Duration and trigger unchanged (VM-driven `skipped`).
  Not focusable.
- `ResumedMessage` (`RESUMED`) uses the same toast style; its text, timing and live region are unchanged.

### 3.6 Up next (`UP_NEXT`)

A card (`telvyElevation(Level3)`, `shapes.large`, max width `UpNextWidth = 320 dp`) at the existing
position, containing:

1. a 16:9 `TelvyImage` of `upNext.video.thumbnails` (decorative, `contentDescription = null`, image-host allow-list
   as for cards);
2. the label line: `player_up_next_countdown` while `countdown != null`, else `player_up_next`, in `labelLarge`
   `onSurfaceVariant`;
3. while counting, a 3 dp gold countdown bar under the label whose filled fraction is
   `countdown / UpNextCountdown` (draw phase only, no recomposition per frame beyond the VM's countdown updates);
4. the title (branded title via `rememberVideoBranding` as on cards, max 2 lines);
5. the buttons row: Play now (`UP_NEXT_PLAY`, pill primary) and Cancel (pill secondary). Behaviour unchanged.

### 3.7 Menus (`MENU_PANEL` on TV/Desktop, `MENU_SHEET` on Phone)

The menu content, order, labels, live/one-choice hiding and actions are those of features-public §3.7.5 and AC-30/
AC-31 (computed by the existing `menuEntries`). Only the presentation changes.

- **Container (TV/Desktop)**: side panel anchored to the end, full height inside content padding, width
  `MenuWidth = 360 dp`, `telvyElevation(Level3)` (`surfaceActive` + `outline` hairline, no shadow on TV),
  `shapes.large`, no scrim over the video. **Container (Phone)**: bottom sheet, full width, max 60 % of the window
  height, `telvyElevation(Level3)`, top corners `shapes.large`, a non-interactive 32×4 dp handle in `outlineStrong`.
  Both keep `dpadFocusTrap(Up, Down, Left, Right)` and `verticalScroll` (with `focusBleed(vertical = true)`).
- **Header**: in `Main`, the title `player_settings` (`titleLarge`). In a submenu, a back row (`MENU_BACK`):
  `TelvyIcon.ArrowBack` + the submenu title; activating it calls `openMenu(PlayerMenu.Main)` (same as Back). The
  header row is focusable but is **not** the initial focus.
- **Rows** (`PlayerTags.menuEntry(index)`, index over entries only, header excluded), one internal `MenuRow` per
  entry, min height 48 dp (TV: × 1.25), full width, `shapes.medium`, transparent fill on `surfaceActive`, text in
  `labelLarge`:
  - Main rows: leading icon (Quality → `TelvyIcon.Quality`, Codec → `Settings`, Audio → `AudioTrack`, Speed →
    `Speed`, Subtitles → `Subtitles`), the menu title (`onSurface`), the current value at the end in
    `onSurfaceVariant` (not `onSurfaceMuted`: disallowed on `surfaceActive`), from the existing `currentValue`, then
    `TelvyIcon.ChevronRight`. `MenuEntry.label` is split into title and value (internal change:
    `MenuEntry(label, value, selected, onSelect)`). The row's merged content description stays the existing
    `player_menu_row` ("Speed: 1×"), so screen readers read one phrase.
  - Submenu rows: the entry label; the selected entry shows `TelvyIcon.Check` at the end in `primary` and its label
    in `primary`; other rows reserve the ✓ space (labels do not shift).
  - States follow the designsystem-v2 §3.7 matrix and its rule "selection is never shown with the ring and focus is
    never shown with the `primary` fill": a selected row is marked by ✓ + `primary` text, never a fill; focus is
    `focusHighlight(shapes.medium)` (double ring, scale capped by `FocusMaxScaleGrowth`); hover/press use
    `TelvyIndication`. Semantics: `Role.RadioButton` and `selected = true/false` on submenu rows; `Role.Button` on
    Main rows; the ✓ icon is decorative (selection is announced through `selected`).
- `initialFocus` stays on the selected entry (index 0 in `Main` and when nothing is selected), as today.

### 3.8 Key hints (TV, §7 decision 6)

`KeyHintsBar` (internal to player-ui, §7 decision 4): a single non-focusable row under the seek bar on TV only
(`DeviceType.Tv`), shown with the overlay. Each hint is a key cap (pill, `outlineStrong` hairline, `labelSmall`,
`onScrim`) and a text (`labelMedium`, `onScrim`):

| Focus | Hints |
|---|---|
| a control | `OK` Select · `◀ ▶` Move · `BACK` Hide controls |
| the seek bar | `◀ ▶` Seek, hold to speed up (`player_hint_seek_hold`, [progressive-seek](progressive-seek.md)) · `BACK` Hide controls |
| a menu is open | hidden |

The bar has `clearAndSetSemantics {}` except one merged `contentDescription` per hint (screen readers read it once),
and never takes focus.

### 3.9 Cue placement (extends features-public §3.7.5)

Cue text, size, line limit and live region are unchanged; the cue background is `colors.scrim` (designsystem-v2:
`#141210` at 80 %, replacing black at 60 %) with `shapes.small` corners, text in `onScrim`. Placement replaces the
constant `CueLiftedPadding`:

- the cue's bottom is `spacing.s` above the top of the bottom panel's highest element: the controls row on
  TV/Desktop, the chapter/time line on Phone (the Phone centred controls sit mid-screen and must not intersect the
  cue either), or the bottom sheet top while a Phone menu is open; with nothing visible it uses `CuePadding` as
  today;
- horizontally the cue is centred in the area left of an open side panel (TV/Desktop menu) and its max width
  excludes the Skip/Up next column when either is shown;
- the heights come from `onSizeChanged`/`onPlaced` of those elements (layout-phase reads, no extra recomposition loop).

### 3.9.1 Performance (tv-performance F3, F4)

- **Progress.** Playback progress is not part of `PlayerUiState`; it is `PlayerViewModel.progress`
  (`StateFlow<PlaybackProgress>`, the controller's 250 ms ticks). The screen passes it down as a `State` that is
  frozen while the overlay is hidden. Only three leaves read it: `TimelineBar` in its draw
  phase (its `progressBarRangeInfo` from a value rounded to whole percent), `TIME` (recomposes when the formatted text
  changes, at most once per second) and `CHAPTER_TITLE` (when the chapter changes). Event handlers (tap-to-seek) read
  it without observing it.
- **Overlay kept composed.** The overlay is composed with the screen and stays composed while hidden. Hidden, its
  host neither measures nor places it (so nothing is drawn and no node is eligible for focus search), clears its
  semantics (`OVERLAY`, `PLAY_PAUSE` and the rest do not exist for tests or accessibility services) and its cue
  obstacles stop counting (§3.9). Showing it relayouts the host only: the overlay receives the UI state with
  `overlayVisible` normalised, so a show or hide recomposes nothing inside it. Focus and Back are unchanged:
  play/pause takes focus after the show frame (features-public §3.7.4, #69/#70); the root's key handler sees every
  key first in every state. A hide leaves focus where it was (the root takes it only when nothing in the player is
  focused): moving focus out of the unplaced overlay would only run an invisible focus-ring animation, i.e. frames
  drawn over the video. `SEEK_FLASH` is kept composed the same way, with its own progress that updates only while it
  is shown.

### 3.10 Test tags

Every existing `PlayerTags` constant keeps its value and role (§1.1 invariant 4). New tags:

```kotlin
const val CHAPTER_TITLE = "player_chapter_title"
const val MENU_BACK = "player_menu_back"
const val KEY_HINTS = "player_key_hints"
```

`ControlButton` is removed; each control keeps its tag on the `TelvyIconButton`/`TelvyButton` node that receives
focus and click semantics.

Test hooks on non-interactive parts (added in the implementation PR, internal like every `PlayerTags` constant; they
carry no behaviour and exist so the ACs can locate the parts):

```kotlin
const val TIME_LINE = "player_time_line"                 // the chapter/time line (AC-8, AC-12)
const val SKIP_ICON = "player_skip_icon"                 // SkipNext icon of SKIP (AC-15)
const val MENU_CHECK = "player_menu_check"               // ✓ of the selected submenu row (AC-13)
const val UP_NEXT_THUMBNAIL = "player_up_next_thumbnail" // Up next 16:9 thumbnail (AC-16)
const val UP_NEXT_COUNTDOWN = "player_up_next_countdown" // Up next countdown bar (AC-16)
```

### 3.11 Strings (`:core:resources`, en + ru)

| Key | en | ru |
|---|---|---|
| `player_key_ok` | OK | OK |
| `player_key_back` | BACK | НАЗАД |
| `player_hint_select` | Select | Выбрать |
| `player_hint_move` | Move | Перейти |
| `player_hint_seek` | Seek %1$d s | Перемотка на %1$d с |
| `player_hint_hide` | Hide controls | Скрыть панель |

Existing strings are reused for everything else (`player_*`, `segment_*`, `video_live_badge`).

## 4. Acceptance criteria

All UI tests run on Desktop (`desktopTest`, `runComposeUiTest`) with `FakeEngine`/`FakePlayerController` as in the
existing `PlayerScreenTest`, per device type via `LocalAdaptiveInfo`, unless stated otherwise. Pixel assertions
compare `captureToImage()` regions of tagged nodes and use a test `VideoSurfaceRenderer` that fills the surface with
one opaque colour.

### 4.1 Preserved behaviour

- **AC-1** The existing tests `ac32*`, `ac33PhoneTouch`, `ac34Cues`, `ac49SidePanelMenuOnTv`, `ac38*`, `ac41*`,
  `thirdPartyAc27*` and `libraryAc31*` in `PlayerScreenTest`, and all of `PlayerViewModelTest`, `PlayerLabelsTest`,
  `PlayerHistoryTest`, `PlayerPlaylistContextTest` (and `PlayerRemoteTest` if merged first) pass **with their bodies
  unchanged**: `git diff main -- feature/player-ui/src/*Test` shows only added tests and additive test-support
  changes (for example a new fake renderer).
- **AC-2** Every `PlayerTags` constant present on `main` before this task exists with the same value, and on TV
  with `resumedFrom`, `hasNext`, `onOpenDetails`, PiP and fullscreen set, each of `PLAY_PAUSE`, `START_OVER`,
  `REPLAY`, `FORWARD`, `NEXT`, `DETAILS`, `SETTINGS`, `SUBTITLES`, `PIP`, `FULLSCREEN`, `SEEK_BAR` is a single
  focusable node with an `OnClick` action (`SEEK_BAR`: focusable with `progressBarRangeInfo`), and `TIME`, `LIVE`,
  `CHAPTER_TITLE`, `KEY_HINTS` have no focusable node in their subtree.
- **AC-3** (TV and Desktop) Focus order: with every optional control present, the overlay opens with
  `PLAY_PAUSE` focused; pressing Right moves focus through `START_OVER`, `REPLAY`, `FORWARD`, `NEXT`, `DETAILS`
  (TV), `SETTINGS`, `SUBTITLES`, `PIP`, `FULLSCREEN` in this order, and Down from each of them focuses `SEEK_BAR`.
  No seek command is sent.
- **AC-4** Menus: with any menu open (Main and each submenu) on TV, 10 × Down, 10 × Up, Left and Right keep focus
  inside `MENU_PANEL`; the initially focused node is `menuEntry(selectedIndex)` (`menuEntry(0)` in Main); the menu
  entries, their order and their click actions equal `menuEntries(...)` for the same state (AC-30/AC-31 unchanged).
  Activating `MENU_BACK` in a submenu shows Main; Back still goes submenu → Main → closed.

### 4.2 Overlay look

- **AC-5** Scrim (TV, white test surface, overlay visible, no menu): the pixel at the top edge of the window is
  darker than the pixel just below `OVERLAY_TOP`; the pixel at the bottom edge of the window is darker than the
  pixel just above `OVERLAY`; the pixel at the window centre equals the test surface colour (video not dimmed between
  the panels); the top-edge pixel equals `colors.scrim` composited over white (±2 per channel). The scrim is the two
  panel bands of §3.3 (one `background(Brush)` on `OVERLAY_TOP` and one on `OVERLAY`, no full-window layer; checked
  in review). `:feature:player-ui`
  sources contain no `blur(`, `RenderEffect` or `dropShadow(` call (a `commonTest` source scan).
- **AC-6** Layout: on TV and Desktop `PLAY_PAUSE` is taller than `REPLAY` (large vs standard size), and
  `SETTINGS`…`FULLSCREEN` are right of `DETAILS`/`NEXT`/`FORWARD` with the end of `FULLSCREEN` aligned to the end of
  `OVERLAY`'s content area (±1 dp). On Phone at 360×640 dp with every optional control present, `PLAY_PAUSE` is
  horizontally centred in the window (±1 dp), `REPLAY` is left and `FORWARD` right of it, `SETTINGS` is inside
  `OVERLAY_TOP`, and every control's bounds are inside the window.
- **AC-7** Play/pause style: unfocused (Touch input mode) the centre pixel region of `PLAY_PAUSE` has the theme
  `primary` colour (±2 per channel) and the icon `onPrimary`; on TV (Remote input mode) the focused `PLAY_PAUSE`
  shows `focusRingInner` pixels directly adjacent to its gold fill and `focusRing` pixels outside them, sampled at
  the middle of each side, and none of the ring is clipped by the overlay (designsystem-v2 AC-16/AC-17 geometry).
- **AC-8** LIVE: for a live item, `LIVE` is a `LiveBadge(Modifier.testTag(PlayerTags.LIVE))` (exposes the localized
  "LIVE" text, not focusable, `live` fill) inside the chapter/time line, `TIME` shows the position only, and there is no thumb, no chapter
  marker and no `CHAPTER_TITLE`. For a non-live item `LIVE` does not exist. No `LiveRed` constant remains.

### 4.3 Seek bar

- **AC-9** Growth without reflow (TV): the drawn track height in the unplayed part of `SEEK_BAR` (rows of
  track-coloured pixels at a fixed x) is 4 dp ±1 px unfocused and 8 dp ±1 px after `SEEK_BAR` gains focus
  (after advancing `mainClock` by `motion.fastMillis` + one frame); the bounds of `SEEK_BAR`, `CONTROLS` and `TIME`
  are identical in both states; with `motion.reduced = true` the 8 dp track appears on the first frame. On Phone a
  touch press on the bar draws 8 dp until release.
- **AC-10** Layers (pure geometry, `commonTest`): `internal fun timelineGeometry(widthPx, position, buffered,
  duration, segments, chapters, isLive)` returns played/buffered fractions, segment ranges and chapter marker x
  positions; tests cover position beyond duration (clamped to 1), a segment crossing the end (clamped), chapters at
  0 (no marker), unsorted and duplicate chapters, a live item (no markers, no thumb) and `duration = 0`.
- **AC-11** Chapters: `sanitizeChapters` drops `start < 0` and `start >= duration`, sorts, deduplicates by `start`,
  caps at 100 and returns empty for a single chapter, a live item or a null duration (unit test). The VM sets
  `state.chapters` from the `VideoDetails` of the resolve (fixture with 3 chapters → 3 entries) without an extra
  `videoDetails` call. In the UI, with chapters at 0 s, 60 s and 120 s and position 75 s, `CHAPTER_TITLE` shows the
  second chapter's title literally (a title `<b>x</b>` is shown as text), and with no chapters it does not exist.

### 4.4 Cues are never covered

- **AC-12** (extends AC-34) For each device type (TV, Desktop, Phone) and each state — overlay visible; overlay
  visible with `segmentPrompt` and `upNext` set; TV key hints visible; menu open (side panel / bottom sheet) — the
  bounds of `CUES` do not intersect the bounds of `CONTROLS`, `SEEK_BAR`, the chapter/time line, `KEY_HINTS`,
  `SKIP`, `UP_NEXT`, `MENU_PANEL` or `MENU_SHEET`. The cue keeps its literal text, max 3 lines and polite live
  region. Placement follows §3.9: the lift is derived from the measured bottom panel/sheet height, not a constant (the constant
  `CueLiftedPadding` is removed).

### 4.5 Menus

- **AC-13** Rows (TV, Speed menu at 1.25×): `menuEntry(i)` for 1.25× has `selected = true`, `Role.RadioButton`, and
  contains the ✓ icon; every other speed row has `selected = false` and no ✓; all rows have the same text start x.
  Main menu rows show the title and the current value as separate text nodes (for example "Speed" and "1.25×"), and
  `Role.Button`. Focus on a selected row and a selected unfocused row produce different captures (selected ≠
  focused).
- **AC-14** Containers: TV and Desktop open `MENU_PANEL` (width 360 dp, flush to the end of the content
  area); Phone opens `MENU_SHEET` with height ≤ 60 % of the window and scrolls when the Subtitles list is longer
  (fixture with 20 subtitle tracks: the last entry is reachable by scrolling and by Down presses). A tap outside the
  sheet still closes the menu (AC-33).

### 4.6 SponsorBlock and Up next

- **AC-15** Skip and Skipped: with a `Prompt` segment, `SKIP` shows the localized `player_skip_segment` text and the
  SkipNext icon, and activating it calls `skipSegment()` (seek to the segment end, as AC-37). With `skipped` set,
  `SKIPPED` shows the localized "Skipped: <category>" text, has `liveRegion = Polite` and no focusable node. With
  SponsorBlock segments `[10 s, 20 s]` on a 100 s item and position 0, the pixel at 15 % of the bar equals
  `colors.segmentMarker` (±2 per channel), and with position 50 s the pixel at 15 % equals `colors.primary`
  (played drawn above the segment).
- **AC-16** Up next: with `upNext(countdown = 3 s)` the card shows the countdown label, the title, a thumbnail
  node and a countdown bar whose filled width is 60 % ±2 % of its track; with `countdown = null` the label is
  `player_up_next` and there is no countdown bar. `UP_NEXT_PLAY` and Cancel keep their actions (AC-36).

### 4.7 Key hints (TV)

- **AC-17** On TV with the overlay visible and focus on `PLAY_PAUSE`, `KEY_HINTS` shows OK/◀▶/BACK hints with the
  localized texts; after Down (focus on `SEEK_BAR`) it shows the seek hint ("Seek 10 s"; "Seek, hold to speed up" after [progressive-seek](progressive-seek.md) AC-13) and BACK; with a menu open
  it does not exist; on Desktop and Phone it never exists. `KEY_HINTS` contains no focusable node and never holds
  focus after any sequence of arrow presses. ru strings are used under a ru locale.

### 4.8 Cross-cutting

- **AC-18** Token-only colours: `prePr` is clean under the designsystem-v2 `HardcodedColor` rule for
  `:feature:player-ui`, and its main sources use `Color.White` nowhere and `Color.Black` only for the player root
  and `ErrorOverlay` backgrounds (letterbox, as designsystem-v2 §3.1 allows); overlay text and icons use `onScrim`
  (a `commonTest` source scan for `Color.White`).
- **AC-19** No infinite animations: `prePr` is clean under the designsystem-v2 `InfiniteAnimation` rule, and with
  the overlay visible and paused on TV, `mainClock.advanceTimeBy(1000)` followed by `waitForIdle()` produces no
  recomposition of `OVERLAY` (a recomposition counter in the test).
- **AC-20** Strings: every new key in §3.11 exists in en and ru (`:core:resources` resource test, as existing
  string tests).
- **AC-21** `./gradlew prePr` passes (detekt, tests, Android release R8 builds, Desktop `verifyRuntimeModules`).

### 4.9 Manual checks (PR description)

Chromecast GTV or Fire TV, one phone, macOS Desktop: focus on the gold Play button is clearly visible from 3 m; the
seek bar growth is visible; a video with chapters and SponsorBlock segments shows both kinds of markers; Skip,
Skipped and Up next on a real video; menus on all three; cues readable and uncovered with the overlay and a menu
open; ru locale; no dropped frames when the overlay opens on a low-end TV (subjective).

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes (negative) | No new network code. The Up next thumbnail uses the existing `TelvyImage`/Coil client with the fail-closed image-host allow-list (features-public AC-4/AC-5). |
| 3.2 Tokens | No | No access to auth or `SecureStorage`. |
| 3.3 Auth-header isolation | No | No HTTP clients are touched. |
| 3.4 Backups | No | Nothing is stored. No new settings keys. |
| 3.5 Android components | No | No manifest, intent, permission or component changes. |
| 3.6 Updates | No | — |
| 3.7 Remote JS / content | Yes | Chapter titles (from YouTube), cue text, video titles and SponsorBlock category labels are rendered as plain `TelvyText`, never parsed as markup (AC-11, AC-12). No WebView. |
| 3.8 Logs | Yes | No new log statements. `PlayerUiState.toString()` keeps the features-public AC-40 guarantee (no stream URLs/`sig`/`pot`/headers); the new `chapters` field holds only start times and titles. |
| 3.9 Privacy | Yes (negative) | No new data source or third-party call: chapters come from the already loaded `VideoDetails`, segments from the existing `SegmentSkipSource`. |
| 3.10 Supply chain | No | No new artifacts. Icons are in-repo Material Symbols path data (Apache-2.0, already in `NOTICE`); fonts come from `designsystem-v2`. |
| 3.11 R8 / debuggable | Yes | Release R8 builds run in `prePr` (AC-21). No reflection or new serialized types. |
| 3.12 DIAL / cast | No | Remote-control flows are not changed. |

## 6. Dependencies

### 6.1 Upstream (must be merged before the implementation PR)

| Spec / PR | Used API |
|---|---|
| `designsystem-v2` (spec PR #55, open; impl PR-D1 and PR-D2) | `TelvyColors`: `primary`/`onPrimary`, `onSurface`, `onSurfaceVariant`, `surfaceActive`, `outline`, `outlineStrong`, `scrim`, `onScrim`, `segmentMarker`, `focusRing`/`focusRingInner`, `live`/`onLive` (via `LiveBadge`); `TelvyShapes.pill`/`small`/`medium`/`large`; `TelvyTypography` `headlineMedium`, `titleLarge`, `labelLarge`, `labelMedium`, `labelSmall`, `TextStyle.tabularNumbers()`; `telvyElevation(Level3)`; `TelvyMotion` (`fastMillis`, `standard`, `reduced`, rules M1–M4); `focusHighlight` v2 (double ring, Remote only), `FocusBleed`, `FocusMaxScaleGrowth`, `focusBleed()`; the §3.7 state matrix; detekt `HardcodedColor` and `InfiniteAnimation`. PR-D1 already moves `LiveRed` → `live`/`onLive` and `SegmentColor` → `segmentMarker`; this task replaces those call sites with `LiveBadge` and the new `TimelineBar`. |
| `cards-and-rows-restyle` (spec PR #57, open) | `TelvyIconButton(icon, contentDescription, onClick, modifier, enabled)` (round, 40/48 dp, no style or size variants); `LiveBadge(modifier)` (static dot, not focusable, `live`/`onLive`, `labelSmall`); `TelvyIcon.ChevronRight`. `QualityBadge` is not used (§7 decision 11). |
| features-public PR-C, library PR-L2, third-party | merged; contracts in §1 are unchanged. |
| remote-control PR-R2 (#54, open) | Touches `PlayerScreen.kt`/`PlayerViewModel.kt` (lifecycle effect, remote queue). No overlay conflict; whichever lands second rebases. `PlayerRemoteTest` joins AC-1's unchanged set if merged first. |

### 6.2 Changes to other modules (additive)

- `:core:ui`: `TelvyIcon.Check`, `ArrowBack` (Material Symbols `check`, `arrow_back`).
- `:core:resources`: §3.11 strings.
- `docs/specs/features-public.md` §3.7.2 (`chapters` field) and §3.7.5 (overlay description: gradient scrims, large
  Play, seek-bar chapters, menu rows with ✓, Phone control placement) are updated in the implementation PR with a
  link to this spec.

### 6.3 Implementation PR

One PR, `player-overlay-restyle: overlay, seek bar, menus (AC-1…AC-21)`, after both upstream specs **and their
implementation PRs** are merged.

## 7. Resolved decisions

The user accepted every proposal below (2026-12-01).

1. **`designsystem-v2` is not merged yet.** This spec uses the names of its spec PR #55 (§6.1). *Decision*: if review
   of #55 renames a role or changes a value, the implementation follows the merged spec and amends this spec only
   by renames; if a role the player needs is missing, it is requested in `designsystem-v2`, never defined as a
   player-ui private colour. Assumption to confirm: `colors.scrim` at 80 % (not a separate "strong"/"soft" pair) is
   the gradient's end colour; the 60 % cue background becomes `colors.scrim` (80 %) as well.
2. **Large gold Play: a `TelvyIconButton` variant or a player-internal button?** `TelvyIconButton` in #57 has no
   style or size parameters. *Decision*: an `internal PlayPauseButton` in `:feature:player-ui`, built from the same
   tokens and modifiers (`primary` fill, `CircleShape`, `focusHighlight`, `TelvyIndication`), 64 dp (80 dp on TV).
   It is the only large primary icon button in the app; if `tv-home-hero` needs one too, it moves to `:core:ui` as a
   `style`/`size` extension of `TelvyIconButton` there.
3. **Play button shape: pill or circle?** The concept TV screen shows a circle; the review allows pill or circle.
   *Decision*: **circle** for the icon-only play/pause (a pill needs a text label, which would change the content
   and widen the row); pill is used for the text action Details (Start over became an icon, decision 12).
4. **Shared side panel / bottom sheet / toast / key hints.** The review lists `TelvySidePanel`,
   `TelvyBottomSheet`, `TelvyToast` and `KeyHintsBar` as new shared components; designsystem-v2 (#55) does not
   include them, and neither does cards-and-rows-restyle (#57). *Decision*: implement them `internal` in `:feature:player-ui` for this task (only the player uses
   them today) and promote them to `:core:designsystem` in the P2 "other screens" task when a second user appears.
5. **Per-category segment colours?** designsystem-v2 (#55, question 3) gives one `segmentMarker` (green) and leaves
   per-category colours to this task. *Decision*: **one colour** for all categories. On a 4–8 dp track next to gold
   and the warm track, SponsorBlock's eight category colours (several yellows/blues) are hard to tell apart and some
   merge with gold; the Skip button already names the category.
6. **Key hints: keep or drop?** They are optional in the review. *Decision*: **keep** them on TV, always shown with
   the overlay and context-sensitive (§3.8), because they cost one non-focusable row and help first-time TV users;
   no setting.
7. **Seek bar above or below the controls?** The concept TV screen puts the seek bar **above** the controls.
   *Decision*: keep it **below** (today's order), because features-public §3.7.4 and AC-32 fix "Down from the controls
   row focuses the seek bar", and moving it would change the key table.
8. **Phone layout change.** The concept's mobile watch page centres −10/Play/+10 over the video, which moves
   controls on Phone. *Decision*: adopt it (§3.3.2): today's single row does not fit 360 dp with all controls, and
   the D-pad focus invariants (§1.1) are normative only for TV and Desktop, where the order is unchanged.
9. **Chapter interaction.** The concept shows "current chapter" and markers; it does not specify chapter jumps.
   *Decision*: markers and the current chapter title only; chapter jumps (for example Up/Down on the seek bar)
   would change the key table and stay out of scope.
10. **Thumb on TV.** A thumb is a pointer affordance. *Decision*: draw it on all device types in the overlay seek bar
    (it marks the position clearly from 3 m and grows on focus), but not in the hidden-overlay `SEEK_FLASH`.
11. **`QualityBadge` in the Quality menu?** cards-and-rows-restyle (#57 question 5) expects this task to use it there.
    *Decision*: **not in this task.** The quality labels already carry fps and HDR ("2160p60 HDR", features-public
    AC-31, asserted by existing tests by text), so a badge would repeat them; Quality rows keep plain labels with ✓.
    A later task can add badges once a row needs data that is not in the label.
12. **Start over: text or icon?** (follow-up to library #73, user request.) The text pill "Start over" next to the
    round icon controls looked out of place and was wider than the other controls. *Decision*: a round
    `TelvyIconButton` with `TelvyIcon.SkipPrevious` ("rewind to the start", the mirror of next) and the localized
    `player_start_over` content description; same tag, position, focus order and action (`startOver()`, seek to 0)
    on TV, Desktop and Phone.
