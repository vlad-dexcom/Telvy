# Spec: packaging

Task `packaging` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `updater` ([spec](updater.md)); uses
`tv-performance` ([spec](tv-performance.md)), `player-mpv` ([spec](player-mpv.md)), `crash-reporting`
([spec](crash-reporting.md)) and `app-shells` ([spec](app-shells.md)).
Status: **accepted** (decisions in §7, confirmed by the user). The implementation PR must reference the acceptance-criteria IDs
(`AC-n`) below in test names/KDoc and in its description.

## 1. Goal

Ship the **first public release, Telvy 0.1.0**, on the GitHub Releases of `vlad-dexcom/Telvy` (public repository),
and make every later release a repeatable, checklist-driven procedure (§8) that cannot publish something the
self-updater would reject or that is signed by the wrong key.

Release v0.1.0 contains exactly:

| Asset | Contents |
|---|---|
| `telvy-0.1.0.apk` | Android `fullRelease` (`tv.telvy`, R8, not debuggable, self-updater), one APK for TV and phone, signed with the Telvy **release keystore** (APK Signature Scheme v2 + v3) |
| `Telvy-0.1.0-arm64.dmg` | macOS Apple Silicon app (jpackage, ad-hoc signed, **not** notarized), with the verified libmpv natives |
| `telvy-0.1.0-mapping.txt` | R8 mapping of the APK (to deobfuscate stack traces in bug reports; the source is public anyway) |
| `SHA256SUMS` | `sha256sum`-format checksums of every other asset |
| `telvy-update.json` | update manifest (updater §3.4), listing the APK and the DMG |
| `telvy-update.json.sig` | Ed25519 signature of the manifest with the user's update-signing key |

The two private keys (APK release keystore, Ed25519 update key) are created **by the user** following
[`docs/release-keys.ru.md`](../release-keys.ru.md) and never enter the repository, the build output or any log. Only
public values are committed: the Ed25519 public key (`UpdateTrust.PUBLIC_KEYS`) and the SHA-256 of the release
certificate (`tools/release/apk-signer-sha256.txt`, §3.4).

## 2. Out of scope

- **`foss` APK** — user decision for v0.1.0. It has no self-updater, so it is not affected by the manifest; it can be
  added to any later release as a plain asset (not listed in the manifest). F-Droid is a separate future task.
- **Windows MSI, Linux DEB/RPM, AppImage** — the Windows/Linux mpv GPU verification is still pending
  (player-mpv §7 decision 11 blocks a public release for those OSes until it is recorded); Windows also needs an
  Authenticode identity (`DesktopSigningIdentity.WINDOWS_SIGNER_CERT_SHA256`, updater §7 decision 8). AppImage is
  not an updater target format (updater §7 decision 7).
- **macOS x64 (Intel) DMG** — no Intel Mac to run the player-mpv manual ACs (player-mpv §7 decision 11).
- **Developer ID signing and notarization** — there is no Apple Developer account. The DMG is ad-hoc signed;
  `DesktopSigningIdentity.MACOS_TEAM_ID` stays `null`, so the updater's OS check is `NotAvailable` and macOS updates
  rely on the manifest signature + SHA-256 (accepted deviation from updater §7 decision 8, §7 decision 3 below).
  First launch needs the documented Gatekeeper override (§3.6).
- **Reproducible builds** — would need a pinned JDK/SDK/build-tools toolchain, `SOURCE_DATE_EPOCH`-normalised
  archives, deterministic jpackage output and an independent rebuilder; jpackage DMGs and AGP's zip timestamps are not
  deterministic today and there is no CI (plan §8). Deferred; the release records the commit, JDK and SDK versions
  in the release notes footer instead.
- **CI automation of releases** — out of scope here; specified separately in [`release-ci`](release-ci.md) (one
  release-only workflow behind a protected `release` environment; still no CI for pull requests). The local
  procedure of §8 stays as its fallback.
