# Spec: updater

Task `updater` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `app-shells` ([spec](app-shells.md)), which
depends on `core-modules` ([spec](core-modules.md)).
Status: **accepted** (decisions in §7). The implementation PR must reference the acceptance-criteria IDs (`AC-n`)
below in test names/KDoc and in its description.

## 1. Goal

Secure self-update for the Android `full` flavor and the Desktop app, implementing plan §3 item 6 exactly. Telvy is
distributed only through GitHub Releases of `vlad-dexcom/Telvy`; the `foss` flavor has **no** self-updater.

| Module | Purpose |
|---|---|
| `:data:updater-api` (new, §7 decision 1) | Contracts used by UI: `UpdateService`, `UpdateState`, `ReleaseInfo`, `UpdateError` (commonMain only) |
| `:data:updater` | Manifest fetch from the fixed URL, Ed25519 verification, artifact download + SHA-256, Android verification (`getPackageArchiveInfo` certificate check) and `PackageInstaller` install, Desktop OS code-signing check and installer hand-off, downgrade/rollback protection |
| `:feature:update` | Update screen, "update available" banner, `UpdateViewModel` |
| `:tools:update-signer` (new) | Offline JVM CLI: Ed25519 key generation (encrypted key file), manifest generation, signing, verification |
| `docs/updates.md` (new) | Key handling and release-signing procedure |

The verification chain (every step must pass before the next starts; any failure deletes the downloaded file and
stops the update):

```
V1 GET manifest + signature from the fixed GitHub Releases URLs (HTTPS, allow-listed hosts, size limits)
V2 Ed25519 verify(signature, DOMAIN || manifestBytes) against the embedded public key(s)   — before parsing
V3 parse + validate the manifest; reject rollback to a manifest older than the highest verified one
V4 select the artifact for this platform; refuse if its version ≤ installed version (no downgrade, no reinstall)
V5 download to a private directory, streaming SHA-256 + size check against the manifest
V6 Android: getPackageArchiveInfo → package name, versionCode (== manifest, > installed) and signing-certificate
   SHA-256 set == manifest set == installed app's set
   Desktop: OS code signing (macOS codesign/spctl with expected Team ID, Windows Authenticode with expected signer)
   where available
V7 install: Android PackageInstaller session (file re-hashed while streamed into the session);
   Desktop: re-hash, hand off to the OS installer, quit Telvy
```

## 2. Out of scope

- Producing release artifacts, release signing of APK/MSI/DMG, notarization, `jpackage.app-version` scheme, the
  release upload itself — task `packaging`. It consumes `:tools:update-signer` and must embed the Desktop
  code-signing identities defined here (§3.2 `DesktopSigningIdentity`).
- The Settings screen entry ("About / Check for updates", auto-check toggle) — `settings-feature`; this task provides
  `UpdateRoute`, the setting key and the screen.
- Any updater in the `foss` flavor (F-Droid updates the app itself later).
- Beta/prerelease channels, delta/partial updates, resumable downloads, background (WorkManager) checks, silent
  installs (`USER_ACTION_NOT_REQUIRED`), APK signing-key rotation (APK Signature Scheme v3 lineage) — §7 decisions 5, 13.
- Generating or committing any real key. The repository contains **no** private key and, until the user creates the
  offline key, an **empty** public-key list (updater reports `NotConfigured`, §7 decision 6). Tests generate throw-away
  keys at runtime.
- Linux package-manager signatures (DEB/RPM GPG) and AppImage updates — §7 decision 7.

## 3. Public interfaces

Signatures are normative for names and semantics; minor shape changes are allowed if this spec is updated in the
same PR. All modules use `explicitApi()`.

### 3.1 `:data:updater-api` (package `tv.telvy.data.updater`, `commonMain`)

```kotlin
/** MAJOR.MINOR.PATCH, digits only, no prerelease/build suffix. Comparable numerically. */
public data class AppVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<AppVersion> {
    public companion object { public fun parse(text: String): AppVersion? }   // null for anything else, e.g. "dev"
}

public data class ReleaseInfo(
    val version: AppVersion,
    val notes: String,            // plain text for the current locale (en fallback), ≤ 4000 chars, never rendered as markup
    val sizeBytes: Long,          // artifact size for this platform
)

public sealed interface UpdateState {
    public data object NotConfigured : UpdateState      // no embedded public key, or unknown installed version (dev build)
    public data object Idle : UpdateState
    public data object Checking : UpdateState
    public data class UpToDate(val installed: AppVersion) : UpdateState
    public data class Available(val release: ReleaseInfo, val fromAutoCheck: Boolean = false) : UpdateState
    public data class Downloading(val release: ReleaseInfo, val bytesRead: Long) : UpdateState
    public data class Verifying(val release: ReleaseInfo) : UpdateState
    public data class ReadyToInstall(val release: ReleaseInfo, val osSignature: OsSignatureStatus) : UpdateState
    public data object NeedsInstallPermission : UpdateState   // Android "Install unknown apps" not granted
    public data object Installing : UpdateState               // Android: system confirmation shown; Desktop: set only after the hand-off
    public data class Failed(val error: UpdateError) : UpdateState
}

/** Desktop only; always NotApplicable on Android (the APK certificate check is mandatory there). */
public enum class OsSignatureStatus { Verified, NotAvailable, NotApplicable }

public enum class UpdateError {
    Network, UntrustedHost, ManifestTooLarge, SignatureInvalid, ManifestMalformed, UnsupportedSchema,
    ManifestRollback, NoArtifactForPlatform, Downgrade, SizeMismatch, HashMismatch, PackageMismatch,
    CertificateMismatch, OsSignatureInvalid, InsufficientStorage, InstallFailed, InstallerUnavailable,
}

public interface UpdateService {
    public val state: StateFlow<UpdateState>
    /** V1–V4. [userInitiated] = false is the startup auto-check (respects interval and setting). */
    public suspend fun check(userInitiated: Boolean)
    /** V5–V6 for the release in state Available; cancellable (deletes the partial file). */
    public suspend fun download()
    /** V7 for ReadyToInstall. Desktop: returns after the installer was started; the shell then exits. */
    public suspend fun install()
    public fun cancel()
    /** Persists "skip this version" for the banner (manual check still shows it). */
    public suspend fun skip(version: AppVersion)
    /** Android: intent target for "Install unknown apps"; Desktop/no-op elsewhere. */
    public fun openInstallPermissionSettings(): Boolean   // false → show manual instructions
    public companion object { public val Disabled: UpdateService }   // foss: state stays NotConfigured forever
}
```

