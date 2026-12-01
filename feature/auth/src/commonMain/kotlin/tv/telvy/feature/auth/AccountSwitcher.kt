package tv.telvy.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.common.Redactor
import tv.telvy.core.model.Account
import tv.telvy.core.model.YouTubeImagePolicy
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What the navigation entry shows (account-switcher §3.1). Never contains tokens; toString() redacts the name. */
public sealed interface AccountEntryState {
    /** auth.loadState is Loading, or the repository is not resolved yet: neutral icon, label "Account". */
    public data object Loading : AccountEntryState

    public data object Guest : AccountEntryState

    public data class SignedIn(
        /** null or blank → the localized "Google account". */
        val displayName: String?,
        /** Already filtered by [YouTubeImagePolicy] (AC-15). */
        val avatarUrl: String?,
    ) : AccountEntryState {
        override fun toString(): String =
            "SignedIn(displayName=${Redactor.MASK}, avatarUrl=${avatarUrl?.let { Redactor.MASK }})"
    }
}

/** One account row of the picker; toString() redacts the ID, name, e-mail and avatar (AC-14). */
public data class AccountPickerRow(
    val id: String,
    val displayName: String?,
    /** Shown in the picker only (§7 decision 3). */
    val email: String?,
    /** Filtered by [YouTubeImagePolicy] (AC-15). */
    val avatarUrl: String?,
    val active: Boolean,
    val reauthRequired: Boolean,
) {
    override fun toString(): String = "AccountPickerRow(id=${Redactor.MASK}, active=$active, " +
        "reauthRequired=$reauthRequired)"
}

public data class AccountPickerState(
    /** loadState == Loading: a loading indicator instead of the list. */
    val loading: Boolean = true,
    /** [AuthRepository.accounts] order. */
    val rows: List<AccountPickerRow> = emptyList(),
    val guestActive: Boolean = false,
    /** loadState == StorageUnavailable or !isSecureStorageAvailable(). */
    val storageUnavailable: Boolean = false,
    /** !storageUnavailable && accounts.size < [AuthRepository.MAX_ACCOUNTS] (as settings AC-14). */
    val canAddAccount: Boolean = false,
    /** A switch is running: rows ignore selection (AC-6). */
    val switching: Boolean = false,
    /** The last picker `switchTo` failed: "Couldn't switch the account" notice. */
    val error: Boolean = false,
)

/** The switch notice (§3.6 rule 5). Holds the display name only, never the e-mail or ID; toString() redacts it. */
public sealed interface SwitchNotice {
    /** [displayName] null/blank → "Google account". */
    public data class Switched(val displayName: String?) : SwitchNotice {
        override fun toString(): String = "Switched(displayName=${Redactor.MASK})"
    }

    public data object SwitchedToGuest : SwitchNotice

    /** A cycle `switchTo` failed (`switchToGuest` cannot fail). */
    public data object Failed : SwitchNotice
}

public sealed interface AccountSwitcherEvent {
    /** cycle() with no signed-in account. */
    public data object OpenPicker : AccountSwitcherEvent

    /** Add account / Sign in again → SignInRoute. */
    public data object OpenSignIn : AccountSwitcherEvent

    public data object OpenAccountSettings : AccountSwitcherEvent

    /** After a successful picker switch, or picking the active row. */
    public data object ClosePicker : AccountSwitcherEvent
}

/**
 * App-scoped state holder for the account entry, the picker and the switch notice (account-switcher §3.1, §3.6).
 * [auth] is resolved lazily on [DispatcherProvider.io] on creation (the SecureStorage init must not run on the main
 * thread or before the first frame, AC-29). Timing (guard, notice duration) uses coroutine time, so tests use virtual
 * time. Switches go only through [AuthRepository.switchTo] / [AuthRepository.switchToGuest] (§3.6 rule 1).
 */
