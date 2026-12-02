# Spec: tv-performance

Performance task from the TV UI audit of 2026-12-01 (Philips Google TV TA1). The user reported that the redesigned
UI (designsystem-v2, cards-and-rows-restyle, navigation-restyle, player-overlay-restyle, tv-home-hero,
screens-restyle) feels laggy on the TV. The audit measured it before proposing fixes; its numbers are in §1.1.
Status: **accepted**. The user approved fixes F1–F6 as three PRs in this order (§7 decision 1): (1) a
non-debuggable locally signed build plus a Baseline Profile, (2) the player overlay, (3) the Home rows. This spec
covers all three; §3 and §4.1 are what PR 1 implements, §4.2 and §4.3 hold the targets PR 2 and PR 3 must meet (their
details go into player-overlay-restyle and cards-and-rows-restyle). Implementation PRs reference the `AC-n` IDs
below in test names or KDoc and in their descriptions.

## 1. Goal

Smooth D-pad navigation on a weak Android TV: Home, the navigation drawer, search and the player overlay keep up
with a held D-pad key, and a cold start shows Home in well under a second.

### 1.1 Measured baseline (audit)

**Device**: Philips Google TV TA1: MediaTek MT5896, 4 cores, 2.8 GB RAM, Android 14 (API 34), 32-bit ARM userspace,
UI at 1920×1080 on a 4K panel, 60 Hz (50 Hz while 25/50 fps video plays).
**Method**: §3.3. Each value pools 3 runs from a fresh process. Jank % = frames that missed their deadline
(`dumpsys gfxinfo`, "Janky frames"), then p50 / p90 / p99 frame time in ms.

| scenario | debug (what the user ran) | release, uncompiled | release + bundled library profiles | release + app-trained profile |
|---|---|---|---|---|
| focus | 23.2% · 21/57/200 | 4.3% · 12/20/36 | 1.1% · 10/14/21 | 0.5% · 9/11/20 |
| focusfast | 51.3% · 36/109/450 | 8.5% · 20/20/48 | 1.4% · 10/16/27 | 1.0% · 9/13/20 |
| rows | 38.8% · 24/300/600 | 12.9% · 19/38/101 | 7.2% · 10/21/46 | 4.5% · 10/21/34 |
| rowsfast | 90.0% · 250/650/950 | 24.0% · 20/48/125 | 11.8% · 14/24/61 | 7.5% · 12/21/44 |
| drawer | 22.5% · 20/81/400 | 5.3% · 11/20/27 | 0.3% · 9/12/21 | 0.0% · 9/11/14 |
| player | 71.0% · 53/93/400 | 45.2% · 18/53/81 | 19.6% · 12/38/61 | 13.1% · 11/36/65 |
| search | 37.2% · 30/125/200 | 9.6% · 11/32/57 | 3.9% · 6/13/32 | 3.6% · 6/12/23 |
| cold start, median ms | 4214 | 482 | 462 | 430 |

"Uncompiled" is a sideloaded release before ART's idle dexopt (`verify`). "Bundled library profiles" is the same
build after ProfileInstaller wrote the AndroidX/Compose profiles shipped in the APK and `speed-profile` compiled them.
"App-trained" approximates an app Baseline Profile (a profile trained by these scenarios). Idle Home with the hero
renders 0 frames in every build. GPU frame time p50 is 7–9 ms in Home scenarios, so Home is CPU-bound.

### 1.2 Root causes (ranked) and the fix per PR

1. The **debug build** (debuggable ART, no R8) is 3–6× jankier than release, and its cold start is 4.2 s (PR 1, F1).
2. There is **no app Baseline Profile**. Only library profiles ship, and a sideloaded APK is compiled only when ART runs
   its idle maintenance dexopt (PR 1, F2).
3. The **player overlay** still janks when fully compiled. Progress (every 250 ms) recomposes the whole overlay, the
   overlay is composed from scratch on each show, and a full-screen scrim over 4K video stalls the GPU (PR 2, F3–F5).
4. In **Home rows**, a row or card entering the screen lays out its text and runs a `BoxWithConstraints`
   subcomposition per thumbnail and per row in one frame (PR 3, F6).

Checked and not a cause: focus ring/scale (draw phase only, no blur/glow), hero backdrop (`drawWithCache`, no blur),
drawer reveal (draw phase), Compose stability (0 non-skippable restartable composables in core:ui, designsystem,
home, search, player-ui, app:shared), Coil (sized decodes, hardware bitmaps, bounded caches), fonts (six ~60 KB static
TTFs).