### 3.2 `:data:updater` (package `tv.telvy.data.updater`)

Conventions: `telvy.kmp.library` (Android + Desktop), shared JVM code in `jvmCommon` (as in `core:security`).
Depends on `:data:updater-api` (api), `:core:common`, `:core:network`, `:core:security`, `:core:settings`, okio.

```kotlin
public object UpdateEndpoints {
    public const val MANIFEST_URL: String =
        "https://github.com/vlad-dexcom/Telvy/releases/latest/download/telvy-update.json"
    public const val SIGNATURE_URL: String = "$MANIFEST_URL.sig"
    /** Every artifact URL must start with this + "v<version>/" followed by [A-Za-z0-9._-]{1,128}. */
    public const val ARTIFACT_URL_PREFIX: String = "https://github.com/vlad-dexcom/Telvy/releases/download/"
    /** Hosts a response may come from after redirects (GitHub asset CDN). Anything else → UntrustedHost. */
    public val ALLOWED_HOSTS: Set<String>   // github.com, objects.githubusercontent.com, release-assets.githubusercontent.com
}

public object UpdateTrust {
    /** Domain-separation prefix: the signed message is DOMAIN.encodeToByteArray() + manifestBytes. */
    public const val DOMAIN: String = "telvy-update-manifest-v1\n"
    /** Base64 (standard) 32-byte Ed25519 public keys; at most 2 (rotation, §7 decision 5). Empty until the user adds one. */
    public val PUBLIC_KEYS: List<String>
}

/** Pure, platform-independent part of V2–V4 (commonMain); used by the app and by :tools:update-signer. */
public object ManifestVerifier {
    public const val MAX_MANIFEST_BYTES: Int = 64 * 1024
    public const val MAX_ARTIFACT_BYTES: Long = 512L * 1024 * 1024
    public const val MAX_SIGNATURE_BYTES: Int = 256
    /** V2 then V3 parsing/validation. Signature file = Base64 of 64 bytes, optional single trailing '\n'.
     *  Failure: AppError.Security (ManifestTooLarge, SignatureInvalid) or AppError.Parsing (ManifestMalformed,
     *  UnsupportedSchema); the message starts with the UpdateError name and never contains manifest contents. */
    public fun verify(manifest: ByteArray, signatureFile: ByteArray, publicKeys: List<ByteArray>): AppResult<UpdateManifest>
}

@Serializable public data class UpdateManifest(
    val schema: Int,                       // must be 1
    val version: String,                   // AppVersion text
    val releasedAt: String,                // ISO-8601 UTC, informational
    val notes: Map<String, String>,        // "en" required, "ru" optional; plain text
    val artifacts: List<Artifact>,
) {
    @Serializable public data class Artifact(
        val platform: Platform,            // UpdateManifest.Platform: ANDROID, WINDOWS, MACOS, LINUX
        val kind: String,                  // "apk", "msi", "dmg", "deb", "rpm"
        val arch: String,                  // "universal" (APK), "x64", "arm64"
        val url: String,
        val size: Long,                    // 1..MAX_ARTIFACT_BYTES
        val sha256: String,                // 64 lowercase hex
        // APK only (required for kind == "apk", forbidden otherwise):
        val packageName: String? = null,   // "tv.telvy"
        val versionCode: Long? = null,     // > 0
        val signingCertSha256: List<String>? = null,   // non-empty set of 64-hex SHA-256 of DER certificates
    )
}

/** Platform seams (fakes in tests). */
public interface InstalledApp {
    public val version: AppVersion?                 // from AppInfo.versionName; null → NotConfigured
    public val versionCode: Long?                   // Android: PackageInfo.longVersionCode; Desktop: null
    public val packageName: String?                 // Android: context.packageName
    public fun signingCertSha256(): Set<String>     // Android: installed app signers; Desktop: empty
}
public interface ArchiveInspector {                 // Android: getPackageArchiveInfo(GET_SIGNING_CERTIFICATES)
    public fun inspect(file: okio.Path): ArchiveInfo?          // null when unparsable or signingInfo == null → fail closed
    public data class ArchiveInfo(val packageName: String, val versionCode: Long, val signingCertSha256: Set<String>)
}
public interface OsSignatureVerifier {              // Desktop; Android binds NotApplicable
    public suspend fun verify(file: okio.Path, artifact: UpdateManifest.Artifact): OsSignatureResult
}
public enum class OsSignatureResult { Verified, Invalid, NotAvailable, NotApplicable }
public interface PackageInstallerGateway {         // Android PackageInstaller / Desktop hand-off
    /** Must re-hash [file] while consuming it and abort (HashMismatch) if it no longer equals [sha256].
     *  Failure mapping: AppError.Security → HashMismatch, Storage → InsufficientStorage,
     *  Unavailable → InstallerUnavailable, others → InstallFailed. */
    public suspend fun install(file: okio.Path, sha256: String, artifact: UpdateManifest.Artifact): AppResult<Unit>
    public fun canInstall(): Boolean = true                    // Android: canRequestPackageInstalls()
    public fun openInstallPermissionSettings(): Boolean = false // Android: ACTION_MANAGE_UNKNOWN_APP_SOURCES
}
public fun interface ArtifactSelector {             // "Platform selector": Android apk / Desktop OS+arch+kind
    public fun select(artifacts: List<UpdateManifest.Artifact>): UpdateManifest.Artifact?   // null → NoArtifactForPlatform
}

/** Desktop code-signing identities, set by `packaging` (null = not available for this build, §7 decision 8). */
public object DesktopSigningIdentity {
    public val MACOS_TEAM_ID: String?               // e.g. "ABCDE12345"
    public val WINDOWS_SIGNER_CERT_SHA256: String?  // SHA-256 of the Authenticode leaf certificate (DER), hex
}

public class DefaultUpdateService(/* HttpClient (plain), Settings, InstalledApp, ArchiveInspector,
    OsSignatureVerifier, PackageInstallerGateway, ArtifactSelector, downloadDir: okio.Path, Clock,
    DispatcherProvider */) : UpdateService
// The public constructor always uses UpdateTrust.PUBLIC_KEYS and UpdateEndpoints. Public keys, manifest/signature
// URLs, file system, free-space, locale and download-dir hooks are injected only through an `internal` constructor
// (tests, AC-23 manual run) — they are not public API.

public expect val updaterModule: Module   // androidMain / desktopMain actual bindings; included only by full flavor + desktop
public object UpdateSettings {     // :core:settings keys (non-secret)
    public val AutoCheck: SettingKey.BooleanKey             // "update_auto_check", default true
    public val LastCheckEpochSeconds: SettingKey.StringKey  // "update_last_check"
    public val HighestSeenVersion: SettingKey.StringKey     // "update_highest_seen_version" (rollback guard)
    public val SkippedVersion: SettingKey.StringKey         // "update_skipped_version"
}
```