- **AAB / Google Play, Firebase Crashlytics configuration for releases** (§7 decision 4), **beta channel** (updater
  §7 decision 13). Releases are published directly as latest (§7 decision 6).

## 3. Public interfaces

### 3.1 Version (single source)

- `gradle.properties`: `telvy.version=0.1.0` (`MAJOR.MINOR.PATCH`, each part `0..99` for minor/patch). Overridable
  with `-Ptelvy.version=…` (used only for the local end-to-end test build, AC-15).
- `build-logic`: `TelvyVersion.parse(String)` → `versionName` (the string) and
  `versionCode = MAJOR * 10000 + MINOR * 100 + PATCH` (0.1.0 → 100, 1.2.3 → 10203, as in `docs/updates.md`); an
  invalid string or minor/patch > 99 fails configuration. `app/android` uses it instead of the literals
  `versionCode = 1` / `versionName = "0.1.0"`.
- Desktop: `nativeDistributions.packageVersion = telvy.version`; macOS `packageVersion` (CFBundle version, must have a
  non-zero major) = `TelvyVersion.macBundleVersion` = `1.0.<versionCode>` for every version (§7 decision 1). The
  app's own version is written at build time into the jar resource `telvy-version.properties`; `appVersion()` returns it when the app runs as a packaged app (`jpackage.app-version` is set) and `dev` otherwise,
  so a packaged DMG reports `0.1.0` to `AppInfo`/the updater (not the CFBundle version) and `run` stays
  `NotConfigured`.

### 3.2 Android release signing

Keys (environment wins over `local.properties`; the environment variable is the upper-snake form):

| `local.properties` | Environment |
|---|---|
| `telvy.release.storeFile` | `TELVY_RELEASE_STORE_FILE` |
| `telvy.release.storePassword` | `TELVY_RELEASE_STORE_PASSWORD` |
| `telvy.release.keyAlias` | `TELVY_RELEASE_KEY_ALIAS` |
| `telvy.release.keyPassword` | `TELVY_RELEASE_KEY_PASSWORD` |

- `ReleaseSigningRules` (build-logic, same shape as `LocalSigningRules`): **none set** → the `release` build type
  stays unsigned (today's behaviour; `prePr` needs no keys); **all set** → a `release` signing config; **partial**,
  missing file, or a keystore inside the repository → configuration error that names the offending *key*, never a
  value.
- Only the `release` build type uses it. `debug`, `benchmarkRelease` and `nonMinifiedRelease` never use the release
  keystore (a profileable or debuggable build signed with the release key could be installed as an "update").
- The build never logs the values; the release scripts run Gradle with `--no-daemon` so passwords do not live on in a
  daemon. Recommended storage of the passwords: macOS Keychain, injected inline as environment variables
  (`docs/release-keys.ru.md`); `local.properties` (gitignored, `chmod 600`) is the fallback.

### 3.3 Gradle tasks

| Task | Purpose |
|---|---|
| `:app:android:assembleFullRelease` | unchanged; signed when §3.2 is configured |
| `:app:desktop:packageDmg` | unchanged (Compose), with §3.1 versions; current OS/arch only |
| `:tools:release:installDist` | builds the `release-tool` CLI (§3.4) |
| `checkNoPrivateKeys` | extended: also fails on tracked `*.jks`, `*.keystore`, `*.p12`, `*.pfx` files and on PKCS#12 content |

`prePr` additionally runs `:tools:release:test` (via `check`). No task in `prePr` needs any key.

### 3.4 `:tools:release` and `tools/release/` scripts

`:tools:release` is a Kotlin/JVM CLI (`application`, like `:tools:update-signer`) holding every check, so the checks
are unit-tested in `prePr`. It reads APK signatures with Google's `apksig` (already in
`gradle/verification-metadata.xml` via AGP) and computes checksums; it never reads a private key or password.