*Amended by [designsystem-v2](designsystem-v2.md) §3.7.1 (user, 2026-12-01):* focused TV cards now draw an
unblurred radial-gradient glow in the draw phase (no offscreen pass). Its gate is designsystem-v2 AC-40: on a TV
emulator, `focus`, `focusfast`, `rows` and `rowsfast` jank rises by ≤ 1 point and p90 by ≤ 2 ms versus `main`; AC-8
and AC-31 below are re-checked on the TA1 only if the user allows it.

*Amended by [navigation-restyle](navigation-restyle.md) §3.8:* the expanded TV drawer draws a gradient
scrim (cached brush, no per-frame allocation) over the content in the draw phase. Its gate is navigation-restyle AC-40:
a rough check on a TV emulator (`drawer` and `drawerback`, in rounds interleaved with `main`, no big regression: jank
within ~3 points, p90 within ~3 ms). AC-8 below (drawer ≤ 2 %) is checked on the TA1 once before the release, with the
user's permission.

### 1.2a Rows regression after the TV spacing audit (0.1.1)

The 0.1.0 TA1 recheck (A/B on the same TV, 472557a → c44c4d6) found rows 1.3 → 3.8 % and rowsfast 1.9 → 4.1 % jank,
p90 12 → 17 ms, caused by #97 (TV spacing). The framestats of those runs show where it went: the UI thread is
unchanged (animation + traversal ≈ 2.2 ms per frame), while the GPU time per frame (issue → GPU completed) rose from
5.1 to 6.5 ms in rows (p90 6.2 → 9.0 ms) but only from 5.0 to 5.5 ms in focus. The slow rows frames spend 8–10 ms on
the GPU after the swap, so the TA1 is **fill-bound** there. Cause: the vertical pivot (designsystem-v2 §3.5a P1) pins
the focused row at the top, so the next row's thumbnails stay on screen as well. A vertical scroll redraws about twice
the thumbnail area of the old "scroll until visible" (the focused row at the bottom, the row above cut at its text).
Every thumbnail pixel was filled five times: the window background, the app background, the card `surface`, the
`TelvyImage` placeholder and the image. One extra row of four 448×252 px thumbnails at five fills is ≈ 2.2 Mpx
per frame, about the measured +1.4 ms on the TA1 GPU.
Not a cause: on a TV emulator (Perfetto, 20-row Home; 5 rows clamp the pivot), the vertical pivot changes neither the
frames per move nor the UI-thread or RenderThread work. A desktop probe shows that no visible row recomposes or
re-measures on a pivot scroll; only the entering row composes. Keys, `contentType` and nested prefetch (AC-30, AC-32)
hold. The emulator's GPU (host or SwiftShader) is not fill-bound, so it does not show the regression at all.
Fix (§7 decision 9, AC-33): thumbnails are painted over the background only (3 fills instead of 5); the pivot look is
unchanged.

*Perf-gate rule (user, 2026-12-01):* only PRs that change hot rendering paths (focus, rows/cards, the player overlay,
the drawer) are measured. On a TV emulator that is a rough check: no big regression (jank within ~3 points, p90 within
~3 ms), in rounds interleaved with `main`. The precise measurement runs on the user's TV once before a release, all
scenarios, only with permission.

## 2. Out of scope

- Visual changes to Home, cards, focus or the hero. PR 2 changes only the player scrim (§7 decision 3).
- Release signing for distribution (the `packaging` task); `release` stays unsigned in the repository build.
- Macrobenchmark *measurement* tests and CI for them. §3.3 measures on a real TV by script.
- Desktop performance.
- Play-store-only mechanisms (cloud profiles, `.dm` delivery).

## 3. Public interfaces (PR 1)

### 3.1 `benchmarkRelease` build type (`build-logic`, `telvy.android.application`)

- `benchmarkRelease` = `initWith(release)` (R8, resource shrinking, `isDebuggable = false`) plus `isProfileable = true`,
  `matchingFallbacks += "release"`. It uses the same application IDs as `release` (`tv.telvy`, `tv.telvy.foss`).
