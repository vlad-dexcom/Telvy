# Spec: app-shells

Task `app-shells` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `core-modules` ([spec](core-modules.md))
and `designsystem` ([spec](designsystem.md)).
Status: **accepted** (decisions in §7). The implementation PR must reference the
acceptance-criteria IDs (`AC-n`) below in test names/KDoc and in its description.

## 1. Goal

Turn the placeholder `:app:android` and `:app:desktop` from #1 into real application shells that every later task
plugs into:

- **`:core:navigation`** (plan §2): type-safe top-level routes and navigation helpers on JetBrains
  navigation-compose (Multiplatform), shared by the shells and `feature/*`.
- **`:app:shared`** (new, see §7 decision 1): the common app UI — `TelvyApp()` (theme via `TelvyRoot`, adaptive top-level
  navigation, `NavHost` with placeholder screens) and the Koin module graph that wires `core-modules`
  implementations. Implementations are bound **only** here and in `app/*` (plan §2 dependency rule).
- **`:app:android`**: one APK for TV and mobile — `TelvyApplication` starts Koin, `MainActivity` hosts `TelvyApp`;
  secured manifest (only the launcher activity exported, no cleartext, no backups, `LAUNCHER` +
  `LEANBACK_LAUNCHER`); flavors `full` (`tv.telvy`) and `foss` (`tv.telvy.foss`) with a per-flavor Koin module as
  the extension point for later full-only features (self-update, Crashlytics).
- **`:app:desktop`**: `main()` starts Koin, opens the Telvy window with `TelvyApp`, closes resources on exit.
- **Build-time guards**: a merged-manifest security check for all four Android variants and a check that the
  `foss` runtime classpath contains no Google/Firebase proprietary artifacts, both part of `./gradlew prePr`.

## 2. Out of scope

- Real screens (home, search, library, settings, video, channel, playlist, player) — `features-public`,
  `library`, `settings-feature`. This task shows localized placeholder screens for the four top-level
  destinations only.
- Detail routes (`VideoRoute`, `ChannelRoute`, `PlaylistRoute`, player) — added by `features-public` together
  with their screens.
- Deep links (`ACTION_VIEW` intent filters, URL parsing, Desktop URL arguments) — see §7 decision 4.
- Players, YouTube data sources, auth, PoToken — their Koin bindings are added by their own tasks.
- Self-update and Crashlytics (`updater`, `crash-reporting`); this task only provides the `full`/`foss`
  flavor module extension point and the `foss` dependency guard.
- Release signing, packaging, notarization, MSI/DMG/DEB details beyond what #1 already configured (`packaging`).
- App icons/banner artwork beyond the #1 placeholders; Android TV home-screen channels / Watch Next (P2).
- Navigation 3 (`navigation3`) — the plan fixes navigation-compose.

## 3. Public interfaces

Signatures are normative for names and semantics; minor shape changes (extra default parameters, helpers) are
allowed if this spec is updated in the same PR. All modules use `explicitApi()`.

### 3.1 `:core:navigation` (package `tv.telvy.core.navigation`, `commonMain`)

Conventions: `telvy.kmp.library` + `telvy.compose` + Kotlin serialization plugin. `api` dependency on
`org.jetbrains.androidx.navigation:navigation-compose`. Depends on no other Telvy module.

```kotlin
/** Marker for routes of top-level destinations. Routes are @Serializable (type-safe navigation). */
@Serializable public sealed interface TopLevelRoute

@Serializable public data object HomeRoute : TopLevelRoute
@Serializable public data object SearchRoute : TopLevelRoute
@Serializable public data object LibraryRoute : TopLevelRoute
@Serializable public data object SettingsRoute : TopLevelRoute

/** Order of declaration = order in the navigation bar/rail/side menu. Home is the start destination. */
public enum class TopLevelDestination(public val route: TopLevelRoute) {
    Home(HomeRoute), Search(SearchRoute), Library(LibraryRoute), Settings(SettingsRoute);

    public companion object {
        public val Start: TopLevelDestination   // Home
    }
}

/**
 * Switches to a top-level destination: pops up to the start destination saving state, launchSingleTop,
 * restoreState. Re-selecting the current destination pops its stack to its root.
 */
public fun NavController.navigateToTopLevel(destination: TopLevelDestination)

/** Top-level destination that [this] destination belongs to (via NavDestination.hierarchy + hasRoute), or null. */
public fun NavDestination?.topLevelDestination(): TopLevelDestination?

/** Observes the current back stack entry and maps it with [topLevelDestination]. */
@Composable public fun NavController.currentTopLevelDestinationAsState(): State<TopLevelDestination?>
```

### 3.2 `:app:shared` (package `tv.telvy.app`)

Conventions: `telvy.kmp.library` + `telvy.compose`. Depends on `:core:navigation`, `:core:designsystem`,
`:core:resources`, `:core:common`, `:core:model`, `:core:network`, `:core:security`, `:core:settings`,
`:core:database`, Koin (`koin-core`, `koin-compose`, `koin-compose-viewmodel`).