```
release-tool preflight   --version <x.y.z>        # clean tree, HEAD == origin/main == tag v<x.y.z>, gradle telvy.version matches,
                                                  # UpdateTrust.PUBLIC_KEYS non-empty (prints their fingerprints), pin file present
release-tool check-apk   --apk <f> --version <x.y.z> --expected-cert-file tools/release/apk-signer-sha256.txt
                                                  # v2/v3 signature valid, exactly one signer, cert SHA-256 == pin,
                                                  # package tv.telvy, versionCode == TelvyVersion, not debuggable, not testOnly,
                                                  # declares REQUEST_INSTALL_PACKAGES (full flavor), prints the cert SHA-256
release-tool check-dmg   --dmg <f>                # mounts read-only (hdiutil), app arm64-only (lipo), codesign --verify --deep
                                                  # --strict passes (ad-hoc), version resource == expected, natives manifest present
release-tool checksums   --dir dist --out dist/SHA256SUMS
release-tool verify-public --version <x.y.z> --dist dist
                                                  # downloads WITHOUT credentials from releases/latest/download/... and
                                                  # releases/download/v<x.y.z>/...: json + sig bytes == dist,
                                                  # every artifact == SHA256SUMS, ManifestVerifier with the embedded keys
```

`tools/release/apk-signer-sha256.txt`: one line, 64 lower-case hex, the SHA-256 of the release certificate (DER) —
public, committed after the user created the keystore. `tools/release/notes/<x.y.z>.en.txt` and `.ru.txt`: plain-text
release notes (updater AC-32 rules: no markup, ≤ 4000 characters).

Thin shell wrappers (`set -euo pipefail`, no `set -x`, never echo variables that may hold secrets):

| Script | Does |
|---|---|
| `tools/release/build.sh <x.y.z>` | `preflight` → `./gradlew --no-daemon clean :app:android:assembleFullRelease :app:desktop:packageDmg` → copies to `dist/` with the exact asset names of §1 → `check-apk`, `check-dmg` → `checksums` |
| `tools/release/manifest.sh <x.y.z>` | `update-signer manifest` with `--artifact android:apk:universal:dist/telvy-<v>.apk --artifact macos:dmg:arm64:dist/Telvy-<v>-arm64.dmg --apk-package tv.telvy --apk-version-code <code> --apk-cert-sha256 <pin> --notes-en/--notes-ru` → `dist/telvy-update.json` |
| *(manual)* | `update-signer sign` (interactive passphrase, `docs/updates.md` §5 step 5) → `dist/telvy-update.json.sig` |
| `tools/release/publish.sh <x.y.z>` | refuses unless `update-signer verify --embedded --artifacts dist` passes and `SHA256SUMS` matches; `gh release create v<v> --draft --verify-tag`; uploads APK, DMG, mapping, `SHA256SUMS`, then `telvy-update.json` and `.sig` **last**; publishes the draft directly as **latest** (`gh release edit --draft=false --latest`), then runs `release-tool verify-public` |

Generated output goes to `dist/` (gitignored).

[`release-ci`](release-ci.md) §3.3 extends these tools for CI: `preflight --ci` (tag commit reachable from
`origin/main` instead of `HEAD == origin/main`), `manifest.sh --prebuilt`, `TELVY_RELEASE_REPO` for rehearsals, and
`update-signer sign --passphrase-stdin`. In CI the APK is built unsigned and signed with `apksigner` (same v2 + v3
parameters as §3.2) in the job that holds the keystore.

### 3.5 Updater configuration (public values only)

- `UpdateTrust.PUBLIC_KEYS` gets the user's Base64 Ed25519 public key (one-line PR after `keygen`,
  `docs/updates.md` §4). Until then `preflight` refuses (updater §6: packaging must refuse a public release while
  the list is empty).
- The updater has **no** pinned APK certificate by design: V6 requires archive signers == installed signers ==
  manifest signers. The release certificate is pinned for the *release process* in
  `tools/release/apk-signer-sha256.txt` and flows into every manifest (`--apk-cert-sha256`), so a wrong keystore is
  caught before signing the manifest (AC-8) and, if it ever slipped through, by every installed app at V6.