- **Signing** (`LocalSigningRules`). It uses an external keystore when all four of `telvy.signing.storeFile`,
  `telvy.signing.storePassword`, `telvy.signing.keyAlias` and `telvy.signing.keyPassword` are set in the git-ignored
  `local.properties` or as environment variables (`TELVY_SIGNING_STORE_FILE`, `…_STORE_PASSWORD`, `…_KEY_ALIAS`,
  `…_KEY_PASSWORD`; the environment wins). Otherwise it uses AGP's debug keystore (`~/.android/debug.keystore`), the
  same key as `debug`, so `adb install -r` replaces a debug install and keeps its data. The build fails (no silent
  fallback) when only some keys are set, when the keystore does not exist, or when it lies inside the repository
  (relative paths resolve against the repository and are therefore rejected). Passwords never appear in
  `toString()`.
- The **updater** (`full` only) still compares the downloaded APK's signing certificate with the installed one
  (updater spec), so a locally signed `fullBenchmarkRelease` rejects official updates. It stays fail-closed.
- `nonMinifiedRelease` (unminified copy of `release`, signed the same way) is the build the Baseline Profile plugin
  installs to generate profiles. It is declared by the convention plugin so its settings are explicit. It is **never
  distributed**, neither to users nor installed on a user's TV: it is not minified and it exports
  `ProfileInstallReceiver` (§3.2, AC-5). It exists only to generate profiles on an emulator.

### 3.2 Baseline and Startup Profile

- **Consumer**: `:app:android` applies `androidx.baselineprofile` (via the convention plugin) with
  `mergeIntoMain = true`, `saveInSrc = true` and `automaticGenerationDuringBuild = false`, and uses the producer only
  for `fossRelease` (`variants { create("fossRelease") { from(:baselineprofile) } }`). The generated
  `app/android/src/main/generated/baselineProfiles/{baseline-prof.txt,startup-prof.txt}` are committed and packaged
  into every release-like variant of both flavors (the app code is the same; `foss` lacks only Firebase/updater
  classes). `androidx.profileinstaller` is an explicit dependency.
