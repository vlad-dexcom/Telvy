# Spec: crash-reporting

Task `crash-reporting` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `app-shells`
([spec](app-shells.md)), which depends on `core-modules` ([spec](core-modules.md)).
Status: **accepted** (decisions in §7). The implementation PR must reference the acceptance-criteria IDs (`AC-n`)
below in test names/KDoc and in its description.

## 1. Goal

Crash reporting that respects plan §3.8 (logs) and §3.9 (privacy):

- **Android `full`**: Firebase Crashlytics, **opt-in**. Nothing is collected or sent until the user turns it on.
  Turning it off stops collection and deletes reports that have not been sent. No user identifiers, no breadcrumbs,
  and every exception message is redacted before Crashlytics sees it.
- **Android `foss`**: no crash reporting and **no** Firebase or Google Play services artifact, resource, manifest
  entry or Gradle task. A stricter `foss` dependency guard in `./gradlew prePr` enforces this.
- **Desktop**: local crash logs only. They are redacted, rotated, written with owner-only permissions and never
  uploaded. The user can open their folder or clear them.
- **Consent hook**: a platform-neutral `CrashReporting` API in a new `:core:crash` module. The `settings-feature`
  task uses it to render the toggle and the "open crash logs" action. This task adds no UI.
- **No credentials in the repository**: the build works without `google-services.json`. The Firebase Gradle
  plugins are applied only when that file exists, and the file is git-ignored (AC-20…AC-23).

## 2. Out of scope

- The settings UI (toggle, explanation text, "open folder"/"clear" buttons) and its strings: `settings-feature`.
- A first-run consent prompt (see §7 decision 3).
- Uploading R8 mapping files for real releases and providing the real `google-services.json` at release time:
  `packaging`. This task only provides the switch (AC-22).
- Firebase Analytics, Performance, Remote Config and the Crashlytics NDK. They are not added, and AC-17 forbids them.
- Crash reporting in `foss` of any kind, including local logs on Android (see §7 decision 4).
- Native crashes on Desktop (libmpv/JCEF `hs_err_pid*.log`, core dumps): see §7 decision 8.
- A rolling general-purpose app log file. `Log` keeps its current sinks (logcat/stderr).
- Crash dialogs, "send report" buttons, user feedback forms.

## 3. Public interfaces

Signatures are normative for names and semantics. Minor shape changes (extra default parameters, helpers) are
allowed if this spec is updated in the same PR. All new modules use `explicitApi()`.

### 3.1 `:core:crash` (new, package `tv.telvy.core.crash`)

Conventions: `telvy.kmp.library`. Depends on `:core:common` and `:core:settings` only, and has no network
dependency (AC-14). The `commonMain` API is consumed by `feature/settings`. The Desktop implementation is in
`desktopMain`. The Crashlytics implementation is **not** here (§3.3), so `foss` never depends on Firebase.

