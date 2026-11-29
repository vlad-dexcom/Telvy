@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.auth

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class CancellationSafetyTest {
    /** Spec key property "sign-out always deletes local credentials": a cancelled caller cannot interrupt it. */
    @Test
    fun ac24SignOutCompletesWhenTheCallerIsCancelledMidway() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val a = env.signInAccount(repository, "gaia-1", refresh = Refresh1)
        val b = env.signInAccount(repository, "gaia-2", refresh = Refresh2)
        env.storage.gateOn = { it == "auth.v1.credential.${b.id}" }
        val gate = CompletableDeferred<Unit>().also { env.storage.gate = it }

        val caller = launch { repository.signOut(b.id) }
        runCurrent()
        assertTrue(b.id !in env.storage.string("auth.v1.index").orEmpty(), "index already written")
        caller.cancel()
        runCurrent()
        gate.complete(Unit)
        advanceTimeBy(1.seconds)

        assertTrue(env.storage.keys.none { b.id in it }, "credential and profile deleted: ${env.storage.keys}")
        assertEquals(listOf(a.id), repository.accounts.value.map { it.account.id })
        assertNull(repository.activeAccount.value)
        assertEquals(TokenResult.NotSignedIn, repository.accessToken(b.id))
        assertEquals(listOf(Refresh2), env.google.revokes.map { it.form["token"] })
    }

    /** AC-17 under cancellation: storage and memory agree on the active account. */
    @Test
    fun ac17SwitchToCompletesWhenTheCallerIsCancelledMidway() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val a = env.signInAccount(repository, "gaia-1", refresh = Refresh1)
        env.signInAccount(repository, "gaia-2", refresh = Refresh2)
        env.storage.gateOn = { it == "auth.v1.index" }
        val gate = CompletableDeferred<Unit>().also { env.storage.gate = it }

        val caller = launch { repository.switchTo(a.id) }
        runCurrent()
        caller.cancel()
        runCurrent()
        gate.complete(Unit)
        advanceTimeBy(1.seconds)

        assertEquals(a, repository.activeAccount.value)
        env.storage.gate = null
        assertEquals(a, env.repository().awaitLoaded().activeAccount.value)
    }
}