**Network.** The updater uses the **unqualified** plain `HttpClient` (`createHttpClient`, no `GoogleAuth`; app-shells
auth wiring rules). Manifest and signature are read with a hard byte cap (`MAX_MANIFEST_BYTES`, 256 bytes for the
signature) — reading stops at cap + 1 byte. The final response URL host (after `HttpRedirect`) must be in
`ALLOWED_HOSTS`, otherwise `UntrustedHost`. Downloads use a per-request `timeout { requestTimeoutMillis = INFINITE }`
while keeping connect/socket timeouts. Only GET requests are made, no cookies, no `Authorization`.

**Platform selection.** Android `full`: `platform == ANDROID && kind == "apk"`, exactly one entry. Desktop: OS from
`os.name`, arch from `os.arch` (`amd64`/`x86_64` → `x64`, `aarch64` → `arm64`), kind: Windows `msi`, macOS `dmg`,
Linux `deb` if `/usr/bin/dpkg-query -S <launcher>` owns the running launcher, `rpm` if `/usr/bin/rpm -qf` does,
otherwise `NoArtifactForPlatform` (§7 decision 7). Missing or duplicate entry → `NoArtifactForPlatform`.

**Banner and skip.** The startup auto-check (`check(userInitiated = false)`) reports `Available(fromAutoCheck =
true)`, or `Idle` when the version equals `SkippedVersion`; a manual check reports `Available(fromAutoCheck = false)`
regardless of `SkippedVersion`. `skip(version)` persists `SkippedVersion` and turns an auto-check `Available` of that
version into `Idle`. The banner shows only `Available(fromAutoCheck = true)`.

**Version rules (V3/V4).** `version` must parse as `AppVersion`. Rollback: if a verified manifest's version is lower
than `HighestSeenVersion`, `ManifestRollback`; otherwise `HighestSeenVersion` is raised after V2/V3 succeed.
Installed version: Android compares `versionCode` (manifest artifact `versionCode` > installed `longVersionCode`);
Desktop compares `AppVersion` with `AppInfo.versionName` (unparsable, e.g. `dev` → `NotConfigured`). Equal →
`UpToDate`; lower → `UpToDate` with no download (a manifest never offers a downgrade). `Downgrade` is reported when the
archive itself (V6) is not newer than the installed app or its `versionCode` differs from the manifest.

**Unexpected exceptions.** No exception other than `CancellationException` escapes `check()`, `download()` or
`install()`. Each one ends in `Failed`, deletes the downloads and never continues the chain:
- Storage preparation (clearing the directory, creating it, free space) and the `.part` → file move →
  `InsufficientStorage`, before any request.
- The rest of V1–V5 → `Network`.
- `ArchiveInspector` → `CertificateMismatch`; `OsSignatureVerifier` → `OsSignatureInvalid` (fail closed).
- `canInstall()`/`install()` → `InstallFailed`.

The startup cleanup and the deletes on failure and cancel paths are best-effort: a file left behind is never
installable, and the next start or download deletes it. Logs name only the exception type, never paths, URLs or
tokens.

**Android (`androidMain`).**
- Download directory `Context.noBackupFilesDir/updates/` (private, not backed up); free space ≥ size + 16 MiB, else
  `InsufficientStorage`. Free space comes from `StatFs.availableBytes`: `java.nio.file.Files.getFileStore` throws
  `SecurityException` on Android (the crash of 0.1.0 on "Download and install"). On startup, files for versions ≤ installed are deleted.
- `AndroidArchiveInspector`: `getPackageArchiveInfo(path, GET_SIGNING_CERTIFICATES)` (API 28+, the minSdk). Signer
  set = `apkContentsSigners` if `hasMultipleSigners()`, else `{ signingCertificateHistory.last() }`; each → SHA-256 of
  `Signature.toByteArray()` (DER). Installed set computed the same way from `getPackageInfo(packageName,
  GET_SIGNING_CERTIFICATES)`. Require: `packageName == context.packageName == artifact.packageName`, archive
  `longVersionCode == artifact.versionCode > installed`, archive set == installed set == manifest set (non-empty set
  equality). `null` `PackageInfo`/`signingInfo` → `CertificateMismatch` (fail closed).
- `AndroidPackageInstallerGateway`: `canRequestPackageInstalls()` false → state `NeedsInstallPermission`; otherwise a
  `SessionParams(MODE_FULL_INSTALL)` with `setAppPackageName`, `setSize`; never `setRequestDowngrade` or
  `INSTALL_ALLOW_DOWNGRADE`. The APK is streamed into `session.openWrite` through a SHA-256 `HashingSink`; mismatch →
  `session.abandon()` + `HashMismatch`. Commit with a `PendingIntent.getBroadcast` to the explicit, non-exported
  `InstallStatusReceiver` (component set; `FLAG_MUTABLE` on API 31+, required for the installer's extras, `0`
  otherwise — safe because the intent is explicit). `STATUS_PENDING_USER_ACTION` → start `EXTRA_INTENT` (system
  confirmation); `STATUS_SUCCESS` → app restarts by the system; other statuses → `InstallFailed`. The receiver ignores
  broadcasts whose session id is not the one it created.