```kotlin
// ---- commonMain ----

/** What this build can do; settings-feature shows the toggle only for RemoteOptIn and LocalLogs. */
public enum class CrashReportingCapability {
    /** foss: nothing is reported or stored. */
    None,
    /** Android full with Firebase configured: Crashlytics after explicit consent. */
    RemoteOptIn,
    /** Android full built without google-services.json: Crashlytics is present but cannot run. */
    Unavailable,
    /** Desktop: local crash logs, never uploaded. */
    LocalLogs,
}

/** Consent hook for settings-feature. Bound in Koin by the app/flavor module (one instance). */
public interface CrashReporting {
    public val capability: CrashReportingCapability
    /** Current consent; emits the persisted value (default per §3.2) and every change. */
    public val enabled: Flow<Boolean>
    /** Persists consent and applies it immediately (AC-5, AC-6, AC-11). No-op for None/Unavailable. */
    public suspend fun setEnabled(enabled: Boolean)
    /** Desktop only (capability LocalLogs); null elsewhere. */
    public val localLogs: LocalCrashLogs?
}

/** Explicit non-fatal reporting for call sites that catch an unexpected exception. */
public interface CrashReporter {
    /** Sanitized (CrashSanitizer) before it leaves the process or reaches disk; dropped when consent is off. */
    public fun recordNonFatal(throwable: Throwable)
    /** Only allow-listed keys; the value is sanitized and must pass [CrashKey.accept], else it is dropped. */
    public fun setKey(key: CrashKey, value: String)
}

/** Desktop members in desktopMain; an empty actual on Android (localLogs is always null there). */
public expect interface LocalCrashLogs

/**
 * The only custom keys that may be attached to a report. No user, account, video or query data. Every key has a
 * closed value set mirroring the app enum it comes from (core:crash cannot depend on those modules; a test in
 * app:shared keeps them in sync).
 */
public enum class CrashKey(public val wireName: String, public val allowedValues: Set<String>) {
    Distribution("distribution", …),     // Distribution names: Full / Foss / Desktop
    DeviceType("device_type", …),        // DeviceType names: Tv / Phone / Desktop
    TopLevelScreen("screen", …),         // TopLevelDestination names: Home / Search / Library / Settings
    PlayerEngine("player_engine", …);    // media3 / mpv
    /** The sanitized value if it matches VALUE_PATTERN and is in allowedValues, else null (the key is dropped). */
    public fun accept(value: String): String?
    public companion object { public val VALUE_PATTERN: Regex /* [A-Za-z0-9_.-]{1,32} */ }
}

/** No-op implementations: foss binds both, tests may use them. */
public object NoCrashReporting : CrashReporting      // capability None, enabled = flowOf(false)
public object NoOpCrashReporter : CrashReporter

// ---- jvmCommonMain (JVM source set shared by Android and Desktop: copies stack traces) ----

/** Makes a throwable safe to report or store (plan §3.8/§3.9). Pure, never throws. */
public object CrashSanitizer {
    public const val MAX_MESSAGE_LENGTH: Int = 512
    /**
     * Returns a copy with the original stack trace, cause chain and suppressed exceptions. Every message is
     * Redactor.redact(…) + email addresses → "[EMAIL]" + [homeDir] (if given) → "~", truncated to
     * MAX_MESSAGE_LENGTH and prefixed with the original class name ("java.io.IOException: …"), so a report still
     * shows the real exception type. If sanitizing fails, returns a throwable with message "[REDACTED]" and the
     * original stack trace. Idempotent: a throwable it returned is returned unchanged (handler chains).
     */
    public fun sanitize(throwable: Throwable, homeDir: String? = null): Throwable
    /** Same text rules for a single string (crash keys, thread names). */
    public fun sanitizeText(text: String, homeDir: String? = null): String
}

/**
 * Wraps the current default uncaught-exception handler so that it receives CrashSanitizer.sanitize(throwable).
 * Idempotent: does nothing if the current default is already a [RedactingUncaughtExceptionHandler].
 * Implemented in a JVM source set shared by Android and Desktop.
 */
public fun installRedactingUncaughtExceptionHandler(homeDir: String? = null)

// ---- desktopMain ----

public actual interface LocalCrashLogs {
    /** AppDirectories.logDir/crashes; may not exist yet. */
    public val directory: java.nio.file.Path
    /** Newest first. */
    public suspend fun list(): List<CrashLogFile>
    /** Creates the directory (0700) if needed and opens it in the OS file manager; false if unsupported/failed. */
    public suspend fun openFolder(): Boolean
    /** Deletes every crash log file in [directory] (and nothing else). */
    public suspend fun clear()
}
public data class CrashLogFile(val path: java.nio.file.Path, val createdAt: kotlin.time.Instant, val sizeBytes: Long)

/** Writes crash logs; used by DesktopCrashReporting and the uncaught-exception handler. */
public class LocalCrashLogWriter(
    directory: java.nio.file.Path,
    appVersion: String,
    clock: kotlin.time.Clock = kotlin.time.Clock.System,
    maxFiles: Int = 20,
    maxFileBytes: Int = 256 * 1024,
    maxTotalBytes: Long = 2L * 1024 * 1024,
) {
    /** Synchronous and safe to call on a dying thread; never throws; returns the written file or null. */
    public fun write(thread: Thread, throwable: Throwable, fatal: Boolean): java.nio.file.Path?
}

/** Desktop implementation of CrashReporting + CrashReporter (capability LocalLogs). */
public class DesktopCrashReporting(settings: Settings, writer: LocalCrashLogWriter, scope: CoroutineScope) :
    CrashReporting, CrashReporter {
    /** Installs the default uncaught-exception handler (chaining the previous one); idempotent. */
    public fun install()
}
```

Crash log file format (UTF-8, `crash-<yyyyMMdd'T'HHmmss'Z'>-<4 random hex>.log`, written to a temp file then
atomically renamed):

```
Telvy <versionName> (Desktop)
Time: <ISO-8601 UTC>
OS: <os.name> <os.version> <os.arch>
Java: <java.version> (<java.vendor>)
Thread: <sanitized thread name>
Fatal: <true|false>

<sanitized stack trace: Throwable.printStackTrace format of CrashSanitizer.sanitize(t, user.home)>
```

The file never contains environment variables, system-property dumps, the user name, the home path, settings
values or log history. A file longer than `maxFileBytes` is cut and ends with `…[truncated]`. After each write the
oldest files are deleted until at most `maxFiles` remain and the total size is at most `maxTotalBytes`. On POSIX
the directory is `0700` and files are `0600`. On Windows the files inherit the per-user `%LOCALAPPDATA%` ACLs.

### 3.2 Additions to existing core modules

`:core:common` (additive; core-modules §3.1):

```kotlin
// jvmCommonMain: public entry point to the existing internal redactedThrowable(), used by CrashSanitizer.
public fun Redactor.redact(throwable: Throwable): Throwable

// desktopMain, AppDirectories: per-OS log location, not created by this call.
// macOS ~/Library/Logs/Telvy; Windows %LOCALAPPDATA%\Telvy\logs (fallback ~/AppData/Local/Telvy/logs);
// Linux/other ${XDG_STATE_HOME:-~/.local/state}/telvy/logs (relative XDG_STATE_HOME ignored, as for dataDir).
public val logDir: java.nio.file.Path
```

