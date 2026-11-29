package tv.telvy.app

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import org.koin.dsl.binds
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.security.Secret
import tv.telvy.data.auth.AccessTokenProvider
import tv.telvy.data.auth.AccountProfileSource
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DefaultAuthRepository
import tv.telvy.data.auth.InnerTubeAccountProfileSource
import tv.telvy.data.auth.TokenResult
import tv.telvy.data.auth.createGoogleApiClient
import tv.telvy.feature.auth.SignInViewModel

/** Plain `core:network` client used only for the OAuth endpoints (credentials travel in form bodies only). */
public val OAuthHttpClient: Qualifier = named("oauth")

/**
 * `core:network` client + `GoogleAuth` (auth-header allow-list) for Google APIs (InnerTube). The unqualified
 * `HttpClient` stays the plain one, so third-party services can never get the plugin by accident.
 */
public val GoogleApiHttpClient: Qualifier = named("googleApi")

/**
 * Auth bindings (auth spec §6): one [DefaultAuthRepository] bound as both [AuthRepository] and
 * [AccessTokenProvider], its two HttpClients under qualifiers, the profile source and [SignInViewModel].
 */
public val authModule: Module = module {
    single<HttpClient>(OAuthHttpClient) { createHttpClient(get<NetworkConfig>()) } onClose { it?.close() }
    single<HttpClient>(GoogleApiHttpClient) {
        val koin = getKoin()
        // Resolved per request: the repository itself depends on this client (profile lookup), so it cannot be
        // injected eagerly.
        val repository by lazy { koin.get<DefaultAuthRepository>() }
        createGoogleApiClient(
            engine = null,
            config = get<NetworkConfig>(),
            tokenProvider = DeferredAccessTokenProvider { repository },
            defaultAccountId = { repository.activeAccount.value?.id },
        )
    } onClose { it?.close() }
    single<AccountProfileSource> { InnerTubeAccountProfileSource(get(GoogleApiHttpClient)) }
    single {
        DefaultAuthRepository(
            storage = get(),
            oauthHttpClient = get(OAuthHttpClient),
            profileSource = get(),
            clock = get(),
            dispatchers = get(),
            scope = get<CoroutineScope>(AppScope),
        )
    } binds arrayOf(AuthRepository::class, AccessTokenProvider::class)
    viewModel { SignInViewModel(repository = get(), clock = get()) }
}

/** Delegates to the provider returned by [provider] at call time. */
internal class DeferredAccessTokenProvider(private val provider: () -> AccessTokenProvider) : AccessTokenProvider {
    override suspend fun accessToken(accountId: String): TokenResult = provider().accessToken(accountId)

    override suspend fun refreshAfterRejection(accountId: String, rejected: Secret): TokenResult =
        provider().refreshAfterRejection(accountId, rejected)
}
