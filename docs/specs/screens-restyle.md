# Spec: screens-restyle

Task `screens-restyle` (P2) from the design-concept review ("Ember Sunset (StreamPulse)", §2.3 and §4 "P2 —
остальные экраны"). It restyles the screens that the concept has **no mockups** for, using only the tokens, focus
states and components of the P0–P1 tasks:

- `designsystem-v2` ([spec](designsystem-v2.md), merged in #55): semantic colour roles (`surfaceLow`, `surface`,
  `surfaceVariant`, `surfaceActive`, `onSurfaceMuted`, `outline`, `outlineStrong`, `scrim`, `error`, …), Manrope +
  Inter typography with `tabularNumbers()`, `shapes.pill`, `TelvyStrokes`, `telvyElevation`, `TelvyMotion` (with
  `reduced`), `TelvyStates`, focus states v2 (double ring, scale cap, `focusBleed`, state matrix), the detekt rules
  `HardcodedColor` and `InfiniteAnimation`;
- `cards-and-rows-restyle` ([spec](cards-and-rows-restyle.md), merged in #57): `VideoCard`/`PlaylistCard`/
  `ChannelCard`, `CardKind`, `SectionHeader`, `ContentRow`/`ContentGrid` with `skeleton`, `SkeletonCard`/
  `SkeletonRow`, `EmptyState(text, icon, actionLabel, onAction)`, `ErrorState` + `AppError.stateIcon`,
  `TelvyIconButton`, icons `ChevronRight`, `PlaylistPlay`, `Info`, `Error`, `WifiOff`, `Login`;
- `navigation-restyle` ([spec](navigation-restyle.md), merged in #56): icons in the navigation, selected = 3 dp
  `strokes.indicator` bar + gold label/icon, focused = ring + fill, the TV side menu as a 72 dp collapsed drawer that
  expands over the content while focused;
- `player-overlay-restyle` ([spec](player-overlay-restyle.md), merged in #58) is a sibling, not a dependency: it
  builds internal side panel / bottom sheet / toast in `:feature:player-ui` and promotes them in this task (its §7
  decision 4; here §3.1 and §7 decision 6, which moves the shared location to `:core:ui`). It also adds
  `TelvyIcon.Check`;
- `tv-home-hero` ([spec](tv-home-hero.md), merged in #60): `FocusMemory` stays public with unchanged behaviour, which
  the Settings, Library and Channel restore rules here rely on.

No new mockups are drawn and no new tokens are defined here. Where this spec names a token, it uses the
`designsystem-v2` name; where it names a component, it uses the P1 name (§6, §7 decisions 1–3). Existing screen ACs
(features-public, library, settings-feature, auth, voice-search, remote-control, updater) and every focus rule stay
valid. Security-relevant UI (the remote pairing prompt, the sign-in code and QR, password fields, third-party
privacy descriptions) keeps its security ACs unchanged.

Status: **accepted**. The user accepted all proposals; decisions are in §7. The implementation PRs must reference the `AC-n` IDs below in test names or KDoc and in their
descriptions.

## 1. Goal

Make the remaining screens look like one product with the restyled Home, cards, navigation and player, without
changing what they do:

| Area | Module | Change |
|---|---|---|
| Shared dialog, sheet, notice | `:core:ui` | New `TelvyDialog`, `TelvySheet`, `TelvyNotice` (§3.1). Replace the ad-hoc modal layers (settings overlay and confirmation pane, library in-place clear confirmation, remote pairing prompt card) with one look and one focus contract; `TelvySheet` follows the player menu panel's placement rules so `player-overlay-restyle` can adopt it. |
| Settings building blocks | `:core:ui` | `TelvySwitch`, `TelvyRadio`, `TelvyToggleRow`, `TelvyRadioRow`, `TelvyChoiceRow`, `TelvyActionRow`, `TelvyRowNote`, `TelvyDisclosureRow` (§3.2; section titles reuse P1 `SectionHeader`). Moved out of `:feature:settings` because `:feature:remote` renders settings rows too (remote-control §3.11). |
| Tabs | `:core:ui` | `TelvyTabs` (§3.3): one selected-vs-focused tab look for Channel and Library. |
| Settings | `:feature:settings` | Uses §3.1–§3.2; sections, radio choice lists, destructive confirmations, segment categories behind a disclosure (§3.5). |
| Search | `:feature:search` | Restyled full-screen search page: large field, mic as `TelvyIconButton`, suggestion/history rows with icons, listening panel (§3.6). |
| Channel, Playlist | `:feature:channel`, `:feature:playlist` | Header restyle, `TelvyTabs`, P1 cards, skeletons, empty/error states (§3.7). |
| Library | `:feature:library` | `TelvyTabs` for sections, P1 empty/error/prompt states, clear-history confirmation as `TelvyDialog` (§3.8). |
| Sign-in | `:feature:auth` | Big, never-truncated user code with **Copy code**, QR on a white plate (still black on white with the 4-module quiet zone), countdown and connection hint as `TelvyNotice` (§3.9). |
| Remote pairing prompt | `:feature:remote` | Rebuilt on `TelvyDialog`; default focus stays on **Deny**; the spoofing warning becomes a `TelvyNotice(Warning)` (§3.10). Settings content uses §3.2 rows. |
| Update banner | `:feature:update` | Rebuilt on `TelvyNotice`; still non-modal and never focused (§3.11). |

### 1.1 Implementation PRs

The spec is large, so the implementation is split into three PRs. Each PR lists the ACs it implements; an AC that
touches several PRs is implemented in the first one and must stay green afterwards.

| PR | Content | ACs |
|---|---|---|
| **S1** — shared components + Settings | §3.1–§3.4 in `:core:ui`, Settings restyle (§3.5), remote settings content rows (§3.10, last bullet) | AC-1…AC-24, AC-55, AC-60…AC-64 (for S1 modules) |
| **S2** — Search, Channel, Playlist | §3.6, §3.7 | AC-25…AC-40, AC-60…AC-64 (for S2 modules) |
| **S3** — Library, Sign-in, Remote prompt, Update banner | §3.8–§3.11 | AC-41…AC-54, AC-56…AC-59, AC-60…AC-64 (for S3 modules) |

S2 and S3 depend on S1 and can be developed in parallel after it. S1 depends on `designsystem-v2` and
`cards-and-rows-restyle` (for `SectionHeader` and icons); S2 and S3 also use more of `cards-and-rows-restyle` (and S2 on `navigation-restyle` for the TV Search layout); PR-R2 (#54) is already merged (§6).

## 2. Out of scope

- New mockups, new tokens, new colours, new typography roles, new focus visuals. Everything comes from
  `designsystem-v2`; if a needed role is missing there, it is added to that spec, not here (§7 decision 1).
- Cards, badges, skeletons, `EmptyState`/`ErrorState` visuals, `TelvyIconButton`, `ContentRow`/`ContentGrid`
  (cards-and-rows-restyle); top-level navigation, the TV side menu, the phone bottom bar (navigation-restyle); Home and
  the TV hero (`tv-home-hero`); the player overlay, player menus, SponsorBlock toast, Up next
  (`player-overlay-restyle`). Switching the player menu to the shared `TelvySheet` is an optional follow-up (Open
  question 6).
- Video details screen, `UpdateScreen` layout, `LicensesScreen` layout, `RemoteLinkCodeScreen` layout: they inherit
  token and component changes automatically and get no layout change here.
- Behaviour changes: no new settings, no new search features, no on-screen keyboard (TV keeps the system IME,
  features-public §3.5), no new navigation routes, no change to what any button does.
- Light theme (design review question 2; decided in `designsystem-v2`).
- A platform `Dialog`/`Popup` window (Android `Dialog`, Compose `DialogWindow`): all modal layers stay in-composition
  (§3.1, §7 decision 4).
- Material 3 / `tv-material` (designsystem §7 decision 1 stands).
- Strings: only the new keys listed in §3.12; no copy rewrite of existing strings.

## 3. Public interfaces

Signatures are normative for names and semantics. Minor shape changes (extra default parameters, helpers) are
allowed if this spec is updated in the same PR. All new APIs are `commonMain`, package `tv.telvy.core.ui.component`
in `:core:ui` (it already depends on `:core:designsystem` and owns `TelvyIcon`, which these components need for the
chevron, check and warning glyphs). `:core:designsystem` is not changed by this task.

Common rules for every component in §3.1–§3.3:

- **Tokens only.** Colours, shapes, strokes, spacing, typography and motion come from `TelvyTheme.*`
  (designsystem-v2). The designsystem-v2 `HardcodedColor` detekt rule applies; in addition the restyled screens use
  no `Color.Black`/`Color.White` except in `QrCodeImage` (§3.9, AC-60). No literal `dp` other than the structural
  sizes named in this spec.
- **Text on level 3.** Dialogs and sheets sit on `surfaceActive`; text there uses `onSurface` / `onSurfaceVariant` /
  `error` only — never `onSurfaceMuted` (a disallowed pair in designsystem-v2 §3.2.3).
- **Focus.** Every focus target uses `focusHighlight` v2 (double ring outside the bounds, scale capped by
  `FocusMaxScaleGrowth`, draw phase only) and the designsystem-v2 state matrix: default / hovered / focused / pressed
  / selected / focused+selected / disabled. Scrollable containers of focus targets (settings panes, sheets, search
  entries, tab rows) apply `focusBleed` with the matching `contentPadding` (designsystem-v2 §3.7). The focus visual
  never changes layout, so `dpadFocusGroup` restore, `FocusMemory` and `PaneController` keep working (designsystem
  AC-10, settings AC-45).
- **Selected ≠ focused** (designsystem-v2 rule: selection never shown with the ring, focus never with the `primary`
  fill). For rows and tabs selection is shown by the radio dot, the switch thumb, or the tab indicator; the current
  settings "selected = `primary` fill" (`SettingsActionRow(selected)`) is removed. `TelvyChip` keeps its v2 selected
  fill.
- **Disabled.** Not focusable on TV, not clickable, `disabled()` semantics, `states.disabledAlpha` (settings AC-52
  semantics unchanged).
- **Tones.** designsystem-v2 has no separate warning colour. `TelvyTone.Warning` and `Error` both use the `error` role
  for icon and text and differ by icon (`Warning` vs `Error`); `Info` uses `onSurfaceVariant` with the `Info` icon;
  `Neutral` has no icon (§7 decision 1).
- **Input mode.** Focus visuals appear only in `InputMode.Remote` (designsystem AC-15 rule, unchanged by v2); hover and
  press use `TelvyIndication`.
- **Minimum targets.** Every focus target is at least 48 dp high on Phone/Desktop and 56 dp on TV (structural sizes).

### 3.1 Dialog, sheet and notice

```kotlin
/** Visual weight of a dialog action or notice (colours: see "Tones" above). */
public enum class TelvyTone { Neutral, Info, Warning, Error }

/**
 * In-composition modal layer that fills its parent: `colors.scrim` over the parent and a centred container
 * (`telvyElevation(Level3, shapes.large)`, max width 560 dp, TV 640 dp, title in `titleLarge`). It
 *  - traps D-pad focus in all four directions (`dpadFocusTrap`), stops pointer input from reaching the content below,
 *  - requests focus on [defaultFocus] when it appears (the caller chooses the target; there is no implicit default,
 *    so a confirm/approve action is never focused by accident),
 *  - **keeps focus** while shown: if the dialog subtree loses focus (e.g. the screen below, such as the player overlay,
 *    calls `requestFocus`), it requests [defaultFocus] again on the next frame,
 *  - **blocks keys**: in its `onKeyEvent` (after its children) it consumes every key event except the four D-pad/arrow
 *    moves, which bubble to the root `dpadNavigation` and are trapped; so no other key (media keys, letters, Enter
 *    not handled by a child, the search/voice keys) reaches anything outside the dialog through the dialog's
 *    ancestors, and an unconsumed key never falls through to the platform (Android `Activity.onKeyUp` /
 *    `onSearchRequested`). Global handlers that see keys before the dialog do nothing while it is shown
 *    (`LocalModalOpen`, note below),
 *  - handles Back/Escape: always consumed; before [inputGuard] has elapsed since the dialog appeared, Back does
 *    **nothing**; after it, [onDismissRequest] is called on KeyUp when [dismissOnBack] is true (a held Back acts once),
 *  - calls [onUserInput] for every key event (preview) and pointer event inside it (used to restart inactivity
 *    timeouts),
 *  - exposes `paneTitle = title` and `isTraversalGroup` semantics; the title is a `heading()`.
 * [notice] is shown between the body and the actions and is never truncated.
 */
@Composable
public fun TelvyDialog(
    title: String,
    defaultFocus: FocusRequester,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    dismissOnBack: Boolean = true,
    inputGuard: Duration = Duration.ZERO,
    onUserInput: (() -> Unit)? = null,
    notice: (@Composable () -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit = {},
    alwaysOnTop: Boolean = false, // S3 addition: registers as an `alwaysOnTop` layer of the modal stack (only the
                                  // remote pairing prompt, §3.10)
    actions: @Composable RowScope.() -> Unit,
)

/** Button pair for dialogs: [dismiss] first in reading/focus order, then [confirm]. [dismiss] is always
 *  `TelvyButton(Secondary)`. [confirm] is `TelvyButton(Primary)` for Neutral/Info; for Error it is `TelvyButton(Secondary)`
 *  with the label in the `error` role (designsystem-v2 has no destructive style); for Warning it is a plain
 *  `TelvyButton(Secondary)` identical in style to [dismiss]. So a destructive or security-sensitive confirm is never
 *  the filled gold button, and a Warning confirm is never emphasised over [dismiss] (pairing prompt, §3.10). */
@Composable
public fun RowScope.TelvyDialogActions(
    dismissLabel: String, onDismiss: () -> Unit, dismissModifier: Modifier,
    confirmLabel: String, onConfirm: () -> Unit, confirmModifier: Modifier,
    confirmTone: TelvyTone = TelvyTone.Neutral,
    confirmEnabled: Boolean = true,
    dismissEnabled: Boolean = true,   // continue-watching PR-C2: both buttons disabled while a removal runs
)

public enum class TelvySheetPlacement { SidePanel, BottomSheet }

/** Phone with Compact width → BottomSheet; everything else (TV, Desktop, Phone Medium/Expanded) → SidePanel. */
public fun AdaptiveInfo.sheetPlacement(): TelvySheetPlacement

/**
 * Non-full-screen modal panel inside a [BoxScope], geometry aligned with the player menu of player-overlay-restyle
 * §3.7: a side panel at the end edge (width 360 dp, full height inside the overscan `contentPadding`, `shapes.large`;
 * amended for TV in §3.1a: flush with the screen edge, the overscan inside the panel)
 * or a bottom sheet (full width, top corners `shapes.large`, max 60 % of the height, a non-interactive 32×4 dp handle
 * in `outlineStrong`); both `telvyElevation(Level3)`. [scrim] draws `colors.scrim` over the rest of the parent (off
 * for panels over video). Same focus, Back and pointer rules as [TelvyDialog]; [defaultFocus] is required for the same
 * reason. Scrolls vertically (`focusBleed(vertical = true)`); the focused child is brought into view.
 * [contentPadding] (S1 addition) is the overscan inset of the panel; a parent already inside it (a settings pane)
 * passes zero so the panel is not inset twice. [modifier] applies to the panel.
 */
@Composable
public fun BoxScope.TelvySheet(
    title: String?,
    defaultFocus: FocusRequester,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    placement: TelvySheetPlacement = LocalAdaptiveInfo.current.sheetPlacement(),
    scrim: Boolean = true,
    contentPadding: PaddingValues = LocalAdaptiveInfo.current.contentPadding,
    content: @Composable ColumnScope.() -> Unit,
)

/**
 * Non-modal, inline message block: tone icon (decorative), text (never truncated, `maxLines` unbounded), optional
 * actions. It is not a focus target itself; its actions are. It never requests focus. [liveRegion] makes it a polite
 * live region (used for transient messages).
 */
@Composable
public fun TelvyNotice(
    text: String,
    modifier: Modifier = Modifier,
    tone: TelvyTone = TelvyTone.Info,
    icon: TelvyIcon? = null,            // null = the tone's default icon (Info/Warning/Error; none for Neutral)
    liveRegion: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
)
```

`TelvySheet` uses the same container (`telvyElevation(Level3)`) and the same focus-retention, key-blocking and Back
rules (without `inputGuard`).

`LocalModalOpen` (`:core:ui`; an ordered **modal stack** provided by `TelvyApp`): each shown
`TelvyDialog`/`TelvySheet` registers in it while composed. Shape (S1, after review of #67):
`public class ModalStack { val count: Int; val isOpen: Boolean; fun isTop(layer: ModalLayerToken): Boolean;
fun handleBack(): Boolean; fun guardKey(event: KeyEvent): Boolean; fun focusTop(): Boolean; companion object { val Default } }`
(`handleBack`: S3, see "Platform Back" below; `guardKey`/`focusTop`: 0.1.1, see "Focus outside the top layer"), `LocalModalOpen: ProvidableCompositionLocal<ModalStack>` (default
`ModalStack.Default`) and `@Composable fun rememberModalLayer(alwaysOnTop: Boolean = false): ModalLayerToken`.
**Only the top layer** requests `defaultFocus` (on appearing, on losing focus, and again when the layers above it
close); a lower layer never reclaims, so stacked layers cannot take focus from each other (no focus livelock), and keys
reach only the top layer because focus stays there. The top is the last `alwaysOnTop` layer, else the last one opened.
`RemotePairingPrompt` registers with `alwaysOnTop = true` (S3: through `TelvyDialog(alwaysOnTop = true)`, an extra
default parameter, since the prompt lives in `:feature:remote` and an `internal` flag of `:core:ui` is not visible
there), so it stays above every dialog or sheet whenever it appeared (§3.10 layering). Today's root key handlers of `:app:shared` (the `TelvyApp` root `onKeyEvent`, i.e.
`EscapeToBack`, and `SearchKeysToVoice`) are `onKeyEvent` ancestors, so the dialog's consumption already stops them;
additionally they, and any global `onPreviewKeyEvent` handler added later, return `false` without acting while the
stack is open (defence in depth, AC-3a).
**Focus outside the top layer (0.1.1, the pairing-prompt focus escape).** A layer re-requests focus only when it
*loses* it, so a layer that never got focus (its own request did not land) or whose focus went to the app root kept
none: the app root's fallback parked focus on the root, and its D-pad safety net sent the next D-pad key into the
NavHost content (on "Link with TV code", the Back button just below the pairing prompt), where OK clicked it. Two rules
close this for every layer (`TelvyDialog`, `TelvySheet`, `ItemMenu`, the account picker): `TelvyApp`'s outermost key
observer (after the Back press tracker) calls `ModalStack.guardKey`. While a layer is shown and focus is outside the
top layer, every key is consumed, a KeyDown moves focus to the layer's `defaultFocus` (else its first focusable), and
Back/Escape acts as the layer's own Back key (KeyUp of a KeyDown seen there, `inputGuard` and `dismissOnBack`
apply). The root fallback calls `ModalStack.focusTop()` first and focuses the root only when no layer is shown.
When a layer closes, focus goes back to the screen below by its own rules; if it is left on nothing, the app root's
fallback and its D-pad safety net apply (navigation-restyle §3.7). The modal key rules never consume D-pad moves, so
the safety net is reachable whenever no layer is shown.

**Platform Back (S3, review of #69).** On Android 16+ an app with targetSdk ≥ 36 no longer receives `KEYCODE_BACK`
as a key event: the TV remote's Back, like the gesture, goes only to `OnBackPressedDispatcher`; on phones in touch mode
the dialog holds no focus, so an unconsumed Back key also ends there. The key rules above therefore do not cover it,
and the NavHost's back handler would pop the screen **below** the modal. So each shown layer registers its
guard-aware Back action on its token (nothing before its `inputGuard` has elapsed since it appeared, else
`onDismissRequest` if `dismissOnBack`), and `ModalStack.handleBack()` routes a platform Back to the **top** layer
(consumed whenever a layer is shown; `false` when none is). `TelvyApp` (`:app:shared`, Android) composes an
`androidx.activity.compose.BackHandler` after the NavHost **only while the stack is open**, so its dispatcher
callback is registered last and wins over the NavHost's; it calls `handleBack()`. Desktop has no platform Back
(`Esc` is a key event). No dependency is added to `:core:ui` (AC-63); `:app:shared` uses `activity-compose`
(already a dependency of `:app:android`). Tested with Robolectric through `OnBackPressedDispatcher`
(`ModalBackDispatcherTest`).

**Screen Back steps (Android 16+ audit, after #69).** The same platform path bypassed every screen-level Back rule
built on key events: the player's Back order (features-public §3.7.4), the voice panel (voice-search §3.2), the
Settings TV pane and the license text (settings-feature §3.3/§3.8); the NavHost popped the route instead. `:core:ui`
adds `public class ScreenBackHandlers { val isActive: Boolean; fun handleBack(): Boolean; companion object { val
Default } }`, `LocalScreenBack` (provided by `TelvyApp` next to `LocalModalOpen`) and `@Composable fun
ScreenBackHandler(enabled: Boolean = true, onBack: () -> Unit)`: a screen registers the **same** action as its
Back/`Esc` key handler, enabled only while that step exists (menu open, overlay shown, panel shown, pane focused,
text open). A handler is active only while it is enabled **and** its `LocalLifecycleOwner` (the NavHost entry) is
at least `STARTED` (a covered entry is `CREATED`), so a covered screen never takes Back; `handleBack()` runs the last registered active one. The
Android platform back handler of `TelvyApp` (`PlatformBackHandler`, formerly `ModalBackHandler`) is composed after
the NavHost while the modal stack is open **or** a screen step is active, and calls `ModalStack.handleBack()` first,
then `ScreenBackHandlers.handleBack()`; only when neither applies does the NavHost pop. So modals keep top priority
(the pairing prompt above everything, its 1 s guard included) and a screen step never runs while a modal is shown.
The key handlers stay unchanged for Desktop and Android before 16 (they consume Back, so a step never runs twice).
`:core:ui` gains no declared dependency (`lifecycle-runtime-compose` already comes with Compose UI; AC-63). Tested
through `OnBackPressedDispatcher` with Robolectric per screen (`PlayerDispatcherBackTest`,
`SearchDispatcherBackTest`, `SettingsDispatcherBackTest`) and for the ordering in `ModalBackDispatcherTest`.

**One press, one step (double delivery).** On an Android 16 (API 36) TV emulator with focus in the app, a remote
Back still reaches the focused view as a `Back` KeyDown and KeyUp, and the platform back callback runs between them.
Acting on both took two steps per press (seen on `main` too: a NavHost pop by the callback, then `EscapeToBack`
popping again on the KeyUp, e.g. Channel → Video → Home). `TelvyApp` therefore observes every Back key press with
an outermost `onPreviewKeyEvent` (`BackPressTracker`, `:app:shared`): if the platform acted while the key was down
(its back handler ran, or the back stack changed), that press's KeyUp is consumed at the root before any key
handler sees it. A KeyDown is never consumed there. Without a platform callback during the press (Android before
16, where a consumed Back key never reaches the dispatcher; Desktop; phones in touch mode, which get no key events),
nothing changes.

`TelvyNotice` uses `telvyElevation(Level2)` (shadow
off on TV per v2), `shapes.medium`, tone icon 24 dp (TV 30 dp).

Motion: dialog and sheet enter with a fade (`motion.mediumMillis`, `decelerate`; the sheet also slides by
alpha/translation in `graphicsLayer`, never by layout) and snap when `motion.reduced` is true. *S1:* they leave
instantly — callers remove them from composition (`if (shown) TelvyDialog(…)`), so an exit fade would need the
caller to keep them composed; the `accelerate` exit is left to a later change if wanted. A dialog is fully
interactive from its first frame; the enter animation never delays focus.

### 3.1a TV spacing (amendment, TV spacing PR, user 2026-12-02)

From the approved TV spacing audit (measured on a 1920×1080 TV emulator against the Android TV layout guidelines).
Phone and desktop have no safe area and keep `spacing.l` between panes, so nothing moves there unless noted.

- **Safe area once** (designsystem-v2 §3.5a, app-shells §3.2a): every screen reads `safeContentPadding` once. Settings,
  Playlist, Channel, Sign-in, Update and Licenses used to add `AdaptiveInfo.contentPadding` inside the already padded
  shell (96dp × 54dp); they now apply it once. Scrolling panes (Settings pane, Playlist header and items, Channel and
  Library grids, Search lists and results, Home rows) reach the screen edges with it as `contentPadding`; titles, tabs,
  chips and the search field are padded. Sign-in, Update and Licenses (forms and text, no cards) pad their content with
  it.
- **Pane gap** `paneGap()`: TV = the 40dp card gutter (≥ `FocusGlowBleed` 35dp, so a focused card's glow never crosses
  into the other pane), `spacing.l` elsewhere. Used by Search, Settings and Playlist (was 24dp on TV).
- **Side sheet (TV):** `TelvySheet`'s SidePanel is flush with the screen's end edge at full height, rounded only at
  its start corners (like the Google TV system panels); the safe area moves **inside** the panel: content 27dp from
  the top/bottom and 48dp from the end edge, `spacing.l` (24dp) from the start; the panel is 360dp + 48dp wide, so the
  content keeps its width. (It floated 48/27dp off the edges and the title sat 12dp below its top.) A parent pane that
  already reaches the screen edges (Settings) keeps the default `contentPadding`. Desktop/phone: geometry unchanged.
- **Search (TV):** `EntriesWidth` 320 → 280dp and the results grid edge to edge (end and bottom) give two result
  columns in the 888dp content area (it was one 448dp column).
- **Library:** `spacing.m` (16dp) between the Clear history action row and the grid (it touched the cards).

### 3.2 Settings rows and selection controls

The rows replace `RowSurface`, `SettingsToggleRow`, `SettingsChoiceRow`, `SettingsActionRow`, `SettingsNote`,
`SettingsSubheading` of `:feature:settings` (settings-feature §3.5 "internal building blocks"). `SettingsPasswordField`
stays in `:feature:settings` (only its decoration is restyled). Semantics are unchanged from settings AC-48.

```kotlin
/** Visual switch (track 40×24 dp, TV 50×30 dp; `shapes.pill`), not a focus target: the row is. On: track `primary`,
 *  thumb `onPrimary` at the end. Off: track `surfaceVariant` + `outlineStrong` hairline, thumb `onSurfaceVariant` at
 *  the start. The thumb position, not only colour, shows the state. Thumb movement is a draw-phase animation
 *  (`motion.fastMillis`), snapped when `motion.reduced`. */
@Composable public fun TelvySwitch(checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true)

/** Visual radio (20 dp, TV 25 dp), not a focus target. Selected: `primary` ring + `primary` dot; unselected:
 *  `onSurfaceVariant` ring, no dot. */
@Composable public fun TelvyRadio(selected: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true)

/** One focus target, `Role.Switch`, `stateDescription` On/Off, trailing [TelvySwitch]. */
@Composable public fun TelvyToggleRow(
    label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier,
    description: String? = null, enabled: Boolean = true,
)

/** One focus target, `Role.RadioButton`, `selected` semantics, leading [TelvyRadio]. Used by choice lists and the
 *  Language section. */
@Composable public fun TelvyRadioRow(
    label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    description: String? = null, enabled: Boolean = true,
)

/** One focus target, `Role.Button`, `stateDescription` = [value]; trailing value text + chevron icon. */
@Composable public fun TelvyChoiceRow(
    label: String, value: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    description: String? = null, enabled: Boolean = true,
)

/** One focus target, `Role.Button`. [tone] Error = destructive label colour (sign out, clear, reset). */
@Composable public fun TelvyActionRow(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier, description: String? = null,
    enabled: Boolean = true, tone: TelvyTone = TelvyTone.Neutral, leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    selected: Boolean = false, // S1 addition: navigation-style selection of the §3.5 section list (indicator bar +
                               // `primary` label + `selected` semantics; never a fill)
)

/** Non-focusable description/attribution text inside a pane (designsystem-v2 muted text role). */
@Composable public fun TelvyRowNote(text: String, modifier: Modifier = Modifier)
// Colour: `onSurfaceMuted` on panes (`background`/`surface`); inside a TelvySheet or TelvyDialog (`surfaceActive`,
// where `onSurfaceMuted` is a disallowed pair) it uses `onSurfaceVariant` (read from a local the containers provide).

/**
 * One focus target that shows/hides a group of rows below it: `Role.Button`, `stateDescription` Expanded/Collapsed,
 * trailing chevron rotated when expanded (draw-phase). [content] is composed only while expanded and indented by
 * `spacing.l`. Collapsing while focus is inside the group moves focus to this row.
 */
@Composable public fun TelvyDisclosureRow(
    label: String, expanded: Boolean, onExpandedChange: (Boolean) -> Unit, modifier: Modifier = Modifier,
    description: String? = null, enabled: Boolean = true, content: @Composable ColumnScope.() -> Unit,
)
```

Rows: `telvyElevation(Level1, shapes.medium)` (`surface` + `outline` hairline), padding `spacing.m`×`spacing.s`, label
`titleMedium`, description `bodyMedium` in `onSurfaceVariant`, choice value `labelLarge` in `onSurfaceVariant`.
`focusHighlight(shapes.medium)` with the default scale (the v2 cap keeps full-width rows within `FocusBleed`).

### 3.3 Tabs

```kotlin
/**
 * Horizontal tab row: a `dpadFocusGroup(restoreFocus = true)`, horizontally scrollable when it overflows. Each tab is
 * a focus target with `Role.Tab` and `selected` semantics. Selection happens on Enter/click only, never on focus
 * (library §3.6 rule, now shared). Each tab: `shapes.pill`, `labelLarge`, no fill. Selected = `primary` text +
 * a `strokes.indicator` bar in `primary` under the label (the navigation-restyle selected treatment); unselected =
 * `onSurfaceVariant` text; focused = the v2 ring. When [focusSelectedOnStart] is true, the selected tab gets `initialFocus`. [trailing] (e.g. a refresh
 * `TelvyIconButton`) is part of the same focus group, after the last tab.
 */
@Composable
public fun <T> TelvyTabs(
    tabs: List<T>,
    selected: T?,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    tabModifier: (T) -> Modifier = { Modifier },
    focusSelectedOnStart: Boolean = false,
    trailing: (@Composable RowScope.() -> Unit)? = null,
)
```

### 3.4 Icons (`:core:ui` `TelvyIcon`, additive)

New (exactly four): `Warning`, `ContentCopy`, `SystemUpdate`, `Refresh` — Material Symbols Outlined path data
(`warning`, `content_copy`, `system_update`, `refresh`; Apache-2.0, already attributed in `NOTICE`).

Reused, not redefined: `Play` (Material `play_arrow`), `History`, `Close`, `Search`, `Mic` (on main);
`ChevronRight`, `Info`, `Error`, `Login`, `WifiOff` (cards-and-rows-restyle #57); `Check` (player-overlay-restyle
#58; added by its implementation PR #65, together with `ArrowBack`).

### 3.5 Settings (`:feature:settings`, S1)

Layout (settings-feature §3.5 table) is unchanged: two panes on TV/Desktop/Phone expanded, a list on Phone compact.

- **Section list** (left pane): each section is a `TelvyActionRow` with a leading section icon where available; the
  selected section shows a `strokes.indicator` bar in `primary` at its start edge and `primary` text (it follows focus on TV, as today), distinct from the
  focus ring of the pane's focused row once focus moves right.
- **Rows:** every row is a §3.2 row; tags (`SettingsTags.*`, `paneRow` IDs) are kept.
- **Sections and groups:** sub-headings become the P1 `SectionHeader(title)` (no `onShowAll`; a heading, not
  focusable); the Privacy sub-options keep their indent and the
  AC-52 disabled behaviour.
- **Choice lists:** `ChoiceList` becomes a list of `TelvyRadioRow`s inside `TelvySheet` (SidePanel inside the right
  pane on TV/Desktop/Phone expanded, BottomSheet on Phone compact). Initial focus stays on the selected option (or the
  first). Back closes it and restores focus to the opening row (AC-45, `PaneController`).
- **Language section:** System / English / Русский become `TelvyRadioRow`s (the active one `selected`).
- **Confirmations:** `ConfirmationPane` becomes `TelvyDialog` (inside the pane area on two-pane layouts, full screen on
  Phone compact) with `TelvyDialogActions`: **Cancel** is `defaultFocus` (unchanged), confirm uses `TelvyTone.Error`
  for Sign out, Clear search history, Clear crash logs, Reset settings, Reset categories, Reset pairing, and Neutral
  for Apply import.
- **Segment categories:** the 8 category rows and "Reset categories" move under one `TelvyDisclosureRow` "Segment
  categories", **expanded on entry** (state not persisted; §7 decision 5), so every row settings AC-52/AC-53 checks
  is composed without user action. The disclosure row itself stays enabled while SponsorBlock is off; the rows inside
  are shown disabled exactly as AC-52 requires.
- **Messages:** `MessageBar` becomes `TelvyNotice(liveRegion = true)` (Info, or Error for failures), same 5 s timeout.
- **Privacy descriptions** (third-party §3.7 strings, attributions, the BotGuard and watch-history descriptions) are
  always visible row descriptions/notes; they are never placed inside a collapsed disclosure.
- **Password fields:** restyled decoration only (`surfaceLow` fill, `outline` hairline, `focusRing` border when focused, as the search field); masking, no autofill, label-only
  semantics and clearing rules are unchanged.

### 3.6 Search (`:feature:search`, S2)

Search is already a dedicated full-screen page (not a header field), which is what the TV concept lacks. The restyle
keeps that and the §3.9 adaptive structure of features-public:

- **Field:** height 56 dp on TV, 48 dp elsewhere; `surfaceLow` fill, `outline` hairline, `shapes.pill`, leading search
  icon and placeholder in `onSurfaceMuted`, text `bodyLarge`, caret `primary`. Focused: the border becomes
  `focusRing` at `strokes.focusRing` width in **every** input mode (a text field shows focus for touch and mouse too;
  this replaces today's `primary` 2 dp border so focus is not shown with the selection colour). In Remote mode the
  field additionally gets the v2 `focusHighlight` ring with `focusedScale = 1f`. The forwarding of Down/Right in `onPreviewKeyEvent` and the focus
  properties are unchanged (features-public §3.5 exception, voice-search §3.2).
- **Mic:** `MicButton` becomes a `TelvyIconButton` (cards-and-rows) with `TelvyIcon.Mic`, same tag, same
  `contentDescription`, still at the end of the field row and reachable with Right on TV.
- **Listening panel:** `VoicePanel` is a `TelvyNotice`-styled surface (Info tone; Warning for `PermissionBlocked`;
  Error for `Failed`) with the level indicator as a pill bar in `primary`. The level animation is draw-phase
  only (no recomposition per level change). Buttons and their initial focus are unchanged.
- **Suggestions and history:** each entry is a `TelvyActionRow` with a leading `History` (history) or `Search`
  (suggestion) icon; a history entry's remove action is a `TelvyIconButton(Close)` in `trailing`, a separate focus
  target to the right (same tag `SearchTags.remove`). "Clear history" is a `TelvyActionRow(tone = Error)`.
- **Filters:** `TelvyChip` (restyled by designsystem-v2, pill, selected = gold fill per the concept).
- **Results:** P1 cards in `ContentGrid` (loading = its skeleton cells, `skeleton = CardKind.Video`); "no results" =
  `EmptyState(icon = TelvyIcon.Search)`; error = `ErrorState` (cards-and-rows).
- **Correction:** a `TelvyNotice(Info)` with the correction as its action (same tag, same behaviour).
- **TV:** the entries column is `EntriesWidth = 280.dp` (*amended, §3.1a*; was 320dp, which left room for only one
  448dp result column). With navigation-restyle's 72 dp collapsed drawer the search page gets the full content width
  minus 72 dp; no chrome is hidden (§7 decision 7).

### 3.7 Channel and Playlist (`:feature:channel`, `:feature:playlist`, S2)

- **Channel header:** banner image (aspect ratio unchanged), with a bottom gradient into the background colour (one
  `Brush.verticalGradient`, no blur); avatar as a circle with an outline; name `headlineMedium`-role, subscriber count
  and handle in `onSurfaceMuted` (`TelvyFormat`). Description stays plain text, `maxLines = 2`.
- **Channel tabs:** `TabChips` becomes `TelvyTabs` (selection on Enter/click, not focus — a behaviour alignment with
  Library; AC-44's "tab chips are a `dpadFocusGroup`" still holds). Tags `ChannelTags.tab(tab)` kept via
  `tabModifier`.
- **Collapsing header** (*amendment*, Channel bugfix): on a 1080p TV (960×540dp at density 2, 888dp wide next to
  the rail) the fixed header (banner, avatar, name, meta, description ≈ 229dp) plus the tabs left a 196dp grid for
  238dp cards, so the only line was cut at the bottom. The header and tabs are now one `CollapsingChrome`
  (`scrollerChrome()`, above the grid as before) that collapses to a **compact bar**: a 40dp outlined avatar and the
  name (`titleMedium`, one line), with the tabs pinned. TV, Desktop and Phone expanded put the bar and the tabs on
  one line (the compact identity takes ≤ 40% of the width; the tabs slide right next to it); Phone compact stacks
  the bar above the tabs. The full header slides up under a clip at the chrome's top edge and fades out; the compact
  identity fades in (it has no semantics; the full header keeps them). The gap above the grid goes from `spacing.m`
  to `spacing.s`.
  - *TV:* collapsed while focus is in the grid (set when the grid gains focus, cleared when the tabs do; leaving to
    the rail keeps it) or while the grid is scrolled from its top; expanded when focus is back on the tabs (the
    pivot keeps line 1 at scroll 0). Because the grid sits below the chrome, the pivot keep-out is the collapsed
    height without any extra wiring: the focused line is pinned at the grid top (91dp on the 1080p TV) and never
    under the chrome; the glow and the 1.04 focus scale may reach into the 8dp gap and pass under the chrome (S7).
    *Fit:* two full 238dp lines plus the 40dp gutter (516dp) cannot fit a 540dp screen with any chrome, so on the
    1080p TV the focused line is fully visible and the next line's thumbnails show below it; at larger dp heights
    (the 1920×1080dp test window) two full lines are visible.
  - *Phone / Desktop:* standard exit-until-collapsed nested scroll (drags and the wheel collapse the header before the
    grid scrolls, and expand it once the grid is back at its top); scrolls that bypass nested scroll (keyboard
    bring-into-view, restored positions) collapse it when the grid leaves its top and expand it on return.
  - While a pointer is down, changes wait for its release, so a clicked tab or card does not move under the pointer.
  - *Performance (tv-performance):* one `fraction` (saved across navigation) read only in the chrome's measure/place
    and the gap's measure; the grid is re-measured each animation frame (`motion.mediumMillis`, `standard`) but its
    items are not recomposed. `ContentGrid` gained an optional `gridState` so the screen can observe the scroll.
  - Focus, Back and initial focus on the selected tab are unchanged; the empty-tab and no-tabs layouts keep the
    static header.
- **Playlist header:** thumbnail `shapes.medium`, title, owner row (focusable, `Role.Button`, same tag), item count in
  `onSurfaceMuted`, **Play all** as `TelvyButton(Primary)` (pill) with a leading `Play` icon (keeps
  `initialFocus` on TV/Desktop).
- **Playlist items:** P1 `VideoCard` in the current list layout (cards-and-rows defines no list-card variant; Open
  question 3); the 1-based position number is shown before each card in `onSurfaceMuted` with
  `labelLarge.tabularNumbers()`.
- **Loading:** channel tab grids use `ContentGrid(skeleton = CardKind.Video/Playlist)`; playlist items use
  `SkeletonCard(CardKind.Video)` in the item slots; headers show a static `surfaceVariant` placeholder with the
  header's bounds (no animation). Real content replaces placeholders in the same slots, so focus restore by geometry
  does not jump. **Errors:** `ErrorState` with Retry (header failure full-area, tab failure inline as today).

*S2 implementation notes (no public API change):* the playlist owner keeps the Secondary pill `TelvyButton`
(focusable, `Role.Button`, same tag, one line with ellipsis) as its "owner row", because the header column is
narrow and a §3.2 row would wrap the name; the position column is as wide as four tabular digits so every card in
the grid keeps the same width; while the header loads, six placeholder slots hold a `SkeletonCard` each (only the
first has the progress semantics). Search: the history/suggestion headings are the P1 `SectionHeader`; the
correction notice's action is labelled with the corrected text; the voice level bar is drawn on an `outlineStrong`
track of height `spacing.xs` next to the panel buttons (inside the notice's actions row).

### 3.8 Library (`:feature:library`, S3)

- **Sections:** the chip row becomes `TelvyTabs(focusSelectedOnStart = TV/Desktop)` with the **Refresh** action as a
  trailing `TelvyIconButton(Refresh)` (same tag `LibraryTags.REFRESH`, same `contentDescription` from `action_refresh`).
  All library §3.6 focus rules are unchanged (selection on Enter, Down into the channel row or grid, Up back to the
  selected tab).
- **Header:** title, then the account name (with avatar if present) or the header **Sign in** button (Primary pill).
- **Prompt:** `SignInPrompt` renders through the P1 `EmptyState(icon = TelvyIcon.Login)` with the existing text and the Primary
  **Sign in** button (no button for `StorageUnavailable`).
- **Empty / error / loading:** P1 `EmptyState` (per-section `library_empty_*` texts), `ErrorState` with Retry, skeleton
  grid/row.
- **Clear history:** the in-place two-step confirmation becomes a `TelvyDialog` ("Clear history?") with
  `TelvyDialogActions(dismiss = Cancel, confirm = Clear, confirmTone = Error)`, default focus on **Cancel**. Tags
  `LibraryTags.CLEAR`, `CLEAR_CONFIRM`, `CLEAR_CANCEL` are kept; `LibraryViewModel` is unchanged. Closing the dialog
  returns focus to the **Clear history** button. (Library §3.5 "in place" wording is updated by S3.)

### 3.9 Sign-in (`:feature:auth`, S3)

Layout rules of auth §3.3 are unchanged (QR left / instructions right on Medium/Expanded, stacked on Compact; QR side
≥ 200 dp on TV, ≥ 160 dp elsewhere).

- **User code:** a dedicated code block on `telvyElevation(Level2, shapes.large)`. The code uses
  `displayLarge.tabularNumbers()` (Manrope 800, letter spacing 0 per designsystem-v2), `onSurface`, **one line, never
  truncated or ellipsized**: if it does not fit, the style steps down to `headlineMedium.tabularNumbers()` instead of
  clipping (§7 decision 8). The code's text semantics are exactly `userCode`.
- **Copy code:** a Secondary pill button with a leading `ContentCopy` icon directly under the code; it copies exactly
  `userCode` (auth AC-39a) and its label switches to "Copied" with a `Check` icon. Nothing else is copied; the device
  code never reaches the UI.
- **QR:** `QrCodeImage` is unchanged (it still paints its own white background, black modules and the 4-module quiet
  zone, independent of the theme, auth AC-34). It sits on a white plate that only adds margin **outside** the quiet
  zone; the plate may have rounded corners, the QR canvas itself is not clipped, tinted, given alpha, overlaid (no
  logo, no focus ring drawn over it) or scaled non-uniformly. The QR is not focusable.
- **Instructions and URL:** `bodyLarge`; the verification URL as plain text in `primary` (not a link on TV;
  **Open in browser** on Phone/Desktop unchanged).
- **Countdown:** `m:ss` in `labelLarge.tabularNumbers()`, `onSurfaceVariant`; under 60 s it uses `error`.
- **Connection problem:** `TelvyNotice(Warning)` below the countdown, same tag; the code stays visible.
- **Errors:** `ErrorState`/`EmptyState`-style blocks from cards-and-rows with the same buttons and texts.
- Buttons and initial focus (Cancel on TV) are unchanged.

### 3.10 Remote pairing prompt and remote settings (`:feature:remote`, S3)

`RemotePairingPrompt` keeps its signature and every behaviour of remote-control §3.8 (as merged in #54); only its
rendering moves to `TelvyDialog`. The three PR-R2 input guarantees are kept and are now provided by `TelvyDialog`
itself, so they cannot be lost by the restyle:

1. **Keys other than D-pad moves never reach the screen below** (e.g. the player's media keys): `TelvyDialog` key
   blocking + `LocalModalOpen` (§3.1). This replaces the prompt's private `promptInput` `onKeyEvent`.
2. **Focus taken by the screen below returns to the prompt** (Deny): `TelvyDialog` focus retention with
   `defaultFocus = deny`. This replaces the prompt's private `onFocusChanged` re-request.
3. **Back before the 1 s guard does nothing**: `inputGuard = PromptInputGuard` (1 s); after it Back calls
   `dismiss` on KeyUp, as today.

The 1 s guard on **Allow/Deny** activation stays in `RemotePairingPrompt` (its `armed`/`act` logic), and the 60 s
timeout keeps restarting on any input via `onUserInput`.

- `TelvyDialog(title = "Allow ‹name› to control Telvy?", defaultFocus = deny, onDismissRequest = dismiss,
  dismissOnBack = true, inputGuard = PromptInputGuard, onUserInput = { inputs++ }, …)`; the body text and Deny
  caption are unchanged. The device name is the already sanitized name, rendered as plain text in the
  primary text colour, never as markup.
- **Buttons:** `TelvyDialogActions(dismissLabel = Deny, confirmLabel = Allow, confirmTone = Warning)`: **Deny first**
  in reading and focus order and `defaultFocus`; **Allow** is never the Primary (filled) style and is not visually
  emphasised over Deny. Allow still needs a deliberate move and confirm, and confirms within the first 1 s are
  ignored (the guard stays in `RemotePairingPrompt`, not in `TelvyDialog`). The 60 s dismiss is unchanged.
- **Spoofing warning** (`claimsApprovedId`): `TelvyNotice(tone = Warning)` in the dialog's `notice` slot, above the
  buttons, with the warning icon and the existing text in `error` on the notice surface (contrast ≥ 4.5:1; v2 lists
  ≥ 8.0 for `error` on every surface), never truncated, and not separately dismissable. Tag `PROMPT_WARNING` kept.
- **Layering:** the prompt is drawn above every other root layer (update banner, connection notice, player overlay,
  other dialogs). Nothing can be drawn over it by this task's components.
- The connection notice (`RemoteConnectionNotice`) becomes a `TelvyNotice(Info)`; still non-modal, 5 s, never focused.
  Rendering only: which devices are announced (`NoticeTracker`, the P3/T5 rules of remote-control §3.8) is unchanged.
- `RemoteControlSettingsContent` uses §3.2 rows; the "unrecognized device" warning (`tainted`) is a
  `TelvyNotice(Warning)`; Forget is a `TelvyActionRow(tone = Error)`; Reset pairing confirms with `TelvyDialog`
  (default focus Cancel).

### 3.11 Update banner (`:feature:update`, S3)

`UpdateBanner` keeps its signature, visibility rules and tags (updater §3.3, AC-33): it is a `TelvyNotice(Info)` with
`icon = TelvyIcon.SystemUpdate`, the existing `update_banner_text`, **Details** (Primary pill) and **Later**
(Secondary pill). It never requests focus and is not a focus trap; on TV it is reached by D-pad like any other
element. The version text comes only from `UpdateState.Available` (the verified manifest), as today.

### 3.12 Strings (`:core:resources`, en + ru)

New keys only: `action_expand_state` / `action_collapse_state` (disclosure state descriptions "Expanded"/"Collapsed"),
`library_clear_history_title` ("Clear watch history?"), `settings_sponsorblock_categories_summary` (disclosure
description, e.g. "8 categories"). Everything else reuses existing strings.

## 4. Acceptance criteria

"TV", "Phone" and "Desktop" in a UI test mean the matching `AdaptiveInfo`, as in features-public §4. UI tests run in
`desktopTest` with the Compose UI test harness. Pixel checks compare `captureToImage` regions as in designsystem
AC-15 (no golden files). "Unchanged" ACs are listed so the implementation PR shows them green; they are not
re-implemented.

### 4.1 S1 — shared components (`:core:ui`)

- AC-1 (UI) `TelvyDialog` requests focus on `defaultFocus` after appearing; with two buttons where `defaultFocus` is
  the first, the second is **not** focused at any frame (focus listener records only the first).
- AC-2 (UI) `TelvyDialog` traps focus: Up/Down/Left/Right from every button stay inside; a focusable element behind it
  is never focused; a click on the scrim area does not reach a clickable behind it.
- AC-3 (UI) `TelvyDialog` Back/Escape: KeyDown is consumed, `onDismissRequest` is called once on KeyUp; repeated
  KeyDowns (held Back) still call it once. With `dismissOnBack = false` Back is consumed and nothing is called. With
  `inputGuard = 1 s`, Back pressed at +0.5 s (virtual time) is consumed and calls nothing; Back at +1.1 s calls it
  once. `onUserInput` is called for each key and pointer event.
- AC-3a (UI) Key blocking: with a `TelvyDialog` shown above a screen whose root `onKeyEvent` and `onPreviewKeyEvent`
  record keys, Enter on a non-clickable area, `MediaPlayPause`, `MediaNext`, a letter, `Key.Search` and
  `Key.VoiceAssist` reach neither recorder nor a `LocalModalOpen`-aware global handler (it records nothing while the
  dialog is shown and acts again after it closes); D-pad moves still move focus inside the dialog.
- AC-3b (UI) Focus retention: while a `TelvyDialog` is shown, a `requestFocus()` on a focusable of the screen below
  (simulating the player overlay) ends, within one frame, with focus back on `defaultFocus`; the same holds for
  `TelvySheet`. With stacked layers (dialog over dialog, dialog over sheet, the pairing prompt over a dialog opened before or
  after it) only the top layer holds and reclaims focus, the UI goes idle (no focus ping-pong), the lower layer gets no
  keys, and when the top closes the lower layer's `defaultFocus` is focused again. With focusables above, below,
  left and right of a `TelvyDialog`, `TelvySheet` or `ItemMenu`, every D-pad move from each of its entries keeps focus
  inside. With focus outside the shown layer (its `defaultFocus` never attached, a screen element focused), Right,
  OK, Enter, Down and Up click nothing below and leave focus inside the layer (`ModalStack.guardKey` at the root, as
  `TelvyApp` installs it). In `TelvyApp` (TV), a dialog shown above the NavHost whose own focus request does not land
  gets the root fallback focus: Right never focuses the screen below and OK clicks nothing there (0.1.1).
- AC-4 (UI) `TelvyDialog` semantics: `paneTitle` = title, the title node is a heading. For a 300-character notice in
  a 360×640 dp window the notice's `TextLayoutResult` has `hasVisualOverflow == false` and the notice can be scrolled
  fully into the visible area while the action buttons remain visible.
- AC-5 (UI) `TelvyDialogActions`: the dismiss button precedes the confirm button in traversal order and in Right-key
  order; with `confirmTone = Warning` neither button renders with the Primary button colours (pixel check against a
  Primary `TelvyButton`).
- AC-6 `AdaptiveInfo.sheetPlacement()`: Phone Compact → BottomSheet; Phone Medium/Expanded, Desktop, TV (all widths)
  → SidePanel.
- AC-7 (UI) `TelvySheet` has the AC-1…AC-3b focus, trap, key-blocking, focus-retention and Back behaviour (no
  guard); the SidePanel's content lies inside the TV overscan `contentPadding` (*amended, §3.1a*: the panel itself is
  flush with the end edge at full height, 408dp wide on TV); a long content scrolls so that the focused row is fully visible after repeated Down.
- AC-8 (UI) `TelvyNotice` never takes focus when it appears (focus stays on the previously focused element); its
  actions are focusable; with `liveRegion = true` it has polite live-region semantics; its text layout has no visual
  overflow for a 300-character text; with `icon = null` it shows the tone's default icon, with an explicit icon that
  icon.
- AC-9 (UI) `TelvyToggleRow`: `Role.Switch`, `stateDescription` On/Off, toggles on Enter/DirectionCenter/click, one
  focus target (the `TelvySwitch` is not separately focusable). Pixel check: the thumb region differs between
  checked and unchecked even when rendered in greyscale.
- AC-10 (UI) `TelvyRadioRow`: `Role.RadioButton` and `selected` semantics; `TelvyChoiceRow`: `Role.Button` and
  `stateDescription` = value; `TelvyActionRow`: `Role.Button`.
- AC-11 (UI) Selected ≠ focused: for `TelvyRadioRow` and a tab of `TelvyTabs`, the four renders default / focused /
  selected / focused+selected (Remote mode) are pairwise different (pixel check); in Touch mode focused and unfocused
  render identically (designsystem AC-15 rule).
- AC-12 (UI) Disabled rows are not focusable on TV, not clickable and expose `disabled()`.
- AC-13 (UI) `TelvyDisclosureRow`: `stateDescription` Collapsed/Expanded; Enter toggles; content is not composed
  while collapsed; collapsing while a child is focused moves focus to the disclosure row.
- AC-14 (UI) `TelvyTabs`: `Role.Tab` + `selected`; Right/Left move focus without calling `onSelect`; Enter calls
  `onSelect` once; with `focusSelectedOnStart` the selected tab is focused after first composition; leaving the row
  Down and coming back Up focuses the selected-or-last-focused tab (restore); `trailing` is reachable with Right from
  the last tab.
- AC-15 (UI) Focus visuals never change layout: the bounds of every sibling row/tab are identical with and without
  focus on a neighbour (`fetchSemanticsNode().boundsInRoot`).
- AC-16 `TelvyIcon` gains exactly `Warning`, `ContentCopy`, `SystemUpdate` and `Refresh` relative to main plus the
  merged #57/#58 entries (unit test lists the expected enum entries); each new entry renders a non-empty vector; the
  screens use `Play`, `History`, `Close`, `Check`, `ChevronRight`, `Info`, `Error`, `Login` from the existing enum.

### 4.2 S1 — Settings

- AC-17 (UI) Settings rows are the §3.2 components: toggles have `Role.Switch`, choice rows `Role.Button` with the
  value as state, choice options and Language entries `Role.RadioButton` with `selected` (settings AC-48 semantics
  hold).
- AC-18 (UI, TV) A choice list opens as a `TelvySheet` SidePanel inside the right pane, focus is on the selected
  option, D-pad cannot leave it, Back closes it and focus returns to the opening row (settings AC-45). (UI, Phone
  compact) it opens as a BottomSheet with the same focus and Back behaviour.
- AC-19 (UI) Every confirmation (`Confirmation.*`, incl. `ResetRemotePairing` when present) is a `TelvyDialog` with
  focus on **Cancel**; only **Confirm** calls `confirm()`; Back calls `dismissConfirmation()`. Destructive ones render
  the confirm button with the error tone.
- AC-20 (UI) Segment categories: "Segment categories" is a `TelvyDisclosureRow`, expanded on entry, showing the 8
  category rows and "Reset categories" with settings AC-53 behaviour; collapsing hides them and expanding restores
  them; with `SponsorBlockEnabled = false` the disclosure row is enabled and the rows inside are disabled with their
  stored values (settings AC-52 tests run unchanged, without expanding first).
- AC-21 (UI) Privacy section: every third-party description, both attributions, the BotGuard and the watch-history
  descriptions are present and visible without expanding anything (settings AC-17 text checks, run unchanged).
- AC-22 (UI) The selected section in the section list and the focused row in the pane are rendered differently, and a
  selected section that is not focused is rendered differently from a focused one (pixel check, TV).
- AC-23 (UI) Settings messages are `TelvyNotice` live regions and disappear after 5 s of virtual time.
- AC-24 Unchanged and green: settings AC-5…AC-20, AC-31…AC-35, AC-40, AC-41, AC-43…AC-48, AC-52, AC-53; password
  fields still expose only their label and never the typed text (AC-48).

### 4.3 S2 — Search

- AC-25 (UI) The field is 56 dp high on TV and 48 dp elsewhere; when focused it renders differently from unfocused in
  Touch, Mouse and Remote modes (pixel check).
- AC-26 (UI) Unchanged and green: features-public AC-21 (TV: initial focus on the field, Enter submits, Down →
  entries → filters → results, history remove, Clear history) and voice-search AC-10 (Right to mic, Enter starts,
  Cancel focused while listening, Back cancels and returns to the mic; no mic on Desktop for `NoVoiceInput`), AC-11.
- AC-27 (UI) The mic is a `TelvyIconButton` with the `search_voice_button` description and tag; it is circular and
  shows the focus ring in Remote mode.
- AC-28 (UI) A history entry has the `History` icon and a separate remove target to its right (`SearchTags.remove`)
  reachable with Right; a suggestion entry has the `Search` icon and no remove target.
- AC-29 (UI) Results loading shows the P1 skeleton grid (with the progress semantics of cards-and-rows), "no results"
  the P1 `EmptyState` with `search_no_results`, a failure the P1 `ErrorState` whose Retry calls `retry()`.
- AC-30 (UI) The voice panel's level indicator updates for `Listening(level)` changes without recomposing the panel
  (composition counter stays constant while only `level` changes).
- AC-31 Unchanged and green: features-public AC-17…AC-22 (incl. no query in logs) and AC-49 for Search (§3.9
  structure on TV, Phone compact, Desktop).

### 4.4 S2 — Channel and Playlist

- AC-32 (UI) Channel tabs are `TelvyTabs`: Right/Left move focus without changing `selectedTab`; Enter selects;
  each tab keeps its scroll position (features-public AC-44); tags `ChannelTags.tab(tab)` and `grid(tab)` unchanged.
- AC-33 (UI) The channel header shows banner, circular avatar, name and subscriber count; the banner has a single
  gradient layer and no blur modifier (semantics/structure test on test tags).
- AC-34 (UI) Channel loading shows the header placeholder and `SkeletonCard`s (one progress node); a header failure shows `ErrorState` with Retry; a tab
  failure shows inline `ErrorState` and other tabs are unaffected (features-public AC-43 UI side).
- AC-34a (UI, *amendment*) Collapsing header (§3.7): on TV, focus in line 2 collapses the chrome to the tabs' height
  with the compact bar beside the tabs, and two lines are fully visible below it (1920×1080dp); at the 1080p TV size
  (888×540dp) the focused line is unclipped and the next line's thumbnails are visible; Up to the tabs expands it;
  during the animation the chrome passes through intermediate heights and no already composed card recomposes. On
  Phone, swiping the grid up collapses it to the bar above the pinned tabs and swiping down expands it.
- AC-35 (UI) Playlist: **Play all** is the Primary pill with the play icon and has initial focus on TV/Desktop; it
  calls `onPlay(firstVideo, playlistId)`; the owner row calls `onOpenChannel`; items call `onPlay(item, playlistId)`
  (features-public AC-46 unchanged).
- AC-36 (UI) Playlist items show their 1-based position; the skeleton has the same item height as a loaded item
  (bounds equality) so the focused index is kept when the page loads.
- AC-37 Unchanged and green: features-public AC-43…AC-48, AC-49 (Channel, Playlist), AC-51 (channel/playlist cards).
- AC-38 (UI, TV) Channel and Playlist content respects the overscan `contentPadding`; the channel banner image is
  clipped to the content area (does not draw into overscan; §7 decision 9).
- AC-39 (UI) Card semantics (features-public AC-11) are unchanged on Search, Channel and Playlist results.
- AC-40 (UI) Search, Channel and Playlist contain no hard-coded `Color(…)` (AC-60) and use only P1 cards.

### 4.5 S3 — Library

- AC-41 (UI) Library sections are `TelvyTabs` with `Role.Tab`; the Refresh action is a trailing `TelvyIconButton`
  with `LibraryTags.REFRESH` and the `action_refresh` description, reachable with Right from the last tab.
- AC-42 Unchanged and green: library AC-21…AC-26 (initial focus on the selected section, no load on focus, Down/Up,
  restore after switching sections and after a detail route, Sign in buttons, layouts per §3.6).
- AC-43 (UI) Clear history: **Clear history** opens a `TelvyDialog` with focus on **Cancel**
  (`LibraryTags.CLEAR_CANCEL`); **Clear** (`CLEAR_CONFIRM`) calls `confirmClearHistory()` once; Cancel and Back call
  `cancelClearHistory()`; after closing, focus is back on **Clear history**; account history still has no clear
  action (library AC-19).
- AC-44 (UI) Prompt, empty, error and loading states use P1 `EmptyState`/`ErrorState`/skeletons with the existing
  tags (`LibraryTags.PROMPT`, `EMPTY`, `ERROR`, `LOADING`); `StorageUnavailable` shows no button (library AC-23).

### 4.6 S3 — Sign-in

- AC-45 (UI) The user code node's text equals `userCode` exactly; for an 8-character code (`ABCD-EFGH`) on TV,
  Desktop and a 360 dp Phone the code is laid out on one line with no ellipsis and no clipping (`TextLayoutResult`:
  `lineCount == 1`, `hasVisualOverflow == false`).
- AC-46 (UI) Unchanged and green: auth AC-34 (QR black on white with the 4-module quiet zone under light and dark
  colours) and additionally: with the restyled screen composed, the QR canvas pixels are exactly black or white
  (no tint/alpha), the quiet-zone border of the canvas is pure white, and no focus ring is drawn on the QR (it is not
  focusable).
- AC-47 (UI) Unchanged and green: auth AC-36…AC-39a (layout by width, TV Cancel initial focus and no Open in browser,
  StorageUnavailable shows no code and no QR, Copy code copies exactly the user code and shows "Copied", connection
  hint keeps the code visible).
- AC-48 (UI) The connection hint is a `TelvyNotice(Warning)` with `SignInTags.CONNECTION_PROBLEM`; the countdown uses
  `TelvyTheme.colors.error` when `remaining < 60 s` and `onSurfaceVariant` otherwise (pixel check of the countdown
  region at 61 s vs 59 s).
- AC-49 (UI) Copy code shows the `ContentCopy` icon before copying and the `Check` icon with "Copied" after; the
  clipboard holds only `userCode` (no URL, no whitespace).

### 4.7 S3 — Remote pairing prompt and remote settings

- AC-50 (UI) Unchanged and green: remote-control AC-50 (sanitized name, initial focus on **Deny**, confirm within
  1 s does nothing, Allow after moving focus calls `approve`, Deny calls `deny`, Back and 60 s call `dismiss`, warning
  iff `claimsApprovedId`), AC-51 (above the player, overlay input blocked, playback unchanged), AC-52 (connection
  notice never takes focus), AC-54 (settings section), AC-67 (warning condition).
- AC-51 (UI) The prompt is a `TelvyDialog`: Deny precedes Allow in traversal and Right-key order; **Allow** does not
  render with Primary button colours and renders identically to Deny when neither is focused (pixel check); from the
  prompt's appearance until the first D-pad key, no element other than Deny is focused at any frame (focus listener);
  after Right, Allow is focused and, once the 1 s guard has passed, Enter calls `approve` (remote AC-50 path). The
  three PR-R2 guarantees hold on the restyled prompt above the player (`TelvyApp` with fakes, TV): (a) Back at
  +0.5 s does not call `dismiss` and the prompt stays, Back at +1.1 s calls it once; (b) the player overlay
  requesting focus while the prompt is open leaves focus on **Deny** within one frame; (c) `MediaPlayPause`,
  `MediaNext`, a letter key and `Key.Search` while the prompt is open send no command to `FakePlayerController`,
  open no voice search and leave the prompt open. (d) Over "Link with TV code" (0.1.1): Up/Down/Left keep focus on
  Deny, Right reaches Allow, Up/Down/Right keep it there, the Link screen's Back is never focused; with focus on that
  Back, Back dismisses only the prompt and the Link screen stays.
- AC-52 (UI) With `claimsApprovedId`, the warning is a `TelvyNotice(Warning)` inside the dialog above the buttons
  (`PROMPT_WARNING` bounds are above `DENY` bounds), shows the warning icon and has no own dismiss action. Its text
  is fully readable: every `TextLayoutResult` of the notice has `hasVisualOverflow == false` and no ellipsis, and its
  bounds lie inside the dialog's visible viewport (scrolling into view if needed) — checked in en and ru, on TV
  (960×540 dp) and a 360×640 dp Phone; the dialog body scrolls when its content is taller than the window, while the
  buttons stay visible.
- AC-53 (UI) Layering: with the update banner and a connection notice visible, the pairing prompt is on top (a click
  at the centre of the banner's bounds while the prompt is open does not call the banner's action; focus cannot reach
  the banner's buttons).
- AC-54 Warning contrast: the colour `TelvyNotice(Warning)` uses for text against its background, and against
  `surfaceActive` (the dialog), is ≥ 4.5:1 (designsystem-v2 WCAG helper over the tokens, unit test); the notice text
  is not `onSurfaceMuted`.
- AC-55 (UI) Remote settings rows are §3.2 rows; "Reset pairing" confirms through `TelvyDialog` with focus on
  Cancel; the `tainted` warning is a `TelvyNotice(Warning)`.

### 4.8 S3 — Update banner

- AC-56 (UI) Unchanged and green: updater AC-33 (shown only for an automatic-check `Available` version not skipped,
  never takes initial focus, Later skips, Details opens `UpdateRoute`).
- AC-57 (UI) The banner is a `TelvyNotice(Info)` with the `SystemUpdate` icon and tags `UpdateTags.BANNER`,
  `BANNER_DETAILS`, `BANNER_LATER`; Details is the Primary pill, Later the Secondary pill.
- AC-58 (UI, TV) With the banner shown above Home, focus starts where Home puts it (not on the banner); Up from the
  top of the content can reach **Details**, and Down from the banner returns to the content.
- AC-59 (UI) The banner text is plain text: a version string containing `<b>x</b>` renders literally.

### 4.9 Cross-cutting (every PR, for its modules)

- AC-60 designsystem-v2 `HardcodedColor` reports nothing in the restyled modules, and a JVM source-scan test in
  `:core:ui` `desktopTest` finds no `Color.Black`/`Color.White` in their `commonMain` except `QrCodeImage.kt`. The
  scan lists its directories (S1: `:core:ui` `component` package, `:feature:settings`, `:feature:remote`); S2 and S3
  add theirs. `TelvyIcons.kt` keeps its `Color.Black` vector mask (always re-tinted), outside the scanned package.
- AC-61 Every new string exists in `values` and `values-ru` (designsystem AC-17 parity test); `HardcodedUiText` reports
  nothing.
- AC-62 Motion: with `TelvyMotion(reduced = true)`, dialogs, sheets, the switch thumb and the disclosure chevron reach
  their final rendering on the first frame; with `reduced = false` they settle within `motion.mediumMillis` + one
  frame and no animation in these components keeps producing frames afterwards (`waitForIdle` returns;
  designsystem-v2 M1/`InfiniteAnimation`).
- AC-63 Dependency rules: `:core:ui` gains no dependency; feature modules gain none except `:core:ui` where missing;
  `verifyFeatureDependencies` passes.
- AC-64 `./gradlew prePr` passes (including Android release R8 builds); Kover thresholds hold for the touched modules.

### 4.10 Manual checks (each PR description)

Chromecast GTV (or Shield), one phone, macOS: walk every restyled screen with the remote/keyboard only; scan the
sign-in QR from a phone in a lit room at 2–3 m; trigger a pairing request (with and without `claimsApprovedId`) and
check Deny is focused; Russian locale (long labels in rows, tabs and buttons do not clip).

## 5. §3 security checklist

| Plan §3 item | Applies | How |
|---|---|---|
| 3.1 Network | No | No network code. Images keep using the `:core:ui` loader with its host allow-list. |
| 3.2 Tokens | Yes (negative) | Sign-in shows only the user code and verification URL; the device code never reaches the UI; Copy code copies only the user code (AC-47, AC-49). No new access to `SecureStorage`. |
| 3.3 Auth-header isolation | No | No HTTP client. |
| 3.4 Backups | Yes (negative) | Backup password fields keep masking, no autofill and label-only semantics (AC-24). No new stored data. |
| 3.5 Android components | Yes (negative) | No platform `Dialog`/`Popup` windows, activities or permissions; all modal layers are in-composition (§2). |
| 3.6 Updates | Yes | The banner shows only the verified `UpdateState.Available` version as plain text and never takes focus (AC-56…AC-59). It is always below the pairing prompt (AC-53). |
| 3.7 Remote JS / content | Yes | Device names, titles, release notes and banner text stay plain text; no markup, no links (AC-59, remote AC-50). |
| 3.8 Logs | Yes (negative) | No logging is added; search query and transcript rules unchanged (AC-31, voice AC-9). |
| 3.9 Privacy | Yes | Third-party toggles keep their visible descriptions and attributions; nothing privacy-relevant is moved into a collapsed disclosure (AC-21). Toggle defaults unchanged. |
| 3.10 Supply chain | Yes (negative) | No new artifacts; icons are in-repo path data (Apache-2.0, already in `NOTICE`). |
| 3.11 R8 / debuggable | Yes | Release builds in `prePr` (AC-64); no reflection. |
| 3.12 DIAL / cast | **Core** | The pairing prompt keeps explicit confirmation on the TV: default focus on **Deny**, Allow not emphasised and not Primary, 1 s confirm guard, no Back before the guard, Back/timeout dismiss, focus trap, focus re-captured from the screen below, no key except D-pad moves reaches the screen below, drawn above every other layer, spoofing warning visible and not dismissable on its own (AC-50…AC-54). The QR stays machine-scannable (black on white, quiet zone, no overlays; AC-46). |

## 6. Dependencies

### 6.1 Upstream (must be merged before the PR that needs it)

| Dependency | Needed by | What is used |
|---|---|---|
| `designsystem-v2` (merged spec #55; its impl PR-D1 and PR-D2) | S1, S2, S3 | `TelvyColors` roles (`surfaceLow`…`surfaceActive`, `onSurfaceMuted`, `outline`, `outlineStrong`, `scrim`, `error`), `shapes.pill`, `TelvyStrokes`, `telvyElevation`, typography + `tabularNumbers()`, `TelvyMotion`/`reduced`, `TelvyStates`, `focusHighlight` v2, `focusBleed`, state matrix of `TelvyButton`/`TelvyChip`, `HardcodedColor`/`InfiniteAnimation` rules. |
| `cards-and-rows-restyle` (merged spec #57; its impl PRs) | S1 (`SectionHeader`, icons), S2, S3 | Cards, `CardKind`, `SectionHeader`, `ContentGrid(skeleton)`, `SkeletonCard`, `EmptyState`, `ErrorState`, `TelvyIconButton`, icons. |
| `navigation-restyle` (merged spec #56; its impl PRs) | S2 (Search on TV), S3 | Side menu/bottom bar look and the selected-vs-focused rule for destinations; nothing is called directly. |
| remote-control PR-R2 (merged, #54) | S1 (remote settings rows), S3 | `:feature:remote` `RemotePairingPrompt`, `RemoteConnectionNotice`, `RemoteControlSettingsContent`, `Confirmation.ResetRemotePairing`. |

### 6.2 Changes to other modules and specs

- `:core:ui`: new `component` package (§3.1–§3.3), `LocalModalOpen`, and icons (§3.4). No new dependency.
- `:app:shared` (S1): `TelvyApp` provides `LocalModalOpen`; its root `onKeyEvent` and `SearchKeysToVoice` ignore keys
  while it is non-zero (AC-3a). No other wiring change.
- `:feature:settings`, `:feature:search`, `:feature:channel`, `:feature:playlist`, `:feature:library`, `:feature:auth`,
  `:feature:remote`, `:feature:update`: UI code only; view models, states, routes and tags unchanged.
- Spec updates made by the implementation PRs: settings-feature §3.5 (building blocks now from `:core:ui`; choice
  list in a sheet; segment categories disclosure), library §3.5 (clear-history dialog), features-public §3.8
  (channel tabs select on Enter), designsystem §2 note (settings rows no longer feature-local).
- `:core:resources`: the §3.12 keys.

## 7. Resolved decisions

All proposals were accepted by the user.

1. **No warning role and no destructive button style in designsystem-v2 (PR #55).** This spec uses only v2 names
   as of PR #55. *Decision:* do not add tokens here: `Warning` and `Error` tones share the `error` role and differ by
   icon; destructive confirms are `Secondary` buttons with an `error` label. If the user wants a distinct amber
   warning colour, it is added to designsystem-v2 (with its contrast ACs), and `TelvyTone.Warning` switches to it
   without API change. If v2 renames anything before merging, S1 follows the merged names without changing any AC.
2. **Do cards-and-rows-restyle or navigation-restyle define a tab or list-row component?** Neither does: #57 defines
   cards, `SectionHeader`, states and `TelvyIconButton`; #56's navigation items are internal to `:app:shared`.
   *Decision:* §3.1–§3.3 stand; this spec owns `TelvyTabs`, the settings rows and `TelvyNotice`.
3. **Playlist items: which P1 card?** cards-and-rows-restyle (#57) has no list-card variant. *Decision:* keep the
   current item layout with P1 `VideoCard` plus the position number; a horizontal list card, if wanted, is added to
   cards-and-rows later, not here.
4. **In-composition layers vs platform dialogs.** *Decision:* keep in-composition (`Box` layer) for all modal UI.
   Platform `Dialog` windows on Android TV change key routing and focus restore, and on Desktop open a separate
   window; current focus tests (settings AC-45, remote AC-50/51) rely on in-composition layers.
5. **Segment categories behind a disclosure: expanded or collapsed by default?** Collapsed would shorten the Privacy
   pane on TV by nine rows, but settings AC-52 requires the category rows to be shown (disabled) while SponsorBlock is
   off, and its tests inspect them. *Decision:* expanded by default (no AC change), user can collapse, state not
   persisted. Collapsed-by-default would need an explicit amendment of settings AC-52/AC-53.
6. **Promote the player's internal panel/sheet (#58 Q4)?** player-overlay-restyle builds them `internal` and
   proposes promoting them here. *Decision:* S1 builds `TelvySheet` with the same geometry (§3.1: 360 dp side panel,
   bottom sheet ≤ 60 % with handle, `telvyElevation(Level3)`, `scrim = false` option). Moving `:feature:player-ui`
   onto it is a separate small follow-up PR, done only when player AC-1 (#58) and features-public AC-32/AC-33/AC-49
   stay green unchanged; S1 itself does not touch the player. **Location:** the shared components live in `:core:ui`
   (they need `TelvyIcon`, which `:core:designsystem` cannot see), superseding the `:core:designsystem` wording of
   player-overlay-restyle §7 decision 4; the player follow-up targets `:core:ui`.
7. **"Full-screen search on TV."** Search is already its own page (not a header field). navigation-restyle (#56)
   collapses the TV menu to a 72 dp drawer, which gives Search almost the full width. *Decision:* no chrome hiding:
   hiding the drawer would break navigation-restyle's "Left from content focuses the selected destination" rule.
8. **Sign-in code style.** *Decision:* `displayLarge.tabularNumbers()` (Manrope 800), letter spacing 0 as v2
   requires, stepping down to `headlineMedium` if it does not fit; no monospace font is added. The user code's
   hyphen already separates the two halves; extra tracking would violate the v2 "no tracking" rule.
9. **Channel banner under overscan.** The review suggests backgrounds may bleed into overscan. *Decision:* not in this
   task — the app's content padding applies to the whole destination; bleed needs an app-shells change and belongs to
   `tv-home-hero`, which faces the same question.
10. **Allow button style in the pairing prompt.** *Decision:* both buttons Secondary, Deny first and focused; the
    warning tone is shown by the notice, not by colouring Allow red (a red "Allow" reads as "dangerous but
    expected").
11. **Library clear history: in place → dialog.** Library §3.5 says "in place". *Decision:* switch to `TelvyDialog`
    for consistency with every other destructive confirmation; VM and tags unchanged.
12. **Channel tabs select on Enter, not focus.** Today a chip click selects; focus never selected. *Decision:* keep
    that (no behaviour change); the AC only formalises it through `TelvyTabs`.