- `openInstallPermissionSettings()`: `ACTION_MANAGE_UNKNOWN_APP_SOURCES` with `package:<packageName>`;
  `ActivityNotFoundException` (some TV boxes / Fire TV) → `false` and the UI shows text instructions.
- `:data:updater` `AndroidManifest.xml` declares `REQUEST_INSTALL_PACKAGES` and
  `<receiver android:name="tv.telvy.data.updater.InstallStatusReceiver" android:exported="false" />`; both reach only
  the `full` APK because only `fullImplementation` depends on `:data:updater`.

**Desktop (`desktopMain`).**
- Download directory `AppDirectories.dataDir/updates/`, created with POSIX `rwx------` where supported.
- `MacOsSignatureVerifier` (when `MACOS_TEAM_ID != null`): `/usr/bin/codesign --verify --strict
  -R=anchor apple generic and certificate leaf[subject.OU] = "<TEAM_ID>" <file>` and `/usr/bin/spctl --assess
  --type open --context context:primary-signature <file>`; both exit 0 → `Verified`, otherwise `Invalid`.
- `WindowsSignatureVerifier` (when `WINDOWS_SIGNER_CERT_SHA256 != null`): `%SystemRoot%\System32\WindowsPowerShell\
  v1.0\powershell.exe -NoProfile -NonInteractive -Command <fixed script>`; the file path is passed only through the
  environment variable `TELVY_UPDATE_FILE` (never interpolated into the script). The script prints
  `Status` and `SignerCertificate.GetCertHash('SHA256')`; `Valid` + expected hash → `Verified`.
- Linux, or identity `null` → `NotAvailable` (manifest signature + hash remain mandatory). `Invalid` stops the update.
- Hand-off: re-hash the file, then start the installer with an argument list (no shell, absolute paths):
  Windows `msiexec.exe /i <file>`, macOS `/usr/bin/open <file>`, Linux `/usr/bin/xdg-open <file>`; then
  `UpdateService.install()` returns and `:app:desktop` calls `exitApplication()` (MSI MajorUpgrade replaces files).
- All external commands go through an internal `CommandRunner` (argv list, timeout 60 s, stdout/stderr capped at
  64 KiB) so they are testable with fakes.

### 3.3 `:feature:update` (package `tv.telvy.feature.update`)

Depends on `:data:updater-api`, `:core:designsystem`, `:core:resources`, `:core:common`, lifecycle-viewmodel-compose.

```kotlin
public class UpdateViewModel(service: UpdateService) : ViewModel {
    public val state: StateFlow<UpdateState>     // service.state
    public fun check()                           // userInitiated = true
    public fun checkAutomatically()              // startup auto-check: check(userInitiated = false), once per ViewModel
    public fun download()
    public fun install()
    public fun cancel()
    public fun skip()                            // skips the Available version (banner only)
    public fun openInstallPermissionSettings(): Boolean
}

@Composable public fun UpdateScreen(viewModel: UpdateViewModel, onClose: () -> Unit, modifier: Modifier = Modifier)

/** Non-modal banner shown by :app:shared above the NavHost when an automatic check found a non-skipped update.
 *  Never takes initial focus (TV). Actions: "Details" (onOpen → UpdateRoute), "Later" (skip). */
@Composable public fun UpdateBanner(viewModel: UpdateViewModel, onOpen: () -> Unit, modifier: Modifier = Modifier)
```

The ViewModel catches any unexpected exception (not `CancellationException`) from a service call: check/download →
`Failed(Network)`, install → `Failed(InstallFailed)`. Its `state` shows that until the service state changes (e.g. on
**Retry**) and never crashes `viewModelScope`.

Screen: installed version, available version, size, release notes as plain `TelvyText` in a focusable scrollable
column (D-pad scrolls; no links, no markup), primary action per state (**Check for updates** / **Download and
install** / **Cancel** with progress / **Install** / **Open settings** for install permission), `TelvyError` with a
per-`UpdateError` message and **Retry**. Security failures (`SignatureInvalid`, `HashMismatch`,
`CertificateMismatch`, `OsSignatureInvalid`, `Downgrade`, `ManifestRollback`, `PackageMismatch`, `UntrustedHost`)
share one message: "The update could not be verified and was discarded." Desktop `ReadyToInstall` with
`NotAvailable` adds a note that the OS signature could not be checked on this system; the install confirmation says
Telvy will close. Initial focus on the primary action (TV/Desktop). `NotConfigured`: "Updates are not available in
this build." Strings go to `:core:resources` (en + ru) with prefix `update_`.

`:core:navigation` gains `@Serializable data object UpdateRoute` (non-top-level, no deep link); `:app:shared`
registers it and shows `UpdateBanner`. Automatic check: once after startup if `AutoCheck` is on and
`LastCheckEpochSeconds` is ≥ 24 h ago (§7 decision 9); never in `foss`.

### 3.4 `:tools:update-signer` (Kotlin/JVM application, package `tv.telvy.tools.updatesigner`)

Depends on the Desktop (JVM) variant of `:data:updater` (for `UpdateManifest`, `ManifestVerifier`, `UpdateTrust`) and
`:core:security`; BouncyCastle (already in the catalog) for Ed25519 key generation/signing and Argon2id. Run with
`./gradlew :tools:update-signer:run --args="…"` or the installed distribution (`installDist`) on the offline machine.

```
update-signer keygen   --out <key-file>                          # prompts passphrase twice; prints public key + fingerprint
update-signer pubkey   --key <key-file>                          # prints Base64 public key + SHA-256 fingerprint
update-signer manifest --version <x.y.z> --notes-en <file> [--notes-ru <file>]
                       --artifact <platform>:<kind>:<arch>:<path> ...   # size + SHA-256 computed from the file
                       [--apk-package tv.telvy --apk-version-code <n> --apk-cert-sha256 <hex> ...]
                       --out telvy-update.json                    # URLs = ARTIFACT_URL_PREFIX + "v<x.y.z>/" + file name
update-signer sign     --key <key-file> --manifest telvy-update.json   # writes telvy-update.json.sig
update-signer verify   --public-key <base64>|--embedded --manifest <f> --sig <f> [--artifacts <dir>]
```

