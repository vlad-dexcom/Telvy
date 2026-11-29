package tv.telvy.data.updater

import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * spec §3.1 `cancel()` / AC-15: the service is an app singleton, while its callers are screen-scoped ViewModels.
 * Cancelling the caller (leaving the screen) or calling cancel() must never leave it stuck in a busy state.
 */
class UpdateServiceCancellationTest {
    /** Stands in for a screen's viewModelScope. */
    private val caller = CoroutineScope(Job() + Dispatchers.Default)

    @AfterTest
    fun tearDown() {
        caller.coroutineContext[Job]?.cancel()
    }

    private suspend fun UpdaterHarness.awaitState(predicate: (UpdateState) -> Boolean) =
        withContext(Dispatchers.Default) { withTimeout(10_000) { service.state.first(predicate) } }

    private fun UpdaterHarness.stallArtifact(release: CompletableDeferred<Unit>) {
        overrides[apkArtifact().url] = {
            respond(
                caller.writer(Dispatchers.IO) {
                    channel.writeFully(ApkBody, 0, 1000)
                    channel.flush()
                    release.await()
                }.channel,
                HttpStatusCode.OK,
            )
        }
    }

    private val available = UpdateState.Available(ReleaseInfo(AppVersion(1, 3, 0), "Bug fixes", ApkBody.size.toLong()))

    /** AC-15: leaving the screen during Downloading deletes the partial file and returns to Available. */
    @Test
    fun ac15CallerCancelledDuringDownloadRestoresAvailable() = runTest {
        val h = UpdaterHarness()
        val stall = CompletableDeferred<Unit>()
        h.stallArtifact(stall)
        h.service.check(userInitiated = true)
        val job = caller.launch { h.service.download() }
        h.awaitState { it is UpdateState.Downloading && it.bytesRead > 0 }
        job.cancelAndJoin()
        stall.complete(Unit)
        assertEquals(available, h.service.state.value)
        assertTrue(h.files().isEmpty())
        // Usable again: a new download completes.
        h.overrides.clear()
        h.service.download()
        assertTrue(h.service.state.value is UpdateState.ReadyToInstall, "${h.service.state.value}")
    }

    /** Leaving the screen during Verifying (OS signature check) also restores Available and deletes the file. */
    @Test
    fun ac15CallerCancelledDuringVerifyingRestoresAvailable() = runTest {
        val h = UpdaterHarness()
        val gate = Gate().also { h.osVerifier.gate = it }
        h.service.check(userInitiated = true)
        val job = caller.launch { h.service.download() }
        withContext(Dispatchers.Default) { withTimeout(10_000) { gate.entered.await() } }
        assertTrue(h.service.state.value is UpdateState.Verifying)
        job.cancelAndJoin()
        assertEquals(available, h.service.state.value)
        assertTrue(h.files().isEmpty())
    }

    /** Leaving the screen during Checking, or cancel(), returns to Idle and a new check works. */
    @Test
    fun callerCancelledOrCancelDuringCheckRestoresIdle() = runTest {
        for (useCancel in listOf(false, true)) {
            val h = UpdaterHarness()
            val manifest = h.manifestBytes
            val stall = CompletableDeferred<Unit>()
            h.overrides[UpdateEndpoints.MANIFEST_URL] = {
                stall.await()
                respond(manifest)
            }
            val job = caller.launch { h.service.check(userInitiated = true) }
            h.awaitState { it == UpdateState.Checking }
            if (useCancel) {
                h.service.cancel()
                job.join()
            } else {
                job.cancelAndJoin()
            }
            assertEquals(UpdateState.Idle, h.service.state.value, "cancel()=$useCancel")
            h.overrides.clear()
            h.service.check(userInitiated = true)
            assertEquals(available, h.service.state.value)
        }
    }

    /** Leaving the screen while the installer waits for the user returns to ReadyToInstall with the file kept. */
    @Test
    fun callerCancelledDuringInstallRestoresReadyToInstall() = runTest {
        val h = UpdaterHarness()
        h.service.check(userInitiated = true)
        h.service.download()
        val ready = h.service.state.value
        assertTrue(ready is UpdateState.ReadyToInstall)
        val gate = Gate().also { h.installer.gate = it }
        val job = caller.launch { h.service.install() }
        withContext(Dispatchers.Default) { withTimeout(10_000) { gate.entered.await() } }
        assertEquals(UpdateState.Installing, h.service.state.value)
        job.cancelAndJoin()
        assertEquals(ready, h.service.state.value)
        assertEquals(1, h.files().size)
        h.installer.gate = null
        h.service.install()
        assertEquals(UpdateState.Installing, h.service.state.value)
    }
}