- **Producer** `:baselineprofile` (`com.android.test` via the new `telvy.android.test` convention plugin, flavor
  `foss` only). `BaselineProfileGenerator` has a `startup` test (cold start to Home, `includeInStartupProfile = true`)
  and a `tvJourneys` test (start, browse Home rows and cards, drawer, search, restart, open a Home video, hide/show the
  overlay and move focus in it, restart, then open a fixed VOD through the `telvy://video/<id>` deep link and do the
  same, so the VOD/DASH player paths are covered even when Home's cards are live streams). `TvJourneys` checks that Telvy is in the foreground before every key batch and
  fails rather than pressing keys elsewhere.
- **Regeneration** (developer task, not in `prePr`), on a TV emulator (API 33+), never on a user's device:
  `ANDROID_SERIAL=emulator-<port> ./gradlew :app:android:generateBaselineProfile`. `ANDROID_SERIAL` is mandatory
  whenever any physical device is connected, because connected tests otherwise install on every device.
- **ProfileInstallReceiver** (security §3.5, app-shells §7 decision 3). Macrobenchmark flushes ART profiles through
  AndroidX `ProfileInstallReceiver`, which the app removes. The removal moves from `src/main` to
  `app/android/profile-removal/AndroidManifest.xml`, which the convention plugin adds to **every variant except
  `nonMinifiedRelease`**. `nonMinifiedRelease` instead gets `app/android/profile-generation/AndroidManifest.xml`: the
  receiver, requiring `android.permission.DUMP`. Both are added through the variant API: a `tools:node="remove"` in
  `src/main` is applied after merging and would strip the receiver from every variant, and the baselineprofile plugin
  wires the generation build type's sources itself. `release`, `debug` and `benchmarkRelease` are unchanged. They
  have no receiver, and ProfileInstaller still installs the bundled profile at startup.

### 3.3 Measurement (`tools/tv-perf`)

- `ANDROID_SERIAL=<tv> tools/tv-perf/perf.sh <out> cold focus focusfast rows rowsfast drawer drawerback player search` runs
  each scenario 3× from a fresh process (`am force-stop` + `am start`, never `pm clear`) and saves
  `dumpsys gfxinfo` per run. `tools/tv-perf/summarize.py <out>…` prints the §1.1 table. Scenarios:
  `focus` (12× → / 12× ← in the first row, 350 ms apart), `focusfast` (15/15 at 120 ms, ≈ a held key), `rows`
  (8× ↓ / 8× ↑, 450 ms), `rowsfast` (10/10 at 150 ms), `drawer` (open/move/close ×3), `drawerback` (as
  `drawer`, but Back closes it; added by navigation-restyle §3.8), `player` (overlay hide/show ×4,
  focus moves, hidden seeks while playing), `search` (type, submit, move through results), `cold` (5 cold starts,
  `am start -W` TotalTime).
- The script refuses to run without `ANDROID_SERIAL`. It checks that Telvy is in the foreground before every key batch
  and before every key that can leave a screen (BACK, CENTER, ENTER), and aborts otherwise. Never use Android Studio
  screen mirroring on the TA1: it crashes the TV's codec HAL.
- **Measured state for the targets**: `./gradlew :app:android:assembleFossBenchmarkRelease`, then
  `adb install -r --no-incremental` (an incremental install inflates cold starts about 4×). Then
  `adb shell pm art clear-app-profiles tv.telvy.foss`, start the app once and wait 10 s (ProfileInstaller writes the
  bundled profile), force-stop, and `adb shell cmd package compile -m speed-profile tv.telvy.foss`. This is the state
  ART reaches by itself after its idle dexopt.
- **Perf gates in PRs** (user, 2026-12-01): only changes to hot rendering paths (focus, rows/cards, the player
  overlay, the drawer) are measured. Per PR this is a **rough check on a TV emulator**: rounds interleaved with a
  `main` build on the same emulator, in the measured state above, with no big regression (jank within ~3 points,
  p90 within ~3 ms per scenario). The precise measurement against the TA1 targets of §4 (all scenarios) runs once
  **before a release**, on the user's TV and only with the user's permission.

## 4. Acceptance criteria

### 4.1 PR 1: `benchmarkRelease` + Baseline Profile

- **AC-1** `./gradlew :app:android:assembleFossBenchmarkRelease` produces a signed APK whose manifest has no
  `android:debuggable="true"`, has `<profileable android:shell="true"/>` and the package `tv.telvy.foss`, and that
  contains `assets/dexopt/baseline.prof`. `prePr` assembles it and runs
  `check{Foss,Full}BenchmarkReleaseManifestSecurity` with the release rules (not debuggable, not testOnly).
- **AC-2** Signing follows §3.1: debug key by default; external key from `local.properties` or env (env wins); a
  partial configuration, a missing keystore or a keystore inside the repository (absolute, relative or via `..`)
  fails; passwords are not in `toString()` (`LocalSigningRulesTest`).
- **AC-3** No key material or password is added to a tracked file (`checkNoPrivateKeys` stays green; the only signing
  inputs are `local.properties` and the environment).
- **AC-4** `foss` stays free of Google/Firebase. `checkFossDependencies` also resolves
  `fossBenchmarkRelease{Runtime,Compile}Classpath`, `checkFossBenchmarkReleaseNoGoogleServices` passes, and the
  Firebase-task guard covers every `foss` variant, not only `fossDebug`/`fossRelease`. `:data:updater` stays absent
  from `foss`.
- **AC-5** The merged manifest of every variant except `nonMinifiedRelease` has no `ProfileInstallReceiver` (the
  `removed` rule). `nonMinifiedRelease` may contain only that receiver, exported only with
  `android:permission="android.permission.DUMP"`. Any other exported component, or that receiver without DUMP,
  still fails (`ManifestSecurityRulesTest`).
- **AC-6** `app/android/src/main/generated/baselineProfiles/baseline-prof.txt` and `startup-prof.txt` are committed,
  generated by `:baselineprofile` on a TV emulator (§3.2), and contain Telvy classes from Home, cards/rows, the drawer,
  search and the player overlay (`tv/telvy/feature/home/`, `tv/telvy/core/ui/`, `tv/telvy/app/`,
  `tv/telvy/feature/search/`, `tv/telvy/feature/player/`).
- **AC-7** `:baselineprofile` compiles and passes detekt and lint in `prePr`. Its journeys check that Telvy is in the
  foreground before pressing keys.
- **AC-8** On the TA1, in the measured state of §3.3, `fossBenchmarkRelease` meets: jank focus ≤ 2%,
  focusfast ≤ 3%, drawer ≤ 2%, search ≤ 5%, rows ≤ 7%, rowsfast ≤ 10%, player ≤ 20%, and cold start median
  ≤ 700 ms. The PR description has the `summarize.py` table.
- **AC-9** README documents `benchmarkRelease` (build, `install -r`, compile, measure) and profile regeneration.

### 4.2 PR 2: player overlay (targets; details in player-overlay-restyle)

Design: player-overlay-restyle §3.3 (scrim) and §3.9.1 (progress, overlay kept composed).

- **AC-20** Playback progress no longer recomposes the overlay as a whole. Progress is `PlayerViewModel.progress`,
  not a `PlayerUiState` field; the seek bar reads it in the draw phase, the time label and chapter title through
  derived values, and it is frozen while the overlay (and, for the seek flash's own bar and time, the flash) is
  hidden. Verified with an internal
  composition probe (`LocalPlayerProbe`): 20 ticks of 250 ms on TV and Phone recompose neither the overlay nor the
  controls row, and the time label exactly once per second; while hidden, nothing recomposes
  (`PlayerPerformanceTest`).
- **AC-21** Showing the overlay does not compose it from scratch each time: it is created once, and 4 hide/show
  cycles recompose neither it nor its controls. Hidden, it has no semantics nodes and focus search never enters it;
  a hide does not move focus (no invisible focus animation); on show, play/pause is focused as before (`PlayerPerformanceTest`, and the unchanged
  `PlayerScreenTest`/`PlayerOverlayRestyleTest` focus, Back and semantics tests).
  *Extended by [progressive-seek](progressive-seek.md) (AC-12):* the seek preview is a separate `PlayerViewModel.scrub` flow, not a
  `PlayerUiState` field, and follows the same rules.
- **AC-22** The scrim is drawn only as a bottom band and a top band (user decision, §7 decision 3), each the
  background of its panel; player-overlay-restyle §3.3 and its AC-5 are amended (AC-5 pixel test unchanged).
- **AC-23** TA1, measured state of §3.3, before = `main` and after = the PR, measured the same way: player p99
  ≤ 50 ms, at most half as many janky frames per run as before, and jank ≤ 12% (amended, §7 decision 7). Other
  scenarios do not regress by more than 1 point. The PR description has the before/after `summarize.py` table.

### 4.3 PR 3: Home rows (targets; details in cards-and-rows-restyle)

Design: cards-and-rows-restyle §3.3 R6.

- **AC-30** No `BoxWithConstraints` per thumbnail (`TelvyImage`) or per row (`ContentRow`): a card composes its
  image in its own composition, without a measure pass, and the image loader requests `bestFor(resolved width)`
  (`ThumbnailSizeInterceptor`, before the URL policy). Card descriptions are built in `semantics {}` with unchanged
  texts. Lazy items of rows, grids and Home have a `contentType` (Home rows share one type; notice, paging and
  Refresh have their own), and a row's `LazyListState` (`rememberContentRowState`) prefetches as many nested cards
  as fit the window (`RowsPerformanceTest`).
- **AC-31** TA1, measured state of §3.3: rowsfast jank ≤ 6%, rows ≤ 4%. Other scenarios do not regress by more than
  1 point. Measured once before the release, all scenarios, with the user's permission (§7 decision 8). PR 3 itself
  gives a rough emulator check of the scenarios on the changed paths (cold, focus, focusfast, rows, rowsfast): no
  regression beyond ~3 points of jank or ~3 ms of p90, in rounds interleaved with `main`.
- **AC-32** Re-created but equal rows and cards do not recompose. Home rebuilds every row on each feed update;
  `PersonalRow`, `HomeSection` and `ContinueWatchingRow` are `@Immutable`, `RowContext` is a `@Stable` data class,
  Home's callbacks are remembered, and `compose-stability.conf` (applied by `telvy.compose`) declares the immutable
  `core:model` and YouTube API models stable. Verified with `LocalRowProbe`: when row 2 loads its next page, row 1
  recomposes neither its body nor any card (only the first card once, when its initial-focus modifier is dropped),
  and a `VideoCard` given an equal re-created `Video` does not recompose (`HomePerformanceTest`,
  `RowsPerformanceTest`).

- **AC-33** (0.1.1, §1.2a) A loaded thumbnail on TV is painted over the row background only: `VideoCard` and
  `PlaylistCard` pass `opaqueTopAspectRatio = 16/9` to `TelvyCard` (no `surface` fill under the thumbnail), and
  `TelvyImage` draws its `surfaceVariant` placeholder only until the image is loaded (the state is read in the draw
  phase, so loading recomposes nothing; with crossfade, off TV, the placeholder stays). Verified with a
  half-transparent test image: the placeholder shows while loading, then the pixel is the image over the background,
  not over `surface`/`surfaceVariant` (`ThumbnailOverdrawTest`). Gate: rows/rowsfast as in AC-31 (TA1 once before the
  release, with permission); on the emulator a rough interleaved check plus the HWUI overdraw view.

### 4.4 Manual checks (PR 1 description)

- `prePr` passes, with its SHA. AC-8 table measured on the TA1. Which build was left on the TV.
- `fossBenchmarkRelease` installs over the user's `fossDebug` with `install -r` and keeps sign-in, history and
  settings.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | No | No network code. |
| 3.2 Tokens | No | — |
| 3.3 Auth-header isolation | No | — |
| 3.4 Backups | No | Manifest backup rules unchanged in every variant (`checkManifestSecurity`). |
| 3.5 Android components | Yes | `ProfileInstallReceiver` stays removed from `debug`, `release` and `benchmarkRelease`. Only `nonMinifiedRelease` (profile generation on an emulator, never distributed) declares it, exported only with `android.permission.DUMP` (shell/system only), enforced by `ManifestSecurityRules` (AC-5). |
| 3.6 Updates | Yes | `full` builds signed with a local key reject official updates (certificate mismatch), which is fail-closed. `foss` has no updater (AC-4). |
| 3.7 Remote JS | No | — |
| 3.8 Logs | Yes | Signing passwords are never rendered (AC-2). Release log levels unchanged. |
| 3.9 Privacy | Yes | The measurement script and journeys never clear data. Search history and resume points change only as during normal use. |
| 3.10 Supply chain | Yes | New dependencies `androidx.benchmark:benchmark-baseline-profile-gradle-plugin`, `benchmark-macro-junit4`, `androidx.test.uiautomator`, `androidx.profileinstaller` (explicit; already transitive), verified in `verification-metadata.xml`. Benchmark/UiAutomator live only in `:baselineprofile`. No secrets in the repository (AC-3). |
| 3.11 R8 | Yes | `benchmarkRelease` is `release` with R8 and `debuggable=false`; `release` is unchanged. |
| 3.12 DIAL/cast | No | — |

## 6. Dependencies

Merged: app-shells (manifest security), crash-reporting (foss/full guards), updater, and the redesign specs listed
above. PR 2 follows PR 1, and PR 3 follows PR 2, each rebased onto `main` after the previous one is merged.

## 7. Resolved decisions

1. **Order and split** (user): PR 1 = F1 + F2, PR 2 = F3 + F4 + F5, PR 3 = F6, each merged before the next starts.
2. **Signing** (user): no secrets in the repository. Use the debug keystore, or a key outside the repository via
   local properties or the environment.
3. **Player scrim** (user): only bands at the bottom and the top (F5). It changes the look and is the only visual
   change of this task.
4. **Build type name**: `benchmarkRelease`, the name the baselineprofile plugin uses for its measurement build, so
   there is one non-debuggable test build and not two.
5. **Profiles from `foss` only, merged into `main`**: one profile for both flavors. Generating from `full` would add only
   Firebase/updater startup paths.
6. **Targets** (§4) are set from the audit's measured states. AC-8 sits between the library-profile and
   app-trained-profile columns, with margin for run-to-run noise (±1–2 points).
7. **Player jank target** (user, PR 2). AC-23's original "player jank ≤ 10%" was amended to "p99 ≤ 50 ms, janky
   frames per run at least halved, jank ≤ 12%". Measured on the TA1 (5 runs, `main` f9e471f → PR): jank 14.9% →
   11.5%, p90 34 → 20 ms, p99 65 → 44 ms, janky frames per run ≈ 20 → 10. Jank % is janky / rendered frames, and F3
   removes the clean 4 Hz progress-tick frames (≈ 35% of the scenario's frames) from the denominator. The remaining
   janky frames are the visible focus-move animation and the show/hide frames drawn over 4K video (GPU
   back-pressure); removing them would change the look.
8. **Perf gates** (user, 2026-12-01). A PR measures only changes to hot rendering paths. On a TV emulator this is a
   rough check: no big regression (within ~3 points of jank and ~3 ms of p90), measured in rounds interleaved with
   `main`. The precise TA1 measurement of all scenarios happens once before a release, only with the user's
   permission.
9. **Rows pivot regression (0.1.1)**. The user's "pivot to start" look of #97 stays as it is, on both axes. The cost
   comes from what the pivot keeps on screen (two rows of thumbnails), not from how it scrolls, so a cheaper or
   snapping animation (option a) would not remove it, and the pivot causes no recomposition or relayout (option b,
   checked). A "comfort band" that scrolls only when the row leaves a band (option c) would bring back the old
   bottom-aligned look and was not needed. The fix removes two of the five fills under every thumbnail instead
   (AC-33). Follow-up candidate, not in 0.1.1: the window background under the full-screen app background is one more
   fill on every frame of every screen.
