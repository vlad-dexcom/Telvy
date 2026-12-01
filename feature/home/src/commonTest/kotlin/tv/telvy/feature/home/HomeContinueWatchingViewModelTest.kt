package tv.telvy.feature.home

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.youtube.api.ContinueWatchingItem
import tv.telvy.data.youtube.api.ContinueWatchingSource
import tv.telvy.data.youtube.api.ContinueWatchingState
import tv.telvy.data.youtube.api.HistoryRemoval
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.TrendingCategory.Live
import tv.telvy.data.youtube.api.TrendingCategory.Music
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import tv.telvy.data.youtube.testing.FakeContinueWatchingSource
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** continue-watching PR-C2: HomeViewModel's Continue watching row and removal flow (AC-13, AC-14, AC-15, AC-27). */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions") // One test per acceptance-criterion aspect.
class HomeContinueWatchingViewModelTest {
    private val source = TrendingSource().apply {
        first[Live] = page(1..3, "l")
        first[Music] = page(1..3, "m")
    }
    private val auth = TestAuthRepository(accounts = listOf(accountA, accountB), active = accountA)
    private val youtube = FakeAuthenticatedYouTube().apply {
        homeFeedResults = mapOf(
            HomeTopic.ForYou to feed(shelf("Recommended", 1..3, "a")),
            HomeTopic.Music to feed(shelf("Music", 1..3, "mu")),
        )
    }
    private val rows = FakeContinueWatchingSource()

    private val logs = RecordingLogSink()
    private var previousSink: LogSink = Log.sink
    private var previousLevel = Log.minLevel

    @BeforeTest
    fun installSink() {
        previousSink = Log.sink
        previousLevel = Log.minLevel
        Log.sink = logs
        Log.minLevel = LogLevel.Verbose
    }

    @AfterTest
    fun tearDown() {
        Log.sink = previousSink
        Log.minLevel = previousLevel
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModel(
        continueWatching: suspend () -> ContinueWatchingSource = { rows },
    ): HomeViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return HomeViewModel(
            source,
            auth = { auth },
            youtube = { youtube },
            continueWatching = continueWatching,
            fallbackQuery = { null },
        )
    }