`:core:settings` `AppSettings` (additive):

```kotlin
/** Android full: Crashlytics consent. Default false (opt-in, plan §3.9). */
public val CrashReportingEnabled: SettingKey.BooleanKey   // "crash_reporting_enabled", false
/** Desktop: local crash logs. Default true (§7 decision 2). */
public val LocalCrashLogsEnabled: SettingKey.BooleanKey   // "local_crash_logs_enabled", true
```

### 3.3 `:app:android`

All Firebase code lives in `src/full`. `src/main` and `src/foss` must not reference Firebase.

```kotlin
// src/full/kotlin/tv/telvy/crash/
/** Thin seam over FirebaseCrashlytics so host tests run without Firebase. */
internal interface CrashlyticsFacade {
    fun setCollectionEnabled(enabled: Boolean)
    fun deleteUnsentReports()
    fun recordException(throwable: Throwable)
    fun setCustomKey(key: String, value: String)
}
/** Returns null when FirebaseApp.getApps(context) is empty (no google-services.json) → capability Unavailable. */
internal fun firebaseCrashlyticsFacade(context: Context): CrashlyticsFacade?

/** CrashReporting + CrashReporter for full; observes AppSettings.CrashReportingEnabled in the app scope. */
internal class CrashlyticsCrashReporting(
    facade: CrashlyticsFacade?, settings: Settings, scope: CoroutineScope, distribution: Distribution,
    reconcileDispatcher: CoroutineDispatcher = Dispatchers.IO,   // reconciliation never runs on the main thread
) : CrashReporting, CrashReporter
```

Behaviour of `CrashlyticsCrashReporting` (facade non-null):
- At start, and whenever the setting changes, it reconciles Crashlytics with the persisted consent.
  - `false`: `setCollectionEnabled(false)`, then `deleteUnsentReports()`.
  - `true`: `deleteUnsentReports()` (drops anything cached before consent), then `setCollectionEnabled(true)`.
- `recordNonFatal`/`setKey` are dropped while consent is off. Otherwise they pass through `CrashSanitizer` and the
  `CrashKey` validation.
- It never calls `setUserId`, `log` or `setCustomKeys` with anything outside `CrashKey`.
- After each opt-in it sets `CrashKey.Distribution` (keys set while consent was off were dropped, not queued).

`flavorModule` (app-shells §3.3):
- `full` binds `CrashlyticsCrashReporting` as `CrashReporting` and `CrashReporter` (one instance) and starts it
  from `TelvyApplication`.
- `foss` binds `NoCrashReporting` and `NoOpCrashReporter`.

`TelvyApplication.onCreate` (all flavors): first `installRedactingUncaughtExceptionHandler()`, after Firebase's
`FirebaseInitProvider` has run, so the redacting handler wraps Crashlytics' handler. Then `configureLogging`, Koin,
then `get<CrashReporting>()` to start the consent reconciliation.

`src/full/AndroidManifest.xml` (merged only into `full`):

```xml
<application>
    <!-- Opt-in: nothing is collected until CrashlyticsCrashReporting enables it after consent. -->
    <meta-data android:name="firebase_crashlytics_collection_enabled" android:value="false" />
    <meta-data android:name="firebase_analytics_collection_deactivated" android:value="true" />
    <meta-data android:name="google_analytics_adid_collection_enabled" android:value="false" />
</application>
```

Dependencies: `fullImplementation(platform(libs.firebase.bom))`, `fullImplementation(libs.firebase.crashlytics)`.
There is no `implementation`/`fossImplementation` of any Firebase/GMS artifact.

### 3.4 `:app:desktop`

`main()` installs the handler before anything else. The handler is
`DesktopCrashReporting`'s, created eagerly outside Koin from `AppDirectories.logDir` and `appVersion()`. Settings
are bound into it once Koin is up. `desktopAppModule` binds that instance as `CrashReporting` and `CrashReporter`.
If a crash happens before the consent value is known, the handler reads it with a blocking
`settings.get(LocalCrashLogsEnabled)` limited to 500 ms. If the read fails or times out, it writes nothing.

Exceptions on the AWT event thread and in coroutines without a handler reach the default handler, so both are
logged. Nothing in `:core:crash` or `:app:desktop` sends crash data over the network.

### 3.5 Build (`build-logic` and `app/android`)

**Firebase plugins without committed credentials**
- `telvy.android.application` applies `com.google.gms.google-services` and `com.google.firebase.crashlytics`
  **only if** `app/android/src/full/google-services.json` exists. The decision is made at configuration time, and
  the file is a configuration-cache input. Both plugins are `implementation` dependencies of `build-logic`, so they
  are always resolved and covered by dependency verification, even when they are not applied.
