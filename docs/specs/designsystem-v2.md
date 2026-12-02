# Spec: designsystem-v2

Task `designsystem-v2` from [`telvy-plan.md`](../../telvy-plan.md) §7: P0 of the design-concept adoption plan,
**tokens v2** plus **focus states v2**. Depends on `designsystem` (merged); extends [designsystem](designsystem.md).
Status: **accepted**. The user accepted all proposals; decisions are in §7. The implementation PRs must reference the
`AC-n` IDs below (as `designsystem-v2 AC-n`) in test names or KDoc and in their descriptions.
*Amended (user, 2026-12-01): "давай попробуем вариант 1"* — a cheap **focus glow** (gradient drawn behind
focused cards, TV only) is added as §3.7.1, PR-D3 and AC-31…AC-41; it reverses the "no glow anywhere" decision of
§7 Q6. Its decisions are in §7.1. *Amended again in PR-D3 (user, 2026-12-01, after TV screenshots: the elliptical
glow was "practically invisible")*: the glow follows the card's rounded-rect outline, peaks right outside the ring
and reaches 28dp (§3.7.1, §7.1 G-1, G-2, G-7).
*Amended in the TV spacing PR (user, 2026-12-02, approved TV spacing audit: "карточки выглядят обрезанными при скролле
и горизонтально и вертикально")*: lists scroll **edge to edge** and the safe area is only their `contentPadding`
(§3.5a, AC-42…AC-44); on TV a pivot keeps the focused card on the safe-area line; the TV card width is 224dp; the row
header sits **close** to its cards and rows are clearly further apart (§3.7.1 row headers, §7.1 G-7, G-8).

Modules: `:core:designsystem`, `:core:resources` (fonts), `:tools:detekt-rules` (two rules), and minimal call-site
changes in `:core:ui`, `:feature:player-ui`, `:feature:settings`, `:feature:auth` tests and `:app:shared` (§8).

Inputs: the design concept "Ember Sunset (StreamPulse)" (`design_concept/stitch_cross_platform_video_streaming/`,
`ember_sunset_streampulse/DESIGN.md` plus six screens) and the design-concept review (prioritised plan, token mapping
table, risks). Where the concept's prose (`DESIGN.md`), its YAML front matter and the Tailwind configs in `code.html`
disagree, **the prose is the source of truth** (§3.2.1 lists every resolved conflict).

User decisions:

1. "попробуем Manrope для заголовков плюс Inter" — **Manrope** for headings, **Inter** for body and UI text. Both
   cover Cyrillic; the concept's Plus Jakarta Sans and Space Grotesk have no Russian glyphs (0 of 66 А–я, Ёё).
2. "пока только темная, но нужна система токенов для добавления светлой при необходимости в будущем" — **dark only**
   for now, with a token architecture that can add a light theme later **without touching components**:
   primitive palette → semantic tokens → component usage, with `ThemeVariant` as the extension point.

## 1. Goal

Give Telvy the Ember Sunset look across TV, phone and desktop with **no screen restyles** and **no D-pad
regressions**, by changing the foundation every screen already uses:

- a two-layer colour system: an internal **primitive palette** and public **semantic roles** (`TelvyColors`) that
  components use exclusively, selected by a `ThemeVariant` (only `Dark` today), meeting WCAG 2.2 AA for text, the
  LIVE badge and focus indicators on every surface;
- a **typography scale** for TV, phone and desktop on bundled **Manrope + Inter** (SIL OFL 1.1, Latin + Cyrillic
  subsets, Compose resources, size budget, verified integrity, licence attribution);
- **spacing, radius, elevation and stroke** tokens, and a **motion** token set that is cheap on TV (no infinite
  animations, animation only in the draw phase, reduced-motion aware);
- **focus states v2**: a double focus ring (dark inner contour + vermilion ring) that stays visible on the gold
  primary button, a capped focus scale, a short interruptible animation, explicit default / hovered / focused /
  pressed / selected / focused+selected / disabled states for TV (D-pad), keyboard, mouse and touch, and no ring
  clipping inside `LazyRow` / `LazyColumn` / `LazyVerticalGrid`;
- web-only effects of the concept replaced by cheap equivalents (warm scrim instead of backdrop blur, a rounded-rect
  gradient focus glow on TV cards instead of a blurred glow shadow, §3.7.1);
- a migration path in two implementation PRs (§8) that keeps the FocusSystem and its ACs green.

## 2. Out of scope

- Screen and component restyles from the review's P1/P2 plan — separate §7 tasks: `cards-and-rows-restyle` (cards,
  public badges, skeletons, empty/error states, `TelvyIconButton`), `navigation-restyle` (icons, selected
  indicator, bottom bar), `player-overlay-restyle` (controls, seek bar, menus, SponsorBlock toast, key hints),
  `tv-home-hero`, `screens-restyle` (search, channel, library, settings, sign-in, dialogs). This task only switches
  them to the new token **values** where they already use tokens.
- A light theme. Only the extension point (`ThemeVariant`) and the token layering are delivered; `lightTelvyColors()`
  is removed (§7 Q2).
- New icons (filled variants, navigation icons) — `navigation-restyle` / `cards-and-rows-restyle`.
- Changing D-pad behaviour: `dpadNavigation`, `dpadFocusGroup`, `dpadFocusTrap`, `initialFocus`, `FocusMemory`,
  focus order and restore are unchanged. Only how focus is **drawn** changes. (The app root's fallback focus and
  its D-pad safety net live in `:app:shared`, navigation-restyle §3.7; `dpadNavigation` is unchanged by them.)
- Overscan and window classes: TV overscan stays 48dp × 27dp (designsystem AC-3), not the concept's 56px; size class
  breakpoints stay 600/840dp, not the concept's 768/1200px.
- Backdrop blur, `Modifier.blur`, haze-style libraries, coloured glow **shadows** (blurred / `Modifier.shadow` /
  offscreen; the §3.7.1 glow is a plain gradient fill), network fonts (Google Fonts CSS),
  Material Symbols as a variable font.
- Roborazzi / golden screenshots (designsystem decision 2 stands). Visual checks remain in-test pixel assertions plus
  manual before/after screenshots in the PR description.
- Tertiary (cyan `#34DAFF`) accent from the concept's YAML (§7 Q8).

## 3. Public interfaces

Package `tv.telvy.core.designsystem` (sub-packages in headings), `commonMain` unless noted. Signatures are the
contract; private helpers and parameter defaults not fixed by a table may be tuned in the implementation PRs.
Existing APIs from designsystem §3 keep their signatures unless stated here.

### 3.1 Theme variant and token layering (`.theme`)

```kotlin
/** Extension point for future themes. Adding `Light` = a new entry + a palette mapping; no component changes. */
public enum class ThemeVariant { Dark }

/** Semantic colours for [variant]. `telvyColors(Dark) == darkTelvyColors()`. */
public fun telvyColors(variant: ThemeVariant): TelvyColors
public fun darkTelvyColors(): TelvyColors          // kept; default everywhere
// lightTelvyColors() is removed (unused by the apps, would fail the AA suite of AC-2/AC-3).

@Composable
public fun TelvyRoot(
    deviceType: DeviceType = rememberDeviceType(),
    themeVariant: ThemeVariant = ThemeVariant.Dark,   // new, appended before `colors`
    colors: TelvyColors = telvyColors(themeVariant),
    content: @Composable () -> Unit,
)
```

Layering rules (normative):

1. **Primitives** — `internal object TelvyPalette` in `.theme`: raw named colours (§3.2.2). Not visible outside
   `:core:designsystem`.
2. **Semantic roles** — `TelvyColors` (§3.2.3), built per `ThemeVariant` from primitives only.
3. **Component usage** — components and screens read `TelvyTheme.colors.*` (and the other token sets) only. No
   `Color(<literal>)` outside `tv.telvy.core.designsystem.theme` in main code of `core/*`, `feature/*` and
   `app/shared`, enforced by the detekt rule `HardcodedColor` (§3.9). `Color.Black` / `Color.White` constants stay
   allowed for content that must not follow the theme (video letterbox, QR code — auth `QrQuietZone`).

### 3.2 Colours

#### 3.2.1 Resolved concept conflicts

| Topic | DESIGN.md prose | YAML / Tailwind | Decision |
|---|---|---|---|
| Background | `#141210` | `#151311` | `#141210` (prose) |
| Primary | `#FBBF24` | `primary` `#FFE1A7`, `primary-container` `#FBBF24` | `#FBBF24` |
| Focus accent | `#FF5722` | none / `secondary-container` `#D73B00` | `#FF5722` for focus only |
| LIVE | `#FF3D00`, white text | — | `#D73B00` fill (white text 4.65:1; `#FF3D00` gives 3.55:1, fails AA) |
| Text | `#FAF8F5` / `#D6CFC7` / `#948B82` / `#524C46` | `#E8E1DD` / `#D3C5AC` | prose values |
| Radii | `DEFAULT` 8, `lg` 16 | Tailwind shifted one step (`DEFAULT` 4) | prose: 4 / 8 / 16 + pill |
| Error | not described | `#FFB4AB` / on `#690005` | YAML values (the only YAML-sourced roles) |
| Tertiary cyan | not described | `#34DAFF` | not introduced |
| Glass | `rgba(20,18,16,.76)` + `blur(16px)` | — | warm scrim `#141210` @ 80 %, no blur (§3.8) |
| Focus glow | `0 0 0 2px #FF5722, 0 8px 28px …` | `hover:` only | double ring (§3.7) + rounded-rect gradient glow on TV cards, no blur (§3.7.1) |

#### 3.2.2 Primitive palette (internal)

