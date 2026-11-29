package tv.telvy.core.common

import kotlinx.coroutines.test.runTest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class AppResultTest {
    @Test
    fun ac1_appResultOfReturnsSuccessForValue() = runTest {
        assertEquals(AppResult.Success(42), appResultOf { 42 })
    }

    @Test
    fun ac1_appResultOfReturnsFailureForException() = runTest {
        val error = IllegalStateException("boom")
        val result = appResultOf<Int> { throw error }
        val failure = assertIs<AppResult.Failure>(result)
        assertEquals(AppError.Unknown("boom", error), failure.error)
    }

    @Test
    fun ac1_appResultOfUsesCustomErrorMapping() = runTest {
        val result = appResultOf<Int>(mapError = { AppError.Storage("disk") }) { error("x") }
        assertEquals(AppResult.Failure(AppError.Storage("disk")), result)
    }

    @Test
    fun ac1_appResultOfRethrowsCancellation() = runTest {
        assertFailsWith<CancellationException> { appResultOf<Int> { throw CancellationException("cancelled") } }
    }

    @Test
    fun mapFlatMapAndGetOrNull() {
        val success: AppResult<Int> = AppResult.Success(2)
        val failure: AppResult<Int> = AppResult.Failure(AppError.Http(404, "not found"))
        assertEquals(AppResult.Success(4), success.map { it * 2 })
        assertEquals<Any>(failure, failure.map { it * 2 })
        assertEquals(AppResult.Success("2"), success.flatMap { AppResult.Success(it.toString()) })
        assertEquals<Any>(failure, failure.flatMap { AppResult.Success(it.toString()) })
        assertEquals(2, success.getOrNull())
        assertNull(failure.getOrNull())
    }
}
