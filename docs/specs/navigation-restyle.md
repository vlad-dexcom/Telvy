# Spec: navigation-restyle

Redesign task `navigation-restyle` (P1) from the "Ember Sunset" design-concept review (§4, "P1 — navigation-restyle";
the review is the user's design input, it is not checked in). It restyles the top-level navigation chrome of
`:app:shared` (`TopLevelNavigation`, app-shells [spec](app-shells.md) §3.2) on top of the v2 tokens and focus states
from [`designsystem-v2`](designsystem-v2.md), next to [`cards-and-rows-restyle`](cards-and-rows-restyle.md) (§6). This
task adds the navigation icons it needs to `TelvyIcon` (§3.6).
Status: **accepted** (the user accepted all proposals; decisions in §7). The implementation PR must reference the
`AC-n` IDs below in test names or KDoc and in its description.
*Amendment §3.8 "Modal TV drawer" (user request, 2026-12-01): **accepted** (decisions 11–19 in §7). It turns the TV
drawer into the Android TV modal navigation drawer: a gradient scrim, Back and select close it, and launch focus is
in the content. It supersedes §7 decision 8 and amends AC-16.*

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
  *Amended by §3.8:* Back with the TV drawer expanded closes it (a screen Back step); the rest stays unchanged.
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
| Navigation surface (bar, rail, menu; the TV drawer has none since §3.8) | `colors.surfaceLow` ("recessed: navigation rail") | designsystem-v2 §3.2.3 |
| Focused-item fill | `colors.surfaceActive` | designsystem-v2 §3.2.3 |
| Bar top edge (the TV drawer end edge until §3.8) | `colors.outline`, width `strokes.hairline` (1 dp) | designsystem-v2 §3.2.3, §3.5 |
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
  `surfaceLow` with a hairline `outline` end edge, no shadow (TV elevation is tonal only) and, since §3.8, a scrim
  over the content while expanded (it replaces §7 decision 8). *Amended by §3.8 (user, 2026-12-01, decision 14):*
  the TV drawer has **no panel background and no end edge** in either state; the expanded items sit on the
  gradient scrim, the collapsed rail on the window background.
- *Amended by §3.8:* while expanded the drawer draws a scrim over the content, and Back or selecting an item moves
  focus back to the content (which collapses it).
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

### 3.8 Modal TV drawer (amendment, accepted)

User request (2026-12-01, verbatim): "Можем еще поменять Nav Drawer на modal вариацию?
https://developer.android.com/design/ui/tv/guides/components/navigation-drawer#modal-navigation-drawer". In English:
switch the TV navigation drawer to the guideline's **modal navigation drawer**.

**What the guideline asks for, and what Telvy has today.** The guideline's modal drawer is an overlay over the
content. When expanded it has a scrim behind it so the labels are readable, and it navigates only when an item is
selected. A collapsed drawer must still show an icon rail ("a navigation rail is required for both standard and
modal navigation drawers when collapsed"). The guideline allows a solid or a gradient scrim. The drawer of §3.4
already is an overlay (72 dp layout node, 240 dp panel drawn over the content, no content reflow) and already
navigates only on select. It lacks the scrim (§7 decision 8), and nothing closes it except Right. This amendment
adds the scrim, Back and select as close triggers, and the rules around them. Everything in §3.3/§3.4 not named
here stays as it is.

**`androidx.tv.material3` vs our own drawer.** *Decision (§7 decision 19): keep our own `commonMain` drawer and add the
modal parts to it.* `ModalNavigationDrawer` from `androidx.tv:tv-material` was checked (androidx-main source):

| | `tv-material3` `ModalNavigationDrawer` | Telvy drawer (§3.4 + §3.8) |
|---|---|---|
| Platforms | Android only. `:app:shared` is `commonMain` and its UI tests run in `desktopTest` (designsystem decision 6), so it would need an `expect`/`actual` split, with Desktop/phone on another code path. | `commonMain`, the same code and tests on every target |
| Theme | Its own `tv.material3.MaterialTheme`/`ColorScheme` (default scrim = `colorScheme.scrim` @ 50 %), next to `TelvyTheme` | `TelvyTheme` tokens (§3.1) |
| Expand/collapse | `animateContentSize`: the sheet is **re-measured on every animation frame** | Layout flips once per transition, reveal in the draw phase (designsystem-v2 M2, tv-performance) |
| Scrim | Composed in/out with the open state, **no fade** | Alpha follows the reveal, draw phase only (below) |
| Content position | Full width behind the closed rail (pages must pad themselves) | Content starts after the 72 dp rail (unchanged, every screen already relies on it) |
| Back, select-closes, focus restore, `onEnter` to the selected item | Not provided (focus-driven open state only, as ours) | Spec'd here and in §3.4 |
| Dependency | New Gradle dependency (security §3.10), alpha-to-stable churn | None |

The library would add a dependency, a second theme and per-frame relayout. It would also add none of the behaviour
this amendment needs (Back, focus restore, ModalStack interplay). Its useful idea, a scrim drawn above the content
and below the drawer while expanded, is cheap to do in the draw phase in our drawer.

**States**

| | Collapsed (focus outside the drawer) | Expanded (the drawer holds focus) |
|---|---|---|
| Navigation node layout | 72 dp wide (unchanged) | 72 dp wide (unchanged) |
| Panel | 72 dp rail: icons, selected indicator and the account avatar (§3.3, account-switcher §3.2), **no background** (on the window background) | 240 dp, icons + labels, **no background and no end edge**: the items sit on the scrim (decision 14, amended) |
| Content | Starts at x = 72 dp, full height; never moved, resized, relaid out or recomposed by the drawer | Same |
| Scrim | Not drawn | Horizontal gradient of the `colors.scrim` colour over the whole scaffold (under the rail and items too): flat and darkest from the window's start edge to 240 dp, fading toward the window's end edge |

- **Top/bottom inset** (*amended, TV spacing PR, 2026-12-02*): the panel's items start inside the 27dp TV safe area —
  the panel pads `max(spacing.s, safe top)` = 27dp top and bottom (was `spacing.s`: the account avatar's top sat at
  about 22dp); `spacing.s` at the sides is unchanged (rail icons may sit in the 48dp side margin).
- **Content edge** (*amended, TV spacing PR*): screens scroll edge to edge from x = 72dp to the screen edge with the
  safe area as `contentPadding` (designsystem-v2 §3.5a, app-shells §3.2a), so rows are cut at the rail edge, the
  intended edge; the expanded panel and the scrim draw over them as before. Content does not run under the rail.
- **Collapsed = rail, not hidden** (guideline requirement; §7 decision 11). The rail is also what makes Left reach the
  drawer from any element at the content's start edge (§3.4, last bullet).
- **Scrim (gradient, §7 decision 12, amended by the user on 2026-12-01):** the drawer's only background, like the
  guideline's Material TV example: a horizontal linear gradient of the `colors.scrim` colour (`Amber950`), with
  its own alphas instead of the token's 80 %. Alpha `DrawerScrimStartAlpha = 0.88f` from x = 0 (the window's start
  edge, under the rail and the items) flat to x = 240 dp (the expanded edge), then linearly down to
  `DrawerScrimEndAlpha = 0.08f` at the end edge of the `AdaptiveScaffold`. The stops are set by the worst case of
  white content under the items: labels (`onSurfaceVariant` 9.3:1 … `primary` 8.1:1, `onSurface` 12.7:1) stay
  ≥ 4.5:1 and the `focusRing` ≥ 3:1 (4.25:1). The first suggestion, `colors.scrim × 0.9` (alpha 0.72), left the
  ring at 2.4:1. The gradient's geometry is fixed (anchored at the window's start, the expanded edge and the end),
  and the whole of it fades with the reveal.
  - **Collapsed rail (decision 14, amended):** no background of its own either. The content starts at 72 dp
    (decision 15), so the rail always sits on the window background (`colors.background`, Amber950), the colour
    the icons were designed for, and a separate rail colour would only add a seam next to the scrim when it opens.
    No hairline end edge.
  - **Drawing:** the navigation node (which already has `zIndex(1f)`, §3.4) draws the scrim **outside its own
    bounds** in its draw phase, from x = 0 to the scaffold's end and over its full height, before its items, so the
    items are drawn on it.
  - **Caching:** the `Brush` (`Brush.horizontalGradient` with three colour stops, `TileMode.Clamp`) is created in
    `drawWithCache` and rebuilt only when the node size or the scrim width changes. The scrim width is the scaffold
    width minus 72 dp, known from layout (for example `onPlaced`/parent constraints) and never read per frame.
  - **No per-frame work:** each frame calls `drawRect(brush, topLeft, size, alpha = reveal fraction)`. It allocates
    nothing (no `Brush`, `Color` list, `Path` or lambda per frame) and reads only the reveal `Animatable`. There is no
    extra layout node per frame, the content is not composed or measured again, and the scrim uses no
    `Modifier.blur`, `RenderEffect` or offscreen layer. *Impl PR:* and no `graphicsLayer` on the navigation node
    either: an own layer that draws the scrim outside its bounds measured about twice the `drawer` jank of `main` on
    the TV emulator (AC-40); without it the scrim is within the gate.
  - **Fade:** the reveal fraction fades the whole gradient in with the panel (`motion.mediumMillis`, `decelerate`)
    and out as the panel background finishes shrinking (`accelerate`). It is retargeted from its current value on
    every focus change and snapped when `motion.reduced` (§3.4 rules, the same `Animatable`). The scrim is not drawn
    at all while the fraction is 0.
