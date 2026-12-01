@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.auth

import app.cash.turbine.test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.model.Account
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** account-switcher AC-1…AC-15, AC-29: [AccountSwitcherViewModel] on a fake repository, in virtual time. */
class AccountSwitcherViewModelTest {
    private val logs = RecordingLogSink()
    private var previousSink: LogSink = Log.sink
    private var previousLevel = Log.minLevel

    @BeforeTest
    fun setUp() {
        previousSink = Log.sink
        previousLevel = Log.minLevel
        Log.sink = logs
        Log.minLevel = LogLevel.Verbose
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        Log.sink = previousSink
        Log.minLevel = previousLevel
        // AC-14: no log line of any test contains an account ID, name, e-mail or avatar URL.
        assertNoIdentity(logs.entries.map { it.message })
    }

    private class Dispatchers3(override val main: CoroutineDispatcher, override val io: CoroutineDispatcher) :
        DispatcherProvider {
        override val default: CoroutineDispatcher get() = main
    }

    private fun TestScope.switcher(
        auth: AuthRepository,
        ioCheck: (CoroutineDispatcher?) -> Unit = {},
    ): Pair<AccountSwitcherViewModel, CoroutineDispatcher> {
        val main = StandardTestDispatcher(testScheduler, name = "main")
        val io = StandardTestDispatcher(testScheduler, name = "io")
        Dispatchers.setMain(main)
        val vm = AccountSwitcherViewModel(
            auth = {
                ioCheck(currentCoroutineContext()[ContinuationInterceptor] as? CoroutineDispatcher)
                auth
            },
            dispatchers = Dispatchers3(main, io),
        )
        runCurrent()
        return vm to io
    }

    private fun TestScope.vm(auth: AuthRepository) = switcher(auth).first

    private fun abc() = SwitcherAuth(
        accounts = listOf(signedIn(accountA), signedIn(accountB), reauth(accountC)),
        active = accountA,
    )

    /** Past the guard after a completed switch. */
    private fun TestScope.pastGuard() {
        advanceTimeBy(AccountSwitcherViewModel.CYCLE_GUARD)
        runCurrent()
    }

    @Test
    fun ac1LoadingShowsLoadingAndCycleDoesNothing() = runTest {
        val auth = SwitcherAuth(load = AuthLoadState.Loading)
        val vm = vm(auth)
        assertEquals(AccountEntryState.Loading, vm.entry.value)
        assertTrue(vm.picker.value.loading)
        vm.events.test {
            vm.cycle()
            runCurrent()
            expectNoEvents()
        }
        assertEquals(emptyList(), auth.calls)
    }

    @Test
    fun ac2MapsAccountsAndActiveIdentity() = runTest {
        val auth = abc()
        val vm = vm(auth)
        val picker = vm.picker.value
        assertEquals(listOf(accountA.id, accountB.id, accountC.id), picker.rows.map { it.id })
        assertEquals(listOf(true, false, false), picker.rows.map { it.active })
        assertEquals(listOf(false, false, true), picker.rows.map { it.reauthRequired })
        assertEquals(listOf(accountA.email, accountB.email, accountC.email), picker.rows.map { it.email })
        assertFalse(picker.guestActive)
        assertFalse(picker.loading)
        assertEquals(AccountEntryState.SignedIn(accountA.displayName, AvatarA), vm.entry.value)

        auth.activeAccount.value = null
        runCurrent()
        assertEquals(AccountEntryState.Guest, vm.entry.value)
        assertTrue(vm.picker.value.guestActive)
    }

    @Test
    fun ac3CycleOrderSkipsReauthAndWraps() = runTest {
        val auth = abc()
        val vm = vm(auth)
        vm.cycle()
        runCurrent()
        assertEquals(listOf("switchTo:${accountB.id}"), auth.calls)
        pastGuard()
        vm.cycle()
        runCurrent()
        assertEquals("switchToGuest", auth.calls.last())
        pastGuard()
        vm.cycle()
        runCurrent()
        assertEquals("switchTo:${accountA.id}", auth.calls.last())
        assertEquals(3, auth.calls.size)
        assertTrue(auth.calls.none { accountC.id in it })

        val single = SwitcherAuth(accounts = listOf(signedIn(accountA)), active = accountA)
        val one = vm(single)
        repeat(3) {
            one.cycle()
            runCurrent()
            pastGuard()
        }
        assertEquals(listOf("switchToGuest", "switchTo:${accountA.id}", "switchToGuest"), single.calls)
    }

