# Spec: navigation-restyle

Redesign task `navigation-restyle` (P1) from the "Ember Sunset" design-concept review (§4, "P1 — navigation-restyle";
the review is the user's design input, it is not checked in). It restyles the top-level navigation chrome of
`:app:shared` (`TopLevelNavigation`, app-shells [spec](app-shells.md) §3.2) on top of the v2 tokens and focus states
from [`designsystem-v2`](designsystem-v2.md), next to [`cards-and-rows-restyle`](cards-and-rows-restyle.md) (§6). This
task adds the navigation icons it needs to `TelvyIcon` (§3.6).
Status: **accepted** (the user accepted all proposals; decisions in §7). The implementation PR must reference the
`AC-n` IDs below in test names or KDoc and in its description.

## 1. Goal

Today `TopLevelNavigation` is text-only, and the selected item is a `primary` fill, which looks the same as a focus
state. The user cannot tell "where focus is" from "which screen is open". This task:

- adds an **icon** to each of the four destinations (Home, Search, Library, Settings) in every layout;
- separates the states:
  - **selected** = a 3 dp gold indicator, gold label and gold (filled) icon, no fill;
  - **focused** (Remote input only) = the `designsystem-v2` focus treatment (ring) plus a container fill;
  - **focused + selected** = both, and stays distinguishable from either alone;
- restyles the **phone bottom bar** as an opaque 56 dp bar (icon over label, no blur, no shadow);
- turns the **TV side menu into a collapsed drawer**: a 72 dp icon column that expands to the labelled 240 dp menu
  while it holds focus. The expansion is an **overlay over the content, never a reflow**: the content keeps its
  position and size, so focus geometry, `focusSelectedOnStart`, the Up/Down trap and the existing app-shells
  navigation tests keep working;
- restyles the **Desktop/tablet rail and side menu** (icon over label in the rail, icon + label in the side menu,
  persistent, not collapsible);
- makes horizontal entry into the vertical navigation deterministic: **Left from the content lands on the selected
  item**, and **Right from the navigation returns to the content** (needed because the expanded drawer covers part
  of the content, so geometric focus search alone would be wrong).

## 2. Out of scope

- Tokens (colors, typography, shapes, motion, focus ring geometry, reduced-motion flag) — `designsystem-v2`. This
  spec only consumes them (§3.1); it defines no colors, sizes of rings or durations of its own.
- `TelvyIconButton` and the icons added by `cards-and-rows-restyle` (its §3.6). This task adds only the six
  navigation icons of §3.6.
- New destinations or a different destination order (Shorts, Live, Subscriptions etc. from the concept);
  `TopLevelDestination` (app-shells AC-1) is unchanged.
- A top horizontal TV rail (the concept's alternative to the drawer), a search field or avatar/"Create"/bell in the
  chrome, a key-hints bar. *Update:* an account entry (avatar + name) at the top of the TV drawer and the Desktop
  rail/side menu is added by `account-switcher` ([spec](account-switcher.md) §3.2); none on the phone or in the bottom bar.
- Backdrop blur, glow shadows and translucency over video (design review §2.9): not used anywhere in the chrome.
- Collapsing the Desktop side menu (72/240 toggle from the concept) — §7 decision 3.
- Navigation on non-top-level destinations (detail routes, player): the chrome is still hidden there
  (features-public §3.1); this task does not change when the chrome is shown.
- Back behaviour, `FallbackFocus`, `EscapeToBack`, voice/search key handling (app-shells, voice-search): unchanged.
- Changing `AdaptiveInfo.of` layout rules (designsystem §3.1 table): TV = SideMenu, phone compact = BottomBar etc.
- A light theme.

## 3. Public interfaces

No new public API. `TopLevelNavigation` stays `internal` to `:app:shared`; it is listed for review. Names are
normative for semantics; minor shape changes are allowed if this spec is updated in the same PR.

### 3.1 Consumed APIs

Exact names from the merged [designsystem-v2](designsystem-v2.md) spec. This task defines no tokens. Icons are
added by this task (§3.6) to the existing `TelvyIcon` in `:core:ui` (already a dependency of `:app:shared`).

| Need | API | Owner |
|---|---|---|
| Selected accent (indicator, label, icon) | `colors.primary` (gold `#FBBF24`; 8.2–11.2:1 on all surfaces as text/indicator) | designsystem-v2 §3.2.3 |
| Unselected label and icon | `colors.onSurfaceVariant` | designsystem-v2 §3.2.3 |
| Focused label and icon (not selected) | `colors.onSurface` | designsystem-v2 §3.2.3 |
| Navigation surface (bar, rail, menu, drawer panel) | `colors.surfaceLow` ("recessed: navigation rail") | designsystem-v2 §3.2.3 |
| Focused-item fill | `colors.surfaceActive` | designsystem-v2 §3.2.3 |
| Bar top edge / drawer end edge | `colors.outline`, width `strokes.hairline` (1 dp) | designsystem-v2 §3.2.3, §3.5 |
| Selected indicator thickness | `strokes.indicator` (3 dp) | designsystem-v2 §3.5 |
| Focus ring: dark inner contour 2 dp + vermilion ring 3 dp, drawn outside the bounds, Remote only, retargeted animation, reduced-motion aware | `Modifier.focusHighlight(shape, focusedScale = 1f)` | designsystem-v2 §3.7 |
| Hover (Mouse) and pressed (touch, mouse, D-pad Center/Enter held) overlays | `TelvyIndication` reading `states.hoveredAlpha` / `states.pressedAlpha` | designsystem-v2 §3.6, §3.7 |
| Drawer reveal timing; snap when reduced | `motion.mediumMillis`, `motion.decelerate` (expand) / `motion.accelerate` (collapse), `motion.reduced`; rules M2–M4 | designsystem-v2 §3.6 |
| Label styles | `typography.labelLarge` (side menu, drawer), `typography.labelMedium` (bottom bar, rail) | designsystem-v2 §3.4 |
| Icons | `TelvyIcon.Search`, `TelvyIcon.Settings` (existing) plus the six entries of §3.6 | this task (§3.6) |

The designsystem-v2 state rule "selection is never shown with the ring and focus is never shown with the `primary`
fill" (§3.7) applies here: navigation selection is the indicator + gold content, focus is the ring + fill.

### 3.2 `TopLevelNavigation` (`:app:shared`, `internal`)

```kotlin
/**
 * One focusable item per destination (icon + label) as a bottom bar, rail, side menu or — when [collapsible] —
 * a collapsed TV drawer that expands over the content while it holds focus.
 */
@Composable
internal fun TopLevelNavigation(
    layout: NavigationLayout,
    selected: TopLevelDestination?,
    onSelect: (TopLevelDestination) -> Unit,
    modifier: Modifier = Modifier,
    focusSelectedOnStart: (() -> Boolean)? = null,   // unchanged (app-shells §3.2)
    collapsible: Boolean = false,                    // new; TelvyApp passes deviceType == DeviceType.Tv
    contentFocusRequester: FocusRequester? = null,   // new; target of Right from a vertical layout (§3.4)
)

internal fun navigationTestTag(layout: NavigationLayout): String          // unchanged: "top-level-navigation-<layout>"
internal fun navigationItemTestTag(destination: TopLevelDestination): String // unchanged: "nav-item-<destination>"
internal fun navigationIndicatorTestTag(destination: TopLevelDestination): String // new: "nav-indicator-<destination>"
internal const val NavigationDrawerPanelTestTag: String                  // new: "top-level-navigation-drawer-panel"
internal val TopLevelDestination.icon: TelvyIcon         // new: Home, Search, Library, Settings (outlined)
internal val TopLevelDestination.selectedIcon: TelvyIcon // new: HomeFilled, SearchFilled, LibraryFilled, SettingsFilled
internal val NavigationIconKey: SemanticsPropertyKey<TelvyIcon> // new (impl PR): the icon an item draws, for tests
```

`NavigationIconKey` was added by the implementation PR: the icon node carries the drawn `TelvyIcon` in semantics
(merged into the item, no `contentDescription`), so AC-2/AC-23 can check which icon each item draws without pixel
comparisons of glyphs.

`collapsible` is only honoured for `NavigationLayout.SideMenu`; other layouts ignore it.

`account-switcher` ([spec](account-switcher.md) §3.2) adds `account: AccountEntryState? = null`,
`onAccountClick: () -> Unit = {}` (cycle to the next account), `onAccountMenu: () -> Unit = {}` (picker, via
`itemMenu`) and `NavigationAccountTestTag` ("nav-account"): a `Role.Button` item outside the destinations'
`selectableGroup`, first in the rail/side menu/drawer (ignored by the bottom bar), never selected, inside the Up/Down
trap. Directional
entries still land on the selected destination. With `account = null` the layout is unchanged.

### 3.3 Item anatomy and states

Each item keeps today's semantics: `selectable(selected, role = Role.Tab)` inside a `selectableGroup()`, test tag
`nav-item-<destination>`. The **label text stays in the item's semantics in every state**, including the collapsed
drawer where it is not drawn, so `assertTextEquals` / TalkBack read the localized label; the icon is decorative
(`contentDescription = null`).

| Layout | Container (layout size) | Item content | Selected indicator |
|---|---|---|---|
| BottomBar (phone compact) | full width × **56 dp** (above the system bar inset already applied by `safeDrawingPadding`), `surfaceLow`, 1 dp `outline` top edge, no blur, no shadow, opaque | icon 24 dp over `labelMedium` label (1 line, ellipsis); items share the width equally; touch target ≥ 48 × 48 dp | 3 dp bar on the item's **top** edge, as wide as the icon plate |
| NavigationRail (desktop/tablet medium) | **96 dp** wide (unchanged), `surfaceLow` | icon 24 dp over `labelMedium` label (1 line, ellipsis) | 3 dp bar on the item's **start** edge |
| SideMenu, not collapsible (desktop expanded) | **240 dp** wide (unchanged), `surfaceLow` | icon 24 dp + `labelLarge` label in a row (1 line, ellipsis) | 3 dp bar on the item's start edge |
| SideMenu, collapsible (TV) | **72 dp** reserved in the layout; panel 72 dp collapsed / 240 dp expanded (§3.4) | collapsed: icon only (TV icon size 32 dp); expanded: icon + `labelLarge` label | 3 dp bar on the item's start edge, in both states |

States (all layouts):

| State | Indicator | Icon | Label | Fill | Ring |
|---|---|---|---|---|---|
| default | — | outlined, `onSurfaceVariant` | `onSurfaceVariant` | — | — |
| selected | `primary` | filled, `primary` | `primary` | — | — |
| focused (Remote) | — | outlined, `onSurface` | `onSurface` | `surfaceActive` | v2 focus ring |
| focused + selected (Remote) | `primary` | filled, `primary` | `primary` | `surfaceActive` | v2 focus ring |
| hovered (Mouse) | as above | as above | as above | v2 hover overlay | — |
| pressed | as above | as above | as above | v2 pressed overlay | — |

- The selected state never uses a `primary` fill (the concept's "gold fill on focus" is not used, §7 decision 7).
- Focus treatment is visible only for `InputMode.Remote` (designsystem rule); with Touch/Mouse a focused item looks
  like its unfocused state.
- Navigation items do **not** scale on focus (`focusedScale = 1f`): scaled items would overlap their neighbours and
  the drawer edge. The v2 ring then extends 5 dp (`focusGap` + `focusRing`) outside the item, so items are spaced by
  at least `spacing.s` (8 dp) and inset by at least `spacing.s` from the container edges; the navigation containers
  do not clip their children.
  Exception (impl PR): the bottom bar insets its items by `spacing.s` horizontally but only 4 dp vertically, because
  56 dp − 2 × 8 dp would leave items below the 48 dp touch target of AC-3; the ring of a keyboard-focused bar item
  may extend 1 dp beyond the bar (not clipped).
- Visual changes are draw-phase only (indicator, colors, fill, ring); the item's layout size does not depend on its
  focus or selection state.

### 3.4 Focus behaviour

Unchanged from app-shells §3.2 / AC-7:

- items form a `dpadFocusGroup`; vertical layouts trap Up/Down, the bottom bar traps Left/Right;
- with `focusSelectedOnStart` (TV, Desktop) the selected item takes initial focus unless the destination already
  focused its own initial element;
- Enter / D-pad Center / click / tap selects (`onSelect`).

New:

- **Entering the navigation from outside in a D-pad/arrow direction focuses the selected item** (not the last
  focused item and not the geometrically nearest one). Implemented with `focusProperties { onEnter }` redirecting
  only directional entries (`Left/Right/Up/Down`) to the selected item's `FocusRequester`; `requestFocus()` on a
  specific item and pointer clicks still focus that item. With no selected destination, the default entry applies.
- **Right from a vertical navigation (rail, side menu, drawer) moves focus into the content** via
  `focusProperties { right = contentFocusRequester }`. `TelvyApp` attaches that requester to the NavHost container,
  which becomes a `dpadFocusGroup()` (restore on), so focus returns to the element that had it before Left, or the
  destination's default entry if none. If the content has nothing focusable, focus stays on the item.
  The restore applies to horizontal entries only (impl PR): a destination's own `requestFocus()` (initial focus,
  `FocusMemory` after Back) enters the group with `Enter` and is never redirected to the element focused before
  Left (AC-22), and the bottom bar's Up stays geometric (AC-21).
- The bottom bar keeps geometric Up into the content (no overlay there).

**TV drawer (`collapsible = true`, SideMenu):**

- The navigation node's **layout width is always 72 dp**; the content (`AdaptiveScaffold`'s `Box(weight(1f))`) is
  measured and placed exactly as with a 72 dp menu in both states.
- A panel inside the node is laid out at the panel width — **72 dp collapsed, 240 dp expanded** — using unbounded
  `wrapContentWidth(Alignment.Start)` + `requiredWidth`, with `zIndex(1f)` on the navigation node (it is a direct
  `Row` child of `AdaptiveScaffold`) so the expanded panel is drawn **above** the content. The panel is opaque
  `surfaceLow` with a hairline `outline` end edge, no shadow (TV elevation is tonal only) and no scrim over the
  content (§7 decision 8).
- **Expanded ⇔ the navigation group has focus** (`onFocusChanged { hasFocus }`), regardless of input mode. It
  expands when focus enters (start focus, Left from content, `requestFocus`) and collapses when focus leaves.
  Pointer hover does not expand it (TV has no pointer; Desktop does not use the drawer).
- **Layout switches once per transition, the reveal is draw-phase only** (designsystem-v2 M2–M4): the panel's layout
  width flips between 72 and 240 dp in the frame the focus state changes (one relayout of the overlay node, never
  per frame, never of the content). The visible reveal — the drawn width of the panel background (clip) and the
  label alpha — is an `Animatable` in the draw phase over `motion.mediumMillis`, retargeted from its current value on
  every focus change (fast in/out never queues animations) and snapped when `motion.reduced`. On collapse the layout
  is 72 dp at once (so content-side focus geometry is never affected by a shrinking panel) and only the background
  may finish shrinking in the draw phase; labels are hidden immediately.
- Collapsed items draw the icon (and the selected indicator) only; labels are drawn only when expanded, but stay in
  semantics (§3.3).
- Focus never leaves the focused item because of the expansion or collapse (same node, same `FocusRequester`).
- The collapsed layout width of 72 dp guarantees that every content element (which starts at x ≥ 72 dp) has the
  navigation items geometrically to its left, so Left reaches the navigation from any element at the content's
  start edge; the `onEnter` redirect then picks the selected item.

### 3.5 Wiring (`TelvyApp`)

`TelvyAppContent` passes `collapsible = deviceType == DeviceType.Tv` and a `contentFocusRequester` attached to the
NavHost `Column` (which also gets `dpadFocusGroup()`; its existing `onFocusChanged` for `ContentFocus` stays).
`AdaptiveScaffold` (`:core:designsystem`) is not changed.

Strings: none added (labels stay `nav_home`, `nav_search`, `nav_library`, `nav_settings`).

### 3.6 New `TelvyIcon` entries (`:core:ui`, public, appended)

```kotlin
public enum class TelvyIcon {
    /* existing … */
    Home, Library, HomeFilled, SearchFilled, LibraryFilled, SettingsFilled,
}
```

| Entry | Material Symbols source (24 px, Apache-2.0, path data like the existing entries) |
|---|---|
| `Home` | `home`, FILL 0 |
| `Library` | `video_library`, FILL 0 |
| `HomeFilled` | `home`, FILL 1 |
| `SearchFilled` | `search`, FILL 1 (same glyph shape as `Search`; kept for a uniform `selectedIcon` mapping) |
| `LibraryFilled` | `video_library`, FILL 1 |
| `SettingsFilled` | `settings`, FILL 1 |

Mapping: `icon` = Home→`Home`, Search→`Search`, Library→`Library`, Settings→`Settings`; `selectedIcon` = the
`*Filled` entry of the same destination. Selected items (selected and focused + selected) draw `selectedIcon`; all
other states draw `icon` (§3.3). The `TelvyIcon` KDoc gains "navigation: navigation-restyle §3.6".
`NOTICE` already attributes Material Symbols; no new attribution.

### 3.7 App root focus (D-pad focus-loss fix, amendment)

Bug: on TV, sometimes the D-pad stopped working on Home while Back still worked. Reproduced on an API 34 TV emulator
with random adb key sequences: Back at the start destination with focus in the drawer or the content.

Root cause: Compose turns a key that no node consumed into a focus move. On Android (and Desktop) an unconsumed
`Back` becomes `moveFocus(Exit)`, which focuses the nearest **focusable** ancestor. At the start destination
`EscapeToBack` does not consume `Back`, so focus moved to `FallbackFocus`'s root `focusTarget` (app-shells §3.2),
which draws nothing. From a focused root a 2D focus search only looks at the root's siblings (there are none), so every
D-pad key found no target; `Back` still reached its handlers, and only D-pad Center (`Enter`) or a navigation
recovered. The same dead state followed every `FallbackFocus` fallback (a destination change that left nothing
focused, e.g. a removed card whose restore failed, an account switch reloading Home): the earlier claim that "the first
D-pad key enters the content" did not hold.

Rules (`FallbackFocus`, `:app:shared`):
- The root `focusTarget` is focusable (`focusProperties { canFocus }`) only while `FallbackFocus` takes focus and
  while it holds focus itself; once a child is focused it is not focusable again. `moveFocus(Exit)` therefore never
  lands on it: an unconsumed `Back` at the start destination is left to the platform, which finishes the activity
  (app-shells §7 decision 5), and focus stays where it was.
- Safety net: while the root itself holds focus, a D-pad/arrow KeyDown requests the content's focus requester (the
  NavHost container, §3.5) with the key's direction (Right/Left restore the last focused content element, Home's
  `onEnter` picks its entry target); if that fails, `moveFocus(Enter)`. The key is consumed when focus moved.