- `DesktopSigningIdentity` stays `null` (§2).

### 3.6 Documentation

- [`docs/release-keys.ru.md`](../release-keys.ru.md) (Russian, for the key owner; part of the spec PR so the keys can
  be created now): keystore with `keytool`, Ed25519 key with `update-signer keygen`, storage in
  `~/Workspace/Keystores`, passwords in the Keychain, passing them to the build, which public values to hand over,
  backups, moving from the debug `foss` build to the release `full` APK, sideloading without adb, the macOS
  Gatekeeper override.
- `docs/release.md` (English, maintainer): the procedure of §8 with exact commands, rollback (§8 step 12).
- `README.md`: an "Install" section (APK on TV/phone, DMG on macOS incl. Gatekeeper, verifying `SHA256SUMS`).
- `docs/updates.md`: the single-machine variant of §7 decision 2 (done in the spec PR); §5 examples use the asset
  names of §1 (implementation PR).
- `player-mpv.md` / `MpvNativesInstaller`: the "private repository, set GH_TOKEN" fallback is removed (§7
  decision 5).

## 4. Acceptance criteria

**Version and signing configuration**
- AC-1 `TelvyVersion`: `0.1.0` → code 100, `1.2.3` → 10203, `99.99.99` → 999999; `1.100.0`, `1.2`, `1.2.3-rc1`,
  `01.2.3` fail; `macBundleVersion("0.1.0") == "1.0.100"`, `macBundleVersion("1.2.3") == "1.0.10203"`, and the mac
  bundle version is strictly increasing over a sample of increasing versions (incl. 0.99.99 → 1.0.0).
- AC-2 `app/android` `fullRelease` has `versionName == telvy.version` and `versionCode == TelvyVersion` code
  (checked on the merged manifest of the built APK by `release-tool check-apk` and by a build-logic test).
- AC-3 `ReleaseSigningRules`: none set → unsigned; all four set → signing config with those values; env overrides
  `local.properties` per key; any 1–3 set → error listing the missing key names; keystore path inside the repository
  or not a file → error; no error message or log line contains a password value (test asserts with sentinel values).
- AC-4 Only `release` uses the release signing config: a build-logic test on the configured build types asserts that
  `debug`, `benchmarkRelease` and `nonMinifiedRelease` never get it, even when all four keys are set.
- AC-5 Desktop version: with `jpackage.app-version` set and the resource `telvy.version=0.1.0`, `appVersion()` is
  `0.1.0`; without `jpackage.app-version` it is `dev`. The packaged DMG's `Info.plist` has
  `CFBundleShortVersionString == macBundleVersion`.
- AC-6 `checkNoPrivateKeys` fails on a fixture repository tracking a `*.p12`/`*.jks` file or PKCS#12 bytes under any
  name, and passes on the real repository. `.gitignore` contains `*.p12`, `*.pfx`, `telvy-update.key` and `dist/`.
- AC-7 `./gradlew prePr` passes with **no** release keys configured (release APKs unsigned, as today) and runs
  `:tools:release:test`.

**Release tool**
- AC-8 **[security] `check-apk`** (fixture APKs signed in the test with throw-away keys via apksig): accepts the APK
  whose single signer's certificate SHA-256 equals the pin; rejects a different certificate, two signers, an
  unsigned APK, a v1-only APK, a debuggable or `testOnly` APK, package ≠ `tv.telvy`, versionCode ≠ expected. Every
  rejection exits non-zero with a reason and prints no file other than the APK path.
- AC-9 `preflight` rejects: dirty tree, untracked files outside `dist/`, HEAD ≠ `origin/main`, missing tag or tag ≠
  HEAD, `telvy.version` ≠ argument, empty `UpdateTrust.PUBLIC_KEYS`, missing/malformed pin file, missing notes files
  (temp git repository fixtures).
- AC-10 `checksums` writes `sha256sum -c`-compatible lines sorted by file name, excluding itself; `shasum -a 256 -c
  SHA256SUMS` passes on the output (test runs both the parser and, on macOS/Linux, the system tool).
