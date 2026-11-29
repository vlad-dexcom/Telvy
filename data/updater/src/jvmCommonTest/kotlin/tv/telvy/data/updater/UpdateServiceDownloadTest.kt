package tv.telvy.data.updater

import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import tv.telvy.core.common.AppError
import tv.telvy.core.common.UnavailableReason
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Suppress("TooManyFunctions") // One test per acceptance criterion.
class UpdateServiceDownloadTest {
    private val release = ReleaseInfo(AppVersion(1, 3, 0), "Bug fixes", ApkBody.size.toLong())

    private suspend fun UpdaterHarness.checkAndDownload() {
        service.check(userInitiated = true)
        service.download()
    }

    private fun UpdaterHarness.assertDiscarded(error: UpdateError) {
        assertEquals(UpdateState.Failed(error), service.state.value)
        assertTrue(files().isEmpty(), "files left: ${files()}")
        assertFalse("install" in log.calls)
    }

    /** AC-18: chain order fetch manifest → fetch signature → (verify) → select → download → inspect/OS → install. */
    @Test
    fun ac18ChainOrder() = runTest {
        val h = UpdaterHarness()
        h.checkAndDownload()
        assertEquals(UpdateState.ReadyToInstall(release, OsSignatureStatus.NotApplicable), h.service.state.value)
        h.service.install()
        assertEquals(UpdateState.Installing, h.service.state.value)
        assertEquals(
            listOf("fetchManifest", "fetchSignature", "select", "download", "inspect", "osVerify", "install"),
            h.log.calls,
        )
    }

    /** AC-18: each failing step prevents all later calls. */
    @Test
    fun ac18EachFailingStepStopsTheChain() = runTest {
        val manifestFails = UpdaterHarness().apply {
            overrides[UpdateEndpoints.MANIFEST_URL] = { respond("", HttpStatusCode.NotFound) }
        }
        manifestFails.checkAndDownload()
        assertEquals(listOf<String>(), manifestFails.log.calls)
        assertEquals(UpdateState.Failed(UpdateError.Network), manifestFails.service.state.value)

        val signatureFails = UpdaterHarness().apply {
            overrides[UpdateEndpoints.SIGNATURE_URL] = { respond("", HttpStatusCode.InternalServerError) }
        }
        signatureFails.checkAndDownload()
        assertEquals(listOf("fetchManifest"), signatureFails.log.calls)

        val verifyFails = UpdaterHarness().apply { signatureBytes = TestKey().signatureFile(manifestBytes) }
        verifyFails.checkAndDownload()
        assertEquals(listOf("fetchManifest", "fetchSignature"), verifyFails.log.calls)

        val selectFails = UpdaterHarness(selector = { null })
        selectFails.checkAndDownload()
        assertEquals(listOf("fetchManifest", "fetchSignature", "select"), selectFails.log.calls)

        val downloadFails = UpdaterHarness()
        downloadFails.artifactBodies[apkArtifact().url] = ApkBody.copyOf().also { it[5] = 9 }
        downloadFails.checkAndDownload()
        assertEquals(listOf("fetchManifest", "fetchSignature", "select", "download"), downloadFails.log.calls)

        val inspectFails = UpdaterHarness().apply { inspector.info = null }
        inspectFails.checkAndDownload()
        assertEquals(listOf("fetchManifest", "fetchSignature", "select", "download", "inspect"), inspectFails.log.calls)

        val osFails = UpdaterHarness().apply { osVerifier.result = OsSignatureResult.Invalid }
        osFails.checkAndDownload()
        osFails.service.install()
        assertEquals(
            listOf("fetchManifest", "fetchSignature", "select", "download", "inspect", "osVerify"),
            osFails.log.calls
        )
        osFails.assertDiscarded(UpdateError.OsSignatureInvalid)
    }

    /** AC-12: archive versionCode ≤ installed or ≠ manifest → Downgrade; file deleted, installer never called. */
    @Test
    fun ac12ArchiveDowngradeIsRejected() = runTest {
        for (code in listOf(12L, 11L, 14L)) {
            val h = UpdaterHarness()
            h.inspector.info = ArchiveInspector.ArchiveInfo("tv.telvy", code, setOf(InstalledCert))
            h.checkAndDownload()
            h.service.install()
            h.assertDiscarded(UpdateError.Downgrade)
        }
    }

