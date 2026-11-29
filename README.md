# Telvy

A YouTube client for Android TV, Android mobile and desktop (Windows, macOS, Linux), built with
Kotlin Multiplatform and Compose Multiplatform. Licensed under [GPL-3.0](LICENSE).

The roadmap, architecture and mandatory security requirements are in [`telvy-plan.md`](telvy-plan.md) (in Russian).

## Building

Requirements: JDK 21 and the Android SDK (`ANDROID_HOME` or `local.properties` with `sdk.dir`).

```bash
./gradlew prePr                                   # mandatory before publishing/updating a PR (see below)
./gradlew check                                   # detekt + ktlint, Android lint, unit tests
./gradlew koverHtmlReport                         # merged coverage report: build/reports/kover/html
./gradlew :app:android:assembleFullDebug          # Android APK (flavors: full, foss)
./gradlew :app:desktop:run                        # run the desktop app
```

## Pull requests: local checks are mandatory

There is no CI. Before publishing or updating a pull request, run:

```bash
./gradlew prePr
```

It runs detekt/ktlint, Android lint, unit tests, Kover reports, dependency verification (on every resolved
dependency), all four Android variants (`full`/`foss` × debug/release) and the desktop app image for the current OS,
plus the Android security checks: `check<Variant>ManifestSecurity` (merged manifest rules), `checkFossDependencies`
(no Google/Firebase proprietary artifacts in any `foss` configuration), `checkNetworkSecurityConfig`,
`checkFoss{Debug,Release}NoGoogleServices`, `checkFullDependencies` (Crashlytics only) and
`checkNoFirebaseConfigCommitted`, and the `build-logic` tests.

## Firebase Crashlytics (`full` only)

No Firebase credentials are committed. Without `app/android/src/full/google-services.json` (the default) the build
works and Crashlytics reports capability `Unavailable`. With that file (git-ignored) the Google-services and
Crashlytics Gradle plugins are applied to `full`; mapping files are uploaded only with
`-Ptelvy.crashlytics.uploadMapping=true`. `build-logic/convention/src/test/resources/google-services.fake.json` is a
fake config for checking the configured build. See `docs/specs/crash-reporting.md`.
A PR may only be published when `prePr` passes, and its description must say so, including the OS it was run on.
OS-specific changes must additionally be checked by hand on the other desktop OSes.

## Dependency verification

Every dependency is checked against `gradle/verification-metadata.xml` (SHA-256). After adding or updating a
dependency (including Dependabot PRs), regenerate it and review the diff. `-Ptelvy.allDesktopTargets` makes the
build resolve the native artifacts of every desktop OS so they are all recorded:

```bash
./gradlew --no-configuration-cache --write-verification-metadata sha256 -Ptelvy.allDesktopTargets \
  prePr
```

## YouTube fixtures and live smoke test

`:data:youtube-newpipe` tests replay recorded HTTP fixtures offline. Two developer-only tasks talk to real YouTube and
are not part of `check`/`prePr`:

```bash
./gradlew :data:youtube-newpipe:recordFixtures    # re-record (optionally -PfixtureTests='*SearchFixtureTest*')
./gradlew :data:youtube-newpipe:liveSmokeTest     # YouTubeSourceContract against real YouTube
```

Review the fixture diff after recording: `FixtureScanTest` fails on cookies, `visitorData` or `ip`/`pot` values.

`:data:youtube-innertube` (signed-in account data) replays fixtures the same way. They are currently synthetic
(`data/youtube-innertube/tools/generate_synthetic_fixtures.py`). Recording and the live smoke test need a **dedicated
test Google account** (never a personal one), signed in through the device flow printed on the console:

```bash
TELVY_FIXTURE_VIDEO=<videoId> TELVY_FIXTURE_PLAYLIST=<private playlist of the account> \
TELVY_FIXTURE_PRIVATE_TERMS='<channel ID>,<other identifying strings>' \
  ./gradlew :data:youtube-innertube:recordFixtures
TELVY_LIVE_VIDEO=<videoId> TELVY_LIVE_CHANNEL=<channelId> TELVY_LIVE_PLAYLIST=<playlistId> \
  ./gradlew :data:youtube-innertube:liveSmokeTest
```

Review the diff after recording: `PrivacyTest` (AC-31) fails on credentials, cookies, `visitorData`/`cpn`/`ei`,
e-mail addresses and the private terms.

## Third-party fixtures and live smoke tests

SponsorBlock, Return YouTube Dislike and DeArrow tests replay response bodies recorded once in
`data/thirdparty-testing/src/jvmCommonMain/resources/thirdparty` (see its `README.md`). Developer-only tasks, not part
of `check`/`prePr`:

```bash
./gradlew :data:sponsorblock:recordFixtures :data:ryd:recordFixtures :data:dearrow:recordFixtures  # optional TELVY_FIXTURE_VIDEO=<id>
./gradlew :data:sponsorblock:liveSmokeTest :data:ryd:liveSmokeTest :data:dearrow:liveSmokeTest
```

## Project layout

- `build-logic/` — convention plugins: `telvy.kmp.library`, `telvy.compose`, `telvy.android.application`,
  `telvy.desktop.application`, `telvy.detekt`, `telvy.kover`.
- `gradle/libs.versions.toml` — version catalog.
- `core/`, `app/shared` (common app UI + Koin graph), `app/android`, `app/desktop` — modules (see the plan for the
  full structure).
- `tools/detekt-rules` — custom detekt rule set `telvy-security` (forbids custom TrustManager/HostnameVerifier,
  SSL-error overrides and WebView JS bridges); applied to every module, and `check` runs every per-source-set
  detekt task.
- `player/mpv` — Desktop player on libmpv. Its natives are pinned in `player/mpv/natives.lock.toml` and downloaded
  (SHA-256-verified, Gradle-cached) by `:player:mpv:prepareMpvNatives`; while the repository is private, the first
  download needs `GH_TOKEN=$(gh auth token) ./gradlew …`. Currently locked for macOS only (spec player-mpv §7
  decision 14). `./gradlew :player:mpv:runMpvPrototype -PmpvArgs="<video> <audio|-> <auto|gl|sw> <measure|stress|focus|interactive>"`
  opens the rendering prototype (media: `player/mpv/fixtures/generate.sh prototype`).
- `tools/libmpv` — recipe that builds the libmpv natives from pinned sources (see its README).