| Primitive | Value | Primitive | Value |
|---|---|---|---|
| `Amber950` | `#141210` | `Stone50` | `#FAF8F5` |
| `Amber900` | `#191614` | `Stone200` | `#D6CFC7` |
| `Amber850` | `#1E1B18` | `Stone400` | `#948B82` |
| `Amber800` | `#282420` | `Gold400` | `#FBBF24` |
| `Amber750` | `#322D28` | `Vermilion500` | `#FF5722` |
| `Ember700` | `#D73B00` | `Rose200` | `#FFB4AB` |
| `Rose950` | `#690005` | `Green400` | `#4ADE80` |
| `White` | `#FFFFFF` | | |

#### 3.2.3 Semantic roles — `TelvyColors`

Existing role names are kept, so every component that already uses tokens switches automatically; new roles are
appended. `TelvyColors` stays an `@Immutable data class`; its constructor gains the new parameters.

| Role | Dark value | Was | Used for |
|---|---|---|---|
| `background` | `Amber950` `#141210` | `#0F0F12` | canvas, screen background |
| `onBackground` | `Stone50` `#FAF8F5` | `#F1F1F3` | primary text on background |
| `surfaceLow` 🆕 | `Amber900` `#191614` | — | recessed: navigation rail, search field |
| `surface` | `Amber850` `#1E1B18` | `#1B1B20` | elevation level 1: cards, toolbars |
| `onSurface` | `Stone50` `#FAF8F5` | `#F1F1F3` | primary text on any surface |
| `surfaceVariant` | `Amber800` `#282420` | `#2A2A31` | elevation level 2: card/chip/secondary button fill, menus |
| `onSurfaceVariant` | `Stone200` `#D6CFC7` | `#BDBDC6` | secondary text, metadata |
| `surfaceActive` 🆕 | `Amber750` `#322D28` | — | elevation level 3: dialogs, side panels, active toggles |
| `onSurfaceMuted` 🆕 | `Stone400` `#948B82` | — | tertiary text, placeholders; **not** on `surfaceActive` or `scrim` |
| `primary` | `Gold400` `#FBBF24` | `#FF5A4E` | primary action, selected fill, progress |
| `onPrimary` | `Amber950` `#141210` | `#1A0503` | text/icons on `primary` |
| `live` 🆕 | `Ember700` `#D73B00` | private `LiveRed` `#CC0000` | LIVE badge fill |
| `onLive` 🆕 | `White` | `Color.White` | LIVE badge text |
| `error` | `Rose200` `#FFB4AB` | `#FF8A80` | error text/icons, error fill |
| `onError` | `Rose950` `#690005` | `#3B0A06` | text on `error` |
| `focusRing` | `Vermilion500` `#FF5722` | `#FFFFFF` | outer focus ring (§3.7) |
| `focusRingInner` 🆕 | `Amber950` `#141210` | — | inner focus contour between element and ring |
| `focusGlow` 🆕 | `Vermilion500` @ 37 % | — | peak colour of the focus glow behind focused TV cards (§3.7.1); decorative |
| `outline` 🆕 | `Stone50` @ 10 % | — | hairline borders (chips, secondary button, level 3) |
| `outlineStrong` 🆕 | `Stone50` @ 16 % | — | borders that must stay visible over images |
| `scrim` | `Amber950` @ 80 % | `#000000` @ 60 % | overlays over video and images (replaces blur) |
| `onScrim` 🆕 | `Stone50` `#FAF8F5` | `Color.White` | text/icons on `scrim` |
| `segmentMarker` 🆕 | `Green400` `#4ADE80` | private `#FFD600` | SponsorBlock segments on the seek bar (gold `#FFD600` would merge with the gold played range) |

Contrast table (WCAG 2.x relative luminance; scrim composited over pure white = worst-case bright video frame):

| Pair | Ratio | Requirement |
|---|---|---|
| `onSurface` on `background` / `surfaceLow` / `surface` / `surfaceVariant` / `surfaceActive` | 17.6 / 17.0 / 16.2 / 14.5 / 12.9 | ≥ 4.5 |
| `onSurfaceVariant` on the same five | 12.1 / 11.7 / 11.1 / 10.0 / 8.8 | ≥ 4.5 |
| `onSurfaceMuted` on `background` / `surfaceLow` / `surface` / `surfaceVariant` | 5.6 / 5.4 / 5.1 / 4.6 | ≥ 4.5 |
| `onSurfaceMuted` on `surfaceActive` | 4.07 | **disallowed pair** |
| `primary` (as text/indicator) on the five surfaces | 11.2 … 8.2 | ≥ 4.5 |
| `error` on the five surfaces | 11.0 … 8.0 | ≥ 4.5 |
| `onPrimary` on `primary` | 11.2 | ≥ 4.5 |
| `onLive` on `live` | 4.65 | ≥ 4.5 (small bold badge text) |
| `onError` on `error` | 7.7 | ≥ 4.5 |
| `onScrim` on `scrim` over white / over black | 9.6 / 18.2 | ≥ 4.5 |
| `focusRing` vs `background` … `surfaceActive` | 5.9 … 4.3 | ≥ 3 (non-text, SC 1.4.11) |
| `focusRing` vs `scrim` over white | 3.2 | ≥ 3 |
| `focusRing` vs `focusRingInner` | 5.9 | ≥ 3 |
| `focusRing` vs `primary` (single ring, v1-style) | **1.9** | fails → hence the inner contour |
| `focusRingInner` vs `primary` | 11.2 | ≥ 3 |
| `focusRing` vs `live` / `focusRingInner` vs `live` | 1.5 / 4.0 | max ≥ 3 |
| `focusRing` vs `error` / `focusRingInner` vs `error` | 1.9 / 11.0 | max ≥ 3 |
| `focusRing` vs `scrim` over black | 6.1 | ≥ 3 |

Focus indicator rule (normative, tested by AC-3): for every **fill** a focusable element may have
(`background`, `surfaceLow`, `surface`, `surfaceVariant`, `surfaceActive`, `primary`, `live`, `error`, `scrim`
over white and over black) **max(contrast(`focusRing`, fill), contrast(`focusRingInner`, fill)) ≥ 3**; for every
**backdrop** the element may sit on (the five surfaces and `scrim` over white/black) **contrast(`focusRing`,
backdrop) ≥ 3**; and **contrast(`focusRing`, `focusRingInner`) ≥ 3**. So the indicator is a 3:1 change against
both the element and its surroundings on every surface — including the gold primary button.

Glow amendment (§3.7.1): the glow tints the backdrop just outside the ring, so for every **glow backdrop**
(`background`, `surfaceLow`, `surface`) **contrast(`focusRing`, backdrop ⊕ `focusGlow`) ≥ 3**, where ⊕ composites
`focusGlow` at its full alpha. The glow reaches that full alpha in the pixels right next to the ring (§3.7.1 G2),
so the rule is exact, not a bound. Measured at 37 %: `background` 3.3, `surfaceLow` 3.2, `surface` 3.05 (38 % gives
2.996 on `surface` in the Compose colour math of AC-31, so 37 % is the highest whole percent that passes). On
`surfaceVariant` and `surfaceActive` it fails, so glow items must
not sit on those (cards sit on `background`). The glow itself is decorative and carries no contrast requirement; the
ring stays the normative indicator. A future `ThemeVariant.Light` supplies its own `focusGlow` value that passes the
same rule (AC-31).

### 3.3 Fonts (`:core:resources`)

```kotlin
// :core:designsystem, .theme
@Immutable
public data class TelvyFontFamilies(val heading: FontFamily, val body: FontFamily) {
    public companion object {
        /** System fonts; used by pure unit tests and as the non-composable default. */
        public val System: TelvyFontFamilies
    }
}

/** Manrope (heading) + Inter (body) from Compose resources of :core:resources. */
@Composable public fun rememberTelvyFontFamilies(): TelvyFontFamilies
```

Bundled files — `core/resources/src/commonMain/composeResources/font/`, accessed as `Res.font.*`:

| File | Family | Weight | Upstream |
|---|---|---|---|
| `inter_regular.ttf` | Inter | 400 | `rsms/inter` release **v4.1**, `Inter-4.1.zip` → `extras/ttf/Inter-Regular.ttf` |
| `inter_semibold.ttf` | Inter | 600 | same, `Inter-SemiBold.ttf` |
| `inter_bold.ttf` | Inter | 700 | same, `Inter-Bold.ttf` |
| `manrope_semibold.ttf` | Manrope | 600 | `google/fonts` `ofl/manrope/Manrope[wght].ttf` at a pinned commit, instanced at wght 600 |
| `manrope_bold.ttf` | Manrope | 700 | same, wght 700 |
| `manrope_extrabold.ttf` | Manrope | 800 | same, wght 800 |

- **Static instances**, not variable fonts (§7 Q1): identical rendering on Android (minSdk 28) and Desktop (Skia)
  without relying on `FontVariation` support of Compose resources on each platform.
- **Subset** to: Basic Latin, Latin-1 Supplement, Latin Extended-A (`U+0020–017F`), Cyrillic `U+0400–045F`,
  `U+0490–0491`, general punctuation `U+2010–2027`, `U+2030–203A`, `U+00D7` ×, `U+2116` №, `U+20AC` €, `U+20BD` ₽,
  `U+2122`, `U+2190–2193`, `U+2212`. Kept OpenType features: `kern`, `liga`, `calt`, `tnum`, `case`. Kept name
  table: all IDs (copyright 0, licence 13/14 stay embedded in each file).
- **Size budget**: ≤ 512 KiB for the whole `font/` directory (measured during spec writing: Inter 3 × ~85 KB +
  Manrope 3 × ~57 KB ≈ 423 KB uncompressed, ~210 KB deflated in the APK/JAR).
- **Provenance**, committed next to the fonts but outside `composeResources` (not packaged):
  `core/resources/fonts/`
  - `fonts.lock` — for each upstream artefact: URL, tag/commit, SHA-256; for each produced file: SHA-256, size,
    weight, unicode ranges, features;
  - `subset.sh` — the reproducible developer-only script (pinned `fonttools==<version>` in a throw-away venv,
    `varLib.instancer` for Manrope, `pyftsubset` for both); **not** run by Gradle;
  - `Inter-OFL.txt`, `Manrope-OFL.txt` — licence texts as shipped upstream;
  - `README.md` — how to update (bump pin → run script → update lock → tests of AC-9/AC-10 go green).