- AC-11 `check-dmg` (macOS only, skipped with an explicit message elsewhere): rejects a DMG whose app contains an
  x86_64 slice, fails `codesign --verify --deep --strict`, or has a version resource ≠ expected.
- AC-12 `verify-public` (fake HTTP server in tests): sends no `Authorization` header and ignores `GH_TOKEN`/
  `GITHUB_TOKEN`; fails if the served manifest or signature bytes differ from `dist/`, any artifact hash differs, or
  `ManifestVerifier` with the embedded keys rejects the signature.
- AC-13 `publish.sh` refuses when `update-signer verify --embedded --artifacts dist` fails or the release `v<x.y.z>`
  already exists as a non-draft; the upload order (into the draft) is artifacts → `SHA256SUMS` →
  `telvy-update.json` → `telvy-update.json.sig`, then the draft is published as latest and `verify-public` runs
  (dry-run mode prints the planned `gh` commands; reviewed in the PR).

**End to end (manual, recorded in the PR / the release checklist)**
- AC-14 The real v0.1.0 run of §8 completes; `release-tool verify-public` passes against
  `https://github.com/vlad-dexcom/Telvy/releases/latest/download/telvy-update.json` from a shell with no GitHub
  credentials, and `curl -fsSL` (no auth) of every asset succeeds.
- AC-15 **[security] Android V1–V7** on a TV emulator (API 34) and an API 28 emulator, never a physical device: a
  local test build `-Ptelvy.version=0.0.9` (`fullRelease`, signed with the release keystore, **never uploaded**)
  checks for updates against the live v0.1.0 manifest, shows 0.1.0, downloads, verifies and installs it through the
  system confirmation; the app restarts as `versionCode` 100 with its data kept. A `fullDebug` build (debug
  certificate) on another emulator gets `CertificateMismatch` (V6) and never reaches `PackageInstaller`.
- AC-16 **macOS V1–V7** on the maintainer's Mac: a local `0.0.9` DMG app checks, downloads and verifies the v0.1.0
  DMG (OS signature `NotAvailable` note shown) and opens it with `/usr/bin/open`; the installed 0.1.0 app reports
  0.1.0 in Settings › About and `UpToDate` on a manual check.
- AC-17 A fresh download of the DMG through a browser (quarantine attribute set) shows the Gatekeeper block, and the
  documented "Open Anyway" path (§3.6) launches it; the app plays a VOD video (player-mpv natives verified).
- AC-18 `env -u GH_TOKEN -u GITHUB_TOKEN ./gradlew :player:mpv:prepareMpvNatives --rerun-tasks` succeeds (public
  repository); the token code path is gone.

**Docs**
- AC-19 `docs/release.md`, `docs/release-keys.ru.md`, the README "Install" section and the `docs/updates.md` changes
  of §3.6 exist; every command in them was run during the v0.1.0 release (except key generation, run by the user).

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | Release assets only over HTTPS from `github.com` / `objects.githubusercontent.com`; `verify-public` downloads without credentials (AC-12, AC-14). The app's updater is unchanged. |
| 3.2 Tokens / secrets | **Core** | No private key or password in the repository, build output or logs: keystore and Ed25519 key only in `~/Workspace/Keystores` (outside the repo, refused inside it, AC-3), signing config only from `local.properties`/env (AC-3), passwords recommended in the Keychain, `--no-daemon`, scripts never echo secrets; `checkNoPrivateKeys` extended to keystores (AC-6). Only public values are committed (§3.5). |
| 3.4 Backups | Yes | Users moving from `foss` to `full` re-sign in; no token export (settings export stays token-free, settings-feature). |
| 3.5 Android components | Yes | The release APK passes the existing `checkFullReleaseManifestSecurity`; `check-apk` refuses debuggable/`testOnly` (AC-8). |
| 3.6 Updates | **Core** | APK certificate pinned for the release process and checked before the manifest is made (AC-8); manifest with version, SHA-256, APK cert SHA-256 signed by the user's Ed25519 key; `verify --embedded` before upload (AC-13); assets uploaded before the manifest; the V1–V7 chain verified end to end on the live release (AC-15, AC-16); `SHA256SUMS` for manual verification. |
| 3.8 Logs | Yes | Gradle/scripts never print signing values; `release-tool` never reads keys (AC-3, AC-8). |
| 3.10 Supply chain | Yes | No new third-party dependency except `apksig` (already verified via AGP); release built from the tagged `origin/main` commit with a clean tree (AC-9); natives verified by player-mpv's lock; reproducible builds deferred (§2). |
| 3.11 R8 / debuggable | Yes | Released APK is `fullRelease` (R8, not debuggable), never `benchmarkRelease`/`nonMinifiedRelease` (AC-4, AC-8); mapping published for deobfuscation. |
| 3.3, 3.7, 3.9, 3.12 | No | No app-behaviour change beyond the version string. |