- When the plugins are applied:
  - `googleServices.missingGoogleServicesStrategy = IGNORE`, so `foss` variants, which have no JSON, build.
  - The Crashlytics extension has `mappingFileUploadEnabled = false` unless the Gradle property
    `telvy.crashlytics.uploadMapping=true` is set, so `prePr` never uploads anything.
  - Any Crashlytics/Google-services task or generated resource for a `foss` variant is disabled or removed.
    AC-18 checks the outcome.
- `.gitignore` gains `google-services.json`. `checkNoFirebaseConfigCommitted` fails if `git ls-files` lists any
  `google-services.json` or `GoogleService-Info.plist`.
- `build-logic/convention/src/test/resources/google-services.fake.json` is an obviously fake config (project
  `telvy-fake`, all-zero IDs). It is used only for the configured-mode verification in AC-23.

**`foss` guard (extends app-shells §3.5 `checkFossDependencies` / `FossDependencyRules`)**
- `checkFossDependencies` resolves **every** `foss` configuration, not only `fossReleaseRuntimeClasspath`:
  `foss{Debug,Release}{Runtime,Compile}Classpath`, `fossDebugUnitTestRuntimeClasspath`,
  `fossDebugAndroidTestRuntimeClasspath` (if present). Any other missing configuration fails the check (§8 note 14). `FossDependencyRules.ForbiddenGroups` is unchanged.
- New `check{FossDebug,FossRelease}NoGoogleServices` (pure function `FossArtifactRules`, unit-tested) fails if:
  - the merged manifest has a component or `meta-data` whose name starts with `com.google.firebase.`,
    `com.google.android.gms.` or `com.google.android.datatransport.`;
  - the merged resources (`SingleArtifact`/intermediate merged `values.xml`) define `google_app_id`,
    `gcm_defaultSenderId`, `google_api_key`, `google_crash_reporting_api_key`, `project_id`,
    `com.google.firebase.crashlytics.mapping_file_id` or `com.crashlytics.android.build_id`;
  - any task whose name contains a `foss` variant name and `GoogleServices` or `Crashlytics` is enabled.
- `full` guard (`checkFullDependencies`, same pure function style): `fullReleaseRuntimeClasspath` contains no
  `firebase-analytics*`, `firebase-measurement*`, `play-services-measurement*`, `play-services-ads-identifier`,
  `firebase-crashlytics-ndk`, `firebase-perf*`, `firebase-config*`.
- `ManifestSecurityRules.AllowedPermissions` becomes flavor-aware. `full` may additionally have
  `android.permission.ACCESS_NETWORK_STATE`, with the justification "Firebase datatransport checks connectivity
  before upload". `foss` keeps the app-shells set. Any other new permission fails.
- `prePr` additionally depends on `checkFossNoGoogleServices*`, `checkFullDependencies` and
  `checkNoFirebaseConfigCommitted`.

## 4. Acceptance criteria

Each AC maps to at least one test named/annotated with its ID.
- Android host tests run as `testFullDebugUnitTest` / `testFossDebugUnitTest`, with fakes for `CrashlyticsFacade`.
- Desktop tests run in `desktopTest`.
- Build checks have pure-function unit tests in `build-logic` with failing fixtures, as in app-shells AC-15/AC-18.
- AC-23 is a manual verification recorded in the PR description.

**sanitization (`:core:crash`)**
- AC-1 `CrashSanitizer.sanitize` masks in the message, every cause and every suppressed throwable:
  - every Redactor case from core-modules AC-4 (`access_token`, `Bearer …`, `Cookie`, `sig`, `pot`, …);
  - email addresses;
  - the given home dir.

  It keeps the stack traces unchanged, prefixes the message with the original class name and truncates the
  message to `MAX_MESSAGE_LENGTH`. A cyclic cause chain terminates.
- AC-2 `sanitize` never throws. When the input's `message`/`toString` throws, the result has message `[REDACTED]`
  and the original stack trace.
- AC-3 `installRedactingUncaughtExceptionHandler` wraps the previous default handler. A thrown exception that
  contains `access_token=abc` reaches the previous handler sanitized. Calling the function twice wraps only once.
- AC-4 `setKey` accepts only `CrashKey` values matching `VALUE_PATTERN` after sanitization; other values are
  dropped. There is no API that accepts a free-form key.

**Android `full` (host tests with fake facade)**
- AC-5 With the default settings, startup reconciliation calls `setCollectionEnabled(false)` and
  `deleteUnsentReports()`, and no `recordException`/`setCustomKey` reaches the facade. `recordNonFatal`/`setKey`
  are dropped.
- AC-6 `setEnabled(true)` persists `crash_reporting_enabled=true` and calls `deleteUnsentReports()` **before**
  `setCollectionEnabled(true)`. After that, `recordNonFatal(t)` passes `CrashSanitizer.sanitize(t)` to the facade.
- AC-7 `setEnabled(false)` after `true` calls `setCollectionEnabled(false)` then `deleteUnsentReports()`. Later
  non-fatals are dropped. On the next start, a persisted `false` is re-applied, even if the facade was left enabled.