    /** AC-14: body differs in one byte → HashMismatch; deleted; inspector/OS verifier/installer never called. */
    @Test
    fun ac14TamperedArtifactIsRejected() = runTest {
        val h = UpdaterHarness()
        h.artifactBodies[apkArtifact().url] = ApkBody.copyOf().also { it[1000] = (it[1000] + 1).toByte() }
        h.checkAndDownload()
        h.service.install()
        h.assertDiscarded(UpdateError.HashMismatch)
        assertFalse("inspect" in h.log.calls || "osVerify" in h.log.calls)
    }

    /** AC-15: longer body aborted after size + 1 bytes; shorter → SizeMismatch; bytesRead is monotonic. */
    @Test
    fun ac15SizeIsEnforced() = runTest {
        val longer = UpdaterHarness()
        val consumed = AtomicLong()
        longer.overrides[apkArtifact().url] = {
            respond(
                writer(Dispatchers.IO) {
                    val chunk = ByteArray(1024)
                    repeat(100 * 1024) {
                        channel.writeFully(chunk, 0, chunk.size)
                        consumed.addAndGet(chunk.size.toLong())
                        channel.flush()
                    }
                }.channel,
                HttpStatusCode.OK,
            )
        }
        val progress = mutableListOf<Long>()
        val collector = backgroundScope.async(Dispatchers.Unconfined) {
            longer.service.state.collect { if (it is UpdateState.Downloading) progress += it.bytesRead }
        }
        longer.checkAndDownload()
        collector.cancel()
        longer.assertDiscarded(UpdateError.SizeMismatch)
        assertTrue(consumed.get() < ApkBody.size + 2L * 1024 * 1024, "${consumed.get()}")
        assertTrue(progress.isNotEmpty() && progress.zipWithNext().all { (a, b) -> a <= b }, "$progress")
        assertTrue(progress.all { it <= ApkBody.size })

        val shorter = UpdaterHarness()
        shorter.artifactBodies[apkArtifact().url] = ApkBody.copyOf(ApkBody.size - 1)
        shorter.checkAndDownload()
        shorter.assertDiscarded(UpdateError.SizeMismatch)
    }

    /** AC-15: cancel() deletes the partial file and returns to Available. */
    @Test
    fun ac15CancelDeletesPartialFile() = runTest {
        val h = UpdaterHarness()
        val release = CompletableDeferred<Unit>()
        h.overrides[apkArtifact().url] = {
            respond(
                writer(Dispatchers.IO) {
                    channel.writeFully(ApkBody, 0, 1000)
                    channel.flush()
                    release.await()
                }.channel,
                HttpStatusCode.OK,
            )
        }
        h.service.check(userInitiated = true)
        val download = async(Dispatchers.Default) { h.service.download() }
        withContext(Dispatchers.Default) {
            withTimeout(10_000) { h.service.state.first { it is UpdateState.Downloading && it.bytesRead > 0 } }
        }
        assertEquals(1, h.files().size)
        h.service.cancel()
        download.await()
        release.complete(Unit)
        assertEquals(UpdateState.Available(this@UpdateServiceDownloadTest.release), h.service.state.value)
        assertTrue(h.files().isEmpty())
    }

    /** AC-16: insufficient free space → InsufficientStorage before any artifact request. */
    @Test
    fun ac16InsufficientStorage() = runTest {
        val h = UpdaterHarness()
        h.freeSpace = ApkBody.size + DefaultUpdateService.StorageReserveBytes - 1
        h.checkAndDownload()
        h.assertDiscarded(UpdateError.InsufficientStorage)
        assertTrue(h.artifactRequests().isEmpty())
    }

    /**
     * AC-16: startup cleanup deletes downloads for versions ≤ installed and partial files, keeps newer ones — on every
     * startup check, even when the auto-check is not due or AutoCheck is off.
     */
    @Test
    fun ac16StartupCleanup() = runTest {
        val h = UpdaterHarness()
        val fs = FileSystem.SYSTEM
        h.settings.set(UpdateSettings.LastCheckEpochSeconds, h.clock.now().epochSeconds.toString())
        h.settings.set(UpdateSettings.AutoCheck, false)
        listOf("update-1.1.0.apk", "update-1.2.0.apk", "update-1.3.0.apk.part", "junk.bin", "update-1.4.0.apk")
            .forEach { fs.write(h.downloadDir / it) { writeUtf8("x") } }
        h.service.check(userInitiated = false)
        assertEquals(listOf("update-1.4.0.apk"), h.files().map { it.name })
        assertTrue(h.requests.isEmpty())

        val unconfigured = UpdaterHarness(publicKeys = emptyList())
        fs.write(unconfigured.downloadDir / "update-1.1.0.apk") { writeUtf8("x") }
        unconfigured.service.check(userInitiated = false)
        assertTrue(unconfigured.files().isEmpty())
        assertEquals(UpdateState.NotConfigured, unconfigured.service.state.value)
    }

