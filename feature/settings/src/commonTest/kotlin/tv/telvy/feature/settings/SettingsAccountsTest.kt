package tv.telvy.feature.settings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.navigation.SignInRoute
import tv.telvy.core.testing.RecordingLogSink
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** AC-10…AC-15. Every test also checks AC-15 (no account identifiers in any log line) in [tearDown]. */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsAccountsTest {
    private val logs = RecordingLogSink()
    private var previousSink: LogSink = Log.sink
    private var previousLevel = Log.minLevel
    private val alice = account("acc-alice", "Alice Example", "alice@example.com")
    private val bob = account("acc-bob", "", "bob@example.com")
    private val carol = account("acc-carol", "Carol Example", null)

    @BeforeTest
    fun installSink() {
        previousSink = Log.sink
        previousLevel = Log.minLevel
        Log.sink = logs
        Log.minLevel = LogLevel.Verbose
    }

    /** AC-15: no account ID, email or name in any log line of this class (checked at Verbose). */
    @AfterTest
    fun tearDown() {
        Log.sink = previousSink
        Log.minLevel = previousLevel
        Dispatchers.resetMain()
        val identifiers = listOf("acc-", "alice", "Alice", "bob", "Carol", "@example.com")
        logs.entries.forEach { entry ->
            val line = entry.message + (entry.throwable?.message ?: "")
            identifiers.forEach { assertFalse(it in line, "AC-15: '$it' in log line '$line'") }
        }
    }

    private fun harness() = Harness(
        auth = FakeAuthRepository(listOf(signedIn(alice), signedIn(bob), reauth(carol)), alice),
    )

    /** AC-10: AuthRepository order, the active marker (or guest), name/email/avatar; no name → "Google account". */
    @Test
    fun ac10AccountListFollowsRepository() = runTest {
        val h = harness().start(this)
        val rows = h.state.accounts.accounts
        assertEquals(listOf("acc-alice", "acc-bob", "acc-carol"), rows.map { it.id })
        assertEquals(listOf(true, false, false), rows.map { it.active })
        assertFalse(h.state.accounts.guestActive)
        assertEquals("Alice Example", rows[0].displayName)
        assertEquals("alice@example.com", rows[0].email)
        assertEquals("https://yt3.ggpht.com/acc-alice-l", rows[0].avatarUrl)
        assertNull(rows[1].displayName)
        assertEquals(listOf(false, false, true), rows.map { it.reauthRequired })
        h.vm.switchToGuest()
        advanceUntilIdle()
        assertTrue(h.state.accounts.guestActive)
        assertTrue(h.state.accounts.accounts.none { it.active })
    }

    /** AC-11: selecting a SignedIn non-active account switches; guest; a Failure shows AccountError. */
    @Test
    fun ac11SwitchAccounts() = runTest {
        val h = harness().start(this)
        h.vm.switchTo("acc-bob")
        advanceUntilIdle()
        assertEquals(listOf("switchTo:acc-bob"), h.auth.calls)
        assertEquals("acc-bob", h.state.accounts.accounts.single { it.active }.id)
        h.vm.switchTo("acc-bob")
        advanceUntilIdle()
        assertEquals(1, h.auth.calls.size, "the active account is not switched to again")
        h.vm.switchToGuest()
        advanceUntilIdle()
        assertEquals("guest", h.auth.calls.last())
        h.auth.switchResult = failure
        h.vm.switchTo("acc-alice")
        advanceUntilIdle()
        assertEquals(SettingsMessage.AccountError, h.state.message)
        assertTrue(h.state.accounts.guestActive)
        assertEquals(3, h.state.accounts.accounts.size)
    }

    /** AC-12: a ReauthRequired account emits SignInRoute on "Sign in again" and cannot be switched to. */
    @Test
    fun ac12ReauthRequiredAccount() = runTest {
        val h = harness().start(this)
        h.vm.switchTo("acc-carol")
        advanceUntilIdle()
        assertTrue(h.auth.calls.isEmpty())
        h.vm.reauthenticate("acc-carol")
        h.vm.reauthenticate("acc-bob")
        advanceUntilIdle()
        assertEquals(listOf<Any>(SignInRoute), h.navigation)
    }

    /** AC-13: sign-out needs confirm(); signing out the active account leaves guest, nothing else is selected. */
    @Test
    fun ac13SignOutNeedsConfirmation() = runTest {
        val h = harness().start(this)
        h.vm.requestSignOut("acc-alice")
        advanceUntilIdle()
        assertEquals(Confirmation.SignOut("acc-alice"), h.state.confirmation)
        h.vm.dismissConfirmation()
        advanceUntilIdle()
        assertTrue(h.auth.calls.isEmpty())
        h.vm.requestSignOut("acc-alice")
        h.vm.confirm()
        advanceUntilIdle()
        assertEquals(listOf("signOut:acc-alice"), h.auth.calls)
        assertTrue(h.state.accounts.guestActive)
        assertEquals(listOf("acc-bob", "acc-carol"), h.state.accounts.accounts.map { it.id })
        h.auth.signOutResult = failure
        h.vm.requestSignOut("acc-bob")
        h.vm.confirm()
        advanceUntilIdle()
        assertEquals(SettingsMessage.AccountError, h.state.message)
    }

    /** AC-14: "Add account" emits SignInRoute; disabled without secure storage or with 10 accounts. */
    @Test
    fun ac14AddAccount() = runTest {
        val h = harness().start(this)
        assertTrue(h.state.accounts.canAddAccount)
        h.vm.addAccount()
        advanceUntilIdle()
        assertEquals(listOf<Any>(SignInRoute), h.navigation)

        val full = Harness(auth = FakeAuthRepository((1..10).map { signedIn(account("acc-$it")) })).start(this)
        assertFalse(full.state.accounts.canAddAccount)
        assertFalse(full.state.accounts.secureStorageUnavailable)
        full.vm.addAccount()
        advanceUntilIdle()
        assertTrue(full.navigation.isEmpty())

        val noStorage = Harness(auth = FakeAuthRepository(secureStorage = false)).start(this)
        assertFalse(noStorage.state.accounts.canAddAccount)
        assertTrue(noStorage.state.accounts.secureStorageUnavailable)
        noStorage.vm.addAccount()
        advanceUntilIdle()
        assertTrue(noStorage.navigation.isEmpty())
    }

    /** AC-15: failures are logged without identifiers (the class-wide check runs in [tearDown]). */
    @Test
    fun ac15FailuresLogNoIdentifiers() = runTest {
        val h = harness().start(this)
        h.auth.switchResult = failure
        h.auth.signOutResult = failure
        h.vm.switchTo("acc-bob")
        h.vm.requestSignOut("acc-alice")
        h.vm.confirm()
        advanceUntilIdle()
        assertTrue(logs.entries.size >= 2)
        assertFalse("acc-" in h.state.accounts.accounts.first().toString())
    }
}
