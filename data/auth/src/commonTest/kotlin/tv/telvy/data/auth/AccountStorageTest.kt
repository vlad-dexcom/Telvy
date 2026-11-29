@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.auth

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.security.Crypto
import tv.telvy.core.security.SecureStorageCorruptedException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class AccountStorageTest {
    private fun keysOf(id: String) = setOf("auth.v1.credential.$id", "auth.v1.profile.$id")

    @Test
    fun ac11StorageHoldsExactlyThreeKeysAndRestoresOnReload() = runTest {
        val env = AuthEnv(this)
        val account = env.signInAccount(env.repository())
        assertEquals(keysOf(account.id) + "auth.v1.index", env.storage.keys)

        val reloaded = env.repository()
        reloaded.awaitLoaded()
        assertEquals(listOf(AuthAccount(account, AccountStatus.SignedIn)), reloaded.accounts.value)
        assertEquals(account, reloaded.activeAccount.value)
        // The access token was persisted too: no refresh is needed after a restart.
        assertEquals(Access1, assertIs<TokenResult.Token>(reloaded.accessToken(account.id)).accessToken.value)
        assertTrue(env.google.refreshes.isEmpty())
    }

    @Test
    fun ac12IdIsSha256PrefixAndResignReplacesInPlace() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val expected = Crypto.sha256("acct:gaia-1".encodeToByteArray()).toHex().take(32)
        val first = env.signInAccount(repository, "gaia-1", refresh = Refresh1)
        env.signInAccount(repository, "gaia-2", refresh = "1//other")
        assertEquals(expected, first.id)

        val again = env.signInAccount(repository, "gaia-1", access = Access2, refresh = Refresh2)
        advanceTimeBy(1.seconds) // the old token is revoked in the background

        assertEquals(first.id, again.id)
        assertEquals(listOf(first.id, idFor("gaia-2")), repository.accounts.value.map { it.account.id })
        assertEquals(listOf(Refresh1), env.google.revokes.map { it.form["token"] })
        assertTrue(Refresh2 in env.storage.string("auth.v1.credential.${first.id}").orEmpty())
        assertEquals(again, repository.activeAccount.value)
    }

    @Test
    fun ac14FailedWritesLeaveNoPartialAccount() = runTest {
        listOf("auth.v1.credential.", "auth.v1.profile.", "auth.v1.index").forEach { failing ->
            val env = AuthEnv(this)
            val repository = env.repository()
            val existing = env.signInAccount(repository, "gaia-1")
            val before = env.storage.values.mapValues { it.value.decodeToString() }

            env.storage.failPut = { it.startsWith(failing) }
            env.profiles.result = AppResult.Success(profile("gaia-2"))
            env.google.pollReplies += tokens(Access2, Refresh2)
            assertEquals(DeviceFlowState.Failed(AuthError.SecureStorageUnavailable), repository.signIn().last())
            env.storage.failPut = { false }

            val reloaded = env.repository()
            reloaded.awaitLoaded()
            assertEquals(listOf(existing.id), reloaded.accounts.value.map { it.account.id }, failing)
            assertEquals(before, env.storage.values.mapValues { it.value.decodeToString() }, failing)
        }
    }

    @Test
    fun ac14FailedResignRestoresThePreviousCredential() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val account = env.signInAccount(repository, "gaia-1")
        val before = env.storage.values.mapValues { it.value.decodeToString() }
        env.storage.failPut = { it == "auth.v1.index" }
        env.google.pollReplies += tokens(Access2, Refresh2)
        env.profiles.result = AppResult.Success(profile("gaia-1"))
        assertEquals(DeviceFlowState.Failed(AuthError.SecureStorageUnavailable), repository.signIn().last())
        assertEquals(before, env.storage.values.mapValues { it.value.decodeToString() })
        assertEquals(Access1, assertIs<TokenResult.Token>(repository.accessToken(account.id)).accessToken.value)
    }

    @Test
    fun ac15MissingOrCorruptedCredentialBecomesReauthRequired() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val a = env.signInAccount(repository, "gaia-1")
        val b = env.signInAccount(repository, "gaia-2", refresh = Refresh2)
        env.storage.values.remove("auth.v1.credential.${b.id}")
        env.storage.values["auth.v1.credential.${a.id}"] = "{not json".encodeToByteArray()

        val reloaded = env.repository()
        reloaded.awaitLoaded()
        assertEquals(
            listOf(AccountStatus.ReauthRequired, AccountStatus.ReauthRequired),
            reloaded.accounts.value.map { it.status },
        )
        assertNull(reloaded.activeAccount.value)
        assertEquals(TokenResult.ReauthRequired, reloaded.accessToken(a.id))
        assertEquals("Jane Doe", reloaded.accounts.value.first().account.displayName)
    }

    @Test
    fun ac15UndecryptableValueIsTreatedAsCorrupted() = runTest {
        val env = AuthEnv(this)
        val account = env.signInAccount(env.repository())
        val storage = object : tv.telvy.core.security.SecureStorage by env.storage {
            override suspend fun get(key: String): ByteArray? =
                if (key.startsWith("auth.v1.credential.")) {
                    throw SecureStorageCorruptedException("bad tag")
                } else {
                    env.storage.get(key)
                }
        }
        val reloaded = env.repository(storage)
        reloaded.awaitLoaded()
        assertEquals(AccountStatus.ReauthRequired, reloaded.accounts.value.single().status)
        assertEquals(account.id, reloaded.accounts.value.single().account.id)
    }

    @Test
    fun ac15CorruptedIndexResetsAndDeletesOrphans() = runTest {
        val env = AuthEnv(this)
        val account = env.signInAccount(env.repository())
        val index = env.storage.string("auth.v1.index")!!
        env.storage.values["auth.v1.index"] = index.dropLast(3).encodeToByteArray()

        val reloaded = env.repository()
        reloaded.awaitLoaded()
        assertTrue(reloaded.accounts.value.isEmpty())
        assertNull(reloaded.activeAccount.value)
        assertTrue(env.storage.keys.none { account.id in it }, "orphans deleted: ${env.storage.keys}")
        assertTrue("auth.v1.index" !in env.storage.keys)
    }

    @Test
    fun ac15GarbageIndexDoesNotThrow() = runTest {
        val env = AuthEnv(this)
        env.storage.values["auth.v1.index"] = byteArrayOf(-1, -2, 0, 1)
        val repository = env.repository()
        repository.awaitLoaded()
        assertTrue(repository.accounts.value.isEmpty())
        assertEquals(TokenResult.NotSignedIn, repository.accessToken("x"))
    }

    @Test
    fun ac16EveryStoredValueFitsTheKeyringLimit() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        env.profiles.result = AppResult.Success(
            AccountProfile(
                externalId = "gaia-long",
                displayName = "N".repeat(100),
                email = "e".repeat(244) + "@gmail.com",
                avatarUrl = "https://yt3.ggpht.com/" + "a".repeat(2048 - 22),
            ),
        )
        env.google.pollReplies += tokens(access = "ya29." + "x".repeat(400), refresh = "1//" + "y".repeat(200))
        val account = assertIs<DeviceFlowState.SignedIn>(repository.signIn().last()).account
        env.storage.values.forEach { (key, value) -> assertTrue(value.size <= 1536, "$key is ${value.size} bytes") }
        assertEquals("N".repeat(100), account.displayName)
        assertEquals(254, account.email?.length)
        assertTrue(account.avatar.isEmpty(), "avatar URL dropped")
    }

    @Test
    fun ac16OversizedValuesAreShrunk() {
        val profile = StoredProfile("id", "N".repeat(2000), "e".repeat(2000), "https://a/" + "b".repeat(2000))
        assertTrue(AuthStore.encodeProfile(profile).size <= AuthStore.MAX_VALUE_BYTES)
        val credential = StoredCredential(
            tv.telvy.core.security.Secret("r".repeat(200)),
            tv.telvy.core.security.Secret("a".repeat(2000)),
            1L,
            "s",
        )
        val encoded = AuthStore.encodeCredential(credential).decodeToString()
        assertTrue(encoded.encodeToByteArray().size <= AuthStore.MAX_VALUE_BYTES)
        assertTrue("r".repeat(200) in encoded && "access_token" !in encoded)
    }

    @Test
    fun ac17SwitchToAndGuest() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val a = env.signInAccount(repository, "gaia-1")
        val b = env.signInAccount(repository, "gaia-2", refresh = Refresh2)
        assertEquals(b, repository.activeAccount.value)

        assertEquals(AppResult.Success(Unit), repository.switchTo(a.id))
        assertEquals(a, repository.activeAccount.value)
        val reloaded = env.repository()
        reloaded.awaitLoaded()
        assertEquals(a, reloaded.activeAccount.value)

        val unknown = assertIs<AppResult.Failure>(repository.switchTo("0".repeat(32)))
        assertIs<AppError.Storage>(unknown.error)
        assertEquals(a, repository.activeAccount.value)

        env.google.refreshReplies += oauthError("invalid_grant")
        repository.refreshAfterRejection(b.id, tv.telvy.core.security.Secret(Access1))
        assertIs<AppError.Storage>(assertIs<AppResult.Failure>(repository.switchTo(b.id)).error)
        assertEquals(a, repository.activeAccount.value)

        repository.switchToGuest()
        assertNull(repository.activeAccount.value)
        val guest = env.repository()
        guest.awaitLoaded()
        assertNull(guest.activeAccount.value)
        assertEquals(2, guest.accounts.value.size)
    }

    @Test
    fun ac18OnlySecureStorageIsUsed() = runTest {
        // Build-level half of AC-18: AuthModuleDependenciesTest (desktopTest). Here: every write went to SecureStorage.
        val env = AuthEnv(this)
        env.signInAccount(env.repository())
        assertTrue(env.storage.keys.all { it.startsWith("auth.v1.") })
    }
}