- Not used on Phone (touch first), unchanged.

Audited and not changed: modal layers (`ModalStack` push/remove follow composition), `ItemMenuKeys` (per
`ModalStack` since account-switcher; only the held OK/Enter key), the hidden player overlay (the player root consumes
D-pad while hidden), Home's restore after removal/menu/playback (falls back to the root and so to the safety net).

## 4. Acceptance criteria

UI tests use `runComposeUiTest` in `:app:shared` `desktopTest` (designsystem decision 6). Pixel checks use
`captureToImage()` like designsystem AC-15 and compare regions (indicator strip, item background, label pixels)
rather than whole golden images. Animation is driven with `mainClock` (auto-advance off) where timing matters.

**Regression (must stay green unmodified)**
- AC-1 The existing app-shells tests `TelvyAppLayoutUiTest` (AC-5, AC-6, AC-7 incl.
  `ac7StartFocusDoesNotStealDestinationInitialFocus`), `TelvyAppNavigationUiTest` and features-public focus tests
  pass without changing their assertions. In particular `assertTextEquals(label)` and `Role.Tab` hold for every item
  in every layout, including the collapsed TV drawer.

**Icons and anatomy**
- AC-2 Each item in every layout (BottomBar, NavigationRail, SideMenu, collapsed and expanded drawer) contains the
  icon mapped by `TopLevelDestination.icon`, or `selectedIcon` for the selected item (§3.6); the icon
  node has no `contentDescription`, so each item exposes exactly its localized label to accessibility (English and
  Russian locale).