## 6. Dependencies

Uses (no changes unless listed):
- `updater`: `:tools:update-signer` (`manifest`, `sign`, `verify --embedded`), `ManifestVerifier`, `UpdateTrust`,
  `UpdateEndpoints.ARTIFACT_URL_PREFIX`; `docs/updates.md` procedure.
- `tv-performance`: `generateBaselineProfile` on a TV emulator before each release (§8 step 2).
- `player-mpv`: macOS arm64 natives (verified manually there); natives download (`MpvNativesInstaller`).
- `crash-reporting`: without `google-services.json` the `full` APK ships with Crashlytics `Unavailable` (§7 decision 4).
- `settings-feature`: encrypted settings export/import for moving from the `foss` debug build.

Shared-file changes (implementation PR):
- `gradle.properties` (`telvy.version`), `settings.gradle.kts` (`include(":tools:release")`), `.gitignore`.
- `build-logic`: `TelvyVersion`, `ReleaseSigningRules`, release signing in `AndroidApplicationConventionPlugin`,
  `PrivateKeyScanTask` keystore rule, `MpvNativesInstaller` token removal.
- `app/android/build.gradle.kts`, `app/desktop/build.gradle.kts`, `app/desktop` `appVersion()`.
- `data/updater` `UpdateTrust.PUBLIC_KEYS` (separate one-line PR by/for the user, after `keygen`).
- `tools/release/**` (new), `README.md`, `docs/release.md` (new), `docs/updates.md`, `docs/specs/player-mpv.md`,
  `telvy-plan.md` §7 (row reflects the narrowed v0.1.0 scope).

## 7. Resolved decisions