- AC-8 With no `google-services.json`, Firebase is not initialized: `firebaseCrashlyticsFacade` returns null. Then
  `capability == Unavailable`, `setEnabled` is a no-op, and building `flavorModule` and the startup sequence does
  not throw. A host test checks this, because it is the default `prePr` configuration.
- AC-9 The `full` merged manifest contains `firebase_crashlytics_collection_enabled=false` (checked on the merged
  manifest of `fullDebug` and `fullRelease`). The code never calls `setUserId`/`log` (detekt `ForbiddenMethodCall`
  for `FirebaseCrashlytics.setUserId` and `FirebaseCrashlytics.log`).
- AC-10 `TelvyApplication.onCreate` installs the redacting handler before Koin starts, in both flavors.
  Koin `verify()` (app-shells AC-10) passes for both flavor modules with the new bindings. `foss` resolves
  `CrashReporting` to `NoCrashReporting`, which has `capability == None`.

**Desktop**
- AC-11 With consent on, an uncaught exception on a background thread and one on the AWT event thread each write
  exactly one file in `directory`. The file has the §3.1 header and a sanitized stack trace: no `access_token`
  value, no `user.home` path, no `user.name`, no environment variable values. The previous handler is still
  called. With consent off, no file is written. If consent cannot be read within 500 ms, no file is written.
- AC-12 Rotation: after 25 writes, at most `maxFiles` files remain (the newest). The total size is at most
  `maxTotalBytes`. An oversized trace is truncated with `…[truncated]`. Only files matching `crash-*.log` are ever
  deleted.
- AC-13 On POSIX, the directory is created `0700` and files `0600`. Writes are atomic: no partial `crash-*.log`
  remains if the write fails mid-way. `write` never throws, even when the directory is read-only, and returns null.
- AC-14 Nothing is uploaded:
  - `:core:crash` has no dependency on `:core:network`, Ktor or OkHttp. A unit test or build check asserts this
    on its resolved Desktop runtime classpath.
  - detekt `ForbiddenImport` for `io.ktor`, `okhttp3`, `java.net.http`, `java.net.URL`, `java.net.HttpURLConnection`
    and `java.net.Socket` in `:core:crash` and in `app/desktop` crash code.
- AC-15 `LocalCrashLogs`:
  - `list()` returns the files newest first.
  - `clear()` deletes them and leaves other files in the directory alone.
  - `openFolder()` creates the directory and calls the injected opener. It returns false when `java.awt.Desktop`
    `OPEN` is unsupported, via an injectable opener seam.
- AC-16 `AppDirectories.logDir` resolves per OS as in §3.2, including the relative-`XDG_STATE_HOME` and missing
  `LOCALAPPDATA` fallbacks. The path is not created by the call.

**build: `foss` isolation and `full` limits**
- AC-17 `checkFullDependencies` passes. Unit tests show it fails for each forbidden `full` artifact in §3.5.
- AC-18 `checkFossDependencies` covers every `foss` configuration listed in §3.5. A fixture with a forbidden group
  only in `fossDebugCompileClasspath` fails. `checkFossNoGoogleServices*` passes for `fossDebug`/`fossRelease`.
  `FossArtifactRules` unit tests fail for:
  - a Firebase provider in the manifest;
  - a `google_app_id` resource;
  - a Crashlytics mapping-id resource;
  - an enabled `processFossReleaseGoogleServices` task.
- AC-19 `ManifestSecurityRules` permissions are flavor-aware. `ACCESS_NETWORK_STATE` passes for `full`, fails for
  `foss` and is backed by a fixture. *Amended by remote-control ([spec](remote-control.md) AC-57):* `ACCESS_NETWORK_STATE` is now allowed in every variant (Android
  TV remote control re-selects its LAN interface on network changes, in both flavors); a permission outside the
  allow-list still fails, in `full` and in `foss`. All four `check*ManifestSecurity` tasks still pass with Firebase merged into
  `full`, because Firebase components are `exported="false"` (app-shells AC-16).

**build: credentials**
- AC-20 Without `google-services.json` (the repository state), `./gradlew prePr` passes and both Firebase plugins
  are not applied. No placeholder config is generated into any variant.
- AC-21 `./gradlew prePr` passes overall:
  - all four Android variants build, `fullRelease` with R8 and the Firebase consumer rules;
  - the Desktop distributable builds;
  - `verification-metadata.xml` covers the Firebase BOM, Crashlytics and its transitive artifacts, and both
    Gradle plugins.
- AC-22 `checkNoFirebaseConfigCommitted` fails on a fixture repository listing `app/android/google-services.json`
  and passes on the real one. `.gitignore` contains `google-services.json`. With the plugins applied, mapping
  upload stays disabled unless `-Ptelvy.crashlytics.uploadMapping=true`.