- Fonts are plain files, **not Maven artefacts**: `gradle/verification-metadata.xml` and `libs.versions.toml` are not
  changed. Integrity is checked by a test against `fonts.lock` (AC-10).
- Neither family declares a Reserved Font Name (checked: Inter "Copyright (c) 2016 The Inter Project Authors",
  Manrope "Copyright 2018 The Manrope Project Authors"), so subset files may keep their family names. `OS/2.fsType`
  is 0 (installable) for both.

### 3.4 Typography (`.theme`)

```kotlin
@Immutable
public data class TelvyTypography(
    val displayLarge: TextStyle, val headlineMedium: TextStyle,
    val titleLarge: TextStyle, val titleMedium: TextStyle,
    val bodyLarge: TextStyle, val bodyMedium: TextStyle, val bodySmall: TextStyle,          // bodySmall new
    val labelLarge: TextStyle, val labelMedium: TextStyle, val labelSmall: TextStyle,       // labelSmall new
)

/** TV scale is larger (10-foot UI); phone and desktop share the base scale. */
public fun telvyTypography(
    deviceType: DeviceType,
    fonts: TelvyFontFamilies = TelvyFontFamilies.System,   // new, defaulted: existing callers compile
): TelvyTypography

/** Tabular (fixed-width) digits: `fontFeatureSettings = "tnum"`. For durations, timecodes, counters. */
public fun TextStyle.tabularNumbers(): TextStyle

// TelvyTheme default becomes: typography = telvyTypography(LocalAdaptiveInfo.current.deviceType, rememberTelvyFontFamilies())
```

Base scale (Phone and Desktop); TV multiplies size and line height by **1.25** (unchanged `TvScale`, designsystem
AC-16). Sizes of existing styles are **unchanged** to keep layout churn minimal; families and weights change.
`titleMedium` line height is 1.25 × its size (amendment, TV Home bugfix: at 16/24, 20/30 on TV, 2-line card titles
read as two separate lines). Line-height trimming stays the platform default (`includeFontPadding = false`).

| Style | Family | Weight | Size / line (sp) | TV (sp) | Use |
|---|---|---|---|---|---|
| `displayLarge` | Manrope | 800 | 45 / 52 | 56.25 / 65 | hero titles (later `tv-home-hero`) |
| `headlineMedium` | Manrope | 700 | 28 / 36 | 35 / 45 | screen titles |
| `titleLarge` | Manrope | 700 | 22 / 28 | 27.5 / 35 | section and dialog titles |
| `titleMedium` | Manrope | 600 | 16 / 20 | 20 / 25 | card titles, notices, list item titles |
| `bodyLarge` | Inter | 400 | 16 / 24 | 20 / 30 | descriptions |
| `bodyMedium` | Inter | 400 | 14 / 20 | 17.5 / 25 | default text |
| `bodySmall` 🆕 | Inter | 400 | 12 / 16 | 15 / 20 | captions |
| `labelLarge` | Inter | 600 | 14 / 20 | 17.5 / 25 | buttons, chips |
| `labelMedium` | Inter | 600 | 12 / 16 | 15 / 20 | metadata, duration badge |
| `labelSmall` 🆕 | Inter | 700 | 12 / 14 | 15 / 17.5 | badges (LIVE, 4K) — replaces the concept's 10px |

Rules: `letterSpacing` is 0 for every style (no negative tracking — Russian runs 20–30 % longer; no positive tracking —
no forced uppercase in tokens); minimum size 12sp on phone/desktop and 15sp on TV; Inter weight 500 is not bundled
(saves ~85 KB). `TelvyFontFamilies.System` keeps `telvyTypography` a pure function for unit tests.

### 3.5 Shapes, spacing, strokes, elevation (`.theme`, `.adaptive`)

```kotlin
@Immutable
public data class TelvyShapes(
    val small: Shape = RoundedCornerShape(4.dp),    // technical badges
    val medium: Shape = RoundedCornerShape(8.dp),   // cards, thumbnails, settings rows
    val large: Shape = RoundedCornerShape(16.dp),   // containers, dialogs, TV hero
    val pill: Shape = RoundedCornerShape(percent = 50),  // new: chips, buttons, LIVE
)

@Immutable public data class TelvySpacing(val xs: Dp = 4.dp, val s: Dp = 8.dp, val m: Dp = 16.dp,
    val l: Dp = 24.dp, val xl: Dp = 32.dp)                                       // unchanged

@Immutable
public data class TelvyStrokes(
    val hairline: Dp = 1.dp,       // outline / outlineStrong borders
    val focusGap: Dp = 2.dp,       // inner focus contour (focusRingInner)
    val focusRing: Dp = 3.dp,      // outer focus ring (focusRing)
    val indicator: Dp = 3.dp,      // selected indicator bar (navigation-restyle)
    val focusGlow: Dp = 28.dp,     // glow extent beyond the scaled outline (§3.7.1, amendment)
)

public enum class ElevationLevel { Level0, Level1, Level2, Level3 }

/** Tonal elevation: fill + optional hairline border + shadow (never on TV). [opaqueTopAspectRatio]: the fill skips
 *  a full-width opaque top area of that aspect ratio (a card thumbnail; tv-performance AC-33). */
public fun Modifier.telvyElevation(level: ElevationLevel, shape: Shape, opaqueTopAspectRatio: Float? = null): Modifier

// AdaptiveInfo gains (appended, defaulted in `of`):
public data class AdaptiveInfo(/* … existing … */, val gutter: Dp)   // Phone 12dp, Desktop 24dp, Tv 40dp

public object TelvyTheme { /* existing */
    public val strokes: TelvyStrokes @Composable @ReadOnlyComposable get
    public val motion: TelvyMotion @Composable @ReadOnlyComposable get
    public val states: TelvyStates @Composable @ReadOnlyComposable get
}
// TelvyTheme(...) gains defaulted parameters strokes, motion, states.
```

| `ElevationLevel` | Fill | Border | Shadow (Phone / Desktop) | Shadow (TV) |
|---|---|---|---|---|
| `Level0` | `background` | — | — | — |
| `Level1` | `surface` | `outline` (hairline) | — | — |
| `Level2` | `surfaceVariant` | — | `Modifier.shadow(8.dp)` | none |
| `Level3` | `surfaceActive` | `outline` (hairline) | `Modifier.shadow(16.dp)` | none |

Shadows are neutral platform shadows (`Modifier.shadow`, black ambient/spot), never coloured. On TV depth comes from
tone only: shadows on TV band and cost an extra pass on weak SoCs. `gutter` is a token only in this task; the
row/grid spacing switches to it in `cards-and-rows-restyle`.

*Amended (TV spacing PR)*: TV `minCardWidth` is **224dp** (was 240dp). In the 888dp content area beside the 72dp rail,
with the 48dp safe area on both sides, three cards and a 48dp peek of the fourth fit a row — the guideline's
"peeking" scroll affordance (with 240dp the fourth card started exactly at the screen edge). The 40dp TV gutter stays
larger than the guideline's 20dp on purpose: it must be ≥ `FocusGlowBleed` (35dp, §3.7.1). Phone and desktop widths
are unchanged.

### 3.5a Edge-to-edge scrolling and the safe area (amendment, TV spacing PR)

The TV safe area (`AdaptiveInfo.contentPadding`, 48dp × 27dp, designsystem AC-3) is applied **only as
`contentPadding`** of scrolling containers, never as an outer padding around them. A scroller fills its whole area —
from the navigation edge (TV: the 72dp rail, navigation-restyle §3.8) to the screen edge, top to bottom — so content
scrolls off the screen instead of being cut at the safe-area line (lazy lists clip to their own bounds; before this
amendment the shell padded every destination and cards were cut 15dp from the top/bottom and 36dp from the sides).

```kotlin
// .adaptive
public val LocalSafeContentPadding: ProvidableCompositionLocal<PaddingValues?>  // provided by the NavHost (app-shells §3.2a)
public val safeContentPadding: PaddingValues @Composable get  // LocalSafeContentPadding ?: AdaptiveInfo.contentPadding
public fun PaddingValues.withoutTop(): PaddingValues          // below padded chrome that took the top inset
public fun PaddingValues.horizontalOnly(): PaddingValues      // non-scrolling chrome above/beside a scroller

// .focus
public fun PaddingValues.withFocusBleed(bleed: Dp): PaddingValues        // per side max(padding, bleed)
public fun Modifier.focusBleed(padding: PaddingValues, bleed: Dp): Modifier  // per side max(0, bleed − padding)
@Composable public fun TvPivot(leading: Dp, enabled: Boolean, content: @Composable () -> Unit)
public fun Modifier.pivotItem(enabled: Boolean = true): Modifier
@Composable public fun Modifier.scrollerChrome(): Modifier  // fixed chrome drawn above the scroller below it
```

- **E1 Owner**: the shell never pads a destination (app-shells §3.2a); each screen reads `safeContentPadding` once
  and is its single owner. A scroller takes it as `contentPadding` (with `withFocusBleed` + the per-side `focusBleed`,
  item positions sit exactly on the safe area and a focused item keeps ≥ the bleed of unclipped room on every side; a
  side whose safe area already covers the bleed — TV 48dp ≥ 35dp — is not grown). Non-scrolling chrome (titles, tabs,
  chips, the search field, empty/error states) is padded with it. Modal layers outside the NavHost (dialogs, sheets,
  the player) keep reading `AdaptiveInfo.contentPadding`. Phone and desktop have no safe area (0dp), so nothing moves
  there.
