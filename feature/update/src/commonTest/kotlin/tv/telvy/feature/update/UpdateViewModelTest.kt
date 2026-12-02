@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogSink
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.update_error_unverified
import tv.telvy.data.updater.OsSignatureStatus
import tv.telvy.data.updater.UpdateError
import tv.telvy.data.updater.UpdateState
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class UpdateViewModelTest {
    private val service = FakeUpdateService()
    private val defaultLogSink = Log.sink

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        // android.util.Log is not available in host tests.
        Log.sink = LogSink { _, _, _, _ -> }
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        Log.sink = defaultLogSink
    }

    /** AC-31: the ViewModel mirrors every service state of a full happy path and forwards each action. */
    @Test
    fun ac31MirrorsServiceStatesThroughHappyPath() = runTest {
        val viewModel = UpdateViewModel(service)
        val path = listOf(
            UpdateState.Idle,
            UpdateState.Checking,
            UpdateState.Available(sampleRelease),
            UpdateState.Downloading(sampleRelease, bytesRead = 1024),
            UpdateState.Verifying(sampleRelease),
            UpdateState.ReadyToInstall(sampleRelease, OsSignatureStatus.Verified),
            UpdateState.Installing,
        )
        path.forEach { state ->
            service.state.value = state
            assertEquals(state, viewModel.state.value)
            when (state) {
                UpdateState.Idle -> viewModel.check()
                is UpdateState.Available -> viewModel.download()
                is UpdateState.ReadyToInstall -> viewModel.install()
                else -> Unit
            }
        }
        assertEquals(listOf(true), service.checks)
        assertEquals(1, service.downloads)
        assertEquals(1, service.installs)
    }

    /** An unexpected exception from the service ends in Failed, never in a crash of viewModelScope. */
    @Test
    fun serviceExceptionsBecomeFailedInsteadOfCrashing() = runTest {
        val viewModel = UpdateViewModel(service)
        service.failure = SecurityException("storage")
        service.state.value = UpdateState.Available(sampleRelease)
        viewModel.download()
        assertEquals(UpdateState.Failed(UpdateError.Network), viewModel.state.value)

        service.state.value = UpdateState.ReadyToInstall(sampleRelease, OsSignatureStatus.NotApplicable)
        assertEquals(service.state.value, viewModel.state.value)
        viewModel.install()
        assertEquals(UpdateState.Failed(UpdateError.InstallFailed), viewModel.state.value)

        // Retry: the service state changes, so the ViewModel mirrors it again.
        service.failure = null
        viewModel.check()
        service.state.value = UpdateState.Checking
        assertEquals(UpdateState.Checking, viewModel.state.value)
        assertEquals(listOf(true), service.checks)
    }

    /** Collectors (the UI) see the Failed overlay too. */
    @Test
    fun collectorsSeeTheFailedOverlay() = runTest {
        val viewModel = UpdateViewModel(service)
        val seen = mutableListOf<UpdateState>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.toList(seen) }
        service.failure = IllegalStateException("boom")
        viewModel.check()
        assertEquals(listOf(UpdateState.Idle, UpdateState.Failed(UpdateError.Network)), seen)
        job.cancel()
    }

    /** AC-31: cancel() is forwarded to the service. */
    @Test
    fun ac31CancelIsForwarded() = runTest {
        val viewModel = UpdateViewModel(service)
        service.state.value = UpdateState.Downloading(sampleRelease, bytesRead = 10)
        viewModel.cancel()
        assertEquals(1, service.cancels)
    }

    /** AC-31 / AC-33: skip() skips the version of the current Available state and nothing otherwise. */
    @Test
    fun ac31SkipUsesTheAvailableVersion() = runTest {
        val viewModel = UpdateViewModel(service)
        viewModel.skip()
        assertEquals(emptyList(), service.skipped)
        service.state.value = UpdateState.Available(sampleRelease, fromAutoCheck = true)
        viewModel.skip()
        assertEquals(listOf(sampleRelease.version), service.skipped)
    }

    /** AC-34 (UI part): the automatic check runs at most once per ViewModel and is not user-initiated. */
    @Test
    fun ac34AutomaticCheckRunsOncePerViewModel() = runTest {
        val viewModel = UpdateViewModel(service)
        repeat(3) { viewModel.checkAutomatically() }
        assertEquals(listOf(false), service.checks)
    }

    /** AC-31: openInstallPermissionSettings() returns the service result (false → manual instructions). */
    @Test
    fun ac31OpenInstallPermissionSettingsReturnsServiceResult() {
        val viewModel = UpdateViewModel(service)
        service.permissionSettingsAvailable = false
        assertEquals(false, viewModel.openInstallPermissionSettings())
        assertEquals(1, service.permissionSettingsOpened)
    }

    /** AC-31: every UpdateError has a message; all security errors share the single "could not be verified" one. */
    @Test
    fun ac31EveryErrorMapsToAMessage() {
        val security = setOf(
            UpdateError.SignatureInvalid,
            UpdateError.HashMismatch,
            UpdateError.CertificateMismatch,
            UpdateError.OsSignatureInvalid,
            UpdateError.Downgrade,
            UpdateError.ManifestRollback,
            UpdateError.PackageMismatch,
            UpdateError.UntrustedHost,
        )
        UpdateError.entries.forEach { error ->
            if (error in security) {
                assertEquals(Res.string.update_error_unverified, error.message(), error.name)
            } else {
                assertNotEquals(Res.string.update_error_unverified, error.message(), error.name)
            }
        }
    }

    @Test
    fun formatsSizesAndProgress() {
        assertEquals("50.0", formatMegabytes(52_428_800))
        assertEquals("0.1", formatMegabytes(100_000))
        assertEquals(0.5f, downloadFraction(5, 10))
        assertEquals(0f, downloadFraction(5, 0))
        assertEquals(1f, downloadFraction(20, 10))
    }
}