@Suppress("TooManyFunctions") // The §3.1 actions plus the switch/notice/state helpers.
public class AccountSwitcherViewModel(
    private val auth: suspend () -> AuthRepository,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {
    private var repository: AuthRepository? = null
    private val mutableEntry = MutableStateFlow<AccountEntryState>(AccountEntryState.Loading)
    private val mutablePicker = MutableStateFlow(AccountPickerState())
    private val mutableNotice = MutableStateFlow<SwitchNotice?>(null)
    private val eventChannel = Channel<AccountSwitcherEvent>(Channel.BUFFERED)
    private val secureStorage = MutableStateFlow(true)

    // Single flight + guard (§3.6 rule 3): a switch is accepted only when none runs and the guard has elapsed.
    private var switching = false
    private var guard: Job? = null
    private var noticeTimer: Job? = null

    public val entry: StateFlow<AccountEntryState> = mutableEntry.asStateFlow()
    public val picker: StateFlow<AccountPickerState> = mutablePicker.asStateFlow()
    public val notice: StateFlow<SwitchNotice?> = mutableNotice.asStateFlow()

    /** Channel-backed, consumed once. */
    public val events: Flow<AccountSwitcherEvent> = eventChannel.receiveAsFlow()

    init {
        viewModelScope.launch {
            val repo = try {
                withContext(dispatchers.io) { auth() }
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                Log.w(TAG) { "auth repository unavailable: ${e::class.simpleName}" }
                return@launch
            }
            repository = repo
            refreshSecureStorage(repo)
            // A trigger only: the values are read load state first (AuthRepository.loadState contract).
            combine(repo.loadState, repo.accounts, repo.activeAccount, secureStorage) { _, _, _, _ -> }
                .collect { publish(repo) }
        }
    }

    /** Short press on the entry: switch to the next identity of the cycle (§3.6 rules 2–4), or OpenPicker. */
    @Suppress("ReturnCount") // Each early return is one rule of §3.6 (loading, no signed-in account, guard).
    public fun cycle() {
        val repo = repository ?: return
        val load = repo.loadState.value
        if (load == AuthLoadState.Loading) return
        val signedIn = repo.accounts.value.filter { it.status == AccountStatus.SignedIn }.map { it.account }
        if (load == AuthLoadState.StorageUnavailable || signedIn.isEmpty()) {
            eventChannel.trySend(AccountSwitcherEvent.OpenPicker)
            return
        }
        if (!accepting()) return
        val activeId = repo.activeAccount.value?.id
        val index = signedIn.indexOfFirst { it.id == activeId }
        val next = when {
            activeId == null || index < 0 -> signedIn.first()
            index == signedIn.lastIndex -> null
            else -> signedIn[index + 1]
        }
        switch(repo, next, fromPicker = false)
    }

    /** Clears a previous error and refreshes [AccountPickerState.canAddAccount]. */
    public fun onPickerShown() {
        mutablePicker.value = mutablePicker.value.copy(error = false)
        repository?.let { repo -> viewModelScope.launch { refreshSecureStorage(repo) } }
    }

    /** SignedIn → switchTo; the active row → ClosePicker; ReauthRequired → OpenSignIn. */
    @Suppress("ReturnCount") // Not resolved, not loaded, unknown row: nothing to do.
    public fun select(accountId: String) {
        val repo = repository ?: return
        if (repo.loadState.value != AuthLoadState.Loaded) return
        val entry = repo.accounts.value.firstOrNull { it.account.id == accountId } ?: return
        when {
            entry.status == AccountStatus.ReauthRequired -> eventChannel.trySend(AccountSwitcherEvent.OpenSignIn)
            switching -> Unit
            repo.activeAccount.value?.id == accountId -> eventChannel.trySend(AccountSwitcherEvent.ClosePicker)
            accepting() -> switch(repo, entry.account, fromPicker = true)
        }
    }

    public fun selectGuest() {
        val repo = repository ?: return
        if (repo.loadState.value == AuthLoadState.Loading || switching) return
        when {
            repo.activeAccount.value == null -> eventChannel.trySend(AccountSwitcherEvent.ClosePicker)
            accepting() -> switch(repo, null, fromPicker = true)
        }
    }

    /** OpenSignIn only when [AccountPickerState.canAddAccount]. */
    public fun addAccount() {
        if (mutablePicker.value.canAddAccount) eventChannel.trySend(AccountSwitcherEvent.OpenSignIn)
    }

    public fun manageAccounts() {
        eventChannel.trySend(AccountSwitcherEvent.OpenAccountSettings)
    }

    private fun accepting(): Boolean = !switching && guard?.isActive != true

    /** Switches to [target] (null = guest). Only `switchTo` can fail: `switchToGuest` returns Unit. */
    private fun switch(repo: AuthRepository, target: Account?, fromPicker: Boolean) {
        setSwitching(true)
        Log.d(
            TAG
        ) { "switch to ${if (target == null) "guest" else "account"} (${if (fromPicker) "picker" else "cycle"})" }
        viewModelScope.launch {
            try {
                val failure = if (target == null) {
                    repo.switchToGuest()
                    null
                } else {
                    repo.switchTo(target.id) as? AppResult.Failure
                }
                if (failure == null) {
                    show(
                        if (target == null) SwitchNotice.SwitchedToGuest else SwitchNotice.Switched(target.displayName)
                    )
                    if (fromPicker) eventChannel.trySend(AccountSwitcherEvent.ClosePicker)
                } else {
                    Log.w(TAG) { "switch failed: ${failure.error::class.simpleName}" }
                    if (fromPicker) {
                        mutablePicker.value = mutablePicker.value.copy(error = true)
                    } else {
                        show(SwitchNotice.Failed)
                    }
                }
            } finally {
                setSwitching(false)
                guard = viewModelScope.launch { delay(CYCLE_GUARD) }
            }
        }
    }

    private fun setSwitching(value: Boolean) {
        switching = value
        mutablePicker.value = mutablePicker.value.copy(switching = value)
    }

    private fun show(notice: SwitchNotice) {
        noticeTimer?.cancel()
        mutableNotice.value = notice
        noticeTimer = viewModelScope.launch {
            delay(NOTICE_DURATION)
            mutableNotice.value = null
        }
    }

    private suspend fun refreshSecureStorage(repo: AuthRepository) {
        secureStorage.value = withContext(dispatchers.io) { repo.isSecureStorageAvailable() }
    }

    private fun publish(repo: AuthRepository) {
        // Load state first: a consumer that sees Loaded also sees the loaded accounts (AuthRepository.loadState).
        val load = repo.loadState.value
        val accounts = repo.accounts.value
        val active = repo.activeAccount.value
        if (load == AuthLoadState.Loading) {
            mutableEntry.value = AccountEntryState.Loading
            mutablePicker.value = mutablePicker.value.copy(loading = true, rows = emptyList(), canAddAccount = false)
            return
        }
        val unavailable = load == AuthLoadState.StorageUnavailable || !secureStorage.value
        mutableEntry.value = if (active == null) {
            AccountEntryState.Guest
        } else {
            AccountEntryState.SignedIn(active.displayName, active.avatarUrl())
        }
        mutablePicker.value = mutablePicker.value.copy(
            loading = false,
            rows = accounts.map {
                AccountPickerRow(
                    id = it.account.id,
                    displayName = it.account.displayName,
                    email = it.account.email,
                    avatarUrl = it.account.avatarUrl(),
                    active = it.account.id == active?.id,
                    reauthRequired = it.status == AccountStatus.ReauthRequired,
                )
            },
            guestActive = active == null,
            storageUnavailable = unavailable,
            canAddAccount = !unavailable && accounts.size < AuthRepository.MAX_ACCOUNTS,
        )
    }

    public companion object {
        /** §3.6 rule 3. */
        public val CYCLE_GUARD: Duration = 1.seconds

        /** §3.6 rule 5. */
        public val NOTICE_DURATION: Duration = 3.seconds

        private const val TAG = "AccountSwitcher"
    }
}

/** The largest avatar that [YouTubeImagePolicy] allows, else null (AC-15: no request for other hosts). */
internal fun Account.avatarUrl(): String? =
    avatar.filter { YouTubeImagePolicy.isAllowed(it.url) }.maxByOrNull { it.width }?.url

/** Test tags of the account switcher (account-switcher §3.1). */
public object AccountSwitcherTags {
    public const val SHEET: String = "account_switcher_sheet"
    public const val LOADING: String = "account_switcher_loading"
    public const val GUEST: String = "account_switcher_guest"
    public const val ADD: String = "account_switcher_add"
    public const val MANAGE: String = "account_switcher_manage"
    public const val ERROR: String = "account_switcher_error"
    public const val NOTICE: String = "account_switch_notice"
    public const val AVATAR_IMAGE: String = "account_avatar_image"
    public const val AVATAR_ICON: String = "account_avatar_icon"

    /** Rows are tagged by position, never by account ID (no identifiers in the UI tree). */
    public fun row(index: Int): String = "account_switcher_row_$index"
}