- AC-3 (Phone 360×640) The bottom bar node is 56 dp ± 0.5 dp high and spans the window width; each item is at
  least 48 dp wide and high; labels are drawn (not only in semantics). With the Russian locale every label fits in
  one line or ends with an ellipsis (no wrap, no clipping of the bar height).
- AC-4 (Phone) The bottom bar is drawn opaque: a capture of the bar region over content of a contrasting color
  contains only bar colors (no content pixels show through, i.e. no translucency or blur). The implementation uses
  no `Modifier.blur` or `RenderEffect` (code review).
- AC-5 (Desktop) At 800 dp the rail is 96 dp wide with icon above label; at 1280 dp the side menu is 240 dp wide with
  icon and label in a row; neither expands, collapses or changes width when an item is focused or hovered.

**States**
- AC-6 In each layout, the selected item shows `nav-indicator-<destination>` (3 dp ± 0.5 dp thick, on the top edge
  for the bottom bar, on the start edge otherwise) and no other item shows an indicator; after selecting another
  destination, the indicator moves with the selection.
- AC-7 (pixel) The selected item's label and icon pixels are `primary`-colored and an unselected item's are not;
  the selected item's background is not `primary` (no selected fill).
- AC-8 (pixel, TV, Remote) The four combinations default / selected / focused / focused+selected of the same item
  produce four pairwise different captures; focused and focused+selected both differ from their unfocused
  counterpart in the item background (fill) and outside the item bounds (ring); selected and focused+selected both
  show the indicator.