- AC-23 (manual, recorded in the PR description) Steps:
  1. Copy `google-services.fake.json` to `app/android/src/full/google-services.json`.
  2. Run `./gradlew prePr`. It passes, including AC-18 for `foss`, and makes no network upload.
  3. Delete the file.

  In addition, on a device with the fake-config `fullDebug`:
  - with consent off, a forced crash makes no request to `*.crashlytics.com`/`firebase*.googleapis.com`, checked
    with a proxy or logcat `FirebaseCrashlytics` lines;
  - turning consent on and crashing again attempts an upload; it is expected to fail with the fake project.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes (`full` only) | Crashlytics uses its own HTTPS transport and the app's `network_security_config`, which is cleartext-off and uses system anchors (app-shells AC-19); no TLS customization. Desktop and `foss` add no network code (AC-14). |
| 3.2 Tokens | Indirect | Tokens never appear in reports: every message is passed through `Redactor` (AC-1, AC-3). No secrets are stored by this task; consent is a non-secret DataStore key. |
| 3.3 Auth-header isolation | No | No `HttpClient` is used or created. |
| 3.4 Backups | Yes | `allowBackup="false"` already covers Crashlytics' on-device cache and consent. Desktop logs are owner-only and not in any synced data dir; Linux logs go to `XDG_STATE_HOME`, not `~/.config` (AC-13, AC-16). |
| 3.5 Android components | Yes | Firebase merges `FirebaseInitProvider`, `ComponentDiscoveryService` and datatransport services/receiver, all `exported="false"`. The existing `exported`/`provider` rules verify this in all variants (AC-19). The only new permission is `ACCESS_NETWORK_STATE` in `full` (AC-19; since remote-control ([spec](remote-control.md) AC-57) it is in every variant). |
| 3.6 Updates | No | — |
| 3.7 Remote JS | No | — |
| 3.8 Logs | Yes | All crash text goes through `Redactor`, which also masks emails and the home path (AC-1, AC-11). There are no breadcrumbs: `Log` is not forwarded to Crashlytics, and `log()` is forbidden (AC-9). Desktop log files contain no environment variables or settings (AC-11). |
| 3.9 Privacy | Yes (core of the task) | Crashlytics is opt-in, defaulting to off at both the manifest and settings level. Pre-consent caches are deleted. Opt-out deletes unsent reports (AC-5…AC-7). There is no `setUserId` and no free-form keys (AC-4, AC-9). No Analytics/ad-ID (AC-9, AC-17). `foss` has no Firebase/GMS artifact, resource, manifest entry or task (AC-18). Desktop never uploads (AC-14). The Firebase Installation ID, which Crashlytics attaches when enabled, is pseudonymous; settings-feature must disclose it in the toggle text (see §7 decision 6). |
| 3.10 Supply chain | Yes | Firebase BOM, Crashlytics, google-services and Crashlytics Gradle plugins are pinned in the catalog and recorded in `verification-metadata.xml`. They are resolved even when not applied (AC-21). No credentials are committed (AC-22). Mapping upload is off by default (AC-22). |
| 3.11 R8 / debuggable | Yes | `fullRelease` builds with R8 using the Firebase consumer rules (AC-21). Release manifest rules are unchanged. |
| 3.12 DIAL / cast | No | — |

## 6. Dependencies

Tasks:
- **Depends on `app-shells`**: flavor modules, `AppInfo`, the app scope, `TelvyApplication`, `main()`, the
  manifest/foss checks.
- **Depends on `core-modules`**: `Redactor`, `RedactedThrowable`, `AppDirectories`, `Settings`/`AppSettings`.
- **Consumed by `settings-feature`**: renders the toggle from `CrashReporting.capability`/`enabled`/`setEnabled`
  and the Desktop "open crash logs"/"clear" actions via `localLogs`. It needs the explanation strings (ru/en),
  including the Firebase Installation ID disclosure.
- **Consumed by `packaging`**: provides the real `google-services.json` outside git at release time and runs the
  release build with `-Ptelvy.crashlytics.uploadMapping=true`, or uploads mapping files separately. The Desktop
  packaged app needs no extra configuration.
- Other modules may inject `CrashReporter` to record non-fatals. It is optional and no existing module is changed
  to do so in this task.

New catalog entries (latest stable at implementation time; must support AGP 9.5 and minSdk 28, see §7 decision 7):
- `com.google.firebase:firebase-bom`, `com.google.firebase:firebase-crashlytics` (BOM-managed; no `-ktx`, no `-ndk`).
- Plugins: `com.google.gms:google-services` (≥ 4.4 for `missingGoogleServicesStrategy`) and
  `com.google.firebase:firebase-crashlytics-gradle`. Both are `implementation` dependencies of `build-logic`.

Module graph:

```
core:crash  → core:common, core:settings            (no network)
app:shared  → core:crash                            (CrashReporting/CrashReporter types for Koin)
app:android → core:crash; fullImplementation firebase-bom + firebase-crashlytics
app:desktop → core:crash
feature:settings (later) → core:crash               (commonMain API only)
```

Shared-file changes:
- `settings.gradle.kts`: `include(":core:crash")`.
- `gradle/libs.versions.toml` and `gradle/verification-metadata.xml`: additive.
- `build-logic`:
  - `AndroidApplicationConventionPlugin`: conditional Firebase plugins, new checks.
  - `FossDependencyRules`: all `foss` configurations.
  - New `FossArtifactRules`/`FullDependencyRules`.
  - `ManifestSecurityRules`: flavor-aware `AllowedPermissions`.
  - Tests and fixtures.