    /** AC-17: the verified file modified before install() → HashMismatch from the gateway re-hash; file deleted. */
    @Test
    fun ac17ModifiedFileBeforeInstallIsRejected() = runTest {
        val h = UpdaterHarness()
        h.checkAndDownload()
        val file = h.files().single()
        Files.write(file.toNioPath(), ByteArray(ApkBody.size))
        h.service.install()
        assertEquals(UpdateState.Failed(UpdateError.HashMismatch), h.service.state.value)
        assertNull(h.installer.installed)
        assertTrue(h.files().isEmpty())
    }

    /** AC-19: certificate and package checks against the archive. */
    @Test
    fun ac19CertificateAndPackageMismatch() = runTest {
        val cases = listOf(
            // archive set ≠ installed set (and ≠ manifest set)
            ArchiveInspector.ArchiveInfo("tv.telvy", 13, setOf(OtherCert)) to UpdateError.CertificateMismatch,
            // archive with an extra signer
            ArchiveInspector.ArchiveInfo("tv.telvy", 13, setOf(InstalledCert, OtherCert)) to
                UpdateError.CertificateMismatch,
            // no signingInfo
            null to UpdateError.CertificateMismatch,
            // another package
            ArchiveInspector.ArchiveInfo("tv.evil", 13, setOf(InstalledCert)) to UpdateError.PackageMismatch,
            ArchiveInspector.ArchiveInfo("tv.telvy", 13, emptySet()) to UpdateError.CertificateMismatch,
        )
        cases.forEach { (info, error) ->
            val h = UpdaterHarness()
            h.inspector.info = info
            h.checkAndDownload()
            h.service.install()
            h.assertDiscarded(error)
        }
        // archive set == installed set but ≠ manifest set
        val h = UpdaterHarness()
        h.manifestBytes = manifest(artifacts = listOf(apkArtifact(certs = listOf(OtherCert)))).bytes()
        h.checkAndDownload()
        h.assertDiscarded(UpdateError.CertificateMismatch)
    }

    /** AC-22 (service): installer permission missing → NeedsInstallPermission; install works once granted. */
    @Test
    fun ac22NeedsInstallPermission() = runTest {
        val h = UpdaterHarness()
        h.installer.canInstall = false
        h.checkAndDownload()
        h.service.install()
        assertEquals(UpdateState.NeedsInstallPermission, h.service.state.value)
        assertTrue(h.service.openInstallPermissionSettings())
        h.installer.canInstall = true
        h.service.install()
        assertEquals(UpdateState.Installing, h.service.state.value)
    }

    /** Desktop: Installing only after the hand-off; OS signature status reaches the state. */
    @Test
    fun ac26DesktopReadyAndHandOff() = runTest {
        val h =
            UpdaterHarness(
                installedApp = FakeInstalledApp(AppVersion(1, 2, 0), null, null, emptySet()),
                selector = MacArmSelector
            )
        h.osVerifier.result = OsSignatureResult.NotAvailable
        h.checkAndDownload()
        val dmgRelease = ReleaseInfo(AppVersion(1, 3, 0), "Bug fixes", DmgBody.size.toLong())
        assertEquals(UpdateState.ReadyToInstall(dmgRelease, OsSignatureStatus.NotAvailable), h.service.state.value)
        assertFalse("inspect" in h.log.calls)
        h.service.install()
        assertEquals(UpdateState.Installing, h.service.state.value)
    }

    @Test
    fun installerErrorsMapToUpdateErrors() {
        assertEquals(UpdateError.HashMismatch, AppError.Security("x").toUpdateError())
        assertEquals(UpdateError.InsufficientStorage, AppError.Storage("x").toUpdateError())
        assertEquals(
            UpdateError.InstallerUnavailable,
            AppError.Unavailable(UnavailableReason.Unsupported, "x").toUpdateError()
        )
        assertEquals(UpdateError.InstallFailed, AppError.Unknown("x").toUpdateError())
    }
}