Key file: `TELVY-ED25519-KEY-V1` header, Argon2id (m = 64 MiB, t = 3, p = 1, 16-byte salt) → AES-256-GCM
(`Crypto.aesGcmEncrypt`, AAD = header) over the 32-byte seed. Rules: the private key and passphrase are never read
from argv or environment variables and never printed; the passphrase is read with `System.console().readPassword()`
(no console → error) — sole exception, added by [`release-ci`](release-ci.md) §3.3: `sign --passphrase-stdin` reads
it from a non-terminal stdin for the CI `sign` job (refuses a terminal stdin and an empty value; never for
`keygen`/`pubkey`); `keygen` refuses to overwrite and creates the file with POSIX `rw-------`; `sign` refuses a key
file readable by group/others on POSIX; `sign` verifies the new signature with `ManifestVerifier` before writing and
prints the public-key fingerprint so the operator can compare it with the embedded one; seeds/passphrase arrays are
zeroed after use. `manifest` writes deterministic JSON (sorted artifacts, fixed key order, `\n` line ending); the APK
certificate hash is taken from `apksigner verify --print-certs` (documented), not computed by the tool.

### 3.5 `docs/updates.md`

Covers: threat model summary; key generation on an offline (air-gapped) machine with `keygen`; passphrase policy;
two offline backups of the encrypted key file (e.g. two encrypted USB drives in separate locations) and a paper
record of the public-key fingerprint; never on a networked dev machine/CI/cloud storage; adding the public key to
`UpdateTrust.PUBLIC_KEYS` in a normal PR; per-release procedure (build artifacts → `apksigner verify --print-certs` →
`manifest` → transfer to offline machine → `sign` → `verify --embedded` → upload `telvy-update.json` + `.sig` as the
**last** release assets); key rotation (ship a release with both keys, sign with the new one afterwards, remove the
old key two releases later); compromise response (ship an app release that removes the key, signed manifest with the
new key; Android remains protected by the APK certificate check, macOS/Windows by OS code signing).

## 4. Acceptance criteria

Each AC maps to at least one test named/annotated with its ID. Data tests run in `commonTest`/`jvmCommon` tests with
Ktor `MockEngine`, in-memory `Settings`, `RecordingLogSink`, virtual time, and Ed25519 key pairs generated at test
time (BouncyCastle, test scope only). Android adapters use Robolectric host tests (as AC-22 of app-shells); UI tests
use `runComposeUiTest` in `desktopTest`. ACs marked **[security]** are the plan §5 updater security tests.

**Manifest signature (V1–V3)**
- AC-1 A manifest signed over `DOMAIN || bytes` with an embedded key verifies and parses into `UpdateManifest`
  equal to the expected fixture.
- AC-2 **[security] bad signature**: signature by a different key, one flipped bit, 63/65 bytes, non-Base64, empty
  file, and a signature over the bytes *without* `DOMAIN` → `SignatureInvalid`; `MockEngine` records no artifact
  request and no file is created.
- AC-3 **[security] tampered manifest**: changing one byte (version, an artifact `sha256`, a `url`, a
  `signingCertSha256`) with the original signature → `SignatureInvalid`.
- AC-4 Signature is checked before parsing: invalid JSON + bad signature → `SignatureInvalid`; validly signed invalid
  JSON → `ManifestMalformed`; validly signed `schema = 2` → `UnsupportedSchema`.
- AC-5 Size caps: a manifest response of `MAX_MANIFEST_BYTES + 1` or a signature of 257 bytes → `ManifestTooLarge`,
  and the engine stops reading after cap + 1 bytes (streamed fake body counts reads).
- AC-6 Keys: a manifest signed by the second of two embedded keys verifies; with an empty key list `check()` sets
  `NotConfigured` and performs no request; a non-32-byte embedded key fails a unit test on `UpdateTrust.PUBLIC_KEYS`.
- AC-7 Validation (validly signed) → `ManifestMalformed` for: non-semver version, `size` ≤ 0 or > `MAX_ARTIFACT_BYTES`,
  `sha256` not 64 lowercase hex, artifact URL with `http://`, another host, another repo, a different `v<version>/`
  path, `..`/`%2F`/query/fragment in the file name, APK without `packageName`/`versionCode`/certs or non-APK with
  them, missing `notes.en`, notes > 4000 chars.

**Fetching**
- AC-8 Requests go only to `MANIFEST_URL`/`SIGNATURE_URL` and the selected artifact URL, carry no `Authorization`
  or `Cookie` header, and the Koin binding uses the unqualified plain `HttpClient` (resolved instance has no
  `GoogleAuth` plugin).
- AC-9 A redirect to a host outside `ALLOWED_HOSTS` → `UntrustedHost`; a redirect to `http://` is rejected by
  `HttpsOnly` (→ `Network`, nothing downloaded).
- AC-10 Rollback: after a verified 1.3.0 manifest, a validly signed 1.2.0 manifest → `ManifestRollback`;
  1.3.0 again is accepted; `HighestSeenVersion` is only raised after successful verification.

**Downgrade and version**
- AC-11 **[security] downgrade (manifest)**: Android manifest `versionCode` equal to installed → `UpToDate`, lower →
  `UpToDate`; Desktop `AppVersion` equal/lower → `UpToDate`; in both cases no artifact request is made and
  `install()` is impossible (state never reaches `Available`).
- AC-12 **[security] downgrade (archive)**: manifest offers a newer `versionCode` but the downloaded archive reports
  `versionCode` ≤ installed → `Downgrade`; archive `versionCode` ≠ manifest → `Downgrade`; file deleted, installer
  gateway never called.
- AC-13 Desktop with `versionName = "dev"` (unparsable) → `NotConfigured`, no request.

**Download and hash (V5)**
- AC-14 **[security] tampered hash**: an artifact body differing in one byte from the manifest `sha256` →
  `HashMismatch`; the file is deleted; `ArchiveInspector`, `OsSignatureVerifier` and the installer are never called.
- AC-15 Body longer than `size` → aborted after `size + 1` bytes with `SizeMismatch`; shorter → `SizeMismatch`;
  partial files are deleted on failure and on `cancel()`; `Downloading.bytesRead` is monotonic.
