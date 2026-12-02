package tv.telvy.data.updater

import kotlinx.coroutines.test.runTest
import okio.FileSystem
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowStatFs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * AC-16 storage check with the production free-space default on Android: it must use `StatFs` (0.1.0 crashed with
 * `SecurityException: getFileStore` on "Download and install", because Android's NIO has no `FileStore`).
 */
@RunWith(RobolectricTestRunner::class)
class AndroidFreeSpaceTest {
    private val h = UpdaterHarness()

    // Built without `freeSpace`, so the production default is under test.
    private val service = DefaultUpdateService(
        httpClientProvider = lazyOf(h.client),
        settingsProvider = lazyOf(h.settings),
        installedApp = h.installedApp,
        archiveInspector = h.inspector,
        osSignatureVerifier = NotApplicableOsSignatureVerifier,
        installer = h.installer,
        selector = AndroidArtifactSelector,
        downloadDir = h.downloadDir,
        clock = h.clock,
        dispatchers = TestDispatchers,
        publicKeys = listOf(h.key.publicKey),
        location = ManifestLocation.Production,
        language = { "en" },
    )

    @After
    fun cleanUp() {
        FileSystem.SYSTEM.deleteRecursively(h.downloadDir)
    }

    @Test
    fun ac16DefaultFreeSpaceReadsStatFs() = runTest {
        registerAvailableBytes(ApkBody.size + DefaultUpdateService.StorageReserveBytes - 1)
        service.check(userInitiated = true)
        service.download()
        assertEquals(UpdateState.Failed(UpdateError.InsufficientStorage), service.state.value)
        assertEquals(emptyList(), h.artifactRequests())
    }

    @Test
    fun ac16DefaultFreeSpaceAllowsDownload() = runTest {
        registerAvailableBytes(ApkBody.size + DefaultUpdateService.StorageReserveBytes + BlockSize)
        service.check(userInitiated = true)
        service.download()
        assertIs<UpdateState.ReadyToInstall>(service.state.value)
    }

    private fun registerAvailableBytes(bytes: Long) {
        val blocks = ((bytes + BlockSize - 1) / BlockSize).toInt()
        val available = (bytes / BlockSize).toInt()
        ShadowStatFs.registerStats(h.downloadDir.toString(), blocks + 1, available, available)
    }

    private companion object {
        // ShadowStatFs.BLOCK_SIZE
        const val BlockSize = 4096L
    }
}
