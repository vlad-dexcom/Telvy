@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppError
import tv.telvy.data.auth.AuthError
import tv.telvy.data.auth.DeviceFlowState
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class SignInViewModelTest {
    private val repository = FakeAuthRepository()

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModel(encoder: QrEncoder = fakeQr): SignInViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val clock = object : Clock {
            override fun now() = Instant.fromEpochMilliseconds(testScheduler.currentTime)
        }
        return SignInViewModel(repository, clock, encoder)
    }

    private fun TestScope.awaiting(expiresInSeconds: Int) = DeviceFlowState.AwaitingUser(
        userCode = "ABCD-EFGH",
        verificationUrl = "https://www.google.com/device",
        qrContent = "https://www.google.com/device?user_code=ABCD-EFGH",
        expiresAt = Instant.fromEpochMilliseconds(testScheduler.currentTime) + expiresInSeconds.seconds,
    )

    @Test
    fun ac35MapsFlowStates() = runTest {
        val vm = viewModel()
        assertEquals(SignInUiState.Loading, vm.state.value)
        vm.start()
        runCurrent()
        repository.emit(DeviceFlowState.RequestingCode)
        runCurrent()
        assertEquals(SignInUiState.Loading, vm.state.value)
        repository.emit(awaiting(90))
        runCurrent()
        val code = assertIs<SignInUiState.ShowCode>(vm.state.value)
        assertEquals("ABCD-EFGH", code.userCode)
        assertEquals("https://www.google.com/device", code.verificationUrl)
        assertEquals(21, code.qr.size)
        assertEquals(90.seconds, code.remaining)
        repository.finish(DeviceFlowState.SignedIn(sampleAccount))
        runCurrent()
        assertEquals(SignInUiState.Success(sampleAccount), vm.state.value)
    }

    @Test
    fun ac35ConnectionProblemKeepsTheCodeOnScreen() = runTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        val code = awaiting(90)
        repository.emit(code)
        runCurrent()
        assertEquals(false, assertIs<SignInUiState.ShowCode>(vm.state.value).connectionProblem)
        repository.emit(code.copy(connectionProblem = true))
        runCurrent()
        val problem = assertIs<SignInUiState.ShowCode>(vm.state.value)
        assertEquals(true, problem.connectionProblem)
        assertEquals("ABCD-EFGH", problem.userCode)
        repository.emit(code)
        runCurrent()
        assertEquals(false, assertIs<SignInUiState.ShowCode>(vm.state.value).connectionProblem)
    }

    @Test
    fun ac35MapsEveryError() = runTest {
        val cases = mapOf(
            AuthError.SecureStorageUnavailable to SignInErrorReason.StorageUnavailable,
            AuthError.TooManyAccounts to SignInErrorReason.TooManyAccounts,
            AuthError.CodeExpired to SignInErrorReason.Expired,
            AuthError.AccessDenied to SignInErrorReason.Denied,
            AuthError.ClientRejected to SignInErrorReason.ClientRejected,
            AuthError.Network(AppError.Network("offline")) to SignInErrorReason.Network,
            AuthError.Protocol("bad") to SignInErrorReason.Unknown,
        )
        assertEquals(SignInErrorReason.entries.toSet(), cases.values.toSet())
        val vm = viewModel()
        cases.forEach { (error, reason) ->
            vm.retry()
            runCurrent()
            repository.finish(DeviceFlowState.Failed(error))
            runCurrent()
            assertEquals(SignInUiState.Error(reason), vm.state.value)
        }
    }

    @Test
    fun ac35CountdownTicksEverySecondAndStopsAtZero() = runTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        repository.emit(awaiting(3))
        runCurrent()
        val seen = mutableListOf(assertIs<SignInUiState.ShowCode>(vm.state.value).remaining)
        repeat(5) {
            advanceTimeBy(1.seconds)
            runCurrent()
            seen += assertIs<SignInUiState.ShowCode>(vm.state.value).remaining
        }
        assertEquals(listOf(3, 2, 1, 0, 0, 0).map { it.seconds }, seen)
    }

    @Test
    fun ac35StartIsIdempotentRetryStartsNewFlowCancelStops() = runTest {
        val vm = viewModel()
        vm.start()
        vm.start()
        runCurrent()
        assertEquals(1, repository.sessions.size)

        repository.emit(awaiting(60))
        runCurrent()
        vm.retry()
        runCurrent()
        assertEquals(2, repository.sessions.size)
        assertEquals(1, repository.cancelled)
        assertEquals(SignInUiState.Loading, vm.state.value)

        vm.cancel()
        runCurrent()
        assertEquals(2, repository.cancelled)
        repository.emit(DeviceFlowState.SignedIn(sampleAccount))
        runCurrent()
        assertEquals(SignInUiState.Loading, vm.state.value, "no further emissions are consumed")
    }

    @Test
    fun ac35OnlyRetryRestartsAfterATerminalState() = runTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        repository.finish(DeviceFlowState.Failed(AuthError.CodeExpired))
        runCurrent()
        vm.start() // e.g. the screen re-entering composition
        runCurrent()
        assertEquals(1, repository.sessions.size)
        assertEquals(SignInUiState.Error(SignInErrorReason.Expired), vm.state.value)
        vm.retry()
        runCurrent()
        assertEquals(2, repository.sessions.size)
    }

    @Test
    fun ac39SuccessIsHandedOutOnce() = runTest {
        val vm = viewModel()
        vm.start()
        runCurrent()
        assertEquals(null, vm.takeSuccess())
        repository.finish(DeviceFlowState.SignedIn(sampleAccount))
        runCurrent()
        assertEquals(sampleAccount, vm.takeSuccess())
        assertEquals(null, vm.takeSuccess())
        vm.start()
        runCurrent()
        assertEquals(SignInUiState.Success(sampleAccount), vm.state.value)
        assertEquals(1, repository.sessions.size)
    }

    @Test
    fun ac35UnencodableQrContentFallsBackToTheVerificationUrl() = runTest {
        val encoded = mutableListOf<String>()
        val vm = viewModel { text ->
            encoded += text
            require(text.length < 40) { "too long: $text" }
            fakeQr.encode(text)
        }
        vm.start()
        runCurrent()
        repository.emit(awaiting(60))
        runCurrent()
        assertIs<SignInUiState.ShowCode>(vm.state.value)
        assertEquals(
            listOf("https://www.google.com/device?user_code=ABCD-EFGH", "https://www.google.com/device"),
            encoded,
        )
    }

    @Test
    fun ac35UnexpectedFailuresBecomeUnknownWithoutCrashing() = runTest {
        val vm = viewModel { error("cannot encode ABCD-EFGH") }
        vm.start()
        runCurrent()
        repository.emit(awaiting(60))
        runCurrent()
        assertEquals(SignInUiState.Error(SignInErrorReason.Unknown), vm.state.value)
        assertEquals(1, repository.cancelled, "polling stopped")

        vm.retry()
        runCurrent()
        repository.fail(IllegalStateException("Fail to parse url: https://x?user_code=ABCD-EFGH"))
        runCurrent()
        assertEquals(SignInUiState.Error(SignInErrorReason.Unknown), vm.state.value)
    }

    @Test
    fun ac35RemainingIsFormattedAsMinutesSeconds() {
        assertEquals("4:05", formatRemaining(245.seconds))
        assertEquals("0:00", formatRemaining((-3).seconds))
        assertEquals("30:00", formatRemaining(1800.seconds))
    }
}
