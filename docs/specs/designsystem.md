# Spec: designsystem

Task `designsystem` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `repo-setup` (merged in #1).

Modules: `:core:designsystem` and `:core:resources` (the plan's §7 row bundles ru/en strings into this task).

## 1. Goal

Give every feature module one shared, commonMain-first UI foundation that works the same on Android TV,
Android phones/tablets and Desktop:

- a Telvy theme (colors, typography, shapes, spacing) tuned for a 10-foot TV UI and for phone/desktop;
- base components that are focusable and usable with a TV remote, mouse, keyboard and touch;
- a D-pad **FocusSystem**: arrow/D-pad keys move focus predictably on every platform (including Desktop,
  where Compose does not do this by default), rows/grids remember the last focused item, and screens can
  trap focus at their edges;
- **InputMode** detection (Touch / Mouse / Remote) so the UI can show focus rings only when a remote or
  keyboard is in use;
- **WindowSizeClass**-based adaptive layout info (navigation style, content padding incl. TV overscan,
  grid columns) for TV / phone / desktop;
- localized strings via Compose Multiplatform resources, ru + en in MVP, a new language added by a new
  `values-<lang>` directory only.

## 2. Out of scope

- Navigation, back stack, Back-key handling (`core/navigation`, `app-shells`).
- Wiring the theme into `app/android` and `app/desktop` (`app-shells`). This task does not change app modules.
- Image loading, video thumbnails, icons as vector assets. (Custom fonts — bundled Manrope + Inter — were added by
  [designsystem-v2](designsystem-v2.md) §3.3.)
- Screen-specific components (video card content, player overlay) — built in `feature/*`. *Update:* settings rows,
  dialogs, sheets, notices and tabs are shared `:core:ui` components (screens-restyle §3.1–§3.3).
- Locale-aware number/date formatting (plan §2 lists it under `core/resources`; deferred, see Resolved decisions).
- Material 3 / `androidx.tv:tv-material` (see Resolved decisions).
- Runtime language switch inside the app (system locale is used). *Update:* settings-feature provides it (System /
  English / Русский; Android recreates the activity, Desktop applies it on the next start).
- Roborazzi golden screenshots (see Resolved decisions); visual checks use in-test pixel comparison instead.

## 3. Public interfaces

Package `tv.telvy.core.designsystem` (sub-packages shown in headings). All APIs are in `commonMain` unless noted.
Signatures are the contract; parameter defaults may be tuned in the implementation PR.

### 3.1 Device type and adaptive layout (`.adaptive`)

```kotlin
/** UI form factor (layout target), not the runtime platform — see the note below the table. */
public enum class DeviceType { Tv, Phone, Desktop }

/** Android: Tv when UiModeManager reports UI_MODE_TYPE_TELEVISION or FEATURE_LEANBACK is present, else Phone
 *  (tablets, foldables and ChromeOS devices included). Desktop: always Desktop. (expect/actual) */
@Composable public expect fun rememberDeviceType(): DeviceType

public enum class WindowWidthSizeClass { Compact, Medium, Expanded }   // < 600dp, < 840dp, >= 840dp
public enum class WindowHeightSizeClass { Compact, Medium, Expanded }  // < 480dp, < 900dp, >= 900dp

@Immutable
public data class WindowSizeClass(val width: WindowWidthSizeClass, val height: WindowHeightSizeClass) {
    public companion object {
        public fun calculate(width: Dp, height: Dp): WindowSizeClass
    }
}

public enum class NavigationLayout { BottomBar, NavigationRail, SideMenu }

@Immutable
public data class AdaptiveInfo(
    val deviceType: DeviceType,
    val windowSizeClass: WindowSizeClass,
    val navigationLayout: NavigationLayout,
    /** Safe content padding; on TV includes overscan (48dp horizontal, 27dp vertical). */
    val contentPadding: PaddingValues,
    /** Minimum width of a grid/row card for this device. */
    val minCardWidth: Dp,
) {
    public fun gridColumns(availableWidth: Dp): Int  // max(1, floor(availableWidth / minCardWidth))

    public companion object {
        /** Pure function; all layout rules live here. */
        public fun of(deviceType: DeviceType, width: Dp, height: Dp): AdaptiveInfo
    }
}

/** Provided by TelvyRoot. Default outside TelvyRoot (previews, isolated tests):
 *  AdaptiveInfo.of(DeviceType.Phone, 360.dp, 640.dp) — a compact phone. */
public val LocalAdaptiveInfo: ProvidableCompositionLocal<AdaptiveInfo>

/** Places [navigation] as a bottom bar, rail or side menu per LocalAdaptiveInfo and [content] beside it. */
@Composable
public fun AdaptiveScaffold(
    navigation: @Composable (NavigationLayout) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit,
)
```

Navigation rules of `AdaptiveInfo.of`:

| Device | Compact width | Medium width | Expanded width |
|---|---|---|---|
| Tv | SideMenu | SideMenu | SideMenu |
| Phone (incl. tablets) | BottomBar | NavigationRail | NavigationRail |
| Desktop | NavigationRail | NavigationRail | SideMenu |

`DeviceType` vs `core:common` `Platform`: `Platform` (Android / Desktop) is the runtime platform; `DeviceType` is the
UI form factor — one Android APK runs as `Tv` or `Phone`, so `Platform` cannot express it. `:core:designsystem` does
not depend on `core:common` (§6) and maps nothing from `Platform`; no other device enum is introduced. Code that needs
the form factor uses `DeviceType`, code that needs the platform uses `Platform`.

ChromeOS (Chromebooks running the Android APK) reports neither TV mode nor Leanback, so it is `DeviceType.Phone`:
it gets phone/tablet layouts by window size (NavigationRail at Medium/Expanded width) and `InputMode.Touch` as the
initial mode; mouse or keyboard use then switches `LocalInputMode` to Mouse/Remote at runtime (§3.2). A dedicated
ChromeOS mapping (e.g. to `Desktop`) is out of scope until a real need appears.

### 3.2 Input mode (`.input`)

```kotlin
public enum class InputMode {
    Touch, Mouse, Remote; // Remote = D-pad remote or keyboard navigation

    public companion object {
        public fun defaultFor(deviceType: DeviceType): InputMode // Tv→Remote, Phone→Touch, Desktop→Mouse
    }
}

@Stable
public class InputModeState(initial: InputMode) {
    public val current: InputMode                 // snapshot-state backed
    public fun onPointerInput(type: PointerType)  // Touch/Stylus/Eraser→Touch, Mouse→Mouse
    public fun onKeyInput(key: Key)               // navigation keys→Remote; other keys ignored
}

/** Navigation keys: D-pad/arrow directions, DirectionCenter, Enter, NumPadEnter, Tab. */
public fun Key.isNavigationKey(): Boolean

@Composable public fun rememberInputModeState(deviceType: DeviceType): InputModeState
/** Provided by TelvyRoot; default outside it: InputMode.defaultFor(Phone) = Touch (matches LocalAdaptiveInfo). */
public val LocalInputMode: ProvidableCompositionLocal<InputMode>

/** Observes (never consumes) pointer events and key events of the subtree and updates [state]. */
public fun Modifier.trackInputMode(state: InputModeState): Modifier
```

### 3.3 FocusSystem (`.focus`)

```kotlin
public enum class DpadDirection {
    Up, Down, Left, Right;

    public fun toFocusDirection(): FocusDirection

    public companion object {
        /** DirectionUp/Down/Left/Right (D-pad and arrow keys) → direction, else null. */
        public fun fromKey(key: Key): DpadDirection?
    }
}

/** Root modifier: a D-pad/arrow KeyDown that no focused child consumed moves focus in that direction
 *  via FocusManager.moveFocus. Children (e.g. text fields) get the key first. */
public fun Modifier.dpadNavigation(): Modifier

/** A row/grid/section: groups children for focus search and, when [restoreFocus] is true, re-entering
 *  the group focuses the last focused child (focusRestorer) instead of the geometrically closest one. */
public fun Modifier.dpadFocusGroup(restoreFocus: Boolean = true): Modifier

/** Focus cannot leave this element in any of [directions]; other directions work normally. */
public fun Modifier.dpadFocusTrap(vararg directions: DpadDirection): Modifier

/** Requests focus for [requester] once, after first composition (initial focus on a screen). */
public fun Modifier.initialFocus(requester: FocusRequester): Modifier

/** Draws a focus ring (TelvyTheme.colors.focusRing) and scales the element up (TV-style) while it is focused
 *  AND LocalInputMode is Remote. Draws nothing for Touch/Mouse. */
public fun Modifier.focusHighlight(shape: Shape = RectangleShape, focusedScale: Float = 1.05f): Modifier // 1.04f + double ring since designsystem-v2 §3.7
```

### 3.4 Theme (`.theme`)

```kotlin
@Immutable
public data class TelvyColors(
    val background: Color, val onBackground: Color,
    val surface: Color, val onSurface: Color,
    val surfaceVariant: Color, val onSurfaceVariant: Color,
    val primary: Color, val onPrimary: Color,
    val error: Color, val onError: Color,
    val focusRing: Color, val scrim: Color,
)
public fun darkTelvyColors(): TelvyColors   // default
public fun lightTelvyColors(): TelvyColors   // removed by designsystem-v2 (§7 Q2): ThemeVariant instead

@Immutable
public data class TelvyTypography(
    val displayLarge: TextStyle, val headlineMedium: TextStyle,
    val titleLarge: TextStyle, val titleMedium: TextStyle,
    val bodyLarge: TextStyle, val bodyMedium: TextStyle,
    val labelLarge: TextStyle, val labelMedium: TextStyle,
)
/** TV scale is larger (10-foot UI); phone and desktop share the base scale. */
public fun telvyTypography(deviceType: DeviceType): TelvyTypography

@Immutable public data class TelvyShapes(val small: Shape, val medium: Shape, val large: Shape)
@Immutable public data class TelvySpacing(val xs: Dp, val s: Dp, val m: Dp, val l: Dp, val xl: Dp)

public object TelvyTheme {
    public val colors: TelvyColors @Composable @ReadOnlyComposable get
    public val typography: TelvyTypography @Composable @ReadOnlyComposable get
    public val shapes: TelvyShapes @Composable @ReadOnlyComposable get
    public val spacing: TelvySpacing @Composable @ReadOnlyComposable get
}

@Composable
public fun TelvyTheme(
    colors: TelvyColors = darkTelvyColors(),
    typography: TelvyTypography = telvyTypography(LocalAdaptiveInfo.current.deviceType),
    shapes: TelvyShapes = TelvyShapes(),
    spacing: TelvySpacing = TelvySpacing(),
    content: @Composable () -> Unit,
)

/** App root used by app shells: measures the window → LocalAdaptiveInfo, tracks LocalInputMode,
 *  installs dpadNavigation, applies TelvyTheme and the background color. */
@Composable
public fun TelvyRoot(
    deviceType: DeviceType = rememberDeviceType(),
    colors: TelvyColors = darkTelvyColors(),
    content: @Composable () -> Unit,
)
```

### 3.5 Base components (`.component`)

All interactive components are focusable, clickable with Enter / DirectionCenter / touch / mouse, and use
`focusHighlight`. Accessibility semantics: `TelvyButton` and `TelvyCard` expose `Role.Button` (and `disabled` when
not enabled); `TelvyChip` exposes `Role.Button` plus its `selected` state; `TelvyLoading` exposes an indeterminate
progress bar.

```kotlin
@Composable public fun TelvySurface(
    modifier: Modifier = Modifier, color: Color = TelvyTheme.colors.surface,
    contentColor: Color = TelvyTheme.colors.onSurface, shape: Shape = RectangleShape,
    content: @Composable () -> Unit,
)

@Composable public fun TelvyText(
    text: String, modifier: Modifier = Modifier, style: TextStyle = TelvyTheme.typography.bodyMedium,
    color: Color = Color.Unspecified, maxLines: Int = Int.MAX_VALUE, overflow: TextOverflow = TextOverflow.Clip,
)

public enum class TelvyButtonStyle { Primary, Secondary }

@Composable public fun TelvyButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    style: TelvyButtonStyle = TelvyButtonStyle.Primary, content: @Composable RowScope.() -> Unit,
)

@Composable public fun TelvyCard(
    onClick: () -> Unit, modifier: Modifier = Modifier,
    opaqueTopAspectRatio: Float? = null,  // no surface fill under an opaque top thumbnail (tv-performance AC-33)
    content: @Composable ColumnScope.() -> Unit,
)

@Composable public fun TelvyChip(
    label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
)

/** Full-area states with localized default texts from :core:resources. */
@Composable public fun TelvyLoading(modifier: Modifier = Modifier)
@Composable public fun TelvyMessage(
    text: String, modifier: Modifier = Modifier, actionLabel: String? = null, onAction: (() -> Unit)? = null,
)
@Composable public fun TelvyError(onRetry: () -> Unit, modifier: Modifier = Modifier, message: String? = null)
```

### 3.6 Localization (`:core:resources`, package `tv.telvy.core.resources`)

- Compose Multiplatform resources with a public generated class `tv.telvy.core.resources.Res`
  (`publicResClass = true`), exposed to dependents via `api`.
- `composeResources/values/strings.xml` — English, the fallback; `values-ru/strings.xml` — Russian.
- Access: `stringResource(Res.string.action_retry)`, `pluralStringResource(Res.plurals.subscriber_count, n, n)`
  in Compose; `getString(...)` / `getPluralString(...)` in suspend code.
- Initial keys: `app_name`, `action_ok`, `action_cancel`, `action_retry`, `action_back`, `state_loading`,
  `state_empty`, `error_generic`, `error_network`, `nav_home`, `nav_search`, `nav_library`, `nav_settings`;
  plurals `subscriber_count` (ru uses one/few/many).
- Adding a language: add `values-<lang>/strings.xml`; no Kotlin or Gradle changes.

## 4. Acceptance criteria

Each AC is covered by at least one test whose name or KDoc references the AC number. Unit tests live in
`commonTest`; Compose UI tests (`runComposeUiTest`) and resource tests live in `desktopTest` (JVM, no emulator).

1. **AC-1** `WindowSizeClass.calculate` width boundaries: 599dp→Compact, 600dp→Medium, 839dp→Medium,
   840dp→Expanded; height: 479dp→Compact, 480dp→Medium, 899dp→Medium, 900dp→Expanded.
2. **AC-2** `AdaptiveInfo.of` returns the navigation layout of the table in §3.1 for every device × width class.
3. **AC-3** TV `contentPadding` is 48dp horizontal / 27dp vertical (overscan); phone and desktop have no overscan.
4. **AC-4** `gridColumns(w)` = `max(1, floor(w / minCardWidth))`, incl. widths smaller than one card.
5. **AC-5** `InputMode.defaultFor`: Tv→Remote, Phone→Touch, Desktop→Mouse.
6. **AC-6** `InputModeState`: touch pointer→Touch, mouse pointer→Mouse, D-pad/arrow/Enter/DirectionCenter→Remote;
   a letter key does not change the mode.
7. **AC-7** (UI) Under `TelvyRoot`, injected events update `LocalInputMode`: key press→Remote, mouse move→Mouse,
   touch down→Touch; events are not consumed (the target still receives them).
8. **AC-8** (UI) In a 2×3 grid of `TelvyCard`s, Right/Left/Down/Up arrow keys move focus to the adjacent card.
9. **AC-9** (UI) At a grid edge, a key with no focus target keeps focus on the current card.
10. **AC-10** (UI) `dpadFocusGroup` restore: focus card 3 in row A → Down (row B) → Up returns to card 3 of row A,
    not card 1. With `restoreFocus = false`, the geometrically closest card is focused.
11. **AC-11** (UI) `dpadFocusTrap(Left)` keeps focus inside the element on Left, but Right leaves it.
12. **AC-12** (UI) In a focused `BasicTextField` with text, Left/Right move the cursor and do not move focus.
13. **AC-13** (UI) Enter and DirectionCenter on a focused `TelvyButton`/`TelvyCard` invoke `onClick`; a
    disabled `TelvyButton` is not focusable and is not clicked.
14. **AC-14** (UI) `initialFocus` focuses its element after the first composition.
15. **AC-15** (UI) `focusHighlight`: a focused element in Remote mode renders differently (pixel comparison of
    `captureToImage`) from the unfocused one; in Touch and Mouse modes focused and unfocused render identically.
16. **AC-16** `telvyTypography(Tv)` sizes are strictly larger than `telvyTypography(Phone)` for every style;
    `TelvyTheme` exposes the provided colors/typography via `TelvyTheme.*` (UI test).
17. **AC-17** Every `<string>`/`<plurals>` key of `values/strings.xml` exists in every `values-*/strings.xml`
    and vice versa (parameterized over all locale directories, so new languages are covered automatically).
18. **AC-18** With default locale `ru`, `getString` returns Russian texts; with `en` English; with an unsupported
    locale (`de`) the English fallback.
19. **AC-19** Russian plurals: `subscriber_count` for 1, 3, 5, 21 → «подписчик», «подписчика», «подписчиков»,
    «подписчик».
20. **AC-20** `./gradlew prePr` passes; `:core:designsystem` depends only on `:core:resources` and Compose
    libraries (no `data/*`, `player/*`, `feature/*`) — verified by build and review.

21. **AC-21** (UI) Accessibility semantics: `TelvyButton` and `TelvyCard` have `Role.Button`; `TelvyChip` has
    `Role.Button` and reports `selected` = true / false.
22. **AC-22** (UI) Outside `TelvyRoot`, `LocalAdaptiveInfo` is `AdaptiveInfo.of(Phone, 360.dp, 640.dp)` and
    `LocalInputMode` is `Touch`; under `TelvyRoot`, `LocalAdaptiveInfo` reflects the given device type and the measured
    window, and `AdaptiveScaffold` uses its navigation layout.

## 5. §3 security checklist

| §3 item | Applies? | How |
|---|---|---|
| 1 Network / TLS | No | Module performs no network I/O (no remote fonts/images). |
| 2 Tokens | No | No secrets handled. |
| 3 Auth-header isolation | No | — |
| 4 Backups | No | Stores nothing. |
| 5 Android components | Yes (negative) | Library declares no Activity/Service/Receiver/Provider; merged manifest adds no components or permissions. |
| 6 Updates | No | — |
| 7 Remote JS / WebView | No | No WebView/JCEF. |
| 8 Logs | Yes (negative) | No logging in these modules. |
| 9 Privacy | No | No third-party services, no analytics. |
| 10 Supply chain | Yes | Only new JetBrains Compose artifacts (`components-resources`, `ui-test`); all added to `gradle/verification-metadata.xml` with SHA-256; no new repositories. |
| 11 R8 / debuggable | Yes (indirect) | No reflection; release R8 of the apps must keep working (verified once app-shells consume the module). |
| 12 DIAL / cast | No | — |

## 6. Dependencies and impact on other modules

- **New modules**: `:core:resources` (Compose runtime + `components-resources`), `:core:designsystem`
  (`api(:core:resources)`, Compose runtime/foundation/ui). Both use `telvy.kmp.library` + `telvy.compose`.
- **Shared files** (minimal, append-only edits): `settings.gradle.kts` (2 `include` lines),
  `gradle/libs.versions.toml` (`compose-ui-test`, `compose-components-resources`),
  `gradle/verification-metadata.xml` (new artifact checksums).
- **No dependency** on `core/common` or other `core-modules` (developed in parallel) — device detection lives here.
- **No changes** to `app/*` or `build-logic` (unless the Android KMP library plugin needs Android resources
  enabled in the module's own build file, which stays local to the module).
- **Consumers**: `app-shells` wraps content in `TelvyRoot`; every `feature/*` uses `TelvyTheme`, components,
  focus modifiers, `LocalAdaptiveInfo`, `LocalInputMode` and `Res` strings.
- Dependency rule (§2) unchanged: designsystem is a leaf `core` module.

## 7. Resolved decisions

All proposals were accepted by the user.

1. **Own theme, not Material 3.** A small theme on `foundation` (full control over TV focus visuals, no Material
   version coupling; `tv-material` is Android-only). Material 3 may be layered on later if needed.
2. **No Roborazzi in this task.** Visual checks are pixel comparisons inside tests (AC-15). Roborazzi may be added
   later with per-OS goldens or a fixed rendering backend.
3. **Locale-aware number/date formatting is deferred** to the first feature that needs it (features-public).
   Done: `:core:ui` `TelvyFormat`/`CountFormatter`/`relativeTimeText` (features-public §3.2.5), resource-driven.
4. **Arrow keys on Desktop move focus app-wide** (keyboard = remote), via `dpadNavigation` on `TelvyRoot`.
5. **Tablets are `DeviceType.Phone`** with Medium/Expanded layouts; no separate device type.
6. **UI tests run on the desktop JVM only** (no Robolectric/emulator in `prePr`); Android relies on the same common
   code plus the manual device matrix (§5). Robolectric host tests may be added later.

## 8. Changes made in the implementation PR

Spec review nits (non-blocking) addressed together with the implementation, no new public API:

1. **Default of `LocalAdaptiveInfo` / `LocalInputMode` outside `TelvyRoot`** defined (compact phone, Touch) — previews
   and isolated tests get deterministic values; covered by AC-22.
2. **`DeviceType` vs `core:common` `Platform`** documented in §3.1 (different concepts, no third enum, no dependency).
3. **Accessibility semantics** of components defined in §3.5; covered by AC-21.
4. **ChromeOS → `Phone`** behavior documented in §3.1.
5. **Supply chain (§5 item 10) clarification**: besides the two new JetBrains artifacts, `verification-metadata.xml`
   gains SHA-256 entries for their transitive dependencies (AndroidX lifecycle/core/activity, JetBrains lifecycle,
   `kotlinx-coroutines-test`, …) from the existing Google/Maven Central repositories. `:core:resources` desktop tests
   use `compose.desktop.currentOs` (already verified for `app/desktop`) because desktop `getString` needs Skiko.
