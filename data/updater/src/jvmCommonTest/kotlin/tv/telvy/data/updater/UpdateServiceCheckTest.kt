package tv.telvy.data.updater

import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.network.HttpLogLevel
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.testing.RecordingLogSink
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

@Suppress("TooManyFunctions") // One test per acceptance criterion.
class UpdateServiceCheckTest {
    private val previousSink = Log.sink
    private val previousLevel = Log.minLevel

    @AfterTest
    fun restoreLog() {
        Log.sink = previousSink
        Log.minLevel = previousLevel
    }

    private val available = UpdateState.Available(ReleaseInfo(AppVersion(1, 3, 0), "Bug fixes", ApkBody.size.toLong()))

    /** AC-1 + AC-8: a valid manifest yields Available; only the two fixed URLs, no Authorization/Cookie. */
    @Test
    fun ac1ac8CheckFindsUpdateUsingOnlyFixedUrlsWithoutCredentials() = runTest {
        val h = UpdaterHarness()
        h.service.check(userInitiated = true)
        assertEquals(available, h.service.state.value)
        assertEquals(
            listOf(UpdateEndpoints.MANIFEST_URL, UpdateEndpoints.SIGNATURE_URL),
            h.requests.map { "${it.url}" }
        )
        h.service.download()
        assertEquals(apkArtifact().url, h.artifactRequests().single().url.toString())
        h.requests.forEach { request ->
            assertEquals("GET", request.method.value)
            assertFalse(request.headers.contains(HttpHeaders.Authorization))
            assertFalse(request.headers.contains(HttpHeaders.Cookie))
        }
    }

    /** AC-2: bad signature → SignatureInvalid; no artifact request, no file created. */
    @Test
    fun ac2BadSignatureStopsBeforeAnyArtifactRequest() = runTest {
        val h = UpdaterHarness()
        h.signatureBytes = TestKey().signatureFile(h.manifestBytes)
        h.service.check(userInitiated = true)
        assertEquals(UpdateState.Failed(UpdateError.SignatureInvalid), h.service.state.value)
        h.service.download()
        assertTrue(h.artifactRequests().isEmpty())
        assertTrue(h.files().isEmpty())
        assertFalse("select" in h.log.calls)
    }

    /** AC-3 (service): a tampered manifest served with the original signature → SignatureInvalid. */
    @Test
    fun ac3TamperedManifestFails() = runTest {
        val h = UpdaterHarness()
        val original = h.manifestBytes
        h.signatureBytes = h.key.signatureFile(original)
        h.manifestBytes = original.decodeToString().replace("1.3.0", "1.3.1").encodeToByteArray()
        h.service.check(userInitiated = true)
        assertEquals(UpdateState.Failed(UpdateError.SignatureInvalid), h.service.state.value)
        assertTrue(h.artifactRequests().isEmpty())
    }

    /** AC-5: oversized manifest stream → ManifestTooLarge and reading stops shortly after cap + 1 bytes. */
    @Test
    fun ac5StreamedManifestIsCapped() = runTest {
        val h = UpdaterHarness()
        val produced = AtomicLong()
        val total = 100L * 1024 * 1024
        var producer: Job? = null
        h.overrides[UpdateEndpoints.MANIFEST_URL] = {
            val chunk = ByteArray(8 * 1024) { ' '.code.toByte() }
            val job = writer(Dispatchers.IO) {
                repeat((total / chunk.size).toInt()) {
                    channel.writeFully(chunk, 0, chunk.size)
                    produced.addAndGet(chunk.size.toLong())
                    channel.flush()
                }
            }
            producer = job.job
            respond(job.channel, HttpStatusCode.OK)
        }
        h.service.check(userInitiated = true)
        assertEquals(UpdateState.Failed(UpdateError.ManifestTooLarge), h.service.state.value)
        // The producer only ends early if the reader cancelled the stream. How far it got before that depends on
        // scheduling, but it is bounded by the client's channel buffers (about 1 MiB each), not by the 100 MiB.
        withContext(Dispatchers.IO) { producer!!.join() }
        assertTrue(produced.get() < MaxBufferedBytes, "${produced.get()}")
        assertFalse(UpdateEndpoints.SIGNATURE_URL in h.requests.map { "${it.url}" })

        val h2 = UpdaterHarness()
        h2.signatureBytes = ByteArray(257) { 'A'.code.toByte() }
        h2.service.check(userInitiated = true)
        assertEquals(UpdateState.Failed(UpdateError.ManifestTooLarge), h2.service.state.value)
        val h3 = UpdaterHarness()
        h3.manifestBytes = ByteArray(ManifestVerifier.MAX_MANIFEST_BYTES + 1)
        h3.service.check(userInitiated = true)
        assertEquals(UpdateState.Failed(UpdateError.ManifestTooLarge), h3.service.state.value)
    }