- AC-16 Insufficient free space (fake) → `InsufficientStorage` before any request; so does a storage seam that throws
  (free space, creating or listing the directory), with no crash. Startup cleanup deletes downloaded files for
  versions ≤ installed.
- AC-17 TOCTOU: if the verified file is modified before `install()` (test hook), the gateway's re-hash fails →
  `HashMismatch`; Android abandons the session (Robolectric shadow records `abandon()`), Desktop starts no process.
- AC-18 Chain order: with recording fakes, the call order is fetch manifest → fetch signature → verify → select →
  download → inspect/OS-verify → install, and each failing step (one test per step) prevents all later calls.

**Android (V6–V7)**
- AC-19 **[security] wrong certificate**: archive signer set ≠ installed set → `CertificateMismatch`; archive set ==
  installed set but ≠ manifest set → `CertificateMismatch`; archive with an extra signer (multiple signers) →
  `CertificateMismatch`; `ArchiveInspector` returns `null` (no `signingInfo`) → `CertificateMismatch`; archive
  `packageName` ≠ `tv.telvy` → `PackageMismatch`. In all cases the file is deleted and the installer is not called.
- AC-20 `AndroidArchiveInspector` maps `SigningInfo` per §3.2 (single signer with rotation history → last entry;
  multiple signers → all) and hashes DER bytes (Robolectric `PackageInfo` fixtures).
- AC-21 `AndroidPackageInstallerGateway` (Robolectric `ShadowPackageInstaller`): session uses `MODE_FULL_INSTALL`
  and `setAppPackageName`, never requests downgrade; commit `PendingIntent` targets the explicit
  `InstallStatusReceiver` component; `STATUS_PENDING_USER_ACTION` starts the confirmation intent; a broadcast with a
  foreign session id is ignored; `STATUS_FAILURE*` → `InstallFailed`.
- AC-22 `canRequestPackageInstalls() == false` → `NeedsInstallPermission`; `openInstallPermissionSettings()` starts
  `ACTION_MANAGE_UNKNOWN_APP_SOURCES` with `package:tv.telvy`, returns `false` on `ActivityNotFoundException`.
- AC-23 Manual (reported in the impl PR): on an API 28 and a current-API emulator or device, `fullRelease` N → N+1
  signed with the same test key installs via the system confirmation; N+1 signed with another key is refused at V6
  (before `PackageInstaller`); N → N−1 is refused. Uses a locally signed test manifest via an internal test-only
  service constructor (the production binding always uses `UpdateEndpoints`).

**Desktop (V6–V7)**
- AC-24 macOS verifier (fake `CommandRunner`): exact argv for `codesign` (with the Team-ID requirement) and `spctl`;
  any non-zero exit → `Invalid` → `OsSignatureInvalid`, file deleted; `MACOS_TEAM_ID == null` → `NotAvailable`,
  no command run.
- AC-25 Windows verifier: the script text is constant and contains no file path; the path is only in
  `TELVY_UPDATE_FILE`; `Valid` + expected hash → `Verified`; `NotSigned`/`HashMismatch`/other hash → `Invalid`;
  a path containing `'; calc; '` is passed through unchanged as an environment value.
- AC-26 Hand-off: after a successful re-hash the installer is started with the per-OS argv of §3.2 (absolute
  executable path, file as a separate argument, no shell) and `install()` completes so the shell exits; Linux format
  detection selects `deb`/`rpm`/none from fake `dpkg-query`/`rpm` results.