- AC-9 (pixel, Desktop Mouse and Phone Touch) A focused item (via `requestFocus()`) captures identically to the same
  item unfocused (no ring, no fill outside Remote).
- AC-10 A focused navigation item's bounds are the same as its unfocused bounds (no focus scale).

**TV drawer — overlay, not reflow**
- AC-11 (TV 960×540) Collapsed (focus in content): the `top-level-navigation-SideMenu` node and the drawer panel
  (`NavigationDrawerPanelTestTag`) are both 72 dp wide; labels are not drawn (pixel check of the label area) but stay
  in semantics.
- AC-12 (TV) With focus on a navigation item, the panel is laid out 240 dp wide in the next frame and, after
  `motion.mediumMillis`, is fully drawn over the content (a capture at x = 100 dp shows the panel, not the content),
  while the `top-level-navigation-SideMenu` node is still 72 dp wide.
- AC-13 (TV) The bounds of the NavHost content and of a focusable test element in it are identical (± 0.5 dp) when
  the drawer is collapsed, during the reveal (sampled at several `mainClock` steps) and expanded; the content is
  not recomposed or relaid out by the reveal frames (a layout counter on the test element does not change while
  only the reveal animates).
- AC-14 (TV) Expansion: focus entering the navigation expands it; focus leaving it collapses it (panel layout 72 dp
  in the next frame). Pressing Left then Right 5 times without advancing the clock ends collapsed with focus back on
  the original content element, without stale expanded state.
