package tv.telvy.feature.settings

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.crash.CrashReporting
import tv.telvy.core.crash.CrashReportingCapability
import tv.telvy.core.crash.LocalCrashLogs
import tv.telvy.core.model.Account
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.security.Argon2Params
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings
import tv.telvy.core.settings.SettingsEditor
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DeviceFlowState

/** In-memory [Settings] by key name; [edits] counts atomic edits, [writes] every individual set/reset. */
class FakeSettings(initial: Map<String, Any> = emptyMap()) : Settings {
    val values = MutableStateFlow(initial)
    var edits = 0
    var writes = 0

    @Suppress("UNCHECKED_CAST")
    override fun <T> observe(key: SettingKey<T>): Flow<T> =
        values.map { (it[key.name] as T?) ?: key.default }.distinctUntilChanged()

    override suspend fun <T> get(key: SettingKey<T>): T = observe(key).first()

    override suspend fun <T> set(key: SettingKey<T>, value: T) {
        writes++
        values.update { it + (key.name to value as Any) }
    }

    override suspend fun reset(key: SettingKey<*>) {
        writes++
        values.update { it - key.name }
    }

    override suspend fun edit(block: SettingsEditor.() -> Unit) {
        val next = values.value.toMutableMap()
        object : SettingsEditor {
            override fun <T> set(key: SettingKey<T>, value: T) {
                next[key.name] = value as Any
            }

            override fun reset(key: SettingKey<*>) {
                next.remove(key.name)
            }
        }.block()
        edits++
        values.value = next
    }
}

class FakeAuthRepository(
    accounts: List<AuthAccount> = emptyList(),
    active: Account? = null,
    var secureStorage: Boolean = true,
) : AuthRepository {
    override val accounts = MutableStateFlow(accounts)
    override val activeAccount = MutableStateFlow(active)
    override val loadState = MutableStateFlow(AuthLoadState.Loaded)
    val calls = mutableListOf<String>()
    var switchResult: AppResult<Unit> = AppResult.Success(Unit)
    var signOutResult: AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun isSecureStorageAvailable(): Boolean = secureStorage

    override fun signIn(): Flow<DeviceFlowState> = emptyFlow()

    override suspend fun switchTo(accountId: String): AppResult<Unit> {
        calls += "switchTo:$accountId"
        if (switchResult is AppResult.Success) {
            activeAccount.value = accounts.value.first { it.account.id == accountId }.account
        }
        return switchResult
    }

    override suspend fun switchToGuest() {
        calls += "guest"
        activeAccount.value = null
    }

    override suspend fun signOut(accountId: String): AppResult<Unit> {
        calls += "signOut:$accountId"
        if (signOutResult is AppResult.Success) {
            accounts.value = accounts.value.filterNot { it.account.id == accountId }
            if (activeAccount.value?.id == accountId) activeAccount.value = null
        }
        return signOutResult
    }
}

val failure: AppResult<Unit> = AppResult.Failure(AppError.Storage("unknown account"))

fun account(id: String, name: String = "Name $id", email: String? = "$id@example.com") = Account(
    id = id,
    displayName = name,
    email = email,
    avatar = listOf(
        Thumbnail("https://yt3.ggpht.com/$id-s", 48, 48),
        Thumbnail("https://yt3.ggpht.com/$id-l", 176, 176)
    ),
)

fun signedIn(account: Account) = AuthAccount(account, AccountStatus.SignedIn)

fun reauth(account: Account) = AuthAccount(account, AccountStatus.ReauthRequired)

class FakeCrashReporting(override val capability: CrashReportingCapability, initial: Boolean = false) : CrashReporting {
    val state = MutableStateFlow(initial)
    val setCalls = mutableListOf<Boolean>()
    override val enabled: StateFlow<Boolean> = state
    override val localLogs: LocalCrashLogs? = null

    override suspend fun setEnabled(enabled: Boolean) {
        setCalls += enabled
        state.value = enabled
    }
}

class FakeCrashLogs(var logs: Int = 3, var openResult: Boolean = true) : CrashLogActions {
    var opened = 0
    var cleared = 0

    override suspend fun count(): Int = logs

    override suspend fun openFolder(): Boolean = openResult.also { opened++ }

    override suspend fun clear() {
        cleared++
        logs = 0
    }
}

class FakeLanguageApplier(var visibleNow: Boolean = true) : UiLanguageApplier {
    val applied = mutableListOf<String>()

    override suspend fun apply(languageTag: String): Boolean {
        applied += languageTag
        return visibleNow
    }
}

class FakeSearchHistory : SearchHistoryCleaner {
    var cleared = 0

    override suspend fun clear() {
        cleared++
    }
}

/** Files in memory; [openGate]/[saveGate] let a test hold the picker open. */
class FakeFileGateway(override var available: Boolean = true) : BackupFileGateway {
    var saved: ByteArray? = null
    var toOpen: FileResult? = null
    var saveResult: FileResult? = FileResult.Written
    var saveGate: CompletableDeferred<Unit>? = null
    var openGate: CompletableDeferred<Unit>? = null
    var saves = 0
    var opens = 0
    var lastMaxBytes = -1

    override suspend fun save(bytes: ByteArray): FileResult? {
        saves++
        saveGate?.await()
        saved = bytes
        return saveResult
    }

    override suspend fun open(maxBytes: Int): FileResult? {
        opens++
        lastMaxBytes = maxBytes
        openGate?.await()
        return toOpen
    }
}

/**
 * [BackupCrypto] over the real [DefaultBackupCrypto] that records plaintexts and counts derivations. [fastKdf]
 * replaces Argon2 with a SHA-256 of the inputs (still password- and salt-dependent) to keep tests quick.
 */
class RecordingBackupCrypto(private val fastKdf: Boolean = true) : BackupCrypto {
    val plaintexts = mutableListOf<ByteArray>()
    val derivedKeys = mutableListOf<ByteArray>()
    var derivations = 0

    override fun randomBytes(size: Int): ByteArray = DefaultBackupCrypto.randomBytes(size)

    override fun deriveKey(password: CharArray, salt: ByteArray, params: Argon2Params): ByteArray {
        derivations++
        val key = if (fastKdf) {
            tv.telvy.core.security.Crypto.sha256(
                password.concatToString().encodeToByteArray() + salt + "$params".encodeToByteArray()
            )
        } else {
            DefaultBackupCrypto.deriveKey(password, salt, params)
        }
        derivedKeys += key.copyOf()
        return key
    }

    override fun seal(key: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
        plaintexts += plaintext.copyOf()
        return DefaultBackupCrypto.seal(key, plaintext, aad)
    }

    override fun open(key: ByteArray, data: ByteArray, aad: ByteArray): ByteArray =
        DefaultBackupCrypto.open(key, data, aad).also { plaintexts += it.copyOf() }
}