- **Input:** the scrim does not consume pointer input and is not focusable (TV has no pointer; Desktop has no
  drawer). It does not change the content's semantics: a screen reader may still traverse the content.
- **What stays above the scrim:** everything the root `Box` draws after `AppChrome` (`TelvyApp`): the
  account-switcher picker sheet and switch notice and the remote pairing prompt. They are later siblings of the
  chrome in the root `Box`, so the chrome's `zIndex` does not lift the scrim above them.
  - *Impl PR:* a destination's own `TelvyDialog`/`TelvySheet` (e.g. Settings, Home's item menu) is drawn inside
    the content, so below the navigation node. It takes focus, so the drawer is closing anyway, and **the scrim is
    not drawn while any `ModalStack` layer is open** (`LocalModalOpen.isOpen`, read in the draw phase). So no layer
    ever shows drawer-scrim pixels, also while the scrim would otherwise still be fading out.

**Open and close triggers.** The drawer stays "expanded ⇔ it holds focus" (§3.4). Every trigger moves focus, never a
separate open flag. So the existing invariants hold: focus never sits in a collapsed drawer, the content never
holds focus under an open one, and fast key sequences never leave stale state (AC-14).

| Trigger | Result |
|---|---|
| Left at the content's start edge | Focus moves to the selected item (§3.4 `onEnter`), so the drawer opens. Unchanged |
| Launch | **Changed (§7 decision 13):** the drawer does **not** take focus at launch on TV; it stays collapsed and Home's initial focus lands in the content (see "Launch focus" below) |
| `requestFocus()` on an item, the account entry, or focus returning to the account entry when the picker closes | Opens (unchanged) |
| Up/Down | Move between items, trapped at the ends; the drawer stays open (unchanged) |
| **Right** on any item (account entry included) | `contentFocusRequester` with horizontal restore (§3.4): focus returns to the content element focused before entering, so the drawer closes. Unchanged |
| **Back** (key or platform) | **New:** the same as Right, see Back below. If the content has nothing focusable, Back is consumed, focus stays and the drawer stays open (§7 decision 16) |
| **Select** (OK/Enter/click) on a destination that is **not** selected | **New:** `onSelect` navigates (unchanged); then, once the new destination is shown (its back stack entry is `RESUMED`, i.e. the NavHost transition finished and the destination that was left is gone), focus moves into it. Its own initial focus wins if it takes one within `FallbackFocusFrames` (2 frames, §3.7). Else `contentFocusRequester.requestFocus(FocusDirection.Enter)` (the destination's default entry, never restoring an element of the destination that was left, AC-22). If the new destination has nothing focusable yet, focus stays on the item and the drawer stays open |
| **Select** on the **already selected** destination | **New:** the same as Right (close and restore); no navigation (`navigateToTopLevel` already ignores it) |
| OK on the account entry (cycle) / hold or Menu (picker) | Unchanged (account-switcher §3.2): a cycle keeps focus on the entry (the drawer stays open, showing the new name); the picker sheet takes focus (the drawer closes under it), and focus returns to the entry when it closes (the drawer reopens) |
| Focus moves into a modal layer (dialog, sheet, pairing prompt) | The drawer closes because it lost focus (unchanged); the layer is drawn above the content and the chrome |

**Launch focus (TV).** `AppChrome` passes `focusSelectedOnStart = null` on TV. Desktop keeps it (app-shells §3.2);
Desktop has no drawer.

- Home's own initial focus is unchanged (features-public AC-15, continue-watching §3.5 and AC-22 from #79). It
  focuses the first card of the first row: the Continue watching row when it has items and settles within
  `RowSettleWait` (1 s) after the feed, else the feed's first card. On error or empty states it focuses Refresh.
- Until Home focuses something (loading, the `RowSettleWait` window), nothing in the content is focused.
  `FallbackFocus` (§3.7, #86) takes the root after `FallbackFocusFrames`, and its safety net turns the first D-pad
  key into an entry: Down/Right/Up go into the content via the content requester (Home's `onEnter` picks its entry
  target, or nothing while loading).
  - **Left** goes to the drawer. On TV the safety net requests the navigation group with `FocusDirection.Left` first
    (as Left from any element at the content's start edge), so `onEnter` lands on the selected item and the drawer
    opens; only if that fails does it request the content, then `moveFocus(Enter)`. Other keys and Desktop are
    unchanged (content first). *Impl PR:* the spec draft tried the content first, but a destination with focusable
    elements would then take the Left, contradicting AC-16 ("the first Left focuses the selected item"). This is the
    only change to `RootFocus`.
  - *Impl PR:* on Android, when the focused node goes away (a dialog closes, a card is removed) Compose clears the
    View focus and Android asks the window for focus again (`View.requestFocus`, direction Down), which entered the
    first focusable in the tree: the drawer, opening it. The TV drawer therefore **refuses a directional entry while
    nothing in the app holds focus** (`ContentFocus.appHasFocus`, set by `FallbackFocus`'s root), and `FallbackFocus`
    takes the root as specified in §3.7. `requestFocus()` on an item (`Enter`) is never refused.
- **The user's move wins:** a destination's initial focus never takes focus out of the navigation. If the user
  opened the drawer before Home's initial focus ran (Left while loading), Home marks its initial focus done without
  requesting it. Focus stays in the drawer, and Right/Back/select later enter Home through its `onEnter` default
  entry.
  - Mechanism: `LocalNavigationFocus` (`:core:ui`, `tv.telvy.core.ui.component`, public
    `ProvidableCompositionLocal<State<Boolean>>` "the top-level navigation holds focus", default always `false`),
    provided by `AppChrome` on TV only (Desktop keeps its start-focus rule). Home reads it only while its initial
    focus is pending, so an open/close never recomposes Home afterwards; once it is `true`, Home marks its initial
    focus done without requesting it.
- The drawer stays collapsed throughout the launch: no frame shows the expanded panel or the scrim unless the user
  presses Left.
- An external launch into a non-top-level route (a `telvy://video/…` intent) has no chrome and is unaffected.

**Back.** The drawer is a screen-level Back step, consistent with screens-restyle §3.1 and #69/#70/#86:

- *Key path* (Desktop, Android before 16): the navigation node's `onKeyEvent` consumes Back `KeyDown` while the
  group has focus and acts on the matching `KeyUp`, like `EscapeToBack`. A held Back closes once. The drawer
  sits below the root key handlers in the focus path, so `EscapeToBack` never sees the press. On TV `Esc` is not a
  Back key (`RemoteBackKeys`); Desktop has no drawer.
- *Platform path* (Android 16+, targetSdk ≥ 36): while expanded the drawer registers a `ScreenBackHandler` with the
  same action. It is composed only while `expanded` (`if (expanded) ScreenBackHandler { … }`), so it is added
  **last** each time the drawer opens. `ScreenBackHandlers.handleBack()` runs the last active entry, so the
  drawer's step wins over any screen step that is still enabled under it. Today no such step can be enabled at the
  same time: Settings' step needs focus in its pane, the voice panel holds focus while shown, and the player and
  licence text have no chrome. *Impl PR:* `TelvyAppContinueWatchingUiTest.drawerIsTheOnlyActiveScreenBackStep`
  checks it on every top-level destination of the real app (Settings with focus in its pane before Left): one
  platform Back closes the drawer, and no screen step is active afterwards. `PlatformBackHandler`'s order becomes **ModalStack → the drawer → other screen Back
  steps → NavHost pop** without any change to it. `BackPressTracker` swallows the `KeyUp` the platform already
  acted on, so one press closes the drawer and does nothing else (the `android16Back` pattern of
  `ModalBackDispatcherTest`).
- The chrome lives outside the NavHost, so its `LocalLifecycleOwner` is the activity's: the handler is active
  whenever the drawer is expanded and the activity is started.
- **Start destination** (app-shells §7 decision 5, amended): Back with the drawer **expanded** closes it and
  focuses the content. Back with the drawer collapsed and focus in the content is unchanged (§3.7, AC-25): the
  platform finishes the activity. So leaving the app from Home is: Back closes the drawer, then the next Back exits.
  There is no "press again to exit" prompt.
- Above a top-level destination (detail routes) the chrome is hidden, so the drawer is not involved.
- `FallbackFocus` (§3.7, #86) is unchanged. The drawer moves focus only to the content or keeps it, never to the root,
  and an unconsumed Back still never parks focus on the root.

**ModalStack: not a layer.** The expanded drawer does **not** register in `ModalStack`. While a layer is open,
`LocalModalOpen.isOpen` makes `EscapeToBack`, the voice/search keys and the account entry's click and Menu ignore
their input (screens-restyle AC-3a, account-switcher AC-24). An open drawer must not disable the account entry it
contains. A drawer layer would also make the pairing prompt's `alwaysOnTop` and the item-menu key guard reason
about a non-dialog. Instead:

- the drawer's Back runs **after** `ModalStack.handleBack()`, so a dialog shown while focus is still in the drawer
  (e.g. a pairing prompt arriving) takes Back first;
- modal layers are drawn above the chrome and the scrim (above), and their own focus capture closes the drawer;
- `onAccountClick`/`onAccountMenu` keep ignoring input while any modal is open (account-switcher AC-24).

**Desktop and phone: unchanged.** Desktop keeps the persistent 96 dp rail and 240 dp side menu (§7 decision 3) and
phones keep the bottom bar. None of them expands over the content, so a scrim or Back step would have nothing to
close. `collapsible` stays `deviceType == DeviceType.Tv`. A wide Desktop window never shows the TV drawer, and Back/`Esc`
there keep their current meaning.

**Account entry.** It keeps its place at the top of the rail, above Home (account-switcher §3.2, decision 7). It is
drawn on the scrim like every item (no panel background, decision 14 amended), and its name is drawn only while expanded. Directional entry still lands on the
selected destination, never on the entry. Right and Back from the entry close the drawer like any item. The switch
notice (top end of the content, not a modal) is drawn above the scrim, so it stays readable while the drawer is open
after a cycle switch (account-switcher AC-22).

**Wiring.** Internal only: `TopLevelNavigation` (`NavigationDrawer.kt`: `drawerScrim`, `ModalDrawer` with the
drawer's Back key handler and the select-then-focus rule, `DrawerBackHandler` with the `ScreenBackHandler`) and
`AppChrome`, which passes the content requester already there, `awaitShown` (the select rule's "shown") and
`appHasFocus`. `DrawerScrimStartAlpha`/`DrawerScrimEndAlpha` are `internal const`s next to `DrawerCollapsedWidth`. No change to `AdaptiveScaffold`,
`ModalStack`, `ScreenBackHandlers`, `PlatformBackHandler` or `EscapeToBack`; `RootFocus` gains only the Left
fallback and Home only the `LocalNavigationFocus` check (launch focus above). No new strings, no new dependency.
`tools/tv-perf/perf.sh` gains the `drawerback` scenario (and `summarize.py` its row).

**Performance gate.** The scrim is one gradient-filled translucent rectangle (1920 × 1080 px at 1080p since the
no-panel amendment, which also drops the opaque panel) drawn only while the drawer is expanded or animating; Home has
no video under it (tv-home-hero §2). tv-performance (amended) gets a `drawerback` scenario (Left, 2× Down, 2× Up,
Back, ×3), next to the existing `drawer` scenario (Right closes). The gate is a rough check on a **TV emulator**
(API 34, 1080p), `fossBenchmarkRelease` in the measured state of tv-performance §3.3, in rounds interleaved with
`main` (AC-40). The user's TV is used only once before the release, with permission.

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
- AC-16 *(amended by §3.8, §7 decision 13)* (TV) Launch focus:
  - After launch the destination's own initial element (Home: its first card) has focus. The drawer is collapsed
    and no frame from launch to that focus shows the panel at 240 dp or scrim pixels. Left then focuses the
    selected Home item and opens the drawer.
  - With a start destination that focuses nothing, the root holds focus (§3.7). The first Left focuses the selected
    item (drawer expanded); the first Down instead focuses the destination's first element (AC-26).
  - (Desktop) `focusSelectedOnStart` is unchanged: the selected item is focused unless the destination focused its
    own initial element first (`ac7StartFocusDoesNotStealDestinationInitialFocus`).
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

**Modal TV drawer (§3.8 amendment)**

TV tests use the 960×540 window of AC-11 with the content destination of AC-13 (focusable test elements, layout and
recomposition counters) unless stated otherwise. "X" is a content element at the content's start edge that has
focus before Left.

- AC-28 (pixel, TV) Gradient scrim, over a content destination filled with one opaque colour C *(amended with the
  user's no-panel decision)*:
  - Collapsed: a capture of the content area equals C everywhere.
  - Expanded, after `motion.mediumMillis`, sample the middle row at x = 240 dp + 1 px, at the content area's
    quarter, half and three-quarter points, and at the end edge − 1 px. Each pixel equals C composited with the
    `colors.scrim` colour at alpha `a(x)` (± 3 per channel), where `a` falls linearly from `DrawerScrimStartAlpha`
    (0.88) at 240 dp to `DrawerScrimEndAlpha` (0.08) at the end edge.
  - The luminance of 8 equally spaced samples is strictly increasing from 240 dp toward the end edge. The same x
    gives the same pixel at the top, middle and bottom rows (horizontal only).
  - No panel background: below the items (outside their rings) the pixels are C, or the window background under the
    rail, composited with the flat start alpha.
  - Light content (C = white, the worst case): next to the items the background gives `onSurfaceVariant`,
    `onSurface` and `primary` ≥ 4.5:1 and `focusRing` ≥ 3:1.
  - Code review: the `Brush` is built in `drawWithCache`, and the per-frame draw allocates nothing.
- AC-29 (TV) Scrim timing:
  - The scrim alpha at a fixed sample point (x = 600 dp), sampled at several `mainClock` steps, rises monotonically while the drawer opens and falls
    while it closes.
  - With `motion.reduced = true` it is full in the first frame after focus enters and absent in the first frame
    after it leaves.
  - Left then Right 5 times without advancing the clock ends with no scrim pixels once the clock reaches
    `motion.mediumMillis`.
- AC-30 (TV) No content work: across open, every reveal/scrim frame, and close, the content's bounds and those of
  X are unchanged (± 0.5 dp), and X's layout and recomposition counters do not change. This extends AC-13 to the
  scrim. Code review: no `Modifier.blur`, `RenderEffect`, `CompositingStrategy.Offscreen` or per-frame state read
  outside the draw phase in the drawer.
- AC-31 (TV, key Back) Back closes the drawer:
  - Left from X, Down to Library, Back: X has focus, the panel is laid out 72 dp in the next frame, and the back
    stack and the selected destination are unchanged.
  - The same holds from the account entry (Up from Home, then Back).
  - A held Back (KeyDown auto-repeats, one KeyUp) closes the drawer once and pops nothing.
- AC-32 (Android, Robolectric, TV, start destination) Back at Home:
  - With the drawer expanded, Back focuses the content, and the activity is **not** finishing.
  - A second Back finishes the activity (AC-25 unchanged).
- AC-33 (Android, Robolectric `android16Back`, TV) Platform Back on Search, which has Home below it on the back stack:
  - With the drawer expanded, one Back press closes the drawer and focuses the content without popping (the
    `KeyUp` is swallowed by `BackPressTracker`).
  - The next press pops to Home.
  - With a `TelvyDialog` open while focus was in the drawer, the first Back goes to the dialog (`ModalStack` first).
- AC-34 (TV) Back on a destination with nothing focusable in the content: the press is consumed. Focus stays on
  the item, the drawer stays expanded, and there is no pop and no finish.
- AC-35 (TV) Selecting another destination:
  - Enter on Library (Home selected) shows Library and focuses its default entry, not an element of Home. The
    drawer is collapsed and, after `motion.mediumMillis`, no scrim is drawn.
  - A destination that focuses its own initial element within 2 frames keeps that focus.
  - A destination with nothing focusable leaves focus on the Library item, with the drawer expanded.
- AC-36 (TV) Selecting the already selected destination: Enter on Home (Home selected, entered by Left from X)
  focuses X. The NavHost's current back-stack entry is the same instance (no navigation).
- AC-37 (pixel, TV) Layers above the scrim:
  - With the drawer expanded, a pairing prompt (`alwaysOnTop`) and the account picker sheet are each drawn without
    scrim pixels inside their bounds.
  - The account switch notice shown after a cycle switch, with focus still on the entry, is drawn without scrim
    pixels inside its bounds (account-switcher AC-22).
  - When the picker closes, focus is back on `nav-account` and the drawer is expanded.
- AC-38 (TV) Account entry with an open drawer: OK on `nav-account` still cycles while the drawer is expanded
  (no modal is open), and directional entry from X still lands on the selected destination (account-switcher AC-17).
- AC-39 (Desktop 800 and 1280 dp, Phone 360×640) Unchanged chrome:
  - With a navigation item focused there are no scrim pixels over the content.
  - `Esc`/Back on Desktop and Back on a phone behave as before (the existing app-shells and features-public Back
    tests pass unmodified).
- AC-40 (perf, TV emulator, never the user's TV) *(amended by the project's perf-gate rule, 2026-12-01)*:
  `tools/tv-perf/perf.sh` `drawer` and the new `drawerback` scenario on `fossBenchmarkRelease` in the measured state
  of tv-performance §3.3, on an API 34 1080p TV emulator, in rounds interleaved with `main` (3 runs per scenario
  and round). On the emulator this is a **rough** check: no big regression, jank within ~3 points and p90 within
  ~3 ms of `main`. `main` has no Back close, so `drawerback` is compared with `main`'s `drawer`. The PR description
  has the `summarize.py` table. The precise check is on the TA1, once before the release, all scenarios, only with
  the user's permission (tv-performance AC-8, drawer ≤ 2 %).
- AC-41 Regression: AC-1 and AC-11…AC-27 of this spec, account-switcher AC-16…AC-24, app-shells AC-5…AC-7 and
  `RootFocusBackTest` pass, with the amended AC-16 and app-shells AC-7 (§3.8 launch focus) as the only changed
  expectations. *Impl PR:* tests whose steps relied on the old behaviour now follow §3.8 too: start focus on the
  drawer (AC-6/AC-8/AC-20 setups press Left first), select keeping focus on the item (AC-6/AC-8/AC-20 now see focus
  move into the selected destination, AC-35), and account-switcher AC-23's dispatcher test (focus returns to the
  entry when the picker closes, so the drawer is open and the next Back closes it before a Back pops, AC-37).
  `./gradlew prePr` passes with no new dependency.
- AC-42 (TV) Launch with Continue watching (#79), with the real Home and a fake source:
  - With the row `Ready` before the feed, focus lands on its first card. With the row arriving within
    `RowSettleWait` after the feed, focus waits and lands on it. In both cases the drawer stays collapsed and no
    navigation item is focused at any frame.
  - Pressing Left while the row is still settling focuses the selected Home item (drawer expanded). When the row
    and the feed arrive afterwards, focus stays on the item (Home does not steal it), and Right then focuses Home's
    entry target.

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
- **§3.8 amendment:** amends app-shells §3.2 and §7 decision 5 (Back with the drawer expanded closes it first),
  app-shells AC-7 (launch focus in the content), account-switcher §3.2 (entry and notice with the scrim) and
  tv-performance (the `drawerback` scenario and the gate of AC-40). It relies on screens-restyle §3.1
  (`ScreenBackHandler`, `ModalStack` first), §3.7 here (#86) and continue-watching §3.5 (#79, initial focus,
  unchanged). Modules: `:app:shared`, `:core:ui` (new public `LocalNavigationFocus` in `tv.telvy.core.ui.component`,
  §3.8 "Launch focus"), `:feature:home` (reads `LocalNavigationFocus` before its initial focus), `tools/tv-perf`
  (`drawerback`; `summarize.py` picks the new scenario up by file name). No change to `:core:designsystem`
  (`colors.scrim` exists).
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
   after device testing. *Superseded by §3.8 and decision 12:* the user asked for the guideline's modal drawer,
   which has a scrim; it is a gradient, drawn in the draw phase only and gated by AC-40.
9. **TV icon size.** *Decision:* 32 dp in the drawer (24 dp × the TV scale 1.25, rounded to the 4 dp grid), 24 dp
   elsewhere; final value may come from a v2 icon-size token if `designsystem-v2` defines one.
10. **Expanded drawer width on TV with the TV type scale** (labels are 25% larger). *Decision:* 240 dp; the longest
    label ("Библиотека") at TV `labelLarge` fits with icon and padding. If it does not, ellipsis (AC-3-style check
    for the drawer in the impl PR) rather than a wider panel.
11. **Collapsed modal drawer: icon rail or hidden?** (§3.8, user) *Decision:* the 72 dp rail stays. The guideline
    requires it, and it keeps Left at the content's start edge reaching the navigation (§3.4).
12. **Scrim style and strength.** (§3.8, user) *Decision:* a horizontal **gradient**, darker at the drawer and
    fading toward the end edge. Its alpha factor of `colors.scrim` runs 0.7 → 0.1 from the expanded panel edge to
    the window's end edge. It is drawn in the draw phase with a brush cached in `drawWithCache` and no per-frame
    allocation (AC-28, AC-30). *Amended by the user (2026-12-01), with decision 14:* the gradient is the drawer's
    only background. The `colors.scrim` colour at alpha 0.88 runs flat from the window's start edge to 240 dp, then
    linearly to 0.08 at the end edge, chosen so labels stay ≥ 4.5:1 and the focus ring ≥ 3:1 over white content.
13. **Launch focus on TV.** (§3.8, user) *Decision:* **content**. At launch Home's first card is focused (the
    Continue watching rules of #79 apply) and the drawer stays collapsed; `focusSelectedOnStart` is off on TV, and
    the `FallbackFocus` safety net of #86 covers the loading window (Left opens the drawer). Amends AC-16 and
    app-shells AC-7. Desktop is unchanged.
14. **Panel.** (§3.8, user) *Decision:* opaque `surfaceLow`, as today. *Amended by the user (2026-12-01, "А наш
    nav drawer будет без своего бэкграунда (только градиент)? Как в Material примере?"):* no panel background, like
    the Material TV example. The expanded items sit on the gradient (decision 12), with no hairline end edge. The
    collapsed rail has no background either (it sits on the window background, since the content starts at 72 dp).
15. **Width and content offset.** (§3.8, user) *Decision:* 240 dp expanded (decision 10), and the content keeps
    starting at 72 dp (it does not run under the rail as in tv-material3).
16. **Back with nothing focusable in the content.** (§3.8, user) *Decision:* consumed, the drawer stays open
    (AC-34). Back never exits the app from an open drawer.
17. **Back at the start destination.** (§3.8, user) *Decision:* the first Back closes the drawer, the second exits
    the app (AC-32; amends app-shells §7 decision 5). There is no "press again to exit" prompt.
18. **Close on select.** (§3.8, user) *Decision:* yes. Selecting a destination closes the drawer and focuses the new
    screen (AC-35); selecting the current one closes the drawer and restores focus (AC-36).
19. **`androidx.tv.material3` vs our own drawer.** (§3.8, user) *Decision:* our own `commonMain` drawer
    (comparison table in §3.8): no new dependency, no per-frame relayout, Desktop tests keep working.