    @Test
    fun ac4CycleWithoutSignedInAccountOpensPicker() = runTest {
        listOf(
            SwitcherAuth(),
            SwitcherAuth(accounts = listOf(reauth(accountC))),
            SwitcherAuth(load = AuthLoadState.StorageUnavailable),
        ).forEach { auth ->
            val vm = vm(auth)
            vm.events.test {
                vm.cycle()
                runCurrent()
                assertEquals(AccountSwitcherEvent.OpenPicker, awaitItem())
            }
            assertEquals(emptyList(), auth.calls)
        }
    }

    @Test
    fun ac5NoticeAfterEverySwitch() = runTest {
        val auth = abc()
        val vm = vm(auth)
        vm.cycle()
        runCurrent()
        assertEquals(SwitchNotice.Switched(accountB.displayName), vm.notice.value)
        advanceTimeBy(2_000)
        runCurrent()
        vm.cycle()
        runCurrent()
        assertEquals(SwitchNotice.SwitchedToGuest, vm.notice.value)
        // The second notice restarted the 3 s: still shown 2.9 s after it, gone at 3 s.
        advanceTimeBy(2_900)
        runCurrent()
        assertEquals(SwitchNotice.SwitchedToGuest, vm.notice.value)
        advanceTimeBy(100)
        runCurrent()
        assertNull(vm.notice.value)

        // A failed cycle switch: Failed, identity and entry unchanged.
        auth.fail = true
        vm.cycle()
        runCurrent()
        assertEquals(SwitchNotice.Failed, vm.notice.value)
        assertNull(auth.activeAccount.value)
        assertEquals(AccountEntryState.Guest, vm.entry.value)
        auth.fail = false

        // A picker switch shows the same notice.
        pastGuard()
        vm.select(accountB.id)
        runCurrent()
        assertEquals(SwitchNotice.Switched(accountB.displayName), vm.notice.value)
    }

