@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.auth

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppResult
import tv.telvy.core.security.Secret
import tv.telvy.core.testing.UnavailableSecureStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class TokenRefreshTest {
    @Test
    fun ac19CachedTokenIsReusedUntilSixtySecondsBeforeExpiry() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val account = env.signInAccount(repository) // access token valid for 3600 s
        advanceTimeBy(3539.seconds)
        assertEquals(Access1, assertIs<TokenResult.Token>(repository.accessToken(account.id)).accessToken.value)
        assertTrue(env.google.refreshes.isEmpty())

        advanceTimeBy(1.seconds)
        val refreshed = assertIs<TokenResult.Token>(repository.accessToken(account.id))
        assertEquals(Access2, refreshed.accessToken.value)
        assertEquals(env.clock.now() + 3600.seconds, refreshed.expiresAt)
        val request = env.google.refreshes.single()
        assertEquals(Refresh1, request.form["refresh_token"])
        assertEquals(YouTubeTvOAuthClient.CLIENT_ID, request.form["client_id"])
        assertEquals(YouTubeTvOAuthClient.CLIENT_SECRET, request.form["client_secret"])
        assertTrue(Access2 in env.storage.string("auth.v1.credential.${account.id}").orEmpty())
    }

    @Test
    fun ac19RotatedRefreshTokenIsPersisted() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val account = env.signInAccount(repository)
        advanceTimeBy(1.hours())
        env.google.refreshReplies += tokens(Access2, Refresh2)
        assertIs<TokenResult.Token>(repository.accessToken(account.id))
        val stored = env.storage.string("auth.v1.credential.${account.id}").orEmpty()
        assertTrue(Refresh2 in stored && Refresh1 !in stored)

        val reloaded = env.repository()
        reloaded.awaitLoaded()
        advanceTimeBy(1.hours())
        reloaded.accessToken(account.id)
        assertEquals(Refresh2, env.google.refreshes.last().form["refresh_token"])
    }

    @Test
    fun ac20ConcurrentCallersShareOneRefresh() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val a = env.signInAccount(repository, "gaia-1", refresh = Refresh1)
        val b = env.signInAccount(repository, "gaia-2", refresh = Refresh2)
        advanceTimeBy(2.hours())

        val results = (1..50).map { async { repository.accessToken(a.id) } }.awaitAll()
        assertEquals(1, env.google.refreshes.size)
        assertEquals(setOf(Access2), results.map { assertIs<TokenResult.Token>(it).accessToken.value }.toSet())

        val both = listOf(async { repository.accessToken(a.id) }, async { repository.accessToken(b.id) })
        advanceTimeBy(2.hours())
        val mixed = listOf(async { repository.accessToken(a.id) }, async { repository.accessToken(b.id) })
        (both + mixed).awaitAll()
        // a: cached at first, refreshed after 2 more hours; b: refreshed both times — independent of each other.
        assertEquals(
            listOf(Refresh1, Refresh1, Refresh2, Refresh2),
            env.google.refreshes.map { it.form["refresh_token"]!! }.sorted(),
        )
    }

    @Test
    fun ac21RejectionReturnsNewerTokenWithoutRequest() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val account = env.signInAccount(repository)
        val newer = repository.refreshAfterRejection(account.id, Secret("ya29.some-older-token"))
        assertEquals(Access1, assertIs<TokenResult.Token>(newer).accessToken.value)
        assertTrue(env.google.refreshes.isEmpty())

        val forced = (1..10).map { async { repository.refreshAfterRejection(account.id, Secret(Access1)) } } +
            (1..10).map { async { repository.accessToken(account.id) } }
        val tokens = forced.awaitAll().map { assertIs<TokenResult.Token>(it).accessToken.value }
        assertEquals(1, env.google.refreshes.size)
        assertTrue(tokens.drop(10).all { it == Access1 || it == Access2 })
        assertTrue(tokens.take(10).all { it == Access2 })
    }

    @Test
    fun ac22InvalidGrantDeletesCredentialAndLeavesActive() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val account = env.signInAccount(repository)
        env.google.refreshReplies += oauthError("invalid_grant")
        assertEquals(TokenResult.ReauthRequired, repository.refreshAfterRejection(account.id, Secret(Access1)))
        assertTrue("auth.v1.credential.${account.id}" !in env.storage.keys)
        assertEquals(AccountStatus.ReauthRequired, repository.accounts.value.single().status)
        assertNull(repository.activeAccount.value)
        assertEquals(TokenResult.ReauthRequired, repository.accessToken(account.id))
        assertEquals(1, env.google.refreshes.size)

        val reloaded = env.repository()
        reloaded.awaitLoaded()
        assertEquals(AccountStatus.ReauthRequired, reloaded.accounts.value.single().status)
        assertNull(reloaded.activeAccount.value)
    }

    @Test
    fun ac22TransientFailuresKeepTheCredential() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val account = env.signInAccount(repository)
        advanceTimeBy(2.hours())
        val before = env.storage.string("auth.v1.credential.${account.id}")
        listOf(Reply.Io, Reply.Json(503, "{}")).forEach { reply ->
            env.google.refreshReplies += reply
            assertIs<TokenResult.Failure>(repository.accessToken(account.id))
        }
        assertEquals(before, env.storage.string("auth.v1.credential.${account.id}"))
        assertEquals(AccountStatus.SignedIn, repository.accounts.value.single().status)
        assertEquals(account, repository.activeAccount.value)
        assertEquals(Access2, assertIs<TokenResult.Token>(repository.accessToken(account.id)).accessToken.value)
    }

    @Test
    fun ac23UnknownAccountAndUnavailableStorage() = runTest {
        val env = AuthEnv(this)
        assertEquals(TokenResult.NotSignedIn, env.repository().accessToken("0123456789abcdef0123456789abcdef"))
        val unavailable = env.repository(UnavailableSecureStorage())
        assertEquals(TokenResult.SecureStorageUnavailable, unavailable.accessToken("any"))
        assertEquals(TokenResult.SecureStorageUnavailable, unavailable.refreshAfterRejection("any", Secret("t")))
        assertTrue(unavailable.accounts.value.isEmpty())
        assertEquals(false, unavailable.isSecureStorageAvailable())
        assertTrue(env.engine.requestHistory.isEmpty())
    }

    @Test
    fun ac24SignOutRevokesInBodyAndDeletesKeys() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val a = env.signInAccount(repository, "gaia-1", refresh = Refresh1)
        val b = env.signInAccount(repository, "gaia-2", refresh = Refresh2)
        assertEquals(AppResult.Success(Unit), repository.signOut(b.id))

        val revoke = env.google.revokes.single()
        assertEquals("https://oauth2.googleapis.com/revoke", revoke.url.toString())
        assertTrue(revoke.url.encodedQuery.isEmpty())
        assertEquals(Refresh2, revoke.form["token"])
        assertTrue(env.storage.keys.none { b.id in it })
        assertNull(repository.activeAccount.value)
        assertEquals(listOf(a.id), repository.accounts.value.map { it.account.id })

        val reloaded = env.repository()
        reloaded.awaitLoaded()
        assertEquals(listOf(a.id), reloaded.accounts.value.map { it.account.id })
        assertNull(reloaded.activeAccount.value)
    }

    @Test
    fun ac24SignOutOfInactiveAccountKeepsActive() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val a = env.signInAccount(repository, "gaia-1", refresh = Refresh1)
        val b = env.signInAccount(repository, "gaia-2", refresh = Refresh2)
        repository.signOut(a.id)
        assertEquals(b, repository.activeAccount.value)
        assertIs<AppResult.Failure>(repository.signOut(a.id))
    }

    @Test
    fun ac25RevokeFailureOrTimeoutStillDeletesLocally() = runTest {
        listOf(Reply.Io, Reply.Json(500, "{}"), Reply.Hang).forEach { reply ->
            val env = AuthEnv(this)
            val repository = env.repository()
            val account = env.signInAccount(repository)
            env.google.revokeReply = reply
            val start = testScheduler.currentTime
            assertEquals(AppResult.Success(Unit), repository.signOut(account.id))
            assertTrue(testScheduler.currentTime - start <= 10_000L, "revoke bounded by 10 s")
            assertEquals(setOf("auth.v1.index"), env.storage.keys)
            assertTrue(repository.accounts.value.isEmpty())
        }
    }

    private fun Int.hours() = (this * 60).minutes
}