- AC-15 (TV) With `motion.reduced = true` the panel is fully drawn at 240 dp in the first frame after focus enters
  and at 72 dp in the first frame after it leaves.

**Focus**
- AC-16 (TV) `focusSelectedOnStart`: after launch the selected Home item is focused and the drawer is expanded; when
  the destination focused its own initial element first (the `ac7StartFocusDoesNotStealDestinationInitialFocus`
  setup), the drawer stays collapsed.
- AC-17 (TV) Up/Down trap: Up from the first item and Down from the last item keep focus on that item in both the
  collapsed-then-expanded drawer and the Desktop rail/side menu.
- AC-18 (TV and Desktop rail/side menu) Left from the content lands on the selected item: with Library selected and
  focus on a content element adjacent to the navigation, `Left` focuses `nav-item-Library`. This also holds when
  focus was last on another navigation item (move Down to Settings, press Right into the content, then Left →
  Library, not Settings).
- AC-19 (TV and Desktop) Right from any navigation item (expanded drawer included) focuses the content element that
  had focus before entering the navigation, never an element under the overlay that was not focused before; with
  a content destination that has no focusable element, Right keeps focus on the item.
- AC-20 `requestFocus()` on a specific item and a pointer click on it focus that item (no redirection to the selected
  item), so app-shells AC-6 "focus Settings then Enter" still selects Settings.
