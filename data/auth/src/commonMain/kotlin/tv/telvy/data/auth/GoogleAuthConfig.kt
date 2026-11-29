package tv.telvy.data.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.api.ClientPlugin
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.util.AttributeKey
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.security.Secret

public class GoogleAuthConfig {
    public lateinit var tokenProvider: AccessTokenProvider

    /** Account used when a request does not set [AuthAccountKey]; usually AuthRepository.activeAccount.value?.id. */
    public var defaultAccountId: () -> String? = { null }
}

/** Per-request account override. */
public val AuthAccountKey: AttributeKey<String> = AttributeKey("TelvyAuthAccount")

/** Set to send a request without credentials. */
public val NoAuth: AttributeKey<Unit> = AttributeKey("TelvyNoAuth")

/** Per-request explicit token (used only for the profile lookup during sign-in, before the account is stored). */
public val ExplicitBearer: AttributeKey<Secret> = AttributeKey("TelvyExplicitBearer")

/**
 * On every send (incl. each redirect hop): removes any Authorization header set by the caller, then — only if
 * GoogleAuthHosts.isAllowed(url) and NoAuth is absent — adds "Authorization: Bearer <token>" from
 * ExplicitBearer, else from tokenProvider for AuthAccountKey ?: defaultAccountId().
 * On 401 from an allowed host (provider tokens only): refreshAfterRejection once and retries once.
 */
public val GoogleAuth: ClientPlugin<GoogleAuthConfig> = createClientPlugin("GoogleAuth", ::GoogleAuthConfig) {
    val provider = pluginConfig.tokenProvider
    val defaultAccountId = pluginConfig.defaultAccountId

    // Send interceptors run for every hop: HttpRedirect (installed earlier) re-executes through this one.
    on(Send) { request ->
        request.headers.remove(HttpHeaders.Authorization)
        if (request.attributes.contains(NoAuth) || !GoogleAuthHosts.isAllowed(request.url.build())) {
            return@on proceed(request)
        }
        val explicit = request.attributes.getOrNull(ExplicitBearer)
        if (explicit != null) {
            request.setBearer(explicit)
            return@on proceed(request)
        }
        val accountId = request.attributes.getOrNull(AuthAccountKey) ?: defaultAccountId()
        val token = accountId?.let { provider.accessToken(it) as? TokenResult.Token }
            ?: return@on proceed(request)
        request.setBearer(token.accessToken)
        val call = proceed(request)
        if (call.response.status != HttpStatusCode.Unauthorized) return@on call
        val renewed = provider.refreshAfterRejection(accountId, token.accessToken) as? TokenResult.Token
            ?: return@on call
        request.setBearer(renewed.accessToken)
        proceed(request)
    }
}

private fun HttpRequestBuilder.setBearer(token: Secret) {
    headers[HttpHeaders.Authorization] = "Bearer ${token.value}"
}

/** Client for Google APIs (used by innertube): core:network client + GoogleAuth. */
public fun createGoogleApiClient(
    engine: HttpClientEngine?,
    config: NetworkConfig,
    tokenProvider: AccessTokenProvider,
    defaultAccountId: () -> String?,
): HttpClient {
    val install: io.ktor.client.HttpClientConfig<*>.() -> Unit = {
        install(GoogleAuth) {
            this.tokenProvider = tokenProvider
            this.defaultAccountId = defaultAccountId
        }
    }
    return if (engine == null) createHttpClient(config, install) else createHttpClient(engine, config, install)
}
