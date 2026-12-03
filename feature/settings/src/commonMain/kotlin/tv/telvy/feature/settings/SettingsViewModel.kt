package tv.telvy.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.crash.CrashReporting
import tv.telvy.core.crash.CrashReportingCapability
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.navigation.LicensesRoute
import tv.telvy.core.navigation.SignInRoute
import tv.telvy.core.navigation.UpdateRoute
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.thirdparty.api.SponsorBlockCategories
import tv.telvy.player.api.SegmentAction

/**
 * Settings (§3.4). The UI state is derived only from [Settings.observe], the [AuthRepository] flows,
 * [CrashReporting.enabled] and [SponsorBlockCategories.actions]; every write goes through [Settings] on
 * `dispatchers.io`, backup crypto runs on `dispatchers.default`.
 */
@Suppress("TooManyFunctions", "LongParameterList") // The §3.4 API.
public class SettingsViewModel(
    private val settings: Settings,
    private val auth: AuthRepository,
    private val sponsorBlockCategories: SponsorBlockCategories,
    private val crash: CrashReporting,
    private val crashLogs: CrashLogActions?,
    private val environment: SettingsEnvironment,
    private val searchHistory: SearchHistoryCleaner,
    private val language: UiLanguageApplier,
    private val backup: SettingsBackup,
    internal val files: BackupFileGateway,
    private val dispatchers: DispatcherProvider,
    private val remotePairing: RemotePairingResetter? = null,
    private val linkedTvs: LinkedTvsForgetter? = null,
) : ViewModel() {
    /**
     * viewModelScope, on [DispatcherProvider.main] when that is not the platform Main (tests control propagation);
     * viewModelScope itself already uses Main.immediate where it exists.
     */
    private val scope: CoroutineScope = if (dispatchers.main === Dispatchers.Main) {
        viewModelScope
    } else {
        CoroutineScope(viewModelScope.coroutineContext + dispatchers.main)
    }
    private val local = MutableStateFlow(Local())
    private val navigationChannel = Channel<Any>(Channel.BUFFERED)

    /** Effective (validated, AC-7) values of every registry key, by name. */
    private val values: StateFlow<Map<String, Any>> = combine(
        SettingsRegistry.entries.map { entry ->
            settings.observe(entry.key).map { entry.key.name to (entry.effective(it) as Any) }
        },
    ) { pairs -> pairs.toMap() }
        .stateIn(scope, SharingStarted.Eagerly, defaults())

    private val crashEnabled: Flow<Boolean> =
        if (crash.capability.hasToggle()) crash.enabled.catch { emit(false) } else flowOf(false)

    public val state: StateFlow<SettingsUiState> = combine(
        values,
        local,
        combine(auth.accounts, auth.activeAccount) { accounts, active -> accounts to active?.id },
        crashEnabled,
        sponsorBlockCategories.actions,
    ) { values, local, (accounts, activeId), crashOn, categories ->
        uiState(values, local, accounts, activeId, crashOn, categories)
    }.stateIn(
        scope,
        SharingStarted.Eagerly,
        uiState(
            defaults(),
            Local(),
            auth.accounts.value,
            auth.activeAccount.value?.id,
            false,
            sponsorBlockCategories.actions.value,
        ),
    )

    /** Navigation requests (SignInRoute, UpdateRoute, LicensesRoute), collected once by the screen. */
    public val navigation: Flow<Any> = navigationChannel.receiveAsFlow()

    private var backupJob: Job? = null
    private var pendingImport: Map<SettingKey<*>, Any>? = null

    init {
        scope.launch(dispatchers.io) {
            val available = auth.isSecureStorageAvailable()
            local.update { it.copy(secureStorageAvailable = available) }
        }
        refreshCrashLogCount()
    }

    public fun selectSection(section: SettingsSection) {
        local.update { it.copy(selectedSection = section) }
    }

    /** Only keys in [SettingsRegistry]; others and invalid values are ignored. Consent: [setCrashReporting]. */
    @Suppress("ReturnCount")
    public fun <T> set(key: SettingKey<T>, value: T) {
        val entry = SettingsRegistry.entryOf(key) ?: return
        if (key === AppSettings.CrashReportingEnabled || key === AppSettings.LocalCrashLogsEnabled) return
        if (key === AppSettings.UiLanguage) {
            setUiLanguage(value as String)
            return
        }
        if (!entry.accepts(value as Any)) return
        val parent = ParentOf[key]
        scope.launch(dispatchers.io) {
            if (parent != null && !settings.get(parent)) return@launch
            settings.set(key, value)
        }
    }

    public fun addAccount() {
        if (state.value.accounts.canAddAccount) navigationChannel.trySend(SignInRoute)
    }

    public fun reauthenticate(accountId: String) {
        if (state.value.accounts.accounts.any { it.id == accountId && it.reauthRequired }) {
            navigationChannel.trySend(SignInRoute)
        }
    }

    public fun switchTo(accountId: String) {
        val row = state.value.accounts.accounts.firstOrNull { it.id == accountId } ?: return
        if (row.reauthRequired || row.active) return
        scope.launch(dispatchers.io) {
            if (auth.switchTo(accountId) is AppResult.Failure) {
                Log.w(Tag) { "switch account failed" }
                showMessage(SettingsMessage.AccountError)
            }
        }
    }

    public fun switchToGuest() {
        scope.launch(dispatchers.io) { auth.switchToGuest() }
    }

    public fun requestSignOut(accountId: String) {
        if (state.value.accounts.accounts.any { it.id == accountId }) confirmWith(Confirmation.SignOut(accountId))
    }

    public fun requestClearSearchHistory() {
        confirmWith(Confirmation.ClearSearchHistory)
    }

    public fun requestClearCrashLogs() {
        if (crashLogs != null) confirmWith(Confirmation.ClearCrashLogs)
    }

    public fun openCrashLogFolder() {
        val logs = crashLogs ?: return
        scope.launch(dispatchers.io) {
            if (!logs.openFolder()) showMessage(SettingsMessage.CannotOpenFolder)
            refreshCrashLogCount()
        }
    }

    /** The only path that changes crash consent (AC-19): an explicit action on the crash toggle. */
    public fun setCrashReporting(enabled: Boolean) {
        if (!crash.capability.hasToggle()) return
        scope.launch(dispatchers.io) { crash.setEnabled(enabled) }
    }

    /** Ignored while SponsorBlockEnabled is false. */
    public fun setSegmentAction(category: SegmentCategory, action: SegmentAction) {
        scope.launch(dispatchers.io) {
            if (settings.get(AppSettings.SponsorBlockEnabled)) sponsorBlockCategories.setAction(category, action)
        }
    }

    /** confirm() → SponsorBlockCategories.resetToDefaults(). */
    public fun requestResetSponsorBlockCategories() {
        confirmWith(Confirmation.ResetSponsorBlockCategories)
    }

    public fun setUiLanguage(tag: String) {
        if (tag !in SettingsRegistry.UiLanguages) return
        scope.launch(dispatchers.io) {
            if (settings.get(AppSettings.UiLanguage) == tag) {
                // Already stored: re-apply quietly, so a platform copy (the Android startup cache) that missed the
                // last change catches up; the applier does nothing when it is current.
                language.apply(tag)
                return@launch
            }
            settings.set(AppSettings.UiLanguage, tag)
            applyLanguage(tag)
        }
    }

    /** Zeroes both arrays when the attempt ends (AC-33). */
    public fun export(password: CharArray, confirmation: CharArray) {
        val problem = when {
            !files.available -> SettingsMessage.NoFilePicker
            password.size < MIN_PASSWORD_CHARS -> SettingsMessage.PasswordTooShort
            !password.contentEquals(confirmation) -> SettingsMessage.PasswordsDoNotMatch
            else -> null
        }
        confirmation.fill(ZeroChar)
        if (backupBlocked() || problem != null) {
            password.fill(ZeroChar)
            if (!backupBlocked()) problem?.let(::showMessage)
            return
        }
        startBackup(BackupOperation.Exporting, password) {
            val snapshot = withContext(dispatchers.io) {
                SettingsRegistry.exportable().associate { it.key.name to (settings.get(it.key) as Any) }
            }
            val bytes = withContext(dispatchers.default) { backup.export(snapshot, password) }
            password.fill(ZeroChar)
            when (files.save(bytes)) {
                null -> Unit
                FileResult.Written -> showMessage(SettingsMessage.Exported)
                else -> {
                    Log.w(Tag) { "export failed: file" }
                    showMessage(SettingsMessage.FileError)
                }
            }
        }
    }

    /** Zeroes [password] when the attempt ends (AC-33). Any non-empty password is accepted. */
    public fun import(password: CharArray) {
        val problem = when {
            !files.available -> SettingsMessage.NoFilePicker
            password.isEmpty() -> SettingsMessage.PasswordTooShort
            else -> null
        }
        if (backupBlocked() || problem != null) {
            password.fill(ZeroChar)
            if (!backupBlocked()) problem?.let(::showMessage)
            return
        }
        startBackup(BackupOperation.Importing, password) {
            val file = files.open(SettingsBackup.MAX_FILE_BYTES) ?: return@startBackup
            val bytes = (file as? FileResult.Read)?.bytes
            if (bytes == null) {
                Log.w(Tag) { "import failed: file" }
                showMessage(SettingsMessage.FileError)
                return@startBackup
            }
            val result = withContext(dispatchers.default) { backup.decode(bytes, password) }
            password.fill(ZeroChar)
            if (result !is BackupResult.Ok) {
                Log.w(Tag) { "import rejected: ${result::class.simpleName}" }
                showMessage(result.message())
                return@startBackup
            }
            val current = values.value
            val changed = result.values.count { (key, value) -> current[key.name] != value }
            pendingImport = result.values
            local.update { it.copy(confirmation = Confirmation.ApplyImport(changed)) }
        }
    }

    public fun requestResetSettings() {
        if (!backupBlocked()) confirmWith(Confirmation.ResetSettings)
    }

    /** A running export/import or an open confirmation blocks export, import and reset (AC-34). */
    private fun backupBlocked(): Boolean = backupJob?.isActive == true || local.value.confirmation != null

    /** remote-control §3.11: asks [Confirmation.ResetRemotePairing]; a no-op where remote control is not wired. */
    public fun requestResetRemotePairing() {
        if (remotePairing != null) confirmWith(Confirmation.ResetRemotePairing)
    }

    /** remote-sender §3.11: asks [Confirmation.ForgetAllTvs]; a no-op where the sender is not wired. */
    public fun requestForgetAllTvs() {
        if (linkedTvs != null) confirmWith(Confirmation.ForgetAllTvs)
    }

    public fun checkForUpdates() {
        if (environment.updatesSupported) navigationChannel.trySend(UpdateRoute)
    }

    public fun openLicenses() {
        navigationChannel.trySend(LicensesRoute)
    }

    public fun confirm() {
        val confirmation = local.value.confirmation ?: return
        local.update { it.copy(confirmation = null) }
        when (confirmation) {
            is Confirmation.SignOut -> launchIo {
                if (auth.signOut(confirmation.accountId) is AppResult.Failure) {
                    Log.w(Tag) { "sign-out failed" }
                    showMessage(SettingsMessage.AccountError)
                }
            }
            Confirmation.ClearSearchHistory -> launchIo {
                searchHistory.clear()
                showMessage(SettingsMessage.SearchHistoryCleared)
            }
            Confirmation.ClearCrashLogs -> launchIo {
                crashLogs?.clear()
                refreshCrashLogCount()
                showMessage(SettingsMessage.CrashLogsCleared)
            }
            Confirmation.ResetSponsorBlockCategories -> launchIo { sponsorBlockCategories.resetToDefaults() }
            Confirmation.ResetSettings -> launchIo { resetSettings() }
            Confirmation.ResetRemotePairing -> launchIo { remotePairing?.reset() }
            Confirmation.ForgetAllTvs -> launchIo { linkedTvs?.forgetAll() }
            is Confirmation.ApplyImport -> applyImport()
        }
    }

    public fun dismissConfirmation() {
        pendingImport = null
        local.update { it.copy(confirmation = null) }
    }

    public fun messageShown() {
        local.update { it.copy(message = null) }
    }

    /** Leaving the screen (or section) cancels a running export/import and drops a pending import (AC-34). */
    internal fun cancelBackup() {
        backupJob?.cancel()
        backupJob = null
        if (pendingImport != null) dismissConfirmation()
    }

    private fun applyImport() {
        val imported = pendingImport ?: return
        pendingImport = null
        launchIo {
            val languageBefore = settings.get(AppSettings.UiLanguage)
            settings.edit { imported.forEach { (key, value) -> setUnchecked(key, value) } }
            showMessage(SettingsMessage.Imported)
            val languageAfter = imported[AppSettings.UiLanguage] as String?
            if (languageAfter != null && languageAfter != languageBefore) applyLanguage(languageAfter)
        }
    }

    private suspend fun resetSettings() {
        val languageBefore = settings.get(AppSettings.UiLanguage)
        settings.edit {
            SettingsRegistry.exportable().forEach { reset(it.key) }
            // remote-control §3.11: "Reset all settings" turns remote control off and keeps the pairing data.
            set(AppSettings.RemoteControlEnabled, false)
        }
        sponsorBlockCategories.resetToDefaults()
        showMessage(SettingsMessage.SettingsReset)
        if (languageBefore != AppSettings.UiLanguage.default) applyLanguage(AppSettings.UiLanguage.default)
    }

    private suspend fun applyLanguage(tag: String) {
        if (!language.apply(tag)) {
            local.update { it.copy(restartRequired = true, message = SettingsMessage.LanguageAppliesAfterRestart) }
        }
    }

    private fun startBackup(operation: BackupOperation, password: CharArray, block: suspend () -> Unit) {
        local.update { it.copy(busy = operation) }
        backupJob = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (
                @Suppress("TooGenericExceptionCaught") e: Exception,
            ) {
                // Never the exception message: it may contain a path or URI (§3.8).
                Log.w(Tag) { "${operation.name} failed: ${e::class.simpleName}" }
                showMessage(SettingsMessage.FileError)
            } finally {
                password.fill(ZeroChar)
                local.update { it.copy(busy = null) }
            }
        }
    }

    private fun refreshCrashLogCount() {
        val logs = crashLogs ?: return
        if (crash.capability != CrashReportingCapability.LocalLogs) return
        launchIo {
            val count = runCatching { logs.count() }.getOrDefault(0)
            local.update { it.copy(crashLogCount = count) }
        }
    }

    private fun confirmWith(confirmation: Confirmation) {
        local.update { it.copy(confirmation = confirmation) }
    }

    private fun showMessage(message: SettingsMessage) {
        local.update { it.copy(message = message) }
    }

    private fun launchIo(block: suspend () -> Unit) {
        scope.launch(dispatchers.io) { block() }
    }

    @Suppress("LongParameterList")
    private fun uiState(
        values: Map<String, Any>,
        local: Local,
        accounts: List<AuthAccount>,
        activeId: String?,
        crashOn: Boolean,
        categories: Map<SegmentCategory, SegmentAction>,
    ): SettingsUiState {
        fun bool(key: SettingKey<Boolean>) = values[key.name] as Boolean
        fun int(key: SettingKey<Int>) = values[key.name] as Int
        fun string(key: SettingKey<String>) = values[key.name] as String
        val rows = accounts.map { it.toRow(activeId) }
        return SettingsUiState(
            selectedSection = local.selectedSection,
            accounts = AccountsUiState(
                accounts = rows,
                guestActive = activeId == null,
                canAddAccount = local.secureStorageAvailable && accounts.size < AuthRepository.MAX_ACCOUNTS,
                secureStorageUnavailable = !local.secureStorageAvailable,
            ),
            playback = PlaybackUiState(
                maxHeight = int(AppSettings.PreferredMaxHeight),
                codec = string(AppSettings.PreferredCodec).let { if (it == "auto") "" else it },
                speed = values[AppSettings.PlaybackSpeed.name] as Float,
                audioLanguage = string(AppSettings.PreferredAudioLanguage),
                subtitleLanguage = string(AppSettings.SubtitleLanguage),
                softwareDecoding = string(AppSettings.SoftwareDecoding)
                    .takeIf { environment.softwareDecodingConfigurable },
                afrEnabled = bool(AppSettings.AfrEnabled).takeIf { environment.afrSupported },
                afrPauseMs = int(AppSettings.AfrPauseMs),
                autoplayNext = bool(AppSettings.AutoplayNext),
            ),
            search = SearchUiState(
                suggestionsEnabled = bool(AppSettings.SearchSuggestionsEnabled),
                historyEnabled = bool(AppSettings.SearchHistoryEnabled),
                tvGlobalSearchEnabled = bool(AppSettings.TvGlobalSearchEnabled)
                    .takeIf { environment.distribution != SettingsDistribution.Desktop },
            ),
            privacy = PrivacyUiState(
                sponsorBlock = bool(AppSettings.SponsorBlockEnabled),
                sponsorBlockSendViews = bool(AppSettings.SponsorBlockSendViews),
                sponsorBlockCategories = SponsorBlockCategories.Defaults + categories,
                returnDislike = bool(AppSettings.ReturnDislikeEnabled),
                deArrow = bool(AppSettings.DeArrowEnabled),
                deArrowThumbnails = bool(AppSettings.DeArrowThumbnailsEnabled),
                botGuard = bool(AppSettings.BotGuardEnabled),
                recordWatchHistory = bool(AppSettings.RecordWatchHistory),
                crash = when (crash.capability) {
                    CrashReportingCapability.RemoteOptIn -> CrashUiState.RemoteOptIn(crashOn)
                    CrashReportingCapability.LocalLogs -> CrashUiState.LocalLogs(crashOn, local.crashLogCount)
                    CrashReportingCapability.None, CrashReportingCapability.Unavailable -> CrashUiState.Hidden
                },
            ),
            language = LanguageUiState(string(AppSettings.UiLanguage), local.restartRequired),
            backup = BackupUiState(busy = local.busy, fileAccessAvailable = files.available),
            about = AboutUiState(
                versionName = environment.versionName,
                distribution = environment.distribution,
                updatesSupported = environment.updatesSupported,
                autoCheck = bool(AppSettings.UpdateAutoCheck),
            ),
            confirmation = local.confirmation,
            message = local.message,
        )
    }

    private data class Local(
        val selectedSection: SettingsSection = SettingsSection.Accounts,
        val confirmation: Confirmation? = null,
        val message: SettingsMessage? = null,
        val busy: BackupOperation? = null,
        val restartRequired: Boolean = false,
        val crashLogCount: Int = 0,
        val secureStorageAvailable: Boolean = true,
    )

    private companion object {
        const val Tag = "Settings"
        const val MIN_PASSWORD_CHARS = 8
        const val ZeroChar = '\u0000'

        /** Sub-options that are read-only while their parent toggle is off (AC-52). */
        val ParentOf: Map<SettingKey<*>, SettingKey<Boolean>> = mapOf(
            AppSettings.SponsorBlockSendViews to AppSettings.SponsorBlockEnabled,
            AppSettings.DeArrowThumbnailsEnabled to AppSettings.DeArrowEnabled,
        )

        fun defaults(): Map<String, Any> = SettingsRegistry.entries.associate { it.key.name to (it.key.default as Any) }

        fun CrashReportingCapability.hasToggle(): Boolean =
            this == CrashReportingCapability.RemoteOptIn || this == CrashReportingCapability.LocalLogs

        fun AuthAccount.toRow(activeId: String?): AccountRow = AccountRow(
            id = account.id,
            displayName = account.displayName.takeIf { it.isNotBlank() },
            email = account.email,
            avatarUrl = account.avatar.maxByOrNull { it.width * it.height }?.url,
            active = account.id == activeId,
            reauthRequired = status == AccountStatus.ReauthRequired,
        )

        fun BackupResult.message(): SettingsMessage = when (this) {
            is BackupResult.Ok -> SettingsMessage.Imported
            BackupResult.NotASettingsFile -> SettingsMessage.NotASettingsFile
            // A KDF this version does not accept can only come from a newer (or foreign) writer.
            BackupResult.NewerFormat, BackupResult.UnsupportedKdf -> SettingsMessage.NewerFormat
            BackupResult.WrongPasswordOrDamaged -> SettingsMessage.WrongPasswordOrDamaged
            is BackupResult.InvalidContent -> SettingsMessage.InvalidContent
            BackupResult.TooLarge -> SettingsMessage.FileTooLarge
        }
    }
}

@Suppress("UNCHECKED_CAST")
private fun tv.telvy.core.settings.SettingsEditor.setUnchecked(key: SettingKey<*>, value: Any) {
    set(key as SettingKey<Any>, value)
}
