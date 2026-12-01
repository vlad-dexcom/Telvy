package tv.telvy.data.auth

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.security.Crypto
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock

/** The device flow around [DeviceAuthorization]: preconditions (step 1) and persistence (steps 4–5). */
@OptIn(ExperimentalAtomicApi::class)
internal class SignInCoordinator(
    private val session: AuthSession,
    private val authorization: DeviceAuthorization,
    private val profileSource: AccountProfileSource,
    private val clock: Clock,
) {
    private val running = AtomicReference<Job?>(null)

    fun signIn(): Flow<DeviceFlowState> = channelFlow {
        val worker = launch(start = CoroutineStart.LAZY) { run(this@channelFlow) }
        // A new collection pre-empts the previous one: its polling stops and its flow completes.
        running.exchange(worker)?.cancel()
        worker.start()
        worker.join()
        running.compareAndSet(worker, null)
    }

    private suspend fun run(out: ProducerScope<DeviceFlowState>) {
        val refused = refusal()
        if (refused != null) {
            out.send(DeviceFlowState.Failed(refused))
            return
        }
        out.send(DeviceFlowState.RequestingCode)
        val outcome = authorizeSafely(out)
        val terminal = when (outcome) {
            is DeviceAuthorization.Outcome.Failed -> DeviceFlowState.Failed(outcome.error)
            // Tokens were issued: finish persisting (or revoking) even if the collector goes away now.
            is DeviceAuthorization.Outcome.Authorized -> withContext(NonCancellable) { complete(outcome) }
        }
        out.send(terminal)
    }

    /** Unexpected failures become a typed error; their message (may echo server data) is never logged or shown. */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun authorizeSafely(out: ProducerScope<DeviceFlowState>): DeviceAuthorization.Outcome = try {
        authorization.run { out.send(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(AuthSession.TAG) { "Device authorization failed: ${e::class.simpleName}" }
        DeviceAuthorization.Outcome.Failed(AuthError.Protocol("Unexpected device authorization failure"))
    }

    /** Step 1: checked before any request. */
    private suspend fun refusal(): AuthError? {
        val state = session.state()
        return when {
            state.unavailable || !isAvailable() -> AuthError.SecureStorageUnavailable
            state.entries.size >= AuthRepository.MAX_ACCOUNTS && state.entries.none { it.credential == null } ->
                AuthError.TooManyAccounts
            else -> null
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun isAvailable(): Boolean = try {
        session.store.isAvailable()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    private suspend fun complete(authorized: DeviceAuthorization.Outcome.Authorized): DeviceFlowState {
        val tokens = authorized.tokens
        val profile = fetchProfile(tokens)
        val id = accountId(profile.externalId)
        val credential = StoredCredential(
            refreshToken = authorized.refreshToken,
            accessToken = tokens.accessToken,
            accessExpiresAtMs = (clock.now() + tokens.expiresIn).toEpochMilliseconds(),
            scope = tokens.scope,
        )
        val (result, replaced) = session.mutate { state -> persist(state, id, credential, profile) }
        if (result !is DeviceFlowState.SignedIn) {
            session.revokeQuietly(authorized.refreshToken)
        } else if (replaced != null && replaced.refreshToken != authorized.refreshToken) {
            session.scope.launch { session.revokeQuietly(replaced.refreshToken) }
        }
        return result
    }

    /** Step 5. Returns the new state, the flow result and the replaced credential (to revoke). */
    @Suppress("TooGenericExceptionCaught", "ReturnCount")
    private suspend fun persist(
        state: AuthState,
        id: String,
        credential: StoredCredential,
        profile: StoredProfile,
    ): Pair<AuthState, Pair<DeviceFlowState, StoredCredential?>> {
        val existing = state.entry(id)
        if (existing == null && state.entries.size >= AuthRepository.MAX_ACCOUNTS) {
            return state to (DeviceFlowState.Failed(AuthError.TooManyAccounts) to null)
        }
        val entry = AccountEntry(id, profile, credential)
        val next = if (existing == null) {
            state.copy(entries = state.entries + entry, activeId = id)
        } else {
            state.replace(entry).copy(activeId = id)
        }
        try {
            session.store.writeCredential(id, credential)
            session.store.writeProfile(id, profile)
            session.store.writeIndex(next.index)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(AuthSession.TAG, e) { "Could not persist the new account" }
            rollback(id, existing)
            return state to (DeviceFlowState.Failed(AuthError.SecureStorageUnavailable) to null)
        }
        return next to (DeviceFlowState.SignedIn(entry.toAccount()) to existing?.credential)
    }

    /** AC-14: leaves no partial account behind (the index was not committed). */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun rollback(id: String, previous: AccountEntry?) {
        try {
            val store = session.store
            when {
                previous == null -> store.removeAccountKeys(id)
                else -> {
                    previous.credential?.let { store.writeCredential(id, it) } ?: store.removeCredential(id)
                    store.writeProfile(id, previous.profile)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(AuthSession.TAG, e) { "Rollback after a failed sign-in write failed" }
        }
    }

    /** Step 4: on failure the account gets a local random external id and an empty display name (AC-13). */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun fetchProfile(tokens: OAuthTokens): StoredProfile {
        val result = try {
            profileSource.fetch(tokens.accessToken)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppResult.Failure(AppError.Unknown("Profile lookup failed", e))
        }
        return when (result) {
            is AppResult.Success -> result.value.let {
                val avatar = it.avatarUrl?.takeIf(::isHttps)
                AuthStore.fitProfile(StoredProfile(it.externalId, it.displayName, it.email, avatar))
            }
            is AppResult.Failure -> {
                Log.w(AuthSession.TAG) { "Account profile unavailable: ${result.error.message}" }
                StoredProfile("local-" + Crypto.randomBytes(LOCAL_ID_BYTES).toHex(), "", null, null)
            }
        }
    }

    private fun isHttps(url: String) = url.startsWith("https://")

    companion object {
        private const val LOCAL_ID_BYTES = 16
        private const val ID_HEX_CHARS = 32

        /** First 32 hex chars of SHA-256("acct:" + externalId) (AC-12). */
        fun accountId(externalId: String): String =
            Crypto.sha256("acct:$externalId".encodeToByteArray()).toHex().take(ID_HEX_CHARS)
    }
}

private const val HexDigits = "0123456789abcdef"
private const val NibbleMask = 0x0f
private const val NibbleBits = 4

internal fun ByteArray.toHex(): String = buildString(size * 2) {
    for (byte in this@toHex) {
        val value = byte.toInt()
        append(HexDigits[(value shr NibbleBits) and NibbleMask])
        append(HexDigits[value and NibbleMask])
    }
}