All decided by the user on the spec PR (#89).

1. **macOS bundle version for 0.x.** jpackage rejects a zero major on macOS, and the DMG used to report `1.0.0` to
   the updater (it read `jpackage.app-version`), so it would never update to 0.2.0. *Decision*: the app reads its real
   version from the build resource (§3.1); the CFBundle version is `1.0.<versionCode>` for every release
   (0.1.0 → `1.0.100`, 1.2.3 → `1.0.10203`): monotonic forever and clearly a build number. Only Finder's "Get Info"
   shows it; the About screen shows `0.1.0`.
2. **Where the Ed25519 key lives.** `docs/updates.md` required an air-gapped machine; the user keeps the key in
   `~/Workspace/Keystores` on the dev Mac. *Decision*: the documented **single-machine variant** (`docs/updates.md`
   §2): the key file stays encrypted (Argon2id + AES-GCM), mode `600`, the passphrase only on paper/in memory (never
   in the Keychain or any file), two offline USB backups, fingerprint on paper. Residual risk (malware on the dev Mac
   can capture the passphrase while signing) is accepted; revisit before 1.0.
3. **No macOS Team ID.** *Decision*: macOS auto-update without Apple signing is allowed — a recorded deviation from
   updater §7 decision 8: `MACOS_TEAM_ID` stays `null`, the OS check is `NotAvailable` (the UI shows the
   "not verified by the OS" note) and the update relies on the manifest signature + SHA-256. Revisit when an Apple
   Developer account exists.
4. **Crashlytics.** *Decision*: v0.1.0 ships without `google-services.json` (Crashlytics `Unavailable`, no consent
   prompt, no Google traffic).
5. **`GH_TOKEN` natives fallback.** *Decision*: removed from `MpvNativesInstaller`, and the "private repository"
   text from player-mpv.md (AC-18); the repository is public.
6. **Publishing.** *Decision*: publish **directly as latest**, no prerelease step (assets go into a draft, the
   manifest and signature last, then the draft is published as latest). Verification after publishing:
   `verify-public`, then AC-15/AC-16 end to end (V1–V7) with a local `0.0.9` build against the live manifest. No
   public app has a non-empty `PUBLIC_KEYS` yet, so nobody can receive a broken first manifest. Rollback = delete
   the `.json`/`.sig` assets (apps fail closed) — §8 step 12.
7. **R8 mapping.** *Decision*: uploaded as the release asset `telvy-<v>-mapping.txt`; a copy is kept with the
   keys' backups.
8. **APK file name.** *Decision*: `telvy-<v>.apk` (no flavor suffix; only `full` is published). If `foss` ships
   later it becomes `telvy-foss-<v>.apk`.

## 8. Release procedure (checklist, every release)

Machine: the maintainer's Mac (arm64), JDK 21, Android SDK build-tools; emulators only (never a user's device).
Once [`release-ci`](release-ci.md) is implemented, steps 4–10 run in GitHub Actions (`release.yml`, approval in the
`release` environment) and this local procedure is the fallback (release-ci §3.3, §4.5); steps 1–3 and 11–13 stay
manual.

1. **Freeze**: all feature PRs for the release merged into `main`; `git switch main && git pull`.
2. **Baseline Profile**: on a TV emulator, `ANDROID_SERIAL=emulator-<port> ./gradlew
   :app:android:generateBaselineProfile` (tv-performance §3.2); commit the regenerated profiles in a release PR
   together with `telvy.version` and `tools/release/notes/<v>.{en,ru}.txt`; run `./gradlew prePr`; merge.
3. **Keys present** (first release only: user has done `docs/release-keys.ru.md`, and the public key +
   `apk-signer-sha256.txt` PR is merged).
4. **Tag**: `git tag -a v<v> -m "Telvy <v>" && git push origin v<v>` on the merged `origin/main` commit.
5. **Build**: `tools/release/build.sh <v>` with the release env vars injected inline from the Keychain → `dist/`,
   `check-apk` and `check-dmg` green, `SHA256SUMS` written.
6. **Manifest**: `tools/release/manifest.sh <v>`; read `dist/telvy-update.json` (version, file names, cert).
7. **Sign**: `update-signer sign --key ~/Workspace/Keystores/telvy-update.key --manifest dist/telvy-update.json`
   (passphrase typed); compare the printed fingerprint with the paper record.
8. **Verify locally**: `update-signer verify --embedded --manifest dist/telvy-update.json --sig
   dist/telvy-update.json.sig --artifacts dist`.
9. **Publish**: `tools/release/publish.sh <v>` (draft → assets → manifest + sig last → published as latest).
10. **Verify public**: `release-tool verify-public --version <v> --dist dist` (no credentials) against
    `releases/latest/download/…` and `releases/download/v<v>/…`.
11. **End to end**: AC-15 (Android emulators) and AC-16 (macOS) against the live release; record results in the
    release PR / `docs/release.md` log.
12. **Rollback** (any failure after step 9): delete `telvy-update.json` and `.sig` from the release first (apps fail
    closed and keep their version), then fix and release a **new patch version** from step 2 (own `telvy.version`,
    notes and tag; never re-use a version whose manifest was public: the rollback guard and installed `versionCode`s
    depend on it).
13. **Archive**: copy `dist/` (incl. mapping) next to the key backups; delete local test builds (`0.0.9`).