- AC-27 Manual (macOS only; the user's only hardware): DMG flow with a test manifest up to `open`; the
  Windows/Linux paths are covered by AC-25/AC-26 fakes and noted as not manually verified in the PR.

**foss / wiring**
- AC-28 `checkFossDependencies` fails if `fossReleaseRuntimeClasspath` contains project `:data:updater` (pure-function
  fixture test) and passes for the real build; the `foss` flavor module binds `UpdateService.Disabled`.
- AC-29 `ManifestSecurityRules`: `REQUEST_INSTALL_PACKAGES` is allowed only for applicationId `tv.telvy` (fixture with
  it under `tv.telvy.foss` → `permissions` violation); merged manifests of all four variants pass; `fullRelease`
  contains `InstallStatusReceiver` with `exported="false"` and `REQUEST_INSTALL_PACKAGES`, `fossRelease` contains
  neither.
- AC-30 Koin `verify()` passes for the `full` flavor module with `updaterModule`, for `foss`, and for Desktop.

**UI**
- AC-31 `UpdateViewModel` mirrors service states through a full happy path and `cancel()`; every `UpdateError` maps
  to a string; all security errors map to the single "could not be verified" message.
- AC-32 (UI) `UpdateScreen` on TV: initial focus on the primary action; release notes containing `<b>x</b>` and
  `https://evil.example` render literally and expose no link/click semantics; D-pad Down scrolls long notes.
- AC-33 (UI) `UpdateBanner` appears only for an automatic-check `Available` version ≠ `SkippedVersion`, never takes
  initial focus, "Later" persists `SkippedVersion`, "Details" opens `UpdateRoute`.
- AC-34 Auto-check runs at most once per 24 h (virtual clock), never when `AutoCheck` is false, never with
  `UpdateService.Disabled`; a manual check ignores interval and skip.
- AC-35 New `update_*` strings exist in en and ru (existing parity test).

**Logging**
- AC-36 `Redactor` also masks the query parameters `X-Amz-Signature`, `X-Amz-Credential`, `jwt` and `token` (existing
  `sig` already covered); a `RecordingLogSink` captures no unredacted redirect URL during a full flow, and security failures
  are logged at `Warn` without manifest contents.

**Tooling and docs**
- AC-37 `update-signer` end-to-end in a temp dir (console abstraction faked): `keygen` → `manifest` → `sign` →
  `verify` succeeds and the `.sig` verifies with the app's `ManifestVerifier`; `verify --artifacts` with a modified
  artifact fails; wrong passphrase fails without output files; `keygen` refuses to overwrite and creates mode 0600;
  `sign` refuses a 0644 key file; captured stdout/stderr never contain the seed (hex/Base64) or passphrase.
- AC-38 `manifest` output is byte-identical for identical inputs (determinism) and builds URLs from
  `ARTIFACT_URL_PREFIX`.
- AC-39 `docs/updates.md` covers every topic in §3.5; the repository contains no private key file (a build-logic
  test scans tracked files for the `TELVY-ED25519-KEY-V1` header and PEM private-key headers).

**Build**
- AC-40 `./gradlew prePr` passes, including the new modules' detekt/tests/Kover and `:tools:update-signer:test`;
  any new artifact is recorded in `verification-metadata.xml`.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | Only `core:network`'s plain client (HTTPS-only, TLS 1.2+, system trust); fixed URLs; final host allow-list; artifact URL prefix pinned to `vlad-dexcom/Telvy` releases (AC-7–AC-9). Transport is not trusted: integrity comes from V2–V6. |
| 3.2 Tokens | No | No secrets in the app. The offline signing key never touches the repo/app; encrypted key file (Argon2id + AES-GCM) only on the offline machine (§3.4, AC-37, AC-39). |
| 3.3 Auth-header isolation | Yes | Unqualified client, no `GoogleAuth`; no `Authorization`/`Cookie` sent to GitHub (AC-8). |
| 3.4 Backups | Yes | Android downloads in `noBackupFilesDir`; update settings are non-secret. |
| 3.5 Android components | Yes | Only one new component, `InstallStatusReceiver`, `exported="false"`, reached only via an explicit `PendingIntent`; validates the session id (AC-21, AC-29). `REQUEST_INSTALL_PACKAGES` only in `full` (AC-29). |
| 3.6 Updates | **Core of this task** | Ed25519-signed manifest with offline key and embedded public key (AC-1–AC-7); version, SHA-256, APK cert SHA-256 in the manifest; chain signature → hash → `getPackageArchiveInfo` cert == installed → `PackageInstaller` (AC-14, AC-18–AC-21); downgrade refused at manifest and archive level plus manifest-rollback guard (AC-10–AC-12); Desktop same chain plus macOS/Windows code signing where available (AC-24–AC-26). |
| 3.7 Remote JS | No | Release notes are plain text, never HTML/Markdown, no links (AC-32). |
| 3.8 Logs | Yes | GitHub asset redirect URLs carry signed query params; `Redactor` extended (AC-36). |
| 3.9 Privacy | Yes | One request to GitHub per 24 h at most, can be turned off (AC-34); nothing sent except the GET; `foss` has no updater (AC-28). |
| 3.10 Supply chain | Yes | No new third-party library (BouncyCastle, okio, Robolectric already pinned); release manifest signing is the release-integrity mechanism; packaging consumes the tool. |
| 3.11 R8 / debuggable | Yes | `:data:updater` keep rules only if R8 requires them (kotlinx.serialization models); release builds in `prePr` (AC-40). |
| 3.12 DIAL / cast | No | — |

## 6. Dependencies

Uses (no changes unless listed):
- `core:security` `Crypto.ed25519Verify` (BouncyCastle RFC 8032, works on minSdk 28), `Crypto.aesGcmEncrypt/Decrypt`
  (tool), `Crypto.sha256`; streaming hashes via okio `HashingSink.sha256`.
- `core:network` `createHttpClient` (via the unqualified Koin binding), `HttpsOnly`.
- `core:settings` (`UpdateSettings` keys, all non-secret names), `core:common` (`AppResult`, `Log`, `AppDirectories`).
- `app-shells`: `AppInfo.versionName`/`Distribution`, the `full`/`foss` `flavorModule` extension point,
  `checkFossDependencies`, `ManifestSecurityRules`.

Shared-file changes:
- `settings.gradle.kts`: `include(":data:updater-api")`, `include(":data:updater")`, `include(":feature:update")`,
  `include(":tools:update-signer")`.
- `core/common` `Redactor`: add `X-Amz-Signature`, `X-Amz-Credential`, `jwt`, `token` query parameters (AC-36).
- `core/navigation`: `UpdateRoute`.
- `app/shared`: depends on `:feature:update`, `:data:updater-api`; registers `UpdateRoute`, `UpdateBanner`,
  `viewModel { UpdateViewModel(get()) }`; startup auto-check.
- `app/android`: `fullImplementation(projects.data.updater)`; `full` `flavorModule` includes `updaterModule`; `foss`
  binds `UpdateService.Disabled`.
- `app/desktop`: depends on `:data:updater`, includes `updaterModule`, exits after a successful `install()`.
- `build-logic`: `ManifestSecurityRules.AllowedPermissions` becomes per-applicationId capable via
  `ApplicationIdPermissions` (applicationId → permission → justification; `tv.telvy` is the `full` flavor) with
  `REQUEST_INSTALL_PACKAGES` → `tv.telvy` only, justification "self-update of the full flavor via PackageInstaller";
  other flavor-only permissions (e.g. crash-reporting's) extend the same map; `FossDependencyRules.ForbiddenProjects`
  forbids project `:data:updater` (checked by `checkFossDependencies` on resolved project components); a tracked-files private-key scan task wired into `prePr`
  (AC-39); a JVM application convention (or plain `application` plugin + detekt/Kover conventions) for
  `:tools:update-signer`.
- `core/resources`: `update_*` strings (en, ru).
- `docs/updates.md` (new).

Consumers / impact:
- `packaging`: produces artifacts whose names match the manifest, sets `jpackage.app-version` to the same
  `AppVersion` as Android `versionName` (macOS rejects major 0 — the first public version must be ≥ 1.0.0 or
  packaging must align both), fills `DesktopSigningIdentity`, runs `update-signer`, and must refuse a public release
  while `UpdateTrust.PUBLIC_KEYS` is empty.
- `settings-feature`: adds the "Check for updates" entry (navigates to `UpdateRoute`) and the `AutoCheck` toggle
  (hidden in `foss`).
- `security-tests`: reuses AC-2, AC-3, AC-11/12, AC-14, AC-19 as the plan §5 updater tests.

## 7. Resolved decisions

All proposals were accepted (decided by the coordinator on behalf of the user); decisions 6 and 12 were explicitly endorsed.

1. **Module split.** Plan §2 lists only `data/updater`, but `feature → data/*-api` (plan §2 rule) and `foss` must not
   ship installer code. *Decision*: `:data:updater-api` (contracts, in `:app:shared` for all builds) + `:data:updater`
   (implementation, only `full` and Desktop), mirroring `auth`.
2. **Signature format.** *Decision*: detached `telvy-update.json.sig` (Base64 of the raw 64-byte signature) over
   `DOMAIN || exact manifest bytes`; verify before parsing — no JSON canonicalization problems, and the domain prefix
   prevents reuse of a signature made with the same key for anything else.
3. **One manifest for all platforms or one per platform?** *Decision*: one `telvy-update.json` per release listing all
   artifacts; one signature per release, simpler offline procedure.
4. **Freeze/replay of an old, validly signed manifest.** An attacker who controls the network (despite HTTPS) or
   GitHub could serve an older signed manifest to withhold updates. *Decision*: no expiry field (an offline key cannot
   re-sign on a schedule); rollback to a lower version is rejected via `HighestSeenVersion` (AC-10); withholding is
   accepted as a residual risk and documented in `docs/updates.md`.
5. **Key rotation.** *Decision*: up to two embedded manifest keys (any may verify). APK signing-key rotation (v3
   lineage) is not supported: the certificate sets must be equal, so a rotated APK key would require a manual
   reinstall — revisit if the APK key ever changes.
6. **No public key yet.** The user must create the offline key; this task must not. *Decision*: ship with an empty
   `PUBLIC_KEYS`; the updater is `NotConfigured` (no network, UI says updates are unavailable) — fails closed. The
   user adds the public key in a one-line PR after running `keygen` offline; `packaging` blocks public releases until
   then.
7. **Desktop install method.** *Decision*: hand off to the OS installer and quit (Windows `msiexec /i`, macOS `open`
   the DMG for the user to drag-replace, Linux `xdg-open` the DEB/RPM for the system package UI). No in-place
   replacement of the running app, no elevation by Telvy. AppImage is not a current target format; if `packaging`
   adds it, AppImage gets "notify + open releases page" only.
8. **Desktop OS code signing "where available".** *Decision*: enforced whenever `packaging` sets the identity
   (`MACOS_TEAM_ID`, `WINDOWS_SIGNER_CERT_SHA256`); if `null` (unsigned/dev builds) or on Linux the OS check is
   `NotAvailable` and the update proceeds on manifest signature + hash, with a visible note. `packaging` must set
   both identities before the first public Windows/macOS release.
9. **Automatic checks.** *Decision*: on by default in `full`/Desktop, at most once per 24 h at app start, user can
   disable; no background checks; banner is non-modal and does not steal TV focus; `foss` never checks.
10. **Signing tool: Kotlin CLI or shell script (openssl)?** *Decision*: Kotlin/JVM CLI in `:tools:update-signer` reusing
    the app's `UpdateManifest`/`ManifestVerifier` (one implementation, tested in `prePr`); openssl differs across
    macOS (LibreSSL) and Linux and cannot reuse the verifier.
11. **Key-file encryption.** *Decision*: Argon2id (m = 64 MiB, t = 3, p = 1) + AES-256-GCM via BouncyCastle (already
    a dependency) and `core:security` `Crypto`; passphrase only from the console.
12. **`getPackageArchiveInfo` signing info on API 28–32.** Some OEM builds may return no `signingInfo` for archives.
    *Decision*: platform API, fail closed on `null` (AC-19); if AC-23 shows nulls on a real device of the plan §5
    matrix, add Google's `com.android.tools.build:apksig` to read the APK signing block (spec update + verification
    metadata in the same PR).
13. **Prerelease/beta channel.** *Decision*: none in MVP; `releases/latest` excludes GitHub prereleases, so test
    releases can be published as prereleases without reaching users.
14. **Where the UI lives.** *Decision*: `UpdateScreen` behind `UpdateRoute` (entry added by `settings-feature`) +
    `UpdateBanner` in `:app:shared`; no blocking dialog (designsystem has none, and TV focus must not be stolen).
15. **Resumable downloads.** *Decision*: no; a failed/cancelled download restarts from zero (simpler, no partial
    files to trust).

## 8. Implementation notes (impl PR)

Minor shape changes made in the implementation PR, with justification (§3 allows them when recorded here):

- `UpdateState.Available.fromAutoCheck` — the banner must appear only for an automatic-check result (AC-33) and
  `UpdateService` has no other way to tell the UI which check produced the state.
- `UpdateState.Installing` on Desktop is set only after the installer was started, so `:app:desktop` can exit on it
  without new API; on Android it is set before the system confirmation.
- `PackageInstallerGateway.canInstall()` / `openInstallPermissionSettings()` (defaults `true` / `false`) and the
  documented `AppError` → `UpdateError` mapping — the platform-neutral service needs the Android permission state for
  `NeedsInstallPermission` and `openInstallPermissionSettings()` (AC-22).
- `ArtifactSelector` names the "Platform selector" constructor parameter; `ManifestVerifier.MAX_SIGNATURE_BYTES`
  names the 256-byte signature cap.
- `updaterModule` is `expect`/`actual`; Desktop's `DesktopSigningIdentity` lives in `desktopMain`.
- `UpdateViewModel.checkAutomatically()` — `TelvyApp` runs the startup auto-check through the ViewModel so it happens
  once per app start (not on recomposition or rotation) without `:app:shared` resolving `UpdateService` itself.
- `DefaultUpdateService` resolves the `HttpClient` and `Settings` lazily (internal constructor), so composing
  `TelvyApp` with the real updater still creates no `HttpClient` at startup (app-shells AC-11).
- Cancellation: `check()`, `download()` and `install()` run as a job that `cancel()` stops. When that job or the
  calling coroutine (a screen's `viewModelScope`) is cancelled, the service restores a usable state under
  `NonCancellable`: `Checking` → `Idle`; `Downloading`/`Verifying` → partial file deleted, `Available`; `Installing`
  → `ReadyToInstall` with the verified file kept. The app singleton is never left busy.
- Startup cleanup (§3.2 Android/Desktop, AC-16) runs at the start of every `check()`, so it also runs on startup
  when the auto-check is not due, `AutoCheck` is off, or the updater is `NotConfigured`.
