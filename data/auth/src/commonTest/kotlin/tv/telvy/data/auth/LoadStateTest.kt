@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.auth

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.security.SecureStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Spec library §3.9 / §6.2: `AuthRepository.loadState`. */
class LoadStateTest {
    @Test
    fun loadStateStartsLoadingAndMovesToLoadedWithTheStoredAccounts() = runTest {
        val env = AuthEnv(this)
        val account = env.signInAccount(env.repository())

        val gate = CompletableDeferred<Unit>()
        val slow = object : SecureStorage by env.storage {
            override suspend fun get(key: String): ByteArray? {
                gate.await()
                return env.storage.get(key)
            }
        }
        val reloaded = env.repository(slow)
        runCurrent()
        assertEquals(AuthLoadState.Loading, reloaded.loadState.value)
        assertTrue(reloaded.accounts.value.isEmpty())
        assertNull(reloaded.activeAccount.value)

        // A collector that sees Loaded also sees the loaded accounts (published together).
        var seenOnLoaded: List<AuthAccount>? = null
        val collector = launch {
            reloaded.loadState.first { it == AuthLoadState.Loaded }
            seenOnLoaded = reloaded.accounts.value
        }
        gate.complete(Unit)
        reloaded.awaitLoaded()
        collector.join()
        assertEquals(AuthLoadState.Loaded, reloaded.loadState.value)
        assertEquals(listOf(account.id), seenOnLoaded?.map { it.account.id })
        assertEquals(account, reloaded.activeAccount.value)
    }

    @Test
    fun loadStateIsLoadedWithNoStoredAccounts() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository().awaitLoaded()
        assertEquals(AuthLoadState.Loaded, repository.loadState.value)
        assertTrue(repository.accounts.value.isEmpty())
    }

    @Test
    fun loadStateStaysLoadedAfterSignOut() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val account = env.signInAccount(repository)
        repository.signOut(account.id)
        assertEquals(AuthLoadState.Loaded, repository.loadState.value)
    }

    @Test
    fun loadStateIsStorageUnavailableForAnUnavailableStore() = runTest {
        val env = AuthEnv(this)
        env.storage.available = false
        val repository = env.repository().awaitLoaded()
        assertEquals(AuthLoadState.StorageUnavailable, repository.loadState.value)
    }

    @Test
    fun loadStateIsStorageUnavailableWhenLoadingFails() = runTest {
        val env = AuthEnv(this)
        val failing = object : SecureStorage by env.storage {
            override suspend fun isAvailable(): Boolean = error("keyring crashed")
        }
        val repository = env.repository(failing).awaitLoaded()
        assertEquals(AuthLoadState.StorageUnavailable, repository.loadState.value)
        assertTrue(repository.accounts.value.isEmpty())
    }
}
