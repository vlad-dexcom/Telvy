package tv.telvy.feature.settings

import tv.telvy.core.model.SegmentCategory
import tv.telvy.player.api.SegmentAction

/**
 * [RemoteControl] (remote-control §3.11) is listed only when the app passes a `remoteControlSection` slot, [LinkedTvs]
 * (remote-sender §3.11, phones) only with a `linkedTvsSection` slot.
 */
public enum class SettingsSection {
    Accounts,
    Playback,
    Search,
    Privacy,
    LinkedTvs,
    RemoteControl,
    Language,
    Backup,
    About,
}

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
public fun interface SearchHistoryCleaner {
    public suspend fun clear()
}

/**
 * Desktop local crash logs (crash-reporting §3.1). The common `LocalCrashLogs` has no members, so :app:desktop binds
 * this over `CrashReporting.localLogs` (list/openFolder/clear); Android binds null.
 */
public interface CrashLogActions {
    public suspend fun count(): Int

    public suspend fun openFolder(): Boolean

    public suspend fun clear()
}

/**
 * Deletes all remote-control pairing data after [Confirmation.ResetRemotePairing] (remote-control §3.11). :app:shared
 * binds it to `RemoteControl.resetPairing()` on receivers; null elsewhere.
 */
public fun interface RemotePairingResetter {
    public suspend fun reset()
}

/**
 * Forgets every remembered TV after [Confirmation.ForgetAllTvs] (remote-sender §3.11). :app:shared binds it to the
 * phone's `RemoteSender`; null elsewhere.
 */
public fun interface LinkedTvsForgetter {
    public suspend fun forgetAll()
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
    /** In AuthRepository.accounts order. */
    val accounts: List<AccountRow>,
    val guestActive: Boolean,
    /** Secure storage available and fewer than 10 accounts. */
    val canAddAccount: Boolean,
    val secureStorageUnavailable: Boolean,
)

public data class AccountRow(
    val id: String,
    val displayName: String?,
    val email: String?,
    val avatarUrl: String?,
    val active: Boolean,
    val reauthRequired: Boolean,
) {
    // Account identifiers never reach logs through toString() (AC-15).
    override fun toString(): String = "AccountRow(active=$active, reauthRequired=$reauthRequired)"
}

public data class PlaybackUiState(
    val maxHeight: Int,
    val codec: String,
    val speed: Float,
    val audioLanguage: String,
    val subtitleLanguage: String,
    /** null = row hidden. */
    val softwareDecoding: String?,
    /** null = row hidden. */
    val afrEnabled: Boolean?,
    val afrPauseMs: Int,
    val autoplayNext: Boolean,
)

public data class SearchUiState(
    val suggestionsEnabled: Boolean,
    val historyEnabled: Boolean,
    /** voice-search §3.6: Android TV system search rows; null = row hidden (Desktop). */
    val tvGlobalSearchEnabled: Boolean?,
)

public data class PrivacyUiState(
    val sponsorBlock: Boolean,
    /** Shown disabled (value kept) while sponsorBlock is false. */
    val sponsorBlockSendViews: Boolean,
    /** Every SegmentCategory with its SegmentAction; shown disabled while sponsorBlock is false. */
    val sponsorBlockCategories: Map<SegmentCategory, SegmentAction>,
    val returnDislike: Boolean,
    val deArrow: Boolean,
    /** Shown disabled (value kept) while deArrow is false. */
    val deArrowThumbnails: Boolean,
    val botGuard: Boolean,
    val recordWatchHistory: Boolean,
    val crash: CrashUiState,
)

public sealed interface CrashUiState {
    /** None / Unavailable. */
    public data object Hidden : CrashUiState

    public data class RemoteOptIn(val enabled: Boolean) : CrashUiState

    public data class LocalLogs(val enabled: Boolean, val logCount: Int) : CrashUiState
}

public data class LanguageUiState(val selected: String, val restartRequired: Boolean)

public data class BackupUiState(val busy: BackupOperation?, val fileAccessAvailable: Boolean)

public enum class BackupOperation { Exporting, Importing }

public data class AboutUiState(
    val versionName: String,
    val distribution: SettingsDistribution,
    val updatesSupported: Boolean,
    val autoCheck: Boolean,
)

public sealed interface Confirmation {
    public data class SignOut(val accountId: String) : Confirmation {
        override fun toString(): String = "SignOut"
    }

    public data object ClearSearchHistory : Confirmation

    public data object ClearCrashLogs : Confirmation

    public data object ResetSettings : Confirmation

    /** Import would overwrite the shown number of settings. */
    public data class ApplyImport(val changedCount: Int) : Confirmation

    public data object ResetSponsorBlockCategories : Confirmation

    /** remote-control §3.11: "Reset pairing" (P10). */
    public data object ResetRemotePairing : Confirmation

    /** remote-sender §3.11: "Forget all TVs". */
    public data object ForgetAllTvs : Confirmation
}

public enum class SettingsMessage {
    Exported,
    Imported,
    WrongPasswordOrDamaged,
    NotASettingsFile,
    NewerFormat,
    InvalidContent,
    FileTooLarge,
    FileError,
    PasswordTooShort,
    PasswordsDoNotMatch,
    NoFilePicker,
    SearchHistoryCleared,
    CrashLogsCleared,
    CannotOpenFolder,
    SettingsReset,
    AccountError,
    LanguageAppliesAfterRestart,
}

/** Chooses a file and reads/writes bytes. Results never include paths or URIs in logs. */
public interface BackupFileGateway {
    /** false when no picker exists (Android TV without DocumentsUI); Backup then shows NoFilePicker. */
    public val available: Boolean

    /**
     * Asks for a destination (suggested name "telvy-settings-<yyyy-MM-dd>.telvy-settings") and writes; null if
     * cancelled.
     */
    public suspend fun save(bytes: ByteArray): FileResult?

    /** Asks for a file and reads at most [maxBytes] + 1 bytes; null if cancelled. */
    public suspend fun open(maxBytes: Int): FileResult?
}

public sealed interface FileResult {
    public class Read(public val bytes: ByteArray) : FileResult

    public data object Written : FileResult

    public data object Failed : FileResult
}

public data class LicenseEntry(
    val name: String,
    val version: String?,
    val licenseNames: List<String>,
    val licenseText: String?,
    val website: String?,
)

/** Loaded off the main thread from the JSON that the app module generates for its variant. */
public interface LicenseCatalog {
    public suspend fun entries(): List<LicenseEntry>
}
