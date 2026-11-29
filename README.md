# Telvy

A YouTube client for Android TV, Android mobile and desktop (Windows, macOS, Linux), built with
Kotlin Multiplatform and Compose Multiplatform. Licensed under [GPL-3.0](LICENSE).

The roadmap, architecture and mandatory security requirements are in [`telvy-plan.md`](telvy-plan.md) (in Russian).

## Building

Requirements: JDK 21 and the Android SDK (`ANDROID_HOME` or `local.properties` with `sdk.dir`).

```bash
./gradlew check                                   # detekt + ktlint, Android lint, unit tests
./gradlew koverHtmlReport                         # merged coverage report: build/reports/kover/html
./gradlew :app:android:assembleFullDebug          # Android APK (flavors: full, foss)
./gradlew :app:desktop:run                        # run the desktop app
```

## Dependency verification

Every dependency is checked against `gradle/verification-metadata.xml` (SHA-256). After adding or updating a
dependency (including Dependabot PRs), regenerate it and review the diff. `-Ptelvy.allDesktopTargets` makes the
build resolve the native artifacts of every desktop OS so they are all recorded:

```bash
./gradlew --no-configuration-cache --write-verification-metadata sha256 -Ptelvy.allDesktopTargets \
  check :app:android:assembleRelease :app:desktop:createDistributable koverXmlReport
```

## Project layout

- `build-logic/` — convention plugins: `telvy.kmp.library`, `telvy.compose`, `telvy.android.application`,
  `telvy.desktop.application`, `telvy.detekt`, `telvy.kover`.
- `gradle/libs.versions.toml` — version catalog.
- `core/`, `app/android`, `app/desktop` — modules (see the plan for the full structure).