```kotlin
// ---- UI (commonMain) ----

/**
 * Root composable of both apps: TelvyRoot(deviceType) { AdaptiveScaffold(navigation = top-level navigation) {
 * NavHost(startDestination = HomeRoute) } }. Resolves dependencies with koinInject()/koinViewModel(), so a
 * Koin application must be started before composition.
 */
@Composable
public fun TelvyApp(
    modifier: Modifier = Modifier,
    deviceType: DeviceType = rememberDeviceType(),
    navController: NavHostController = rememberNavController(),
)
```

Internal (not public API, listed for review): `TopLevelNavigation(layout: NavigationLayout, selected:
TopLevelDestination?, onSelect: (TopLevelDestination) -> Unit, …)` renders one focusable item per destination
(icon + label `nav_home`, `nav_search`, `nav_library`, `nav_settings` from `:core:resources`; since
[navigation-restyle](navigation-restyle.md) §3) as a horizontal bottom bar or a vertical rail/side menu per
`NavigationLayout`; items form a focus group, use `focusHighlight`, and expose the selected state for accessibility
(`Role.Tab`, `selected`). The selected item shows a 3dp `primary` indicator with a gold label and filled icon (no
fill); focus (Remote) is the v2 ring plus a `surfaceActive` fill. A D-pad entry from outside lands on the selected
item, and Right from a vertical layout returns to the NavHost content. On TV the side menu is a collapsed 72dp
drawer that expands to 240dp over the content while it holds focus (navigation-restyle §3.4); since
navigation-restyle §3.8 it is the guideline's modal drawer: a gradient scrim dims the content while it is expanded, and Back,
Right or selecting an item return focus to the content, which collapses it.
On Desktop the selected item takes initial focus once known (on TV since navigation-restyle §3.8 the content
does and the drawer stays collapsed), unless the destination has already focused
its own initial element (e.g. Home's first card, features-public AC-15), so
remote/keyboard input (incl. Desktop `Esc`, which Compose only delivers along the focused path) works without a
pointer. The `NavHost` is hoisted into `movableContentOf`, so a layout switch (e.g. phone rotation across 600dp
moves between `AdaptiveScaffold`'s `Column` and `Row`; `MainActivity` handles `orientation|screenSize` itself)
moves it instead of recreating it and keeps `rememberSaveable` state (AC-3). An internal `TelvyAppContent(…,
destinations)` lets tests use stateful destinations. The vertical layouts have a fixed layout width (side menu 240dp, rail 96dp, TV drawer 72dp). The scaffold applies `safeDrawingPadding()` because
`MainActivity` is edge-to-edge (a no-op on TV/Desktop).
`PlaceholderScreen(destination)` shows `TelvyMessage` with the destination's label; it is deleted by
`features-public` (since features-public PR-B Home and Search are the real screens; Library and Settings still use it).
Since features-public PR-A the chrome (`TopLevelNavigation`) is shown only while the current destination is
top-level (or before the first back-stack entry); other destinations get the whole window with `safeDrawingPadding()`
and `LocalAdaptiveInfo.contentPadding`, except full-window destinations (`isFullWindow()`, the player), which get
neither. The selected item takes initial focus only until the chrome is first hidden, so returning from a detail
route does not steal focus from the destination. On TV/Desktop, if a destination change leaves nothing focused, the
app root takes focus (`FallbackFocus`), so Back/`Esc` and the first D-pad key still work: while the root itself holds
focus a D-pad key enters the content, and the root is focusable only then, so an unconsumed `Back` (Compose's
`moveFocus(Exit)`) never parks focus on it (navigation-restyle §3.7).

#### 3.2a Safe area ownership (amendment, TV spacing PR, 2026-12-02)

The NavHost container (update banner + `NavHost`) **never pads** a destination. The padding the chrome hands it
(`AdaptiveInfo.contentPadding` on TV: 48dp × 27dp; 0 on phone/desktop and for full-window destinations) is provided
to every destination as `LocalSafeContentPadding` (designsystem-v2 §3.5a); each screen applies it exactly once, as
`contentPadding` of its scrolling containers, so lists scroll edge to edge (from the rail edge to the screen edge)
instead of being cut at the safe-area line. While the update banner is shown it keeps its own start/top/end padding
and the destination's top inset becomes the 16dp banner gap (never more than the safe area, so 0 on phone/desktop).
This generalises the Home-only `LocalHomeContentPadding` of continue-watching §3.8. *Before: the container padded
every destination, and Settings, Playlist, Channel, Sign-in, Update and Licenses padded again (96dp × 54dp).*
The `NavHost` also registers `SignInRoute` (`:core:navigation`, a non-top-level `@Serializable data object`, no deep
link per §7 decision 4) → `SignInScreen(koinViewModel<SignInViewModel>(), onSignedIn/onClose = popBackStack())`.
Nothing navigates to it yet; `settings-feature` adds the entry point (account list → "Add account").

**Auth wiring rules** (auth spec §5/§6, plan §3.3): the **unqualified** `HttpClient` stays the plain
`createHttpClient` — third-party services (`sponsorblock`, `ryd`, `dearrow`, `updater`) inject it and can never get
`GoogleAuth`; only consumers that explicitly ask for `GoogleApiHttpClient` (InnerTube) send `Authorization`, and only
to the allow-listed hosts. The Google API client resolves its token provider lazily (`DeferredAccessTokenProvider`),
because the repository depends on the same client for the profile lookup.

```kotlin
// ---- DI (commonMain) ----

/** App identity, provided by the platform/flavor module. */
public enum class Distribution { Full, Foss, Desktop }

public data class AppInfo(
    val versionName: String,
    val distribution: Distribution,
    val isDebug: Boolean,
)

/** Platform-independent definitions (all `single`, lazy, none createdAtStart):
 *  DispatcherProvider → DefaultDispatcherProvider; kotlin.time.Clock → Clock.System (or the core-modules fallback);
 *  NetworkConfig (userAgent "Telvy/<versionName>"); HttpClient → createHttpClient(get()) with onClose { close() };
 *  Settings → DataStoreSettings(createSettingsDataStore(get<SettingsPath>().path, appScope));
 *  TelvyDatabase → createDatabase(get<DatabaseDriverFactory>().create()) with onClose closing the driver
 *    (via an internal driver-owning handle definition, since TelvyDatabase does not expose its driver);
 *  CoroutineScope (named "app") → SupervisorJob + Dispatchers.Default, cancelled onClose. */
public val coreModule: Module

/** Platform bindings: SecureStorage → PlatformSecureStorage, DatabaseDriverFactory, SettingsPath (AppInfo is bound by the app module). */
public expect fun platformModule(): Module

/** Everything the app needs, in override-safe order. [extra] lets an app module add flavor/test modules last. */
public fun appModules(vararg extra: Module): List<Module>   // = listOf(platformModule(), coreModule, authModule) + extra

// ---- Auth wiring (added by the `auth` implementation PR, which merged after this task) ----

/** Qualifier of the plain `createHttpClient` used only for the OAuth endpoints. */
public val OAuthHttpClient: Qualifier                       // named("oauth")
/** Qualifier of `createGoogleApiClient(…)` (core:network client + GoogleAuth) for Google APIs / InnerTube. */
public val GoogleApiHttpClient: Qualifier                   // named("googleApi")

/** single DefaultAuthRepository(storage, get(OAuthHttpClient), InnerTubeAccountProfileSource(get(GoogleApiHttpClient)),
 *  Clock, DispatcherProvider, app scope) bound as AuthRepository and AccessTokenProvider (one instance);
 *  both qualified clients closed onClose; viewModel { SignInViewModel(get(), get()) }. */
public val authModule: Module

/** Location of the non-secret settings DataStore file (core-modules §3.5). */
public data class SettingsPath(val path: okio.Path)

/** Applies process-wide settings before Koin starts: Log.minLevel = Debug if [isDebug] else Warn (core-modules §3.1). */
public fun configureLogging(isDebug: Boolean)
```

Platform actuals of `platformModule()`:

| Binding | `androidMain` | `desktopMain` |
|---|---|---|
| `SecureStorage` | `PlatformSecureStorage(androidContext())` | `PlatformSecureStorage("tv.telvy.desktop")` |
| `DatabaseDriverFactory` | `DatabaseDriverFactory(androidContext())` | `DatabaseDriverFactory(File(appDataDir, "telvy.db"))` |
| `SettingsPath` | `filesDir/datastore/telvy.preferences_pb` | `AppDirectories` data dir `/telvy.preferences_pb` |

`AppInfo` is bound by the app module (Android: per flavor, `versionName` from `PackageManager`, `isDebug` from
`ApplicationInfo.FLAG_DEBUGGABLE`; Desktop: `Distribution.Desktop`, version from the packaged app, `isDebug` false
unless system property `telvy.debug=true`).

### 3.3 `:app:android` (package `tv.telvy`)

```kotlin
/** Declared in the manifest as android:name. Starts Koin once; no Koin logger (EmptyLogger) to avoid leaking
 *  definitions/values into logcat (§3.8). */
public class TelvyApplication : Application() {
    override fun onCreate()   // startTelvy(this, flavorModule)
}
// crash-reporting §3.3: installRedactingUncaughtExceptionHandler(); configureLogging(isDebuggable);
// startKoin { androidContext(context); modules(appModules(*modules)) }; get<CrashReporting>() (starts consent reconciliation).
internal fun startTelvy(context: Context, vararg modules: Module): Koin

public class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?)   // intent = clean launcher intent; enableEdgeToEdge(); setContent { TelvyApp() }
    override fun onNewIntent(intent: Intent)              // super.onNewIntent(clean launcher intent); the new intent is dropped
}

// src/full/kotlin/tv/telvy/FlavorModule.kt and src/foss/kotlin/tv/telvy/FlavorModule.kt
/** Binds AppInfo with Distribution.Full / Distribution.Foss. updater and crash-reporting add their
 *  full-only bindings here; foss gets no-op alternatives where an interface must be satisfied.
 *  crash-reporting: full binds one CrashlyticsCrashReporting as CrashReporting + CrashReporter (in the app scope,
 *  `AppScope`, now public in app:shared); foss binds NoCrashReporting + NoOpCrashReporter. */
internal val flavorModule: Module
// Implementation: both flavor modules include an internal `appInfoModule(distribution)` from src/main that binds an
// internal `BuildInfo(versionName, isDebug)` read from PackageManager/ApplicationInfo and maps it to AppInfo, so the
// flavor host tests (AC-14) can replace BuildInfo without an Android framework.
```

Manifest (`src/main/AndroidManifest.xml`) after this task:

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-feature android:name="android.software.leanback" android:required="false" />
<uses-feature android:name="android.hardware.touchscreen" android:required="false" />

<application
    android:name=".TelvyApplication"
    android:allowBackup="false"
    android:fullBackupContent="false"
    android:dataExtractionRules="@xml/data_extraction_rules"
    android:usesCleartextTraffic="false"
    android:networkSecurityConfig="@xml/network_security_config"
    android:theme="@style/Theme.Telvy"
    android:banner="@drawable/banner" android:icon="@mipmap/ic_launcher" android:roundIcon="@mipmap/ic_launcher_round"
    android:label="@string/app_name" android:supportsRtl="true">
    <!-- Icon, round icon and banner: adaptive Ember Sunset art generated by tools/branding (debug overlay adds a DEBUG ribbon). -->
    <!-- Theme.Telvy = DeviceDefault.NoActionBar with a black window background (no white flash). -->
    <activity android:name=".MainActivity" android:exported="true" android:configChanges="…as in #1…">
        <intent-filter>
            <action android:name="android.intent.action.MAIN" />
            <category android:name="android.intent.category.LAUNCHER" />
            <category android:name="android.intent.category.LEANBACK_LAUNCHER" />
        </intent-filter>
    </activity>
    <!-- §7 decision 3: AndroidX ProfileInstallReceiver (exported by default) is removed. -->
    <receiver android:name="androidx.profileinstaller.ProfileInstallReceiver" tools:node="remove" />
</application>
```

The receiver class is `ProfileInstallReceiver` (the spec originally said `ProfileInstallerReceiver`, which does not
exist, so `tools:node="remove"` would have been a silent no-op); the `removed` rule below asserts its absence in
every merged manifest.

`MainActivity` is exported because Android requires it for `LAUNCHER`/`LEANBACK_LAUNCHER`; it is the single
exception allowed by §3.5. It accepts no extras/data. On Android, setting the `NavHost` graph makes the
`NavController` call `handleDeepLink(activity.intent)` (explicit `android-support-nav:controller:deepLinkIds/Args`
extras and `intent.data` matched against `NavDeepLink`s), so "not read by app code" is not enough. `MainActivity`
therefore replaces its intent with a clean `ACTION_MAIN` + `CATEGORY_LAUNCHER` intent for itself **before**
`setContent`, and `onNewIntent` forwards only such a clean intent (AC-22). Deep links added later (§7 decision 4) must
re-introduce intent handling explicitly, with validation.

### 3.4 `:app:desktop` (package `tv.telvy.desktop`)

```kotlin
/** configureLogging(isDebug); startKoin { modules(appModules(desktopAppModule)) }; application {
 *  Window(title = app_name, state = rememberWindowState(size = 1280×800 dp), onCloseRequest = ::exitApplication)
 *  { window.minimumSize = 640×480; TelvyApp() } }; stopKoin() after application() returns. */
public fun main()
```

Back on Desktop: `Esc` pops the back stack when it is not at the start destination and no focused child consumed
the key (text fields keep `Esc`). `Backspace` is not a back key. Compose text fields do not consume `Esc`, so the
handler (internal `EscapeToBack` in `:app:shared`) also ignores `Esc` while a text field below it has an active text
input session (tracked with `InterceptPlatformTextInput`). Since features-public PR-C the same handler also pops on
an unconsumed `Back` key event on every device (TV remotes), which Compose on Android would otherwise spend on moving
focus out of nested focus groups; `Back` is not blocked by text fields (the IME consumes it while shown).
On Android 16+ with targetSdk ≥ 36 Back is never a key event; it reaches the NavHost's own `OnBackPressedDispatcher`
handler, which pops the same way, after a shown modal and a screen's own Back step (screens-restyle §3.1 "Platform
Back", "Screen Back steps"); a press that is delivered both ways acts once ("One press, one step").

`AppInfo` (`desktopAppModule(crashReporting)`, internal; it also binds the eagerly created `DesktopCrashReporting` as
`CrashReporting`/`CrashReporter`, crash-reporting §3.4): `versionName` = system property `jpackage.app-version` (set by the packaged
launcher) or `dev`. Koin runs with `EmptyLogger` on Desktop too (§7 decision 7).

The packaged app runs on a jlinked runtime that contains only `nativeDistributions.modules` (Compose's defaults are
`java.base`, `java.desktop`, `java.logging`, `jdk.crypto.ec`), while `:app:desktop:run` uses the full JDK. A module
missing from that list therefore fails only in the packaged app (for example `NoClassDefFoundError:
java/sql/DriverManager` from the SQLite driver, first hit by the search history). `:app:desktop` declares every
module `jdeps --print-module-deps` reports for the runtime classpath, and `verifyRuntimeModules` (build-logic
`RuntimeModulesCheckTask`, part of `check`) fails when a dependency needs a module that is not declared (AC-21a).

### 3.5 Build checks (`build-logic`)

```kotlin
/** Pure checker, unit-tested in build-logic (src/test) with fixture manifests. */
object ManifestSecurityRules {
    data class Violation(val rule: String, val message: String)
    fun check(mergedManifestXml: String, applicationId: String, isRelease: Boolean): List<Violation>
    val AllowedPermissions: Map<String, String>   // every flavor: permission → justification
    /** Flavor-only permissions by applicationId (`tv.telvy` = full), in addition to AllowedPermissions (updater and
     *  crash-reporting extend this one map). */
    val ApplicationIdPermissions: Map<String, Map<String, String>>
    fun allowedPermissions(applicationId: String): Set<String>
}
```

- `telvy.android.application` registers `check<Variant>ManifestSecurity` for every variant
  (`androidComponents.onVariants`, input `SingleArtifact.MERGED_MANIFEST`), failing on any violation.
- It also registers `checkFossDependencies`: fails if any `foss` configuration (crash-reporting §3.5:
  `foss{Debug,Release}{Runtime,Compile}Classpath`, `fossDebugUnitTestRuntimeClasspath`,
  `fossDebugAndroidTestRuntimeClasspath` if present, any other missing one fails; originally only
  `fossReleaseRuntimeClasspath`) resolves any module in the
  groups `com.google.firebase`, `com.google.android.gms`, `com.google.android.play`, `com.google.mlkit` — and, added
  by the implementation, `com.google.android.datatransport` (Firebase's transport), `com.crashlytics.sdk.android`,
  `io.fabric.sdk.android` (legacy Crashlytics) — or any of their subgroups (pure function `FossDependencyRules`).
- The variant task also fails if the variant's `applicationId` is not `tv.telvy` (`full`) / `tv.telvy.foss` (`foss`).
- It also registers `checkNetworkSecurityConfig`: fails if a `network_security_config.xml` exists in any source set
  other than `src/main`, or if the main one allows cleartext, trusts anything but `system` anchors, or has
  `debug-overrides`.
- crash-reporting adds `check{FossDebug,FossRelease}NoGoogleServices`, `checkFullDependencies`,
  `checkNoFirebaseConfigCommitted` and the conditional Firebase plugins (crash-reporting §3.5).
- `prePr` depends on all four `check*ManifestSecurity` tasks, `checkFossDependencies`, `checkNetworkSecurityConfig`,
  the crash-reporting checks above and `gradle.includedBuild("build-logic").task(":convention:test")`.

Rules enforced by `ManifestSecurityRules` (each has its own rule id):

| Rule | Requirement |
|---|---|
| `backup` | `allowBackup="false"`, `fullBackupContent="false"`, `dataExtractionRules` set |
| `cleartext` | `usesCleartextTraffic="false"` and `networkSecurityConfig` is exactly `@xml/network_security_config` (the one file `checkNetworkSecurityConfig` verifies; a differently named override is rejected) |
| `applicationId` | merged manifest `package` equals the variant's `applicationId` |
| `launcher` | exactly one activity has `MAIN` + `LAUNCHER` + `LEANBACK_LAUNCHER`, and it is `tv.telvy.MainActivity` |
| `exported` | no `activity`/`activity-alias`/`service`/`receiver` other than the launcher activity is exported: `exported` present with any value other than exactly `"false"` (`true`, `TRUE`, `@bool/…`), or no `exported` attribute and an `intent-filter` (implicitly exported). Providers are covered by `provider` only, so one fixture yields one rule. Since voice-search ([spec](voice-search.md) §3.7): also allowed is `tv.telvy.ExternalSearchActivity` with exactly one `SEARCH` + `DEFAULT` filter (no `<data>`, not `BROWSABLE`) and `Theme.NoDisplay` |
| `provider` | no `provider` is exported (explicitly or implicitly, as above), and none sets `grantUriPermissions` (any value other than exactly `"false"`) without an explicit `exported="false"`. Since voice-search ([spec](voice-search.md) §3.7): the one exception is `tv.telvy.GlobalSearchProvider` with `permission="android.permission.GLOBAL_SEARCH"`, no `readPermission`/`writePermission`, no URI grants and authority `<applicationId>.globalsearch` |
| `removed` | none of `ManifestSecurityRules.RemovedComponents` (`androidx.profileinstaller.ProfileInstallReceiver`) is present |
| `permissions` | `uses-permission`/`uses-permission-sdk-23`/`uses-permission-sdk-m` ⊆ the `ManifestSecurityRules.AllowedPermissions` entries allowed for the variant's applicationId: every flavor { `INTERNET`, `RECORD_AUDIO` (voice search, requested on demand: [voice-search](voice-search.md) §3.7), `${applicationId}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` }; `full` (`tv.telvy`) only, via `ApplicationIdPermissions`: `REQUEST_INSTALL_PACKAGES` (updater: self-update via PackageInstaller). `ACCESS_NETWORK_STATE` was `full`-only (crash-reporting: Firebase datatransport); since remote-control ([spec](remote-control.md) AC-57) every flavor has it together with `ACCESS_WIFI_STATE` and `CHANGE_WIFI_MULTICAST_STATE` (all normal protection level: network-change callback and Wi-Fi multicast lock of DIAL discovery on Android TV). Later tasks extend `AllowedPermissions`, or `ApplicationIdPermissions` for a flavor-only permission (one entry with its justification), in the PR that needs the permission |
| `crashlytics` | `full` (`tv.telvy`) only: `meta-data` `firebase_crashlytics_collection_enabled="false"`, `firebase_analytics_collection_deactivated="true"`, `google_analytics_adid_collection_enabled="false"` (crash-reporting AC-9) |
| `features` | `leanback`, `touchscreen` and `microphone` (voice-search §3.7) `uses-feature` present with `required="false"` |
| `release` | for release variants: `debuggable` and `testOnly` absent or exactly `"false"` |

All boolean checks fail closed: aapt2 accepts `TRUE`/`True`/`@bool/…`, so any value other than the expected literal
counts as the unsafe one. `checkNetworkSecurityConfig` likewise flags a `domain-config` whose
`cleartextTrafficPermitted` is present and not exactly `"false"` (the platform also accepts `1`/`TRUE`).

## 4. Acceptance criteria

Each AC maps to at least one test named/annotated with its ID. AC-22 is the only Robolectric test: it needs a real
`Activity`/`Intent`/`NavController` on Android; Robolectric runs offline with its SDK jar
(`org.robolectric:android-all-instrumented`) resolved by Gradle, so the jar is covered by dependency verification. UI tests use `runComposeUiTest` in
`desktopTest` (designsystem decision 6: no emulator/Robolectric in `prePr`).

**navigation (`:core:navigation`)**
- AC-1 `TopLevelDestination` entries are `Home, Search, Library, Settings` in that order; `Start` is `Home`; each
  route serializes/deserializes (type-safe navigation round-trip via a `NavHost` in a UI test).
- AC-2 (UI) `navigateToTopLevel(Search)` from Home shows Search; Back then returns to Home (not the previous
  top-level destination chain), i.e. at most `Home` + one other top-level entry are on the back stack.
- AC-3 (UI) Switching Search → Library → Search restores Search's saved state (a `rememberSaveable` counter
  in the placeholder survives the switch); `launchSingleTop` prevents duplicate entries when re-selecting.
- AC-4 `topLevelDestination()` maps each top-level destination (and a nested destination inside its graph) to the
  right enum value and returns null for `null`.

**app UI (`:app:shared`)**
- AC-5 (UI) `TelvyApp` with `DeviceType.Tv` renders a side menu, `Phone` at compact width a bottom bar,
  `Desktop` at 1280dp a side menu and at 800dp a rail (designsystem §3.1 table), each with four items labelled
  from `:core:resources` (English test locale).
- AC-6 (UI) Clicking/pressing Enter on a navigation item navigates to that destination and marks only that item
  selected (semantics `selected`).
- AC-7 (UI, TV) *Amended by navigation-restyle §3.8 / AC-16 (launch focus in the content):* after launch with
  `DeviceType.Tv`, the start destination's own initial element has focus without any pointer input and the drawer
  is collapsed (with a destination that focuses nothing, the app root holds focus). `Left` then focuses the selected
  Home item, `Down` moves focus to Search, `Enter` opens Search, and `Up` from the first item keeps focus in the
  menu.
- AC-8 (UI, Desktop) `Esc` on a non-start destination returns to Home; `Esc` at Home does nothing (window stays,
  back stack unchanged); `Esc` while a text field is focused does not navigate.
- AC-9 (UI) A `ViewModel` declared with Koin `viewModelOf` and obtained with `koinViewModel()` inside a
  destination is scoped to its back stack entry: same instance while the destination is shown, `onCleared`
  called after the entry is popped.

**DI**
- AC-10 Koin `verify()` (koin-test) passes for `appModules()` on Desktop and for the Android
  `platformModule()` + `coreModule` + each flavor module (with `Context` as an extra type).
- AC-11 Starting Koin with `appModules()` and composing `TelvyApp` does not create `SecureStorage`,
  `HttpClient` or `TelvyDatabase` (recording test overrides), so startup does no keyring access, file I/O for the
  database, or network I/O. (Since features-public PR-B, Home's eager trending load creates the YouTube client and
  NewPipe source on its first request, on the io dispatcher, never during Koin start or composition; features-public
  §6.2. Since home-personalized PR-H2, Home's first coroutine also resolves the `AuthRepository` (and with it the
  `SecureStorage`) and, for a signed-in user, the `AuthenticatedYouTube`, on the io dispatcher; home-personalized
  §3.6, AC-28.)
- AC-12 `stopKoin()` closes the `HttpClient`, the SQL driver and cancels the app `CoroutineScope`.
- AC-13 `configureLogging(false)` sets `Log.minLevel = Warn`; `configureLogging(true)` sets `Debug`.
- AC-14 Each flavor module binds `AppInfo.distribution` `Full` / `Foss` respectively (Android host unit test per
  flavor: `testFullDebugUnitTest`, `testFossDebugUnitTest`); Desktop binds `Desktop`.

**Android manifest and flavors**
- AC-15 `ManifestSecurityRules` unit tests: the real-world-shaped valid fixture has no violations; one fixture per
  rule in §3.5 produces exactly that rule's violation (e.g. an extra exported receiver, a missing
  `LEANBACK_LAUNCHER`, `allowBackup="true"`, `usesCleartextTraffic="true"`, an exported provider, an extra
  `READ_EXTERNAL_STORAGE` permission, `debuggable="true"` in release).
- AC-16 `check<Variant>ManifestSecurity` passes for `fullDebug`, `fossDebug`, `fullRelease`, `fossRelease` merged
  manifests (incl. components merged from AndroidX libraries) and runs as part of `prePr`.
- AC-17 `applicationId` is `tv.telvy` for `full` and `tv.telvy.foss` for `foss` (asserted by the variant check,
  which also verifies the launcher activity class `tv.telvy.MainActivity`).
- AC-18 `checkFossDependencies` passes and fails when a forbidden group is added (test via a fixture/`GradleRunner`
  or a unit-tested pure function over resolved coordinates).
- AC-19 `network_security_config.xml` exists only in `src/main` (no flavor/build-type overrides), keeps
  `cleartextTrafficPermitted="false"`, trusts only `system` anchors and has no `debug-overrides` (`checkNetworkSecurityConfig`, with
  unit-tested failing fixtures for each condition).

**Desktop**
- AC-20 (UI) The desktop window content (`TelvyApp` under `Distribution.Desktop`) renders Home on start; window
  title is the localized `app_name`.

**build**
- AC-21 `./gradlew prePr` passes: all four Android variants and the Desktop distributable build, release R8
  succeeds with Koin/navigation/serialization (no missing-class warnings promoted to errors), dependency
  verification metadata is updated for every new artifact. The placeholder `Platform`/`appTitle` from #1 is no
  longer used by `app/*` (removed if nothing else uses it).
- AC-21a `:app:desktop:verifyRuntimeModules` (in `check`) fails if `jdeps --print-module-deps` over the desktop
  runtime classpath reports a JDK module absent from `nativeDistributions.modules`; parsing and the comparison are
  unit-tested in build-logic (`RuntimeModulesRulesTest`).

**intents**
- AC-22 (Android host test, Robolectric) `MainActivity` started (or re-delivered via `onNewIntent`) with a hostile
  intent (`ACTION_VIEW` + matching deep-link `data` + `deepLinkIds`/other extras) ends up with a clean launcher intent
  (no data, no extras), and a `NavController` bound to it stays at Home, while a control activity that keeps the
  intent is navigated to the deep-linked destination.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | `usesCleartextTraffic="false"` + `network_security_config` (cleartext off, system trust anchors only, no debug overrides) enforced per variant (AC-15, AC-16, AC-19). The only `HttpClient` binding is `core:network`'s `createHttpClient` (HTTPS-only); no engine/TLS customization in app modules (detekt `ForbiddenSecurityApi` from core-modules). |
| 3.2 Tokens | Yes (wiring) | `SecureStorage` is bound only to `PlatformSecureStorage` (Keystore / OS keyring, refusal fallback); no plaintext alternative is registered (AC-10). Created lazily, so the keyring is not touched at startup (AC-11). |
| 3.3 Auth-header isolation | Yes (wiring, from the `auth` PR) | The unqualified `HttpClient` stays plain (core-modules AC-11); `GoogleAuth` exists only on the `GoogleApiHttpClient`-qualified client and the OAuth client is a separate plain one (`AuthWiringTest`). |
| 3.4 Backups | Yes | `allowBackup="false"`, `fullBackupContent="false"`, `dataExtractionRules` excluding all domains; enforced by the `backup` rule in all variants (AC-15, AC-16). |
| 3.5 Android components | Yes | **Exception: `MainActivity` is `exported="true"`** — Android requires it for the `LAUNCHER`/`LEANBACK_LAUNCHER` intent filter, and §3.5 allows the launcher activity explicitly; it reads no intent extras/data, so no action can be triggered from outside. Every other component is not exported: AndroidX `ProfileInstallReceiver` is removed with `tools:node="remove"`, any other library-merged component must be `exported="false"`; no exported providers; permissions allow-listed (AC-15…AC-17). No deep link filters in this task (§7 decision 4); the incoming intent is replaced before NavHost can act on it (AC-22). |
| 3.6 Updates | No | `updater` task; the `full` flavor module is its extension point. |
| 3.7 Remote JS | No | No WebView/JCEF in the shells. |
| 3.8 Logs | Yes | `Log.minLevel` Warn unless the build is debuggable (AC-13); Koin runs with no logger, so definitions/values are never logged. |
| 3.9 Privacy | Yes | `foss` has no Google/Firebase proprietary artifacts (AC-18); no analytics/crash reporting added here. |
| 3.10 Supply chain | Yes | Koin, navigation-compose, kotlinx-serialization plugin, Robolectric (+ its SDK jar, test-only) pinned in the catalog and recorded in `verification-metadata.xml` (AC-21). |
| 3.11 R8 / debuggable | Yes | Release keeps `isMinifyEnabled`/`isShrinkResources`, `isDebuggable = false`; the `release` rule rejects `debuggable`/`testOnly` in merged release manifests (AC-15, AC-16); release builds in `prePr` (AC-21). |
| 3.12 DIAL / cast | No | Future (P2). |

## 6. Dependencies and impact on other modules

New catalog entries (latest stable compatible with Compose Multiplatform 1.12.x; final versions in the
implementation PR): `org.jetbrains.androidx.navigation:navigation-compose`, Koin BOM 4.x (`koin-core`,
`koin-android`, `koin-compose`, `koin-compose-viewmodel`, `koin-test`), Kotlin serialization Gradle plugin
(`org.jetbrains.kotlin.plugin.serialization`, `version.ref = "kotlin"`) if core-modules has not already added it,
`kotlinx-serialization-core` via navigation. Final versions: navigation-compose 2.10.0, Koin BOM 4.2.2; plus
`kotlin-test-junit` (`version.ref = "kotlin"`) for JVM-only test source sets (`build-logic`, `app/*` host tests).

Module graph (all `implementation` unless noted):

```
core:navigation                     (api navigation-compose)
app:shared  → core:navigation (api), core:designsystem (api), core:resources,
              core:common, core:model, core:network, core:security, core:settings, core:database,
              data:auth, feature:auth   (added by the `auth` PR; app/* is the only place implementations are wired)
app:android → app:shared, koin-android, androidx.activity-compose
app:desktop → app:shared, core:resources (window title), koin-core, compose.desktop.currentOs
```

Shared-file changes:
- `settings.gradle.kts`: `include(":core:navigation")`, `include(":app:shared")`.
- `gradle/libs.versions.toml`: append-only entries above.
- `gradle/verification-metadata.xml`: additive.
- `build-logic`: `AndroidApplicationConventionPlugin` registers the manifest and foss checks; `ManifestSecurityRules`
  + its unit tests (adds `kotlin-test`/JUnit to `build-logic` test dependencies); `build.gradle.kts` `prePr` gains
  the new dependencies listed in §3.5.
- `app/android`: manifest (`android:name`, `INTERNET`, theme, overrides for library components), `res/values/themes.xml`,
  `src/full`, `src/foss` source sets, `TelvyApplication`, new `MainActivity`.
- `app/desktop`: new `Main.kt`.
- `core/common`: remove the #1 `Platform`/`appTitle` placeholder and its test if unused (core-modules kept it
  only for `app/*`).

Consumers / impact:
- `features-public`: adds detail routes and real screens, replaces `PlaceholderScreen` destinations in the
  `NavHost` of `:app:shared`, and binds its ViewModels/repositories in Koin modules passed to `appModules`.
- `updater`, `crash-reporting`: add bindings to the `full` `flavorModule` (and no-ops in `foss`); their artifacts
  must keep `checkFossDependencies` green.
- `auth` (wired): `authModule` in `:app:shared`, included by `appModules`; `SignInRoute` in `:core:navigation`.
- `youtube-newpipe`, `potoken`, `player-*`: provide Koin modules that the app modules include; feature
  modules keep depending only on `*-api`, `player/api`, `core/*` (plan §2).
- The dependency rule (plan §2) is unchanged: `core:navigation` is a leaf core module; `:app:shared` is an
  `app/*` module and is the only common place where implementations are wired.

## 7. Resolved decisions

All proposals below were accepted (decided by the coordinator on behalf of the user); decision 3 was refined.

1. **Where does the common app UI and Koin graph live?** Plan §2 lists only `app/android` and `app/desktop`, which
   are platform application modules and cannot share Kotlin code directly.
   *Decision*: a new KMP module `:app:shared` (commonMain + androidMain + desktopMain). It is an `app/*` module, so
   wiring implementations there respects the dependency rule; `app/android` and `app/desktop` stay thin entry
   points.
2. **Placeholder screens or nothing?** *Decision*: four localized placeholder top-level screens (`TelvyMessage`
   with the destination label) so navigation, focus and back behaviour are testable now (AC-2…AC-8);
   `features-public` replaces them.
3. **Library components exported by default** (e.g. AndroidX `ProfileInstallReceiver`, exported with the
   `DUMP` permission). §3.5 allows only the launcher activity and deep links.
   *Decision*: strict reading. `ProfileInstallReceiver` is **removed** from the merged manifest with
   `<receiver android:name="androidx.profileinstaller.ProfileInstallReceiver" tools:node="remove" />` in
   `src/main/AndroidManifest.xml` (baseline profiles are still installed at app startup by the profileinstaller
   initializer; only the adb/benchmark broadcast triggers are lost). Removal is preferred over flipping
   `exported`; any other library component exported by default is removed the same way, or set to
   `exported="false"` only if the app needs it internally. The `exported` rule makes any new one fail `prePr`, so
   future libraries are reviewed explicitly.
4. **Deep links in this task?** *Decision*: no. No `ACTION_VIEW` filters and no URL parsing now; they come with
   the destinations in `features-public` (or later), with strict `VideoId`/`ChannelId`/`PlaylistId` validation
   and no account/state-changing actions from intents (§3.5). `MainActivity` ignores intent data until then.
5. **Back on TV at the start destination.** *Decision*: system default (finish the activity). No
   "press Back again to exit" and no focus-to-menu-on-Back behaviour in this task; revisit in `features-public`
   if the device matrix shows a need. *Amended by navigation-restyle §3.8 (decision 17):* with the TV drawer
   expanded, Back first closes it and focuses the content; the next Back finishes the activity.
6. **Debug mode on Desktop** (no build types). *Decision*: release-level logging (`Warn`) always, unless
   `-Dtelvy.debug=true` is passed; the packaged app never sets it.
7. **Koin logging.** *Decision*: no Koin logger in any build (`EmptyLogger`); Koin's own logs could print
   definitions and values, which would bypass `Redactor`. Resolution errors still surface as exceptions.
8. **Window defaults on Desktop.** *Decision*: 1280×800 dp initial size, 640×480 minimum, no persisted window
   position/size in this task (can be added later via `:core:settings`).