    @Test
    fun ac6SingleFlightAndGuard() = runTest {
        val auth = abc()
        val gate = CompletableDeferred<Unit>()
        auth.gate = gate
        val vm = vm(auth)
        vm.cycle()
        runCurrent()
        assertTrue(vm.picker.value.switching)
        vm.cycle()
        vm.select(accountB.id)
        vm.selectGuest()
        runCurrent()
        assertEquals(1, auth.calls.size)

        gate.complete(Unit)
        runCurrent()
        assertFalse(vm.picker.value.switching)
        advanceTimeBy(999)
        runCurrent()
        vm.cycle()
        runCurrent()
        assertEquals(1, auth.calls.size, "inside the guard: ignored")
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, auth.calls.size, "ignored, not queued")
        vm.cycle()
        runCurrent()
        assertEquals(listOf("switchTo:${accountB.id}", "switchToGuest"), auth.calls)
    }

    @Test
    fun ac7PickerSelect() = runTest {
        val auth = abc()
        val vm = vm(auth)
        vm.events.test {
            vm.select(accountA.id)
            runCurrent()
            assertEquals(AccountSwitcherEvent.ClosePicker, awaitItem())
            assertEquals(emptyList(), auth.calls)
            vm.select(accountB.id)
            runCurrent()
            assertEquals(AccountSwitcherEvent.ClosePicker, awaitItem())
            assertEquals(listOf("switchTo:${accountB.id}"), auth.calls)
        }
    }

    @Test
    fun ac8SelectGuest() = runTest {
        val auth = abc()
        val vm = vm(auth)
        vm.events.test {
            vm.selectGuest()
            runCurrent()
            assertEquals(AccountSwitcherEvent.ClosePicker, awaitItem())
            assertEquals(listOf("switchToGuest"), auth.calls)
            pastGuard()
            vm.selectGuest()
            runCurrent()
            assertEquals(AccountSwitcherEvent.ClosePicker, awaitItem())
            assertEquals(1, auth.calls.size)
        }
    }

    @Test
    fun ac9ReauthRowOpensSignIn() = runTest {
        val auth = abc()
        val vm = vm(auth)
        vm.events.test {
            vm.select(accountC.id)
            runCurrent()
            assertEquals(AccountSwitcherEvent.OpenSignIn, awaitItem())
        }
        assertEquals(emptyList(), auth.calls)
    }

    @Test
    fun ac10PickerFailureKeepsPickerOpen() = runTest {
        val auth = abc().apply { fail = true }
        val vm = vm(auth)
        val rows = vm.picker.value.rows
        val entry = vm.entry.value
        vm.events.test {
            vm.select(accountB.id)
            runCurrent()
            expectNoEvents()
        }
        assertTrue(vm.picker.value.error)
        assertEquals(rows, vm.picker.value.rows)
        assertEquals(entry, vm.entry.value)
        vm.onPickerShown()
        runCurrent()
        assertFalse(vm.picker.value.error)
    }

    @Test
    fun ac11AddAccountOnlyWhenAllowed() = runTest {
        val ten = (0 until AuthRepository.MAX_ACCOUNTS).map {
            signedIn(Account("gaia-$it", "N$it", null, emptyList()))
        }
        val full = SwitcherAuth(accounts = ten)
        val noStorage = abc().apply { secureStorageAvailable = false }
        listOf(full, noStorage).forEach { auth ->
            val vm = vm(auth)
            assertFalse(vm.picker.value.canAddAccount)
            vm.events.test {
                vm.addAccount()
                runCurrent()
                expectNoEvents()
            }
        }
        assertTrue(vm(noStorage).picker.value.storageUnavailable)

        val vm = vm(abc())
        assertTrue(vm.picker.value.canAddAccount)
        vm.events.test {
            vm.addAccount()
            assertEquals(AccountSwitcherEvent.OpenSignIn, awaitItem())
        }
    }

    @Test
    fun ac12ManageAccounts() = runTest {
        val vm = vm(abc())
        vm.events.test {
            vm.manageAccounts()
            assertEquals(AccountSwitcherEvent.OpenAccountSettings, awaitItem())
        }
    }

    @Test
    fun ac13StorageUnavailable() = runTest {
        val vm = vm(SwitcherAuth(load = AuthLoadState.StorageUnavailable))
        assertEquals(AccountEntryState.Guest, vm.entry.value)
        val picker = vm.picker.value
        assertEquals(emptyList(), picker.rows)
        assertTrue(picker.storageUnavailable)
        assertFalse(picker.canAddAccount)
    }

    @Test
    fun ac14ToStringsHoldNoIdentity() = runTest {
        val auth = abc()
        val vm = vm(auth)
        vm.cycle()
        runCurrent()
        assertNoIdentity(
            listOf(
                vm.entry.value.toString(),
                vm.picker.value.toString(),
                vm.picker.value.rows.toString(),
                vm.notice.value.toString(),
                AccountEntryState.SignedIn(accountA.displayName, AvatarA).toString(),
            ),
        )
    }

    @Test
    fun ac15AvatarsOnlyFromYouTubeHosts() = runTest {
        val rejected = listOf(
            "https://dearrow-thumb.ajay.app/api/v1/getThumbnail?videoID=x",
            "http://yt3.ggpht.com/a",
            "https://yt3.ggpht.com.evil.example/a",
            "https://142.250.1.1/a",
        )
        rejected.forEach { url ->
            val account = accountA.copy(avatar = listOf(Thumbnail(url, 88, 88)))
            val vm = vm(SwitcherAuth(accounts = listOf(signedIn(account)), active = account))
            assertEquals(AccountEntryState.SignedIn(account.displayName, null), vm.entry.value, url)
            assertNull(vm.picker.value.rows.single().avatarUrl, url)
        }
        val vm = vm(abc().apply { activeAccount.value = accountB })
        assertEquals(AvatarB, (vm.entry.value as AccountEntryState.SignedIn).avatarUrl)
        assertEquals(listOf(AvatarA, AvatarB, null), vm.picker.value.rows.map { it.avatarUrl })
    }

    @Test
    fun ac29RepositoryResolvedOnIo() = runTest {
        var resolvedOn: CoroutineDispatcher? = null
        val (vm, io) = switcher(abc()) { resolvedOn = it }
        assertSame(io, resolvedOn)
        assertTrue(vm.entry.value is AccountEntryState.SignedIn)
    }

    private fun assertNoIdentity(texts: List<String>) {
        val secrets = listOf(accountA, accountB, accountC).flatMap { listOfNotNull(it.id, it.displayName, it.email) } +
            listOf(AvatarA, AvatarB)
        texts.forEach { text -> secrets.forEach { assertFalse(it in text, "identity in: $text") } }
    }
}
