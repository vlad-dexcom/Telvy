package tv.telvy.core.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** AC-8: Pager semantics. */
@OptIn(ExperimentalCoroutinesApi::class)
class PagerTest {
    private val error = AppError.Network("offline")

    /** Scripted loader: each call takes the next gate for the cursor; tests complete gates to finish loads. */
    private class Loader {
        val cursors = mutableListOf<Int?>()
        val gates = mutableListOf<CompletableDeferred<AppResult<PageResult<String, Int>>>>()

        suspend fun load(cursor: Int?): AppResult<PageResult<String, Int>> {
            cursors += cursor
            val gate = CompletableDeferred<AppResult<PageResult<String, Int>>>()
            gates += gate
            return gate.await()
        }

        fun complete(items: List<String>, next: Int?) =
            gates.last().complete(AppResult.Success(PageResult(items, next)))
    }

    private fun TestScope.pager(loader: Loader, scope: CoroutineScope = backgroundScope) =
        Pager<String, Int>(scope, key = { it }, load = loader::load)

    @Test
    fun ac8SequentialPagesAndEndReached() = runTest(UnconfinedTestDispatcher()) {
        val loader = Loader()
        val pager = pager(loader)
        assertTrue(pager.state.value.canLoadMore)
        pager.loadNext()
        assertTrue(pager.state.value.isLoading)
        loader.complete(listOf("a", "b"), next = 1)
        assertEquals(listOf("a", "b"), pager.state.value.items)
        pager.loadNext()
        loader.complete(listOf("c"), next = null)
        assertEquals(listOf("a", "b", "c"), pager.state.value.items)
        assertTrue(pager.state.value.endReached)
        assertFalse(pager.state.value.canLoadMore)
        pager.loadNext()
        assertEquals(listOf<Int?>(null, 1), loader.cursors)
    }

    @Test
    fun ac8LoadNextWhileLoadingIsIgnored() = runTest(UnconfinedTestDispatcher()) {
        val loader = Loader()
        val pager = pager(loader)
        pager.loadNext()
        pager.loadNext()
        pager.loadNext()
        assertEquals(1, loader.cursors.size)
    }

    @Test
    fun ac8ErrorKeepsItemsAndRetryRepeatsTheSameCursor() = runTest(UnconfinedTestDispatcher()) {
        val loader = Loader()
        val pager = pager(loader)
        pager.loadNext()
        loader.complete(listOf("a"), next = 7)
        pager.loadNext()
        loader.gates.last().complete(AppResult.Failure(error))
        assertEquals(listOf("a"), pager.state.value.items)
        assertEquals(error, pager.state.value.error)
        assertFalse(pager.state.value.canLoadMore)
        pager.loadNext() // ignored while an error is shown
        assertEquals(2, loader.cursors.size)
        pager.retry()
        assertNull(pager.state.value.error)
        loader.complete(listOf("b"), next = null)
        assertEquals(listOf<Int?>(null, 7, 7), loader.cursors)
        assertEquals(listOf("a", "b"), pager.state.value.items)
    }

    @Test
    fun ac8RefreshCancelsAndRestartsFromTheFirstPage() = runTest(UnconfinedTestDispatcher()) {
        val loader = Loader()
        val pager = pager(loader)
        pager.loadNext()
        loader.complete(listOf("a"), next = 1)
        pager.loadNext()
        val stale = loader.gates.last()
        pager.refresh()
        assertEquals(emptyList(), pager.state.value.items)
        stale.complete(AppResult.Success(PageResult(listOf("stale"), next = 2)))
        assertEquals(emptyList(), pager.state.value.items, "the cancelled load has no effect")
        loader.complete(listOf("x"), next = null)
        assertEquals(listOf<Int?>(null, 1, null), loader.cursors)
        assertTrue(pager.state.value.endReached)
        assertEquals(listOf("x"), pager.state.value.items)
        assertNull(pager.state.value.error)
    }

    @Test
    fun ac8DeduplicatesByKeyAcrossPages() = runTest(UnconfinedTestDispatcher()) {
        val loader = Loader()
        val pager = pager(loader)
        pager.loadNext()
        loader.complete(listOf("a", "b"), next = 1)
        pager.loadNext()
        loader.complete(listOf("b", "c", "a"), next = null)
        assertEquals(listOf("a", "b", "c"), pager.state.value.items)
    }

    @Test
    fun ac8CancellationIsNotAnError() = runTest(UnconfinedTestDispatcher()) {
        val pager = Pager<String, Int>(backgroundScope, key = { it }) { throw CancellationException("cancelled") }
        pager.loadNext()
        runCurrent()
        assertNull(pager.state.value.error)
        assertFalse(pager.state.value.isLoading)
    }
}