- **E2 Rows and grids**: `ContentRow` and `ContentGrid` take `contentPadding` (default `safeContentPadding`): the row
  insets its header and first/last card by its start/end; the grid insets its cells and computes its columns from the
  width minus the horizontal padding. A pane whose inner edge is a clip line (Search results, Playlist items) passes
  0 there and relies on the bleed, so the gap to the other pane must be ≥ `FocusGlowBleed` (TV 40dp, §3.5 `gutter`).
- **P1 TV pivot**: with edge-to-edge scrolling the platform's minimal bring-into-view would stop a focused card flush
  with the screen edge, inside the overscan. On TV, `TvPivot` provides a `BringIntoViewSpec` that scrolls the
  requested item to the scroller's start padding on every focus move (Google TV style), clamped by the scroll range at
  both ends; `pivotItem` on the items makes the request the item's own bounds (not the ring/glow-inflated rect). Rows
  pin the focused card at the 48dp start; the Home list pins the focused **row** (header included: `ContentRow` relays
  requests as its own bounds) at its 27dp top padding; grids pin the focused line at the top padding. Phone and
  desktop keep the platform default.
  *Cost (0.1.1, tv-performance §1.2a, AC-33):* pinning the focused row at the top keeps the next row's thumbnails on
  screen too, so a vertical scroll redraws about twice the thumbnail area of the old "scroll until visible" (which
  left the focused row at the bottom and the row above cut at its text). The TA1 GPU is fill-bound, so thumbnails
  are painted over the background only: `TelvyCard(opaqueTopAspectRatio = 16/9)` skips the `surface` fill under the
  thumbnail, and on TV `TelvyImage` stops drawing its `surfaceVariant` placeholder once the image is loaded. The
  pivot itself (position, animation) is unchanged.
- **S7 Chrome above a scroller** (amendment, TV Home bugfix): a scroller whose top padding is smaller than the bleed
  (Home rows below the chips, the Library grid below the tabs / Clear history / channel row, the Channel grid below
  its header and tabs, the Search grid below the filters) draws up to `FocusGlowBleed` (35dp) **above** its top, into
  the 16dp gap and the chrome above it. That chrome uses `scrollerChrome()` (before its padding): it is drawn above the
  scroller (`zIndex`) on an opaque `background`, so the glow and rows scrolled into the bleed pass **under** the chips
  and tabs and never draw over them (on the TV, rows scrolled up showed as a strip through the chip labels). The
  chrome's height is outside the scroller, so the pivot's top keep-out (P1) already starts below it.
- **Not changed**: content still starts after the 72dp rail (navigation-restyle §3.8, decision 19); the expanded
  drawer panel and its scrim draw over the content as before. Content does not run under the collapsed rail.

### 3.6 Motion and state tokens (`.theme`)

```kotlin
@Immutable
public data class TelvyMotion(
    val fastMillis: Int = 100,     // focus scale/ring, hover, press
    val mediumMillis: Int = 200,   // small enter/exit (menus, toasts)
    val slowMillis: Int = 300,     // overlays, screen-level fades
    val standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f),
    val decelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f),   // enter
    val accelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f),   // exit
    val reduced: Boolean = false,  // true → every token animation snaps to its end value
)

/** Android: true when Settings.Global.ANIMATOR_DURATION_SCALE == 0. Desktop: false. (expect/actual) */
@Composable public expect fun rememberReducedMotion(): Boolean

@Immutable
public data class TelvyStates(
    val hoveredAlpha: Float = 0.08f,   // overlay of the content colour (TelvyIndication), Mouse only
    val pressedAlpha: Float = 0.16f,   // touch, mouse and D-pad Center/Enter held
    val disabledAlpha: Float = 0.38f,  // whole element
)
```

Motion rules (normative):

- **M1** No infinite animations in main code (`rememberInfiniteTransition`, `infiniteRepeatable`): detekt rule
  `InfiniteAnimation` (§3.9). A future LIVE pulse must be finite or static (`player-overlay-restyle`).
- **M2** State animations (focus, hover, press, selection) change only scale, alpha or colour **in the draw phase**
  (`DrawModifierNode` / `graphicsLayer`), never size, padding, offset or anything that relayouts or recomposes per
  frame.
- **M3** Focus animations use `fastMillis` + `standard` and are **retargeted** from the current value when focus moves
  (an `Animatable` per node, `animateTo` cancels the previous run); fast D-pad repeat never queues animations.
- **M4** `reduced = true` → `snapTo` the end value. `TelvyRoot` provides `TelvyMotion(reduced = rememberReducedMotion())`.

### 3.7 Focus states v2 (`.focus`, `.component`)

```kotlin
/** Unchanged signature; default scale 1.05 → 1.04. Draws the double ring and scale while focused AND
 *  LocalInputMode is Remote; draws nothing for Touch/Mouse (designsystem AC-15 kept). */
public fun Modifier.focusHighlight(shape: Shape = RectangleShape, focusedScale: Float = 1.04f): Modifier

/** Maximum distance a focused element may draw outside its bounds: maxScaleGrowth + focusGap + focusRing. */
public val FocusBleed: Dp            // = 12.dp  (7 + 2 + 3)
public val FocusMaxScaleGrowth: Dp   // = 7.dp per side

/** For scrollable containers that host focusHighlight items: grows the container's clip/draw area by [FocusBleed]
 *  on the given axes while keeping its layout position, so the caller adds the same contentPadding and items stay
 *  exactly where they were. Usage: LazyRow(modifier = Modifier.focusBleed(horizontal = true),
 *  contentPadding = PaddingValues(horizontal = FocusBleed)). */
public fun Modifier.focusBleed(horizontal: Boolean = false, vertical: Boolean = false): Modifier
```

Geometry (drawn by `FocusHighlightNode`, draw phase only):

```
            ┌───────────── focusRing 3dp (#FF5722) ─────────────┐
            │ ┌────────── focusRingInner 2dp (#141210) ───────┐ │
            │ │ ┌──────── element, scaled ≤ 1.04 ─────────┐   │ │
            │ │ │                                         │   │ │
```

- Both bands are drawn **outside** the element outline: the inner contour from 0 to 2dp, the ring from 2dp to 5dp
  (outline of `shape` inflated by the band offset, corner radii grown accordingly). Content is never covered.
- Effective scale = `min(focusedScale, 1 + 2 × FocusMaxScaleGrowth / max(width, height))`: a 240dp TV card scales
  1.04 (4.8dp per side); a 900dp settings row is capped at ~1.0156. Total overflow ≤ `FocusBleed` (12dp).
- Ring alpha 0 → 1 and scale 1 → effective animate per §3.6 M2–M4.
- Not drawn in Touch/Mouse. Focused **cards on TV** also draw the focus glow of §3.7.1 (amended §7 Q6); nothing
  else glows.

Clipping: `LazyRow` / `LazyColumn` / `LazyVerticalGrid` clip their **main axis** at their bounds (Compose's
`clipScrollableContainer`) and allow only 15dp on the cross axis; v1 already clips the scaled first/last card of a
`ContentRow`. In v2 every scrollable container that hosts `focusHighlight` items applies `focusBleed` on its main
axis plus the matching `contentPadding`, so edge items show the full ring and **item positions do not change**.
In rows and grids of focusable items (`ContentRow`, `ContentGrid`) the item spacing must be ≥ `FocusBleed` so the
ring never overlaps a neighbour (`AdaptiveInfo.gutter` ≥ 12dp ✓; cards-and-rows-restyle R1). The rule is scoped to rows and grids.

State matrix (components: `TelvyButton`, `TelvyChip`, `TelvyCard`; same rules for `focusHighlight` users in features):

| State | Remote (D-pad / keyboard) | Mouse | Touch |
|---|---|---|---|
| default | fill per style | same | same |
| hovered | — | `states.hoveredAlpha` overlay of the content colour | — |
| focused | double ring + scale (§3.7); `TelvyCard` on TV also glow (§3.7.1) | not drawn | not drawn |
| pressed | `states.pressedAlpha` overlay (Center/Enter held, `PressInteraction` from `clickable`) + ring | overlay | overlay |
| selected | selected fill (`primary` / `onPrimary`) | same | same |
| focused + selected | selected fill + double ring + scale | selected fill | selected fill |
| disabled | `states.disabledAlpha`, not focusable, no overlays | same | same |

