# Spec: settings-feature

Task `settings-feature` from [`telvy-plan.md`](../../telvy-plan.md) §7 ("feature/settings, privacy toggles, settings
export with a password and without tokens"). Depends on `features-public` ([spec](features-public.md)). It also
collects the settings UI that merged specs deferred to it: `auth`, `innertube`, `crash-reporting`, `updater`,
`potoken`, `player-api`, `features-public` and `core-modules`.
Status: **accepted** (decisions in §7). The implementation PR must reference the acceptance-criteria IDs (`AC-n`) below in test
names/KDoc and in its description.

## 1. Goal

Replace the Settings placeholder (`composable<SettingsRoute>` in `:app:shared` `TelvyApp`) with a real
`:feature:settings`. It is the single place where the user changes non-secret preferences, manages accounts,
controls every privacy-relevant feature, and backs up settings. It works with a TV remote, touch, mouse and keyboard,
in ru and en.

Sections, in this order:

| Section | Contents | Deferred by |
|---|---|---|
| **Accounts** | Account list with the active marker; switch account; use as guest; sign out (with confirmation); "Add account" and "Sign in again" (both open `SignInRoute`); messages for "secure storage unavailable" and "account limit reached" | auth §2, §6; app-shells §3 (`SignInRoute` entry point). Since `account-switcher` ([spec](account-switcher.md)) the TV/Desktop navigation entry also switches (press = next account, hold = picker) and links here ("Manage accounts"); this section stays the place for sign-out and "Sign in again", and the only switcher on the phone |
| **Playback** | Quality cap, preferred codec, default speed, preferred audio language, subtitle language, software decoding (not on TV), AFR on/off and pause (only where AFR is supported), autoplay next | player-api §2; features-public §2, §3.3, §7 decision 7 |
| **Search** | Search suggestions on/off, record search history on/off, "Clear search history" (with confirmation) | features-public §3.3 |
| **Privacy** | SponsorBlock (with its sub-options "send views" and the 8 per-category actions), Return YouTube Dislike, DeArrow (with its sub-option "thumbnails"), all exactly as fixed by third-party §3.7; BotGuard/PoToken on/off; record watch history on/off (local and account); crash reporting consent (Android `full`) or local crash logs with "Open folder" and "Clear" (Desktop) | plan §3.9; third-party §3.7; potoken §2, §6; library §2, §3.2 (innertube §7 decision 7); crash-reporting §2, §6, §7 decisions 2, 3, 6 |
| **Language** | App language: System, English, Русский | this spec, §7 Q1 |
| **Backup** | Encrypted export, encrypted import, reset all settings to defaults | plan §3.4; core-modules §2; auth §2 |
| **About** | App name, version and distribution; GPL-3.0 notice and source URL; "Check for updates" (opens `UpdateRoute`) and the update auto-check toggle (not in `foss`); open-source licenses | updater §2, §6, §7 decision 14 |

The encrypted export implements plan §3.4 exactly. It never contains tokens or other secrets. The key is derived from
a user password with Argon2id, and the data is sealed with AES-256-GCM. On Android the file is chosen with SAF; on
Desktop with a native file dialog. The format is versioned, and import validates the file and rejects it whole if
any key is unknown or any value is invalid.

All modules use the existing conventions (`telvy.kmp.library` + `telvy.compose`, `explicitApi()`), package
`tv.telvy.feature.settings`. Cross-cutting requirements from features-public §1 apply unchanged: every string and
`contentDescription` comes from `:core:resources` (en + ru, prefix `settings_*`); focus uses only the designsystem
FocusSystem; every screen reads `LocalAdaptiveInfo`; `:feature:settings` main code depends only on `:core:*`,
`:data:*-api` and `:player:api` (`verifyFeatureDependencies`).

## 2. Out of scope

- SponsorBlock, RYD and DeArrow behaviour: HTTP clients, caches, segment lookup, the `SponsorBlockCategories`
  repository and its storage (`third-party`). This task only renders the five third-party §3.7 keys, the category
  actions through `SponsorBlockCategories`, and the §3.7 description and attribution strings (which `third-party`
  adds to `:core:resources`).
- The BotGuard runner itself (`potoken`). This task only adds the shared key (§3.1) and its toggle.
- Honouring `RecordWatchHistory`: `library`'s `DefaultPlaybackHistory` owns it and gates both the local
  `watch_history` rows and the account `WatchSession` (library §3.2, §3.4); player-ui only calls `PlaybackHistory`.
  This task only renders the toggle. Wiring `SoftwareDecoding` into `PlaybackPreferences` — see §6.
- Clearing local watch history from Settings (Library already offers it for the guest, library AC-19); a possible
  follow-up.
- Account history management on YouTube (remove item, clear, pause) — innertube §7 decision 6.
- Brand accounts, per-account settings. All settings are app-wide.
- A first-run crash-consent prompt (crash-reporting §7 decision 3).
- Content region/country and content language separate from the app language (§7 Q2).
- Per-app language from the Android 13 system settings (`LocaleManager`, `localeConfig`) (§7 Q1).
- Exporting or importing anything that is not an exportable `AppSettings` key: accounts, tokens, search history,
  watch history, the database (including SponsorBlock category actions, which are database rows, not settings
  keys), crash logs, the updater's internal state, crash-reporting consent (§3.6, §7 decision 12).
- Cloud sync of settings, QR transfer between devices, automatic backups.
- Overlay timing, seek step and up-next countdown as settings (features-public §7 decision 16 keeps them constant).
- HDR preference (`PlaybackPreferences.preferHdr` stays the engine default, §7 Q8).
- Deep links into settings. Settings opens only from the navigation chrome, as the other top-level destinations do.

## 3. Public interfaces

Signatures are normative for names and semantics. Minor shape changes (extra default parameters, helpers) are
allowed if this spec is updated in the same PR (an "Implementation notes" section, as in other specs).

### 3.1 `:core:settings` (additive)

```kotlin
public object AppSettings {
    // … existing keys unchanged …

    /**
     * library §3.2 (merged spec): honoured only by DefaultPlaybackHistory; false = no local watch_history row and no
     * account WatchSession. Default on (YouTube behaviour). Added by whichever of library PR-L1 and this PR merges first.
     */
    public val RecordWatchHistory: SettingKey.BooleanKey = SettingKey.BooleanKey("record_watch_history", true)

    /** potoken §3.2/§7 decision 10. Same name and default as potoken's PoTokenSettings.BotGuardEnabled. */
    public val BotGuardEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("botguard_enabled", true)

    /** updater §7 decision 9. Same name and default as the merged UpdateSettings.AutoCheck (stored values survive). */
    public val UpdateAutoCheck: SettingKey.BooleanKey = SettingKey.BooleanKey("update_auto_check", true)

    /** "auto" (engine default: off on TV, on elsewhere, player-api §7 decision 3), "on" or "off". */
    public val SoftwareDecoding: SettingKey.StringKey = SettingKey.StringKey("software_decoding", "auto")

    /** "" = system language; otherwise a language tag that has a values-<lang> directory ("en", "ru"). */
    public val UiLanguage: SettingKey.StringKey = SettingKey.StringKey("ui_language", "")

    /** Every key declared above, in declaration order. A JVM test keeps it complete (AC-2). */
    public val all: List<SettingKey<*>>
}

/** Applies several changes in one atomic write. */
public interface SettingsEditor {
    public operator fun <T> set(key: SettingKey<T>, value: T)
    public fun reset(key: SettingKey<*>)
}

public interface Settings {
    // … existing members unchanged …

    /**
     * Runs [block] and commits all its changes at once, or none if it throws. The default implementation applies the
     * changes one by one (for test fakes). DataStoreSettings overrides it with a single DataStore edit.
     */
    public suspend fun edit(block: SettingsEditor.() -> Unit)
}
```

`RecordWatchHistory` is owned by library §3.2 (same name, type and default as above); whichever of library PR-L1
and this implementation PR merges first adds it, the other reuses it.

The third-party keys are owned by third-party §3.7 and are normative here: `SponsorBlockEnabled` (`true`),
`SponsorBlockSendViews` (`sponsorblock_send_views`, new, `false`), `ReturnDislikeEnabled` (default changed to
`false`), `DeArrowEnabled` (default changed to `false`) and `DeArrowThumbnailsEnabled`
(`dearrow_thumbnails_enabled`, new, `false`). Whichever of the two implementation PRs merges first adds the two new
keys and changes the two defaults in `AppSettings` exactly as third-party §3.7 declares them; the other one reuses them.

Owner keys that already exist elsewhere point to the shared definition, so there is one key object per name:

- `:data:updater` `UpdateSettings.AutoCheck = AppSettings.UpdateAutoCheck` (the other `UpdateSettings` keys stay
  internal to the updater and are never shown or exported).
- `potoken` (not yet implemented): `PoTokenSettings.BotGuardEnabled = AppSettings.BotGuardEnabled`. This PR adds a
  one-line note to `potoken.md` §3.2; the potoken implementation then uses it.

### 3.2 `:core:security` (additive)

```kotlin
public object Crypto {
    // … existing members unchanged …

    /**
     * Argon2id (RFC 9106) via BouncyCastle `Argon2BytesGenerator`, version 0x13. [memoryKiB], [iterations],
     * [parallelism] must be within [Argon2Params.ALLOWED]; throws CryptoException otherwise. The caller owns
     * [password] and zeroes it afterwards.
     */
    public fun argon2id(password: CharArray, salt: ByteArray, params: Argon2Params, outputBytes: Int = 32): ByteArray
}

public data class Argon2Params(val memoryKiB: Int, val iterations: Int, val parallelism: Int) {
    public companion object {
        /** Used for every new export: 19 MiB, t = 2, p = 1 (OWASP minimum; fits low-RAM TV devices, §7 Q4). */
        public val DEFAULT: Argon2Params = Argon2Params(memoryKiB = 19_456, iterations = 2, parallelism = 1)
        /** Bounds accepted on import (DoS guard): memory 19 456..65 536 KiB, iterations 2..4, parallelism 1. */
        public fun isAllowed(params: Argon2Params): Boolean
    }
}
```

The password is UTF-8 encoded from the `CharArray` into a byte array that is zeroed after derivation.

### 3.3 `:core:navigation` (additive)

```kotlin
/** One settings section on compact phones (pushed). Invalid values show the section list. */
@Serializable public data class SettingsSectionRoute(val section: String)

/** Open-source licenses (pushed from About). */
@Serializable public data object LicensesRoute
```

`SettingsRoute` stays the top-level destination. On TV, Desktop and expanded phones the sections are panes inside
`SettingsRoute`, not routes (§3.5).

### 3.4 `:feature:settings` — model and view model (`commonMain`)

```kotlin
public enum class SettingsSection { Accounts, Playback, Search, Privacy, Language, Backup, About }

/** Platform and build facts that the feature cannot learn itself. Bound by :app:shared (§6). */
public data class SettingsEnvironment(
    val versionName: String,
    /** Shown in About: "Android (full)", "Android (F-Droid build)", "Desktop". Localized by the feature. */
    val distribution: SettingsDistribution,
    /** false in foss: no "Check for updates" entry and no auto-check toggle (updater §6). */
    val updatesSupported: Boolean,
    /** true only where the player engine has a working FrameRateController (Android TV with multiple refresh rates). */
    val afrSupported: Boolean,
    /** false on TV: Media3 never offers software AV1/VP9 there (player-media3 AC-12), so the row is hidden. */
    val softwareDecodingConfigurable: Boolean,
)

public enum class SettingsDistribution { AndroidFull, AndroidFoss, Desktop }

/** Clears the local search history. :app:shared delegates to :feature:search's SearchHistoryRepository.clear(). */
public fun interface SearchHistoryCleaner { public suspend fun clear() }

/**
 * Desktop local crash logs (crash-reporting §3.1). The common `LocalCrashLogs` has no members, so :app:desktop binds
 * this over `CrashReporting.localLogs` (list/openFolder/clear); Android binds null.
 */
public interface CrashLogActions {
    public suspend fun count(): Int
    public suspend fun openFolder(): Boolean
    public suspend fun clear()
}

/** Applies a UI language change. Android recreates the activity; Desktop asks for a restart (§3.7). */
public interface UiLanguageApplier {
    /** true if the change is visible now, false if it applies on the next start. */
    public suspend fun apply(languageTag: String): Boolean
}

public data class SettingsUiState(
    val selectedSection: SettingsSection,
    val accounts: AccountsUiState,
    val playback: PlaybackUiState,
    val search: SearchUiState,
    val privacy: PrivacyUiState,
    val language: LanguageUiState,
    val backup: BackupUiState,
    val about: AboutUiState,
    /** A pending confirmation dialog; null when none is shown. */
    val confirmation: Confirmation?,
    /** One-shot message (snackbar-like, polite live region), cleared by messageShown(). */
    val message: SettingsMessage?,
)

public data class AccountsUiState(
    val accounts: List<AccountRow>,            // in AuthRepository.accounts order
    val guestActive: Boolean,
    val canAddAccount: Boolean,                // secure storage available and < 10 accounts
    val secureStorageUnavailable: Boolean,
)
public data class AccountRow(val id: String, val displayName: String?, val email: String?, val avatarUrl: String?,
                             val active: Boolean, val reauthRequired: Boolean)

public data class PlaybackUiState(
    val maxHeight: Int, val codec: String, val speed: Float, val audioLanguage: String, val subtitleLanguage: String,
    val softwareDecoding: String?, /* null = row hidden */ val afrEnabled: Boolean?, /* null = hidden */
    val afrPauseMs: Int, val autoplayNext: Boolean,
)
public data class SearchUiState(val suggestionsEnabled: Boolean, val historyEnabled: Boolean)
public data class PrivacyUiState(
    val sponsorBlock: Boolean,
    /** Shown disabled (value kept) while sponsorBlock is false. */
    val sponsorBlockSendViews: Boolean,
    /** Every SegmentCategory (core:model) with its SegmentAction (player:api); shown disabled while sponsorBlock is false. */
    val sponsorBlockCategories: Map<SegmentCategory, SegmentAction>,
    val returnDislike: Boolean, val deArrow: Boolean,
    /** Shown disabled (value kept) while deArrow is false. */
    val deArrowThumbnails: Boolean,
    val botGuard: Boolean,
    val recordWatchHistory: Boolean,
    val crash: CrashUiState,
)
public sealed interface CrashUiState {
    public data object Hidden : CrashUiState                       // None / Unavailable
    public data class RemoteOptIn(val enabled: Boolean) : CrashUiState
    public data class LocalLogs(val enabled: Boolean, val logCount: Int) : CrashUiState
}
public data class LanguageUiState(val selected: String, val restartRequired: Boolean)
public data class BackupUiState(val busy: BackupOperation?, val fileAccessAvailable: Boolean)
public enum class BackupOperation { Exporting, Importing }
public data class AboutUiState(val versionName: String, val distribution: SettingsDistribution,
                               val updatesSupported: Boolean, val autoCheck: Boolean)

public sealed interface Confirmation {
    public data class SignOut(val accountId: String) : Confirmation
    public data object ClearSearchHistory : Confirmation
    public data object ClearCrashLogs : Confirmation
    public data object ResetSettings : Confirmation
    /** Import would overwrite the shown number of settings. */
    public data class ApplyImport(val changedCount: Int) : Confirmation
    public data object ResetSponsorBlockCategories : Confirmation
}

public enum class SettingsMessage {
    Exported, Imported, WrongPasswordOrDamaged, NotASettingsFile, NewerFormat, InvalidContent, FileTooLarge,
    FileError, PasswordTooShort, PasswordsDoNotMatch, NoFilePicker, SearchHistoryCleared, CrashLogsCleared,
    CannotOpenFolder, SettingsReset, AccountError, LanguageAppliesAfterRestart,
}

public class SettingsViewModel(
    settings: Settings,
    auth: AuthRepository,
    sponsorBlockCategories: SponsorBlockCategories,   // :data:thirdparty-api (third-party §3.1)
    crash: CrashReporting,
    crashLogs: CrashLogActions?,
    environment: SettingsEnvironment,
    searchHistory: SearchHistoryCleaner,
    language: UiLanguageApplier,
    backup: SettingsBackup,
    files: BackupFileGateway,
    dispatchers: DispatcherProvider,
) : ViewModel() {
    public val state: StateFlow<SettingsUiState>
    /** Navigation requests (SignInRoute, UpdateRoute, LicensesRoute), collected once by the screen. */
    public val navigation: Flow<Any>

    public fun selectSection(section: SettingsSection)
    public fun <T> set(key: SettingKey<T>, value: T)           // only keys in SettingsRegistry; others are ignored
    public fun addAccount(); public fun reauthenticate(accountId: String)
    public fun switchTo(accountId: String); public fun switchToGuest(); public fun requestSignOut(accountId: String)
    public fun requestClearSearchHistory(); public fun requestClearCrashLogs(); public fun openCrashLogFolder()
    public fun setCrashReporting(enabled: Boolean)
    /** Ignored while SponsorBlockEnabled is false. */
    public fun setSegmentAction(category: SegmentCategory, action: SegmentAction)
    public fun requestResetSponsorBlockCategories()   // confirm() → SponsorBlockCategories.resetToDefaults()
    public fun setUiLanguage(tag: String)
    public fun export(password: CharArray, confirmation: CharArray)
    public fun import(password: CharArray)
    public fun requestResetSettings()
    public fun checkForUpdates(); public fun openLicenses()
    public fun confirm(); public fun dismissConfirmation(); public fun messageShown()
}
```

All writes go through `Settings` on `dispatchers.io`; the UI state is derived only from `Settings.observe`,
`AuthRepository` flows and `CrashReporting.enabled`, so changes made elsewhere (for example by the update screen)
appear immediately.

### 3.5 `:feature:settings` — UI (`commonMain`)

```kotlin
@Composable public fun SettingsScreen(viewModel: SettingsViewModel, onNavigate: (Any) -> Unit, modifier: Modifier = Modifier,
    // account-switcher §3.3 (additive): selects this section once ("Manage accounts", TV/Desktop)
    requestedSection: SettingsSection? = null, onRequestedSectionShown: () -> Unit = {},
    remoteControlSection: (@Composable () -> Unit)? = null)
// canAddAccount uses AuthRepository.MAX_ACCOUNTS (no copy of the limit in :feature:settings).
@Composable public fun SettingsSectionScreen(section: SettingsSection, viewModel: SettingsViewModel, onNavigate: (Any) -> Unit, onBack: () -> Unit)
@Composable public fun LicensesScreen(catalog: LicenseCatalog, onBack: () -> Unit)
```

Building blocks: *Update (screens-restyle S1):* the rows are the shared `:core:ui` components of screens-restyle
§3.2 (`TelvyToggleRow`, `TelvyChoiceRow`, `TelvyRadioRow`, `TelvyActionRow`, `TelvyRowNote`,
`TelvyDisclosureRow`; sub-headings are `SectionHeader`), because `:feature:remote` renders settings rows too. A
choice list opens as a `TelvySheet` of `TelvyRadioRow`s (SidePanel inside the right pane, BottomSheet on compact
phones), confirmations as a `TelvyDialog` with `TelvyDialogActions` (Cancel focused), messages as a
`TelvyNotice(liveRegion = true)`, and the SponsorBlock categories sit under a `TelvyDisclosureRow` that is expanded on
entry. Only `SettingsPasswordField` (masked, no autofill/suggestions, `KeyboardType.Password`) stays in the feature.
Each row is one focus target with a localized label, an optional localized description, and
`Role.Switch`/`Role.Button`/`Role.RadioButton` semantics with its state description.

Layouts (all read `LocalAdaptiveInfo`):

| Device | Layout |
|---|---|
| **TV** | Two panes inside `SettingsRoute`: the section list on the left (`dpadFocusGroup`, remembers the last section), the selected section's rows on the right. Entering Settings focuses the selected section (`initialFocus`). D-pad Right from the list moves into the pane, Left from the pane's first column returns to the list. Back from the pane returns focus to the list (also for a Back that arrives only through `OnBackPressedDispatcher`, Android 16+: a screen Back step while the pane holds focus, screens-restyle §3.1); Back from the list leaves Settings (chrome rule). Moving focus in the list selects the section (no extra OK press). Choice lists and confirmations open inside the pane with `dpadFocusTrap`; Back closes them and restores focus to the row that opened them. TV overscan `contentPadding`. |
| **Phone, compact** | A single list of sections. Tapping one pushes `SettingsSectionRoute(section.name)`. System Back pops. |
| **Phone, expanded / Desktop** | Two panes like TV, with mouse hover/click and keyboard arrows (the FocusSystem gives arrow navigation on Desktop). |

The password fields of Backup never show the typed text, are cleared after every export/import attempt and when the
section is left, and are excluded from `contentDescription` (only the label is read).

### 3.6 `:feature:settings` — registry and encrypted backup (`commonMain`, pure, unit-tested)

```kotlin
/** Allow-list of what the feature edits and exports. Anything else is never exported and is rejected on import. */
public object SettingsRegistry {
    public class Entry<T>(val key: SettingKey<T>, val exportable: Boolean, val validate: (T) -> Boolean)
    public val entries: List<Entry<*>>
    public fun exportable(): List<Entry<*>>
}
```

Registry contents (validators in brackets):

| Exportable | Keys |
|---|---|
| yes | `PreferredMaxHeight` [0, 144, 240, 360, 480, 720, 1080, 1440, 2160, 4320], `PreferredCodec` ["", "auto" or a `VideoCodec` name], `PlaybackSpeed` [0.25..4, step 0.05], `PreferredAudioLanguage`, `SubtitleLanguage` [empty or a BCP-47 tag matching `[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,3}`, max 35 chars], `SoftwareDecoding` [auto/on/off], `AfrEnabled`, `AfrPauseMs` [0..5000, step 500], `AutoplayNext`, `SearchSuggestionsEnabled`, `SearchHistoryEnabled`, `TvGlobalSearchEnabled` ([voice-search](voice-search.md) §3.6), `SponsorBlockEnabled`, `SponsorBlockSendViews`, `ReturnDislikeEnabled`, `DeArrowEnabled`, `DeArrowThumbnailsEnabled`, `BotGuardEnabled`, `RecordWatchHistory`, `UiLanguage` ["", "en", "ru"], `UpdateAutoCheck` |
| no (edited, never exported or imported) | `CrashReportingEnabled`, `LocalCrashLogsEnabled` — consent is given per device (plan §3.9) |
| not in the registry | the updater's internal keys (`update_last_check`, `update_highest_seen_version` — importing it could weaken rollback protection, `update_skipped_version`) and any key a later task adds until it registers it |

```kotlin
public class SettingsBackup(private val crypto: BackupCrypto = DefaultBackupCrypto) {
    /** Snapshot of all exportable keys (defaults included), sealed with [password]. */
    public suspend fun export(values: Map<String, Any>, password: CharArray): ByteArray
    /** Decrypts and validates; never touches Settings. */
    public suspend fun decode(file: ByteArray, password: CharArray): BackupResult
}

public sealed interface BackupResult {
    public data class Ok(val values: Map<SettingKey<*>, Any>) : BackupResult
    public data object NotASettingsFile : BackupResult        // wrong magic/JSON shape, bad Base64, bad lengths
    public data object NewerFormat : BackupResult             // format version > 1 or payload schema > 1
    public data object WrongPasswordOrDamaged : BackupResult  // GCM tag failure (one message for both, no oracle)
    public data object UnsupportedKdf : BackupResult          // algorithm or params outside Argon2Params.isAllowed
    public data class InvalidContent(val reason: String) : BackupResult  // unknown key, wrong type, invalid value, duplicate
    public data object TooLarge : BackupResult
}
```

**File format, version 1** (UTF-8 JSON, extension `.telvy-settings`, MIME `application/octet-stream`):

```json
{
  "format": "telvy-settings",
  "version": 1,
  "kdf": { "name": "argon2id", "m": 19456, "t": 2, "p": 1, "salt": "<Base64, 16 bytes>" },
  "cipher": "aes-256-gcm",
  "data": "<Base64 of Crypto.aesGcmEncrypt output: 0x01 || IV(12) || ciphertext || tag(16)>"
}
```

- Key = `Crypto.argon2id(password, salt, params, 32)`. Fresh random 16-byte salt and fresh IV per export.
- AAD = UTF-8 of `telvy-settings|1|argon2id|<m>|<t>|<p>|<salt Base64>|aes-256-gcm`, so any change to the header makes
  decryption fail.
- Plaintext = UTF-8 JSON `{"schema":1,"settings":{"<key name>": <JSON boolean | integer | number | string>, …}}`.
  No device data, account data, timestamps or app version.
- Parsing is strict on both layers (`ignoreUnknownKeys = false`, no lenient mode, no duplicate keys, exact field set).
- Limits: file ≤ 64 KiB (read is capped, the rest is not read), plaintext ≤ 32 KiB, ≤ 256 settings, string values ≤
  64 chars.
- Import is all-or-nothing: if any key is unknown (not exportable in the registry), has the wrong JSON type or fails
  its validator, nothing is written. A valid file is applied with one `Settings.edit` after the user confirms
  (`Confirmation.ApplyImport`); exportable keys absent from the file keep their current values. Then
  `UiLanguageApplier` runs if `UiLanguage` changed.
- Password policy: at least 8 characters on export (confirmation must match); any non-empty password is accepted on
  import. Password arrays are zeroed after use, also on failure and cancellation.
- KDF and crypto run on `dispatchers.default`, cancellable between steps, with the Backup UI busy (no double start).

### 3.7 Platform code

```kotlin
/** Chooses a file and reads/writes bytes. Results never include paths or URIs in logs. */
public interface BackupFileGateway {
    /** false when no picker exists (Android TV without DocumentsUI); Backup then shows NoFilePicker. */
    public val available: Boolean
    /** Asks for a destination (suggested name "telvy-settings-<yyyy-MM-dd>.telvy-settings") and writes; null if cancelled. */
    public suspend fun save(bytes: ByteArray): FileResult?
    /** Asks for a file and reads at most [maxBytes] + 1 bytes; null if cancelled. */
    public suspend fun open(maxBytes: Int): FileResult?
}
public sealed interface FileResult { public data class Read(val bytes: ByteArray) : FileResult
    public data object Written : FileResult; public data object Failed : FileResult }
```

- **androidMain**: SAF only — `ActivityResultContracts.CreateDocument("application/octet-stream")` and
  `OpenDocument(arrayOf("*/*"))` registered with `rememberLauncherForActivityResult` (`androidx.activity:activity-compose`,
  already in the catalog). Writes with `openOutputStream(uri, "wt")`, reads with `openInputStream`. No storage
  permission, no `FileProvider`, no persisted URI permission. `available` = an activity resolves for both intents.
- **desktopMain**: `java.awt.FileDialog` (native dialog, modes SAVE/LOAD, filter `*.telvy-settings`). Writes to a
  temp file in the same directory, sets owner-only permissions on POSIX, then atomically moves it. Symlinks are not
  followed on read (`NOFOLLOW_LINKS`), and only regular files are read.
- **UI language** (`UiLanguageApplier`, implemented in `:app:shared`/`:app:android`/`:app:desktop`):
  Android — `MainActivity.attachBaseContext` wraps the context with the stored `UiLanguage` (read once,
  synchronously, from a small cached value written by the applier, so no DataStore blocking read in
  `attachBaseContext`); `apply` stores the value and calls `recreate()`. Desktop — `main()` records the original
  system locale, then sets `Locale.setDefault(Locale(language, systemCountry))` from the stored value before the
  first composition; `apply` returns false and the UI shows `LanguageAppliesAfterRestart`.
- **Content locale** (§7 Q2): `youtubeModule` no longer reads `Locale.getDefault()` implicitly (Android context
  wrapping does not change it, and Desktop would lose the country). `:app:shared` passes an explicit
  `ContentLocale(language, country)`: language = the effective app language (`UiLanguage`, or the system language
  when empty), country = the original system country (fallback `US`). Tested with both inputs varied independently
  (AC-22).

### 3.8 Licenses

```kotlin
public data class LicenseEntry(val name: String, val version: String?, val licenseNames: List<String>,
                               val licenseText: String?, val website: String?)
/** Loaded off the main thread from the JSON that the app module generates for its variant. */
public interface LicenseCatalog { public suspend fun entries(): List<LicenseEntry> }
```

- Back from an open license text returns to the list (key handler on the text; on Android 16+, where Back arrives
  only through `OnBackPressedDispatcher`, a screen Back step while a text is open, screens-restyle §3.1).
- Generated at build time per app variant by the AboutLibraries Gradle plugin (`com.mikepenz.aboutlibraries.plugin`,
  plugin only, no runtime UI library), with `offlineMode = true` (no network during the build) and
  `duplicationMode = MERGE`. Output is a JSON asset in `:app:android` (per flavor, so `foss` lists no Firebase) and
  `:app:desktop`. `:app:shared` binds a `LicenseCatalog` that parses it with kotlinx.serialization.
- A checked-in `app/shared/src/commonMain/composeResources/files/licenses-extra.json` adds the entries that are not
  Maven dependencies: Telvy itself (GPL-3.0, source `https://github.com/vlad-dexcom/Telvy`), Material Symbols icon
  paths (Apache-2.0, features-public §7 decision 5), and on Desktop the native libraries from
  `player/mpv/natives.lock.toml` (mpv, FFmpeg and the bundled libraries with their licenses).
- The licenses screen is a focusable list (name, version, license names); OK/click opens the license text as plain
  text (never HTML), scrollable with D-pad. URLs are shown as text, not opened (features-public §7 decision 14).

## 4. Acceptance criteria

"TV", "Phone" and "Desktop" in a UI test mean the matching `AdaptiveInfo`, as in features-public §4. UI tests run in
`desktopTest` with the Compose UI test harness; view-model and backup tests in `commonTest` with fakes,
`TestDispatcherProvider` and `RecordingLogSink` (installed in every test that can log).

**Keys and registry**

- AC-1 `AppSettings.RecordWatchHistory`, `BotGuardEnabled`, `UpdateAutoCheck`, `SoftwareDecoding` and `UiLanguage`
  have the §3.1 names and defaults. `UpdateSettings.AutoCheck` is the same object as `AppSettings.UpdateAutoCheck`,
  and a value stored under `update_auto_check` before this change is read unchanged.
- AC-2 A JVM test reflects over `AppSettings` and fails if a declared key is missing from `AppSettings.all`, and over
  `AppSettings.all` and fails if a key is neither in `SettingsRegistry` nor in an explicit "not editable here" list in
  the test. That list is empty in this task: every `AppSettings` key is in the registry, and the updater's internal
  keys are declared in `:data:updater` `UpdateSettings`, not in `AppSettings`, so they are outside this check (AC-3
  covers them).
- AC-3 `SettingsRegistry` contains exactly the §3.6 table; the updater's internal keys are not in it; every
  validator accepts the key's default and rejects at least one out-of-range value.
- AC-4 `Settings.edit` on `DataStoreSettings` commits all changes in one DataStore `edit`: every `Preferences`
  snapshot emitted by the underlying `DataStore.data` contains either none or all of the changes (checked on the raw
  snapshots, not on two independent `observe` flows), and an exception inside the block leaves the file unchanged.
  The default implementation applies the changes in order.

**Sections and rows**

- AC-5 The section list shows the seven sections in §1 order with localized titles, on every device type.
- AC-6 Every toggle writes its key on activation and reflects a change made through `Settings` by someone else
  (state derived from `observe`).
- AC-7 Choice rows offer exactly the §3.6 values: quality (Auto + the heights), codec (Auto, AV1, VP9, H.264), speed
  (0.25, 0.5, 0.75, 1, 1.25, 1.5, 1.75, 2), languages (Default/Off + a fixed list of ≥ 15 BCP-47 tags shown with
  `displayLanguageName` in the UI language), AFR pause (0–5 s in 0.5 s steps). A stored invalid value (e.g. codec
  "XYZ", speed 9) is shown as the default and is not rewritten until the user picks a value.
- AC-8 The software-decoding row is hidden when `softwareDecodingConfigurable` is false, and the AFR rows are hidden
  when `afrSupported` is false. Hidden keys keep their stored values.
- AC-9 `SettingsViewModel.set` ignores keys that are not in `SettingsRegistry` (nothing is written).

**Accounts**

- AC-10 The account list follows `AuthRepository.accounts` order, marks the active account (or "Guest" when
  `activeAccount` is null), and shows name, email and avatar (avatar through `:core:ui` `TelvyImage`, host
  allow-list). An account without a name shows a localized "Google account".
- AC-11 Selecting a `SignedIn` non-active account calls `switchTo(id)`; "Use as guest" calls `switchToGuest()`. A
  `Failure` result shows `AccountError` and leaves the list unchanged.
- AC-12 A `ReauthRequired` account shows "Sign in again", which emits `SignInRoute`; it cannot be switched to.
- AC-13 "Sign out" shows `Confirmation.SignOut`; only `confirm()` calls `signOut(id)`. Signing out the active account
  leaves the app as guest (auth §7 decision 5); the UI never selects another account by itself.
- AC-14 "Add account" emits `SignInRoute`. It is disabled with a localized reason when `isSecureStorageAvailable()` is
  false or 10 accounts exist.
- AC-15 No account ID, email or name appears in any log line (checked with `RecordingLogSink` at `Verbose` over the
  whole accounts test class).

**Search, privacy, crash**

- AC-16 "Clear search history" asks for confirmation; `confirm()` calls `SearchHistoryCleaner.clear()` once and shows
  `SearchHistoryCleared`. `:app:shared` binds the cleaner to `SearchHistoryRepository.clear()` (tested there with an
  in-memory database: the table is empty afterwards).
- AC-17 The Privacy section shows, in this order: SponsorBlock with its sub-options "Send views"
  (`SponsorBlockSendViews`) and "Segment categories"; Return YouTube Dislike; DeArrow with its sub-option
  "Thumbnails" (`DeArrowThumbnailsEnabled`); BotGuard; "Record watch history". Each third-party row shows its
  third-party §3.7 description string (`thirdparty_sponsorblock_desc`, `thirdparty_sponsorblock_views_desc`,
  `thirdparty_ryd_desc`, `thirdparty_dearrow_desc`, `thirdparty_dearrow_thumbs_desc`), and the section shows
  `thirdparty_attribution_sponsorblock` and `thirdparty_attribution_ryd`. BotGuard's description says that turning it
  off can break playback. The "Record watch history" description (`settings_record_watch_history_desc`) says that
  turning it off stops both the local history on this device and the YouTube account history (library §3.2). With
  empty storage the toggles show the §3.7 defaults: SponsorBlock on, every other
  third-party toggle off.
- AC-52 Parent toggles: while `SponsorBlockEnabled` is false, "Send views" and every category row are shown disabled
  (not focusable on TV, `disabled()` semantics) with their stored values unchanged, and `setSegmentAction` writes
  nothing; the same holds for "Thumbnails" while `DeArrowEnabled` is false. Turning a parent off never writes its
  sub-options; turning it on again shows the previous values.
- AC-53 "Segment categories" lists the 8 `SegmentCategory` values with `sponsorblock_category_*` names and the current
  action from `SponsorBlockCategories.actions` (`sponsorblock_action_*` names). Choosing Skip/Ask/Show/Off calls
  `setAction(category, action)` once (tested with third-party's `FakeSponsorBlockCategories`); a change made through
  the repository elsewhere appears immediately. "Reset categories" shows `Confirmation.ResetSponsorBlockCategories`,
  and only `confirm()` calls `resetToDefaults()`.
- AC-18 Crash row by `CrashReporting.capability`: `None`/`Unavailable` → no row; `RemoteOptIn` → a toggle whose text
  names "a random installation ID, device model and OS version" (crash-reporting §7 decision 6) and calls
  `setEnabled`; `LocalLogs` → a toggle plus "Open folder" (`CrashLogActions.openFolder()`, false → `CannotOpenFolder`)
  and "Clear" (confirmation, then `CrashLogActions.clear()`, then `CrashLogsCleared`) with `count()`. A Desktop test
  in `:app:desktop` checks that the bound `CrashLogActions` delegates to `DesktopCrashReporting.localLogs`.
- AC-19 The crash toggle defaults off on Android `full` and nothing in this feature enables it except an explicit user
  action on that toggle.

**Language**

- AC-20 The Language section offers System, English and Русский (each name in its own language). Selecting one stores
  `UiLanguage` and calls `UiLanguageApplier.apply`; when it returns false, `LanguageAppliesAfterRestart` is shown.
- AC-21 Android (Robolectric): with `UiLanguage = "ru"` and an English system locale, `MainActivity` resolves a
  `:core:resources` string in Russian; with `""` it follows the system locale.
- AC-22 Desktop: with `UiLanguage = "en"` and a system locale `ru-RU`, the extracted startup function sets the
  default locale to `en-RU` before the first composition. On both platforms the `NewPipeConfig` built by
  `youtubeModule` gets language `en` and country `RU` in that case, and the system language and country with
  `UiLanguage = ""`.

**Backup — format and crypto**

- AC-23 An internal `argon2idRaw` (all RFC 9106 inputs: p, secret, associated data) matches the RFC 9106 §5.3
  Argon2id test vector. The public `Crypto.argon2id` matches a fixed known-answer vector with
  `Argon2Params.DEFAULT` produced by an independent implementation (the reference `argon2` CLI; the command is in the
  test KDoc), and rejects params outside `Argon2Params.isAllowed` without deriving.
- AC-24 Export → decode with the same password round-trips every exportable key, including non-default values of each
  type.
- AC-25 The exported plaintext (captured through a test `BackupCrypto`) contains exactly the exportable keys and
  nothing else (no SponsorBlock category actions): no `CrashReportingEnabled`, `LocalCrashLogsEnabled`, updater state, account data or any value from
  `SecureStorage`. A test that seeds a fake `SecureStorage` with a token and an `AuthRepository` with accounts finds
  neither the token, the account IDs nor the emails in the exported bytes or in the plaintext.
- AC-26 Two exports of the same settings with the same password differ (fresh salt and IV); the file header has
  exactly the §3.6 fields and `kdf` equals `Argon2Params.DEFAULT`.
- AC-27 Decoding with a wrong password returns `WrongPasswordOrDamaged`; so does flipping any single byte of `data`,
  and changing any header field (salt, m, t) to another allowed value.
- AC-28 Decoding returns `NotASettingsFile` for: empty input, non-JSON, another `format`, missing or extra fields,
  bad Base64, wrong salt or IV length; `NewerFormat` for `version: 2` and for a payload with `schema: 2`;
  `UnsupportedKdf` for another algorithm, `m` above 65 536 or below 19 456, `t` of 1 or 5, `p` of 2 — and in those
  cases Argon2 is never run (verified with a counting `BackupCrypto`).
- AC-29 Decoding returns `InvalidContent` (and the view model writes nothing) when the valid, correctly encrypted
  payload contains: an unknown key, a non-exportable key (`crash_reporting_enabled`, `update_highest_seen_version`),
  a key with the wrong JSON type, an invalid value for each validator kind, a duplicate key, a string over 64 chars,
  or more than 256 entries.
- AC-30 Files over 64 KiB return `TooLarge` without parsing; the gateway reads at most `maxBytes + 1` bytes.

**Backup — flow**

- AC-31 Export with a password shorter than 8 characters or a mismatched confirmation shows `PasswordTooShort` /
  `PasswordsDoNotMatch` and opens no file picker.
- AC-32 Import of a valid file shows `Confirmation.ApplyImport(n)` with the number of values that differ; `confirm()`
  applies all of them with one `Settings.edit` and shows `Imported`; `dismissConfirmation()` writes nothing.
  Exportable keys absent from the file keep their values.
- AC-33 Every password `CharArray` passed to `export`/`import` is zeroed when the operation ends, on success,
  failure and cancellation; the password fields are empty after each attempt.
- AC-34 While an operation is running, export, import and reset are disabled. Leaving the screen cancels it:
  a cancelled import never starts a `Settings.edit`; a cancelled export that already started writing deletes the
  incomplete file best-effort (Android `DocumentsContract.deleteDocument`, Desktop the temp file), and a failed
  delete is reported as `FileError`, not as success.
- AC-35 With `BackupFileGateway.available = false`, Export/Import are disabled and the section shows `NoFilePicker`.
- AC-36 Android (Robolectric): the gateway launches `ACTION_CREATE_DOCUMENT`/`ACTION_OPEN_DOCUMENT`, writes with mode
  `"wt"` and the merged manifest gains no permission, provider or exported component (existing manifest checks stay
  green).
- AC-37 Desktop: the gateway writes through a temp file and atomic move; on POSIX the file is `rw-------`; a symlink
  or a directory selected for import is refused with `FileError`.
- AC-38 No log line during export or import (at `Verbose`) contains the password, the derived key, the plaintext, a
  file path or a content URI.
- AC-39 "Reset all settings" asks for confirmation and then resets every exportable key to its default with one
  `Settings.edit`, then calls `SponsorBlockCategories.resetToDefaults()`; accounts, crash consent and search history
  are untouched. If `UiLanguage` changed, it then calls
  `UiLanguageApplier.apply("")` (same as import), so the Android startup cache and the next launch follow the system
  language.

**About, updates, licenses**

- AC-40 About shows the version name and a localized distribution, the GPL-3.0 notice and the source URL as text.
- AC-41 With `updatesSupported = true`, "Check for updates" emits `UpdateRoute` and the auto-check toggle edits
  `UpdateAutoCheck`. With `false` (`foss`), neither row exists.
- AC-42 `:app:android` `foss` and `full` and `:app:desktop` each package a generated licenses JSON; a build test
  asserts it is non-empty, the `foss` one has no `com.google.firebase` entry, and the Desktop catalog contains mpv
  and FFmpeg from `licenses-extra.json`. The generation task does not access the network (`offlineMode`).
- AC-43 The licenses screen lists entries sorted by name; opening one shows its text as plain text; Back returns to
  the same entry with focus restored.

**Navigation, layouts, focus**

- AC-44 `TelvyApp` registers `SettingsRoute` (replacing the placeholder), `SettingsSectionRoute` and `LicensesRoute`.
  An invalid `SettingsSectionRoute.section` shows the section list.
- AC-45 TV: entering Settings focuses the last selected section; Down moves through sections and updates the pane;
  Right enters the pane's first row; Left returns to the section; Back from the pane focuses the section; Back from
  the list leaves Settings via the chrome rule. Every row is reachable with D-pad only, and focus never leaves an
  open choice list or confirmation until it is closed.
- AC-46 Phone compact: tapping a section pushes `SettingsSectionRoute`; Back pops to the list with the section
  focused. Phone expanded and Desktop use two panes; arrow keys behave as AC-45 on Desktop.
- AC-47 Pixel checks (features-public style, no golden files): on TV the focused row shows the `focusHighlight`; the
  TV layout respects overscan `contentPadding`.
- AC-48 Every row has a role and a state description (on/off, the selected value); the password fields expose only
  their label.

**Strings and rules**

- AC-49 Every new string exists in `values` and `values-ru` (existing parity test); no hardcoded UI text
  (`HardcodedUiText`).
- AC-50 `verifyFeatureDependencies` passes for `:feature:settings` (no `:data:auth`, `:data:updater`,
  `:feature:search`, `:feature:update`, NewPipe, Media3 or mpv in main code).
- AC-51 `./gradlew prePr` passes; Kover thresholds hold for `:feature:settings`.

## 5. §3 security checklist

| Plan §3 item | Applies | How |
|---|---|---|
| 3.1 Network | No | The feature makes no network requests. Avatars go through `:core:ui` image loading (HTTPS, host allow-list). The licenses generator runs offline (AC-42). |
| 3.2 Tokens | Yes | Reads only `AuthRepository` flows and calls its methods; never touches `SecureStorage` or `AccessTokenProvider`. Export cannot contain tokens: it is built only from the `SettingsRegistry` allow-list of non-secret `SettingKey`s (whose constructor already rejects secret-looking names), verified by AC-25. |
| 3.3 Auth-header isolation | No | No HTTP client. |
| 3.4 Backups | **Core** | Export is password-encrypted (Argon2id, bounded params + AES-256-GCM with header AAD), via SAF on Android and a file dialog on Desktop, versioned, strictly validated, all-or-nothing import, allow-list only, no tokens, consent and updater rollback state excluded (§3.6, AC-23…AC-39). `allowBackup=false` is unchanged. |
| 3.5 Android components | Yes | No new component, permission or provider: SAF via `ActivityResultContracts`; no `FileProvider` (AC-36). `SettingsSectionRoute` has no deep link. |
| 3.6 Updates | Yes | Only the entry point and the auto-check toggle; the updater's rollback state (`update_highest_seen_version`) can never be imported (AC-29). Hidden in `foss` (AC-41). |
| 3.7 Remote JS | No | License texts and descriptions are plain text; no WebView. The BotGuard toggle only gates the potoken runner. |
| 3.8 Logs | Yes | No passwords, keys, plaintext, paths, URIs or account identifiers in logs (AC-15, AC-38). Errors are mapped to `SettingsMessage` without exception messages. |
| 3.9 Privacy | **Core** | Each third-party service (SponsorBlock, RYD, DeArrow) and its sub-options (SponsorBlock views and categories, DeArrow thumbnails) are shown with the third-party §3.7 defaults (only SponsorBlock on; everything that sends the full video ID off) and descriptions of what is sent (AC-17, AC-52, AC-53); BotGuard, watch-history recording (local and account, via library's gate), search suggestions and search history can be switched off; crash reporting stays opt-in with the Installation ID disclosed (AC-17…AC-19). Consent is never imported. |
| 3.10 Supply chain | Yes | One new build-time plugin (AboutLibraries) with dependency-verification entries; no new runtime library (BouncyCastle, kotlinx.serialization, activity-compose are already used). |
| 3.11 R8 / debuggable | Yes | kotlinx.serialization models of the backup format keep their serializers (existing rules); release build is part of `prePr`. |
| 3.12 DIAL / cast | No | — |

## 6. Dependencies

Tasks:

- **Depends on `features-public`** (PR-A and PR-B merged): `:core:ui`, `HardcodedUiText`, `verifyFeatureDependencies`,
  the §3.3 keys, `displayLanguageName`, `SearchHistoryRepository`.
- **Depends on merged** `auth` (`AuthRepository`, `SignInRoute`), `innertube`, `updater`
  (`UpdateRoute`, `UpdateSettings.AutoCheck`, `UpdateService.Disabled` in `foss`), `crash-reporting`
  (`CrashReporting`, `LocalCrashLogs`), `library` (`RecordWatchHistory` semantics), `core-modules` (`Settings`, `Crypto`, BouncyCastle), `designsystem`,
  `app-shells`.
- **`potoken`** (spec merged, implementation not yet): uses `AppSettings.BotGuardEnabled` (§3.1). Whichever merges
  second makes `PoTokenSettings.BotGuardEnabled` point to it.
- **`player-ui`** (features-public PR-C): maps `SoftwareDecoding` (`auto` → `engine.defaults.allowSoftwareDecoding`,
  `on` → true, `off` → false). If PR-C is merged before this implementation PR, this PR adds that mapping and its
  test to `PlayerViewModel`; otherwise PR-C does. `PlayerViewModel` never reads `RecordWatchHistory` (see `library`).
- **`third-party`** (spec #29): provides `:data:thirdparty-api` (`SponsorBlockCategories`) with
  `FakeSponsorBlockCategories` in `:data:thirdparty-testing`, the §3.7 keys and defaults, and the §3.7 strings.
  The settings implementation PR needs `:data:thirdparty-api` on main. If third-party has not landed yet, the
  settings PR lands without the categories rows (and without AC-53), and a follow-up adds them; the five keys are
  added by whichever PR merges first (§3.1). New keys a later task adds must be registered in `SettingsRegistry`
  (AC-2 forces a decision on exportability).
- **`library`** (spec #28 merged): owns and honours `RecordWatchHistory` in `DefaultPlaybackHistory` (local rows and
  account `WatchSession`, library §3.2, §3.4, AC-10); player-ui reaches history only through `PlaybackHistory`
  (library PR-L2). The key is added by whichever of library PR-L1 and this PR merges first; this task only renders
  the toggle and its description.

Modules:

```
feature:settings → core:settings, core:security (Crypto), core:crash, core:navigation, core:ui,
                   core:designsystem, core:resources, core:common, core:model, data:auth-api,
                   data:thirdparty-api, player:api (SegmentAction)
                   (androidMain) androidx.activity:activity-compose
                   (test) core:testing, data:thirdparty-testing, kotlinx-coroutines-test, turbine, compose ui-test
app:shared       → feature:settings (destinations, SettingsEnvironment, SearchHistoryCleaner, LicenseCatalog,
                   UiLanguageApplier binding)
```

Shared-file changes (append-only): `settings.gradle.kts` (`:feature:settings`), `gradle/libs.versions.toml`
(AboutLibraries plugin), `gradle/verification-metadata.xml`, `:core:resources` strings (`settings_*`, `licenses_*`),
`:core:settings` (§3.1), `:core:security` (§3.2), `:core:navigation` (§3.3), `:data:updater` (`UpdateSettings.AutoCheck`
alias), `:app:shared`/`:app:android`/`:app:desktop` (wiring, `attachBaseContext`, Desktop locale at startup, explicit
content locale in `youtubeModule`, `CrashLogActions` binding on Desktop, licenses generation). Spec notes in the same PR: `potoken.md` §3.2 (key alias), `core-modules.md` (`Settings.edit`,
`Crypto.argon2id`), `designsystem.md` §2 (runtime language switch now provided by this task, via restart/recreate).

## 7. Resolved decisions

Decisions 1–6 and 8–11 were accepted by the user as proposed. Decision 7 follows the user's decision in third-party
(#29) §3.7 / §7 decision 1. Decision 12 is new in this revision: an alignment detail
that follows from decision 7, flagged for review in the PR.

1. **Is an in-app language choice in scope?** The plan only fixes ru + en with system locale, and designsystem §2
   left runtime switching out. On Android TV the system language is hard to change and affects everything.
   *Decision*: yes, a minimal one — System / English / Русский in its own section, applied by activity recreate on
   Android and on the next start on Desktop. Per-app language through Android 13 `LocaleManager` is not used: one
   code path for API 28+, testable with Robolectric, and TV launchers rarely expose per-app language UI.
2. **Content language and region for YouTube** (NewPipe `NewPipeConfig`, InnerTube `hl`/`gl`). *Decision*: content
   language follows the effective app language at the next start; region stays the original system country
   (fallback `US`), passed explicitly instead of reading `Locale.getDefault()` (§3.7). A separate region picker is a
   follow-up.
3. **Import: reject the whole file on one bad key, or skip it?** *Decision*: reject the whole file (the task asks
   for rejection, and partial imports are confusing). Forward compatibility comes from the `schema` number: a newer
   app that adds keys bumps `schema` only when old apps could misread them; otherwise new keys go out only after
   every supported version knows them. Files from a newer schema show "made by a newer version of Telvy".
4. **Argon2id parameters.** The updater's offline key uses m = 64 MiB, which is risky on 1 GB Fire TV sticks inside
   the app heap. *Decision*: m = 19 MiB, t = 2, p = 1 (OWASP's minimum for Argon2id) for new exports; accept up to
   64 MiB / t = 4 on import so stronger params can be adopted later without a format change. PBKDF2 is not used.
5. **Android TV devices without a SAF picker** (no DocumentsUI on some boxes, Fire TV). *Decision*: SAF only, as plan
   §3.4 requires; when no picker resolves, Backup explains that the device has no file picker. No fallback to
   app-specific external storage (readable by other apps with storage permission on API 28) and no network transfer.
6. **Export crash-reporting consent?** *Decision*: no — consent must be given on each device (plan §3.9); the
   Desktop local-logs toggle is also excluded for consistency.
7. **Defaults of SponsorBlock/RYD/DeArrow.** *Decision* (user, third-party §3.7): `sponsorblock_enabled = true`;
   `sponsorblock_send_views`, `return_dislike_enabled`, `dearrow_enabled` and `dearrow_thumbnails_enabled` are
   `false`. Views and categories sit under SponsorBlock, thumbnails under DeArrow, as sub-options that are disabled
   (value kept) while the parent is off. Category actions (8 categories, each Skip/Ask/Show/Off, plus reset) come from
   the `SponsorBlockCategories` repository, not from settings keys.
8. **HDR preference.** *Decision*: not a setting in MVP; engines keep `preferHdr` from `defaults`. Easy to add later
   as one more key.
9. **Settings rows in designsystem or the feature?** *Decision*: in the feature (designsystem §2 says so). If
   `third-party` or `library` need the same rows, they move to `:core:ui` then.
10. **Licenses generator.** *Decision*: AboutLibraries Gradle plugin in offline mode (plugin only), because reading
    POM licenses of the resolved variant classpath, including parent POMs, is what it already does. Alternative: a
    custom `build-logic` task — more code to maintain. If the plugin cannot run with AGP 9.5 / configuration cache,
    fall back to the custom task with the same JSON shape and the same ACs.
11. **Where does "Check for updates" live?** *Decision*: in About (with the auto-check toggle), as most TV apps do.
12. **SponsorBlock category actions in export and reset.** They are database rows behind `SponsorBlockCategories`,
    not `AppSettings` keys. *Decision*: not exported in format v1 (the backup stays an allow-list of settings keys;
    adding them later needs a `schema` bump); "Reset all settings" does reset them via `resetToDefaults()` (AC-39).

## 8. Implementation notes

Shape changes and additions made by the implementation PR (allowed by §3; behaviour is fixed by the ACs).

1. **`BackupCrypto` / `DefaultBackupCrypto`** (`:feature:settings`, public): the seam named by the `SettingsBackup`
   constructor — `randomBytes`, `deriveKey` (Argon2id), `seal`/`open` (AES-256-GCM). Tests capture the plaintext
   (AC-25) and count derivations (AC-28) through it.
2. **Strict JSON** is a small internal reader/writer in the feature (objects, strings, numbers, booleans; no arrays or
   null; duplicate keys, trailing data and deep nesting rejected). kotlinx.serialization silently keeps the last of
   duplicate keys, which §3.6 forbids. kotlinx.serialization is used only by `:app:shared` for the license JSON.
3. **Export values**: a stored value that fails its validator is exported as the key default (the same effective value
   the UI shows, AC-7), so every exported file is importable.
4. **Messages**: `BackupResult.UnsupportedKdf` is shown as `NewerFormat` (parameters this version does not accept come
   from a newer writer); an empty import password shows `PasswordTooShort`.
5. **`SettingsViewModel.set`** also ignores the two consent keys (consent changes only through `setCrashReporting`,
   AC-19), a sub-option while its parent is off (AC-52) and invalid values; `set(UiLanguage, …)` goes through
   `setUiLanguage`. The view model runs on `dispatchers.main` when that is not the platform `Main` (tests).
6. **Platform gateways** are public classes: `DesktopBackupFileGateway` and `SafBackupFileGateway(context)`.
   The SAF one registers `CreateDocument`/`OpenDocument` on the screen's `ActivityResultRegistry`
   (`register(registry)`, called by `SettingsScreen` from `LocalActivityResultRegistryOwner`) instead of
   `rememberLauncherForActivityResult` — the same registry, testable with a test registry (AC-36). The app manifest
   declares `<queries>` for the two SAF intents (package visibility on API 30+); no permission, provider or component.
   `FileResult.Read` is a plain class (it holds a `ByteArray`). The SAF gateway resolves `available` once. The Desktop
   gateway adds `.telvy-settings` when missing and then refuses to replace an existing file the user did not pick.
7. **UI language, Android**: `UiLanguageCache` (`:app:shared`, a private `SharedPreferences` copy written by the
   applier) is read in `MainActivity.attachBaseContext`, which wraps the context **and** sets `Locale.getDefault()`
   to the app language in the system country, because Compose resources and `displayLanguageName` read the default
   locale. The content locale therefore uses the device locale from `Resources.getSystem()`. Reselecting the stored
   language re-applies it without a message, so a cache that missed the last change (process death) catches up; the
   Android applier recreates only when the cache differs.
8. **Content locale**: `ContentLocale(language, country)` (`:app:shared`) drives `NewPipeConfig` (tag
   `<language>-<country>`, the existing fallbacks kept) and the InnerTube `hl`/`gl` (library's `InnerTubeConfig`).
   Android binds it in `platformModule()`; Desktop in the app's `desktopAppModule`, resolved lazily after `main()` ran
   `applyStartupLocale`.
9. **Licenses**: the AboutLibraries plugin runs offline, so most license *texts* are absent; the list shows license
   names and the website, and the text view says the text is not included (the §3.8 fallback). Android reads the
   variant's `res/raw/aboutlibraries.json` through `GeneratedLicenses` (bound by `:app:android`); Desktop packages
   `aboutlibraries.json` as a classpath resource. `licenses-extra.json` entries carry a `platforms` list (the mpv
   natives are Desktop-only).
10. **Settings and startup I/O**: visiting Settings resolves `AuthRepository` (secure storage) and the SponsorBlock
    categories (database), like Search and Library; app-shells AC-11's test exempts it, library AC-27's test asserts
    that it creates only the database, and a test checks that it creates no `HttpClient`. AC-16 is tested with the
    SQLite database of the app test module (a temp file).
11. `settingsModule` is public (`:app:android`'s Koin verify includes it). `AccountRow` and `Confirmation.SignOut`
    redact account identifiers in `toString()` (AC-15).