    /** AC-6: second of two keys verifies; empty key list → NotConfigured with no request. */
    @Test
    fun ac6KeysSecondKeyAndEmptyList() = runTest {
        val signer = TestKey()
        val h = UpdaterHarness(key = signer, publicKeys = listOf(TestKey().publicKey, signer.publicKey))
        h.service.check(userInitiated = true)
        assertEquals(available, h.service.state.value)

        val empty = UpdaterHarness(publicKeys = emptyList())
        assertEquals(UpdateState.NotConfigured, empty.service.state.value)
        empty.service.check(userInitiated = true)
        empty.service.check(userInitiated = false)
        assertEquals(UpdateState.NotConfigured, empty.service.state.value)
        assertTrue(empty.requests.isEmpty())
    }

    /** AC-9: redirect to a non-allow-listed host → UntrustedHost; to http:// → Network; CDN hosts are fine. */
    @Test
    fun ac9RedirectsAreRestricted() = runTest {
        val evil = UpdaterHarness()
        evil.overrides[UpdateEndpoints.MANIFEST_URL] = {
            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://evil.example/m.json"))
        }
        evil.overrides["https://evil.example/m.json"] = { respond(evil.manifestBytes) }
        evil.service.check(userInitiated = true)
        assertEquals(UpdateState.Failed(UpdateError.UntrustedHost), evil.service.state.value)

        val http = UpdaterHarness()
        http.overrides[UpdateEndpoints.MANIFEST_URL] = {
            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://github.com/m.json"))
        }
        http.service.check(userInitiated = true)
        assertEquals(UpdateState.Failed(UpdateError.Network), http.service.state.value)
        assertFalse(http.requests.any { it.url.protocol.name == "http" })
        assertTrue(http.artifactRequests().isEmpty())

        val cdn = UpdaterHarness()
        val cdnUrl = "https://release-assets.githubusercontent.com/asset?X-Amz-Signature=s3cr3t"
        cdn.overrides[apkArtifact().url] = {
            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, cdnUrl))
        }
        cdn.overrides[cdnUrl] = { respond(ApkBody) }
        cdn.service.check(userInitiated = true)
        cdn.service.download()
        assertTrue(cdn.service.state.value is UpdateState.ReadyToInstall, "${cdn.service.state.value}")
    }

    /** AC-10: after a verified 1.3.0, a signed 1.2.0 → ManifestRollback; 1.3.0 again is fine. */
    @Test
    fun ac10RollbackIsRejected() = runTest {
        val h = UpdaterHarness(installedApp = FakeInstalledApp(version = AppVersion(1, 0, 0), versionCode = 10))
        h.service.check(userInitiated = true)
        assertEquals("1.3.0", h.settings.get(UpdateSettings.HighestSeenVersion))
        val older = listOf(apkArtifact("1.2.0", versionCode = 12))
        h.manifestBytes = manifest(version = "1.2.0", artifacts = older).bytes()
        h.service.check(userInitiated = true)
        assertEquals(UpdateState.Failed(UpdateError.ManifestRollback), h.service.state.value)
        assertEquals("1.3.0", h.settings.get(UpdateSettings.HighestSeenVersion))
        h.manifestBytes = manifest().bytes()
        h.service.check(userInitiated = true)
        assertTrue(h.service.state.value is UpdateState.Available)
    }

    /** AC-10: HighestSeenVersion is only raised after successful verification. */
    @Test
    fun ac10HighestSeenOnlyRaisedAfterVerification() = runTest {
        val h = UpdaterHarness()
        h.manifestBytes = manifest(version = "9.0.0", artifacts = listOf(apkArtifact("9.0.0"))).bytes()
        h.signatureBytes = TestKey().signatureFile(h.manifestBytes)
        h.service.check(userInitiated = true)
        assertEquals("", h.settings.get(UpdateSettings.HighestSeenVersion))
    }

    /** AC-11: Android versionCode equal/lower → UpToDate; no artifact request; install impossible. */
    @Test
    fun ac11AndroidManifestDowngradeIsUpToDate() = runTest {
        for (code in listOf(12L, 11L)) {
            val h = UpdaterHarness()
            h.manifestBytes = manifest(artifacts = listOf(apkArtifact(versionCode = code))).bytes()
            h.service.check(userInitiated = true)
            assertEquals(UpdateState.UpToDate(AppVersion(1, 2, 0)), h.service.state.value)
            h.service.download()
            h.service.install()
            assertTrue(h.artifactRequests().isEmpty())
            assertFalse("install" in h.log.calls)
        }
    }

    /** AC-11: Desktop AppVersion equal/lower → UpToDate; no artifact request. */
    @Test
    fun ac11DesktopManifestDowngradeIsUpToDate() = runTest {
        for (installed in listOf(AppVersion(1, 3, 0), AppVersion(1, 4, 0))) {
            val h = UpdaterHarness(
                installedApp = FakeInstalledApp(installed, null, null, emptySet()),
                selector = MacArmSelector
            )
            h.service.check(userInitiated = true)
            assertEquals(UpdateState.UpToDate(installed), h.service.state.value)
            h.service.download()
            assertTrue(h.artifactRequests().isEmpty())
        }
    }

    /** AC-13: Desktop "dev" (unparsable) → NotConfigured, no request. */
    @Test
    fun ac13DevBuildIsNotConfigured() = runTest {
        val h = UpdaterHarness(
            installedApp = FakeInstalledApp(version = null, versionCode = null),
            selector = MacArmSelector
        )
        assertEquals(UpdateState.NotConfigured, h.service.state.value)
        h.service.check(userInitiated = true)
        assertEquals(UpdateState.NotConfigured, h.service.state.value)
        assertTrue(h.requests.isEmpty())
    }

    /** Missing or duplicate platform entry → NoArtifactForPlatform. */
    @Test
    fun ac18MissingOrDuplicateArtifact() = runTest {
        listOf(listOf(dmgArtifact()), listOf(apkArtifact(), apkArtifact())).forEach { artifacts ->
            val h = UpdaterHarness()
            h.manifestBytes = manifest(artifacts = artifacts).bytes()
            h.service.check(userInitiated = true)
            assertEquals(UpdateState.Failed(UpdateError.NoArtifactForPlatform), h.service.state.value)
        }
    }

    /** AC-34: automatic check at most once per 24 h, never when AutoCheck is off; manual ignores interval. */
    @Test
    fun ac34AutoCheckInterval() = runTest {
        val h = UpdaterHarness()
        h.service.check(userInitiated = false)
        assertEquals(2, h.requests.size)
        assertEquals(available.copy(fromAutoCheck = true), h.service.state.value)
        h.clock.advanceBy(23.hours)
        h.service.check(userInitiated = false)
        assertEquals(2, h.requests.size)
        h.service.check(userInitiated = true)
        assertEquals(4, h.requests.size)
        h.clock.advanceBy(24.hours)
        h.service.check(userInitiated = false)
        assertEquals(6, h.requests.size)
        h.clock.advanceBy(48.hours)
        h.settings.set(UpdateSettings.AutoCheck, false)
        h.service.check(userInitiated = false)
        assertEquals(6, h.requests.size)
    }

    /** AC-33/AC-34: a skipped version is hidden from the auto-check but a manual check still shows it. */
    @Test
    fun ac33SkippedVersionOnlyAffectsAutoCheck() = runTest {
        val h = UpdaterHarness()
        h.service.check(userInitiated = false)
        h.service.skip(AppVersion(1, 3, 0))
        assertEquals(UpdateState.Idle, h.service.state.value)
        assertEquals("1.3.0", h.settings.get(UpdateSettings.SkippedVersion))
        h.clock.advanceBy(25.hours)
        h.service.check(userInitiated = false)
        assertEquals(UpdateState.Idle, h.service.state.value)
        h.service.check(userInitiated = true)
        assertEquals(available, h.service.state.value)
    }

    /** AC-36: no unredacted signed redirect URL is logged during a full flow; security failures log at Warn. */
    @Test
    fun ac36LogsAreRedacted() = runTest {
        val sink = RecordingLogSink()
        Log.sink = sink
        Log.minLevel = LogLevel.Verbose
        val h = UpdaterHarness(
            networkConfig = NetworkConfig("Telvy/test", maxRetries = 0, logLevel = HttpLogLevel.Headers)
        )
        val cdnUrl = "https://objects.githubusercontent.com/a?X-Amz-Credential=cred123&X-Amz-Signature=sig456" +
            "&jwt=jwt789" +
            "&token=tok000"
        h.overrides[apkArtifact().url] = {
            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, cdnUrl))
        }
        h.overrides[cdnUrl] = { respond(ApkBody) }
        h.service.check(userInitiated = true)
        h.service.download()
        h.service.install()
        assertEquals(UpdateState.Installing, h.service.state.value)
        val all = sink.entries.joinToString("\n") { it.message }
        listOf("cred123", "sig456", "jwt789", "tok000").forEach { assertFalse(it in all, "$it leaked: $all") }

        val bad = UpdaterHarness()
        bad.signatureBytes = TestKey().signatureFile(bad.manifestBytes)
        bad.service.check(userInitiated = true)
        val warning = sink.entries.last()
        assertEquals(LogLevel.Warn, warning.level)
        assertFalse("Bug fixes" in warning.message || "telvy-1.3.0" in warning.message)
    }
}

/** Upper bound for what a cancelled 100 MiB manifest stream can have produced: a few Ktor channel buffers. */
private const val MaxBufferedBytes = 16L * 1024 * 1024