Rules: **selection is never shown with the ring and focus is never shown with the `primary` fill** (fixes the
review's "where am I vs what is selected" conflict). Component styles in PR-D2:

| Component | Shape | Default | Selected |
|---|---|---|---|
| `TelvyButton(Primary)` | `pill` | `primary` / `onPrimary` | — |
| `TelvyButton(Secondary)` | `pill` | `surfaceVariant` / `onSurface`, `outline` hairline | — |
| `TelvyChip` | `pill` | `surface` / `onSurfaceVariant`, `outline` hairline | `primary` / `onPrimary`, no border |
| `TelvyCard` | `medium` | `surface` (Level1) | — |

### 3.7.1 Focus glow (amendment, PR-D3)

User decision (2026-12-01): "давай попробуем вариант 1" — the Android TV focus system's **glow indication**
([guide](https://developer.android.com/design/ui/tv/guides/styles/focus-system#glow-indication): "a diffused glow or
shadow around the element … commonly used on cards", glow colour "according to image or brand color"), made cheap: a
**gradient in the accent colour, in the element's own rounded-rect shape, drawn behind the focused element**. No blur, no `Modifier.shadow`, no
`graphicsLayer` / offscreen pass, no `RenderEffect`.

```kotlin
/** Adds `glow`: when true, the element also draws the focus glow while focused, in Remote mode, on TV. */
public fun Modifier.focusHighlight(
    shape: Shape = RectangleShape,
    focusedScale: Float = 1.04f,
    glow: Boolean = false,
): Modifier

/** Maximum distance a glowing focused element may draw outside its bounds: maxScaleGrowth + strokes.focusGlow. */
public val FocusGlowBleed: Dp        // = 35.dp  (7 + 28)

/** focusBleed gains the bleed amount; the default keeps today's behaviour. */
public fun Modifier.focusBleed(horizontal: Boolean = false, vertical: Boolean = false, bleed: Dp = FocusBleed): Modifier

/** Bleed for containers that host glow items: FocusGlowBleed on TV, FocusBleed elsewhere (no glow there). */
public val containerFocusBleed: Dp @Composable @ReadOnlyComposable get
```

**Tokens.** Colour role `colors.focusGlow` (§3.2: `Vermilion500` @ 37 %, close to the concept's `rgba(255,87,34,.35)`; it is
a semantic role, so a light theme supplies its own value through `ThemeVariant`) and stroke token
`strokes.focusGlow` = 28dp (glow extent, written `G` below). Components read only these tokens.

**Geometry** (in the element's draw scope; `S` = the effective scale of §3.7, `R` = the element's bounds scaled by
`S` about their centre, `rᵢ` = the scaled corner radii of the element's shape, `E` = `focusGap` + `focusRing` = 5dp,
the ring's outer edge; `d` = distance of a point outside `R`'s rounded outline):

```
        ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░    ← alpha 0 at d = G (a rounded rect, radii rᵢ + G)
      ░░▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒░░
      ░▒▒▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▒▒░   ← peak right outside the ring (d = E)
      ░▒▒▓▓╭━━━━━━━━━━━ focusRing ━━━━━━━━━━━━━╮▓▓▒▒░   (ring and inner contour drawn on top, §3.7)
      ░▒▒▓▓┃   element (opaque fill, scaled)     ┃▓▓▒▒░
      ░▒▒▓▓╰━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━╯▓▓▒▒░
      ░░▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒░░
        ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░
```

- **G1 Shape**: the glow follows the element's outline (user decision G-7, like a shadow of the card): its
  iso-alpha lines are rounded rectangles concentric with `R`, with corner radii `rᵢ + d`. It never extends more than
  `G` beyond the scaled outline, nor more than `FocusGlowBleed` beyond the unscaled bounds. Drawn as a **nine-slice
  without the centre**: four edge bands (`drawRect` with a linear gradient across the edge) and four corner squares
  (`drawRect` with a radial gradient centred on the corner-rounding centre, radius `rᵢ + G`); band and corner
  boundaries are pixel-snapped and the alpha is continuous across them, so there are no seams. A shape that is not a
  rounded rectangle (`Outline.Generic`) glows as its bounding rectangle (radii 0). Nothing is drawn inside `R`, so no
  pixel is drawn under the opaque card.
- **G2 Falloff**: alpha = `focusGlow.alpha` for `d ≤ E` (under the ring), then linear to 0 at `d = G`:
  `peak × (1 − (d − E)/(G − E))`. So the pixels right next to the ring carry the full peak (37 %), which is what the
  §3.2.3 glow rule checks; the glow is visible from the ring outward instead of fading in under the card.
- **G3 Layering**: order inside the node is glow → scaled content → inner contour → ring. The element's own opaque
  fill hides the glow's inner part; content is never tinted. The glow is decorative; the ring stays the normative
  indicator (§3.2.3 glow amendment).
- **G4 Colour**: exactly `colors.focusGlow` (hue of the brand accent), not derived from the thumbnail (the guide
  allows "image" colour; rejected: palette extraction per focus = CPU work and allocation, §7.1 G-5).

**Which elements** (recommendation following the guide, which shows glow on cards and ring/colour on buttons and
chips): only **`TelvyCard`** passes `glow = true` — i.e. `VideoCard`, `ChannelCard`, `PlaylistCard` and the TV "All"
tile of `ContentRow`. Buttons, chips, navigation items, settings/list rows, tabs, the section-header action and player
controls keep ring + scale only: they are small or sit on `surfaceVariant`/`scrim` (glow backdrop rule fails, §3.2.3),
are packed closer than `FocusGlowBleed`, or sit over video. Features using `focusHighlight` directly do not glow.

**Mode.** The glow is drawn only while focused **and** `LocalInputMode == Remote` **and**
`LocalAdaptiveInfo.deviceType == Tv`. Never in Touch or Mouse mode; not on phone or desktop even with a keyboard
(Remote mode there keeps the §3.7 ring; phone's 12dp gutter is smaller than `FocusGlowBleed`; §7.1 G-3).

**Animation.** Glow alpha = `peak × progress`, and the slices are scaled about the centre from the settled scale to
the current one, using the **same** `progress` `Animatable` as the ring and scale
(§3.6 M2–M4: `fastMillis` + `standard`, retargeted, snapped when `motion.reduced`). No separate animation, no delay,
no pulsing (M1).

**Draw phase only.** Drawn by `FocusHighlightNode` in `ContentDrawScope.draw()` (a `DrawModifierNode`, equivalent to
`drawWithCache` + `drawBehind`). The eight rects and brushes are cached in the node and rebuilt only when the
size, shape, density, layout direction, the settled scale, `colors.focusGlow` or the stroke tokens change — never per
frame and never per animation step (the animation changes only `alpha` and the scale transform; nothing is
allocated per frame). Toggling focus causes no recomposition and no
relayout (extends AC-20); no extra modifier, layer or composable per card.

**Clipping and overlap.**

- Containers that host glow items use `containerFocusBleed` instead of `FocusBleed`, with the matching
  `contentPadding`, on **both axes** where the glow would otherwise be cut: `ContentRow` (`LazyRow`: horizontal as
  today **plus vertical** — `focusBleed(horizontal = true, vertical = true, bleed)` with `contentPadding(all = bleed)`
  keeps the row's measured height and item positions unchanged, and stops the 15dp cross-axis clip of
  `clipScrollableContainer` from cutting the top/bottom of the glow), `ContentGrid` (both axes), and every vertical
  scroller that stacks rows/grids of cards (Home, Library, Channel, Search results, Playlist; the PR lists them from
  `grep -rn "TelvyCard\|VideoCard\|ChannelCard\|PlaylistCard\|ContentRow\|ContentGrid"`). Item positions do not change
  (AC-26 still holds).
- Bring-into-view requests of glow nodes grow by `FocusGlowBleed` (instead of `FocusBleed`) in Remote mode on TV, so
  scrolling reveals the whole glow.
- **No overlap with focusable neighbours, no z-order change**: in rows and grids of glow items the item spacing must
  be ≥ `FocusGlowBleed` (TV `gutter` = 40dp ≥ 35dp ✓). Lazy items draw in index order, so a later neighbour would
  cover the glow; with that spacing nothing covers it, and no `zIndex` is applied to the focused item. The glow may
  extend over non-focusable neighbours (a section header, the gap to the next row); it is drawn at ≤ 37 % alpha over
  them and never over another card's bounds (AC-37).
- **Row headers** (*amended, TV spacing PR, user rule*): on TV the row title's line box ends **16dp** above the cards
  and the last card of a row ends **40dp** above the next row's title line box (cards-and-rows-restyle R4a): the
  header reads as part of its row (proximity) and the gap between rows is 2.5× the header gap. A focused card's glow
  may slightly overlap its own title (accepted by the user; ≤ 37 % alpha, fading outward); it never reaches the next
  row's title (40dp > `FocusGlowBleed`). *PR-D3 had used 48dp (≥ `FocusGlowBleed` + 8dp): the title lost its visual
  link to its row.*
- Consequence (accepted): an item scrolled partly out of a row may show up to `FocusGlowBleed` (35dp, was 12dp)
  beyond the row's edge on TV; with edge-to-edge rows (§3.5a) that is off-screen or under the rail edge.

**Cost.** At most two cards draw a glow at once (the one gaining focus and the one losing it). Each adds eight
gradient-filled `drawRect`s with alpha blending, no offscreen buffer. They cover only the band of width `G` around
the card, ≈ 0.6× the area of a 240 × 195dp TV video card. The first, elliptical version filled ≈ 1.1× the card's area,
mostly under the opaque card, and regressed `rows`/`rowsfast` on the TA1 by 1.5/1.4 points (PR-D3 description).

### 3.8 Web-only effects and their replacements

| Concept | Why not | Telvy v2 |
|---|---|---|
| `backdrop-filter: blur(16px)` glass | no backdrop blur in Compose; `Modifier.blur` needs API 31 (minSdk 28) and blurs own content; video is a `SurfaceView` / mpv surface Compose cannot sample | `colors.scrim` (`#141210` @ 80 %) + at most one vertical gradient per screen (`player-overlay-restyle`) |
| Focus glow `0 8px 28px rgba(255,87,34,.35)` | coloured blurred shadow per focused card = offscreen pass; frame drops on weak TV SoCs | double ring (§3.7) + an unblurred rounded-rect gradient glow behind focused TV cards, drawn in the draw phase (§3.7.1) |
| `transition-all` | animates everything | M2: scale/alpha/colour only |
| `animate-ping` / `animate-pulse` | infinite → continuous redraw, TV never idles | M1 |
| `hover:` as the only state | no hover on TV | state matrix §3.7 |
| fonts / icons from `fonts.googleapis.com` | network fonts forbidden (designsystem §5 item 1) | bundled (§3.3), icons stay path data |

### 3.9 Detekt rules (`:tools:detekt-rules`, rule set `telvy-ui`)

- `HardcodedColor` — reports `androidx.compose.ui.graphics.Color(...)` calls in main code of `core/*`, `feature/*`
  and `app/shared` outside package `tv.telvy.core.designsystem.theme`. `Color.Black`, `Color.White`,
  `Color.Transparent`, `Color.Unspecified` and `.copy(alpha = …)` are not reported.
- `InfiniteAnimation` — reports calls of `rememberInfiniteTransition` and `infiniteRepeatable` in the same scope.

Both follow the existing `HardcodedUiText` pattern (registered in `TelvyUiRuleSetProvider`, config in
`config/detekt/detekt.yml`, rule tests in `:tools:detekt-rules`).

## 4. Acceptance criteria

Each AC is covered by at least one test whose name or KDoc references `designsystem-v2 AC-n` (the prefix avoids
confusion with designsystem AC-n). Unit tests in `commonTest`, Compose UI and font tests in `desktopTest`, as in
designsystem. Pixel assertions use `captureToImage` of an enclosing test frame that is ≥ `FocusBleed` larger than the
element on every side.

**PR-D1 — tokens, fonts, theme plumbing**

1. **AC-1** `darkTelvyColors()` equals §3.2.3 for every role; `telvyColors(ThemeVariant.Dark) == darkTelvyColors()`;
   `ThemeVariant.entries == listOf(Dark)`; `TelvyRoot` without arguments provides `darkTelvyColors()`.
2. **AC-2** Text contrast: a WCAG contrast helper (tested against known pairs: black/white = 21, equal = 1) computes
   every allowed text pair of §3.2.3 ≥ 4.5 from the token values, including `onLive`/`live`, `onPrimary`/`primary`,
   `onError`/`error`, and `onScrim` on `scrim` composited over white and over black. The pair
   `onSurfaceMuted`/`surfaceActive` is asserted to be < 4.5 and is documented as disallowed.
3. **AC-3** Focus indicator contrast: the three conditions of the focus indicator rule in §3.2.3 hold for every
   listed fill and backdrop, computed from the token values (so a future variant must pass the same test).
4. **AC-4** Token-only components (UI): `TelvyButton` (both styles), `TelvyChip` (selected and not), `TelvyCard`,
   `TelvySurface`, `TelvyText`, `TelvyLoading` rendered under a synthetic `TelvyColors` in which every role differs
   from dark render different pixels than under dark, and the sampled fill/text pixels equal the synthetic roles —
   proving a new `ThemeVariant` needs no component change.
5. **AC-5** `HardcodedColor` detekt rule: rule tests report `Color(0xFF123456)` and `Color(1f, 0f, 0f)` in a feature
   file, do not report them in `tv.telvy.core.designsystem.theme`, and do not report `Color.Black`,
   `Color.White.copy(alpha = 0.3f)`. `./gradlew prePr` is clean, i.e. `LiveRed` and `SegmentColor` are migrated.
6. **AC-6** Typography: for Phone every style of `telvyTypography(Phone, fonts)` has the family, weight, size, line
   height of §3.4 and `letterSpacing` 0; Desktop equals Phone; TV sizes and line heights are exactly × 1.25 and
   designsystem AC-16 (TV strictly larger) still passes; no size below 12sp (Phone) / 15sp (TV).
7. **AC-7** Fonts are used (UI): under `TelvyTheme`, `TelvyTheme.typography.titleLarge.fontFamily` and
   `bodyMedium.fontFamily` are the Manrope and Inter families from `rememberTelvyFontFamilies()`, and rendering
   «Съешь ещё этих мягких булок» in `titleLarge` and in `bodyMedium` produces widths different from the same styles
   with `FontFamily.Default` (fonts actually loaded, no silent fallback) on Latin and Cyrillic text.
8. **AC-8** Tabular digits: with `labelMedium.tabularNumbers()` the rendered widths of "00:00" and "11:11" are equal
   (± 0.5px) for Inter and Manrope; `tabularNumbers()` sets `fontFeatureSettings = "tnum"`.
9. **AC-9** Glyph coverage: every bundled font file maps (cmap, via Skia `Typeface`) every code point that occurs in
   any `values*/strings.xml` of `:core:resources` (parameterised over all locale directories, so a new language with
   a new script fails until the fonts are re-subset) plus А–Я, а–я, Ё, ё, 0–9, «», „“, —, –, …, №, ×, ₽, €.
10. **AC-10** Font integrity and licence: the `font/` directory contains exactly the six files of `fonts.lock`; each
    file's SHA-256 and size match the lock; each file's name table contains IDs 0 (copyright), 13 (licence
    description mentioning "SIL Open Font License") and 14 (licence URL); `OS/2.fsType` is 0; the directory totals
    ≤ 512 KiB; `core/resources/fonts/Inter-OFL.txt` and `Manrope-OFL.txt` exist.
11. **AC-11** Attribution and docs: `NOTICE` has an Inter and a Manrope entry (copyright line, "SIL Open Font
    License, Version 1.1", upstream URL, path of the bundled files); designsystem.md §2 no longer lists "custom fonts
    (system fonts only)" as out of scope and links this spec. Verified by a test that reads `NOTICE` for both
    family names and "Open Font License".
12. **AC-12** Shapes, spacing, strokes, motion and state tokens equal §3.5–§3.6 (including `pill` =
    `RoundedCornerShape(percent = 50)`, `TelvySpacing` unchanged); `AdaptiveInfo.of(...).gutter` is 12 / 24 / 40dp
    for Phone / Desktop / Tv; `TelvyTheme.strokes`, `.motion`, `.states` expose provided values (UI).
13. **AC-13** Elevation (UI): `telvyElevation(level)` fills with the role of §3.5; at `Level2`/`Level3` pixels
    outside the shape differ from the backdrop on Desktop and Phone (shadow) and are identical to the backdrop on TV.
14. **AC-14** LIVE and segments: the player LIVE label (`PlayerTags.LIVE`) is drawn on `colors.live` with
    `colors.onLive` text (pixel sample); the seek bar draws SponsorBlock segments in `colors.segmentMarker`, and
    `segmentMarker != primary` (no gold-on-gold merge).
15. **AC-15** Reduced motion: `TelvyRoot` provides `motion.reduced = rememberReducedMotion()`; the Android actual
    returns true for `ANIMATOR_DURATION_SCALE` 0 and false for 1 (Robolectric host test); Desktop returns false.

**PR-D2 — focus states v2**

16. **AC-16** Ring geometry (UI, `focusedScale = 1f`): a focused element in Remote mode has `focusRingInner` pixels
    in the band 0–2dp outside its bounds and `focusRing` pixels in the band 2–5dp, sampled at the middle of each of
    the four sides; pixels inside the bounds equal the unfocused rendering. In Touch and Mouse modes nothing inside
    or outside the bounds changes on focus (extends designsystem AC-15).
17. **AC-17** Ring on gold: a focused `TelvyButton(Primary)` in Remote mode shows `focusRingInner` directly adjacent
    to the `primary` fill and `focusRing` outside it (pixel samples), i.e. the measured 1.9:1 ring/gold contact
    never occurs.
18. **AC-18** Scale and cap: a 100dp element with default `focusedScale` draws its content scaled by 1.04; a 900dp
    × 64dp element draws its content at most `FocusMaxScaleGrowth` (7dp) beyond its bounds per side; no focused
    element draws anything beyond `FocusBleed` (12dp).
19. **AC-19** Animation (UI, `mainClock.autoAdvance = false`): after focusing, the rendering at +50ms differs from
    both the unfocused and the final rendering and equals the final rendering from +`fastMillis` + one frame; moving
    focus A → B → A within 50ms leaves A at its final rendering after `fastMillis` (retargeted, not queued) and B
    unfocused; with `motion.reduced = true` the final rendering appears on the first frame.
20. **AC-20** Draw phase only (UI): focusing and unfocusing a card in a `ContentRow` causes no recomposition of the
    card's content (recomposition counter) and leaves `getBoundsInRoot()` of every item unchanged.
21. **AC-21** No infinite animations: `InfiniteAnimation` rule tests report both banned calls; `prePr` is clean; in a
    UI test, after a focus change with `autoAdvance = true`, `waitForIdle()` returns (no perpetual frames).
22. **AC-22** State matrix (UI, Remote): for `TelvyButton` (both styles), `TelvyCard` and `TelvyChip`, the renderings
    default / focused / pressed differ pairwise; for `TelvyChip` default / selected / focused / focused+selected
    differ pairwise; a selected unfocused chip has no `focusRing` pixels; a focused unselected chip has no `primary`
    fill pixels.
23. **AC-23** D-pad press (UI): DirectionCenter (and Enter) KeyDown on a focused `TelvyButton` draws the pressed
    overlay while held (rendering differs from focused-not-pressed); KeyUp invokes `onClick` exactly once; repeated
    KeyDowns while held still invoke it once.
24. **AC-24** Hover (UI): a mouse hover on `TelvyButton`/`TelvyCard`/`TelvyChip` draws the hovered overlay in Mouse
    mode; no ring is drawn in Mouse mode even when the element is focused.
25. **AC-25** Disabled (UI): a disabled `TelvyButton` is not focusable, not clicked by Enter/Center/touch/mouse
    (designsystem AC-13), draws no hover/press overlay and renders at `states.disabledAlpha`.
26. **AC-26** No ring clipping (UI, TV): in a `ContentRow` with ≥ 4 cards, the first card focused and then the last
    reachable card focused each show `focusRing` pixels on all four sides; the same for the first item of a
    `ContentGrid`, for the first row of a `LazyColumn` of `ContentRow`s (Home layout), and for the first section row
    of the TV settings list. The x/y positions of every item equal those of the v1 layout (`focusBleed` +
    `contentPadding` do not move items).
27. **AC-27** No overlap: in `ContentRow` and `ContentGrid` the focused item's drawn extent (bounds + `FocusBleed`)
    does not intersect a neighbour's bounds, i.e. item spacing ≥ `FocusBleed`.
28. **AC-28** Button and chip shapes: `TelvyButton` and `TelvyChip` clip to `shapes.pill` and draw the `outline`
    hairline as in §3.7 (pixel samples at a corner and along an edge).

**Both PRs — no regressions**

29. **AC-29** These existing tests stay green **unchanged**: designsystem AC-8…AC-14, AC-16, AC-21, AC-22;
    features-public AC-10 (row restore, `CardsAndRowsTest`), AC-11 semantics, AC-32 (player key table); app-shells
    navigation focus tests (`focusSelectedOnStart`, Up/Down trap); settings focus/restore tests; auth
    `QrCodeImageTest` QR pixel rule (black modules on white with quiet zone, now checked under dark and the AC-4
    synthetic palette).
30. **AC-30** Deliberately updated tests, each listed with its reason in the PR description and none deleted:
    `ThemeAndAdaptiveUiTest` (synthetic palette instead of `lightTelvyColors()`), `QrCodeImageTest` (same),
    `FocusHighlightTest` (ring outside bounds; designsystem AC-15 still asserted), `SettingsScreenTest.ac47…`
    (expects `focusRing` pixels outside the focused row instead of white pixels inside it). `./gradlew prePr` passes
    on each PR.

**PR-D3 — focus glow (amendment, §3.7.1)**

31. **AC-31** Glow token and contrast: `telvyColors(Dark).focusGlow` = `#FF5722` at the shipped alpha (0.37, §7.1 G-1)
    and `TelvyStrokes().focusGlow` = 28dp; for each glow backdrop (`background`, `surfaceLow`, `surface`)
    contrast(`focusRing`, backdrop ⊕ `focusGlow`) ≥ 3 (unit test with the AC-2 helper, run for every `ThemeVariant`);
    the AC-4 synthetic-palette test also changes `focusGlow` and sees it in a focused card's glow pixels (no hard-coded
    glow colour).
32. **AC-32** Glow geometry (UI, Remote, TV, `focusedScale = 1f`, motion settled): a focused `TelvyCard` on
    `background` has, at the middle of each side, pixels just outside the ring (6dp) that are tinted towards
    `focusRing`, whose tint decreases monotonically with distance, and that equal `background` from
    `strokes.focusGlow` + 1dp outward. The pixel right outside the ring is `background` ⊕ `focusGlow` at
    ≈ its full alpha (G2). The tint at the same distance is the same on all four sides and around a corner
    rounding (rounded-rect shape, G1). No pixel beyond `FocusGlowBleed` of the unscaled bounds changes (default
    scale). Pixels inside the card's bounds equal the focused rendering without glow (content not tinted), and the
    ring/inner-contour bands of AC-16 are unchanged.
33. **AC-33** Peak bound: no glow pixel outside the ring is more tinted than `background` ⊕ `focusGlow` at full alpha
    (per-channel bound on a `background` canvas).
34. **AC-34** Who glows (UI, Remote, TV): focused `TelvyCard` (and `VideoCard`, `ChannelCard`, `PlaylistCard`, the TV
    "All" tile) glow; focused `TelvyButton` (both styles), `TelvyChip`, a navigation item, a `TelvyRow`/settings row,
    a tab, a section-header action and a player control show no glow pixels (renderings outside the ring band equal the
    unfocused rendering).
35. **AC-35** Mode gating: the same focused `TelvyCard` draws no glow in Touch and Mouse modes on TV, and none in any
    mode with `deviceType` Phone or Desktop (pixels outside the AC-16 ring band equal the unfocused rendering; in
    Touch/Mouse nothing changes at all, AC-16).
36. **AC-36** Animation (UI, `autoAdvance = false`): at +50ms after focusing, the glow pixel at 6dp above the top
    middle is between its unfocused and final values, and it reaches the final value at the same frame as the ring
    (AC-19); A → B → A within 50ms leaves A glowing fully and B without glow after `fastMillis`; with
    `motion.reduced = true` the full glow appears on the first frame.
37. **AC-37** No clipping, no overlap (UI, TV, Remote): in a `ContentRow` with ≥ 4 cards inside the Home `LazyColumn`
    (first row and a middle row), the first and the last reachable card, when focused, show glow pixels at
    `strokes.focusGlow` − 4dp outside all four sides (not cut by the row or the column); the same for the first item
    of a `ContentGrid`. The focused card's glow extent (unscaled bounds + `FocusGlowBleed`) intersects no other card's
    bounds, i.e. TV item spacing ≥ `FocusGlowBleed`, and the vertical gap between the cards of two stacked Home rows
    is ≥ `FocusGlowBleed` (review); *amended (TV spacing PR)*: on TV the header→cards gap (title line box to card
    top, ≈ 16dp) is smaller than half the gap between rows (last card to the next title, ≈ 40dp), cards-and-rows-restyle
    R4a — the glow may slightly overlap its own title; item positions are those of §3.5a (AC-42) and no `zIndex` is
    set on items.
38. **AC-38** Draw phase only: AC-20 holds with the glow on (no recomposition of the card's content, unchanged
    `getBoundsInRoot()` of every item); the node allocates the glow brushes only when size/shape/density/token values
    change — a test counts brush creations across a focus animation (≥ 10 frames) and gets 0 after the first draw.
39. **AC-39** No offscreen work: `FocusHighlight.kt` uses no `graphicsLayer`, `Modifier.shadow`, `blur`,
    `RenderEffect`, `drawIntoCanvas { … saveLayer … }` or `CompositingStrategy.Offscreen` (source check in the
    designsystem tests); AC-21 (idle after focus change) still holds.
40. **AC-40** Performance gate (manual, PR description; §3.3 of [tv-performance](tv-performance.md)): on an Android TV
    emulator (API 33+, never a physical device unless the user allows it), `fossBenchmarkRelease` in the measured
    state, `perf.sh … focus focusfast rows rowsfast` with 3 runs each for `main` and the PR on the same emulator:
    jank % of each scenario rises by ≤ 1 point and p90 by ≤ 2 ms. If the user allows a TA1 run, tv-performance AC-8
    (focus ≤ 2 %, focusfast ≤ 3 %) and AC-31 (rows ≤ 4 %, rowsfast ≤ 6 %) still hold.
    *Amended (user, 2026-12-01; project perf-gate rule, tv-performance §3.3):* the emulator gate is a **rough
    check**: rounds interleaved with `main` on the same emulator, no big regression, i.e. jank within ~3 points and
    p90 within ~3 ms per scenario. The precise TA1 limits above (≤ 1 point / ≤ 2 ms and the absolute targets) are
    checked once **before the release** on the user's TV, with permission, not per PR.
41. **AC-41** No regressions: AC-16…AC-30 and the tests of AC-29 stay green unchanged, except tests listed in the PR
    description that sample pixels within `FocusGlowBleed` outside a focused card on TV (each updated with its reason,
    none deleted). `./gradlew prePr` passes.
42. **AC-42** Edge to edge (UI, TV, amendment §3.5a): inside the app shell a destination fills the window (the shell
    applies no padding) and receives the 48/27dp safe area as `safeContentPadding`; a card scrolled partly past the
    start, top or bottom of a scroller that takes it as `contentPadding` is drawn up to the screen edge (pixel check;
    before: cut at 36dp / 15dp). Home's list fills the screen with its first row at 27dp and first card at 48dp;
    Settings, Channel, Playlist (and Sign-in, Update, Licenses by code) apply the safe area exactly once.
43. **AC-43** Pivot (UI, TV, Remote, §3.5a P1): in a Home row with more cards than fit, Right moves the focused card to
    x = 48dp (the start safe area); Down pins the next row with its header at y = 27dp; at the ends the pivot clamps.
44. **AC-44** Rhythm (UI, TV, R4a): in Home the title→card gap is 12…20dp, identical in every row, and the gap from a
    row's cards to the next title is ≥ 2× it (≥ 36dp).

## 5. §3 security checklist

| §3 item | Applies? | How |
|---|---|---|
| 1 Network / TLS | Yes (negative) | No network: fonts are bundled; no Google Fonts CSS, no remote icons (designsystem §5 item 1 kept). |
| 2 Tokens | No | — |
| 3 Auth-header isolation | No | — |
| 4 Backups | No | Stores nothing; reduced-motion is read from system settings, not persisted. |
| 5 Android components | Yes (negative) | No new components or permissions; `Settings.Global` read needs no permission. |
| 6 Updates | No | — |
| 7 Remote JS / WebView | No | — |
| 8 Logs | Yes (negative) | No logging added. |
| 9 Privacy | No | No third-party services. |
| 10 Supply chain | **Yes** | Fonts are binary inputs parsed by native font engines (Minikin/FreeType on Android, Skia on Desktop). Mitigations: only two upstreams (`rsms/inter` v4.1 release asset, `google/fonts` at a pinned commit); upstream SHA-256 and every produced file's SHA-256 in `fonts.lock`, verified by AC-10 on every `prePr`; reproducible `subset.sh` with a pinned `fonttools` version, run by a developer, never by Gradle; no new Gradle dependencies or repositories, `verification-metadata.xml` unchanged; licence OFL 1.1, no Reserved Font Name, embedding allowed (`fsType` 0), licence texts committed and attributed in `NOTICE` (AC-11). Font updates are reviewed like dependency bumps (lock diff + upstream release notes). |
| 11 R8 / debuggable | Yes (indirect) | Compose resources fonts are assets, no reflection; `prePr` builds release variants; the PR checks text renders in Manrope/Inter in a release build on the TV emulator. |
| 12 DIAL / cast | No | — |

## 6. Dependencies

- **Tasks**: `designsystem` (merged). Touches code of merged tasks (`features-public`, `settings-feature`,
  `app-shells`, `auth` tests) only as listed in §8; no behaviour change there.
- **Libraries**: none new. Compose resources (`components-resources`) already provide `Font(Res.font.*)` in
  `commonMain`; `Animatable` / `CubicBezierEasing` come from `animation-core`, already on the classpath through
  `compose-foundation`. If the build requires declaring it explicitly, it is the same JetBrains artefact version
  and the PR lists any resulting `verification-metadata.xml` change.
- **Tools**: `fonttools` (pinned) only for `core/resources/fonts/subset.sh`, outside the build.
- **Downstream**: `cards-and-rows-restyle`, `navigation-restyle`, `player-overlay-restyle`, `tv-home-hero`,
  `screens-restyle` consume the new tokens (`gutter`, `pill`, `live`, `scrim`, `surfaceActive`, `labelSmall`,
  `telvyElevation`, `tabularNumbers`, motion rules).
- Module dependency rule (plan §2) unchanged: `:core:designsystem` stays a leaf depending on `:core:resources` and
  Compose only; the Android actual of `rememberReducedMotion` uses the platform `Settings` API.

## 7. Resolved decisions

All proposals below were accepted by the user.

1. **Static or variable fonts?** — *Decided: static.* Variable is smaller (measured ~290 KB vs ~423 KB for the
   subset) but relies on `FontVariation` support of Compose resources on Android and Skia; static weights render
   identically and fit the 512 KiB budget. Switching later is a resource swap behind `rememberTelvyFontFamilies()`.
2. **Keep or remove `lightTelvyColors()`?** — *Decided: remove* in PR-D1. It is unused by the apps, was never
   designed, and would fail AC-2/AC-3. A light theme later = `ThemeVariant.Light` + a palette mapping that passes the
   same contrast tests.
3. **Segment marker colour once primary is gold?** — *Decided: `segmentMarker` = `#4ADE80`* (green, close to
   SponsorBlock's sponsor green); the old `#FFD600` would be indistinguishable from the gold played range. Final
   per-category colours are `player-overlay-restyle`'s call.
4. **Ring outside or inside the element?** — *Decided: outside* (content and thumbnail edges stay uncovered, as in
   the concept's spread shadow), with `focusBleed` handling clipping. Inside would avoid clipping but cover 5dp of
   every thumbnail.
5. **Focus scale 1.04 (concept) or 1.05 (v1)?** — *Decided: 1.04 default* plus the 7dp-per-side cap, so wide rows
   and large tiles never overflow `FocusBleed`; call sites passing explicit scales (`1.02f`, `1f`) keep them.
6. **Glow on phone/desktop?** — *Decided: no glow anywhere.* Focus is not drawn for mouse/touch, and Remote mode on
   desktop (keyboard) should look like TV. *Amended (user, 2026-12-01, "давай попробуем вариант 1"):* focused cards on
   **TV** get a cheap gradient glow (§3.7.1, PR-D3); phone and desktop still have no glow (§7.1 G-3).
7. **Reduced motion on Desktop?** — *Decided: not detected (false)*; there is no portable JVM API. Android uses
   `ANIMATOR_DURATION_SCALE`. A settings toggle can feed `TelvyMotion.reduced` later.
8. **Third accent (cyan) for links/channel names?** — *Decided: no.* Two accents with distinct meaning (gold =
   action/selection/progress, vermilion = focus) plus `live`; channel names use `onSurfaceVariant`.
9. **TV metadata ≥ 16sp (review)?** — *Decided: keep the uniform 1.25 TV factor* (`labelMedium` = 15sp on TV);
   card metadata can move to `bodySmall`/`bodyMedium` in `cards-and-rows-restyle` if 15sp reads too small on the
   device matrix.
10. **Inter weight 500?** — *Decided: not bundled.* 400/600/700 cover body, labels and emphasis; adding a weight is
    one file + lock entry if a restyle needs it.

### 7.1 Focus glow decisions (amendment)

All decided by the user on PR #84 (2026-12-01), accepting the recommendations.

- **G-1 Intensity** — *Decided: 35 %* peak alpha of `focusGlow` (the concept's value). **Fine-tuning**: PR-D3 may
  adjust it from TV-emulator screenshots within ±10 % of 35 %, i.e. 31.5–38.5 % alpha, and only to a value that still
  passes AC-31. *Shipped: 37 %* (PR-D3): with the G-7 shape the peak sits right next to the ring, and 38 % gives
  2.996:1 on `surface` in AC-31's colour math, so 37 % (3.05:1) is the highest whole percent that passes.
- **G-2 Extent** — *Decided: 20dp*; *amended (user, PR-D3): 28dp* (`strokes.focusGlow`; inside the guide's 2–32dp
  glow level; `FocusGlowBleed` 35dp fits the 40dp TV gutter).
- **G-3 Where** — *Decided: cards only, TV only.* `TelvyCard` (video, channel, playlist cards and the TV "All" tile);
  buttons, chips, navigation items, rows, tabs and player controls keep ring + scale; phone and desktop (including
  desktop Remote/keyboard mode) have no glow.
- **G-4 Row edges** — *Decided: grow the bleed to `FocusGlowBleed` on TV (35dp after G-2), do not clip the glow*
  (`containerFocusBleed`); a partly scrolled-out card may show up to 35dp beyond a row's edge, inside the overscan.
- **G-5 Colour source** — *Decided: fixed brand accent* `focusGlow`; no colour taken from the thumbnail.
- **G-6 Pressed state** — *Decided: keep the glow while pressed* (unchanged alpha; the pressed overlay of §3.7 already
  differs).
- **G-7 Shape** — *Decided (user, PR-D3, 2026-12-01): the card's rounded-rect shape, peak right outside the ring,
  linear falloff, no gap, no platform shadow.* *Amended (user, TV spacing PR, 2026-12-02)*: the glow no longer
  dictates the header gap — the row title sits 16dp above the cards and the glow may slightly overlap it (G-8).
  Compared on a 1920×1080 TV emulator: the first ellipse (peak under the
  card, ≈ 20 % next to the ring) was barely visible; an ellipse at 38 %/28dp, a variant with a gap after the ring, and
  a coloured `graphicsLayer` shadow were also shown. The platform shadow was rejected: invisible at the default theme
  shadow alphas; with them raised, the spot shadow sits only below the card and the ambient one is faint. Skia on
  Desktop also looks different, and it needs a layer per card.
- **G-8 Header proximity** — *Decided (user, TV spacing PR, 2026-12-02): "header→cards gap small, a slight overlap
  with the glow is acceptable; the gap between rows/groups clearly larger than header→cards"* (Gestalt proximity):
  16dp title→cards, 40dp cards→next title on TV (§3.7.1 row headers, cards-and-rows-restyle R4a, AC-44). Replaces
  PR-D3's 48dp header clearance.

## 8. Migration plan and implementation PRs

Principles: keep existing role and style **names** so token-using code restyles itself; add new roles/styles
additively with defaulted parameters; keep `focusHighlight`'s signature so its call sites do not change; migrate
hard-coded colours only where the new palette would otherwise regress (`LiveRed` fails AA, `SegmentColor` merges with
gold); leave everything else to the restyle tasks.

**PR-D1 — tokens, fonts, theme plumbing** (AC-1…AC-15, AC-29, AC-30)

- `.theme`: `TelvyPalette` (internal), `ThemeVariant`, `telvyColors`, new `TelvyColors` roles and values, remove
  `lightTelvyColors`; `TelvyRoot(themeVariant)`.
- Fonts in `:core:resources` (+ `fonts/` provenance dir), `TelvyFontFamilies`, `rememberTelvyFontFamilies`,
  `telvyTypography(deviceType, fonts)`, `bodySmall`, `labelSmall`, `tabularNumbers`.
- `TelvyShapes.pill`, `TelvyStrokes`, `ElevationLevel` + `telvyElevation`, `TelvyMotion` + `rememberReducedMotion`,
  `TelvyStates` (`TelvyIndication` and the `DisabledAlpha` constants read it), `AdaptiveInfo.gutter`.
- Call sites: `PlayerOverlay` LIVE → `live`/`onLive`; `PlayerTimeline` segments → `segmentMarker`.
- `HardcodedColor` detekt rule; `NOTICE`; designsystem.md §2 cross-reference.
- Visible effect: whole app turns warm-dark with gold primary and new fonts; focus ring turns vermilion (still v1
  single ring until PR-D2 — acceptable for one PR's lifetime on main).

**PR-D2 — focus states v2** (AC-16…AC-30)

- `FocusHighlightNode`: double ring outside bounds, scale cap, `Animatable`-based draw-phase animation, reduced motion.
- `FocusBleed`, `FocusMaxScaleGrowth`, `focusBleed()`; applied with matching `contentPadding` to `ContentRow`,
  `ContentGrid` (`:core:ui`), the Home/Library/Channel `LazyColumn`s that stack rows, the settings section/detail
  lists and any other lazy container with `focusHighlight` items found by `grep focusHighlight` at implementation
  time (listed in the PR).
- State matrix on `TelvyButton`, `TelvyChip`, `TelvyCard` (pill shapes, outline, selected vs focused).
- `InfiniteAnimation` detekt rule.
- Test updates of AC-30.

**PR-D3 — focus glow** (AC-31…AC-41; amendment §3.7.1, after this spec amendment is merged)

- `.theme`: `TelvyColors.focusGlow` (appended, defaulted), `TelvyStrokes.focusGlow`.
- `FocusHighlightNode`: optional rounded-rect glow (cached nine-slice, same `progress`), Remote + TV gating; `focusHighlight(glow)`,
  `FocusGlowBleed`, `focusBleed(bleed)`, `containerFocusBleed`; bring-into-view growth for glow nodes.
- `TelvyCard` passes `glow = true`; `ContentRow`/`ContentGrid` and the vertical scrollers that stack them switch to
  `containerFocusBleed` (both axes for `ContentRow`), listed in the PR.
- Tests of AC-31…AC-39 and AC-41; AC-40 measured on a TV emulator (TA1 only with the user's permission), with the
  before/after table, and TV-emulator before/after screenshots of Home (first row, a middle row, the "All" tile), a
  channel grid and search results in the PR description.

Each PR description includes before/after screenshots of Home, a channel, settings and the player overlay on the
Android TV emulator, a phone emulator and Desktop, the release APK size delta (expected ≈ +0.2 MB compressed), and
the `prePr` result. Later restyle tasks (§2) build on both PRs.
