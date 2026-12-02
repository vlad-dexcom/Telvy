# Telvy

A YouTube client for Android TV, Android mobile and desktop, built with Kotlin Multiplatform and Compose
Multiplatform. Releases ship for Android and macOS (Apple Silicon); Windows and Linux builds are not published yet. Licensed under [GPL-3.0](LICENSE).

The roadmap, architecture and mandatory security requirements are in [`telvy-plan.md`](telvy-plan.md) (in Russian).

## Install

Releases are on [GitHub Releases](https://github.com/vlad-dexcom/Telvy/releases/latest). Each release lists
`SHA256SUMS`; check a download with `shasum -a 256 -c SHA256SUMS --ignore-missing` (macOS) or
`sha256sum -c SHA256SUMS --ignore-missing` (Linux).

- **Android TV and phones** (Android 9+): `telvy-<version>.apk`, one APK for both. Allow "Install unknown apps" for
  the app you open it with (browser, file manager, Downloader on a TV); Telvy then updates itself (it asks for the
  same permission once). It installs next to a `foss` build (`tv.telvy.foss`); data is not shared, so sign in again
  and move settings with Settings › Backup (export/import). A `full` debug build (`tv.telvy`, other signature) blocks
  the install ("App not installed"): uninstall it first, which deletes its data (one time only).
- **macOS** (Apple Silicon only): `Telvy-<version>-arm64.dmg`, drag Telvy into Applications. The app is not
  notarized, so the first launch is blocked: click "Done", then System Settings › Privacy & Security ›
  "Open Anyway" and confirm. Updates downloaded by Telvy itself do not need this again.

Step-by-step instructions in Russian (sideloading without adb, Gatekeeper):
[`docs/release-keys.ru.md`](docs/release-keys.ru.md) §7–§8. Maintainers: [`docs/release.md`](docs/release.md).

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

There is no CI for pull requests; releases are built by [`release.yml`](.github/workflows/release.yml), started by
hand on a release tag ([`docs/release.md`](docs/release.md)). Before publishing or updating a pull request, run:

```bash
./gradlew prePr
```

It runs detekt/ktlint, Android lint, unit tests, Kover reports, dependency verification (on every resolved
dependency), all four Android variants (`full`/`foss` × debug/release) plus `fossBenchmarkRelease` and the desktop app
image for the current OS,
plus the Android security checks: `check<Variant>ManifestSecurity` (merged manifest rules), `checkFossDependencies`
(no Google/Firebase proprietary artifacts in any `foss` configuration), `checkNetworkSecurityConfig`,
`checkFoss{Debug,Release}NoGoogleServices`, `checkFullDependencies` (Crashlytics only) and
`checkNoFirebaseConfigCommitted`, and the `build-logic` tests. No release key is needed: without one the release
APKs are unsigned.

### Workflow checks (`checkWorkflows`)

`prePr` also runs `./gradlew checkWorkflows` on `.github/workflows/`: the structural rules of
[release-ci §3.9](docs/specs/release-ci.md) (only `workflow_dispatch`, `permissions: {}`, SHA-pinned GitHub-owned
actions, no caches, no expressions in `run:`, secrets only in the `sign` job…), then
[`actionlint`](https://github.com/rhysd/actionlint) (syntax and semantics, plus `shellcheck` on `run:` scripts when
it is installed) and [`zizmor --offline`](https://github.com/zizmorcore/zizmor) (security audit: template injection,
credential persistence, excessive permissions, cache poisoning, unpinned actions). Both linters are mandatory: the
task fails with an install hint when one is missing from `PATH`. Checked with actionlint 1.7.12, zizmor 1.33.1 and
shellcheck 0.11:

```bash
brew install actionlint zizmor shellcheck
# without Homebrew: go install github.com/rhysd/actionlint/cmd/actionlint@v1.7.12 && pipx install zizmor==1.33.1
```

## Testing performance on a TV (`benchmarkRelease`)

Debug builds are 3–6× jankier than release on a TV and must not be used to judge UI smoothness
([`docs/specs/tv-performance.md`](docs/specs/tv-performance.md)). `benchmarkRelease` is `release` (R8, not
debuggable) plus `profileable`, signed with your debug keystore, so it installs over a debug build and keeps its data:

```bash
./gradlew :app:android:assembleFossBenchmarkRelease
adb -s <tv> install -r --no-incremental app/android/build/outputs/apk/foss/benchmarkRelease/android-foss-benchmarkRelease.apk
adb -s <tv> shell cmd package compile -m speed-profile tv.telvy.foss   # after one launch; ART does this when idle
ANDROID_SERIAL=<tv> tools/tv-perf/perf.sh /tmp/perf cold focus rows rowsfast drawer player search
tools/tv-perf/summarize.py /tmp/perf
```

To sign with another key, set `telvy.signing.storeFile`, `telvy.signing.storePassword`, `telvy.signing.keyAlias` and
`telvy.signing.keyPassword` in `local.properties` (or `TELVY_SIGNING_STORE_FILE`, … in the environment). The keystore
must be outside the repository.

The Baseline/Startup Profiles in `app/android/src/main/generated/baselineProfiles` are generated by `:baselineprofile`
on a TV emulator (API 33+). Never run this on a physical device: set `ANDROID_SERIAL`, because connected tests otherwise
install on every attached device:

```bash
ANDROID_SERIAL=emulator-5590 ./gradlew :app:android:generateBaselineProfile
```

The `nonMinifiedRelease` build that `generateBaselineProfile` installs is for profile generation only: it is not minified and
exports `ProfileInstallReceiver`. Never distribute it or install it on a user's device.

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
  `telvy.android.test`, `telvy.desktop.application`, `telvy.detekt`, `telvy.kover`.
- `baselineprofile/` — Baseline/Startup Profile generator for `:app:android` (instrumented, never packaged).
- `tools/tv-perf` — scripted D-pad scenarios and `dumpsys gfxinfo` summary for measuring a TV (tv-performance §3.3).
- `gradle/libs.versions.toml` — version catalog.
- `core/`, `app/shared` (common app UI + Koin graph), `app/android`, `app/desktop` — modules (see the plan for the
  full structure).
- `tools/detekt-rules` — custom detekt rule set `telvy-security` (forbids custom TrustManager/HostnameVerifier,
  SSL-error overrides and WebView JS bridges); applied to every module, and `check` runs every per-source-set
  detekt task.
- `player/mpv` — Desktop player on libmpv. Its natives are pinned in `player/mpv/natives.lock.toml` and downloaded
  (SHA-256-verified, Gradle-cached) by `:player:mpv:prepareMpvNatives` (no credentials needed). Currently locked for macOS only (spec player-mpv §7
  decision 14). `./gradlew :player:mpv:runMpvPrototype -PmpvArgs="<video> <audio|-> <auto|gl|sw> <measure|stress|focus|interactive>"`
  opens the rendering prototype (media: `player/mpv/fixtures/generate.sh prototype`).
- `tools/libmpv` — recipe that builds the libmpv natives from pinned sources (see its README).
- `tools/release` — release checks (`release-tool`: preflight, check-apk, check-dmg, checksums, verify-public) and
  the `build.sh`/`manifest.sh`/`publish.sh` release scripts ([`docs/release.md`](docs/release.md)).