- AC-21 (Phone bottom bar, Remote via keyboard) Left/Right stay inside the bar at its ends; Up from the bar moves into
  the content (unchanged geometric behaviour).

- AC-22 (TV) Back keeps the destination's own focus restore: with the drawer collapsed, focus on a Home row card
  (not the first), Enter opens the video, Back returns to Home with focus on the same card (features-public
  `FocusMemory`), the drawer stays collapsed, and the NavHost container's `dpadFocusGroup` (§3.5) does not restore
  into a destination that was left.

**Icons**
- AC-23 Every `TelvyIcon` entry added in §3.6 builds an `ImageVector` with non-empty path data (same parameterised
  test as cards-and-rows-restyle AC-23); `TopLevelDestination.icon` and `selectedIcon` map each destination as in §3.6,
  and a selected item draws `selectedIcon` while an unselected one draws `icon`.

**Build**
- AC-24 `./gradlew prePr` passes; no new dependencies; detekt clean.

**App root focus (§3.7 amendment)**
- AC-25 (Android, Robolectric `RootFocusBackTest`, TV) At the start destination with a content element focused, a
  `Back` key press does not move focus (the element stays focused, the root is not), and the platform handles it:
  the activity finishes.
- AC-26 (TV) A destination that focuses nothing leaves focus on the app root; the first D-pad Down focuses the
  destination's first element and the next Down moves on from it.