- Root `build.gradle.kts`: new `prePr` dependencies.
- `.gitignore`: `google-services.json`.
- `core/common`: public `Redactor.redact(Throwable)` and `AppDirectories.logDir`. Spec
  [core-modules.md](core-modules.md) §3.1 is updated in the implementation PR.
- `core/settings`: two `AppSettings` keys.
- `app/android`: `src/full` Crashlytics code and manifest, `TelvyApplication`, both flavor modules.
- `app/desktop`: `Main.kt`, `desktopAppModule`.
- [app-shells.md](app-shells.md) §3.3/§3.5 is updated in the implementation PR: flavor bindings, permission
  allow-list per flavor, new checks.

## 7. Resolved decisions

All proposals below and the credentials approach (§3.5, AC-20…AC-23) were accepted (decided by the coordinator on behalf of
the user).

1. **Where does the Crashlytics implementation live?**
   *Decision*: in `app/android/src/full`, behind `CrashlyticsFacade`.
   - A separate Android library module would need a new Android-only convention and would still have to be added
     only as `fullImplementation`.
   - Keeping it in the `full` source set makes it structurally impossible for `foss` to compile against Firebase.
   - The platform-neutral API goes in a new `:core:crash`, so `feature/settings` depends only on `core/*`
     (plan §2 dependency rule).
2. **Desktop local crash logs: on or off by default?** The plan requires opt-in only for Crashlytics.
   *Decision*: **on** by default (`LocalCrashLogsEnabled = true`). The logs never leave the machine, are redacted and
   capped at 2 MiB. They are only useful if they exist before the first crash. Users can turn them off and clear
   them in Settings.
3. **First-run consent prompt on Android `full`?** *Decision*: no prompt in MVP. The toggle lives in
   Settings › Privacy (default off). A prompt can be added later without API changes: `CrashReporting` already
   exposes everything it needs.
4. **Local crash logs on Android (`foss`, or `full` without consent)?** *Decision*: no. Android has
   `ApplicationExitInfo`/logcat for developers, and storing traces on TV devices adds surface without a way to
   view them. Revisit after MVP.
5. **Keep redacted exception messages in Crashlytics reports, or send only class names and stack traces?**
   *Decision*: keep messages, but redacted, with emails and the home path masked and capped at 512 chars. Without
   messages most network/parsing crashes are undiagnosable. Code must not put user content (titles, queries,
   account names) into exception messages; this is a review rule added to the PR checklist.