    private fun TestScope.record(vm: HomeViewModel): List<HomeUiState> {
        val seen = mutableListOf<HomeUiState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { seen += it } }
        return seen
    }

    private fun item(n: Int, removal: Boolean = true) = ContinueWatchingItem(
        video = video(n, "cw"),
        progress = WatchProgress(0.4f, (n * 10).seconds),
        removal = if (removal) HistoryRemoval("$SecretToken-$n") else null,
    )

    private fun ready(account: String?, vararg n: Int) = ContinueWatchingState.Ready(account, n.map { item(it) })

    private fun HomeViewModel.row() = state.value.continueWatching

    private fun HomeViewModel.rowIds() = row()?.items?.map { it.video.id }

    private fun ids(vararg n: Int) = n.map { video(it, "cw").id }

    // AC-13

    /** AC-13: a Ready of the current identity is the row, in source order, keyed by the identity generation. */
    @Test
    fun ac13ReadyOfCurrentIdentityIsTheRow() = runTest {
        rows.state.value = ready(accountA.id, 3, 1, 2)
        val vm = viewModel()
        advanceUntilIdle()
        val row = assertNotNull(vm.row())
        assertEquals(ids(3, 1, 2), vm.rowIds())
        assertTrue(row.key.matches(Regex("cw:i\\d+")), row.key)
        assertTrue(vm.state.value.continueWatchingSettled)
        assertEquals(listOf(ContinueWatchingSource.DEFAULT_LIMIT), rows.limits)
    }

    /** AC-13: empty Ready, Loading, Failed and a Ready of another identity → no row. */
    @Test
    fun ac13NoRowForEmptyLoadingFailedOrOtherIdentity() = runTest {
        val vm = viewModel()
        advanceUntilIdle()
        assertNull(vm.row())
        assertFalse(vm.state.value.continueWatchingSettled)
        rows.state.value = ready(accountA.id)
        advanceUntilIdle()
        assertNull(vm.row())
        assertTrue(vm.state.value.continueWatchingSettled)
        rows.state.value = ContinueWatchingState.Failed(accountA.id, AppError.Network("offline"))
        advanceUntilIdle()
        assertNull(vm.row())
        assertTrue(vm.state.value.continueWatchingSettled)
        rows.state.value = ready(accountB.id, 1)
        advanceUntilIdle()
        assertNull(vm.row())
        assertFalse(vm.state.value.continueWatchingSettled)
        rows.state.value = ready(null, 1)
        advanceUntilIdle()
        assertNull(vm.row())
    }

    /** AC-13: chip selection, refresh and the personal fallback keep the row and its key; refresh refreshes it once. */
    @Test
    fun ac13ChipRefreshAndFallbackKeepTheRow() = runTest {
        rows.state.value = ready(accountA.id, 1, 2)
        val vm = viewModel()
        advanceUntilIdle()
        val key = assertNotNull(vm.row()).key
        vm.selectChip(HomeChipUi.Topic(HomeTopic.Music))
        advanceUntilIdle()
        assertEquals(key, vm.row()?.key)
        assertEquals(ids(1, 2), vm.rowIds())
        vm.refresh()
        advanceUntilIdle()
        assertEquals(1, rows.refreshes)
        assertEquals(key, vm.row()?.key)
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to failure(AppError.Network("offline")))
        vm.selectChip(HomeChipUi.ForYou)
        advanceUntilIdle()
        assertEquals(HomeNotice.PersonalUnavailable, vm.state.value.notice)
        assertEquals(key, vm.row()?.key)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(2, rows.refreshes)
    }

    /** AC-13: a guest's row (accountId null); no source → no row, but initial focus need not wait for it. */
    @Test
    fun ac13GuestRowAndMissingSource() = runTest {
        auth.activeAccount.value = null
        rows.state.value = ready(null, 2)
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(ids(2), vm.rowIds())

        val none = viewModel(continueWatching = { error("database $EmailA") })
        advanceUntilIdle()
        assertNull(none.row())
        assertTrue(none.state.value.continueWatchingSettled)
        assertTrue(logs.entries.any { it.message == "continue watching unavailable: IllegalStateException" })
    }

    // AC-14

    /**
     * AC-14: on a switch and on sign-out, the emission that drops the previous account's `personal` also drops the
     * row and the prompt; B's row gets a new key.
     */
    @Test
    fun ac14IdentityChangeClearsRowAndPromptInTheSameEmission() = runTest {
        rows.state.value = ready(accountA.id, 1, 2)
        val vm = viewModel()
        advanceUntilIdle()
        val keyA = assertNotNull(vm.row()).key
        val personalA = vm.state.value.personal
        vm.requestRemoval(video(1, "cw").id)
        advanceUntilIdle()
        assertNotNull(vm.state.value.removalPrompt)
        val seen = record(vm)
        val before = seen.size
        auth.switchTo(accountB.id)
        runCurrent()
        val afterSwitch = seen.drop(before)
        assertTrue(afterSwitch.isNotEmpty())
        afterSwitch.forEach { state ->
            assertTrue(state.personal != personalA, "A's feed after the switch")
            assertNull(state.continueWatching)
            assertNull(state.removalPrompt)
        }
        rows.state.value = ready(accountB.id, 5)
        advanceUntilIdle()
        assertEquals(ids(5), vm.rowIds())
        assertTrue(keyA != vm.row()?.key)

        vm.requestRemoval(video(5, "cw").id)
        advanceUntilIdle()
        val beforeSignOut = seen.size
        auth.signOut(accountB.id)
        runCurrent()
        seen.drop(beforeSignOut).forEach { state ->
            assertNull(state.personal)
            assertNull(state.continueWatching)
            assertNull(state.removalPrompt)
        }
    }

    /** AC-14: a removal of A released after the switch to B (Success or Failure) changes nothing for B. */
    @Test
    fun ac14RemovalOfThePreviousIdentityIsDiscarded() = runTest {
        for (result in listOf<AppResult<Unit>>(AppResult.Success(Unit), AppResult.Failure(AppError.Network("x")))) {
            auth.activeAccount.value = accountA
            rows.state.value = ready(accountA.id, 1, 2)
            val gate = CompletableDeferred<Unit>()
            rows.removeGate = gate
            rows.removeResult = result
            val vm = viewModel()
            advanceUntilIdle()
            vm.requestRemoval(video(1, "cw").id)
            advanceUntilIdle()
            vm.confirmRemoval()
            advanceUntilIdle()
            assertEquals(true, vm.state.value.removalPrompt?.inProgress)

            auth.activeAccount.value = accountB
            rows.state.value = ready(accountB.id, 1, 3)
            advanceUntilIdle()
            val before = vm.state.value
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(before, vm.state.value, "result $result")
            assertNull(vm.state.value.removalPrompt)
            assertEquals(ids(1, 3), vm.rowIds())
            assertEquals(accountA.id, rows.removals.last().first)
        }
    }

    // AC-15

    /** AC-15: request → prompt per identity; confirm → inProgress → Success drops the item in the same emission. */
    @Test
    fun ac15ConfirmSuccessDropsTheItem() = runTest {
        rows.state.value = ready(accountA.id, 1, 2, 3)
        val gate = CompletableDeferred<Unit>()
        rows.removeGate = gate
        val vm = viewModel()
        advanceUntilIdle()
        vm.requestRemoval(video(2, "cw").id)
        advanceUntilIdle()
        val prompt = assertNotNull(vm.state.value.removalPrompt)
        assertTrue(prompt.signedIn)
        assertEquals(video(2, "cw").id, prompt.item.video.id)
        assertFalse(prompt.inProgress)
        val seen = record(vm)
        vm.confirmRemoval()
        advanceUntilIdle()
        assertEquals(true, vm.state.value.removalPrompt?.inProgress)
        vm.dismissRemoval()
        advanceUntilIdle()
        assertNotNull(vm.state.value.removalPrompt, "dismiss is ignored while in progress")
        vm.confirmRemoval()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, rows.removals.size)
        assertEquals(accountA.id to item(2), rows.removals.single())
        val done = seen.first { it.removalPrompt == null }
        assertEquals(ids(1, 3), done.continueWatching?.items?.map { it.video.id })
        assertEquals(ids(1, 3), vm.rowIds())
    }

    /** AC-15: Failure keeps the item and sets the error; the last item removed hides the row; guest prompts. */
    @Test
    fun ac15FailureKeepsTheItemAndLastRemovalHidesTheRow() = runTest {
        rows.state.value = ready(accountA.id, 1)
        rows.removeResult = AppResult.Failure(AppError.Network("offline"))
        val vm = viewModel()
        advanceUntilIdle()
        vm.requestRemoval(video(1, "cw").id)
        advanceUntilIdle()
        vm.confirmRemoval()
        advanceUntilIdle()
        val failed = assertNotNull(vm.state.value.removalPrompt)
        assertFalse(failed.inProgress)
        assertIs<AppError.Network>(failed.error)
        assertEquals(ids(1), vm.rowIds())

        rows.removeResult = AppResult.Success(Unit)
        vm.confirmRemoval()
        advanceUntilIdle()
        assertNull(vm.state.value.removalPrompt)
        assertNull(vm.row())

        auth.activeAccount.value = null
        rows.state.value = ready(null, 4)
        advanceUntilIdle()
        vm.requestRemoval(video(4, "cw").id)
        advanceUntilIdle()
        assertEquals(false, vm.state.value.removalPrompt?.signedIn)
        vm.dismissRemoval()
        advanceUntilIdle()
        assertNull(vm.state.value.removalPrompt)
    }

    /** AC-15: an ID not in the row opens nothing; a prompt whose item left the row still removes it. */
    @Test
    fun ac15UnknownIdAndVanishedItem() = runTest {
        rows.state.value = ready(accountA.id, 1, 2)
        val vm = viewModel()
        advanceUntilIdle()
        vm.requestRemoval(video(99, "cw").id)
        advanceUntilIdle()
        assertNull(vm.state.value.removalPrompt)
        vm.requestRemoval(video(2, "cw").id)
        advanceUntilIdle()
        rows.state.value = ready(accountA.id, 1)
        advanceUntilIdle()
        assertNotNull(vm.state.value.removalPrompt)
        vm.confirmRemoval()
        advanceUntilIdle()
        assertEquals(video(2, "cw").id, rows.removals.single().second.video.id)
        assertNull(vm.state.value.removalPrompt)
        assertEquals(ids(1), vm.rowIds())
    }

    // AC-27

    /** AC-27: logs and HomeUiState.toString() carry no title, ID, token or account data. */
    @Test
    fun ac27NoPrivateDataInLogsOrToString() = runTest {
        rows.state.value = ready(accountA.id, 1, 2)
        rows.removeResult = AppResult.Failure(AppError.Network("offline"))
        val vm = viewModel()
        advanceUntilIdle()
        vm.requestRemoval(video(1, "cw").id)
        advanceUntilIdle()
        val open = vm.state.value.toString()
        vm.confirmRemoval()
        advanceUntilIdle()
        val text = vm.state.value.toString()
        assertTrue("continueWatching=2" in text, text)
        assertTrue("removalPrompt=Network" in text, text)
        assertTrue("removalPrompt=open" in open, open)
        val private = listOf(SecretToken, accountA.id, EmailA, "cw1", "cw2", video(1, "cw").title)
        val all = logs.entries.map { it.message } + text + open + vm.row().toString()
        private.forEach { secret -> all.forEach { assertFalse(secret in it, "'$secret' in '$it'") } }
    }
}