- AC-27 (TV, seeded fuzz, guest and signed in with two accounts) 6 × 60 random steps each of D-pad, Back, D-pad
  Center, long OK, Menu, Continue watching row changes (and, signed in, account switches) on the real Home: after
  every step the app holds focus, a focused node is placed, and with no focused node a D-pad Down focuses one.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | No | Purely local UI. Icons are bundled path data; nothing (fonts, icons) is loaded from the network. |
| 3.2 Tokens | No | No credentials touched. |
| 3.3 Auth-header isolation | No | No HTTP clients involved. |
| 3.4 Backups | No | No persisted data; the drawer state is in-memory and derived from focus. |
| 3.5 Android components | No | No manifest, intent or exported-component changes. |
| 3.6 Updates | No | — |
| 3.7 Remote JS | No | — |
| 3.8 Logs | No | No logging added. |
| 3.9 Privacy | No | No analytics; no new data shown. |
| 3.10 Supply chain | No | No new Gradle dependencies. Icons are Material Symbols path data (Apache-2.0), already attributed in `NOTICE`; the six new entries (§3.6) use the same source and licence. |
| 3.11 R8 / debuggable | No | No reflection or keep rules. |
| 3.12 DIAL / cast | No | — |

## 6. Dependencies

- **`designsystem-v2`** ([spec](designsystem-v2.md), merged): colours `primary`,
  `onSurface`, `onSurfaceVariant`, `surfaceLow`, `surfaceActive`, `outline`; `strokes.hairline`/`indicator`;
  `focusHighlight` v2; `TelvyIndication` with `states`; `TelvyMotion` (M2–M4, `reduced`); label styles. The
  implementation PR starts after its PR-D1 **and** PR-D2 merge (PR-D1 alone would turn today's selected fill gold,
  which is fine as an interim state; PR-D2 brings the double ring this spec relies on).
- **`cards-and-rows-restyle`** ([spec](cards-and-rows-restyle.md), merged): no API consumed. Both tasks append to
  `TelvyIcon` (its §3.6 adds `ChevronRight`, `PlaylistPlay`, `Info`, `Error`, `WifiOff`, `Login`; this task adds §3.6
  here); whichever implementation merges second rebases onto the other's entries.