6. **Firebase Installation ID.** Crashlytics attaches a pseudonymous installation ID once enabled, and it cannot be
   disabled while Crashlytics is on.
   *Decision*: accept it. The consent text in settings-feature names it ("a random installation ID, device model
   and OS version"). Opt-out plus `deleteUnsentReports()` is the user's control. Server-side deletion is out of
   scope.
7. **What if the Firebase Gradle plugins are incompatible with AGP 9.5 or cannot be kept out of `foss` variants?**
   *Decision*: fall back to manual initialization in `full`, without plugins:
   - `FirebaseApp.initializeApp(context, FirebaseOptions)` from an untracked `app/android/firebase.properties`,
     whose values are passed as `full`-only `resValue`s;
   - a `full`-only generated `com.google.firebase.crashlytics.mapping_file_id` resource;
   - mapping upload via the Firebase CLI in `packaging`.

   All ACs stay valid; only §3.5's first bullet group changes. The implementation PR states which path was used.
8. **Native crashes on Desktop (libmpv/JCEF, JVM `hs_err_pid*.log`).** HotSpot writes `hs_err` into the working
   directory, unredacted and including environment variables.
   *Decision*: out of scope here; a follow-up in `packaging`:
   - pass `-XX:ErrorFile` pointing to a private staging dir;
   - on next start, move the file into `logDir/crashes` with the "Environment Variables" section stripped and
     `CrashSanitizer.sanitizeText` applied.
9. **Log directory on Desktop.** `AppDirectories.dataDir` is `~/.config/telvy` on Linux, which is meant for
   configuration. *Decision*: add `AppDirectories.logDir` (XDG state dir on Linux, `~/Library/Logs` on macOS,
   `%LOCALAPPDATA%` on Windows, which does not roam) and keep crash logs under `logDir/crashes`.

## 8. Implementation notes (implementation PR)

Shape changes allowed by §3, with the reason:

1. `LocalCrashLogs` is an `expect interface` in `commonMain` (members in `desktopMain`, empty `actual` on Android),
   because the `commonMain` `CrashReporting.localLogs` must name the type.
2. `CrashSanitizer` and `installRedactingUncaughtExceptionHandler` are in `jvmCommonMain`: copying stack traces is
   JVM-only. `sanitize` is idempotent so the Desktop handler chain sanitizes once. It walks the copy returned by
   `Redactor.redact(Throwable)` and adds the email/home masking, truncation and class prefix.
3. `CrashKey.allowedValues` and `CrashKey.accept(value)` (review note "restrict screen values to the enum"): every key
   has a closed value set, so a pattern-valid free-form value (a video ID, a query word) is dropped. `accept` is
   public so `:app:android` applies the same validation. `app:shared` tests that the sets equal the
   `Distribution`/`DeviceType`/`TopLevelDestination` entries.
4. `CrashlyticsCrashReporting.reconcileDispatcher` (default `Dispatchers.IO`, review note "reconcile consent off the
   main thread"); `setEnabled` applies consent itself (serialized with the settings observer by a mutex, applied only
   when it changes) so "applies it immediately" holds.
5. `TelvyApplication.onCreate` delegates to `internal fun startTelvy(context, vararg modules)` so the startup order
   (handler before Koin) is tested with Robolectric. `app:shared`'s `AppScope` qualifier is now public so the `full`
   flavor module can use the app scope.
6. Desktop: `desktopAppModule` became `desktopAppModule(crashReporting)`. `app:desktop` passes a `DeferredSettings`
   (bound to Koin's `Settings` once Koin is up) to `DesktopCrashReporting`; until then reads suspend, so a crash before
   Koin hits the 500 ms timeout. `main()` installs `installRedactingUncaughtExceptionHandler(user.home)` and then
   `DesktopCrashReporting.install()`, so the chain is: log writer → redacting handler → previous handler/stderr
   (review note "test the order of the handler chain": tested in `:core:crash`, `:app:desktop` and `:app:android`).
   Desktop `setKey` validates and discards the value (the log format has no key section); `recordNonFatal` writes on
   `Dispatchers.IO` (injected only through an internal constructor, note 16).
7. `checkFullDependencies` allows two interface-only artifacts that `firebase-crashlytics` itself depends on:
   `firebase-config-interop` and `firebase-measurement-connector`. They match the `firebase-config*` /
   `firebase-measurement*` patterns, but contain no fetching or collection code, and excluding them breaks Crashlytics.
   `firebase-config`, `firebase-config-ktx`, `firebase-measurement`, etc. still fail (AC-17).
8. `checkFoss*NoGoogleServices` reads resources from `SingleArtifact.RUNTIME_SYMBOL_LIST` (the variant's R.txt, which
   lists every resource the APK defines; `.` in a name appears as `_`).
9. AC-9's merged-manifest check is a `ManifestSecurityRules` rule (`crashlytics`, `full` applicationId only), so it
   runs in `check{FullDebug,FullRelease}ManifestSecurity`. The `ForbiddenMethodCall`/`ForbiddenImport` detekt config is
   tested in `:tools:detekt-rules`. `ForbiddenMethodCall` needs type resolution, which `:app:android` does not get
   (it only has the plain `detekt` task), so `CrashlyticsApiUsageTest` also asserts that Firebase is used only in
   `CrashlyticsFacade.kt`, whose interface has no `setUserId`/`log`, and that no source calls them.
10. AC-14's classpath assertion is the build check `:core:crash:checkNoNetworkDependencies` (pure function
    `NoNetworkDependencyRules`), part of `:core:crash:check`.
11. Decision 7: the Gradle-plugin path works with AGP 9.5 (`google-services` 4.6.0, `firebase-crashlytics-gradle`
    3.0.8), so the manual-initialization fallback and `firebase.properties` were not needed. `uploadCrashlytics*` tasks
    are also disabled unless `-Ptelvy.crashlytics.uploadMapping=true`.
12. Flavor-aware permissions use the `ManifestSecurityRules.ApplicationIdPermissions` map introduced by the parallel
    `updater` implementation (#21): `ACCESS_NETWORK_STATE` is one entry under `tv.telvy`; no second mechanism.
13. `.gitignore` also lists `GoogleService-Info.plist`, which `checkNoFirebaseConfigCommitted` rejects too.
14. Review round: `checkFossDependencies` fails closed when a listed configuration is missing (only
    `fossDebugAndroidTestRuntimeClasspath` is optional). `fossReleaseUnitTestRuntimeClasspath` was dropped from the list:
    AGP creates host-test configurations only for the tested build type (debug), so it never existed.
    `checkNoFirebaseConfigCommitted` fails closed when `git ls-files` exits non-zero or lists nothing
    (`FirebaseConfigRules.gitProblem`).
15. Review round: `setEnabled(false)` applies the opt-out to Crashlytics (disable, then delete) before persisting it,
    so a crash in between cannot leave cached reports for the next start; `setEnabled(true)` persists first.
16. Review round: `DesktopCrashReporting` keeps the spec's public 3-parameter constructor; the I/O dispatcher is only in
    an `internal` constructor (tests). Rotation and `clear()` also delete the writer's own leftover temp files
    (`.crash-<digits>.tmp`, older than 1 minute, so a write in progress in another instance is not disturbed). This
    widens AC-12's "only `crash-*.log` files are ever deleted" by exactly those temp files.
