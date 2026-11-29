// Developer-only tasks against real YouTube; no DispatcherProvider to inject here.
@file:Suppress("InjectDispatcher")

package tv.telvy.data.youtube.innertube

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tv.telvy.core.common.DefaultDispatcherProvider
import tv.telvy.core.model.Account
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.security.Secret
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.data.auth.AccessTokenProvider
import tv.telvy.data.auth.DefaultAuthRepository
import tv.telvy.data.auth.DeviceFlowState
import tv.telvy.data.auth.InnerTubeAccountProfileSource
import tv.telvy.data.auth.TokenResult
import tv.telvy.data.auth.createGoogleApiClient
import kotlin.time.Clock

/**
 * Developer-only (`recordFixtures`, `liveSmokeTest`): one real sign-in of a DEDICATED TEST Google account through the
 * device flow, in memory only. The user code is printed on the console; nothing is stored on disk.
 */
internal object LiveAccount {
    val networkConfig = NetworkConfig(userAgent = "Telvy/dev-fixtures")
    private val mutex = Mutex()
    private var signedIn: Account? = null

    private val noTokens = object : AccessTokenProvider {
        override suspend fun accessToken(accountId: String): TokenResult = TokenResult.NotSignedIn

        override suspend fun refreshAfterRejection(accountId: String, rejected: Secret): TokenResult =
            TokenResult.NotSignedIn
    }

    val repository: DefaultAuthRepository by lazy {
        DefaultAuthRepository(
            storage = InMemorySecureStorage(),
            oauthHttpClient = createHttpClient(networkConfig),
            profileSource = InnerTubeAccountProfileSource(
                createGoogleApiClient(null, networkConfig, noTokens) { null }
            ),
            clock = Clock.System,
            dispatchers = DefaultDispatcherProvider,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        )
    }

    /** Signs in once per JVM; must run on a real-time dispatcher (device-flow polling uses `delay`). */
    @Suppress("RedundantSuspendModifier") // false positive: Mutex.withLock and Flow.first suspend
    suspend fun ensureSignedIn(): Account = mutex.withLock {
        signedIn ?: run {
            val terminal = repository.signIn()
                .onEach { state ->
                    if (state is DeviceFlowState.AwaitingUser) {
                        // Developer console only: the code is needed to complete the sign-in.
                        println("Sign in the DEDICATED TEST account at ${state.verificationUrl}")
                        println("Code: ${state.userCode}")
                    }
                }
                .first { it is DeviceFlowState.SignedIn || it is DeviceFlowState.Failed }
            check(terminal is DeviceFlowState.SignedIn) { "Sign-in failed: $terminal" }
            terminal.account.also { signedIn = it }
        }
    }
}