- **app-shells** ([spec](app-shells.md)) §3.2 and AC-5…AC-7: the implementation PR updates the internal
  `TopLevelNavigation` description in §3.2 ("text labels, no icons", "side menu 240dp, rail 96dp", selected item
  behaviour). **No app-shells AC changes.** Decision 6 (directional entry focuses the selected item instead of the
  last focused one) does not contradict any of them: AC-5/AC-6 are about layout, labels, click/Enter and `selected`
  semantics; AC-7 checks start focus on the selected Home item, Down/Up inside the menu and the Up trap, all of
  which hold as written. No app-shells AC (nor features-public or settings-feature AC) specifies restoring the last
  focused navigation item.
- **features-public** §3.1 (chrome only on top-level destinations) and its focus ACs: unchanged.
- **settings-feature** TV two-pane layout: Left from the section list now lands on the selected Settings item
  (AC-18), which is the item it would reach anyway.
- Modules touched by the implementation: `:app:shared` (`TopLevelNavigation.kt`, `TelvyApp.kt`, tests) and `:core:ui`
  (`TelvyIcons.kt`, §3.6). No change to `:core:navigation`, `:core:designsystem` (`AdaptiveScaffold` unchanged) or
  `:core:resources`.

## 7. Resolved decisions

All proposals below were accepted by the user.

1. **Names of the v2 APIs** (§3.1). *Decision:* the exact names of the merged `designsystem-v2` spec; checked
   against it, all match.
2. **Who adds the Home/Library icons and filled variants, and in what shape?** designsystem-v2 §2 lists them under
   "`navigation-restyle` / `cards-and-rows-restyle`"; the merged `cards-and-rows-restyle` did not add them.
   *Decision:* this task owns them: the six `TelvyIcon` entries of §3.6 (Material Symbols path data, Apache-2.0),
   as separate enum entries rather than a `filled` parameter, matching the existing one-entry-per-glyph pattern
   (AC-23).
3. **Collapsible Desktop side menu** (the concept's 72/240 toggle). *Decision:* no. Desktop keeps the persistent
   240 dp side menu at expanded width and the 96 dp rail at medium width; a hover-expanding menu is distracting with
   a mouse and adds a toggle control nobody asked for.
4. **Rail width 96 dp (current) vs 72 dp (concept).** *Decision:* keep 96 dp. Russian labels ("Библиотека",
   "Настройки") in `labelMedium` do not fit in 72 dp minus padding without ellipsis.
5. **Is the TV drawer always on, or a user setting?** *Decision:* always on for `DeviceType.Tv`, no setting; the
   `collapsible` parameter exists only so the layout is testable both ways. It frees ~168 dp of horizontal space for
   rows on a 960 dp-wide TV window.
6. **Behaviour change: entering the navigation focuses the selected item, not the last focused one** (today
   `dpadFocusGroup` restores the last focused item). *Decision:* yes, as the design review requires ("Left from
   content lands on the selected item"); the old behaviour could land on a non-selected item after Down + Right.
   Explicit `requestFocus()` and clicks are not redirected (AC-20).
7. **Concept's TV focus style ("gold container fill with dark icon").** *Decision:* not used. Gold is the
   selected accent; a gold focus fill would make focused and selected look the same again, and the vermilion ring on
   gold has 1.9:1 contrast (design review §2.1). Focus = `surfaceActive` fill + v2 ring.
8. **Scrim over the content while the drawer is expanded.** *Decision:* none. The panel is opaque, so labels are
   readable; a full-height translucent scrim adds overdraw on weak TV SoCs (design review §2.9). Can be revisited
   after device testing.
9. **TV icon size.** *Decision:* 32 dp in the drawer (24 dp × the TV scale 1.25, rounded to the 4 dp grid), 24 dp
   elsewhere; final value may come from a v2 icon-size token if `designsystem-v2` defines one.
10. **Expanded drawer width on TV with the TV type scale** (labels are 25% larger). *Decision:* 240 dp; the longest
    label ("Библиотека") at TV `labelLarge` fits with icon and padding. If it does not, ellipsis (AC-3-style check
    for the drawer in the impl PR) rather than a wider panel.
