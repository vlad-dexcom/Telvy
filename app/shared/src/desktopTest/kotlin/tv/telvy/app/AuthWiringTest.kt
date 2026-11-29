package tv.telvy.app

import io.ktor.client.HttpClient
import io.ktor.client.plugins.pluginOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import tv.telvy.data.auth.AccessTokenProvider
import tv.telvy.data.auth.AccountProfileSource
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DefaultAuthRepository
import tv.telvy.data.auth.GoogleAuth
import tv.telvy.data.auth.InnerTubeAccountProfileSource
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Auth wiring (app-shells §3.2 "Auth bindings", auth spec §6). */
class AuthWiringTest {
    private val dir = Files.createTempDirectory("telvy-auth-di").toFile()

    @AfterTest
    fun tearDown() {
        stopKoin()
        dir.deleteRecursively()
    }

    @Test
    fun oneRepositoryIsBothAuthRepositoryAndTokenProvider() {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        val repository = koin.get<DefaultAuthRepository>()
        assertSame(repository, koin.get<AuthRepository>())
        assertSame(repository, koin.get<AccessTokenProvider>())
        assertIs<InnerTubeAccountProfileSource>(koin.get<AccountProfileSource>())
    }

    /** §3.3: only the qualified Google API client carries GoogleAuth; the default and OAuth clients are plain. */
    @Test
    fun onlyTheGoogleApiClientHasTheAuthPlugin() {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        val plain = koin.get<HttpClient>()
        val oauth = koin.get<HttpClient>(OAuthHttpClient)
        val google = koin.get<HttpClient>(GoogleApiHttpClient)
        assertNotSame(plain, oauth)
        assertNotSame(plain, google)
        assertNotSame(oauth, google)
        assertNull(plain.pluginOrNull(GoogleAuth))
        assertNull(oauth.pluginOrNull(GoogleAuth))
        assertNotNull(google.pluginOrNull(GoogleAuth))
    }

    @Test
    fun stopKoinClosesTheAuthClients() {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        val oauth = koin.get<HttpClient>(OAuthHttpClient)
        val google = koin.get<HttpClient>(GoogleApiHttpClient)
        assertTrue(oauth.coroutineContext.job.isActive && google.coroutineContext.job.isActive)
        stopKoin()
        assertFalse(oauth.coroutineContext.job.isActive)
        assertFalse(google.coroutineContext.job.isActive)
    }
}
